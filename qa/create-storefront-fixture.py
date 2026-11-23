#!/usr/bin/env python3
"""Create three synthetic owner exports with native candidate, history and monthly chart signals."""
import argparse
import json
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
OWNER = "70000000000001"


def create(directory):
    directory.mkdir(exist_ok=True, parents=True)
    subprocess.run([sys.executable, ROOT / 'qa/create-personal-fixture.py', '--output', directory], check=True)
    # A real capture normally supplies one representation. Exercise provider JSON here.
    (directory / 'OTT.html').replace(directory / 'viewer-reference.html')
    def doc(name):
        return json.loads((directory / (name + '.json')).read_bytes())
    def save(name, value):
        (directory / (name + '.json')).write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n')
    cinema = doc('kinopoisk')
    first, second = cinema['shelves'][0]['items'][:2]
    cinema['shelves'] = [
        {'id':'personal_films','title':'Кино для вас','items':[first, second]},
        {'id':'continue_watching','title':'Продолжить просмотр','items':[dict(first, positionMs=5000, durationMs=31000, lastUsedAt='2026-11-19T19:00:00Z')]},
        {'id':'ott_top_10_monthly','title':'Топ-10 за месяц Кинопоиска','items':[second, first]},
        {'id':'favorites','title':'Моё избранное','items':[first]},
        {'id':'empty-series','title':'Новая пустая полка','items':[]}]
    save('kinopoisk', cinema)
    books=doc('bookmate')
    book=books['books'][0]['items'][0]
    book['description']='Проверочная аннотация своего издания.'
    books['books']=[{'id':'books_personal','title':'Книги для вас','items':[book]},
                    {'id':'books_top_month','title':'Топ-10 книг за месяц','items':[book]}]
    save('bookmate',books)
    music=doc('music')
    music['albums']=[{'id':'qa-album','title':'Проверочный альбом','image':'cover.png',
                      'artistIds':['qa-artist'],'trackIds':['qa-tone-first','qa-tone-next']}]
    music['shelves']=[{'id':'music-for-you','title':'Музыка для вас','items':['album:qa-album','artist:qa-other']},
                      {'id':'music-popular','title':'Популярная музыка','items':['track:qa-tone-first','track:qa-tone-next']},
                      {'id':'in-style','title':'В стиле исполнителя','items':['album:qa-album','artist:qa-other']},
                      {'id':'listened-recently','title':'Слушали недавно','items':['track:qa-tone-next']}]
    music['artistsToSimilarItems']=[{'artistId':'qa-artist','similarItems':[{'type':'album','id':'qa-album'},{'type':'artist','id':'qa-other'}]}]
    save('music',music)
    # A binding selects the actual reference group if the viewer encodes it as a separate shelf.
    bindings={'schemaVersion':1,'ownerUid':OWNER,'mix':{'candidates':{'music_in_style':[
        {'shelfId':'in-style','referenceArtistId':'qa-artist'}]}}}
    save('storefront',bindings)


if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--output',type=Path,required=True)
    create(p.parse_args().output)
