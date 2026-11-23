#!/usr/bin/env python3
"""Check the offline sports catalogue independently of the emulator or network."""
import json
import re
from collections import Counter, defaultdict
from datetime import date, datetime
from pathlib import Path
from urllib.parse import urlsplit
from zoneinfo import ZoneInfo

ASSETS = Path(__file__).resolve().parents[1] / 'app/src/main/assets/sports'
MOSCOW = ZoneInfo('Europe/Moscow')


def main():
    data = json.loads((ASSETS / 'calendar.json').read_text(encoding='utf-8'))
    teams = json.loads((ASSETS / 'teams.json').read_text(encoding='utf-8'))
    tournaments = data['tournaments']
    expected_leagues = {'seriea', 'bundesliga', 'nfl', 'f1'}
    assert tournaments.keys() == expected_leagues, tournaments.keys()
    for league in tournaments.values():
        assert league['title'] and league['sport']
        assert all(urlsplit(league[k]).scheme == 'https' for k in ('schedule', 'source'))
    tv = json.loads((ASSETS / 'television.json').read_text(encoding='utf-8'))
    assert tv['source'].startswith('https://raw.githubusercontent.com/davidarny/ru-iptv-epg/')
    channels = tv['channels']
    assert len({c['id'] for c in channels}) == len(channels) >= 5
    start = max(c['programmes'][0][0] for c in channels)
    end = min(c['programmes'][-1][1] for c in channels)
    assert end - start >= 86400, 'TV guides must overlap for at least a day'
    sample = (start + end) // 2
    for channel in channels:
        slots = channel['programmes']
        assert len(slots) >= 5 and len({p[0] for p in slots}) == len(slots)
        assert all(start < stop and title.strip() for start, stop, title in slots)
        assert all(a[1] <= b[0] for a, b in zip(slots, slots[1:])), channel['name']
        assert sum(start <= sample < stop for start, stop, _ in slots) == 1, channel['name']
    if '/71523a689f3d8faa20fbefca8d21863f37678081/' in tv['source']:
        khl = next(channel for channel in channels if channel['id'] == 'kxl')
        release_day = datetime(2026, 11, 23, 12, 30, tzinfo=MOSCOW).timestamp()
        assert next(title for start, stop, title in khl['programmes'] if start <= release_day < stop) == 'КХЛ. Динамо (Москва) – ЦСКА'
    print(f"{len(channels)} channel marks, {sum(len(c['programmes']) for c in channels)} ordered EPG slots")
    art = [row['image'] for row in teams.values()] + [c['image'] for c in channels]
    for asset in art + [f'poster-{league}.webp' for league in expected_leagues]:
        path = (ASSETS / asset).resolve()
        assert path.is_relative_to(ASSETS), asset
        with path.open('rb') as handle:
            header = handle.read(12)
        assert header[:4] == b'RIFF' and header[8:] == b'WEBP', asset

    counts, scores = Counter(), 0
    ids, dates = set(), defaultdict(set)
    for event in data['events']:
        league, first, second = (event[k] for k in ('league', 'first', 'second'))
        identity = league, first, second, event['start']
        assert identity not in ids, identity
        ids.add(identity)
        assert first in teams and teams[first]['name'], first
        assert (league == 'f1' and not second) or (second in teams and first != second), identity
        assert league in expected_leagues and event['round'], identity
        timestamp = event['start']
        if len(timestamp) == 10:
            day = date.fromisoformat(timestamp).isoformat()
            time = None
        else:
            stamp = datetime.fromisoformat(timestamp.replace('Z', '+00:00'))
            assert stamp.tzinfo is not None, timestamp
            moscow = stamp.astimezone(MOSCOW)
            day, time = moscow.date().isoformat(), moscow.strftime('%H:%M')
        dates[day].add((league, first, second, time))
        if 'score' in event:
            assert re.fullmatch(r'\d+ : \d+', event['score']), event['score']
            scores += 1
        counts[league] += 1

    assert counts == {'seriea': 380, 'bundesliga': 306, 'nfl': 272, 'f1': 6}, counts
    assert ('seriea', 'AC Monza', 'ACF Fiorentina', '20:30') in dates['2026-11-23']
    assert ('seriea', 'Juventus FC', 'Venezia FC', '22:45') in dates['2026-11-23']
    assert ('nfl', 'CIN', 'WAS', '04:15') in dates['2026-11-24']
    assert ('f1', 'Qatar', '', '19:00') in dates['2026-11-29']
    print(f'{len(ids)} unique events, {len(teams)} illustrated teams/circuits, '
          f'{scores} published results, 4 release-date fixtures and Moscow rollover verified')


if __name__ == '__main__':
    main()
