#!/usr/bin/env python3
"""Verify real storefront data stays typed and ordered when materialized into a demo or an owner build."""
import hashlib
import json
from pathlib import Path
import runpy
import sys
import tempfile
import unittest

from PIL import Image

SCRIPTS=Path(__file__).resolve().parents[1]/"scripts"
sys.path.insert(0,str(SCRIPTS))
package=runpy.run_path(str(SCRIPTS/"import-public-books.py"))["package"]


class PublicBookImport(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root=Path(self.temp.name)
        self.export=self.root/"export"
        self.export.mkdir()
        self.output=self.root/"assets"
        self.url="https://example.org/cover.png"
        Image.new("RGB",(13,19),"orange").save(self.root/"cover.png")
        self.cover_map=self.root/"covers.json"
        self.cover_map.write_text(json.dumps({self.url:"cover.png"}))
        self.write("coverage",{"mode":"anonymous","language":"ru","complete":False,"reasons":["pagination_contract_unresolved"],"finished":"2026-11-23T12:00:00Z"})
        book={"type":"book","uuid":"same","authors":["Автор"],"readers":[],"title":"Текст","cover":self.url,"age":"12+"}
        audio={"type":"audiobook","uuid":"same","authors":["Автор"],"readers":["Чтец"],"title":"Запись","cover":self.url}
        self.write("resources",[book,audio,{"type":"post_v6","uuid":"promo","resource":{"type":"audiobook","uuid":"same"}},
               {"type":"series","uuid":"serial","title":"Подборка"}])
        self.write("sections",[{"showcase":["ru","fiction","mixed"],"uuid":"first","title":"Сейчас",
                "placements":[{"type":"book","uuid":"same"},{"type":"post_v6","uuid":"promo"},{"type":"series","uuid":"serial"},{"type":"book","uuid":"same"}]},
                {"showcase":["ru","voice","audiobook"],"slug":"second","title":"Сейчас",
                 "placements":[{"type":"audiobook","uuid":"same"}]}])

    def write(self,name,value):
        (self.export/(name+".json")).write_text(json.dumps(value,ensure_ascii=False))

    def test_roles_order_identical_ids_and_coverage(self):
        result=package(self.export,self.output,self.cover_map)
        self.assertEqual((result["items"],result["shelves"],result["coversDownloaded"]),(4,2,1))
        path=self.output/"public_books/catalog.json"
        data=json.loads(path.read_text())
        self.assertEqual([r["items"] for r in data["shelves"]],[["book:bookmate-same","audiobook:bookmate-same","book:bookmate-same"],["audiobook:bookmate-same"]])
        self.assertEqual(data["items"][1]["subtitle"],"Автор")
        self.assertEqual(data["items"][1]["readers"],["Чтец"])
        self.assertFalse(data["coverage"]["complete"])
        self.assertEqual(data["coverage"]["finishedAt"],"2026-11-23T12:00:00Z")
        self.assertEqual(data["editorial"]["showcases"][0]["sections"][0]["items"],["book:bookmate-same","post_v6:bookmate-promo","series:bookmate-serial","book:bookmate-same"])
        self.assertEqual(data["items"][2]["target"],"audiobook:bookmate-same")
        for row in data["items"]:
            if not row["image"]: continue
            image=self.output/row["image"].removeprefix("asset:///")
            self.assertEqual(hashlib.sha256(image.read_bytes()).hexdigest(),image.stem)
            self.assertNotIn("media",row)
        before=path.read_bytes()
        self.write("sections",[])
        with self.assertRaises(ValueError):package(self.export,self.output)
        self.assertEqual(path.read_bytes(),before)

    def test_remote_only_and_credentials(self):
        result=package(self.export,self.output)
        self.assertEqual((result["coversRemoteOnly"],result["coversDownloaded"]),(1,0))
        resources=json.loads((self.export/"resources.json").read_text())
        resources[0]["cover"]=self.url+"?X-Amz-Signature=PRIVATE"
        resources[0]["raw"]={"url":"https://books.yandex.ru/books/work?access_token=PRIVATE"}
        self.write("resources",resources)
        package(self.export,self.output)
        out=(self.output/"public_books/catalog.json").read_text()
        self.assertNotIn("PRIVATE",out)
        self.assertEqual(json.loads(out)["items"][0]["image"],"")
        self.write("coverage",{"mode":"personal","language":"ru"})
        with self.assertRaises(ValueError):package(self.export,self.output)


if __name__=="__main__":
    unittest.main()
