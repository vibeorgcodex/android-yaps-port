"""Build the leading personal carousel from ranked export positions, entirely offline."""

from fractions import Fraction

# Also fixes the editorial order when multiple candidates have equal standing.
DOMAINS = {
    'kino': ('cinema', {'movie', 'series', 'ott-title'}),
    'music_in_style': ('music', {'album', 'artist'}),
    'music_stations': ('music', {'station'}),
    'books': ('books', {'book'}),
}
KINEMA_TITLES = {'кино для вас', 'фильмы для вас', 'сериалы для вас'}
KINEMA_IDS = {'personal_films', 'personal_series', 'kino-for-you', 'cinema-for-you', 'movies-for-you', 'films-for-you', 'series-for-you',
              'kino_for_you', 'cinema_for_you', 'movies_for_you', 'films_for_you', 'series_for_you'}
BOOK_TITLES = {'книги для вас', 'рекомендуем вам', 'рекомендуем почитать', 'вам понравится',
               'персональные рекомендации', 'рекомендации для вас'}
BOOK_IDS = {'books-for-you', 'books_for_you', 'personal_books', 'books_personal', 'recommendations'}
DEFAULT_LIMIT = 20
REF = {'type', 'id'}
RECORD = REF | {'domain', 'source', 'sourcePosition'}
CONTEXT = {'referenceArtistId', 'contextId'}


def is_kino_for_you(row):
    return (row.get('title', '').strip().casefold() in KINEMA_TITLES
            or row.get('id', '').strip().casefold() in KINEMA_IDS)


def _name(value):
    if (not isinstance(value, str) or not value.strip() or value.strip() != value
            or any(ord(ch) < 32 for ch in value) or '://' in value or value.startswith(('/', '\\'))):
        raise ValueError('Mix expects plain source names and catalog IDs')
    return value


def _integer(value):
    if type(value) is not int or value < 0:
        raise ValueError('Mix positions and limits must be nonnegative integers')
    return value


def _list(value):
    if not isinstance(value, list):
        raise ValueError('Expected an ordered array in mix')
    return value


def _object(value, allowed, required=()):
    if not isinstance(value, dict) or not set(required) <= value.keys() <= allowed:
        raise ValueError('Missing or unexpected mix fields')
    return value


def _key(item):
    return _name(item['type']), _name(item['id'])


def _identity(entry):
    kind, identifier = _key(entry)
    # Both movie and series occupy the same numbered Kinopoisk namespace.
    return ('kino', identifier) if kind in DOMAINS['kino'][1] else (kind, identifier)


def _index(catalog):
    groups = [s['items'] for shelves in catalog.get('shelves', {}).values() for s in shelves]
    groups.extend((catalog.get('items', []), catalog.get('stations', [])))
    groups.extend(catalog.get('children', {}).values())
    groups.extend([c['item']] for c in catalog.get('musicWave', {}).get('contexts', {}).values() if 'item' in c)
    index = {}
    for group in groups:
        for item in group:
            index.setdefault((item['type'], item['id']), item)
    return index


def _eligible(item, domain):
    return item['type'] in DOMAINS[domain][1] and not (domain == 'kino' and item.get('watchableOnKino') is False)


def _row_source(row):
    return _name(row.get('id') or row['title'])


def _default_groups(catalog, domain):
    rows = catalog.get('shelves', {}).get(DOMAINS[domain][0], [])
    if domain == 'kino':
        return [(_row_source(row), row['items'], None) for row in rows if is_kino_for_you(row)]
    if domain == 'books':
        return [(_row_source(row), row['items'], None) for row in rows
                if row.get('id', '').strip().casefold() in BOOK_IDS
                or row.get('title', '').strip().casefold() in BOOK_TITLES]
    if domain == 'music_stations':
        wave = catalog.get('musicWave')
        if wave is None:
            return [('stations', catalog.get('stations', []), None)]
        return [('musicWave.contextIds', [{'type': 'station', 'id': cid} for cid in wave['contextIds']], None)]
    return []


def _bound_groups(catalog, domain, bindings):
    rows = catalog.get('shelves', {}).get(DOMAINS[domain][0], [])
    groups = []
    for binding in _list(bindings):
        _object(binding, {'shelfId', 'referenceArtistId', 'source', 'items'})
        artist = binding.get('referenceArtistId')
        if ('referenceArtistId' in binding) != (domain == 'music_in_style'):
            raise ValueError('A similar-to-artist source must identify its reference artist')
        if 'referenceArtistId' in binding:
            _name(artist)
        if 'shelfId' in binding:
            if {'source', 'items'} & binding.keys():
                raise ValueError('A mix source must use one shelf or one exported list')
            source = _name(binding['shelfId'])
            matches = [s for s in rows if s.get('id') == source]
            if len(matches) != 1:
                raise ValueError('A bound mix shelf ID is missing or ambiguous')
            entries = matches[0]['items']
        else:
            _object(binding, {'referenceArtistId', 'source', 'items'}, {'source', 'items'})
            source = _name(binding['source'])
            entries = _list(binding['items'])
            for ref in entries:
                _object(ref, REF | {'sourcePosition'}, REF)
        groups.append((source, entries, artist))
    return groups


def _collect(catalog, index, bindings):
    queues = {}
    for domain in DOMAINS:
        groups = (_bound_groups(catalog, domain, bindings[domain]) if domain in bindings
                  else _default_groups(catalog, domain))
        queue, seen = [], set()
        for source, entries, artist in groups:
            for pos, ref in enumerate(entries):
                item = index.get(_key(ref))
                if item is None:
                    raise ValueError('Mix candidate is missing from the local catalog')
                if not _eligible(item, domain) or _identity(item) in seen:
                    continue
                record = {'type': item['type'], 'id': item['id'], 'domain': domain,
                          'source': source, 'sourcePosition': _integer(ref.get('sourcePosition', pos))}
                if artist is not None:
                    record['referenceArtistId'] = artist
                if domain == 'music_stations':
                    record['contextId'] = item['id']
                queue.append(record)
                seen.add(_identity(item))
        queues[domain] = queue
    return queues


def _check_record(record, index):
    _object(record, RECORD | CONTEXT, RECORD)
    domain = record['domain']
    if not isinstance(domain, str) or domain not in DOMAINS:
        raise ValueError('Unknown mix domain')
    item = index.get(_key(record))
    if item is None or not _eligible(item, domain):
        raise ValueError('Mix references an ineligible or absent catalog item')
    _name(record['source'])
    _integer(record['sourcePosition'])
    if 'referenceArtistId' in record:
        _name(record['referenceArtistId'])
        if domain != 'music_in_style':
            raise ValueError('A reference artist is only valid for similar-to-artist items')
    if 'contextId' in record and (domain != 'music_stations' or record['contextId'] != record['id']):
        raise ValueError('Mix Wave context must identify the referenced station')


def validate_mix(records, catalog):
    """Validate portable storefront records against the catalog without reranking."""
    index, seen = _index(catalog), set()
    for record in _list(records):
        _check_record(record, index)
        identity = _identity(record)
        if identity in seen:
            raise ValueError('Duplicate item in the compiled mix')
        seen.add(identity)


def _explicit_order(order, order_source, index, limit, limits):
    result, seen, counts = [], set(), dict.fromkeys(DOMAINS, 0)
    for pos, ref in enumerate(_list(order)):
        _object(ref, RECORD | CONTEXT, REF)
        item = index.get(_key(ref))
        if item is None:
            raise ValueError('Exported mix item is missing from the local catalog')
        domain = next((d for d in DOMAINS if _eligible(item, d)), None)
        if domain is None:
            continue
        # A mixed list may recommend an item also present in an unrelated source.
        # Bare references therefore retain their slot in the actual supplied list.
        if ('source' in ref) != ('sourcePosition' in ref):
            raise ValueError('Explicit mix provenance needs both a source and its position')
        record = {'domain': domain, 'source': order_source, 'sourcePosition': pos, **ref}
        if domain == 'music_stations':
            record.setdefault('contextId', item['id'])
        _check_record(record, index)
        identity = _identity(record)
        if identity not in seen and counts[domain] < limits[domain] and len(result) < limit:
            result.append(record)
            seen.add(identity)
            counts[domain] += 1
    return result


def compose_mix(catalog, spec=None):
    """Select eligible exported items. Positions within each candidate source start at zero."""
    spec = _object({} if spec is None else spec, {'order', 'orderSource', 'candidates', 'limit', 'domainLimits'})
    default_limit = len(_list(spec['order'])) if 'order' in spec else DEFAULT_LIMIT
    limit = _integer(spec.get('limit', default_limit))
    limits = dict.fromkeys(DOMAINS, limit)
    for domain, cap in _object(spec.get('domainLimits', {}), set(DOMAINS)).items():
        limits[domain] = _integer(cap)
    bindings = _object(spec.get('candidates', {}), set(DOMAINS))
    index = _index(catalog)
    if 'order' in spec:
        return _explicit_order(spec['order'], _name(spec.get('orderSource', 'exported-mix')), index, limit, limits)
    if 'orderSource' in spec:
        raise ValueError('An export source name requires an explicit mix order')

    queues = _collect(catalog, index, bindings)
    for domain in DOMAINS:
        queues[domain] = queues[domain][:min(limit, limits[domain])]
    positions = dict.fromkeys(DOMAINS, 0)
    services = dict.fromkeys((service for service, _types in DOMAINS.values()), 0)
    result = []
    while len(result) < limit:
        available = [domain for domain in DOMAINS if positions[domain] < len(queues[domain])]
        if not available:
            break
        # Keep the three services evenly represented while available. The two music
        # candidate lists share one service budget and compare relative source positions.
        domain = min(available, key=lambda d: (services[DOMAINS[d][0]], Fraction(positions[d], len(queues[d]))))
        result.append(queues[domain][positions[domain]])
        positions[domain] += 1
        services[DOMAINS[domain][0]] += 1
    return result


def _native_ref(raw, default_kind):
    """Recognize exported provider identities without resolving by display title."""
    if isinstance(raw, str) and ':' in raw and not default_kind:
        kind, identifier = raw.split(':', 1)
        if any(kind in types for _, types in DOMAINS.values()):
            return {'type': kind, 'id': identifier}, kind
    if not isinstance(raw, dict):
        return raw, default_kind
    tile = raw.get('item', raw)
    if not isinstance(tile, dict):
        return tile, default_kind
    kind = str(tile.get('type', default_kind) or '').lower()
    kind = {'film': 'movie', 'tv_series': 'series'}.get(kind, kind)
    values = tile.get('entity', tile.get(kind, tile))
    if not isinstance(values, dict):
        values = {'id': values}
    ident = next((values[k] for k in ('id', 'uuid', 'kinopoiskId', 'filmId', 'itemId', 'entityId')
                  if values.get(k) is not None), None)
    result = dict(values)
    if ident is not None:
        result['id'] = str(ident)
    if kind:
        result['type'] = kind
    return result, kind or None


def collect_mix_evidence(payload, service, resolve_ref, check_owner=None):
    """Read only declared recommendation lists. Source-only local entities use the provider's importer."""
    if not isinstance(payload, dict):
        return {}
    candidates = {}
    output = {}

    def observed(raw):
        if check_owner and isinstance(raw, dict):
            check_owner(raw)

    def read(raw, default_kind):
        observed(raw)
        if isinstance(raw, dict):
            observed(raw.get('item'))
        tile, kind = _native_ref(raw, default_kind)
        observed(tile)
        return tile, kind

    def group(domain, source, raw_items, kind=None, artist=None):
        result = []
        for pos, raw in enumerate(_list(raw_items)):
            tile, item_kind = read(raw, kind)
            if item_kind and item_kind not in DOMAINS[domain][1]:
                continue
            entry = resolve_ref(tile, item_kind)
            if entry and entry['type'] in DOMAINS[domain][1]:
                result.append({'type': entry['type'], 'id': entry['id'], 'sourcePosition': pos})
        binding = {'source': _name(source), 'items': result}
        if artist is not None:
            binding['referenceArtistId'] = _name(str(artist))
        candidates.setdefault(domain, []).append(binding)

    if service == 'music':
        extended = payload.get('similarToArtistExtended', payload)
        observed(extended)
        if isinstance(extended, dict) and 'artistsToSimilarItems' in extended:
            for block in _list(extended['artistsToSimilarItems']):
                observed(block)
                if not isinstance(block, dict) or type(block.get('artistId')) not in (str, int):
                    raise ValueError('Missing source reference artist in extended recommendations')
                group('music_in_style', block.get('source') or extended.get('source') or 'artistsToSimilarItems',
                      block.get('similarItems'), artist=block['artistId'])
        for field, kind in [('similarAlbums', 'album'), ('similarArtists', 'artist'),
                            ('recommendedAlbums', 'album'), ('recommendedArtists', 'artist')]:
            if field in payload and type(payload.get('referenceArtistId')) in (str, int):
                group('music_in_style', field, payload[field], kind, payload['referenceArtistId'])
        if 'mainpageStations' in payload:
            stations = payload['mainpageStations']
            observed(stations)
            entries = stations.get('stations') if isinstance(stations, dict) else stations
            group('music_stations', 'mainpageStations', entries, 'station')
    for source_service, field, kind, domain in [('books', 'recommendedBooks', 'book', 'books'),
            ('cinema', 'recommendedFilms', 'movie', 'kino'), ('cinema', 'recommendedSeries', 'series', 'kino')]:
        if service == source_service and field in payload:
            group(domain, field, payload[field], kind)
    if candidates:
        output['candidates'] = candidates

    # A mixed shelf may mention entities supplied by a different provider. Preserve
    # their typed references until all three catalogs have been joined.
    for envelope in (payload, payload.get('home'), payload.get('storefront')):
        if not isinstance(envelope, dict):
            continue
        observed(envelope)
        for field in ('mixedCarousel', 'mixCarousel', 'mix'):
            value = envelope.get(field)
            if value is None:
                continue
            observed(value)
            if isinstance(value, dict):
                ordered = value.get('order', value.get('items'))
                source = value.get('orderSource') or value.get('id') or value.get('title') or field
            else:
                ordered, source = value, field
            if not isinstance(ordered, list):
                continue
            ordered_refs = []
            for pos, raw in enumerate(ordered):
                tile, kind = read(raw, None)
                if not isinstance(tile, dict) or not kind:
                    continue
                own = any(kind in types and scope == service for scope, types in DOMAINS.values())
                entry = resolve_ref(tile, kind) if own else None
                if not entry and not tile.get('id'):
                    continue
                metadata = raw if isinstance(raw, dict) else {}
                explicit = {key: metadata[key] for key in CONTEXT | {'domain'} if key in metadata}
                for key in CONTEXT & explicit.keys():
                    if type(explicit[key]) is int:
                        explicit[key] = str(explicit[key])
                source_name = metadata.get('source', source)
                rank = _integer(metadata.get('sourcePosition', pos))
                ordered_refs.append({'type': entry['type'] if entry else kind, 'id': entry['id'] if entry else tile['id'],
                                     'source': _name(source_name), 'sourcePosition': rank, **explicit})
            if 'order' in output and output['order'] != ordered_refs:
                raise ValueError('More than one mixed order in the source export')
            output.update(order=ordered_refs, orderSource=_name(source))
    return output


def merge_mix_specs(parts, override=None, catalog=None):
    """Resolve cross-service exported order; explicit owner bindings override the matching domain."""
    config, candidates = {}, {}
    override = _object({} if override is None else override, {'order', 'orderSource', 'candidates', 'limit', 'domainLimits'})
    index = _index(catalog or {})
    for part in parts:
        for domain, groups in part.get('candidates', {}).items():
            candidates.setdefault(domain, []).extend(groups)
        if 'order' not in part or 'order' in override:
            continue
        order = []
        for row in part['order']:
            kind, identifier = _key(row)
            if catalog is not None and (kind, identifier) not in index:
                # Owner JSONs often use bare Kinopoisk numbers and Bookmate UUIDs.
                prefix = 'kp-' if kind in ('movie', 'series') else 'yb-' if kind == 'book' else ''
                identifier = prefix + identifier
                if (kind, identifier) not in index:
                    continue
            order.append({**row, 'id': identifier})
        if 'order' in config and config['order'] != order:
            raise ValueError('Conflicting exported mixed orders; supply one explicit mix.order')
        config.update(order=order, orderSource=part['orderSource'])
    candidates.update(_object(override.get('candidates', {}), set(DOMAINS)))
    return {**config, **override, 'candidates': candidates}
