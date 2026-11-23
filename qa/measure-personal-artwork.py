#!/usr/bin/env python3
"""Measure artwork before and after the personal importer; emit only sizes and quality signals."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import tempfile

from PIL import Image, ImageChops, features

from test_android_artwork import lettering, synthetic_photo
from android_artwork import optimize_image
from personal_assets import PersonalAssets
from personal_shape import rasterize_shape


def measure(directory, shapes):
    store = PersonalAssets(directory / 'pack')
    photo = synthetic_photo()
    photo.save(directory/'poster.jpg', quality=99, subsampling=0)
    photo.convert('RGBA').save(directory/'backdrop.png')
    lettering().save(directory/'lettering.png')
    Image.new('RGB', (11, 17), (123, 47, 65)).save(directory/'small.png')
    lettering().save(directory/'motion.gif', save_all=True, duration=[80,160], loop=2,
                     append_images=[lettering().transpose(Image.Transpose.FLIP_LEFT_RIGHT)])
    files = [('photo-jpeg','poster.jpg'),('opaque-photo-png','backdrop.png'),('transparent-lettering','lettering.png'),
             ('small-cover','small.png'),('animated-artwork','motion.gif')]
    if shapes:
        for n, key in enumerate(('rock-glacier.svg','punk-coral.svg','metal-turquoise.svg'),1):
            name = f'form-{n}.svg'
            shutil.copyfile(shapes/key, directory/name)
            files.append((f'local-gradient-shape-{n}', name))
    rows = []
    for label, name in files:
        source = directory/name
        original = source
        if source.suffix == '.svg':
            original = directory/(source.stem+'.png')
            shutil.copyfile(source, original)
            rasterize_shape(original)
        encoded = directory/'direct.out'
        result = optimize_image(original, encoded)
        digest = hashlib.sha256(source.read_bytes()).hexdigest()
        uri = store.materialize(name, 'image', directory, expected_sha256=digest)
        actual = store.directory / uri.rsplit('/',1)[1]
        if encoded.read_bytes() != actual.read_bytes():
            raise ValueError('Personal materializer and codec disagree')
        if actual.stem != hashlib.sha256(actual.read_bytes()).hexdigest():
            raise ValueError('Personal image URI is not its output hash')
        # Check all decoded pixels independently from the encoder scoring function.
        with Image.open(original) as a, Image.open(actual) as b:
            if a.size != b.size or getattr(a,'n_frames',1) != getattr(b,'n_frames',1):
                raise ValueError('The output lost dimensions or frames')
            delta = ImageChops.difference(a.convert('RGBA'),b.convert('RGBA')).getextrema()
            rows.append({'kind':label, 'source_bytes':source.stat().st_size,
                         'encoder_input_bytes':result.source_bytes, 'output_bytes':result.output_bytes,
                         'encoding':result.encoding, 'dimensions':list(a.size), 'frames':getattr(a,'n_frames',1),
                         'ssim':round(result.ssim,6),'max_color_error':max(ext[1] for ext in delta[:3]),
                         'max_alpha_error':delta[3][1]})
    return {'webp_version':features.version('webp'),'scope':'synthetic images and optional locally provided shapes',
            'artwork':store.artwork_report, 'images':rows}


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--shapes',type=Path,help='optional provided SVG kit directory')
    p.add_argument('--output',required=True,type=Path)
    args=p.parse_args()
    with tempfile.TemporaryDirectory() as directory:
        report=measure(Path(directory),args.shapes)
    args.output.parent.mkdir(exist_ok=True,parents=True)
    args.output.write_text(json.dumps(report,indent=2)+'\n')
    print(json.dumps(report['artwork']))
