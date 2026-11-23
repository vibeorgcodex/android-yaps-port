#!/usr/bin/env python3
"""Synthetic, offline regressions for the anonymous Bookmate navigation and coverage contract."""
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("book_showcases", ROOT / "scripts/fetch-book-showcases.py")
collector = importlib.util.module_from_spec(spec)
spec.loader.exec_module(collector)
BASE = collector.ORIGIN
ROOT_URL = BASE + collector.ROOT_ROUTE
NAV = BASE + "/api/v5/showcases/ru/sample/mixed/navigation"
CONTENT = BASE + "/api/v6/showcases/ru/sample/mixed/content"
SECTION = BASE + "/api/v5/showcases/ru/sample/mixed/sections/"
FINAL = {"has_more": False}


def position(slug="sample", kind="mixed"):
    return {"type": "showcase", "title": "Fixture", "params": {"slug": slug, "language": "ru", "content_type": kind}}


def nav(*positions):
    return {"navigation": {"positions": positions}}


def content(sections, meta=FINAL):
    return {"showcase": {"sections": sections}, "meta": meta}


def item(uid, kind="book"):
    return {"uuid": uid, "resource_type": kind, "title": uid, "authors_objects": [{"name": "Author"}],
            "narrators": [{"name": "Voice"}], "age_restriction": 0, "cover": {"large": "https://images.example/edition"}}


def section(slug, *items):
    return {"slug": slug, "uuid": "section-" + slug, "objects": list(items), "objects_type": "mixed", "title": slug}


class PublicShowcases(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.out = Path(self.temp.name) / "export"
        self.responses = {ROOT_URL: nav(position()), NAV: nav(position())}
        self.requested = []

    def fetch(self, url):
        self.requested.append(url)
        obj = self.responses[url]
        if isinstance(obj, collector.Failure):
            raise obj
        return 200, json.dumps(obj).encode()

    def run_crawl(self, offline=False, har=None, limit=100):
        fetch = collector.Fetcher(self.out, limit, offline, har, transport=self.fetch)
        return collector.Crawl(fetch).run()

    def output(self, name):
        return json.loads((self.out / (name + ".json")).read_text())

    def test_inline_collection_keeps_typed_members_and_self_reference_without_fetch(self):
        import collections
        crawl=object.__new__(collector.Crawl)
        crawl.resources={}
        crawl.unknown=collections.Counter()
        crawl.reasons=set()
        nested={"type":"bookshelf","uuid":"shelf","title":"Shelf","objects":[
            {"type":"comic","uuid":"first","title":"Comic"},
            {"type":"bookshelf","uuid":"shelf","title":"Shelf"},
            {"type":"book","uuid":"first","title":"Book"},{"type":"comic","uuid":"first","title":"Comic"}]}
        crawl.resource(nested)
        self.assertEqual(crawl.resources[("bookshelf","shelf")]["members"],
                         [{"type":r["type"],"uuid":r["uuid"]} for r in nested["objects"]])
        self.assertEqual(len(crawl.resources),3)

    def test_navigation_cycles_section_order_duplicates_promo_children_and_commit_hash_cache(self):
        first = item("one")
        wrapped = {"object_type": "post_v6", "object": {"uuid": "promo", "resource": item("two-audio", "audiobook")}}
        row = section("one", first, wrapped, first)
        self.responses[CONTENT] = content([row], {"next_url": "?page=2", "next_section_id": 2})
        self.responses[CONTENT + "?page=2"] = content([section("two", item("three"))], {"next_section_id": None})
        self.responses[SECTION + "one/resources"] = {"objects": [first, wrapped, first], "meta": FINAL}
        self.responses[SECTION + "two/resources"] = {"books": [item("three")], "meta": FINAL}
        report = self.run_crawl()
        self.assertTrue(report["complete"], report)
        self.assertEqual(report["counts"]["discoveredShowcases"], 1)
        self.assertEqual(report["counts"]["uniqueResources"], 4)
        self.assertEqual([s["slug"] for s in self.output("sections")], ["one", "two"])
        self.assertEqual([x["uuid"] for x in self.output("sections")[0]["placements"]], ["one", "promo", "one"])
        data = {r["uuid"]: r for r in self.output("resources")}
        self.assertEqual(data["promo"]["resource"], {"type": "audiobook", "uuid": "two-audio"})
        self.assertEqual(data["one"]["age"], 0)
        self.assertEqual((data["one"]["authors"], data["two-audio"]["readers"]), (["Author"], ["Voice"]))
        self.assertEqual(report["confirmedPagination"][0]["parameters"], ["page"])
        self.requested.clear()
        self.assertTrue(self.run_crawl(offline=True)["complete"])
        self.assertEqual(self.requested, [])

    def test_unresolved_cursor_typed_mixed_discrepancy_and_no_unverified_guesses(self):
        self.responses[CONTENT] = content([section("main", item("a"), item("b", "audiobook"))],
                                          {"next_section_id": 11, "has_footer": False})
        self.responses[SECTION + "main/resources"] = {"objects_type": "audiobook", "audiobooks": [item("b", "audiobook")]}
        report = self.run_crawl()
        self.assertFalse(report["complete"])
        self.assertCountEqual(report["reasons"], ["mixed_section_typed_subset", "pagination_contract_unresolved"])
        self.assertEqual(report["counts"]["placements"], 2)
        self.assertEqual(report["counts"]["uniqueResources"], 2)
        self.assertEqual(len(self.requested), 4)
        self.assertTrue(all("?" not in url for url in self.requested))
        self.assertEqual(len(report["unresolvedCursors"]), 2)

    def test_saved_client_pagination_is_verified_from_new_ids_with_no_auth(self):
        self.responses[CONTENT] = content([section("first")], {"next_section_id": 11})
        endpoint = CONTENT + "?section_cursor=11"
        self.responses[endpoint] = content([section("last")], {"next_section_id": None})
        self.responses.update({SECTION + key + "/resources": {"books": [], "meta": FINAL} for key in ("first", "last")})
        events = [{"startedDateTime": "2026-11-15T10:00:00Z",
                   "request": {"url": url, "method": "GET", "headers":[{"name":"User-Agent","value":"Browser"},
                                                                        {"name":"Sec-Fetch-User","value":"?1"}]},
                   "response": {"status": 200, "content": {"text": json.dumps(doc)}}} for url, doc in self.responses.items()]
        for secret in ("?uid=000000000", "?token=dont-save"):
            events.append({"request": {"url": CONTENT+secret, "method":"GET"},
                           "response": {"status":200, "content":{"text":json.dumps(content([]))}}})
        captured = Path(self.temp.name) / "anonymous.har"
        captured.write_text(json.dumps({"log": {"entries": events}}))
        report = self.run_crawl(True, captured)
        self.assertTrue(report["complete"], report)
        self.assertEqual(report["confirmedPagination"][0]["parameters"], ["section_cursor"])
        self.assertFalse(self.requested)
        self.assertTrue(all(row["acquiredAt"] == "2026-11-15T10:00:00+00:00" for row in self.output("requests")))
        all_outputs = "".join(p.read_text() for p in self.out.rglob("*.json"))
        self.assertNotIn("dont-save", all_outputs)
        self.assertNotIn("000000000", all_outputs)

    def test_stalled_identity_and_next_page_and_root_navigation_errors_are_not_empty_success(self):
        self.responses[CONTENT] = content([section("main")], {"next_url":"?section_id=11", "next_section_id":11})
        self.responses[CONTENT+"?section_id=11"] = self.responses[CONTENT]
        self.responses[SECTION+"main/resources"] = {"books": [], "meta":FINAL}
        report = self.run_crawl()
        self.assertFalse(report["complete"])
        self.assertIn("pagination_stalled", report["reasons"])
        self.assertEqual(report["counts"]["sections"], 1)
        self.assertEqual(report["confirmedPagination"], [])
        self.out = Path(self.temp.name)/"blocked"
        self.responses[ROOT_URL] = collector.Failure("proxy_connect_denied")
        report = self.run_crawl()
        self.assertFalse(report["complete"])
        self.assertEqual(report["counts"]["rootPositions"], 0)
        self.assertEqual(list((self.out/"raw").iterdir()), [])
        self.assertIsNone(self.output("requests")[0]["status"])

    def test_distinct_content_type_identity_and_safely_scoped_links(self):
        self.responses[ROOT_URL] = nav(position(), position(kind="audiobook"), {"type": "unmapped"})
        self.responses[NAV] = nav()
        self.responses[NAV.replace("/mixed/","/audiobook/")] = nav()
        self.responses[CONTENT.replace("/mixed/","/audiobook/")] = content([])
        row = section("mixed")
        row["all_url"] = "https://example.com/books/private"
        self.responses[CONTENT] = content([row])
        self.responses[SECTION+"mixed/resources"] = {"audiobooks": [], "meta": FINAL}
        report = self.run_crawl()
        self.assertEqual(report["counts"]["discoveredShowcases"], 2)
        self.assertEqual(report["unknownTypes"], {"navigation:unmapped":1})
        self.assertFalse(any("example.com" in u for u in self.requested))
        self.assertIsNone(collector.safe_url("https://api.bookmate.ru/api/v5/showcases/ru/sample/mixed/content?session=secret"))

    def test_request_limit_records_gaps_and_controlled_retries(self):
        report = self.run_crawl(limit=1)
        self.assertFalse(report["complete"])
        self.assertEqual(report["counts"]["apiAttempts"], 1)
        self.assertIn("request_limit", report["reasons"])
        self.assertEqual(collector.retry_delay(429, "6"), 6)
        self.assertIsNone(collector.retry_delay(429, "360"))
        self.assertIsNone(collector.retry_delay(403, None))

    def test_offline_root_http_failure_and_authenticated_capture_are_distinguished(self):
        capture = Path(self.temp.name)/"blocked.har"
        doc = {"request":{"url":ROOT_URL,"method":"GET"}, "response":{"status":403,"content":{}}}
        capture.write_text(json.dumps({"log":{"entries":[doc]}}))
        self.assertEqual(self.run_crawl(True, capture)["reasons"], ["http_error"])
        self.assertEqual(self.output("requests")[0]["status"], 403)
        doc["request"]["headers"] = [{"name":"X-Ya-Puid", "value":"hidden-user"}]
        doc["response"] = {"status":200, "content":{"text": json.dumps(nav(position()))}}
        capture.write_text(json.dumps({"log":{"entries":[doc]}}))
        self.assertEqual(self.run_crawl(True, capture)["reasons"], ["not_in_capture"])
        self.assertEqual(list((self.out/"raw").iterdir()), [])


if __name__ == "__main__":
    unittest.main()
