#!/usr/bin/env python3
"""Compare corresponding static artwork in two signed APKs, including content-addressed stock assets."""
import argparse
from collections import Counter
import csv
import hashlib
import io
import json
import math
import os
from pathlib import Path
import re
import shutil
import subprocess
from zipfile import ZipFile

import numpy as np
from PIL import Image, ImageChops, ImageDraw, ImageFont, ImageOps

FORMATS = {'.png', '.jpg', '.jpeg', '.webp', '.gif', '.bmp', '.avif', '.heic', '.heif'}
# Includes a saturated photograph, fine print, transparent lettering and soft alpha edges.
SAMPLES = {
    'assets/ios_visual/images/promoHQMonetochkaArtist.png': 'Largest photo PNG',
    'assets/ios_visual/images/shelfArtistPrince.png': 'Portrait and soft edges',
    'assets/ios_visual/images/shelfBookNinth.png': 'Printed book jacket',
    'assets/ios_visual/images/shelfBookAtomic.png': 'Small cover lettering',
    'assets/ios_visual/images/promoArtistWaveColor7.png': 'Translucent station layer',
    'assets/ios_visual/waves/8287582.webp': 'Artist cutout (existing WebP)',
    'assets/ios_visual/promo/5283168-logo.png': 'Film title lettering',
    'assets/ios_visual/images/tabGlyphBooks.png': 'Small navigation glyph',
    'assets/ios_visual/cinema/328.webp': 'Film poster (existing WebP)',
    'res/drawable/ios_app_icon': 'Launcher artwork',
}
MIN_SSIM = .99
MAX_CHANNEL_MAE = 2.0
MAX_EDGE_P95 = 8


def file_sha(path):
    with path.open('rb') as src:
        return hashlib.file_digest(src, 'sha256').hexdigest()


def raster_set(apk):
    hashes = sorted(hashlib.sha256(apk.read(i)).digest() for i in apk.infolist() if raster(i.filename))
    return hashlib.sha256(b''.join(hashes)).hexdigest()


def raster(name):
    return Path(name).suffix.lower() in FORMATS


def kind(name):
    suffix = Path(name).suffix.lower()
    if raster(name):
        return 'raster'
    if suffix in {'.mp4', '.m4a', '.mp3', '.aac', '.ogg', '.wav', '.webm'}:
        return 'audioVideo'
    if suffix in {'.otf', '.ttf', '.woff2'}:
        return 'fonts'
    if suffix == '.dex':
        return 'dex'
    return 'other'


def aapt_command(explicit):
    if explicit:
        return str(explicit)
    for root in (os.environ.get('ANDROID_HOME'), os.environ.get('ANDROID_SDK_ROOT'),
                 str(Path(os.environ.get('YAPS_ANDROID_TOOLCHAIN', '/workspace/.android-yaps-toolchain')) / 'sdk')):
        if root:
            found = sorted(Path(root).glob('build-tools/*/aapt2'))
            if found:
                return str(found[-1])
    found = shutil.which('aapt2')
    if not found:
        raise SystemExit('Pass --aapt2 or set ANDROID_HOME to compare Android drawable resource identities.')
    return found


def apk_index(apk, path, aapt):
    entries = apk.infolist()
    breakdown = {}
    for entry in entries:
        stats = breakdown.setdefault(kind(entry.filename), {'files': 0, 'archiveBytes': 0, 'unpackedBytes': 0})
        stats['files'] += 1
        stats['archiveBytes'] += entry.compress_size
        stats['unpackedBytes'] += entry.file_size
    alias = {}
    if 'assets/stock_artwork.tsv' in apk.namelist():
        for line in apk.read('assets/stock_artwork.tsv').decode('utf-8').splitlines():
            if not line.strip() or line.startswith('#'):
                continue
            original, encoded, *_ = line.split('\t')
            if not raster(original):
                continue
            def asset(value):
                return value if value.startswith('assets/') else 'assets/' + value
            alias[asset(original)] = asset(encoded)
    # AAPT2 shortens resource paths differently across releases. Match them by Android resource ID name.
    resources = subprocess.check_output([aapt, 'dump', 'resources', path], text=True)
    key = None
    for line in resources.splitlines():
        if match := re.match(r'\s*resource 0x[0-9a-f]+ (\S+)', line):
            key = 'res/' + match[1]
        elif key and (match := re.search(r'\(([^)]*)\) \(file\) (res/\S+)', line)) and raster(match[2]):
            resource = key if match[1] in ('', 'nodpi') else key + '@' + match[1]
            alias[resource] = match[2]
    physical = {v.filename for v in entries if raster(v.filename)}
    if missing := (set(alias.values()) - physical):
        raise ValueError('Manifest points outside APK: ' + ', '.join(sorted(missing)))
    logical = {name: name for name in sorted(physical - set(alias.values()))}
    logical.update(alias)
    badging = subprocess.check_output([aapt, 'dump', 'badging', path], text=True)
    def meta(pattern):
        return re.search(pattern, badging)[1]
    size = path.stat().st_size
    buckets = Counter()
    for info in entries:
        if raster(info.filename):
            prefix = '/'.join(info.filename.split('/')[:2]) if info.filename.startswith('assets/') else 'res'
            buckets[prefix] += info.compress_size
    return logical, {'apk': path.name, 'sha256': file_sha(path), 'bytes': size,
                     'version': meta(r"versionName='([^']+)'"), 'minSdk': int(meta(r"minSdkVersion:'(\d+)'")),
                     'breakdown': breakdown, 'rasterBytesByDirectory': dict(sorted(buckets.items())),
                     'zipAndSigningOverhead': size - sum(e.compress_size for e in entries)}


def luminance(im):
    return np.asarray(im.convert('L'), dtype=np.float32)


def ssim(first, second):
    # Gaussian-weighted SSIM: 11x11 window, sigma 1.5, population covariance, 8-bit BT.601 Y'.
    if min(first.shape) < 11:
        mx, my = first.mean(), second.mean()
        vx, vy = first.var(), second.var()
        cov = ((first - mx) * (second - my)).mean()
        return float((2*mx*my + 6.5025)*(2*cov + 58.5225) / ((mx*mx+my*my+6.5025)*(vx+vy+58.5225)))
    def blur(x):
        weights = np.exp(-(np.arange(-5, 6, dtype=np.float64)**2) / (2*1.5**2))
        weights = (weights / weights.sum()).astype(np.float32)
        for direction in (0, 1):
            height, width = x.shape
            border = ((5, 5), (0, 0)) if direction == 0 else ((0, 0), (5, 5))
            padded = np.pad(x, border, mode='symmetric')
            filtered = np.zeros_like(x)
            for index, weight in enumerate(weights):
                window = padded[index:index+height, :] if direction == 0 else padded[:, index:index+width]
                filtered += weight * window
            x = filtered
        return x
    a, b = blur(first), blur(second)
    va = np.maximum(blur(first*first) - a*a, 0)
    vb = np.maximum(blur(second*second) - b*b, 0)
    cov = blur(first*second) - a*b
    score = ((2*a*b + 6.5025)*(2*cov + 58.5225)) / ((a*a+b*b+6.5025)*(va+vb+58.5225))
    return float(score[5:-5, 5:-5].mean(dtype=np.float64))


def flatten(im, background):
    bg = Image.new('RGB', im.size, color=(background,)*3)
    bg.paste(im, mask=im.getchannel('A'))
    return bg


def decoded_metrics(a, b):
    alpha = ImageChops.difference(a.getchannel('A'), b.getchannel('A')).getextrema()[1]
    if a.tobytes() == b.tobytes():
        return {'rgbaIdentical': True, 'alphaMax': 0, 'ssim': 1, 'edgeP95': 0, 'channelMAE': 0, 'psnr': None}
    lowest = 1
    edge_p95 = channel_mae = max_mse = 0
    for background in ((0, 255) if a.getchannel('A').getextrema()[0] < 255 or alpha else (0,)):
        left, right = flatten(a, background), flatten(b, background)
        hist = np.array(ImageChops.difference(left, right).histogram(), dtype=np.float64).reshape(3, 256)
        counts = left.width * left.height
        errors = np.arange(256, dtype=np.float64)
        channel_mae = max(channel_mae, float((hist @ errors).max()/counts))
        max_mse = max(max_mse, float((hist @ (errors**2)).sum()/(counts*3)))
        for long_side in (360, 1080):
            # Native pixels are never upscaled. Evaluate thumbnail and full-width phone rendering.
            view = left.copy()
            view.thumbnail((long_side, long_side), Image.Resampling.LANCZOS)
            x, y = luminance(view), luminance(right.resize(view.size, Image.Resampling.LANCZOS))
            lowest = min(lowest, ssim(x, y))
            # High-contrast horizontal/vertical edges cover both fine type and silhouettes.
            edges = np.maximum(np.abs(np.diff(x, axis=0, prepend=x[:1])),
                               np.abs(np.diff(x, axis=1, prepend=x[:, :1]))) >= 20
            if np.any(edges):
                edge_p95 = max(edge_p95, float(np.percentile(np.abs(x - y)[edges], 95)))
    return {'rgbaIdentical': False, 'alphaMax': alpha, 'ssim': round(lowest, 6), 'edgeP95': round(edge_p95, 3),
            'channelMAE': round(channel_mae, 5), 'psnr': round(10*math.log10(255**2/max_mse), 3) if max_mse else None}


def compare(key, before, after, same):
    with Image.open(io.BytesIO(before)) as im, Image.open(io.BytesIO(after)) as converted:
        a = ImageOps.exif_transpose(im).convert('RGBA')
        b = a if same else ImageOps.exif_transpose(converted).convert('RGBA')
        result = {'asset': key, 'beforeFormat': im.format, 'afterFormat': converted.format,
                  'width': b.width, 'height': b.height, 'beforeBytes': len(before), 'afterBytes': len(after),
                  'bytesIdentical': same, 'alphaMin': a.getchannel('A').getextrema()[0]}
        errors = []
        if im.info.get('icc_profile', b'') != converted.info.get('icc_profile', b''):
            errors.append('ICC profile changed')
        if not im.info.get('icc_profile'):
            if abs(im.info.get('gamma', .45455) - converted.info.get('gamma', .45455)) > .0001:
                errors.append('gamma changed')
            srgb = (.3127, .3290, .64, .33, .30, .60, .15, .06)
            chroma_a = im.info.get('chromaticity', srgb)
            chroma_b = converted.info.get('chromaticity', srgb)
            if len(chroma_a) != len(chroma_b) or any(abs(l-r) > .0001 for l,r in zip(chroma_a, chroma_b)):
                errors.append('chromaticity changed')
        if a.size != b.size:
            errors.append('upright dimensions changed')
        if converted.format not in {'PNG', 'JPEG', 'WEBP', 'GIF', 'BMP'}:
            errors.append('format outside API 26 static decoder coverage')
        if getattr(im, 'n_frames', 1) != getattr(converted, 'n_frames', 1):
            errors.append('frame count changed')
        if not same and getattr(im, 'n_frames', 1) != 1:
            errors.append('animation changed; additional frame QA required')
        metrics = ({'rgbaIdentical': True, 'alphaMax': 0, 'ssim': 1, 'edgeP95': 0, 'channelMAE': 0, 'psnr': None}
                   if same else decoded_metrics(a, b) if a.size == b.size else {})
        for name, passed in (('alpha', metrics.get('alphaMax') == 0), ('luma SSIM', metrics.get('ssim',0) >= MIN_SSIM),
                             ('RGB channel MAE', metrics.get('channelMAE',256) <= MAX_CHANNEL_MAE),
                             ('edge p95', metrics.get('edgeP95',256) <= MAX_EDGE_P95)):
            if not passed:
                errors.append(name)
    return {**result, **metrics, 'errors': errors}


def checker(im):
    w, h = im.size
    bg = Image.new('RGB', im.size, '#3b3b3b')
    brush = ImageDraw.Draw(bg)
    for y in range(0,h,12):
        for x in range((y//12%2)*12,w,24):
            brush.rectangle((x,y,x+11,y+11), fill='#656565')
    bg.paste(im, mask=im.getchannel('A'))
    return bg


def panel(raw):
    with Image.open(io.BytesIO(raw)) as im:
        pixels = ImageOps.exif_transpose(im).convert('RGBA')
    view = pixels.copy()
    view.thumbnail((182,132), Image.Resampling.LANCZOS)
    crop = ImageOps.crop(pixels, border=(max(0,(pixels.width-124)//2), max(0,(pixels.height-110)//2),
                                       max(0,(pixels.width-124+1)//2), max(0,(pixels.height-110+1)//2)))
    tile = Image.new('RGB', (326,138), '#232323')
    tile.paste(checker(view), ((186-view.width)//2,(138-view.height)//2))
    tile.paste(checker(crop), (188+(136-crop.width)//2,(138-crop.height)//2))
    return tile


def contact(rows, left, right, ma, mb, path):
    selected = [r for r in rows if r['asset'] in SAMPLES]
    worst = sorted((r for r in rows if not r.get('rgbaIdentical', False)), key=lambda r: (r.get('ssim',0), -r.get('channelMAE',0)))[:2]
    keys = {r['asset'] for r in selected}
    selected += [r for r in worst if r['asset'] not in keys]
    if not selected:
        return
    sheet = Image.new('RGB', (748, 54+len(selected)*168), '#181818')
    draw = ImageDraw.Draw(sheet)
    try:
        font = ImageFont.truetype('DejaVuSans.ttf', 14)
        title = ImageFont.truetype('DejaVuSans.ttf', 19)
    except OSError:
        font = title = ImageFont.load_default()
    draw.text((16,8),'Before', fill='white', font=title)
    draw.text((380,8),'After', fill='white', font=title)
    draw.text((16,33),'Each pair shows a fitted image and a center crop at native 1:1 scale.',fill='#c9c9c9',font=font)
    for i,row in enumerate(selected):
        key = row['asset']
        y = 55+i*168
        title_text = SAMPLES.get(key, 'Lowest full-image SSIM') + '  /  ' + key.rsplit('/',1)[-1]
        draw.text((16,y),title_text,fill='white',font=font)
        sheet.paste(panel(left.read(ma[key])),(16,y+21))
        sheet.paste(panel(right.read(mb[key])),(380,y+21))
    sheet.save(path, format='WEBP', lossless=True, method=4)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--before', type=Path, required=True)
    parser.add_argument('--after', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--aapt2', type=Path)
    parser.add_argument('--flavor', action='append', default=[], nargs=3, metavar=('NAME', 'BEFORE_APK', 'AFTER_APK'),
                        help='Measure another flavor and verify it contains the same raster bytes as the main pair.')
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    tool = aapt_command(args.aapt2)
    with ZipFile(args.before) as left, ZipFile(args.after) as right:
        a, before = apk_index(left, args.before, tool)
        b, after = apk_index(right, args.after, tool)
        before_set, after_set = raster_set(left), raster_set(right)
        added, missing = sorted(b.keys()-a.keys()), sorted(a.keys()-b.keys())
        rows = []
        for key in sorted(a.keys() & b.keys()):
            original, converted = left.read(a[key]), right.read(b[key])
            rows.append(compare(key, original, converted, original == converted))
        contact(rows, left, right, a, b, args.output/'comparison.webp')
    bad = [r['asset'] for r in rows if r['errors']]
    measured = [r for r in rows if 'ssim' in r]
    ordered = sorted(measured, key=lambda r: (r['ssim'], -r['channelMAE']))
    changed = [r for r in rows if not r['bytesIdentical']]
    flavors = {}
    for name, old, new in args.flavor:
        old, new = Path(old), Path(new)
        with ZipFile(old) as left, ZipFile(new) as right:
            old_size, new_size = old.stat().st_size, new.stat().st_size
            flavors[name] = {'beforeSha256': file_sha(old), 'beforeBytes': old_size, 'afterSha256': file_sha(new),
                             'afterBytes': new_size, 'deltaBytes': new_size-old_size,
                             'beforeRasterSetMatches': raster_set(left)==before_set,
                             'afterRasterSetMatches': raster_set(right)==after_set}
    report = {'before': before, 'after': after, 'apkDeltaBytes': after['bytes'] - before['bytes'],
              'logicalAssetsCompared': len(rows), 'physicalImagesBefore': len(set(a.values())),
              'physicalImagesAfter': len(set(b.values())), 'added': added, 'missing': missing,
              'byteChanged': len(changed), 'decodedRGBAIdentical': sum(r.get('rgbaIdentical',False) for r in rows),
              'transparentOrTranslucent': sum(r['alphaMin'] < 255 for r in rows), 'additionalFlavors': flavors,
              'thresholds': {'minimumGaussianLumaSSIM': MIN_SSIM, 'maximumNativeChannelMAE':MAX_CHANNEL_MAE,
                             'maximumEdgeLumaP95': MAX_EDGE_P95, 'maximumNativeAlphaError':0},
              'minimumSSIM': ordered[0]['ssim'] if ordered else None,
              'p05SSIM': round(float(np.percentile([r['ssim'] for r in ordered], 5)),6) if ordered else None,
              'maximumChannelMAE': max((r['channelMAE'] for r in measured), default=None),
              'maximumEdgeP95': max((r['edgeP95'] for r in measured), default=None),
              'maximumAlphaError': max((r['alphaMax'] for r in measured), default=None),
              'minimumPSNRdB': min((r['psnr'] for r in measured if r['psnr'] is not None),default=None),
              'samples': [r for r in rows if r['asset'] in SAMPLES], 'lowestSSIM': ordered[:5], 'failed': bad}
    (args.output/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    if rows:
        with (args.output/'per-asset.tsv').open('w') as stream:
            cols = sorted(set().union(*(r.keys() for r in rows)))
            writer = csv.DictWriter(stream, cols, delimiter='\t', lineterminator='\n')
            writer.writeheader()
            writer.writerows({**r,'errors':', '.join(r['errors'])} for r in rows)
    print(json.dumps({key:report[key] for key in ('apkDeltaBytes','logicalAssetsCompared','byteChanged','decodedRGBAIdentical',
                                                'minimumSSIM','maximumAlphaError','missing','failed')}))
    mismatched_flavors = any(not row['beforeRasterSetMatches'] or not row['afterRasterSetMatches']
                             for row in flavors.values())
    return int(bool(missing or bad or not measured or mismatched_flavors))


if __name__ == '__main__':
    raise SystemExit(main())
