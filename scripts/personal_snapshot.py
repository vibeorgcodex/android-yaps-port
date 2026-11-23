"""Import one portable, closed personal catalog without network or browser data."""
from contextlib import ExitStack, contextmanager
import fcntl
import hashlib
import json
import math
import os
from pathlib import Path
import re
import stat
import tempfile
import zlib

from personal_assets import _extension, _origin
from personal_attachments import AUDIO_TYPES, VIDEO_TYPES
from kinopoisk_ott import TYPES as OTT_TYPES, ott_identity, canonical_film_url
from personal_kinopoisk import public_url


SERVICES = ('cinema', 'books', 'audiobooks', 'music')
_PREFIX = 'asset:///personal/assets/'
_FILE = re.compile(r'([0-9a-f]{64})\.([a-z0-9]{1,6})')
_IMAGES = {'image', 'artistImage', 'waveCutout', 'cinemaLogo', 'cinemaBackdrop'}
_CONTEXT_ART = {'image', 'shapeAsset', 'artworkAsset'}
_ITEM_STRINGS = set('id type title subtitle description altTitle artistId relatedId albumTitle waveBucket waveRim '
                    'audioMime audioKind visualPairId reply replyExpanded replyLink'.split())
_ITEM_TYPES = set('movie series episode video book audiobook artist track album playlist station'.split()) | OTT_TYPES
_DETAILS = {'origin', 'language', 'authoringPolicy', 'styleReferenceId'}
_CONTEXT_STRINGS = set('id title description kind shapeKey colorKey baseColor additionalColor darkAccent '
                       'surfaceColor textColor shapeLabel colorLabel presentation artistId albumId previewTrackId'.split())
_TRACKS = {'introTrackIds', 'previewTrackIds', 'poolTrackIds'}
_EXTENSIONS = {
    'image': set('jpg png webp gif bmp'.split()), 'text': {'txt'},
    'audio': set('m4a mp3 aac ogg flac wav webm mkv amr ac3 eac3 ts mpg avi'.split()),
    'video': set('mp4 webm mkv ts mpg avi ogg'.split()),
}


class SnapshotError(ValueError):
    """Diagnostics omit source data, unknown filenames and unvalidated catalog values."""


def _expect(condition, message):
    if not condition:
        raise SnapshotError(message)


def _object(value, allowed, required=()):
    _expect(isinstance(value, dict), 'Expected a catalog object')
    _expect(set(required) <= value.keys() <= allowed, 'Missing or unexpected personal catalog field')
    return value


def _array(value):
    _expect(isinstance(value, list), 'Expected an ordered catalog array')
    return value


def _string(value):
    _expect(isinstance(value, str) and '\x00' not in value and 'asset:///' not in value, 'Invalid catalog text')
    return value


def _identifier(value):
    _expect(_string(value).strip() and not any(c in value for c in '\r\n\t'), 'Invalid catalog identifier')
    return value


def _number(value):
    _expect(type(value) is int or (type(value) is float and math.isfinite(value)), 'Invalid catalog number')


def _fields(obj, keys, check):
    for k in keys & obj.keys():
        check(obj[k])


def _references(catalog, uid):
    _expect(isinstance(uid, str) and re.fullmatch(r'[0-9]{1,20}', uid), 'Expected an exact account UID as ASCII digits')
    found = {}
    def asset(value, kind):
        if value == '':
            return
        _expect(isinstance(value, str) and value.startswith(_PREFIX), 'Media must reference a local personal asset')
        name = value[len(_PREFIX):]
        match = _FILE.fullmatch(name)
        _expect(match and match[2] in _EXTENSIONS[kind], 'Invalid personal asset address or media extension')
        _expect(found.setdefault(name, kind) == kind, 'One asset has inconsistent media kinds')

    def item(v):
        _object(v, _ITEM_STRINGS | _IMAGES | {'duration', 'durationSeconds', 'audioIsPreview', 'watchableOnKino',
                                              'replyMeta', 'url', 'media', 'textAsset', 'audioSha256', 'mediaSha256', 'bookDetails', 'filmDetails', 'kinopoiskUrl'}, {'id', 'title', 'type'})
        _fields(v, _ITEM_STRINGS, _string)
        if 'kinopoiskUrl' in v:
            _expect(v['type'] == 'ott-title' and canonical_film_url(v['kinopoiskUrl'])
                    and canonical_film_url(v['kinopoiskUrl']) == v['kinopoiskUrl'], 'Invalid linked Kinopoisk catalog identity')
        if 'filmDetails' in v:
            _expect((v['type'] in {'movie','series'} or v.get('kinopoiskUrl')), 'Film facts must belong to a movie or series')
            facts = _object(v['filmDetails'], {'genre','country','age','rating'})
            for key,value in facts.items():
                _expect(bool(_string(value).strip()), 'Missing film fact')
            if 'age' in facts:
                _expect(bool(re.fullmatch(r'(?:[0-9]|1[0-9]|2[01])\+',facts['age'])), 'Invalid age rating')
            if 'rating' in facts:
                _expect(bool(re.fullmatch(r'(?:[0-9][,.][0-9]|10[,.]0)',facts['rating'])), 'Invalid film rating')
        if 'bookDetails' in v:
            _expect(v['type'] in {'book','audiobook'}, 'Only a book edition may have book metadata')
            book=_object(v['bookDetails'], {'uuid','authors','readers','publisher','isbn','pages','age','duration','language','publicationDate'})
            for k,val in book.items():
                if k in {'authors','readers'}:
                    _expect(isinstance(val,list), 'Invalid book contributor list')
                    for person in val:_string(person)
                elif k == 'uuid':
                    _expect(isinstance(val,str) and re.fullmatch(r'[A-Za-z0-9_.-]{1,160}',val), 'Invalid source edition UUID')
                else:_string(val)

        _identifier(v['id'])
        _expect(v['title'].strip() and v['type'] in _ITEM_TYPES, 'Invalid catalog title or media type')
        _fields(v, _IMAGES, lambda x: asset(x, 'image'))
        if 'textAsset' in v:
            _expect(v['type'] == 'book', 'Only a printed book may contain a reader text asset')
            asset(v['textAsset'], 'text')
        if 'media' in v:
            _expect(v['type'] in VIDEO_TYPES | AUDIO_TYPES | {'book'}, 'Media is incompatible with this catalog item type')
            kind = 'video' if v['type'] in VIDEO_TYPES else 'text' if v['type'] == 'book' else 'audio'
            asset(v['media'], kind)
        for key in {'audioSha256', 'mediaSha256'} & v.keys():
            sha = v[key]
            _expect(isinstance(sha, str) and re.fullmatch(r'[0-9A-Fa-f]{64}', sha)
                    and v.get('media', '').startswith(_PREFIX + sha.lower() + '.'),
                    'Declared media SHA-256 disagrees with its local asset address')
        if v['type'] in OTT_TYPES:
            fields = {'id', 'title', 'type', 'url', 'image', 'artistImage', 'subtitle', 'description'}
            if v['type'] == 'ott-title':
                fields.update({'media', 'cinemaLogo', 'cinemaBackdrop', 'mediaSha256', 'kinopoiskUrl'})
                if v.get('kinopoiskUrl'):
                    fields.update({'duration', 'altTitle', 'filmDetails'})
            _object(v, fields)
            if v['type'] == 'ott-collection':
                _expect(not v.get('url') and re.fullmatch(r'ott-collection-[0-9a-f]{24}', v['id']),
                        'Invalid offline OTT collection identity')
            else:
                _expect(isinstance(v.get('url'), str) and ott_identity(v['url']) == (v['type'], v['id']),
                        'OTT title or channel metadata does not match its identity')
        _fields(v, {'duration', 'durationSeconds'}, _number)
        for k in {'audioIsPreview', 'watchableOnKino'} & v.keys():
            _expect(type(v[k]) is bool, 'Invalid catalog flag')
        if 'url' in v and _string(v['url']):
            _origin(public_url(v['url'], 'catalog public metadata URL'))
        if 'replyMeta' in v:
            _fields(_object(v['replyMeta'], _DETAILS), _DETAILS, _string)

    def ids(values):
        for value in _array(values):
            _identifier(value)

    def context(value):
        _object(value, _CONTEXT_STRINGS | _CONTEXT_ART | _TRACKS | {'photoCrop', 'item'})
        _fields(value, _CONTEXT_STRINGS, _string)
        _fields(value, _CONTEXT_ART, lambda x: asset(x, 'image'))
        _fields(value, _TRACKS, ids)
        if 'photoCrop' in value:
            keys = {'x', 'y', 'width', 'height'}
            _fields(_object(value['photoCrop'], keys, keys), keys, _number)
        if 'item' in value:
            item(value['item'])

    required = {'schemaVersion', 'ownerUid', 'shelves', 'stations', 'children'}
    _object(catalog, required | {'displayName', 'musicWave', 'artwork', 'availability', 'publicBookShowcase', 'storefront', 'items'}, required)
    _expect(type(catalog['schemaVersion']) is int and catalog['schemaVersion'] == 1, 'Unsupported personal catalog schema')
    _expect(catalog['ownerUid'] == uid, 'The portable catalog belongs to a different owner')
    _fields(catalog, {'displayName'}, _string)
    if 'artwork' in catalog:
        fields = {'unique_inputs', 'optimized', 'source_bytes', 'encoder_input_bytes', 'encoder_output_bytes'}
        stats = _object(catalog['artwork'], fields, fields)
        _expect(all(type(n) is int and n >= 0 for n in stats.values()), 'Invalid artwork byte counters')
        _expect(stats['optimized'] <= stats['unique_inputs'] and
                stats['encoder_output_bytes'] <= stats['encoder_input_bytes'], 'Invalid artwork savings')
    if 'availability' in catalog:
        availability = _object(catalog['availability'], {'missingMedia'}, {'missingMedia'})
        missing = _object(availability['missingMedia'], {'kinopoisk', 'bookmate', 'music', 'publicBooks'})
        for kinds in missing.values():
            counts = _object(kinds, {'image', 'video', 'audio', 'text'})
            for count in counts.values():
                _expect(type(count) is int and count > 0, 'Invalid unavailable asset count')
    if 'items' in catalog:
        for extra in _array(catalog['items']):
            item(extra)
    if 'storefront' in catalog:
        from personal_storefront import validate
        validate(catalog['storefront'], catalog)
    if 'publicBookShowcase' in catalog:
        from personal_public_books import validate
        validate(catalog['publicBookShowcase'], lambda ref: asset(ref, 'image'))
    _object(catalog['shelves'], set(SERVICES), SERVICES)
    for rows in catalog['shelves'].values():
        for row in _array(rows):
            _object(row, {'title', 'items', 'id', 'ranked'}, {'title', 'items'})
            _expect(_string(row['title']).strip(), 'Missing shelf title')
            _fields(row, {'id'}, _identifier)
            if 'ranked' in row:
                _expect(type(row['ranked']) is bool, 'Invalid ranked shelf flag')
            for entry in _array(row['items']):
                item(entry)
    for entry in _array(catalog['stations']):
        item(entry)
    _expect(isinstance(catalog['children'], dict), 'Invalid catalog children')
    for parent, entries in catalog['children'].items():
        _identifier(parent)
        for entry in _array(entries):
            item(entry)
    if 'musicWave' in catalog:
        wave = _object(catalog['musicWave'], {'mainId', 'contextIds', 'nestedContextIds', 'eligibleByContext', 'contexts'}, {'contexts'})
        _fields(wave, {'mainId'}, _identifier)
        _fields(wave, {'contextIds', 'nestedContextIds'}, ids)
        _expect(isinstance(wave['contexts'], dict), 'Invalid station contexts')
        for key, value in wave['contexts'].items():
            _identifier(key)
            context(value)
            if 'item' in value:
                _expect(value['item']['id'] == key and value['item']['type'] == 'station',
                        'Station context item does not match its identity')
        parents = wave.get('eligibleByContext', {})
        _expect(isinstance(parents, dict), 'Invalid station links')
        for key, value in parents.items():
            _identifier(key)
            ids(value)
    return found


def _distinct(pairs):
    out = {}
    for k, v in pairs:
        _expect(k not in out, 'Duplicate field in personal catalog')
        out[k] = v
    return out


@contextmanager
def _directory(path, parent=None):
    flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
    directory = os.open(path, flags, dir_fd=parent)
    try:
        yield directory
    finally:
        os.close(directory)


@contextmanager
def _regular(name, parent):
    fd = os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=parent)
    with os.fdopen(fd, 'rb') as stream:
        info = os.fstat(fd)
        _expect(stat.S_ISREG(info.st_mode) and info.st_nlink == 1,
                'The portable snapshot may contain only independent regular files')
        yield stream


def _validate_media(dest, kind):
    if kind == 'text':
        with dest.open('rb') as f:
            _expect(not re.match(rb'\s*\{\s*"log"\s*:\s*\{', f.read(8192).removeprefix(b'\xef\xbb\xbf')),
                    'A browser archive cannot be imported as book text')
    try:
        _expect(_extension(dest, kind) == dest.name.partition('.')[2], 'Asset bytes do not match the declared media format')
    except (OSError, ValueError, SyntaxError, RuntimeError, EOFError):
        raise SnapshotError('The portable file is not valid media of the requested kind') from None


def _scan(path, uid, copy_to=None):
    path = Path(path).absolute()
    _expect(path.resolve(strict=True) == path, 'Symbolic links or traversal in the snapshot root are forbidden')
    with ExitStack() as stack:
        root = stack.enter_context(_directory(path))
        contents = set(os.listdir(root))
        if contents == {'assets'}:
            root = stack.enter_context(_directory('assets', root))
            contents = set(os.listdir(root))
        _expect(contents == {'personal'}, 'Portable root must contain only the personal asset tree')
        personal = stack.enter_context(_directory('personal', root))
        entries = set(os.listdir(personal))
        _expect(entries in ({'catalog.json'}, {'catalog.json', 'assets'}), 'Unexpected file in the personal catalog tree')
        with _regular('catalog.json', personal) as stream:
            raw = stream.read()
        try:
            catalog = json.loads(raw.decode('utf-8'), object_pairs_hook=_distinct)
        except (UnicodeError, json.JSONDecodeError, RecursionError):
            raise SnapshotError('Invalid UTF-8 JSON catalog') from None
        refs = _references(catalog, uid)
        media = stack.enter_context(_directory('assets', personal)) if 'assets' in entries else None
        supplied = set(os.listdir(media)) if media is not None else set()
        _expect(supplied == refs.keys(), 'Portable asset inventory differs from referenced files')
        digest = hashlib.sha256(raw).hexdigest()
        if copy_to is not None:
            (copy_to / 'personal/assets').mkdir(parents=True)
            (copy_to / 'personal/catalog.json').write_bytes(raw)
        total = 0
        for name, kind in refs.items():
            checksum = hashlib.sha256()
            size = 0
            with _regular(name, media) as src, ExitStack() as file_stack:
                dst = file_stack.enter_context((copy_to / 'personal/assets' / name).open('xb')) if copy_to is not None else None
                while block := src.read(1024 * 1024):
                    size += len(block)
                    checksum.update(block)
                    if dst:
                        dst.write(block)
            _expect(size and checksum.hexdigest() == name.partition('.')[0], 'Personal asset failed SHA-256 integrity verification')
            # Only decode private staging copies. An untrusted input cannot swap in another file for a media tool.
            if copy_to is not None:
                dest = copy_to / 'personal/assets' / name
                _validate_media(dest, kind)
            total += size
    counts = {k: {'shelves': len(v), 'items': sum(len(s['items']) for s in v)} for k, v in catalog['shelves'].items()}
    return {'sources': ['snapshot'], 'shelves': counts, 'stations': len(catalog['stations']), 'asset_files': len(refs),
            'asset_bytes': total, 'catalog_sha256': digest,
            **({'artwork': catalog['artwork']} if 'artwork' in catalog else {})}


def verify_snapshot(path, expected_uid):
    """Check closed inventory, schema, owner and hashes of an already staged snapshot."""
    try:
        return _scan(path, expected_uid)
    except OSError:
        raise SnapshotError('Could not read the complete snapshot as regular local files') from None


def import_snapshot(path, expected_uid, output_root):
    """Return (immutable_folder, report), publishing only after all original assets verify."""
    dest = Path(output_root)
    dest.mkdir(parents=True, mode=0o700, exist_ok=True)
    try:
        with tempfile.TemporaryDirectory(prefix='.snapshot-', dir=dest) as stage:
            snapshot = Path(stage) / 'snapshot'
            report = _scan(path, expected_uid, copy_to=snapshot / 'assets')
            final = dest / report['catalog_sha256']
            lock_fd = os.open(dest / '.prepare.lock', os.O_CREAT | os.O_WRONLY | os.O_NOFOLLOW | os.O_NONBLOCK, 0o600)
            with os.fdopen(lock_fd, 'wb') as lock:
                _expect(stat.S_ISREG(os.fstat(lock_fd).st_mode), 'Invalid snapshot lock')
                fcntl.flock(lock, fcntl.LOCK_EX)
                if os.path.lexists(final):
                    _expect(not final.is_symlink(), 'Invalid immutable snapshot destination')
                    existing = verify_snapshot(final / 'assets', expected_uid)
                    _expect(existing == report, 'Existing immutable snapshot failed integrity verification')
                else:
                    snapshot.rename(final)
        return final, report
    except OSError:
        raise SnapshotError('Could not import the complete portable snapshot as regular local files') from None

# The transfer archive is a single Android asset tree. Enforce ceilings before
# creating entries and during inflation; a truncated pack is never returned.
_MAX_BUNDLE = 4 * 1024**3
_MAX_MEMBER = 2 * 1024**3
_MAX_CATALOG = 64 * 1024**2
_MAX_ENTRIES = 65_536
_MAX_CENTRAL = 16 * 1024**2


def _limits(entries, total, catalog_bytes):
    _expect(entries <= _MAX_ENTRIES and total <= _MAX_BUNDLE and catalog_bytes <= _MAX_CATALOG,
            'Portable ZIP exceeds its entry, total byte, or catalog size limit')


def _archive_inventory(archive):
    from zipfile import ZIP_DEFLATED, ZIP_STORED

    members = {}
    names = set()
    directories = set()
    total = 0
    for info in archive.infolist():
        name = info.orig_filename
        mode_type = stat.S_IFMT(info.external_attr >> 16)
        _expect(info.filename == name and name not in names and not info.flag_bits & 1
                and info.compress_type in (ZIP_STORED, ZIP_DEFLATED), 'Duplicate, encrypted or unsupported ZIP member')
        names.add(name)
        if name.endswith('/'):
            _expect(mode_type in (0, stat.S_IFDIR) and info.file_size == 0, 'Invalid ZIP directory')
            directories.add(name)
            continue
        _expect(mode_type in (0, stat.S_IFREG), 'A portable ZIP may not contain links or devices')
        _expect(0 <= info.file_size <= _MAX_MEMBER, 'Portable ZIP member exceeds the size limit')
        total += info.file_size
        members[name] = info
    prefix = 'assets/' if 'assets/personal/catalog.json' in members else ''
    catalog_path = prefix + 'personal/catalog.json'
    _expect(catalog_path in members, 'Missing portable catalog in ZIP')
    allowed_dirs = {prefix + 'personal/', prefix + 'personal/assets/'}
    if prefix:
        allowed_dirs.add(prefix)
    _expect(directories <= allowed_dirs, 'Unexpected directory in portable ZIP')
    for name in members:
        if name != catalog_path:
            path = prefix + 'personal/assets/'
            _expect(name.startswith(path) and _FILE.fullmatch(name[len(path):]), 'Unexpected file or path in portable ZIP')
    _limits(len(names), total, members[catalog_path].file_size)
    return prefix, members


def create_bundle(assets_path, dest_zip, uid):
    """Validate and atomically write a deterministic portable ZIP, returning its path."""
    import shutil
    import zipfile

    dest = Path(dest_zip)
    source = Path(assets_path)
    _expect(not dest.resolve().is_relative_to(source.resolve()), 'Write the portable ZIP outside its input tree')
    dest.parent.mkdir(parents=True, mode=0o700, exist_ok=True)
    try:
        with tempfile.TemporaryDirectory(prefix='.bundle-', dir=dest.parent) as tmp:
            clean = Path(tmp) / 'assets'
            report = _scan(source, uid, copy_to=clean)
            catalog = clean / 'personal/catalog.json'
            files = [catalog, *sorted((clean / 'personal/assets').iterdir())]
            _limits(len(files), report['asset_bytes'] + catalog.stat().st_size, catalog.stat().st_size)
            staged_zip = Path(tmp) / 'bundle.zip'
            with zipfile.ZipFile(staged_zip, 'w') as out:
                for src in files:
                    info = zipfile.ZipInfo(src.relative_to(clean).as_posix())
                    info.create_system = 3
                    info.external_attr = (stat.S_IFREG | 0o600) << 16
                    info.compress_type = zipfile.ZIP_DEFLATED if src.suffix in ('.txt', '.json') else zipfile.ZIP_STORED
                    info.file_size = src.stat().st_size
                    _expect(info.file_size <= _MAX_MEMBER, 'Portable ZIP member exceeds the size limit')
                    with src.open('rb') as original, out.open(info, 'w') as member:
                        shutil.copyfileobj(original, member, 1024 * 1024)
            _expect(staged_zip.stat().st_size <= _MAX_BUNDLE, 'Portable ZIP exceeds its archive size limit')
            staged_zip.chmod(0o600)
            staged_zip.replace(dest)
        return dest
    except (OSError, zipfile.BadZipFile):
        raise SnapshotError('Could not create a complete portable catalog ZIP') from None


def unpack_bundle(zip_path, temp_dir, uid):
    """Return a new, verified root containing personal/catalog.json below temp_dir."""
    import shutil
    import zipfile

    tmp = Path(temp_dir)
    tmp.mkdir(parents=True, mode=0o700, exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix='portable-', dir=tmp))
    complete = False
    try:
        source = Path(zip_path).absolute()
        _expect(source == source.resolve(strict=True), 'A portable ZIP must be a regular local file')
        with _directory(source.parent) as folder, _regular(source.name, folder) as stream:
            _expect(os.fstat(stream.fileno()).st_size <= _MAX_BUNDLE, 'Portable ZIP exceeds its archive size limit')
            # ZipFile itself loads the entire central directory. Check its ZIP/ZIP64
            # descriptor first, so a huge directory is rejected before allocation.
            end = zipfile._EndRecData(stream)
            _expect(end and end[zipfile._ECD_SIZE] <= _MAX_CENTRAL and end[zipfile._ECD_ENTRIES_TOTAL] <= _MAX_ENTRIES,
                    'Missing or oversized portable ZIP central directory')
            with zipfile.ZipFile(stream) as archive:
                prefix, members = _archive_inventory(archive)
                cat_name = prefix + 'personal/catalog.json'
                raw = archive.read(members[cat_name])
                try:
                    catalog = json.loads(raw.decode('utf-8'), object_pairs_hook=_distinct)
                except (UnicodeError, json.JSONDecodeError, RecursionError):
                    raise SnapshotError('Invalid UTF-8 catalog in ZIP') from None
                refs = _references(catalog, uid)
                _expect(members.keys() == {cat_name, *(prefix + 'personal/assets/' + name for name in refs)},
                        'ZIP asset inventory differs from catalog references')
                (out / 'personal/assets').mkdir(parents=True)
                (out / 'personal/catalog.json').write_bytes(raw)
                for name, kind in refs.items():
                    dest = out / 'personal/assets' / name
                    info = members[prefix + 'personal/assets/' + name]
                    checksum = hashlib.sha256()
                    size = 0
                    with archive.open(info) as member, dest.open('xb') as copied:
                        while chunk := member.read(1024 * 1024):
                            size += len(chunk)
                            _expect(size <= info.file_size, 'Invalid expanded ZIP member length')
                            checksum.update(chunk)
                            copied.write(chunk)
                    _expect(size == info.file_size and size > 0 and checksum.hexdigest() == name.partition('.')[0],
                            'Portable ZIP member failed length or SHA-256 verification')
                    _validate_media(dest, kind)
        complete = True
        return out
    except (OSError, zipfile.BadZipFile, EOFError, RuntimeError, zlib.error):
        raise SnapshotError('Could not read a complete regular portable ZIP') from None
    finally:
        if not complete:
            shutil.rmtree(out)
