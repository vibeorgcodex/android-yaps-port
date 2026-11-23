"""Rasterize a self-contained SVG shape from an owner-supplied local export."""
import math
import os
from pathlib import Path
import re
import subprocess
from xml.etree import ElementTree


class ShapeError(ValueError):
    pass


_SVG = 'http://www.w3.org/2000/svg'
_XLINK = 'http://www.w3.org/1999/xlink'
_TAGS = set(('svg g defs path rect circle ellipse polygon polyline line clipPath mask '
             'linearGradient radialGradient stop filter feFlood feColorMatrix feBlend feOffset '
             'feGaussianBlur feComposite feMerge feMergeNode').split())
_ATTRS = set(('id x y width height viewBox preserveAspectRatio transform d points rx ry cx cy r fx fy '
              'x1 x2 y1 y2 gradientTransform gradientUnits spreadMethod offset filterUnits primitiveUnits '
              'clipPathUnits maskUnits maskContentUnits in in2 result type values mode dx dy stdDeviation '
              'operator k1 k2 k3 k4').split())
_STYLES = set(('fill fill-opacity fill-rule stroke stroke-width stroke-opacity stroke-linecap '
               'stroke-linejoin stroke-dasharray stroke-dashoffset stroke-miterlimit opacity color '
               'stop-color stop-opacity flood-color flood-opacity color-interpolation-filters '
               'mix-blend-mode clip-path clip-rule mask mask-type filter').split())
_ID = r'[A-Za-z_][A-Za-z_0-9.:-]*'
_LOCAL_URL = re.compile(r'url\(\s*#(' + _ID + r')\s*\)', re.I)
_FUNCTIONS = {'rgb', 'rgba', 'hsl', 'hsla', 'color', 'matrix', 'translate', 'scale', 'rotate', 'skewx', 'skewy'}
ElementTree.register_namespace('', _SVG)
ElementTree.register_namespace('xlink', _XLINK)


def _value(name, value, references):
    value = value.strip()
    ref = _LOCAL_URL.fullmatch(value)
    if ref and name in {'fill', 'stroke', 'mask', 'clip-path', 'filter'}:
        references.add(ref.group(1))
        return
    # No CSS escapes, CSS imports, stylesheet variables, protocols or embedded documents.
    functions = {fn.lower() for fn in re.findall(r'([A-Za-z-]+)\s*\(', value)}
    if not re.fullmatch(r'[A-Za-z0-9_#.,\s%()+=-]+', value) or not functions <= _FUNCTIONS:
        raise ShapeError('SVG shape contains an unsupported attribute value or external reference')


def _parse(source):
    try:
        xml = source.decode('utf-8-sig')
        # ElementTree can ignore a processing instruction. Reject it before parsing
        # so the renderer receives only the supported drawing, never an outer document.
        xml = re.sub(r'^\s*<\?xml\s+[^?]*\?>', '', xml, count=1)
        if re.search(r'<!(?:DOCTYPE|ENTITY)\b|<\?', xml, re.I):
            raise ShapeError('SVG shape must not declare entities, external documents or scripts')
        root = ElementTree.fromstring(xml)
    except (UnicodeError, ElementTree.ParseError):
        raise ShapeError('Invalid local SVG shape') from None
    if root.tag != '{' + _SVG + '}svg':
        raise ShapeError('Expected an SVG drawing from the local export')
    ids, refs = set(), set()
    for node in root.iter():
        if not node.tag.startswith('{' + _SVG + '}') or node.tag.split('}')[-1] not in _TAGS:
            raise ShapeError('SVG shape contains an unsupported element')
        if (node.text or '').strip() or (node.tail or '').strip():
            raise ShapeError('SVG shape contains content outside the drawing')
        for name, value in node.attrib.items():
            if name == 'style':
                for directive in value.split(';'):
                    if not directive.strip():
                        continue
                    key, _, arg = directive.partition(':')
                    if key.strip() not in _STYLES:
                        raise ShapeError('SVG shape contains an unsupported style declaration')
                    _value(key.strip(), arg, refs)
            elif name in ('href', '{' + _XLINK + '}href'):
                if node.tag.split('}')[-1] not in ('linearGradient', 'radialGradient') or not re.fullmatch('#' + _ID, value):
                    raise ShapeError('SVG shape contains a nonlocal reference')
                refs.add(value[1:])
            elif name == 'id':
                if not re.fullmatch(_ID, value) or value in ids:
                    raise ShapeError('Invalid or duplicate SVG shape identifier')
                ids.add(value)
            elif name in _ATTRS | _STYLES:
                _value(name, value, refs)
            else:
                raise ShapeError('SVG shape contains an unsupported attribute')
    if not refs <= ids:
        raise ShapeError('A referenced SVG gradient, clip, mask or filter is missing')
    try:
        view_box = [float(value) for value in re.split(r'[,\s]+', root.get('viewBox', '').strip()) if value]
        if view_box:
            left, top, width, height = view_box
        else:
            left, top = 0, 0
            width = float(root.get('width', '').removesuffix('px'))
            height = float(root.get('height', '').removesuffix('px'))
        if not all(map(math.isfinite, (left, top, width, height))) or min(width, height) <= 0:
            raise ValueError
    except (ValueError, OverflowError):
        raise ShapeError('SVG shape must declare a finite positive viewport') from None
    width_px = max(1, round(640 * (width / max(width, height))))
    height_px = max(1, round(640 * (height / max(width, height))))
    return ElementTree.tostring(root, encoding='utf-8'), width_px, height_px


def rasterize_shape(path):
    """Replace the staging file with a 640-pixel transparent Android PNG."""
    drawing, width, height = _parse(Path(path).read_bytes())
    args = ['ffmpeg', '-nostdin', '-hide_banner', '-loglevel', 'error',
            '-protocol_whitelist', 'pipe', '-c:v', 'librsvg', '-width', str(width), '-height', str(height),
            '-f', 'image2pipe', '-frame_size', str(len(drawing)), '-i', 'pipe:0',
            '-frames:v', '1', '-c:v', 'png', '-pix_fmt', 'rgba', '-threads', '1', '-f', 'image2pipe', 'pipe:1']
    try:
        with Path(path).open('wb') as png:
            result = subprocess.run(args, input=drawing, stdout=png, stderr=subprocess.PIPE,
                                    env={**os.environ, 'RAYON_NUM_THREADS': '2'}, timeout=120)
    except (FileNotFoundError, subprocess.TimeoutExpired):
        raise ShapeError('SVG rasterization requires FFmpeg with librsvg and a completed render') from None
    if result.returncode:
        raise ShapeError('Could not render the local SVG with FFmpeg/librsvg')
