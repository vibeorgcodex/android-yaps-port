import base64
import importlib.util
import io
import json
import secrets
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'scripts'))
spec = importlib.util.spec_from_file_location('viewer_import', ROOT / 'scripts/import-viewer-session.py')
viewer = importlib.util.module_from_spec(spec)
spec.loader.exec_module(viewer)


class ViewerHandoff(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.path = Path(self.tmp.name)
        self.uid = str(secrets.randbelow(10**15) + 1)
        self.owner = self.file('owner.json', {'ownerUid':self.uid})
        self.kp = 'https://' + viewer.VIEWER + '/data_v3'
        self.books = 'http://' + viewer.BOOK_HOST + '/api-v1/'
        self.private = 'secret-never-transfer'
        self.signed = 'https://art.example/picture?Signature=' + self.private
        image = io.BytesIO()
        Image.new('RGB', (12, 12), 'red').save(image, format='PNG')
        self.art = image.getvalue()

    def file(self, name, data):
        p = self.path / name
        p.write_text(json.dumps(data))
        return p

    def entry(self, url, payload, *, status=200, page='one', resource='xhr', mime='application/json'):
        content = {'mimeType':mime}
        if isinstance(payload, bytes):
            content.update(text=base64.b64encode(payload).decode(), encoding='base64')
        elif payload is not None:
            content['text'] = json.dumps(payload)
        return {'pageref':page, '_resourceType':resource,
                'request':{'url':url, 'method':'GET', 'headers':[{'name':'Authorization','value':self.private}],
                           'cookies':[{'name':'x','value':self.private}]},
                'response':{'status':status,'content':content,'headers':[{'name':'Set-Cookie','value':self.private}]}}

    def test_cinema_har_extracts_referenced_binary_filters_others_and_preserves_occurrences(self):
        card = {'id':'12','type':'movie','title':'test', 'image':self.signed,
                'media':'https://clip.example/file?token=' + self.private}
        response = {'shelves':[{'id':'z','title':'same','items':[card,card]}, {'id':'a','title':'same','items':[]}]}
        entry = self.entry(self.kp+'?uid=p:'+self.uid,response)
        foreign = self.entry(self.kp+'?uid=p:'+str(int(self.uid)+1),{'shelves':[{'title':self.private,'items':[]}]},page='other')
        raw = self.file('source.har',{'log':{'entries':[foreign,entry,entry,self.entry(self.signed,self.art,mime='image/png'),
                                                        self.entry('https://other.example/account', b'unselected', mime='application/octet-stream')]}})
        dst = self.path / 'portable'
        report = viewer.export(self.owner,{'kinopoisk':[raw]},dst)
        data = json.loads((dst/'kinopoisk.json').read_text())
        self.assertEqual([s['id'] for s in data['cinema']], ['z','a'])
        self.assertEqual([t['id'] for t in data['cinema'][0]['items']], ['kp-12','kp-12'])
        one = data['cinema'][0]['items'][0]
        self.assertEqual((dst/one['image']).read_bytes(), self.art)
        self.assertNotIn('media', one)
        self.assertEqual(report['counts']['repeatResponseCaptures'],1)
        self.assertEqual(report['counts']['foreignOrUnboundResponses'],1)
        self.assertEqual(report['counts']['localAssetFiles'],1)
        self.assertEqual(len(list((dst/'assets').iterdir())),1)
        for p in dst.rglob('*'):
            if p.is_file():
                self.assertNotIn(self.private.encode(),p.read_bytes())
                self.assertEqual(p.stat().st_mode & 0o777,0o600)

    def test_both_documented_book_routes_only_and_declared_owner(self):
        def shelf(kind):
            return {'ownerPuid':self.uid,'shelves':[{'title':kind, 'items':[{'type':kind,'id':'id-x','title':'test'}]}]}
        rows = [self.entry(self.books+'recommendations',shelf('book')),
                self.entry(self.books+'audio-recommendations',shelf('audio')),
                self.entry(self.books+'guess',shelf('book')),
                self.entry('https://foreign.example/api-v1/recommendations',shelf('book')),
                self.entry(self.books+'recommendations',None,status=403)]
        f=self.file('both.har',{'log':{'entries':rows}})
        dst=self.path/'portable'
        report=viewer.export(self.owner,{'bookmate':[f]},dst)
        out=json.loads((dst/'bookmate.json').read_text())
        self.assertEqual(out['books'][0]['items'][0]['type'],'book')
        self.assertEqual(out['audiobooks'][0]['items'][0]['type'],'audiobook')
        self.assertEqual(report['counts']['acceptedResponses'],2)
        self.assertEqual(report['counts']['unsuccessfulResponses'],1)

    def test_document_membership_observed_without_identity_headers_and_foreign_tab_ambiguous(self):
        doc = self.entry('https://'+viewer.VIEWER+'/?uid='+self.uid, None,resource='document')
        data = self.entry(self.kp,{'shelves':[{'title':'owned','items':[]}]})
        raw=self.file('one.har',{'log':{'entries':[doc,data]}})
        viewer.export(self.owner,{'kinopoisk':[raw]},self.path/'owned')
        foreign=self.entry('https://'+viewer.VIEWER+'/?uid='+str(int(self.uid)+1), None,resource='document')
        mixed=self.file('mixed.har',{'log':{'entries':[doc,foreign,data]}})
        with self.assertRaises(viewer.CaptureProblem):
            viewer.export(self.owner,{'kinopoisk':[mixed]},self.path/'mixed')
        self.assertFalse((self.path/'mixed').exists())
        # A simulated identity header alone cannot bind a recommendation.
        data['request']['headers']=[{'name':'X-puid','value':self.uid}]
        unbound=self.file('none.har',{'log':{'entries':[data]}})
        with self.assertRaises(viewer.CaptureProblem):
            viewer.export(self.owner,{'kinopoisk':[unbound]},self.path/'none')

    def test_unseen_format_missing_body_and_partial_content_are_reported_without_metadata(self):
        ok=self.entry(self.kp+'?uid=p:'+self.uid,{'shelves':[{'title':'test','items':[]}]})
        unknown=self.entry(self.kp+'?uid=p:'+self.uid,{'secret':self.private})
        missing=self.entry(self.kp+'?uid=p:'+self.uid,None)
        media=self.entry(self.signed,self.art,status=206,mime='image/png')
        f=self.file('mix.har',{'log':{'entries':[ok,unknown,missing,media]}})
        report=viewer.export(self.owner,{'kinopoisk':[f]},self.path/'out')
        self.assertEqual(report['counts']['unrecognizedResponses'],1)
        self.assertEqual(report['counts']['missingResponseBodies'],1)
        self.assertNotIn(self.private,str(report))

    def test_saved_file_and_json_branches_cli_keep_public_url_and_reject_local_escape(self):
        item={'id':'sample','title':'Sample','image':'https://art.example/public.jpg','type':'book'}
        f=self.file('saved.json',{'ownerUid':self.uid,'shelves':[{'title':'books','items':[item]}]})
        out=self.path/'export'
        cmd=[sys.executable,str(ROOT/'scripts/import-viewer-session.py'),'--owner',str(self.owner),'--output',str(out),'--books-json',str(f)]
        result=subprocess.run(cmd,capture_output=True,text=True)
        self.assertEqual(result.returncode,0,result.stderr)
        self.assertNotIn(self.uid,result.stdout+result.stderr)
        self.assertEqual(json.loads((out/'bookmate.json').read_text())['books'][0]['items'][0]['image'],item['image'])
        self.assertIsNone(viewer.safe_local('../owner.json',out))
        self.assertFalse(viewer.public_reference('https://art.example/file?opaque='+self.private))
        self.assertFalse(viewer.public_reference('https://test.mediapers.yandex.net/internal'))
        self.assertEqual(subprocess.run(cmd,capture_output=True).returncode,2)

    def test_captured_ebook_is_converted_offline_and_mistyped_book_is_reported(self):
        book = {'id':'edition','type':'book','title':'Reading sample','media':self.signed}
        data = self.entry(self.books+'recommendations?uid='+self.uid,
                          {'shelves':[{'title':'Books','items':[book]}]})
        fb2 = b'<FictionBook><body><p>First page</p><p>Second page</p></body></FictionBook>'
        for index, (mime, expected) in enumerate([('application/fb2+xml', True), ('application/epub+zip', False)]):
            body = self.entry(self.signed, fb2, mime=mime)
            saved = self.file(f'ebook-{index}.har', {'log':{'entries':[data,body]}})
            dest = self.path/f'ebook-{index}'
            report = viewer.export(self.owner, {'bookmate':[saved]}, dest)
            entry = json.loads((dest/'bookmate.json').read_text())['books'][0]['items'][0]
            if expected:
                self.assertEqual((dest/entry['media']).read_text(), 'First page\n\nSecond page\n')
                self.assertEqual(report['counts']['localAssetFiles'], 1)
            else:
                self.assertNotIn('media',entry)
                self.assertEqual(report['counts']['unusableAssetReferences'],1)
            self.assertNotIn(self.private, json.dumps(entry))

    def test_missing_relative_kinopoisk_art_does_not_discard_its_owner_shelf(self):
        film = {'id':'31','title':'Sample','type':'movie','image':'pictures/absent.png'}
        page = self.entry(self.kp+'?uid=p:'+self.uid, {'shelves':[{'title':'Source shelf','items':[film]}]})
        source = self.file('absent.har', {'log':{'entries':[page]}})
        out = self.path/'absent'
        report = viewer.export(self.owner, {'kinopoisk':[source]}, out)
        self.assertEqual(report['counts']['kinopoiskItems'], 1)
        self.assertEqual(report['counts']['missingOrPrivateAssetReferences'], 1)
        self.assertNotIn('image', json.loads((out/'kinopoisk.json').read_text())['cinema'][0]['items'][0])


if __name__=='__main__':
    unittest.main()
