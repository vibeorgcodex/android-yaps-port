#!/usr/bin/env python3
"""Refresh the bundled 2026 sports calendars from their public, machine-readable sources."""
import csv
import io
import json
from datetime import datetime
from pathlib import Path
from urllib.request import urlopen
from zoneinfo import ZoneInfo

ROOT = Path(__file__).resolve().parents[1]
RAW = "https://raw.githubusercontent.com/"
LEAGUES = {
    "seriea": ("it.1", "Europe/Rome", "Серия А", "https://en.legaseriea.it/serie-a/fixture-and-results"),
    "bundesliga": ("de.1", "Europe/Berlin", "Бундеслига", "https://www.bundesliga.com/en/bundesliga/matchday"),
}
F1 = RAW + "sportstimes/f1/main/_db/f1/2026.json"
NFL = RAW + "nflverse/nfldata/master/data/games.csv"
FOOTBALL = RAW + "openfootball/football.json/master/2026-27/"

def fetch(url):
    with urlopen(url, timeout=30) as response:
        return response.read().decode("utf-8-sig")

def local_start(date, time, zone):
    if not time:
        return date
    return datetime.fromisoformat(date + "T" + time).replace(tzinfo=ZoneInfo(zone)).isoformat()

def build():
    tournaments = {}
    events = []
    for key, (file, zone, label, url) in LEAGUES.items():
        source = FOOTBALL + file + ".json"
        tournaments[key] = dict(title=label, sport="Футбол", schedule=url, source=source)
        for game in json.loads(fetch(source))["matches"]:
            score = game.get("score")
            result = score.get("ft") if isinstance(score, dict) else None
            event = dict(league=key, first=game["team1"], second=game["team2"],
                         start=local_start(game["date"], game.get("time"), zone),
                         round=game["round"].replace("Matchday ", "Тур "))
            if result is not None:
                event["score"] = " : ".join(map(str, result))
            events.append(event)
    tournaments["nfl"] = dict(title="НФЛ", sport="Американский футбол", schedule="https://www.nfl.com/schedules/", source=NFL)
    for game in csv.DictReader(io.StringIO(fetch(NFL))):
        if game["season"] != "2026" or not game["gameday"] or game["game_type"] != "REG":
            continue
        event = dict(league="nfl", first=game["away_team"], second=game["home_team"],
                     start=local_start(game["gameday"], game["gametime"], "America/New_York"),
                     round="Неделя " + game["week"], venue=game.get("stadium", ""))
        if game["away_score"] and game["home_score"]:
            event["score"] = game["away_score"] + " : " + game["home_score"]
        events.append(event)
    tournaments["f1"] = dict(title="Формула-1", sport="Автоспорт", schedule="https://www.formula1.com/en/racing/2026", source=F1)
    for race in json.loads(fetch(F1))["races"]:
        if race["name"] not in {"Las Vegas", "Qatar", "Abu Dhabi"}:
            continue
        for session, name in [("qualifying", "Квалификация"), ("gp", "Гонка")]:
            start = race["sessions"].get(session)
            if start:
                events.append(dict(league="f1", first=race["name"], second="", start=start, round=name,
                                   venue=race["location"]))
    if not all(sum(row["league"] == key for row in events) >= (6 if key == "f1" else 200) for key in tournaments):
        raise ValueError("calendar incomplete; retaining previous snapshot")
    return dict(tournaments=tournaments, events=sorted(events, key=lambda e: (e["start"], e["league"], e["first"])))

if __name__ == "__main__":
    path = ROOT / "app/src/main/assets/sports/calendar.json"
    data = build()
    temporary = path.with_suffix(".tmp")
    temporary.write_text(json.dumps(data, ensure_ascii=False, separators=(",", ":")) + "\n", encoding="utf-8")
    temporary.replace(path)
    print(f'{len(data["events"])} events in {len(data["tournaments"])} tournaments')
