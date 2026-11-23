#!/usr/bin/env python3
"""Import the original iOS art into Android assets. Run with an iOS reference checkout."""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from concurrent.futures import ThreadPoolExecutor

REFERENCE = "44c5135b958609d22313bf7e31fbb0e9a225dc13"
BUNDLED_FONTS = {
    "YS Text-Medium.ttf": "ys_text_medium.ttf",
    "YS Text-Bold.ttf": "ys_text_bold.ttf",
    "YS Display-Medium.ttf": "ys_display_medium.ttf",
    "YS Display-Bold.ttf": "ys_display_bold.ttf",
}
CLIPS = {
    "yura.mp4": "yura.mp4",
    "fallen-angels.mp4": "fallen-angels.mp4",
    "movie-short.mp4": "movie-short.mp4",
    "my-vibe-shader.mp4": "my-vibe-shader.mp4",
    "lumenHead.mov": "lumenHead.mp4",
    "musicMicroShader.mov": "musicMicroShader.mp4",
}


def select_image(asset_set):
    metadata = json.loads((asset_set / "Contents.json").read_text(encoding="utf-8"))
    images = [image for image in metadata["images"]
              if "filename" in image and (asset_set / image["filename"]).is_file()]
    if not images:
        return None

    def scale(image):
        return int(image.get("scale", "1x").removesuffix("x"))

    selected = max(images, key=scale)
    density = scale(selected) * 160 if "scale" in selected else 0
    return asset_set / selected["filename"], density


def import_image(asset_set, output, env):
    selected = select_image(asset_set)
    if selected is None:
        return None
    source, density = selected
    key = asset_set.name.removesuffix(".imageset")
    if source.suffix.lower() == ".svg":
        target = output / f"{key}.png"
        result = subprocess.run(
            ["inkscape", "--export-area-page", "--export-dpi=288",
             f"--export-filename={target}", str(source)],
            env=env, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE,
        )
        if not target.is_file() or target.stat().st_size == 0:
            raise RuntimeError(f"Inkscape failed to export {source}: {result.stderr.decode(errors='replace')}")
        density = 480
    else:
        target = output / (key + source.suffix.lower())
        shutil.copyfile(source, target)
    return f"{key}\timages/{target.name}\t{density}"


def import_clip(source, target):
    if source.name == "my-vibe-shader.mp4":
        subprocess.run([
            "ffmpeg", "-nostdin", "-loglevel", "error", "-y", "-threads", "1", "-i", str(source),
            "-an", "-vf", "scale=480:480:flags=lanczos,fps=15", "-c:v", "libx264", "-threads", "1",
            "-preset", "medium", "-crf", "18", "-profile:v", "baseline", "-pix_fmt", "yuv420p",
            "-movflags", "+faststart", str(target),
        ], check=True)
        return
    if source.suffix == target.suffix:
        shutil.copyfile(source, target)
        return

    # QuickTime HEVC previews become Android-supported AVC MP4. The SVG/poster
    # assets remain unchanged and serve as the fallback for unavailable codecs.
    subprocess.run(
        ["ffmpeg", "-nostdin", "-loglevel", "error", "-y", "-threads", "1",
         "-i", str(source), "-map", "0:v:0", "-c:v", "libx264", "-threads", "2",
         "-crf", "15", "-preset", "medium", "-pix_fmt", "yuv420p",
         "-movflags", "+faststart", str(target)], check=True,
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reference", type=Path)
    args = parser.parse_args()
    reference = args.reference.resolve()
    target = Path(__file__).resolve().parents[1] / "app/src/main"
    revision = subprocess.check_output(
        ["git", "-C", str(reference), "rev-parse", "HEAD"], text=True
    ).strip()
    if revision != REFERENCE:
        parser.error(f"expected {REFERENCE}, got {revision}")

    source = reference / "PlusProtoApp"
    catalog = source / "Assets.xcassets"
    with tempfile.TemporaryDirectory(prefix="yaps-ios-visuals-") as temp:
        stage = Path(temp)
        visuals = stage / "ios_visual"
        images = visuals / "images"
        fonts = visuals / "fonts"
        clips = stage / "clips"
        for directory in (images, fonts, clips):
            directory.mkdir(parents=True)

        env = os.environ.copy()
        env["INKSCAPE_PROFILE_DIR"] = str(stage / "inkscape")
        # Xcode ignores the unregistered shelfTopIcon folder at this revision.
        asset_sets = sorted(asset for asset in catalog.glob("*.imageset")
                            if (asset / "Contents.json").is_file())
        with ThreadPoolExecutor(max_workers=4) as pool:
            exported = list(pool.map(lambda asset: import_image(asset, images, env), asset_sets))
        index = []
        for asset, entry in zip(asset_sets, exported):
            if entry is None:
                print(f"Ignored {asset.name}: its catalog references unavailable files.")
            else:
                index.append(entry)
        (visuals / "index.tsv").write_text("\n".join(index) + "\n", encoding="utf-8")

        for original, name in BUNDLED_FONTS.items():
            shutil.copyfile(source / "Fonts" / original, fonts / name)
        for original, name in CLIPS.items():
            import_clip(source / "Videos" / original, clips / name)

        shutil.copytree(visuals, target / "assets/ios_visual", dirs_exist_ok=True)
        shutil.copytree(clips, target / "assets/media/ios", dirs_exist_ok=True)
        drawable = target / "res/drawable-nodpi"
        drawable.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(catalog / "AppIcon.appiconset/AppIcon.png", drawable / "ios_app_icon.png")

    print(f"Imported {len(index)} image sets, {len(BUNDLED_FONTS)} fonts and {len(CLIPS)} clips.")


if __name__ == "__main__":
    main()
