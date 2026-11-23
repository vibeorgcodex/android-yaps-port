import secrets
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'scripts'))
from personal_kinopoisk import load_ott_html, normalize


class SavedOtt(unittest.TestCase):
    def setUp(self):
        self.uid = str(secrets.randbelow(10**15) + 1)
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.page = self.root / 'OTT.html'
        self.hex = 'a' * 32

    def page_with(self, rows, *, uid=None):
        self.page.write_text(f'''<!doctype html><!-- saved from url=(0039)https://kp.viewer.mediapers.yandex.net/ -->
<input id="uid" value="{self.uid}"><script>throw "must not execute"</script><div id="results">
<h5>GOT /data_v3?uid=p:{uid or self.uid}&amp;experiments=private-test took 12 ms</h5>
<div class="request-info"><input value="do-not-export"></div>{rows}</div>''', encoding='utf-8')
        return load_ott_html(self.page, self.uid)

    @staticmethod
    def row(title, html):
        return f'<div class="row"><h2 title="stable"><b>{title}</b></h2></div><div class="row">{html}</div>'

    def test_full_order_distinct_kinds_and_empty_shelf(self):
        def card(index, title, url=''):
            img = f'<img alt="{title}" src="./OTT_files/poster">'
            html = f'<table><tr><td><a href="{url}">{img}</a></td></tr></table>' if url else f'{img}<p>{title}</p>'
            return f'<div data-slick-index="{index}">{html}</div>'
        rows = self.row('Первая', card(0, 'А', 'http://hd.kinopoisk.ru/film/' + self.hex)
                        + card(1, 'Б', 'https://hd.kinopoisk.ru/channels?openedChannelId=' + self.hex)
                        + card(2, 'В', 'https://hd.kinopoisk.ru/showcase/collection') + card(3, 'Г')
                        + card(4, 'Г')) + self.row('Пустая', '')
        data = self.page_with(rows)
        self.assertEqual([s['title'] for s in data['cinema']], ['Первая', 'Пустая'])
        items = data['cinema'][0]['items']
        self.assertEqual([item['type'] for item in items], ['ott-title', 'ott-channel', 'ott-showcase', 'ott-collection', 'ott-collection'])
        self.assertEqual([item['title'] for item in items], list('АБВГГ'))
        self.assertEqual(items[0]['id'], 'hd-' + self.hex)
        self.assertTrue(items[0]['url'].startswith('https://hd.kinopoisk.ru/'))
        self.assertNotEqual(items[3]['id'], items[4]['id'])
        self.assertNotIn('url', items[3])
        self.assertEqual(items[0]['image'], 'OTT_files/poster')
        self.assertNotIn('do-not-export', str(data))
        self.assertNotIn('private-test', str(data))

    def test_reject_foreign_result_even_if_input_matches(self):
        with self.assertRaisesRegex(ValueError, 'different owner'):
            self.page_with(self.row('X',''), uid=str(int(self.uid) + 1))

    def test_one_promo_without_slider_and_safe_missing_art(self):
        promo = f'<table><tr><td><a href="https://hd.kinopoisk.ru/film/{self.hex}"><img alt="A" src="../private/raw" data-lazy="http://avatars.mds.yandex.net/source/orig"></a></td></tr></table>'
        d = self.page_with(self.row('Одна', promo))
        self.assertEqual(d['cinema'][0]['items'][0]['image'], 'https://avatars.mds.yandex.net/source/orig')
        self.assertEqual(normalize(dict(d, ownerUid=self.uid), self.uid), d)
        d = self.page_with(self.row('Одна', promo.replace('data-lazy=', 'data-unused=')))
        self.assertNotIn('image', d['cinema'][0]['items'][0])

    def test_never_load_script_clone_or_other_file(self):
        test = '<div data-slick-index="0"><img alt="A" src="file:///private/secret"></div>'
        rows = self.row('x', '<div data-slick-index="-1" class="slick-cloned"><script>bad()</script></div>'+test)
        data = self.page_with(rows)
        self.assertEqual(len(data['cinema'][0]['items']), 1)
        self.assertNotIn('image', data['cinema'][0]['items'][0])
        with self.assertRaisesRegex(ValueError, 'indices'):
            self.page_with(self.row('x', test.replace('index="0"', 'index="1"')))


if __name__ == '__main__':
    unittest.main()
