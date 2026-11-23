import importlib.util
import io
import json
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
RUN = ROOT/'.agents/skills/personal-android-build/scripts/run.py'
spec = importlib.util.spec_from_file_location('viewer_skill', RUN)
skill = importlib.util.module_from_spec(spec)
spec.loader.exec_module(skill)


class SkillCapture(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.dir = Path(self.tmp.name)
        self.uid = str(secrets.randbelow(10**15)+1)
        self.source = self.dir/'raw'
        self.source.mkdir()
        self.work = self.dir/'temporary'
        self.work.mkdir()
        self.out = self.dir/'transfer'
        self.out.mkdir()
        self.book = {'ownerUid':self.uid,'shelves':[{'title':'Sample shelf','items':[{'id':'edition','type':'book','title':'Example'}]}]}

    def convert(self, partial=False):
        return skill.resolve_captures(ROOT,sys.executable,self.source,self.work,self.out,self.uid,partial)

    def test_books_in_subdirectory_with_original_sources(self):
        (self.source/'bookmate').mkdir()
        (self.source/'bookmate/books.json').write_text(json.dumps(self.book))
        (self.source/'kinopoisk.json').write_text(json.dumps({'ownerUid':self.uid,'cinema':[]}))
        (self.source/'music.json').touch()
        paths, report = self.convert()
        self.assertEqual(paths[0], '--bookmate')
        self.assertTrue(paths[1].is_file())
        self.assertEqual(report['counts']['bookmateItems'],1)
        self.assertEqual(len(list(self.source.rglob('books.json'))),1)
        self.assertTrue((self.out/'viewer-capture-report.json').exists())

    def test_conflict_with_original_ott_or_book_export_is_explicit(self):
        for a,b in [('kinopoisk.har','OTT.html'),('bookmate.har','books.json'),
                    ('bookmate.json','audiobooks.json'),('books.json','bookmate/books.json')]:
            x,y = self.source/a,self.source/b
            y.parent.mkdir(exist_ok=True)
            x.touch();y.touch()
            with self.subTest(), self.assertRaises(ValueError):
                self.convert()
            x.unlink();y.unlink()

    def test_strict_missing_signed_assets_requires_explicit_partial(self):
        (self.source/'books.json').write_text(json.dumps(dict(self.book,shelves=[{'title':'Sample','items':[
            {'id':'id','type':'book','title':'test','image':'https://art.example/missing?Signature=private-secret'}]}])))
        with self.assertRaisesRegex(ValueError,'incomplete'):
            self.convert()
        report=json.loads((self.out/'viewer-capture-report.json').read_text())
        self.assertEqual(report['counts']['missingOrPrivateAssetReferences'],1)
        with tempfile.TemporaryDirectory() as other:
            paths, report = skill.resolve_captures(ROOT,sys.executable,self.source,Path(other),self.out,self.uid,True)
            self.assertTrue(paths[1].exists())
            self.assertNotIn('private-secret',paths[1].read_text())

    def test_complete_prepare_from_raw_to_transfer_zip(self):
        # A tiny tagged checkout exercises the real builder + capture subprocesses offline.
        checkout=self.dir/'release';checkout.mkdir()
        shutil.copytree(ROOT/'scripts', checkout/'scripts', ignore=shutil.ignore_patterns('__pycache__'))
        def git(*args):
            subprocess.run(['git','-C',str(checkout),*args],check=True,capture_output=True)
        git('init','-q');git('add','scripts')
        git('-c','user.name=Fixture','-c','user.email=fixture@example.invalid',
            '-c','commit.gpgsign=false','commit','-q','-m','test fixture')
        git('tag',skill.RELEASE)
        (self.source/'books.json').write_text(json.dumps(self.book))
        response = subprocess.run([sys.executable,str(RUN),'prepare','--uid',self.uid,
                                   '--checkout',str(checkout),'--folder',str(self.source),'--output',str(self.out),
                                   '--enrich-metadata','--enrichment-budget','0'],
                                  capture_output=True,text=True)
        self.assertEqual(response.returncode, 0, response.stderr)
        obj=json.loads(response.stdout)
        self.assertEqual(obj['viewer_capture']['counts']['bookmateItems'],1)
        self.assertIn('enrichment',obj)
        self.assertEqual(obj['enrichment'].get('requests',0),0)
        self.assertTrue((self.out/'personal-input.zip').is_file())
        from zipfile import ZipFile
        with ZipFile(self.out/'personal-input.zip') as archive:
            self.assertFalse(any(name.endswith(('.har','books.json','capture-owner.json')) for name in archive.namelist()))
            self.assertTrue(any(n.endswith('personal/catalog.json') for n in archive.namelist()))
        offline = subprocess.run([sys.executable,str(RUN),'prepare','--uid',self.uid,
                                  '--checkout',str(checkout),'--folder',str(self.out/'personal-input.zip'),
                                  '--output',str(self.dir/'imported'),'--enrich-metadata','--enrichment-budget','0'],
                                 capture_output=True,text=True)
        self.assertEqual(offline.returncode,0,offline.stderr)
        self.assertNotIn('enrichment',json.loads(offline.stdout))



if __name__=='__main__':
    unittest.main()
