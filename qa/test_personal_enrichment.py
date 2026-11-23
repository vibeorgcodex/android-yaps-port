"""Owner-side enrichment contracts. All provider replies and IDs are synthetic."""
import importlib.util
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
from urllib.error import HTTPError

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))
from personal_assets import AssetUnavailable
from personal_enrichment import DEEZER, KINO, KINO_UNOFFICIAL, Enricher, public_id
from personal_snapshot import _references

spec = importlib.util.spec_from_file_location("builder", ROOT / "scripts/build-personal.py")
builder = importlib.util.module_from_spec(spec)
spec.loader.exec_module(builder)


class MetadataTests(unittest.TestCase):
    def client(self, replies, budget=32):
        calls = []
        def fetch(url, headers):
            calls.append(url)
            self.assertNotIn("Authorization", headers)
            if url.startswith(DEEZER):
                self.assertNotIn("X-API-KEY", headers)
            else:
                self.assertEqual(headers["X-API-KEY"], "test")
            reply = replies[url]
            if isinstance(reply, Exception):
                raise reply
            return reply
        return Enricher(budget, fetch, {KINO:"test", KINO_UNOFFICIAL:"test"}, 0), calls

    def test_identity_not_inferred_from_names_or_opaque_owner_ids(self):
        examples = [
            ("movie", "hd-opaque", "https://hd.kinopoisk.ru/film/opaque", None),
            ("album", "123", "https://music.yandex.ru/album/123", None),
            ("track", "dz-13", "https://www.deezer.com/track/14", None),
            ("album", "local", "https://www.deezer.com/artist/14", None),
            ("album", "local", "https://www.deezer.com/ru/album/14", "14"),
            ("series", "local", "https://www.kinopoisk.ru/series/42/", "42"),
        ]
        for kind, identifier, url, expected in examples:
            with self.subTest(kind=kind, identifier=identifier):
                self.assertEqual(public_id(dict(type=kind,id=identifier,url=url)), expected)
        client, calls = self.client({})
        client.apply("music", {"items":[dict(type="track",id="123",title="Identical title")]})
        client.apply("kinopoisk", {"items":[dict(type="ott-title",id="hd-ab",title="Identical title")]})
        self.assertEqual(calls, [])

    def test_verified_track_resolves_existing_artist_and_complete_album_in_order(self):
        artist = {"id":3,"type":"artist","name":"Artist"}
        album = {"id":4,"type":"album","title":"Album"}
        def track(n):
            return {"id":n, "type":"track","title":f"Track {n}","artist":artist,"album":album,"preview":"https://elsewhere.invalid/sample"}
        primary = {"type":"track","id":"owner-entry","url":"https://deezer.com/track/1","title":"Owner title"}
        curator = {"type":"artist","id":"library-artist","url":"https://deezer.com/artist/3","title":"Owner artist"}
        source = {"music":[{"title":"Shelf","items":[primary]}],"items":[curator],"children":{"artist:library-artist":[]}}
        client, calls = self.client({
            DEEZER+"/track/1":track(1), DEEZER+"/artist/3":artist,
            DEEZER+"/album/4":{**album,"tracks":{"data":[track(2),track(1)]}},
        })
        client.apply("music",source)
        self.assertEqual(primary["artistId"], "library-artist")
        self.assertEqual(primary["relatedId"], "dz-4")
        self.assertEqual(primary["title"], "Owner title")
        self.assertEqual([entry["id"] for entry in source["children"]["album:dz-4"]], ["dz-2","owner-entry"])
        self.assertEqual(source["children"]["artist:library-artist"], [])
        self.assertEqual(source["music"][0]["items"], [primary])
        self.assertNotIn("media", source["children"]["album:dz-4"][0])
        self.assertEqual(len(calls),3)

    def test_exported_conflicting_artist_or_album_is_authoritative(self):
        entry = {"type":"track","id":"dz-1","title":"Owner title","relatedId":"owner-edition","artistId":"owner-credit"}
        client, _ = self.client({DEEZER+"/track/1":{"id":1,"title":"Other title",
            "artist":{"id":2,"name":"Another artist"},"album":{"id":3,"title":"Another album","cover_big":"https://example.invalid/a"}}})
        source = {"items":[entry]}
        client.apply("music",source)
        self.assertEqual([entry],source["items"])
        self.assertEqual(entry["artistId"],"owner-credit")
        self.assertEqual(entry["relatedId"],"owner-edition")
        for key in ("subtitle","albumTitle","image"):
            self.assertNotIn(key,entry)

    def test_partial_or_mismatched_providers_never_install_a_tracklist(self):
        album = dict(id="dz-2",type="album",title="A")
        client, _ = self.client({DEEZER+"/album/2": {"id":2,"type":"album","tracks":{"data":[],"next":"another"}},
            DEEZER+"/album/2/tracks?limit=100":{"data":[{"id":1,"title":"T"}],"next":"another"}})
        source = {"items":[album]}
        client.apply("music",source)
        self.assertEqual(source["children"], {})
        film = dict(id="kp-20",type="movie",title="Film")
        client, _ = self.client({KINO+"/v1.4/movie/20":{"id":21,"description":"wrong"},
            KINO_UNOFFICIAL+"/api/v2.2/films/20":{"kinopoiskId":20,"type":"TV_SERIES","description":"wrong type"}})
        client.apply("kinopoisk",{"items":[film]})
        self.assertNotIn("description",film)

    def test_throttled_and_budget_limited_imports_retain_source_entities(self):
        source = {"items":[dict(id=f"dz-{n}",type="artist",title="QA") for n in range(1,4)]}
        client, calls = self.client({DEEZER+"/artist/1":HTTPError(DEEZER,429,"quota",{},None)})
        client.apply("music",source)
        self.assertEqual(len(calls),1)
        self.assertEqual(len(source["items"]),3)
        self.assertEqual(client.stats["unavailable"],1)
        client, calls = self.client({},budget=0)
        client.apply("music",source)
        self.assertEqual(calls,[])
        self.assertEqual(client.stats["budgetReached"],1)

    def test_ott_catalog_link_enriches_title_without_changing_hd_identity(self):
        opaque = "a" * 32
        destination = "https://hd.kinopoisk.ru/film/" + opaque
        official = "https://www.kinopoisk.ru/series/83/"
        base = {"id":"hd-" + opaque, "type":"ott-title","title":"An owner series"}
        answer = {"id":83, "type":"tv-series", "year":2022, "seriesLength":32, "rating":{"kp":6.3}}
        with tempfile.TemporaryDirectory() as directory:
            directory = Path(directory)
            raw = directory / "ott.json"
            def prepare(rows):
                raw.write_text(json.dumps({"ownerUid":"41","shelves":[{"title":"Shelf","items":rows}]}))
                return builder.prepare("41", {"kinopoisk":str(raw)}, directory/"out", enrich_metadata=True)
            inputs = [dict(base,url=official),dict(base,url=destination,canonicalUrl=official),dict(base,url=destination)]
            with patch.dict("os.environ",{"YAPS_POISKKINO_API_KEY":"test"}), patch("personal_enrichment.request_json",return_value=answer) as fetch:
                folder, report = prepare(inputs)
                self.assertEqual(fetch.call_count,1)
                self.assertEqual(fetch.call_args.args[0], KINO + "/v1.4/movie/83")
                catalog = json.loads((folder / "assets/personal/catalog.json").read_text())
                _references(catalog,"41")
                direct, nested, unknown = catalog["shelves"]["cinema"][0]["items"]
                self.assertEqual(direct,nested)
                self.assertEqual((direct["id"],direct["type"],direct["url"]),("hd-"+opaque,"ott-title",destination))
                self.assertEqual((direct["kinopoiskUrl"],direct["subtitle"],direct["duration"]),(official,"2022",1920))
                self.assertEqual(direct["filmDetails"],{"rating":"6,3"})
                self.assertNotIn("filmDetails",unknown)
                self.assertEqual(report["enrichment"]["unmapped"],1)
                with self.assertRaisesRegex(ValueError,"conflicting"):
                    prepare([dict(base, url=official, kinopoiskUrl="https://www.kinopoisk.ru/film/99/")])

    def test_end_to_end_optional_images_data_and_snapshot_replay(self):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            source = base/"kinopoisk.json"
            movie = {"id":20, "type":"movie", "title":"Export title", "description":"Export synopsis",
                     "filmDetails":{"country":"Export country"}}
            source.write_text(json.dumps({"ownerUid":"41","shelves":[{"title":"Shelf","items":[movie]}]}))
            inputs = {"kinopoisk":str(source)}
            with patch("personal_enrichment.request_json",side_effect=AssertionError("implicit provider call")):
                folder, report = builder.prepare("41",inputs,base/"raw")
                self.assertNotIn("enrichment",report)
            answer = {"id":20,"type":"movie","description":"Service synopsis","genres":[{"name":"Drama"}],
                      "countries":[{"name":"Other country"}],"ageRating":6,"rating":{"kp":8.2},
                      "movieLength":103,"year":2012,"backdrop":{"url":"https://example.invalid/temporary.jpg"}}
            with patch.dict("os.environ",{"YAPS_POISKKINO_API_KEY":"test"}), \
                 patch("personal_enrichment.request_json",return_value=answer), \
                 patch.object(builder.PersonalAssets,"materialize",side_effect=AssetUnavailable("unavailable")):
                folder, report = builder.prepare("41", inputs, base/"ready", enrich_metadata=True)
                cat = json.loads((folder/"assets/personal/catalog.json").read_text())
                _references(cat,"41")
                enriched = cat["shelves"]["cinema"][0]["items"][0]
                self.assertEqual(enriched["filmDetails"],{"country":"Export country","age":"6+","rating":"8,2","genre":"Drama"})
                self.assertEqual((enriched["description"],enriched["duration"]),("Export synopsis",6180))
                self.assertNotIn("cinemaBackdrop",enriched)
                self.assertEqual(report["enrichment"]["artUnavailable"],1)
                movie["image"] = "https://example.invalid/export.jpg"
                source.write_text(json.dumps({"ownerUid":"41","shelves":[{"title":"Shelf","items":[movie]}]}))
                with self.assertRaises(AssetUnavailable):
                    builder.prepare("41",inputs,base/"strict",enrich_metadata=True)
            enriched["filmDetails"]["rating"]="11,0"
            with self.assertRaises(ValueError):
                _references(cat,"41")

if __name__ == "__main__":
    unittest.main()
