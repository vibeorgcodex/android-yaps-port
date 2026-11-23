#!/usr/bin/env python3
"""Independent, offline account fixtures for home sections, chronological history and explicit bindings."""
import copy
import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"scripts"))
from personal_storefront import ROLES, collect_evidence, compose, inventory, validate

UID = "70000000000001"


def item(kind, key):
    return {"type":kind,"id":key,"title":"Source " + key}


def shelf(key, title, *items):
    return {"id":key,"title":title,"items":list(items)}


def pack(**shelves):
    rows = {s:[] for s in ("books","audiobooks","cinema","music")}
    rows.update(shelves)
    return {"schemaVersion":1,"ownerUid":UID,"shelves":rows,"children":{},"stations":[]}


def binding(**kw):
    return {"schemaVersion":1,"ownerUid":UID, **kw}


class Storefront(unittest.TestCase):
    def setUp(self):
        self.film = item("movie","kp-71")
        self.book = item("book","yb-b1")
        self.track = item("track","song1")
        self.audio = item("audiobook","yb-a1")

    def test_explicit_semantics_and_accurate_six_rails(self):
        c = pack(cinema=[shelf("watch_later","List",self.film), shelf("ott_top_10_monthly","Top",self.film)],
                 books=[shelf("monthly-top","Editions",self.book),shelf("books-for-you","Suggested",self.book)],
                 music=[shelf("chart","Популярная музыка",self.track),shelf("personal","Музыка для вас",self.track),
                        shelf("likes","Мне нравится",self.track)])
        out = compose(c)
        self.assertEqual([r["id"] for r in out["home"]],list(ROLES))
        self.assertEqual(out["home"][3]["items"],[{"type":"movie","id":"kp-71"}])
        self.assertEqual(out["recently"],[])
        self.assertEqual(out["home"][0]["items"],[{"type":"track","id":"song1"}])
        self.assertTrue(out["home"][3]["ranked"])
        self.assertNotIn("watch_later",str(out["home"][0]))
        validate(out,c)

    def test_events_from_three_services_and_resuming_without_timestamps(self):
        c = pack(cinema=[shelf("continue_watching","Continue",self.film)], books=[shelf("s","Print",self.book)],
                 music=[shelf("track","Track",self.track)],audiobooks=[shelf("n","Narration",self.audio)])
        ev = []
        for name,record,part in [
            ("bookmate", {"readingHistory":[{"item":{"id":"b1","type":"book"},"at":"2026-11-20T12:00:00+03:00","progressPercent":15}]},
             {"books":c["shelves"]["books"],"audiobooks":c["shelves"]["audiobooks"]}),
            ("music", {"recentTrackIds":["song1"],"history":[{"id":"song1","type":"track","action":"impression"}]},
             {"music":c["shelves"]["music"]}),
            ("kinopoisk", {"watchHistory":[{"id":71,"at":"2026-11-21","positionSeconds":58,"durationSeconds":100},
                                          {"id":71,"at":"2025-01-01","positionSeconds":2}]},{"cinema":c["shelves"]["cinema"]})]:
            ev.append(collect_evidence(name,{"ownerUid":UID,**record},part,UID))
        actual = compose(c,evidence=ev)
        self.assertEqual([e["type"] for e in actual["recently"]],["movie","book","track"])
        self.assertEqual(actual["serviceHistory"]["cinema"][0]["positionMs"],58000)
        self.assertEqual(actual["serviceHistory"]["books"][0]["progress"],.15)
        self.assertEqual(actual["serviceHistory"]["books"][0]["at"],"2026-11-20T09:00:00Z")
        self.assertNotIn("at",actual["serviceHistory"]["music"][0])
        self.assertNotIn(self.audio["id"],str(actual["recently"]))

    def test_true_event_only_metadata_gets_provider_validation_and_foreign_owner_rejected(self):
        normalized={"cinema":[]}
        old = {"id":331,"type":"FILM","nameRu":"Example","positionMs":11,"durationMs":49}
        ev = collect_evidence("kinopoisk", {"ownerUid":UID,"watchHistory":[old,{"id":91}],"favorites":[old]},normalized,UID)
        self.assertEqual(len(normalized["items"]),1)
        self.assertEqual(normalized["items"][0]["id"],"kp-331")
        c = pack()
        c["items"]=normalized["items"]
        out = compose(c,evidence=ev)
        self.assertEqual(out["home"][0]["id"],"favorites")
        self.assertEqual(out["home"][0]["sources"],["events/cinema/favorites"])
        self.assertEqual(out["recently"][0]["positionMs"],11)
        self.assertTrue(any(x.get("count")==1 for x in out["omissions"]))
        with self.assertRaises(ValueError):
            collect_evidence("kinopoisk",{"ownerUid":UID,"watchHistory":[{"owner":{"uid":"890"},"item":old}]},{"cinema":[]},UID)
        with self.assertRaises(ValueError):
            collect_evidence("kinopoisk",{"ownerUid":UID,"watchHistory":[dict(old,url="https://www.kinopoisk.ru/film/999/")]},
                             {"cinema":[]},UID)

    def test_last_used_orders_only_explicit_history_and_thematic_recommendation_route_is_preserved(self):
        history = shelf("continue_watching","Continue", self.film)
        library = shelf("watch_later","Queue",item("movie","kp-99"))
        print_row = shelf("topic","Autumn reading",self.book)
        c=pack(cinema=[history,library],books=[print_row])
        own=collect_evidence("kinopoisk",{"ownerUid":UID,"shelves":[
            dict(history,items=[dict(self.film,lastUsedAt="2026-11-21T20:00:00Z",positionMs=20)]),
            dict(library,items=[dict(library["items"][0],lastUsedAt="2026-11-23T20:00:00Z")])]},
            {"cinema":c["shelves"]["cinema"]},UID)
        recommendations=collect_evidence("bookmate",{"ownerUid":UID,"responses":{"recommendations":{"shelves":[print_row]}}},
                                         {"books":[print_row]},UID)
        result=compose(c,evidence=[own,recommendations])
        self.assertEqual(result["recently"],[{"type":"movie","id":"kp-71","at":"2026-11-21T20:00:00Z","positionMs":20}])
        self.assertEqual(result["home"][0]["sources"],["books/topic"])
        self.assertEqual(result["mix"][0]["id"],"yb-b1")

    def test_source_tags_extra_recommendation_entities_and_favorites_do_not_create_a_chart(self):
        reference_artist = item("artist","reference-artist")
        normalized = {"music":[shelf("s1","Curated",self.track),shelf("artists","Исполнители",reference_artist)]}
        raw = {"ownerUid":UID, "shelves":[{"id":"s1","title":"Curated","role":"musicForYou","items":["track:song1"]}],
               "tracks":[dict(self.track, liked=True)], "referenceArtistId":"reference-artist","similarAlbums":[item("album","release")],
               "history":[{"item":self.track,"action":"impression"}]}
        ev = collect_evidence("music",raw,normalized,UID)
        self.assertEqual(normalized["items"][0]["type"],"album")
        c = pack(music=normalized["music"])
        c["items"] = normalized["items"]
        compiled = compose(c,evidence=ev)
        self.assertEqual([r["id"] for r in compiled["home"]],["favorites","musicForYou"])
        self.assertEqual(compiled["recently"],[])
        self.assertEqual([m["id"] for m in compiled["mix"]],["release"])
        self.assertEqual(compiled["mix"][0]["referenceArtistId"],reference_artist["id"])

    def test_native_music_evidence_adds_only_verified_likes_to_favorites(self):
        with tempfile.TemporaryDirectory() as temp:
            folder=Path(temp)
            (folder/"sources").mkdir()
            packet={"schemaVersion":1,"uid":UID,"mainWave":{}}
            evidence={"uid":UID,"status":"verified","sources":[
                {"type":"liked_artist","access":"ok","items":[{"id":"source-a","name":"Example artist"}]},
                {"type":"liked_track","access":"blocked","items":[{"id":"private","name":"Skip"}]},
                {"type":"playlist_of_the_day","access":"ok","items":[{"id":"suggested","name":"Skip"}]}]}
            (folder/"sources/source-evidence.json").write_text(json.dumps(evidence))
            normalized={"music":[]}
            ev=collect_evidence("music",packet,normalized,UID,source_dir=folder)
            self.assertEqual(ev["favoriteItems"],[{"type":"artist","id":"source-a"}])
            c=pack()
            c["items"]=normalized["items"]
            out=compose(c,evidence=ev)
            self.assertEqual([r["id"] for r in out["home"]],["favorites"])
            self.assertEqual(out["mix"],[])
            self.assertEqual(out["recently"],[])

    def test_owner_rebinding_edits_only_requested_parts_and_rejects_unrecognized_selection(self):
        c = pack(books=[shelf("c","Reading",self.book),shelf("c","Different",self.audio)],
                 music=[shelf("for-you","Музыка для вас",self.track)])
        choices = inventory(c)
        self.assertEqual([r["key"] for r in choices],["books/c","books/c~2","music/for-you"])
        prior = compose(c,binding(roles={"booksForYou":["books/c"]},recently=[{"type":"track","id":"song1","at":"2025-01-02"}]))
        out = compose(c,binding(roles={"booksForYou":["books/c~2"]}), previous=prior)
        self.assertEqual(out["home"][1]["items"][0]["id"],self.audio["id"])
        self.assertEqual(out["home"][0],prior["home"][0])
        self.assertEqual(out["recently"],prior["recently"])
        self.assertEqual(out["mix"],prior["mix"])
        for bad in [binding(roles={"booksForYou":["music/for-you"]}),binding(ownerUid="8"),
                    binding(roles={"favorites":["missing/key"]}),binding(recently=[{"type":"track","id":"absent"}])]:
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                compose(c,bad)

    def test_public_top_must_be_a_verified_chart_and_never_contributes_to_private_likes_history_or_mix(self):
        c = pack()
        c["publicBookShowcase"]={"items":[item("book","bookmate-abc")],"shelves":[
                {"section":"monthly-top","showcase":["ru","root","mixed"],"title":"Топ за месяц","items":["book:bookmate-abc"]},
                {"section":"popular","showcase":["ru","root","mixed"],"title":"Популярное сейчас","items":["book:bookmate-abc"]}]}
        top = compose(c)
        self.assertEqual([r["id"] for r in top["home"]],["booksTop"])
        self.assertEqual(top["mix"],[])
        for role,index in [("booksForYou",0),("favorites",0),("booksTop",1)]:
            with self.subTest(role=role), self.assertRaises(ValueError):
                compose(c,binding(roles={role:[inventory(c)[index]["key"]]}))
        c["publicBookShowcase"]["shelves"].append(dict(c["publicBookShowcase"]["shelves"][0],section="another-monthly-top"))
        self.assertTrue(any(row["reason"]=="ambiguous_chart" for row in compose(c)["omissions"]))

    def test_substituted_catalog_membership_or_unsupported_history_claim_is_refused(self):
        c=pack(books=[shelf("monthly-top","Chart",self.book),shelf("more","Other", item("book","yb-other"))])
        original=compose(c)
        tampered=copy.deepcopy(original)
        tampered["home"][0]["items"][0]["id"]="yb-other"
        with self.assertRaises(ValueError):
            validate(tampered,c)
        for progress in (100, -.01, float("nan")):
            with self.subTest(progress=progress),self.assertRaises(ValueError):
                compose(c,binding(recently=[dict(type="book",id=self.book["id"],progress=progress)]))


if __name__=="__main__":
    unittest.main()
