"""Extract only anonymous, explicitly placed book cover responses from a local HAR."""
import argparse
import base64
import hashlib
import json
from pathlib import Path
import re
from urllib.parse import parse_qsl, urlsplit

MAX_COVER_BYTES = 12 * 1024 * 1024
PRIVATE = re.compile(r'auth|cookie|secret|signat|session|token|uid|login|passport|ticket|credential|api[_-]?key', re.I)


def anonymous_url(url):
    if not isinstance(url, str):
        return False
    try:
        parsed = urlsplit(url)
        return bool(parsed.scheme == 'https' and parsed.hostname and not parsed.fragment and parsed.username is None
                    and parsed.password is None and not any(PRIVATE.search(k) for k, _ in parse_qsl(parsed.query)))
    except ValueError:
        return False


def cover_map(capture, resources, target):
    urls = {row['cover'] for row in json.loads(resources.read_bytes()) if anonymous_url(row.get('cover'))}
    entries = json.loads(capture.read_text(encoding='utf-8-sig'))['log']['entries']
    target.parent.mkdir(parents=True, exist_ok=True)
    links = {}
    for entry in entries:
        request, response = entry.get('request', {}), entry.get('response', {})
        url = request.get('url')
        if url not in urls or request.get('method') != 'GET' or response.get('status') != 200:
            continue
        if any(part.get('cookies') or any(PRIVATE.search(str(h.get('name', ''))) for h in part.get('headers', []))
               for part in (request, response)):
            continue
        content = response.get('content', {})
        body = content.get('text')
        mime = str(content.get('mimeType', '')).partition(';')[0].strip().lower()
        if not mime.startswith('image/') or not isinstance(body, str) or not body:
            continue
        if content.get('encoding') == 'base64':
            if len(body) > 4 * ((MAX_COVER_BYTES + 2) // 3):
                continue
            try:
                raw = base64.b64decode(body, validate=True)
            except ValueError:
                continue
        elif mime == 'image/svg+xml' and not content.get('encoding') and len(body) <= MAX_COVER_BYTES:
            raw = body.encode('utf-8')
        else:
            continue
        if not raw or len(raw) > MAX_COVER_BYTES:
            continue
        name = hashlib.sha256(raw).hexdigest() + '.image'
        if url in links and links[url] != name:
            raise ValueError('Different captured images for one cover; select a single public session')
        destination = target.parent / name
        if not destination.exists():
            destination.write_bytes(raw)
        links[url] = name
    target.write_text(json.dumps(links), encoding='utf-8')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('har', 'resources', 'output'):
        parser.add_argument('--' + name, type=Path, required=True)
    args = parser.parse_args()
    try:
        cover_map(args.har, args.resources, args.output)
    except (OSError, TypeError, ValueError, KeyError) as error:
        parser.exit(1, 'Could not read anonymous cover responses (' + type(error).__name__ + ')\n')
