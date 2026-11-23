#!/usr/bin/env python3
"""Exercise ebook conversion, source order, UTF-8 text assets and atomic error handling."""
import hashlib
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"scripts"))
from personal_assets import AssetError, PersonalAssets
from personal_ebook import EbookError, convert


class EbookChecks(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.store = PersonalAssets(self.root/"pack")

    def epub(self, change=None):
        entries = {
          "mimetype": "application/epub+zip",
          "META-INF/container.xml": '<container><rootfiles><rootfile full-path="EPUB/edition.opf"/></rootfiles></container>',
          "EPUB/edition.opf": '<package><manifest><item id="second" href="two.xhtml" media-type="application/xhtml+xml"/>'
             '<item id="first" href="../text/one.xhtml" media-type="application/xhtml+xml"/></manifest>'
             '<spine><itemref idref="first"/><itemref idref="second"/></spine></package>',
          "text/one.xhtml": '<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Metadata</title></head><body>'
             '<h1>Первая глава</h1><p>Фраза с <i>выделением</i>.</p><script>Script</script></body></html>',
          "EPUB/two.xhtml": '<html><body><h1>Вторая глава</h1><p>Новый абзац.</p></body></html>'}
        if change:
            entries.update(change)
        target=self.root/"book.epub"
        with zipfile.ZipFile(target,"w",compression=zipfile.ZIP_DEFLATED) as z:
            for name,data in entries.items(): z.writestr(name,data)
        return target

    def test_spine_paragraphs_and_pack_bytes(self):
        path=self.epub()
        expected="Первая глава\n\nФраза с выделением.\n\nВторая глава\n\nНовый абзац.\n".encode()
        self.assertEqual(convert(path),("epub",expected))
        uri=self.store.materialize(path.name,"text",self.root)
        self.assertEqual(uri,"asset:///personal/assets/"+hashlib.sha256(expected).hexdigest()+".txt")
        self.assertEqual((self.root/"pack"/uri[9:]).read_bytes(),expected)

    def test_fb2_body_order_and_encoding(self):
        fb=self.root/"ru.fb2"
        source='<?xml version="1.0" encoding="windows-1251"?><FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">' \
            '<description>Каталог</description><body><section><title><p>Заголовок</p></title><p>Глава <emphasis>один</emphasis>.</p>' \
            '<section><p>Следующая часть</p></section></section></body><binary>AAAA</binary></FictionBook>'
        fb.write_bytes(source.encode("cp1251"))
        self.assertEqual(convert(fb)[1].decode(),"Заголовок\n\nГлава один.\n\nСледующая часть\n")
        self.assertTrue(self.store.materialize(fb.name,"text",self.root).endswith(".txt"))

    def test_encrypted_chapter_refused_but_font_does_not_hide_book(self):
        template='<encryption><CipherData><CipherReference URI="{}"/></CipherData></encryption>'
        with self.assertRaisesRegex(EbookError,"Encrypted"):
            convert(self.epub({"META-INF/encryption.xml":template.format("text/one.xhtml")}))
        self.assertIsNotNone(convert(self.epub({"META-INF/encryption.xml":template.format("EPUB/style/font.otf")})))

    def test_archive_limits_external_references_and_invalid_books(self):
        with self.assertRaises(EbookError): convert(self.epub(),90)
        with self.assertRaises(EbookError): convert(self.epub({"META-INF/container.xml":'<container><rootfile full-path="../escape"/></container>'}))
        with self.assertRaises(EbookError): convert(self.epub({"mimetype":"application/zip"}))
        fb=self.root/"bad.fb2"
        for data in (b"<html><body>Error</body></html>",b"<!DOCTYPE FictionBook [<!ENTITY text 'private'>]><FictionBook><body><p>&text;</p></body></FictionBook>"):
            fb.write_bytes(data)
            with self.assertRaises(AssetError):self.store.materialize(fb.name,"text",self.root)
        self.assertEqual(list((self.root/"pack/personal/assets").iterdir()),[])


if __name__=="__main__":
    unittest.main()
