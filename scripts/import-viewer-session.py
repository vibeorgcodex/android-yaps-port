#!/usr/bin/env python3
"""Prepare a private, portable folder from an owner's saved viewer responses; makes no network requests."""
import argparse
import base64
from collections import Counter, defaultdict
import hashlib
import ipaddress
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import tempfile
from urllib.parse import parse_qs, parse_qsl, unquote, urlsplit

from kinopoisk_ott import VIEWER, load_ott_html
import personal_bookmate
from personal_ebook import EPUB_TYPES, FB2_TYPES, convert as convert_ebook
import personal_kinopoisk as kp

ROOT = Path(__file__).resolve().parents[1]
BOOK_HOST = 'ichwill.bookmate.stable.mediapers.yandex.net'
BOOK_PATHS = {'/api-v1/recommendations': 'books', '/api-v1/audio-recommendations': 'audiobooks'}
ASSET_FIELDS = ('image', 'media', 'cinemaLogo', 'cinemaBackdrop')
SAFE_QUERY = {'w', 'h', 'width', 'height', 'size', 'quality', 'format', 'fit', 'crop', 'auto', 'q'}
MAX_BODY = 192 * 1024 * 1024


class CaptureProblem(ValueError):
    """A safe diagnostic containing no source URL, titles or credentials."""


def load_json(path):
    with path.open(encoding='utf-8-sig') as f:
        return json.load(f, object_pairs_hook=kp.distinct_keys)


def owners(obj):
    if not isinstance(obj, dict):
        return set()
    declared = [obj[k] for k in ('ownerUid', 'ownerPuid', 'puid', 'yandexUid', 'uid') if k in obj]
    for key in ('owner', 'user', 'account'):
        record = obj.get(key)
        if isinstance(record, dict):
            declared.extend(record[k] for k in ('puid', 'yandexUid', 'ownerUid') if k in record)
            if key == 'owner' and 'uid' in record:
                declared.append(record['uid'])
    return {str(value) for value in declared}


def url_claims(url):
    query = parse_qs(urlsplit(url).query, keep_blank_values=True)
    return {v.removeprefix('p:') for k, values in query.items()
            if k.lower() in ('uid', 'puid', 'owneruid', 'yandexuid') for v in values}


def route(url, service):
    link = urlsplit(url)
    if link.scheme not in ('http', 'https') or link.username is not None or link.password is not None or link.fragment:
        return None
    if service == 'kinopoisk' and link.netloc == VIEWER and link.path == '/data_v3':
        return 'cinema'
    if service == 'bookmate' and link.netloc == BOOK_HOST:
        return BOOK_PATHS.get(link.path)
    return None


def has_viewer_origin(url, service):
    parts = urlsplit(url)
    return parts.scheme in ('http', 'https') and parts.netloc == (VIEWER if service == 'kinopoisk' else BOOK_HOST)


def bytes_from_content(content, limit):
    value = content.get('text')
    if not isinstance(value, str) or len(value) > limit * 1.4:
        return None
    if content.get('encoding') == 'base64':
        try:
            body = base64.b64decode(value, validate=True)
        except ValueError:
            return None
    elif content.get('encoding') in (None, ''):
        body = value.encode('utf-8')
    else:
        return None
    return body if 0 < len(body) <= limit else None


def normalize_saved(service, payload, uid, base, branch=None):
    if service == 'bookmate':
        if branch:
            payload = {'ownerUid': uid, branch: payload}
        return personal_bookmate.normalize(payload, uid)
    if isinstance(payload, dict) and 'shelves' not in payload and 'cinema' not in payload:
        for key in ('data', 'result'):
            nested = payload.get(key)
            if isinstance(nested, dict) and ('shelves' in nested or 'cinema' in nested):
                if owners(nested) - {uid}:
                    raise ValueError('A nested response belongs to a different account')
                payload = nested
                break
    if isinstance(payload, list):
        payload = {'shelves': payload}
    if not isinstance(payload, dict):
        raise ValueError('Unsupported Kinopoisk response shape')
    return kp.normalize(dict(payload, ownerUid=uid), uid, asset_root=base,
                        allow_temporary_media=True, defer_media_validation=True)


def har_records(har, service, uid, base, counts):
    entries = har.get('log', {}).get('entries')
    if not isinstance(entries, list):
        raise ValueError('Expected a HAR log with its response entries')
    # A tab-level UID may bind UID-less requests only when an actual owned document was
    # observed on that page and there is no sign the tab also displayed another account.
    documents, observed = defaultdict(set), defaultdict(set)
    for entry in entries:
        req = entry.get('request', {})
        url = req.get('url', '')
        if not has_viewer_origin(url, service) or not entry.get('pageref'):
            continue
        ids = url_claims(url)
        page = entry['pageref']
        observed[page].update(ids)
        if (entry.get('_resourceType') == 'document' and req.get('method') == 'GET'
                and entry.get('response', {}).get('status') == 200):
            documents[page].update(ids)
    candidates = []
    seen = set()
    for entry in entries:
        req, resp = entry.get('request', {}), entry.get('response', {})
        url = req.get('url', '')
        branch = route(url, service)
        if not branch or req.get('method') != 'GET':
            continue
        ids = url_claims(url)
        if ids - {uid}:
            counts['foreignOrUnboundResponses'] += 1
            continue
        if resp.get('status') != 200:
            counts['unsuccessfulResponses'] += 1
            continue
        raw = bytes_from_content(resp.get('content', {}), 32 * 1024 * 1024)
        if not raw:
            counts['missingResponseBodies'] += 1
            continue
        try:
            payload = json.loads(raw.decode('utf-8-sig'), object_pairs_hook=kp.distinct_keys)
        except (ValueError, UnicodeError):
            counts['unrecognizedResponses'] += 1
            continue
        body_owners = owners(payload)
        page = entry.get('pageref')
        if page:
            observed[page].update(body_owners)
        candidates.append((page, ids, body_owners, branch, url, hashlib.sha256(raw).digest(), payload))
    records = []
    pages = set()
    for page, ids, body_owners, branch, url, digest, payload in candidates:
        tab_owned = bool(page) and documents[page] == observed[page] == {uid}
        if body_owners - {uid} or not (uid in ids or uid in body_owners or tab_owned):
            counts['foreignOrUnboundResponses'] += 1
            continue
        try:
            record = normalize_saved(service, payload, uid, base, branch)
        except ValueError:
            counts['unrecognizedResponses'] += 1
            continue
        pages.add(page)
        if (url, digest) in seen:
            counts['repeatResponseCaptures'] += 1
            continue
        seen.add((url, digest))
        records.append(record)
        counts['acceptedResponses'] += 1
    if not candidates and not any(route(e.get('request', {}).get('url', ''), service) for e in entries):
        counts['filesWithoutRecognizedViewerRoutes'] += 1
    # Capture media only from pages that supplied accepted data, including HARs with
    # no page IDs. An explicitly conflicting page cannot contribute media bodies.
    pages = {p for p in pages if not p or not (observed[p] - {uid})}
    return records, [e for e in entries if e.get('pageref') in pages]



def media_kind(tile, field):
    if field != 'media':
        return 'image'
    if tile['type'] == 'book':
        return 'text'
    if tile['type'] == 'audiobook':
        return 'audio'
    return 'video'


def public_reference(value):
    parts = urlsplit(value)
    host = (parts.hostname or '').rstrip('.').lower()
    try:
        public_host = ipaddress.ip_address(host).is_global
    except ValueError:
        public_host = '.' in host and not host.endswith(('.local', '.internal', '.localhost', '.yandex-team.ru', '.mediapers.yandex.net'))
    return (parts.scheme == 'https' and public_host and parts.username is None and parts.password is None
            and not parts.fragment and not re.search(r'/(?:token|oauth|ticket|session|sign(?:ature)?)/', parts.path, re.I)
            and all(k.lower() in SAFE_QUERY for k, _ in parse_qsl(parts.query, keep_blank_values=True)))


def safe_local(ref, base):
    decoded = unquote(ref)
    name = PurePosixPath(decoded)
    if (name.is_absolute() or '..' in name.parts or not name.parts
            or any(c in decoded for c in ('\\', ':', '?', '#', '\x00'))):
        return None
    path = (base / name).resolve()
    return path if path.is_relative_to(base) and path.is_file() else None


class CaptureAssets:
    def __init__(self, out):
        self.out, self.bodies, self.resolved = out, {}, {}
        self.mime = {}
        self.stats = Counter()
        self.temp = out / '.captured-asset'
        (out / 'assets').mkdir()

    def index(self, entries, needed):
        for entry in entries:
            req, resp = entry.get('request', {}), entry.get('response', {})
            url = req.get('url', '')
            if req.get('method') != 'GET' or url not in needed or resp.get('status') != 200:
                continue
            content = resp.get('content', {})
            mime = content.get('mimeType', '').split(';')[0].lower()
            if not (mime.startswith(('image/', 'video/', 'audio/'))
                    or mime in EPUB_TYPES | FB2_TYPES | {'text/plain', 'application/octet-stream'}):
                continue
            b = bytes_from_content(content, MAX_BODY)
            if b is not None:
                if url in self.bodies and self.bodies[url] != b:
                    self.bodies[url] = None
                    self.stats['conflictingCapturedAssets'] += 1
                else:
                    self.bodies[url] = b
                    self.mime[url] = mime

    def reference(self, value, base, kind):
        token = (base, value, kind)
        if token in self.resolved:
            return self.resolved[token]
        remote = bool(urlsplit(value).scheme)
        source = None if remote else safe_local(value, base)
        body = self.bodies.get(value) if remote else None
        clean = None
        if source or body is not None:
            # Reuse the packager's image decoder, media container/stream checks and text checks.
            from personal_assets import _extension
            try:
                if source:
                    if source.stat().st_size > MAX_BODY:
                        raise ValueError('Asset is too large')
                    shutil.copyfile(source, self.temp)
                else:
                    self.temp.write_bytes(body)
                if kind == 'text':
                    converted = convert_ebook(self.temp, MAX_BODY)
                    declared = self.mime.get(value)
                    expected = 'epub' if declared in EPUB_TYPES else 'fb2' if declared in FB2_TYPES else None
                    if expected and (not converted or converted[0] != expected):
                        raise ValueError('Captured ebook format differs from its media type')
                    if converted:
                        self.temp.write_bytes(converted[1])
                ext = _extension(self.temp, kind)
                with self.temp.open('rb') as f:
                    digest = hashlib.file_digest(f, 'sha256').hexdigest()
                clean = f'assets/{digest}.{ext}'
                self.temp.replace(self.out / clean)
                self.stats['localAssetReferences'] += 1
            except (OSError, ValueError, RuntimeError, subprocess.SubprocessError):
                self.stats['unusableAssetReferences'] += 1
            finally:
                self.temp.unlink(missing_ok=True)
        if not clean and remote and public_reference(value):
            clean = value
            self.stats['publicLinksWithoutBody'] += 1
        elif not clean:
            self.stats['missingOrPrivateAssetReferences'] += 1
        self.resolved[token] = clean
        return clean


def export(owner_file, requests, output):
    uid = kp.owner(load_json(owner_file).get('ownerUid'))
    output = Path(output).resolve()
    if output.exists():
        raise ValueError('Choose a new, empty destination path')
    if output.is_relative_to(ROOT) and subprocess.run(['git', '-C', str(ROOT), 'check-ignore', '-q', '--', str(output)],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode:
        raise ValueError('The private destination must be outside Git or in its ignored build directory')
    output.parent.mkdir(parents=True, exist_ok=True)
    stage = Path(tempfile.mkdtemp(prefix='.viewer-session-', dir=output.parent))
    counts = Counter()
    collected, captures = defaultdict(list), []
    try:
        for service, files in requests.items():
            for file in files:
                path, branch = file if isinstance(file, tuple) else (file, None)
                path = Path(path).resolve()
                if path.suffix.lower() in ('.html', '.htm') and service == 'kinopoisk':
                    results = [load_ott_html(path, uid)]
                    counts['acceptedResponses'] += 1
                else:
                    data = load_json(path)
                    if isinstance(data, dict) and 'log' in data:
                        results, accepted_entries = har_records(data, service, uid, path.parent, counts)
                        captures.append(accepted_entries)
                    else:
                        if owners(data) != {uid}:
                            raise CaptureProblem('Saved JSON lacks a matching owner. Use its browser capture with observed owner identity.')
                        results = [normalize_saved(service, data, uid, path.parent, branch)]
                        counts['acceptedResponses'] += 1
                for value in results:
                    collected[service].append((value, path.parent))
        if not collected:
            raise CaptureProblem('No owner-bound shelf responses were recognized. Capture diagnostics: ' + json.dumps(dict(counts)))
        assets = CaptureAssets(stage)
        needed = {t[k] for groups in collected.values() for record, base in groups for shelves in record.values()
                  for shelf in shelves for t in shelf['items'] for k in ASSET_FIELDS if t.get(k)}
        for records in captures:
            assets.index(records, needed)
        for service, groups in collected.items():
            out = {'ownerUid': uid}
            for group, base in groups:
                for name, shelves in group.items():
                    out.setdefault(name, []).extend(shelves)
                    counts[service + 'Shelves'] += len(shelves)
                    for shelf in shelves:
                        counts[service + 'Items'] += len(shelf['items'])
                        for tile in shelf['items']:
                            if service == 'bookmate' and not public_reference(tile.get('url', '')):
                                slug = tile['id'].removeprefix('yb-')
                                tile['url'] = f'https://books.yandex.ru/{name}/{slug}/'
                            for field in ASSET_FIELDS:
                                if tile.get(field):
                                    clean = assets.reference(tile[field], base, media_kind(tile, field))
                                    if clean:
                                        tile[field] = clean
                                    else:
                                        tile.pop(field)
                            if not tile.get('image'):
                                counts['cardsWithoutCover'] += 1
                            if tile['type'] not in ('ott-collection', 'ott-showcase', 'ott-channel') and not tile.get('media'):
                                counts['titlesWithoutMedia'] += 1
            (stage / (service + '.json')).write_text(json.dumps(out, ensure_ascii=False, separators=(',', ':')), encoding='utf-8')
        counts.update(assets.stats)
        counts['localAssetFiles'] = len(list((stage / 'assets').iterdir()))
        status = {'scope':'observed-responses-only', 'counts':dict(counts),
                  'servicesWithoutAcceptedResponses':[s for s, f in requests.items() if f and not collected.get(s)]}
        (stage / 'capture-report.json').write_text(json.dumps(status, indent=2))
        for path in stage.rglob('*'):
            path.chmod(0o700 if path.is_dir() else 0o600)
        stage.rename(output)
        return status
    finally:
        if stage.exists():
            shutil.rmtree(stage)


def main():
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument('--owner', required=True, type=Path, help='local JSON declaring ownerUid')
    args.add_argument('--output', required=True, type=Path, help='new destination directory')
    args.add_argument('--kinopoisk', action='append', default=[], type=Path, help='saved OTT page, owner export JSON or sanitized HAR')
    args.add_argument('--bookmate', action='append', default=[], type=Path, help='owner export JSON or sanitized recommendation HAR')
    args.add_argument('--books-json', action='append', default=[], type=Path, help='saved, owner-identified /recommendations JSON')
    args.add_argument('--audiobooks-json', action='append', default=[], type=Path, help='saved, owner-identified /audio-recommendations JSON')
    opt = args.parse_args()
    book_inputs = opt.bookmate + [(p, 'books') for p in opt.books_json] + [(p, 'audiobooks') for p in opt.audiobooks_json]
    try:
        status = export(opt.owner, {'kinopoisk':opt.kinopoisk, 'bookmate':book_inputs}, opt.output)
    except CaptureProblem as error:
        args.exit(2, str(error) + '\n')
    except OSError:
        args.exit(2, 'Cannot read the local source or write the private destination.\n')
    except (ValueError, TypeError, KeyError, AttributeError):
        # Never echo a raw JSON exception origin, URL, body, cookie or arbitrary provider text.
        args.exit(2, 'No export produced. Verify owner evidence, file formats and destination.\n')
    print(json.dumps(status, ensure_ascii=False))


if __name__ == '__main__':
    main()
