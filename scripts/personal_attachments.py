"""Match explicitly downloaded owner files to normalized catalog identities."""
import json
from pathlib import Path, PureWindowsPath
from urllib.parse import unquote, urlsplit

from personal_kinopoisk import distinct_keys


IMAGE_FIELDS = ('image', 'artistImage', 'cinemaLogo', 'cinemaBackdrop')
VIDEO_TYPES = {'movie', 'series', 'episode', 'video', 'ott-title'}
AUDIO_TYPES = {'track', 'audiobook'}
ITEM_TYPES = VIDEO_TYPES | AUDIO_TYPES | {'book', 'artist', 'playlist', 'station', 'album',
                                        'ott-channel', 'ott-showcase', 'ott-collection'}
FIELDS = {*IMAGE_FIELDS, 'media', 'textAsset'}


def groups(normalized):
    for service in ('cinema', 'books', 'audiobooks', 'music'):
        for shelf in normalized.get(service, []):
            yield shelf['items']
    yield normalized.get('stations', [])
    yield from normalized.get('children', {}).values()
    for context in normalized.get('musicWave', {}).get('contexts', {}).values():
        if 'item' in context:
            yield (context['item'],)


def inventory_items(normalized):
    seen = set()
    for entries in groups(normalized):
        for item in entries:
            key = item['type'], item['id']
            if key not in seen:
                seen.add(key)
                yield {field: item[field] for field in ('type', 'id', 'title')}


def relative_file(directory, path):
    if not isinstance(path, str) or not path.strip():
        raise ValueError('media-by-id needs a nonempty relative file path')
    path = path.strip()
    decoded = unquote(path)
    uri = urlsplit(decoded)
    if (uri.scheme or uri.netloc or uri.query or uri.fragment or PureWindowsPath(decoded).anchor
            or '\\' in decoded or '..' in Path(decoded).parts or '\x00' in decoded):
        raise ValueError('media-by-id requires a relative file inside its own directory')
    file = (directory / path).resolve()
    if not file.is_relative_to(directory) or not file.is_file():
        raise ValueError('An explicit media-by-id file is missing or outside its directory')
    return file.relative_to(directory).as_posix()


class Attachments:
    def __init__(self, uid, locations, folder=None):
        self.entries = {}
        self.seen = set()
        manifests = {}
        supplied = {name for name, value in locations.items() if value}
        if folder is not None:
            self._discover(manifests, Path(folder).resolve(), supplied)
        for name, location in locations.items():
            if location and not urlsplit(str(location)).scheme:
                source = Path(location).resolve()
                self._discover(manifests, source.parent, {name})
                if name == 'music' and source.name == 'music-users.json':
                    with source.open(encoding='utf-8-sig') as stream:
                        registry = json.load(stream, object_pairs_hook=distinct_keys)
                    if not isinstance(registry, dict) or not isinstance(registry.get('users'), list):
                        raise ValueError('Invalid music-users registry')
                    for row in registry['users']:
                        if isinstance(row, dict) and str(row.get('uid', '')) == str(uid):
                            relative = relative_file(source.parent, str(row.get('directory', '')) + '/content-pack.json')
                            self._discover(manifests, (source.parent / relative).parent, {name})
        for file, providers in manifests.items():
            self._read(file, providers, uid)

    @staticmethod
    def _discover(manifests, directory, providers):
        file = directory / 'media-by-id.json'
        if file.is_symlink() and not file.resolve().is_relative_to(directory):
            raise ValueError('media-by-id must belong to the export directory')
        if file.is_file():
            manifests.setdefault(file.resolve(), set()).update(providers)

    def _read(self, path, providers, uid):
        with path.open(encoding='utf-8-sig') as source:
            mapping = json.load(source, object_pairs_hook=distinct_keys)
        if (not isinstance(mapping, dict) or set(mapping) != {'schemaVersion', 'ownerUid', 'items'}
                or type(mapping['schemaVersion']) is not int or mapping['schemaVersion'] != 1
                or type(mapping['ownerUid']) not in (str, int) or str(mapping['ownerUid']) != str(uid)
                or not isinstance(mapping['items'], list)):
            raise ValueError('Invalid media-by-id schema or mismatched owner UID')
        for row in mapping['items']:
            if not isinstance(row, dict) or row.keys() - ({'type', 'id'} | FIELDS):
                raise ValueError('Unknown media-by-id field')
            kind, ident = row.get('type'), row.get('id')
            if (not isinstance(kind, str) or kind not in ITEM_TYPES or not isinstance(ident, str) or not ident.strip()
                    or ident != ident.strip()):
                raise ValueError('media-by-id requires the exact normalized type and id')
            key = (kind, ident)
            if key in self.entries:
                raise ValueError('Two media-by-id entries refer to the same catalog key')
            fields = set(row) & FIELDS
            if not fields:
                raise ValueError('media-by-id entry has no media field')
            if ('media' in fields and kind not in VIDEO_TYPES | AUDIO_TYPES | {'book'}
                    or 'textAsset' in fields and kind != 'book'
                    or fields & {'cinemaLogo', 'cinemaBackdrop'} and kind not in VIDEO_TYPES):
                raise ValueError('Requested attachment field is incompatible with the target type')
            resolved = {field: (path.parent, relative_file(path.parent, row[field])) for field in sorted(fields)}
            if kind == 'book' and 'media' in resolved and 'textAsset' in resolved and resolved['media'] != resolved['textAsset']:
                raise ValueError('Two different files were assigned to the same readable book')
            self.entries[key] = providers, resolved

    def find(self, provider, item):
        key = (item['type'], item['id'])
        if key not in self.entries:
            return {}
        providers, fields = self.entries[key]
        if provider not in providers:
            return {}
        self.seen.add(key)
        return fields

    def check_all_used(self):
        if self.entries.keys() - self.seen:
            raise ValueError('media-by-id contains a type/id outside its supplied export; inspect --inventory')
