#!/usr/bin/env python3
"""Import ordered film shelves from an owner-supplied JSON export, without network access.

The neutral input has an ownerUid and a shelves array. Each shelf has a title, an
optional id, and an items array. Each item identifies a Kinopoisk movie or series.
normalize(payload, uid) returns {"cinema": [...]}. This is an interchange contract
for the personal build, independent of the private viewer's implementation.
"""
from kinopoisk_ott import TYPES as OTT_TYPES, load_ott_html, ott_identity, canonical_film_url

import argparse
import json
import os
import re
import subprocess
import tempfile
from pathlib import Path, PurePosixPath
from urllib.parse import parse_qsl, unquote, urlsplit

ROOT = Path(__file__).resolve().parents[1]
OWNER = re.compile(r'[1-9][0-9]{0,19}')
FILM = re.compile(r'(?:kp-)?([1-9][0-9]{0,9})')
TYPES = {'movie': 'movie', 'film': 'movie', 'фильм': 'movie',
         'series': 'series', 'tv_series': 'series', 'mini_series': 'series',
         'tv_show': 'series', 'сериал': 'series'}
SIGNED_ASSET_QUERY = {'token', 'sig', 'sign', 'signature', 'expires', 'expiry', 'exp', 'hash', 'md5',
                      'policy', 'key-pair-id', 'x-amz-signature', 'x-amz-security-token', 'x-amz-credential',
                      'x-amz-expires', 'x-goog-signature', 'x-goog-credential', 'x-goog-expires', 'x-yandex-signature'}
PRIVATE_QUERY = SIGNED_ASSET_QUERY | {'uid', 'userid', 'owneruid', 'access_token', 'refresh_token', 'oauth_token',
                                     'authorization', 'api_key', 'apikey', 'ticket', 'sessionid', 'session_id'}


def owner(value):
    if type(value) not in (int, str) or not OWNER.fullmatch(str(value)):
        raise ValueError('A positive decimal owner UID is required')
    return str(value)


def verify_owner(value, expected, path):
    if owner(value) != expected:
        raise ValueError(f'{path}: different account owner')


def verify_declared_owners(obj, expected, path):
    for key in ('ownerUid', 'owner_uid', 'uid'):
        if key in obj:
            verify_owner(obj[key], expected, path)


def first(obj, *keys):
    for key in keys:
        value = obj.get(key)
        if value is not None and value != '':
            return value
    return None


def label(value, path):
    if not isinstance(value, str) or not value.strip():
        raise ValueError(f'{path}: a nonempty text value is required')
    return value.strip()


def public_url(value, path, allow_temporary=False):
    raw = label(value, path)
    try:
        parts = urlsplit(raw)
        valid = (parts.scheme == 'https' and parts.hostname and parts.username is None
                 and parts.password is None and not any(c.isspace() or ord(c) < 32 for c in raw))
        if parts.port is not None and parts.port == 0:
            valid = False
    except ValueError:
        valid = False
    if not valid:
        raise ValueError(f'{path}: expected an HTTPS URL without credentials')
    for encoded in (parts.query, parts.fragment):
        private = {k.lower() for k, _ in parse_qsl(encoded, keep_blank_values=True)} & PRIVATE_QUERY
        if private and (not allow_temporary or not private.issubset(SIGNED_ASSET_QUERY)):
            raise ValueError(f'{path}: private account or signing parameters cannot be exported')
    return raw


def local_asset(raw, path, root, video, defer_media_validation=False):
    """Resolve a downloaded album image or video below its own export directory."""
    if root is None:
        raise ValueError(f'{path}: an export directory is required for relative assets')
    name = PurePosixPath(raw)
    decoded = unquote(raw)
    decoded_name = PurePosixPath(decoded)
    if (name.is_absolute() or decoded_name.is_absolute() or not name.parts or '..' in decoded_name.parts
            or any(c in decoded for c in ('\\', ':', '?', '#', '\x00'))):
        raise ValueError(f'{path}: invalid relative asset path')
    directory = Path(root).resolve()
    try:
        target = (directory / name).resolve(strict=not defer_media_validation)
        # The materializer interprets percent escapes too. Both spellings must remain inside the export.
        decoded_target = (directory / decoded_name).resolve()
        if not target.is_relative_to(directory) or not decoded_target.is_relative_to(directory):
            raise ValueError(f'{path}: asset must stay within the export')
        if defer_media_validation:
            return name.as_posix()
        if not target.is_file():
            raise ValueError(f'{path}: asset must be a file within the export')
        with target.open('rb') as stream:
            head = stream.read(128)
    except (OSError, RuntimeError):
        raise ValueError(f'{path}: cannot open downloaded asset') from None
    iso = len(head) >= 16 and head[4:8] == b'ftyp'
    is_image = (head.startswith((b'\xff\xd8\xff', b'\x89PNG\r\n\x1a\n', b'GIF87a', b'GIF89a'))
                or (head[:4] == b'RIFF' and head[8:12] == b'WEBP')
                or (iso and head[8:12] in (b'avif', b'avis', b'heic', b'heix', b'mif1')))
    is_video = (iso and not is_image) or head.startswith(b'\x1aE\xdf\xa3')
    if len(head) < 16 or not (is_video if video else is_image):
        raise ValueError(f'{path}: downloaded asset has the wrong media type or is empty')
    return name.as_posix()


def asset_reference(value, path, root, temporary, video, defer_media_validation=False):
    raw = label(value, path)
    if urlsplit(raw).scheme:
        return public_url(raw, path, allow_temporary=temporary)
    return local_asset(raw, path, root, video, defer_media_validation)


def film_facts(row):
    def names(field, alternate):
        result = []
        values = row.get(field)
        for value in values if isinstance(values, list) else []:
            name = (value.get('name') or value.get(alternate)) if isinstance(value, dict) else value
            if isinstance(name, str) and name.strip() and name.strip() not in result:
                result.append(name.strip())
        return ', '.join(result)

    rating = row.get('rating')
    score = rating.get('kp') if isinstance(rating, dict) else row.get('ratingKinopoisk')
    age = row.get('ageRating')
    if age is None and re.fullmatch(r'age[0-9]{1,2}', str(row.get('ratingAgeLimits', ''))):
        age = int(row['ratingAgeLimits'][3:])
    fields = {'genre': names('genres', 'genre'), 'country': names('countries', 'country')}
    if type(age) is int and 0 <= age <= 21:
        fields['age'] = f'{age}+'
    if type(score) in (int, float) and 0 < score <= 10:
        fields['rating'] = f'{score:.1f}'.replace('.', ',')
    return {key: value for key, value in fields.items() if value}


def film_seconds(row, series):
    duration = row.get('duration')
    if type(duration) is int and 0 < duration < 86400:
        return duration
    minutes = row.get('seriesLength' if series else 'movieLength') or row.get('filmLength')
    return minutes * 60 if type(minutes) is int and 0 < minutes < 1440 else 0


def copy_film_metadata(raw, result, path, series):
    facts = film_facts(raw)
    if 'filmDetails' in raw:
        explicit = raw['filmDetails']
        if not isinstance(explicit, dict) or set(explicit) - {'genre', 'country', 'age', 'rating'}:
            raise ValueError(f'{path}: invalid film details')
        facts.update({key: label(value, f'{path}.filmDetails.{key}') for key, value in explicit.items()})
    if facts:
        result['filmDetails'] = facts
    duration = film_seconds(raw, series)
    if duration:
        result['duration'] = duration


def item(raw, path, root, temporary, defer_media_validation=False):
    if not isinstance(raw, dict):
        raise ValueError(f'{path}: expected a film object')
    if raw.get('type') in OTT_TYPES:
        kind = raw['type']
        destination = raw.get('url')
        catalog_url = ''
        if kind == 'ott-title':
            direct = canonical_film_url(destination)
            if direct:
                public_url(destination, path + '.url')
                if not re.fullmatch(r'hd-[a-f0-9]{32}', str(raw.get('id', ''))):
                    raise ValueError(f'{path}: invalid OTT film identity')
                destination = 'https://hd.kinopoisk.ru/film/' + raw['id'][3:]
            links = [direct] if direct else []
            for field in ('kinopoiskUrl', 'canonicalUrl', 'webUrl'):
                if raw.get(field):
                    explicit = public_url(raw[field], f'{path}.{field}')
                    candidate = canonical_film_url(explicit)
                    if candidate:
                        links.append(candidate)
            if len(set(links)) > 1:
                raise ValueError(f'{path}: conflicting public Kinopoisk catalog identities')
            catalog_url = links[0] if links else ''
        if kind == 'ott-collection':
            if raw.get('url') or not re.fullmatch(r'ott-collection-[a-f0-9]{24}', str(raw.get('id', ''))):
                raise ValueError(f'{path}: invalid local OTT collection')
        elif ott_identity(label(destination, path + '.url')) != (kind, raw.get('id')):
            raise ValueError(f'{path}: OTT destination and identity disagree')
        result = {'id': raw['id'], 'type': kind, 'title': label(raw.get('title'), path + '.title')}
        if destination:
            result['url'] = destination
        if catalog_url:
            result['kinopoiskUrl'] = catalog_url
            copy_film_metadata(raw, result, path, '/series/' in catalog_url)
            if raw.get('altTitle'):
                result['altTitle'] = label(raw['altTitle'], path + '.altTitle')
        for field in ('subtitle', 'description'):
            if raw.get(field):
                result[field] = label(raw[field], f'{path}.{field}')
        for field in ('image', 'media', 'cinemaLogo', 'cinemaBackdrop'):
            if raw.get(field):
                result[field] = asset_reference(raw[field], f'{path}.{field}', root, temporary, field == 'media', defer_media_validation)
        return result
    # Normalize only catalog metadata. Viewer/session payloads are never packaged.
    identifiers = [FILM.fullmatch(str(raw[k])) for k in ('id', 'kinopoiskId', 'film_id', 'filmId') if k in raw]
    if not identifiers or any(m is None for m in identifiers) or len({m[1] for m in identifiers}) != 1:
        raise ValueError(f'{path}.id: a consistent Kinopoisk film identifier is required')
    key = identifiers[0][1]
    title = label(first(raw, 'title', 'nameRu', 'title_ru', 'nameOriginal', 'nameEn'), path + '.title')
    link = first(raw, 'url', 'webUrl')
    kind_value = first(raw, 'type', 'filmType')
    kind = None
    if kind_value is not None:
        kind = TYPES.get(str(kind_value).lower().replace('-', '_').replace(' ', '_'))
        if kind is None:
            raise ValueError(f'{path}.type: unknown cinema title type')
    if isinstance(raw.get('isSeries'), bool):
        flag = 'series' if raw['isSeries'] else 'movie'
        if kind is not None and flag != kind:
            raise ValueError(f'{path}: inconsistent movie/series metadata')
        kind = flag
    if link is not None:
        link = public_url(link, path + '.url')
        parts = urlsplit(link)
        official = re.fullmatch(r'/(film|series)/([0-9]+)/?', parts.path)
        if official and parts.hostname in ('kinopoisk.ru', 'www.kinopoisk.ru'):
            from_link = 'series' if official[1] == 'series' else 'movie'
            if official[2] != key or kind is not None and kind != from_link:
                raise ValueError(f'{path}.url: title identifier or type disagrees with the catalog')
            kind = from_link
    if kind is None:
        raise ValueError(f'{path}.type: specify movie or series')
    result = {'id': 'kp-' + key, 'type': kind, 'title': title,
              'url': f'https://www.kinopoisk.ru/{"series" if kind == "series" else "film"}/{key}/'}
    for name, aliases in [('subtitle', ('subtitle', 'year')), ('description', ('description',)),
                          ('altTitle', ('altTitle', 'nameOriginal', 'nameEn'))]:
        value = first(raw, *aliases)
        if value is not None:
            if name == 'subtitle' and type(value) is int:
                value = str(value)
            result[name] = label(value, f'{path}.{name}')
    for name, aliases in [('image', ('image', 'posterUrl', 'posterUrlPreview')), ('media', ('media',)),
                          ('cinemaLogo', ('cinemaLogo',)), ('cinemaBackdrop', ('cinemaBackdrop', 'coverUrl'))]:
        value = first(raw, *aliases)
        if value is not None:
            result[name] = asset_reference(value, f'{path}.{name}', root, temporary, name == 'media', defer_media_validation)
    copy_film_metadata(raw, result, path, kind == 'series')
    if 'watchableOnKino' in raw:
        if type(raw['watchableOnKino']) is not bool:
            raise ValueError(f'{path}.watchableOnKino: expected boolean')
        result['watchableOnKino'] = raw['watchableOnKino']
    return result


def normalize(payload, uid, *, asset_root=None, allow_temporary_media=False, defer_media_validation=False):
    """Validate ownership and all tiles without reordering. The optional signed URLs are
    strictly for an in-memory downloader that replaces them before saving its result.
    The packager may defer file existence and format checks to its own materializer.
    """
    expected = owner(uid)
    if not isinstance(payload, dict) or 'ownerUid' not in payload:
        raise ValueError('The export must declare ownerUid')
    verify_declared_owners(payload, expected, 'export')
    if 'shelves' in payload and 'cinema' in payload:
        raise ValueError('Use one ordered shelf list, shelves or cinema')
    shelves = payload.get('shelves', payload.get('cinema'))
    if not isinstance(shelves, list):
        raise ValueError('shelves must be an ordered array')
    result = []
    for index, shelf in enumerate(shelves):
        path = f'shelves[{index}]'
        if not isinstance(shelf, dict) or not isinstance(shelf.get('items'), list):
            raise ValueError(f'{path}: expected a shelf with an ordered items array')
        verify_declared_owners(shelf, expected, path)
        normalized = {'title': label(shelf.get('title'), path + '.title')}
        if 'id' in shelf:
            value = shelf['id']
            if type(value) not in (str, int) or not str(value).strip():
                raise ValueError(f'{path}.id: expected a shelf identifier')
            normalized['id'] = str(value)
        tiles = []
        for n, raw in enumerate(shelf['items']):
            cursor = f'{path}.items[{n}]'
            if isinstance(raw, dict):
                verify_declared_owners(raw, expected, cursor)
            tiles.append(item(raw, cursor, asset_root, allow_temporary_media, defer_media_validation))
        normalized['items'] = tiles
        result.append(normalized)
    return {'cinema': result}


def distinct_keys(pairs):
    values = {}
    for key, value in pairs:
        if key in values:
            raise ValueError('Duplicate key in the export JSON')
        values[key] = value
    return values


def load_kinopoisk_export(path, expected_uid, *, allow_temporary_media=False):
    path = Path(path).resolve()
    if path.suffix.lower() in ('.html', '.htm'):
        return load_ott_html(path, expected_uid)
    with path.open(encoding='utf-8-sig') as stream:
        return normalize(json.load(stream, object_pairs_hook=distinct_keys), expected_uid,
                         asset_root=path.parent, allow_temporary_media=allow_temporary_media)


def write_private(path, data):
    dest = Path(path).resolve()
    if dest.is_relative_to(ROOT):
        ignored = subprocess.run(['git', '-C', str(ROOT), 'check-ignore', '-q', '--', str(dest)],
                                 stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        if ignored.returncode:
            raise ValueError('Use a private output outside the repository or in its ignored build directory')
    dest.parent.mkdir(exist_ok=True, parents=True)
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(mode='w', dir=dest.parent, encoding='utf-8', delete=False) as handle:
            temporary = Path(handle.name)
            json.dump(data, handle, ensure_ascii=False, separators=(',', ':'))
            handle.write('\n')
        temporary.replace(dest)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)


def main():
    parser = argparse.ArgumentParser(description='Validate a personal Kinopoisk shelf export, reporting totals only.')
    parser.add_argument('--input', required=True, type=Path)
    parser.add_argument('--uid-env', default='YAPS_PERSONAL_UID', help='environment variable holding the expected owner UID')
    parser.add_argument('--output', type=Path, help='optional private destination for normalized JSON')
    args = parser.parse_args()
    try:
        data = load_kinopoisk_export(args.input, os.environ.get(args.uid_env))
        if args.output:
            write_private(args.output, data)
    except OSError:
        parser.exit(2, 'Cannot read or write the private Kinopoisk file\n')
    except ValueError as error:
        parser.exit(2, f'Cannot import Kinopoisk shelves: {error}\n')
    print(f'{len(data["cinema"])} shelves, {sum(len(x["items"]) for x in data["cinema"])} entries')


if __name__ == '__main__':
    main()
