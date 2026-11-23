#!/usr/bin/env python3
"""Verify packaged excerpts by decoding picture and sound with FFmpeg. No network or emulator required."""

import argparse
import array
import hashlib
import json
import math
import re
import statistics
import subprocess
import sys
import zipfile
from pathlib import Path

from apk_artwork import asset_aliases

ROOT = Path(__file__).resolve().parents[1] / "app/src/main/assets"
PREFIX = "asset:///media/open/"
FRAME_BYTES = 64 * 36
SAMPLE_RATE = 4000


def require(condition, message):
    if not condition:
        raise ValueError(message)


def decode(path, stream, *args):
    return subprocess.check_output([
        "ffmpeg", "-v", "error", "-nostdin", "-threads", "1", "-i", str(path),
        "-map", "0:" + stream + ":0", "-threads", "1", *args, "pipe:1",
    ])


def sound_metrics(path):
    pcm = array.array("h")
    pcm.frombytes(decode(path, "a", "-ac", "1", "-ar", str(SAMPLE_RATE), "-f", "s16le"))
    if sys.byteorder != "little":
        pcm.byteswap()
    crossings = []
    counts = []
    for offset in range(0, len(pcm) - SAMPLE_RATE + 1, SAMPLE_RATE):
        second = pcm[offset:offset + SAMPLE_RATE]
        rms = math.sqrt(sum(value * value for value in second) / len(second))
        counts.append(20 * math.log10(max(1, rms) / 32768))
        for start in range(0, SAMPLE_RATE, SAMPLE_RATE // 4):
            window = second[start:start + SAMPLE_RATE // 4]
            crossings.append(sum((x < 0) != (y < 0) for x, y in zip(window, window[1:])))
    return counts, statistics.pstdev(crossings) if crossings else 0


def analyze(item):
    uri = item["media"]
    require(uri.startswith(PREFIX) and ".." not in uri, (item["id"], uri))
    path = ROOT / uri.removeprefix("asset:///")
    meta = json.loads(subprocess.check_output([
        "ffprobe", "-v", "error", "-show_format", "-show_streams", "-of", "json", str(path),
    ]))
    seconds = float(meta["format"]["duration"])
    require(seconds >= 30, f"{path}: excerpt is {seconds:.3f} s")
    packets = json.loads(subprocess.check_output([
        "ffprobe", "-v", "error", "-show_packets", "-show_entries",
        "packet=stream_index,pts_time,duration_time", "-of", "json", str(path),
    ]))["packets"]
    streams = {}
    for stream in meta["streams"]:
        kind = stream["codec_type"]
        if kind not in ("audio", "video"):
            continue
        spans = sorted((float(pkt["pts_time"]), float(pkt["duration_time"])) for pkt in packets
                       if pkt["stream_index"] == stream["index"] and "pts_time" in pkt and "duration_time" in pkt)
        require(spans, f"{path}: {kind} contains no timestamped packets")
        start = max(0, spans[0][0])  # AAC encoder priming may start one packet before zero.
        end = max(pts + duration for pts, duration in spans)
        duration = min(end, seconds) - start
        require(start < .15 and duration >= 30, f"{path}: {kind} starts at {start:.3f}, spans {duration:.3f} s")
        worst_gap = max((later[0] - (earlier[0] + earlier[1]) for earlier, later in zip(spans, spans[1:])), default=0)
        require(worst_gap < .2, f"{path}: {kind} has a {worst_gap:.3f}-second packet gap")
        streams[kind] = {"packets": len(spans), "first_presentation_s": round(start, 4),
                         "last_packet_end_s": round(end, 4), "playable_span_s": round(duration, 4),
                         "largest_packet_gap_s": round(max(0, worst_gap), 4)}
    audio = next((s for s in meta["streams"] if s["codec_type"] == "audio"), {})
    require(audio.get("codec_name") == "aac", f"{path}: missing AAC")
    levels, variation = sound_metrics(path)
    audible = sum(value > -55 for value in levels)
    require(audible >= 20, f"{path}: only {audible} audible seconds")
    require(variation > 2, f"{path}: stationary audio frequency content")
    report = {"id": item["id"], "seconds": round(seconds, 2), "audible_seconds": audible, "crossing_deviation": round(variation, 2),
              "streams": streams, "bytes": path.stat().st_size, "sha256": hashlib.sha256(path.read_bytes()).hexdigest()}
    if item["type"] == "movie":
        video = next((s for s in meta["streams"] if s["codec_type"] == "video"), {})
        require(video.get("codec_name") == "h264", f"{path}: missing H.264")
        image = decode(path, "v", "-vf", "fps=1,scale=64:36", "-pix_fmt", "gray", "-f", "rawvideo")
        require(len(image) % FRAME_BYTES == 0, f"{path}: partial video frame")
        frames = [image[start:start + FRAME_BYTES] for start in range(0, len(image), FRAME_BYTES)]
        changes = [sum(abs(x - y) for x, y in zip(prev, cur)) / FRAME_BYTES
                   for prev, cur in zip(frames, frames[1:])]
        moving = sum(delta >= 1.5 for delta in changes)
        require(len(frames) >= 30 and moving >= 10, f"{path}: {moving} frames change across {len(frames)} s")
        report.update(decoded_frames=len(frames), moving_intervals=moving)
    else:
        require(abs(item["duration"] - seconds) <= 1, f"{path}: duration does not match catalog")
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, help="optional JSON results")
    parser.add_argument("--apk", type=Path, help="require matching catalog, book, art and uncompressed media bytes in this APK")
    args = parser.parse_args()
    catalog = json.loads((ROOT / "media/open/catalog.json").read_text())
    discovery = json.loads((ROOT / "discovery.json").read_text())
    catalog.extend(discovery["books"])
    catalog.extend(book for book in discovery["editions"] if book["type"] == "book" and "textSha256" in book)
    credits = (ROOT / "media/open/credits.txt").read_text()
    index = dict((key, ROOT / "ios_visual" / path) for key, path, _ in
                 (row.split("\t") for table in ("open.tsv", "poetry.tsv")
                  for row in (ROOT / "ios_visual" / table).read_text().splitlines()))
    ids = {item["id"] for item in catalog}
    require(len(ids) == len(catalog), "duplicate catalog IDs")
    print_editions = {item["id"]: item for item in catalog if item["type"] == "book"}
    recordings = set()
    media, books = [], []
    for item in catalog:
        require(item["title"] in credits and item["source"] in credits, f'{item["id"]}: missing provenance')
        require(index[item["image"].removeprefix("asset:")].is_file(), f'{item["id"]}: missing artwork')
        if item["type"] == "book":
            path = ROOT / "media/open/books" / (item["id"] + ".txt")
            raw = path.read_bytes()
            body = raw.decode("utf-8").strip()
            if "textSha256" in item:
                require(hashlib.sha256(raw).hexdigest() == item["textSha256"], f'{item["id"]}: print edition differs from source')
            paragraphs = body.split("\n\n")
            english = item.get("language", "").startswith("en")
            words = len(re.findall(r"[A-Za-z]+(?:[’'][A-Za-z]+)*" if english else r"[А-Яа-яЁё]+", body))
            minimum = 25_000 if english else 150 if "textSha256" in item else 350
            if english:
                require(item["textParts"] >= 10 and item["coverSource"] in credits, f'{item["id"]}: missing edition provenance')
            require(words >= minimum and len(set(paragraphs)) / len(paragraphs) > .85,
                    f'{item["id"]}: incomplete or repeating body')
            books.append({"id": item["id"], "words": words, "paragraphs": len(paragraphs)})
        else:
            if item["type"] == "audiobook":
                edition = print_editions.get(item["relatedId"])
                require(edition is not None and item["title"] == edition["title"]
                        and item["subtitle"] == edition["subtitle"] + " · синтез речи" and item["source"] == edition["source"],
                        f'{item["id"]}: recording and printed edition must match work, author and source')
                recordings.add(edition["id"])
            chapters = item.get("chapters", [])
            if chapters:
                text = (ROOT / "media/open/books" / (edition["id"] + ".txt")).read_text()
                chapter_numbers = [int(line) for line in text.splitlines() if line.isdecimal()]
                require(chapter_numbers == list(range(1, len(chapters)+1)), "source and audio chapter counts differ")
                require(sum(c["duration"] for c in chapters) == item["duration"] and item["duration"] >= 1800,
                        "chaptered recording must supply the full length")
                for i, chapter in enumerate(chapters, 1):
                    require(chapter["title"] == f"Глава {i}", "source chapter order")
                    media.append(analyze({**item, **chapter, "id": f"{item['id']}-chapter-{i}"}))
            else:
                media.append(analyze(item))
    require(len(set(m["sha256"] for m in media)) == len(media), "different titles share an excerpt")
    advertised_audio = {entry.split(":", 1)[1] for shelf in discovery["shelves"] for entry in shelf["items"]
                        if entry.startswith("audiobook:")}
    audio = [item for item in catalog if item["type"] == "audiobook"]
    require(advertised_audio == {item["id"] for item in audio}, "offline showcase and recorded catalogue differ")
    require(len(recordings) == len(audio), "two recordings reuse the same printed work")
    for kind, minimum in (("movie", 5), ("track", 10), ("book", 10), ("audiobook", 10)):
        require(sum(item["type"] == kind for item in catalog) >= minimum, "missing " + kind)
    report = {"schema_version": 2, "acceptance": {
        "minimum_contiguous_seconds_per_stream": 30, "maximum_initial_offset_seconds": .15,
        "maximum_packet_gap_seconds": .2, "minimum_audible_seconds": 20,
        "minimum_changing_one_second_video_intervals": 10,
    }, "media": media, "books": books}
    if args.apk:
        paths = [ROOT / "discovery.json", ROOT / "media/open/catalog.json", ROOT / "media/open/credits.txt", ROOT / "ios_visual/open.tsv",
                 ROOT / "ios_visual/poetry.tsv", *index.values()]
        for row in catalog:
            if row.get("media"):
                paths.append(ROOT / row["media"].removeprefix("asset:///"))
                for chapter in row.get("chapters", []):
                    paths.append(ROOT / chapter["media"].removeprefix("asset:///"))
            else:
                paths.append(ROOT / "media/open/books" / (row["id"] + ".txt"))
        with zipfile.ZipFile(args.apk) as apk:
            aliases = asset_aliases(apk)
            approved = {}
            if "assets/stock_artwork.tsv" in apk.namelist():
                manifest = ROOT.parents[2] / "stock-artwork/manifest.json"
                approved = {row["logical"]: row for row in json.loads(manifest.read_bytes())["items"]}
            for path in paths:
                logical = path.relative_to(ROOT).as_posix()
                info = apk.getinfo("assets/" + aliases.get(logical, logical))
                source = path.read_bytes()
                delivered = apk.read(info)
                row = approved.get("assets/" + logical)
                if row:
                    require(row["packaged"] == info.filename
                            and hashlib.sha256(source).hexdigest() == row["source_sha256"]
                            and hashlib.sha256(delivered).hexdigest() == row["output_sha256"],
                            f"{path}: artwork differs from its approved source or encoded bytes")
                else:
                    require(delivered == source, f"{path}: installed and verified bytes differ")
                if path.suffix in (".m4a", ".mp4"):
                    require(info.compress_type == zipfile.ZIP_STORED, f"{path}: openFd needs an uncompressed asset")
        report["apk_sha256"] = hashlib.sha256(args.apk.read_bytes()).hexdigest()
    if args.output:
        args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    print(f"PASS {len(media)} unique playable excerpts and {len(books)} full texts. "
          f"Durations {min(m['seconds'] for m in media):.2f}–{max(m['seconds'] for m in media):.2f} s.")


if __name__ == "__main__":
    main()
