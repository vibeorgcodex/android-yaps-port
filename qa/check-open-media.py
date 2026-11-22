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
    credits = (ROOT / "media/open/credits.txt").read_text()
    index = dict((key, ROOT / "ios_visual" / path) for key, path, _ in
                 (row.split("\t") for row in (ROOT / "ios_visual/open.tsv").read_text().splitlines()))
    ids = {item["id"] for item in catalog}
    require(len(ids) == len(catalog), "duplicate catalog IDs")
    media, books = [], []
    for item in catalog:
        require(item["title"] in credits and item["source"] in credits, f'{item["id"]}: missing provenance')
        require(index[item["image"].removeprefix("asset:")].is_file(), f'{item["id"]}: missing artwork')
        if item["type"] == "book":
            body = (ROOT / "media/open/books" / (item["id"] + ".txt")).read_text().strip()
            paragraphs = body.split("\n\n")
            words = len(re.findall(r"[А-Яа-яЁё]+", body))
            require(words >= 350 and len(set(paragraphs)) / len(paragraphs) > .85,
                    f'{item["id"]}: incomplete or repeating body')
            books.append({"id": item["id"], "words": words, "paragraphs": len(paragraphs)})
        else:
            if item["type"] == "audiobook":
                require(item["relatedId"] in ids and "синтез речи" in item["subtitle"].lower(),
                        f'{item["id"]}: audio edition lacks title binding or narration label')
            media.append(analyze(item))
    require(len(set(m["sha256"] for m in media)) == len(media), "different titles share an excerpt")
    for kind, minimum in (("movie", 5), ("track", 10), ("book", 5), ("audiobook", 5)):
        require(sum(item["type"] == kind for item in catalog) >= minimum, "missing " + kind)
    report = {"schema_version": 2, "acceptance": {
        "minimum_contiguous_seconds_per_stream": 30, "maximum_initial_offset_seconds": .15,
        "maximum_packet_gap_seconds": .2, "minimum_audible_seconds": 20,
        "minimum_changing_one_second_video_intervals": 10,
    }, "media": media, "books": books}
    if args.apk:
        paths = [ROOT / "media/open/catalog.json", ROOT / "media/open/credits.txt", ROOT / "ios_visual/open.tsv",
                 *index.values()]
        for row in catalog:
            if row["media"]:
                paths.append(ROOT / row["media"].removeprefix("asset:///"))
            else:
                paths.append(ROOT / "media/open/books" / (row["id"] + ".txt"))
        with zipfile.ZipFile(args.apk) as apk:
            for path in paths:
                info = apk.getinfo("assets/" + path.relative_to(ROOT).as_posix())
                require(apk.read(info) == path.read_bytes(), f"{path}: installed and verified bytes differ")
                if path.suffix in (".m4a", ".mp4"):
                    require(info.compress_type == zipfile.ZIP_STORED, f"{path}: openFd needs an uncompressed asset")
        report["apk_sha256"] = hashlib.sha256(args.apk.read_bytes()).hexdigest()
    if args.output:
        args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    print(f"PASS {len(media)} unique playable excerpts and {len(books)} full texts. "
          f"Durations {min(m['seconds'] for m in media):.2f}–{max(m['seconds'] for m in media):.2f} s.")


if __name__ == "__main__":
    main()
