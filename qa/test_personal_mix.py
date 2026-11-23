"""Offline regressions for rank-only mixing. Every ID and title below is synthetic."""
from collections import Counter
from copy import deepcopy
from pathlib import Path
import random
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'scripts'))
from personal_mix import DOMAINS, collect_mix_evidence, compose_mix, merge_mix_specs, validate_mix


def items(kind, number, prefix=None):
    return [{'type': kind, 'id': f'{prefix or kind}-{i}'} for i in range(number)]


def shelf(identifier, data):
    return {'id': identifier, 'title': 'Тестовая полка', 'items': data}


def catalog(nfilm, nstyle, nstation, nbook):
    films, style, stations, books = (items('movie', nfilm), items('album', nstyle),
                                    items('station', nstation), items('book', nbook))
    return {'shelves': {'cinema': [shelf('personal_films', films)],
                       'music': [shelf('similar-a', style)],
                       'books': [shelf('books-for-you', books)]},
            'stations': stations}


def spec(limit=20):
    return {'limit': limit, 'candidates': {'music_in_style': [{'shelfId': 'similar-a', 'referenceArtistId': 'artist-P'}]}}


class PersonalMix(unittest.TestCase):
    def test_deterministic_diversity_with_unequal_pools_and_aligned_source_ranks(self):
        doc = catalog(80, 83, 5, 9)
        options = spec()
        original = deepcopy(doc)
        output = compose_mix(doc, options)
        self.assertEqual(doc, original)
        self.assertEqual(output, compose_mix(doc, options))
        services = [DOMAINS[r['domain']][0] for r in output]
        self.assertEqual(sorted(Counter(services[:10]).values()), [3, 3, 4])
        self.assertEqual(sorted(Counter(services).values()), [6, 7, 7])
        self.assertEqual({r['domain'] for r in output}, set(DOMAINS))
        for domain in DOMAINS:
            selected = [r for r in output if r['domain'] == domain]
            self.assertEqual([r['sourcePosition'] for r in selected], list(range(len(selected))))
        style = [r for r in output if r['domain'] == 'music_in_style']
        self.assertTrue(all(r['referenceArtistId'] == 'artist-P' for r in style))
        validate_mix(output, doc)

    def test_first_wins_across_later_kino_for_you_shelves_and_repeats_with_different_types(self):
        aa, bb, cc = items('movie', 3)
        excluded = {**aa, 'id': 'unavailable', 'watchableOnKino': False}
        channel = {'type': 'ott-channel', 'id': 'station-1'}
        doc = {'shelves': {'cinema': [
            shelf('personal_films', [excluded, channel, aa, bb, aa]),
            {'id': 'later', 'title': 'Сериалы для вас', 'items': [{**bb, 'type': 'series'}, cc]},
            shelf('library', items('movie', 2, 'unrelated'))]}}
        original = deepcopy(doc)
        result = compose_mix(doc)
        self.assertEqual([(r['id'], r['source'], r['sourcePosition']) for r in result],
                         [(aa['id'], 'personal_films', 2), (bb['id'], 'personal_films', 3), (cc['id'], 'later', 1)])
        self.assertEqual(doc, original)

    def test_ordinary_wave_petals_only_keep_original_context_and_local_identity(self):
        main, second, first, nested = items('station', 4)
        doc = {'stations': [main, first, second],
               'musicWave': {'mainId': main['id'], 'contextIds': [second['id'], first['id']],
                             'nestedContextIds': [nested['id']],
                             'contexts': {r['id']: {'item': r} for r in [main, first, second, nested]}}}
        result = compose_mix(doc)
        self.assertEqual([r['contextId'] for r in result], [second['id'], first['id']])
        self.assertTrue(all(r['source'] == 'musicWave.contextIds' for r in result))

    def test_ranked_exported_style_groups_keep_reference_order_and_reference_identity(self):
        aa, bb = items('album', 2)
        artist = items('artist', 1)[0]
        unrelated = items('track', 1)[0]
        doc = {'items': [aa, bb, unrelated, artist]}
        groups = [{'source': 'similar-fixture', 'referenceArtistId': 'artist-R1', 'items': [unrelated, aa, artist]},
                  {'source': 'similar-fixture', 'referenceArtistId': 'artist-R2', 'items': [aa, bb]}]
        result = compose_mix(doc, {'candidates': {'music_in_style': groups}})
        self.assertEqual([(r['id'], r['sourcePosition'], r['referenceArtistId']) for r in result],
                         [(aa['id'], 1, 'artist-R1'), (artist['id'], 2, 'artist-R1'), (bb['id'], 1, 'artist-R2')])

    def test_no_fake_pool_for_music_favorites_unrelated_films_history_or_public_books(self):
        doc = {'shelves': {'music': [shelf('liked', items('album', 3) + items('artist', 2) + items('track', 1))],
                          'cinema': [shelf('watch_later', items('movie', 3))],
                          'books': [shelf('library', items('book', 5)), shelf('monthly_books', items('book', 2))],
                          'audiobooks': [shelf('for-you', items('audiobook', 6))]},
               'publicBookShowcase': {'items': items('book', 3)}}
        self.assertEqual(compose_mix(doc), [])
        self.assertEqual(compose_mix({}), [])

    def test_explicit_order_is_authoritative_even_with_a_single_service_and_preserves_export_annotations(self):
        doc = catalog(3, 2, 1, 3)
        audio, only_in_export = items('audiobook', 1)[0], items('album', 1, 'x')[0]
        doc['items'] = [audio, only_in_export]
        film = doc['shelves']['cinema'][0]['items']
        style = doc['shelves']['music'][0]['items'][0]
        explicit = {**style, 'domain': 'music_in_style', 'source': 'similar-export-A',
                    'sourcePosition': 37, 'referenceArtistId': 'reference-from-export'}
        selected = [film[2], audio, only_in_export, film[0], explicit, film[2]]
        out = compose_mix(doc, {'orderSource': 'home-original', 'order': selected})
        self.assertEqual([r['id'] for r in out], [film[2]['id'], only_in_export['id'], film[0]['id'], style['id']])
        self.assertEqual(out[-1], explicit)
        self.assertEqual((out[1]['source'], out[1]['sourcePosition']), ('home-original', 2))
        self.assertEqual(compose_mix(doc, {'order': []}), [])
        validate_mix(out, doc)

    def test_caps_allow_redistribution_only_among_available_domains(self):
        doc = catalog(1, 20, 0, 5)
        settings = spec(18)
        settings['domainLimits'] = {'music_in_style': 2, 'books': 0}
        self.assertEqual(Counter(r['domain'] for r in compose_mix(doc, settings)), {'kino': 1, 'music_in_style': 2})
        self.assertEqual(compose_mix(doc, {'limit': 0}), [])
        self.assertEqual(len(compose_mix(catalog(0, 0, 0, 30))), 20)

    def test_invalid_bindings_fail_without_substitution(self):
        doc = catalog(2, 0, 0, 0)
        for invalid in [
                {'limit': True}, {'domainLimits': {'music': 1}}, {'orderSource': 'unused'},
                {'order': [{'type': 'album', 'id': 'missing'}]},
                {'candidates': {'kino': [{'shelfId': 'missing'}]}},
                {'candidates': {'music_in_style': [{'shelfId': 'similar-a'}]}},
                {'candidates': {'music_in_style': [{'shelfId': 'similar-a', 'referenceArtistId': None}]}},
                {'candidates': {'kino': [{'source': 'fixture', 'items': [{'type': 'movie', 'id': 'wrong'}]}]}}]:
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                compose_mix(doc, invalid)

    def test_snapshot_refs_types_positions_context_and_output_duplicates(self):
        doc = catalog(2, 1, 1, 1)
        record = compose_mix(doc)[0]
        wrong = [dict(record, id='absent'), dict(record, domain='books'), dict(record, sourcePosition=True),
                 dict(record, source='https://example.invalid/private'), dict(record, sourcePosition=-1),
                 dict(record, contextId='other'), dict(record, referenceArtistId='wrong-domain')]
        for entry in wrong:
            with self.subTest(entry=entry), self.assertRaises(ValueError):
                validate_mix([entry], doc)
        with self.assertRaises(ValueError):
            validate_mix([record, record], doc)

    def test_500_seeded_synthetic_corpora_cover_prefix_balance_and_sparse_sources(self):
        generator = random.Random(20261123)
        for case in range(500):
            nfilm, nstyle, nstation, nbook = [generator.randrange(30) for _ in range(4)]
            limit = generator.randrange(1, 31)
            doc = catalog(nfilm, nstyle, nstation, nbook)
            result = compose_mix(doc, spec(limit))
            with self.subTest(case=case):
                self.assertEqual(len(result), min(limit, nfilm + nstyle + nstation + nbook))
                self.assertEqual(len({(v['id'], v['type']) for v in result}), len(result))
                validate_mix(result, doc)
                remaining = {'cinema': nfilm, 'music': nstyle + nstation, 'books': nbook}
                counts = Counter()
                for row in result:
                    service = DOMAINS[row['domain']][0]
                    self.assertEqual(counts[service], min(counts[s] for s, n in remaining.items() if n))
                    remaining[service] -= 1
                    counts[service] += 1
                if min(nfilm, nstyle + nstation, nbook) >= 4 and limit >= 10:
                    self.assertEqual(sorted(Counter(DOMAINS[r['domain']][0] for r in result[:10]).values()), [3, 3, 4])



    def test_native_extended_wire_groups_filter_before_position_and_preserve_metadata(self):
        doc = {'items': [*items('artist', 2), *items('album', 2), *items('track', 1)]}
        payload = {'similarToArtistExtended': {'source': 'similar-artists-export', 'artistsToSimilarItems': [
            {'artistId': 'ref-a', 'similarItems': [
                {'type': 'TRACK', 'id': 'track-0'},
                {'type': 'ARTIST', 'entity': {'id': 'artist-0'}},
                {'type': 'ALBUM', 'itemId': 'missing-local'},
                {'type': 'ALBUM', 'id': 'album-1'}]},
            {'artistId': 'ref-b', 'similarItems': [
                {'type': 'ARTIST', 'id': 'artist-0'}, {'type': 'ALBUM', 'album': {'id': 'album-0'}}]}]}}
        def resolve(tile, kind):
            return next((r for r in doc['items'] if (r['type'], r['id']) == (kind, tile['id'])), None)
        evidence = collect_mix_evidence(payload, 'music', resolve)
        result = compose_mix(doc, merge_mix_specs([evidence], catalog=doc))
        self.assertEqual([(r['id'], r['sourcePosition'], r['referenceArtistId']) for r in result],
                         [('artist-0', 1, 'ref-a'), ('album-1', 3, 'ref-a'), ('album-0', 1, 'ref-b')])
        self.assertTrue(all(r['source'] == 'similar-artists-export' for r in result))
        self.assertEqual(collect_mix_evidence({'similarArtists': [{'id': 'library-artist'}]}, 'music', resolve), {})

    def test_raw_mixed_response_joins_owner_providers_and_keeps_positions_across_missing_cross_refs(self):
        doc = {'items': [{'type':'movie', 'id':'kp-71'}, {'type':'book', 'id':'yb-b'}, *items('artist', 2)]}
        payload = {'home': {'mixedCarousel': {'id': 'fixture-order', 'items': [
            {'type':'BOOK', 'uuid':'b'}, {'type':'book','id':'missing'},
            {'type':'FILM', 'id':71}, {'type':'ARTIST','id':'artist-1','referenceArtistId':'ref-y'}]}}}
        observed = []
        evidence = collect_mix_evidence(payload, 'music', lambda raw, kind: raw, check_owner=observed.append)
        result = compose_mix(doc, merge_mix_specs([evidence], catalog=doc))
        self.assertEqual([(r['id'], r['sourcePosition']) for r in result], [('yb-b',0),('kp-71',2),('artist-1',3)])
        self.assertEqual(result[-1]['referenceArtistId'], 'ref-y')
        self.assertTrue(all(r['source']=='fixture-order' for r in result))
        self.assertIn(payload['home']['mixedCarousel'], observed)
        conflict = {'orderSource':'other', 'order':[{'type':'book', 'id':'yb-b', 'source':'other','sourcePosition':0}]}
        with self.assertRaises(ValueError):
            merge_mix_specs([evidence, conflict], catalog=doc)
        overridden = compose_mix(doc, merge_mix_specs([evidence, conflict], {'order': []}, doc))
        self.assertEqual(overridden, [])

    def test_native_service_lists_keep_exported_name_and_scope(self):
        rows = items('movie', 3)
        doc = {'items': rows}
        payload = {'recommendedFilms': rows, 'recommendedBooks': [{'type':'book', 'id':'foreign'}]}
        spec = collect_mix_evidence(payload, 'cinema', lambda raw, kind: raw)
        out = compose_mix(doc, spec)
        self.assertEqual([r['source'] for r in out], ['recommendedFilms'] * 3)
        self.assertEqual(compose_mix(doc, merge_mix_specs([spec], {'candidates': {'kino': []}}, doc)), [])

    def test_long_exported_order_is_complete_unless_caller_sets_limit(self):
        doc = catalog(35, 0, 0, 0)
        order = doc['shelves']['cinema'][0]['items'][::-1]
        self.assertEqual([r['id'] for r in compose_mix(doc, {'order':order})], [r['id'] for r in order])
        self.assertEqual(len(compose_mix(doc, {'order':order,'limit':4})), 4)


if __name__ == '__main__':
    unittest.main()
