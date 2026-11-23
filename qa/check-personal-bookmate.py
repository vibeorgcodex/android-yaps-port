#!/usr/bin/env python3
"""Offline contract tests for an authorized personal export. All identities and records are fixtures."""
import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
from personal_bookmate import BookmateExportError, BookmateResponseError, normalize


def edition(code, title, **extra):
    return dict(uuid=code, title=title, **extra)


def call(kind, result, seq):
    return {"request": {"jsonrpc": "2.0", "id": seq, "method": "tools/call",
                        "params": {"name": "recommend_books", "arguments": {"content_type": kind}}},
            "response": {"jsonrpc": "2.0", "id": seq,
                         "result": {"content": [{"type": "text", "text": json.dumps(result)}]}}}


class BookmateChecks(unittest.TestCase):
    def test_shelves_formats_and_source_order(self):
        rows = {"ownerUid": "12", "books": [{"title": "Печатные", "items": [
            edition("x01", "Вторая", rank=2), edition("x02", "Первая", rank=1),
            edition("x01", "Повтор", rank=3), edition("x05", "Тоже вторая", rank=2)]},
                {"title": "Следующая полка", "items": [edition("x01", "Вторая")]}],
                "audiobooks": [{"title": "Слушать", "items": [edition("x01", "Запись", type="AUDIO")]}]}
        books = normalize(rows, 12)
        self.assertEqual(list(books), ["books", "audiobooks"])
        self.assertEqual([r["title"] for r in books["books"]], ["Печатные", "Следующая полка"])
        self.assertEqual([r["title"] for r in books["books"][0]["items"]], ["Первая", "Вторая", "Тоже вторая", "Повтор"])
        self.assertEqual(books["audiobooks"][0]["items"][0]["type"], "audiobook")
        self.assertEqual(books["audiobooks"][0]["items"][0]["id"], "yb-x01")

    def test_normalized_card_and_app_asset_path(self):
        book = {"title": "Издание", "url": "https://books.yandex.ru/books/work-007/",
                "authors": [{"name": "Автор"}, "Соавтор"], "annotation": "Аннотация",
                "cover": {"large": "covers/original.webp"}}
        row = normalize({"owner": {"uid": 12}, "books": [book]}, "12")["books"][0]["items"][0]
        self.assertEqual((row["id"], row["subtitle"], row["description"], row["image"]),
                         ("yb-work-007", "Автор, Соавтор", "Аннотация", "covers/original.webp"))
        signed = "https://cdn.example.test/a?signature=fixture"
        card = normalize({"ownerUid": 12, "books": [edition("x12", "Обложка", cover_url=signed)]}, "12")["books"][0]["items"][0]
        self.assertEqual(card["image"], signed)
        self.assertNotIn("signature", card["url"])
        with self.assertRaises(BookmateExportError) as message:
            normalize({"ownerUid": 12, "books": [edition("x12","Ошибка",media="../private.txt")]},12)
        self.assertNotIn("private.txt", str(message.exception))

    def test_verified_identity_and_actual_edition_facts(self):
        work=edition("source-1","Книга",authors_objects=[{"name":"Первый"},{"name":"Второй"}],narrators=[{"name":"Чтец"}],
                     publisher="Издатель",isbn="9780000000002",pages=128,age_restriction="12+")
        row=normalize({"ownerUid":"12","books":[work]},"12")["books"][0]["items"][0]
        self.assertEqual(row["subtitle"],"Первый, Второй")
        self.assertEqual(row["bookDetails"],{"uuid":"source-1","authors":["Первый","Второй"],"readers":["Чтец"],
                                             "publisher":"Издатель","isbn":"9780000000002","pages":"128","age":"12+"})
        unverified=normalize({"ownerUid":"12","books":[{"id":"42","title":"Книга"}]},"12")["books"][0]["items"][0]
        self.assertNotIn("uuid",unverified.get("bookDetails",{}))

    def test_request_response_capture(self):
        plain = call("книга", {"items": [edition("book13", "Текст")]}, "req1")
        audio = call("аудиокнига", {"shelves": [{"title": "Короткое аудио", "items": [
            edition("audio15", "Авторская запись", content_type="аудиокнига")]}]}, "req2")
        shelves = normalize({"user": {"puid": "12"}, "mcp": [audio, plain]}, 12)
        self.assertEqual(shelves["audiobooks"][0]["title"], "Короткое аудио")
        self.assertEqual(shelves["books"][0]["items"][0]["title"], "Текст")
        audio["response"]["id"] = "wrong"
        with self.assertRaises(BookmateExportError):
            normalize({"ownerUid": "12", "mcp": [audio]}, 12)
        plain["request"]["params"]["name"] = "get_content_collections"
        with self.assertRaises(BookmateExportError):
            normalize({"ownerUid": "12", "mcp": [plain]}, 12)

    def test_route_exports_and_empty_personal_result(self):
        payload = {"ownerUid":12, "responses": {"recommendations": {"status": 200, "body": {"shelves": []}},
                    "audio-recommendations": {"status": 200, "body": {"items": [edition("rec", "Запись")]}}}}
        result = normalize(payload, 12)
        self.assertEqual(result["books"], [])
        named = normalize({"ownerUid": 12, "books": [{"title": "Пустая полка", "items": []}]}, 12)
        self.assertEqual(named["books"], [{"title":"Пустая полка", "items":[]}])
        self.assertEqual(result["audiobooks"][0]["items"][0]["title"], "Запись")
        self.assertEqual(normalize({"ownerUid": 12, "audiobooks":[]}, "12"), {"books":[],"audiobooks":[]})

    def test_basic_plan_with_explicit_result_types(self):
        pair = call("книга", {}, 4)
        pair["request"]["params"]["arguments"] = {}
        pair["response"]["result"] = {"structuredContent": {"items": [
            edition("same", "Текст", type="BOOK"), edition("same", "Запись", type="AUDIO")]}}
        result = normalize({"ownerUid": 12, "mcp": [pair]}, 12)
        self.assertEqual(result["books"][0]["items"][0]["title"], "Текст")
        self.assertEqual(result["audiobooks"][0]["items"][0]["title"], "Запись")
        del pair["response"]["result"]["structuredContent"]["items"][1]["type"]
        with self.assertRaises(BookmateExportError):
            normalize({"ownerUid": 12, "mcp": [pair]}, 12)

    def test_owner_is_required_and_nested_claims_must_agree(self):
        for payload in ({"books":[]},{"ownerUid":"13","books":[]},{"ownerUid":12,"user":{"puid":13},"books":[]},
                        {"ownerUid":12,"books":{"ownerUid":"13","shelves":[]}},{"user":{"id":12},"books":[]},
                        {"ownerUid":12,"responses":{"recommendations":[{"ownerUid":13,"items":[]}]}}):
            with self.subTest(payload=payload), self.assertRaises(BookmateExportError):
                normalize(payload,"12")

    def test_errors_and_invalid_shape(self):
        for status in (401,403,404,429,500,503):
            with self.subTest(status=status), self.assertRaisesRegex(BookmateResponseError, str(status)):
                normalize({"ownerUid":12,"responses":{"recommendations":{"status":status,"body":"private"}}},"12")
        for output in ({"error":{"code":-32600}},{"result":{"isError":True,"content":[]}}):
            with self.subTest(output=output), self.assertRaises(BookmateResponseError):
                normalize({"ownerUid":12,"books":{"jsonrpc":"2.0",**output}},"12")
        for book in ({"type":"audiobook","id":"x","title":"Запись"},{'title':'Без ID'},
                     {"id":"x","title":"Ссылка на аудио","url":"https://books.yandex.ru/audiobooks/abc/"}):
            with self.subTest(book=book), self.assertRaises(BookmateExportError):
                normalize({"ownerUid": 12, "books":[book]},12)
        with self.assertRaises(BookmateExportError):
            normalize({"ownerUid":12,"books":{"jsonrpc":"2.0","result":{"content":[{"type":"text","text":"not JSON"}]}}},12)


if __name__ == "__main__":
    unittest.main()
