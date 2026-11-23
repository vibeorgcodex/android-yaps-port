#!/usr/bin/env python3
"""Capture Android screens and measure native view geometry against iOS layout constants."""
import argparse
import io
import json
import math
import os
import re
from pathlib import Path
import subprocess
import time

from PIL import Image, ImageChops, ImageStat

from android_smoke import ACTIVITY, PACKAGE, PROFILES, Device, installed_apk_sha256


from android_views import parse_views


STATES = ("home", "music", "cinema", "books", "collection")
TAB_IDS = tuple(f"tab_{state}" for state in STATES)
ROOT_IDS = ("main_content", "bottom_chrome", "action_bar", "tab_bar", "search_button", *TAB_IDS)
REFERENCE_PROFILE = "ios-capture"
PROFILES[REFERENCE_PROFILE] = (1206, 2622, 480)
DEFAULT_OUTPUT = Path(__file__).resolve().parents[1] / "build/reports/android-reference"

PNG_HEADER = b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR"


def wait_for_views(device, state, timeout, required=()):
    deadline = time.monotonic() + timeout
    expected = (*ROOT_IDS, *required)
    last = {}
    focus = ""
    scoped = getattr(device, "capture_sdk", 0) >= 36
    window_args = ("-t", "30", "window", "displays") if scoped else ("window",)
    tree_args = ("-t", "40", "activity", PACKAGE) if scoped else ("activity", "top")
    while time.monotonic() < deadline:
        try:
            focus = device.run("shell", "dumpsys", *window_args, timeout=40 if scoped else 15)
            if any(f"{PACKAGE}/" in line for line in focus.splitlines() if "mCurrentFocus=" in line):
                last = parse_views(device.run("shell", "dumpsys", *tree_args, timeout=50 if scoped else 25))
                if all(key in last for key in expected):
                    selected = [tab for tab in TAB_IDS if last[tab]["selected"]]
                    if selected == [f"tab_{state}"]:
                        return last
        except subprocess.TimeoutExpired:
            pass
        time.sleep(0.5)
    focus = next((line.strip() for line in focus.splitlines() if "mCurrentFocus=" in line), "unavailable")
    selected = [tab for tab in TAB_IDS if last.get(tab, {}).get("selected")]
    missing = [view for view in expected if view not in last]
    raise RuntimeError(
        f"Timed out waiting for {state} to be selected with complete chrome. "
        f"Focus: {focus}. Selected: {selected}. Missing Views: {missing}."
    )


def reference_poster_width(width):
    # PromoMediaWidthRange.poster / PromoCarouselGeometry.swift
    progress = min(1, max(0, (width - 375) / (528 - 375)))
    return 205 + (240 - 205) * progress


def measurement(actual, expected, tolerance=1):
    return {
        "android_dp": round(actual, 3),
        "ios_reference_pt": round(expected, 3),
        "tolerance_dp": tolerance,
        "pass": abs(actual - expected) <= tolerance,
    }


def geometry(views, state, density, home_fixture):
    scale = 160 / density
    checks = {}

    def frame(name):
        return [pixel * scale for pixel in views[name]["bounds"]]

    def measure(name, actual, expected, tolerance=1):
        checks[name] = measurement(actual, expected, tolerance)

    def size(name, expected_width, expected_height):
        if name not in views:
            checks[name] = {"pass": False, "error": "Native View missing"}
            return
        left, top, right, bottom = frame(name)
        measure(f"{name}_width", right - left, expected_width)
        measure(f"{name}_height", bottom - top, expected_height)

    action_left, action_top, action_right, action_bottom = frame("action_bar")
    tab_left, tab_top, tab_right, tab_bottom = frame("tab_bar")
    chrome_left, _, chrome_right, _ = frame("bottom_chrome")
    search_left, search_top, search_right, search_bottom = frame("search_button")
    width = chrome_right - chrome_left
    # PlusChromeMetrics in BottomChrome.swift, PlusMetrics in DesignSystem/Tokens.swift.
    measure("action_height", action_bottom - action_top, 60)
    measure("tab_row_height", tab_bottom - tab_top, 66)
    measure("action_tab_gap", tab_top - action_bottom, 4)
    measure("action_horizontal_extent", action_right - action_left, width)
    measure("tab_row_left", tab_left, chrome_left)
    measure("tab_row_right", tab_right, chrome_right)
    measure("search_left_margin", search_left - action_left, 24)
    measure("search_height", search_bottom - search_top, 60)
    if home_fixture == "archive":
        measure("default_wide_search", search_right - search_left, width - 48 - 60 - 8)
        size("mini_player", 60, 60)
    if "mini_player" in views:
        mini_left, _, mini_right, _ = frame("mini_player")
        measure("action_slot_gap", mini_left - search_right, 8)
        measure("action_right_margin", action_right - mini_right, 24)
    else:
        measure("action_right_margin", action_right - search_right, 24)

    # iOS visible tab buttons are 60x62; their invisible targets meet halfway between
    # centers and extend to physical edges. Do not treat button geometry as a hit box.
    tab_targets = [frame(tab) for tab in TAB_IDS]
    safe_targets = all(min(right - left, bottom - top) >= 48 - scale
                       for left, top, right, bottom in tab_targets)
    separated = all(left[2] <= right[0] + scale for left, right in zip(tab_targets, tab_targets[1:]))
    checks["tab_hit_safety"] = {
        "minimum_dp": 48,
        "pass": safe_targets and separated,
    }
    button_width = min(60, width / len(TAB_IDS))
    margin = min(24, (width - len(TAB_IDS) * button_width) / 2)
    step = (width - 2 * margin - button_width) / (len(TAB_IDS) - 1)
    centers = [chrome_left + margin + button_width / 2 + index * step for index in range(len(TAB_IDS))]
    boundaries = [chrome_left, *((left + right) / 2 for left, right in zip(centers, centers[1:])),
                  chrome_right]
    for index, (tab, target, center) in enumerate(zip(TAB_IDS, tab_targets, centers)):
        measure(f"{tab}_hit_left", target[0], boundaries[index])
        measure(f"{tab}_hit_right", target[2], boundaries[index + 1])
        tile_id = f"{tab}_tile"
        if tile_id in views:
            tile = frame(tile_id)
            measure(f"{tab}_tile_center", (tile[0] + tile[2]) / 2, center)
            measure(f"{tab}_tile_width", tile[2] - tile[0], 40)
            measure(f"{tab}_tile_height", tile[3] - tile[1], 40)
            measure(f"{tab}_tile_top", tile[1] - tab_top, 7)
        else:
            checks[tile_id] = {"pass": False, "error": "Native tab tile missing"}

    if state == "home":
        if all(view in views for view in ("recent_row", "recent_first_art", "promo_pager", "promo_center_art")):
            row = frame("recent_row")
            recent = frame("recent_first_art")
            poster = frame("promo_center_art")
            pager = frame("promo_pager")
            content = frame("main_content")
            poster_width = reference_poster_width(width)
            poster_height = math.floor(poster_width * 1.5 + 0.5)
            if home_fixture in ("ordinary", "archive"):
                # Both the seeded ordinary account and the supplied iOS capture open on the square artist wave.
                square_width = 232 + (272 - 232) * min(1, max(0, (width - 375) / (528 - 375)))
                hero_width = square_width
                hero_height = math.floor(square_width + 0.5)
            else:
                hero_width, hero_height = poster_width, poster_height
            # PromoCarouselGeometry.centerY accounts for the tallest 0.6-aspect book.
            viewport_scale = max(0.6, min(1.2, 1 + (width - 402) / 200))
            book_height = math.floor(poster_width / 0.6 + 0.5)
            center_y = math.floor(max(175 * viewport_scale, book_height / 2 + 17 * viewport_scale) + 0.5)
            # HomeQuickAccessLayout in HomeRecentlyLayout.swift; ShowcasePromoLayout.swift.
            measure("home_recent_top", row[1] - content[1], 56 + 8)
            measure("recent_first_left", recent[0] - chrome_left, 8)
            measure("recent_first_height", recent[3] - recent[1], 68)
            measure("recent_first_width", recent[2] - recent[0], 68 if home_fixture in ("ordinary", "archive") else 102)
            measure("home_recent_to_mix", pager[1] - recent[3], 24)
            measure("promo_center_x", (poster[0] + poster[2]) / 2, chrome_left + width / 2)
            measure("promo_center_y", (poster[1] + poster[3]) / 2 - pager[1], center_y)
            measure("promo_center_media_width", poster[2] - poster[0], hero_width)
            measure("promo_center_media_height", poster[3] - poster[1], hero_height)
        else:
            checks["home_geometry_nodes"] = {"pass": False, "error": "Home geometry IDs missing"}
    elif state in ("music", "cinema", "books"):
        size("service_top_nav", width, 56)
        # First-fold reference at 402pt. Source: MyVibeLayout, VibeDrumLayout,
        # CinemaPromoLayout and BooksPromoLayout, with the bundled mock cover aspect.
        if abs(width - 402) <= scale:
            if state == "music":
                size("service_my_vibe_play", 96, 96)
                size("service_vibe_drum", width, 278)
            else:
                promo = "service_cinema_promo" if state == "cinema" else "service_books_promo"
                cover = "service_movie_cover" if state == "cinema" else "service_book_cover"
                if state == "cinema":
                    # CinemaPromoLayout: 21pt side insets, comprising the 8pt gap and 13pt neighbour.
                    w = width - 2 * 21
                    design_height = w * 536 / 360
                    size(promo, width, design_height - 16)
                    size(cover, w, design_height * 416 / 500)
                else:
                    size(promo, width, 334)
                    size(cover, 193, 290)
                if promo in views:
                    measure("service_promo_top", frame(promo)[1] - frame("main_content")[1], 56 + 4)
    return checks


def logical_crop(frame, viewport, bounds, size):
    width, height = viewport
    scale = min(frame.width / width, frame.height / height)
    dx, dy = (frame.width - width * scale) / 2, (frame.height - height * scale) / 2
    x0, y0, x1, y1 = bounds
    pixel_box = (round(dx + x0 * scale), round(dy + y0 * scale),
                 round(dx + x1 * scale), round(dy + y1 * scale))
    return frame.crop(pixel_box).resize(size, Image.Resampling.BILINEAR)


def visible_content(frame, viewport, active_tile):
    width, height = viewport
    body = logical_crop(frame, viewport, (width*.08, height*.14, width*.92, height*.85), (40, 64))
    lit = sum(max(rgb) > 40 for rgb in body.getdata()) / (body.width * body.height)
    if lit < .025 or max(ImageStat.Stat(body).stddev) < 9:
        return False
    if active_tile is None:
        return True
    # Native geometry can be ready while SurfaceFlinger still displays the previous tab.
    x0, y0, x1, y1 = active_tile
    px, py = (x1 - x0) * .125, (y1 - y0) * .125
    tile = logical_crop(frame, viewport, (x0 + px, y0 + py, x1 - px, y1 - py), (30, 30))
    purple = sum(b - g > 24 and r - g > 12 and b > 100 and r > 80 for r, g, b in tile.getdata())
    return purple / (tile.width * tile.height) >= .13


def region_changed(before, after, viewport, box):
    a, b = [logical_crop(frame, viewport, box, (96, 72)) for frame in (before, after)]
    difference = ImageChops.difference(a, b)
    return sum(max(rgb) > 24 for rgb in difference.getdata()) / (96 * 72) >= .025


def wave_difference(before, after, viewport):
    # Sample just above the top inset and below the filter bar, excluding system icons,
    # text, controls and the station wheel. Both regions must change on the same frame.
    result = {}
    for name, box in (("status", (108, 51, 294, 60)), ("body", (76, 140, 326, 191))):
        width, height = viewport
        rect = (box[0] * width / 402, box[1] * height / 874, box[2] * width / 402, box[3] * height / 874)
        frames = [logical_crop(frame, viewport, rect, (96, 40)) for frame in (before, after)]
        delta = ImageChops.difference(*frames)
        red, green, blue = delta.split()
        histogram = ImageChops.lighter(red, ImageChops.lighter(green, blue)).histogram()
        result[name] = {"region_dp": box, "minimum_frame_luma": round(min(
                            ImageStat.Stat(frame.convert("L")).mean[0] for frame in frames), 3),
                        "rgb_mae": round(sum(ImageStat.Stat(delta).mean) / 3, 3),
                        "changed_fraction": round(sum(histogram[12:]) / (96 * 40), 4)}
    result["pass"] = all(region["minimum_frame_luma"] >= 6 and region["rgb_mae"] >= 2
                         and region["changed_fraction"] >= .03 for region in result.values())
    return result


def capture_wave_motion(device, output):
    started = time.monotonic()
    with Image.open(output / "music.png") as source:
        first = source.convert("RGB")
    initial = wave_difference(first, first, device.capture_viewport)
    baseline_ready = all(initial[area]["minimum_frame_luma"] >= 6 for area in ("body", "status"))
    stats = {"pass": False}
    for _ in range(12):
        if time.monotonic() - started >= device.capture_timeout:
            break
        png = subprocess.check_output([*device.prefix, "exec-out", "screencap", "-p"], timeout=45)
        with Image.open(io.BytesIO(png)) as image:
            frame = image.convert("RGB")
            if not visible_content(frame, device.capture_viewport, device.capture_tile):
                time.sleep(.25)
                continue
            if not baseline_ready:
                sample = wave_difference(frame, frame, device.capture_viewport)
                if all(sample[area]["minimum_frame_luma"] >= 6 for area in ("body", "status")):
                    first = frame
                    (output / "music.png").write_bytes(png)
                    baseline_ready = True
                continue
            stats = wave_difference(first, frame, device.capture_viewport)
        if stats["pass"]:
            (output / "music-motion.png").write_bytes(png)
            break
        time.sleep(.75)
    stats["observation_seconds"] = round(time.monotonic() - started, 3)
    players = device.shell("dumpsys", "media.player")
    stats["decoder_counters"] = [line.strip() for line in players.splitlines() if "numFramesTotal" in line]
    return stats


def screenshot(device, output, previous=None, change_box=None, check_tab=True):
    viewport = device.capture_viewport
    active_tile = device.capture_tile if check_tab else None
    before = None
    if previous:
        with Image.open(previous) as source:
            before = source.convert("RGB")
    deadline = time.monotonic() + device.capture_timeout
    accepted = 0
    while time.monotonic() < deadline:
        try:
            png = subprocess.run([*device.prefix, "exec-out", "screencap", "-p"], check=True,
                                 capture_output=True, timeout=max(1, min(45, deadline - time.monotonic()))).stdout
        except subprocess.TimeoutExpired:
            accepted = 0
            continue
        if len(png) < 24 or png[:16] != PNG_HEADER:
            raise ValueError("adb screencap did not return a PNG")
        with Image.open(io.BytesIO(png)) as source:
            frame = source.convert("RGB")
        valid = visible_content(frame, viewport, active_tile)
        if valid and before is not None:
            valid = region_changed(before, frame, viewport, change_box)
        accepted = accepted + 1 if valid else 0
        if accepted >= 2:
            output.write_bytes(png)
            return frame.size
        time.sleep(.18)
    raise RuntimeError(f"No two rendered frames for {output.name} before timeout "
                       f"(nonblank body, active tab={bool(active_tile)}, changed ROI={change_box})")


def search_geometry(views, density):
    scale = 160 / density
    left, top, right, bottom = views["search_focused_field"]["bounds"]
    viewport_left, _, viewport_right, ime_top = views["main_content"]["bounds"]
    # Focused ActionBarLayout and PlusChromeMetrics.focusKeyboardGap.
    return {
        "focused_field_leading": measurement((left - viewport_left) * scale, 16 + 60 + 8),
        "focused_field_trailing": measurement((viewport_right - right) * scale, 16),
        "focused_field_height": measurement((bottom - top) * scale, 60),
        "focused_field_ime_gap": measurement((ime_top - bottom) * scale, 12),
    }


def capture_search(device, search_button, output, density, timeout):
    left, top, right, bottom = search_button["bounds"]
    device.shell("input", "tap", (left + right) // 2, (top + bottom) // 2)
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        try:
            ime = device.run("shell", "dumpsys", "input_method", timeout=15)
            if "mInputShown=true" in ime:
                views = parse_views(device.run("shell", "dumpsys", "activity", "top", timeout=25))
                required = ("main_content", "search_query", "search_focused_field")
                if all(key in views for key in required) and all(tab not in views for tab in TAB_IDS):
                    return {"views_px": views, "geometry": search_geometry(views, density),
                            "screenshot_px": screenshot(device, output, check_tab=False)}
        except subprocess.TimeoutExpired:
            pass
        time.sleep(0.5)
    raise RuntimeError("Focused search and its Android keyboard did not become visible.")


def view_token(hierarchy, name):
    for line in hierarchy.splitlines():
        if re.search(rf"\bid/{name}\b", line):
            match = re.search(r"\{(\w+) ", line)
            if match:
                return match[1]
    return None


def capture_changed(device, name, timeout, gesture):
    def current():
        tree = device.run("shell", "dumpsys", "activity", "top", timeout=25)
        return view_token(tree, name)

    before = current()
    if not before:
        raise RuntimeError(f"Missing native {name} before gesture")
    device.shell("input", *gesture)
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if (after := current()) and after != before:
            return
        time.sleep(.4)
    raise RuntimeError(f"Native {name} did not change after {gesture}")


def swipe(bounds, reverse=False, height_fraction=.5):
    left, top, right, bottom = bounds
    if right <= left or bottom <= top:
        raise ValueError("Invalid native bounds before swipe")
    x1, x2 = right - (right - left) // 6, left + (right - left) // 6
    y = round(top + (bottom - top) * height_fraction)
    return ("swipe", x2 if reverse else x1, y, x1 if reverse else x2, y, 400)


def capture_transitions(device, state, views, output, timeout):
    # Paged strip children are replaced when the swipe animation commits its selected page.
    if state in ("books", "cinema"):
        cover = "service_book_cover" if state == "books" else "service_movie_cover"
        gesture = swipe(views[cover]["bounds"])
        screenshot(device, output / f"{state}-before.png")
        capture_changed(device, cover, timeout, gesture)
        region = views["service_cinema_promo" if state == "cinema" else cover]["bounds"]
        screenshot(device, output / f"{state}-after.png", output / f"{state}-before.png", region)
        return {"native_cover_replaced": True, "gesture": gesture}

    play = views["service_my_vibe_play"]["bounds"]
    toggle = ("tap", (play[0] + play[2]) // 2, (play[1] + play[3]) // 2)
    capture_changed(device, "mini_player", timeout, toggle)
    screenshot(device, output / "drum-before.png")
    # The bottom of the station petals sits underneath the floating tab bar.
    # The continuous wheel retains its children. Observe the slot which actually becomes
    # selected and use one slow step so a long fling cannot land on the initial playlist.
    left, top, right, bottom = views["service_vibe_drum"]["bounds"]
    x = (left + right) // 2
    y = round(top + (bottom - top) * .27)
    step = round((bottom - top) * 120.6 / 278)
    gesture = ("swipe", x + step // 2, y, x - step // 2, y, 650)
    capture_changed(device, "service_vibe_selected", timeout, gesture)
    screenshot(device, output / "drum-after.png", output / "drum-before.png",
               views["service_vibe_drum"]["bounds"])
    capture_changed(device, "mini_player", timeout, toggle)
    current = parse_views(device.run("shell", "dumpsys", "activity", "top", timeout=25))
    mini = current["mini_player"]["bounds"]
    for reverse, stage in ((False, "before"), (True, "after")):
        capture_changed(device, "mini_player", timeout, swipe(mini, reverse))
        screenshot(device, output / f"mini-{stage}.png",
                   output / "mini-before.png" if reverse else None, mini)
    return {"native_station_replaced": True, "mini_swipe_directions": ["left", "right"]}


def capture_reader(device, output, timeout):
    # The reader is a Dialog window. Its accessible controls establish the actual route.
    button = device.wait("Читать книгу", "content-desc", clickable=True, timeout=timeout)
    device.tap_node(button)
    device.wait("Закладки", "content-desc", timeout=timeout)
    before = output / "reader-before.png"
    screenshot(device, before, check_tab=False)
    width, height = device.capture_viewport
    x = width // 2
    device.shell("input", "swipe", x, round(height * .69), x, round(height * .29), 550)
    time.sleep(.5)  # ReaderScreen.chrome duration is 400 ms.
    if not any(node.get("content-desc") == "Закладки" for node in device.dump()):
        device.shell("input", "tap", x, height // 2)
    device.wait("Закладки", "content-desc", timeout=timeout)
    region = (width * .05, height * .16, width * .95, height * .8)
    screenshot(device, output / "reader-after.png", before, region, check_tab=False)
    device.shell("input", "keyevent", "KEYCODE_BACK")
    return {"checked_accessible_control": "Закладки", "scrolled_document": True}


def offline_state(device):
    connectivity = device.shell("dumpsys", "connectivity")
    match = re.search(r"^\s*Active default network:\s*(\S+)\s*$", connectivity, re.M | re.I)
    if not match or match[1].lower() not in ("none", "null", "-1"):
        raise ValueError("Android does not report an absent default network")
    return match[0].strip()


def check_fresh_namespace(device):
    user = device.shell("am", "get-current-user")
    if not user.isdecimal():
        raise ValueError("Cannot identify current Android user")
    package = device.shell("dumpsys", "package", PACKAGE)
    if re.search(rf"^\s*User {user}:.*\bnotLaunched=true\b", package, re.M):
        return {"user": user, "verified_by": "package notLaunched=true"}
    # A read-only preflight for an AOSP test rig. Never clear a package or profile.
    data = f"/data/user/{user}/{PACKAGE}"
    prefix = [] if device.shell("id", "-u") == "0" else ["run-as", PACKAGE]
    try:
        children = device.shell(*prefix, "ls", "-1a", data).splitlines()
    except subprocess.CalledProcessError:
        # A release package rejects run-as. Userdebug AOSP emulators expose read-only checks via su.
        if device.shell("getprop", "ro.kernel.qemu") != "1" or device.shell("getprop", "ro.debuggable") != "1":
            raise
        prefix = ["su", "0"]
        children = device.shell(*prefix, "ls", "-1a", data).splitlines()
    for directory in ("shared_prefs", "files"):
        if directory in children:
            names = device.shell(*prefix, "ls", "-1a", f"{data}/{directory}").splitlines()
            if any(name.startswith("regression_") for name in names):
                raise ValueError("Previously used regression profile. Use an unused test user or a fresh AVD.")
    return {"user": user, "verified_by": "no regression preferences or files before launch"}


def open_ordinary_tab(device, options, screen, state, previous, selected):
    if previous is None:
        launch = device.shell("am", "start", "-S", "-n", ACTIVITY, "--es", "qa_session", "regression")
        if "Error:" in launch:
            raise RuntimeError(launch)
        time.sleep(options.delay)
        previous = wait_for_views(device, "home", options.wait_seconds, ("recent_first_art",))
        selected = "home"
        device.capture_tile = previous["tab_home_tile"]["bounds"]
        if state != "home" and not (options.output / "ordinary-home.png").exists():
            screen["starting_home_px"] = screenshot(device, options.output / "ordinary-home.png")
    if state == selected:
        screen["navigation"] = {"from": "launcher" if state == "home" else f"tab_{selected}", "to": f"tab_{state}"}
        return
    target = f"tab_{state}"
    left, top, right, bottom = previous[target]["bounds"]
    x, y = (left + right) // 2, (top + bottom) // 2
    device.shell("input", "tap", x, y)
    screen["navigation"] = {"from": f"tab_{selected}", "tap_id": target, "tap_px": [x, y]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default=os.environ.get("ADB", "adb"))
    parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL"))
    parser.add_argument("--tabs", nargs="+", choices=STATES, default=STATES)
    parser.add_argument("--profile", choices=("current", *PROFILES), default=REFERENCE_PROFILE)
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    parser.add_argument("--wait-seconds", type=float, default=90)
    parser.add_argument("--delay", type=float, default=4, help="minimum seconds after launch before sampling")
    parser.add_argument("--search-keyboard", action="store_true", help="also capture focused search after home")
    parser.add_argument("--reader", action="store_true",
                        help="open the book reader, scroll, restore its controls and capture two frames")
    parser.add_argument("--part2-swipes", action="store_true",
                        help="capture promo, wave drum and mini-player gestures on selected service tabs")
    parser.add_argument("--home-fixture", choices=("archive", "mock-poster"), default="archive",
                        help="expected initial Home hero and first Recently item")
    parser.add_argument("--ordinary-navigation", action="store_true",
                        help="cold-start the isolated ordinary profile on Home and tap the requested tab controls")
    parser.add_argument("--wave-motion", action="store_true", help="require animation above and below the Music header")
    parser.add_argument("--require-offline", action="store_true",
                        help="require Android to report no active default network before and after the route")
    parser.add_argument("--require-fresh", action="store_true",
                        help="verify no saved isolated profile data exists before launch")
    options = parser.parse_args()
    if options.wait_seconds <= 0 or options.delay < 0 or len(options.tabs) != len(set(options.tabs)):
        parser.error("Wait time must be positive, delay must be nonnegative and tabs must be unique.")
    if options.search_keyboard and "home" not in options.tabs:
        parser.error("--search-keyboard requires the home tab.")
    if options.reader and "books" not in options.tabs:
        parser.error("--reader requires the books tab.")
    if options.wave_motion and ("music" not in options.tabs or options.profile not in ("reference", REFERENCE_PROFILE)):
        parser.error("--wave-motion requires the music tab at a 402×874 logical viewport")
    if (options.require_offline or options.require_fresh) and not options.ordinary_navigation:
        parser.error("--require-offline and --require-fresh apply to --ordinary-navigation")
    if options.part2_swipes and not set(options.tabs).intersection(("books", "cinema", "music")):
        parser.error("--part2-swipes requires the books, cinema or music tab.")
    if options.output.exists() or options.output.is_symlink():
        parser.error(f"Output path already exists: {options.output}")
    device = Device(options.adb, options.serial)
    options.output.mkdir(parents=True)
    fixture = "ordinary" if options.ordinary_navigation else options.home_fixture
    result = {"profile": options.profile, "home_fixture": fixture,
              "minimum_launch_delay_seconds": options.delay, "screens": {}}
    report = options.output / "android-geometry.json"
    success = True
    try:
        with device.display(options.profile):
            width, height, density = device.framebuffer()
            device.capture_viewport = (width, height)
            device.capture_timeout = options.wait_seconds
            result.update({"width_px": width, "height_px": height, "density_dpi": density,
                           "sdk": device.shell("getprop", "ro.build.version.sdk")})
            device.capture_sdk = int(result["sdk"])
            expected = PROFILES.get(options.profile)
            if expected and (width, height, density) != expected:
                raise ValueError(f"Display reports {(width, height, density)}, expected {expected}")
            if options.ordinary_navigation:
                result.update(launch_extras={"qa_session": "regression"}, apk_sha256=installed_apk_sha256(device))
                if options.require_fresh:
                    result["fresh_namespace"] = check_fresh_namespace(device)
                if options.require_offline:
                    result["network_before"] = offline_state(device)
            previous, selected = None, None
            for state in options.tabs:
                print(f"Capturing Android {state}", flush=True)
                screen = {}
                result["screens"][state] = screen
                try:
                    if options.ordinary_navigation:
                        open_ordinary_tab(device, options, screen, state, previous, selected)
                    else:
                        launch = device.shell("am", "start", "-S", "-n", ACTIVITY,
                                              "--ei", "qa_tab", STATES.index(state))
                        if "Error:" in launch:
                            raise RuntimeError(launch)
                        time.sleep(options.delay)
                    views = wait_for_views(device, state, options.wait_seconds)
                    device.capture_tile = views[f"tab_{state}_tile"]["bounds"]
                    previous, selected = views, state
                    if options.reader and state == "books" or options.search_keyboard and state == "home":
                        previous = None  # The closer for these optional routes can leave a dialog or keyboard active.
                    screen["views_px"] = views
                    screen["geometry"] = geometry(views, state, density, fixture)
                    if state == "home" and "promo_save_reaction" in views:
                        screen["feedback_face_dp"] = [value * 160 / density for value in views["promo_save_reaction"]["bounds"]]
                    if state == "home" and fixture == "archive":
                        screen["geometry"]["archive_cream_soda_selected"] = measurement(
                            int("promo_reference_cream_soda" in views), 1, 0
                        )
                    success &= all(check["pass"] for check in screen["geometry"].values())
                    report.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
                    screen["screenshot_px"] = screenshot(device, options.output / f"{state}.png")
                    if options.wave_motion and state == "music":
                        screen["wave_motion"] = capture_wave_motion(device, options.output)
                        success &= screen["wave_motion"]["pass"]
                    if options.require_offline:
                        result["network_after"] = offline_state(device)
                    if options.part2_swipes and state in ("books", "cinema", "music"):
                        screen["transition"] = capture_transitions(
                            device, state, views, options.output, options.wait_seconds)
                    if options.reader and state == "books":
                        screen["reader_transition"] = capture_reader(device, options.output, options.wait_seconds)
                    if state == "home" and options.search_keyboard:
                        try:
                            search = capture_search(
                                device, views["search_button"], options.output / "search-keyboard.png",
                                density, options.wait_seconds
                            )
                            result["screens"]["search-keyboard"] = search
                            success &= all(check["pass"] for check in search["geometry"].values())
                        except (KeyError, RuntimeError, ValueError, subprocess.SubprocessError) as error:
                            result["screens"]["search-keyboard"] = {"error": str(error)}
                            success = False
                except (KeyError, RuntimeError, ValueError, subprocess.SubprocessError) as error:
                    previous = None
                    screen["error"] = str(error)
                    success = False
                report.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    except (OSError, ValueError, AssertionError, subprocess.SubprocessError) as error:
        result["error"] = str(error)
        success = False
    result["pass"] = success
    report.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(f"Android geometry report: {report}")
    return 0 if success else 1


if __name__ == "__main__":
    raise SystemExit(main())
