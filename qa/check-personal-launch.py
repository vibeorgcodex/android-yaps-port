#!/usr/bin/env python3
"""Verify the synthetic personal APK through Android's Launcher, service filters and playback controls."""
import argparse
import contextlib
import re
import hashlib
import json
import subprocess
import sys
import time
from pathlib import Path
from zipfile import ZipFile

from android_smoke import Device, bounds
from preset_checks import digest, labels, screenshot, ui

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
from personal_music import normalize as normalize_music

OWNER = "70000000000001"
PACKAGE = "org.vibeorg.yaps.personal.u" + hashlib.sha256(OWNER.encode()).hexdigest()[:16]


def expected(fixture, music_source):
    def data(provider):
        return json.loads((fixture / (provider + ".json")).read_text())
    kino, books = data("kinopoisk"), data("bookmate")
    assert {row["ownerUid"] for row in (kino, books)} == {OWNER}, "This check uses only the synthetic fixture"
    path = music_source or fixture / "music.json"
    music = normalize_music(json.loads(path.read_text()), OWNER, source_dir=path.parent,
                            defer_media_validation=True)
    groups = {"cinema": kino["shelves"], "books": books["books"], "audiobooks": books["audiobooks"], "music": music["music"]}
    return {kind:[(row["title"], [i["title"] for i in row["items"]]) for row in shelves]
            for kind,shelves in groups.items()}, music


def target(nodes, label):
    return next((n for n in nodes if label in (n.get("text"), n.get("content-desc"))),None)


def control(nodes, name):
    return next((n for n in nodes if n.get("resource-id", "").endswith(":id/"+name)), None)


def open_tab(device, name):
    nodes = ui(device, lambda ns: control(ns, name) is not None, "Missing tab " + name)
    device.tap_node(control(nodes, name))


def select(device, title):
    nodes = ui(device, lambda ns: target(ns,title) is not None, "Missing " + title)
    device.tap_node(target(nodes,title))


def select_item(device, title):
    # The floating Android action bar overlays the bottom of vertical feeds.
    # A visible accessibility node under the capsule is not a tappable card.
    w,h = device.viewport
    for _ in range(8):
        nodes = ui(device,lambda ns: bool(ns),"Visible item rows")
        for node in nodes:
            if title not in (node.get("text"),node.get("content-desc")): continue
            x1,y1,x2,y2=bounds(node)
            if x1 < x2 and min(x2,w)>max(x1,0) and h*.10 < (y1+y2)/2 < h*.77:
                device.tap_node(node)
                return
        scroll(device)
    raise AssertionError("No unobstructed card tap position for "+title)

def scroll(device):
    w,h=device.viewport
    device.shell("input","swipe",w//2,round(h*.69),w//2,round(h*.33),350)
    time.sleep(.25)


def visible_shelves(device, titles):
    seen = []
    for _ in range(14):
        nodes = ui(device, lambda ns: bool(ns), "No application hierarchy")
        candidates = [n for n in nodes if n.get("text") in titles or n.get("content-desc") in titles]
        for node in sorted(candidates, key=lambda n: bounds(n)[1]):
            title = node.get("text") or node.get("content-desc")
            if title not in seen:
                seen.append(title)
        if len(seen) == len(titles):
            if seen != titles:
                raise AssertionError("Shelf order: "+str(seen))
            return seen
        scroll(device)
    raise AssertionError(f"Missing shelf headers: {set(titles)-set(seen)}")


def ensure_shelf(device, title):
    for _ in range(7):
        nodes = ui(device, lambda ns: bool(ns), "No application hierarchy")
        heading = target(nodes,title)
        if heading is not None:
            return nodes, heading
        scroll(device)
    raise AssertionError("Missing shelf "+title)


def expanded(device, title, items, style):
    nodes, heading = ensure_shelf(device, title)
    if not items:
        assert "Пока пусто" in labels(nodes), "Empty shelf lost its empty state"
        return
    device.tap_node(heading)
    expected_labels = ["Слушать " + t for t in items] if style=="tracks" else items
    def order(nodes):
        return [n.get("content-desc") for n in nodes if n.get("clickable")=="true"
                and n.get("content-desc") in expected_labels]
    ui(device,lambda ns:control(ns,"expanded_shelf") is not None and order(ns)==expected_labels,
       "Expanded shelf differs from the export: "+title)
    device.shell("input","keyevent",4)
    ui(device,lambda ns:control(ns,"expanded_shelf") is None and target(ns,title) is not None,"Return to "+title)


def check_tag(device, title):
    nodes = ui(device, lambda ns: any(n.get("resource-id","").endswith(":id/mini_player")
                 and n.get("content-desc","").endswith(", "+title) for n in ns),
               "Mini-player did not select " + title)
    return control(nodes, "mini_player").get("content-desc")


@contextlib.contextmanager
def offline(device, enabled):
    if not enabled:
        yield
        return
    if not device.prefix[-1].startswith("emulator-"):
        raise ValueError("Radio control requires an explicit emulator serial")
    def disconnected():
        info = device.shell("dumpsys","connectivity")
        return bool(re.search(r"^\s*Active default network:\s*(?:none|null|-1)\s*$",info,re.M|re.I))
    if disconnected():
        yield
        return
    def airplane():
        return device.shell("settings","get","global","airplane_mode_on")
    def toggle():
        device.shell("am","start","-a","android.settings.AIRPLANE_MODE_SETTINGS")
        settings = Device(device.prefix[0], device.prefix[-1], "com.android.settings")
        nodes = ui(settings, lambda ns: any(target(ns, t) is not None for t in ("Airplane mode","Режим полета","Режим полёта")), "System airplane mode switch")
        switch = next(target(nodes,t) for t in ("Airplane mode","Режим полета","Режим полёта") if target(nodes,t) is not None)
        settings.tap_node(switch)
    original = airplane()
    if original != "0":
        raise ValueError("Airplane mode already enabled, yet an active network is present")
    try:
        toggle()
        deadline = time.monotonic()+60
        while not disconnected():
            if time.monotonic()>deadline:
                raise AssertionError("Android still reports an active network")
            time.sleep(.5)
        yield
    finally:
        if airplane() != original:
            toggle()
            if airplane() != original:
                raise AssertionError("Could not restore Android airplane mode")


def check_media(device, pack, fixture, output, record, save):
    shelves = pack["shelves"]
    def first(service, playable=True):
        return next(i for r in shelves[service] for i in r["items"] if bool(i.get("media"))==playable)
    print_book, audio = first("books"), first("audiobooks")
    open_tab(device,"tab_books")
    select_item(device,print_book["title"])
    select(device,"Читать")
    marker=(fixture/"chapter.txt").read_text().splitlines()[0]
    ui(device,lambda ns:any(marker in n.get("text","") for n in ns), "Exact exported text is present in the reader")
    screenshot(device,output,"reader")
    record["reader"]={"title":print_book["title"],"first_line":marker}
    save()
    device.shell("input","keyevent",4)
    ui(device,lambda ns:target(ns,"Читать") is not None, "Reader returns to its edition")
    device.shell("input","keyevent",4)
    select(device,"Аудиокниги")
    select_item(device,audio["title"])
    select(device,"Слушать")
    ui(device,lambda ns: target(ns,"Положение в аудиокниге") is not None and
       target(ns,audio["title"]) is not None and target(ns,"Пауза") is not None,
       "Exported audiobook player with its own title and active playback")
    screenshot(device,output,"audiobook-playing")
    select(device,"Свернуть")
    record["audiobook_mini"]=check_tag(device,audio["title"])
    save()
    device.shell("input","keyevent",4)
    films=[entry for shelf in shelves["cinema"] for entry in shelf["items"]]
    playable=next((v for v in films if v.get("media")),None)
    unplayable=next((v for v in films if v.get("type")=="ott-title" and not v.get("media")),None)
    assert playable is not None and unplayable is not None, "QA fixture requires playable and unavailable OTT titles"
    open_tab(device,"tab_cinema")
    select_item(device,unplayable["title"])
    before=ui(device,lambda ns:target(ns,unplayable["title"]) is not None and
              target(ns,"Открыть на Кинопоиске") is not None,"Unavailable OTT title has its provider action")
    assert target(before,"Смотреть") is None, "Unavailable film incorrectly offers local playback"
    device.shell("input","keyevent",4)
    select_item(device,playable["title"])
    ui(device,lambda ns:control(ns,"movie_preview") is not None,"Local OTT offers playback")
    select(device,"Смотреть")
    ui(device,lambda ns:target(ns,"Картинка в картинке") is not None or target(ns,"Транслировать на экран") is not None,
       "System tap starts video player")
    screenshot(device,output,"film-playing")
    record["film"]={"playable":playable["title"],"unavailable":unplayable["title"]}
    save()
    device.shell("input","keyevent",4)


def check_music(device, music, report, output, save):
    # Play a recommendation from its vertical track list.
    open_tab(device,"tab_music")
    select(device,"Для вас")
    track_shelf = next(row for row in music["music"] if row["items"] and
                       all(item["type"] == "track" for item in row["items"]))
    _, heading = ensure_shelf(device,track_shelf["title"])
    device.tap_node(heading)
    track_title = track_shelf["items"][0]["title"]
    select(device,"Слушать "+track_title)
    report["playback"].append(check_tag(device,track_title))
    save()
    device.shell("input","keyevent",4)
    select(device,"Моя волна")
    first_station = music["stations"][0]
    def station_track_title(station):
        return music["children"]["station:"+station["id"]][0]["title"]
    station_track = station_track_title(first_station)
    nodes = ui(device,lambda ns: target(ns,first_station["title"]) is not None and
                 control(ns,"service_my_vibe_play") is not None,"Personal station controls")
    device.tap_node(control(nodes,"service_my_vibe_play"))
    def playing(nodes, track):
        button = control(nodes,"service_my_vibe_play")
        return button is not None and button.get("content-desc")=="Пауза" and "Открыть плеер · "+track in labels(nodes)
    ui(device,lambda ns: playing(ns, station_track), "Station is playing the first exported track")
    report["playback"].append(station_track)
    report["stations"]=[first_station["title"]]
    save()
    if len(music["stations"]) > 1:
        next_station = music["stations"][1]
        next_track = station_track_title(next_station)
        nodes = ui(device,lambda ns: target(ns,next_station["title"]) is not None, "Neighbour station petal")
        petals = [n for n in nodes if n.get("content-desc")==next_station["title"] and n.get("clickable")=="true"]
        assert petals, "Missing clickable station"
        device.tap_node(max(petals,key=lambda n: bounds(n)[2]-bounds(n)[0]))
        nodes = ui(device,lambda ns: "Открыть плеер · "+next_track in labels(ns) and
                   control(ns,"service_my_vibe_play").get("content-desc")=="Слушать Мою волну",
                   "Station selection must update the track before playback")
        device.tap_node(control(nodes,"service_my_vibe_play"))
        ui(device,lambda ns: playing(ns, next_track), "Second station is playing its own track")
        report["playback"].append(next_track)
        report["stations"].append(next_station["title"])
    screenshot(device,output,"station-playing")


def run(args, output, device):
    groups, music = expected(args.fixture, args.music_source)
    with ZipFile(args.apk) as apk:
        pack = json.loads(apk.read("assets/personal/catalog.json"))
    assert pack.get("ownerUid") == OWNER
    assert {s:[(r["title"],[i["title"] for i in r["items"]]) for r in rows]
            for s,rows in pack["shelves"].items()} == groups
    if args.install:
        device.run("install","-r",args.apk,timeout=180)
    user = device.shell("am","get-current-user")
    package_files = device.shell("pm","path","--user",user,PACKAGE).splitlines()
    base = next(line.removeprefix("package:") for line in package_files if line.endswith("/base.apk"))
    assert device.shell("sha256sum",base).split()[0]==digest(args.apk), "Installed APK differs from the supplied artifact"
    intent = ("-a","android.intent.action.MAIN","-c","android.intent.category.LAUNCHER")
    resolved = device.shell("cmd","package","resolve-activity","--brief",*intent,"-p",PACKAGE)
    component = next((line for line in resolved.splitlines() if line.startswith(PACKAGE+"/")), None)
    assert component, "Personal Launcher activity did not resolve"
    device.shell("am","force-stop",PACKAGE)
    start = device.shell("am","start","--user",user,*intent,"-n",component)
    assert "Error:" not in start and PACKAGE in start,start
    report = {"apk_sha256":digest(args.apk),"package":PACKAGE,"api":device.shell("getprop","ro.build.version.sdk"),
              "offline":args.offline,"home_shelves":[],"expanded":[],"playback":[],"status":"running"}
    def save():
        (output/("media.json" if args.media_only else "launcher.json")).write_text(json.dumps(report,ensure_ascii=False,indent=2)+"\n")
    save()
    home = ui(device,lambda ns:control(ns,"tab_home") is not None,"Personal Launcher content")
    # Input uses the logical display. Android 8 may return a physical framebuffer
    # of a different size when wm size overrides the emulator's default display.
    device.viewport = (max(bounds(n)[2] for n in home), max(bounds(n)[3] for n in home))
    report["logical_size"] = list(device.viewport)
    if args.media_only:
        report["media"] = {}
        check_media(device,pack,args.fixture,output,report["media"],save)
        check_music(device,music,report,output,save)
        report["status"]="passed"
        save()
        return
    screenshot(device,output,"home")
    version = re.search(r"\bversionCode=(\d+)", device.shell("dumpsys", "package", PACKAGE))
    if not version:
        raise AssertionError("Missing Android package version")
    if int(version[1]) >= 16:
        home_titles = ["Моё избранное", "Музыка для вас", "Книги для вас", "Топ-10 за месяц Кинопоиска",
                       "Популярная музыка", "Топ-10 за месяц книг"]
    else:
        home_titles = [title for service in ("cinema", "books", "audiobooks", "music") for title, _ in groups[service]]
    report["home_shelves"] = visible_shelves(device, home_titles)
    save()
    for service,tab,pill in (("cinema","tab_cinema",None),("books","tab_books",None),
                             ("audiobooks","tab_books","Аудиокниги"),("music","tab_music","Для вас")):
        open_tab(device,tab)
        if pill: select(device,pill)
        ui(device,lambda ns: target(ns,groups[service][0][0]) is not None,"Open personal "+service)
        for title,items in groups[service]:
            shelf = next((r for r in music["music"] if r["title"] == title), {})
            style = "tracks" if service=="music" and all(i["type"]=="track" for i in shelf["items"]) else "posters"
            expanded(device,title,items,style)
            report["expanded"].append({"title":title,"items":items})
            save()
    check_music(device, music, report, output, save)
    report["status"]="passed"
    save()


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--fixture", type=Path, required=True)
    parser.add_argument("--music-source",type=Path,help="alternate synthetic music kit registry or content-pack.json")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--install", action="store_true")
    parser.add_argument("--media-only",action="store_true",help="physically open the ebook, audiobook and OTT playback from their cards")
    parser.add_argument("--offline",action="store_true",help="turn off emulator connectivity during this check, then restore radio settings")
    args=parser.parse_args()
    args.output.mkdir(parents=True,exist_ok=True)
    try:
        class LauncherDevice(Device):
            def run(self,*args,timeout=120):
                return super().run(*args,timeout=timeout)
        device=LauncherDevice(args.adb,args.serial,PACKAGE)
        with offline(device,args.offline):
            run(args,args.output,device)
    except (ValueError,AssertionError,subprocess.SubprocessError,OSError) as error:
        evidence= args.output/("media.json" if args.media_only else "launcher.json")
        report=json.loads(evidence.read_text()) if evidence.exists() else {}
        report.update(status="failed",error=str(error))
        evidence.write_text(json.dumps(report,ensure_ascii=False,indent=2)+"\n")
        raise
