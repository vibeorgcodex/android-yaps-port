"""Launch the installed Studio skill and collect through a trusted, synthetic owner-side command."""
import hashlib
import http.client
import importlib.util
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import unittest
from urllib.parse import urlsplit
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
UID = '70000000000001'


class StudioSkill(unittest.TestCase):
    def setUp(self):
        stage = tempfile.TemporaryDirectory()
        self.addCleanup(stage.cleanup)
        self.root = Path(stage.name)
        with ZipFile(ROOT/'distribution/personal-android-build-skill.zip') as skill:
            skill.extractall(self.root/'skill')
        launcher = self.root/'skill/personal-android-build/scripts/run.py'
        spec = importlib.util.spec_from_file_location('studio_launcher',launcher)
        mod = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(mod)
        checkout=self.root/'repo'
        checkout.mkdir()
        shutil.copytree(ROOT/'scripts',checkout/'scripts',ignore=shutil.ignore_patterns('__pycache__'))
        def git(*args):
            subprocess.run(['git','-C',checkout,*args],check=True,capture_output=True)
        git('init','-q');git('add','scripts')
        git('-c','user.name=QA','-c','user.email=qa@example.invalid','-c','commit.gpgsign=false','commit','-qm','QA fixture')
        git('tag',mod.RELEASE)
        raw=self.root/'raw';raw.mkdir()
        collector=self.root/'local_collector.py'
        self.ledger=self.root/'calls'
        collector.write_text(
            "import json, sys\nfrom pathlib import Path\n"
            "uid,out,ledger=sys.argv[1:]\nroot=Path(out); root.mkdir(exist_ok=True)\n"
            "with open(ledger,'a') as f: f.write(uid+'\\n')\n"
            "(root/'read.txt').write_text('Проверка открытого текста владельца. '*9)\n"
            "(root/'export.json').write_text(json.dumps({'ownerUid':uid,'books':[{'title':'Книги для вас','items':["
            "{'uuid':'studio-test','title':'Тестовая книга','author':'Автор','media':'read.txt'}]}],"
            "'audiobooks':[{'title':'Пустая полка','items':[]}]}))\n")
        config=self.root/'config.json'
        config.write_text(json.dumps({'schemaVersion':1,'sources':{'bookmate':{
            'argv':[sys.executable,str(collector),'{uid}','{output}',str(self.ledger)],'entry':'export.json'}}}))
        env={**os.environ,'YAPS_COLLECTOR_CONFIG':str(config)}
        for k in ('YAPS_KINOPOISK_EXPORT','YAPS_BOOKMATE_EXPORT','YAPS_MUSIC_EXPORT'):
            env.pop(k,None)
        self.process=subprocess.Popen([sys.executable,launcher,'studio','--checkout',checkout,'--folder',raw,
                                      '--output',self.root/'output'],stdout=subprocess.PIPE,stderr=subprocess.PIPE,
                                     text=True,env=env,start_new_session=True)
        self.addCleanup(self.stop)
        self.process.stdout.readline()
        address=urlsplit(self.process.stdout.readline().strip())
        self.assertEqual(address.hostname,'127.0.0.1')
        self.port=address.port
        self.origin='http://'+address.netloc
        self.token=address.fragment
        self.cookie=None

    def stop(self):
        if self.process.poll() is None:
            os.killpg(self.process.pid,signal.SIGTERM)
        self.process.communicate(timeout=15)

    def req(self,method,path,value=None,**extra):
        body=json.dumps(value).encode() if value is not None else None
        headers={'Origin':self.origin,'Content-Type':'application/json',**extra}
        if self.cookie: headers['Cookie']=self.cookie
        client=http.client.HTTPConnection('127.0.0.1',self.port,timeout=20)
        client.request(method,path,body=body,headers=headers)
        response=client.getresponse();raw=response.read();status=response.status
        cookie=response.getheader('Set-Cookie')
        if cookie:self.cookie=cookie.split(';')[0]
        client.close()
        return status,raw

    def test_private_origin_invokes_export_once_and_snapshot_is_readable_without_command_access(self):
        self.assertEqual(self.req('GET','/api/state')[0],401)
        self.assertEqual(self.req('GET','/',Host='another.invalid')[0],403)
        self.assertEqual(self.req('POST','/session',Authorization='Bearer '+self.token)[0],204)
        self.assertEqual(self.req('POST','/session',Authorization='Bearer '+self.token)[0],401)
        status,body=self.req('GET','/api/state')
        reply=json.loads(body);self.assertEqual(status,200)
        self.assertEqual(reply['sources']['books']['state'],'configured')
        self.assertEqual(reply['sources']['cinema']['state'],'absent')
        self.assertNotIn(b'local_collector.py',body)
        sample={'uid':UID,'enrichMetadata':True,'enrichmentBudget':0}
        self.assertEqual(self.req('POST','/api/prepare',{'uid':UID,'argv':['untrusted']})[0],409)
        self.assertEqual(self.req('POST','/api/prepare',{'uid':UID,'enrichMetadata':True,'enrichmentBudget':-1})[0],409)
        self.assertEqual(self.req('POST','/api/prepare',sample,Origin='http://untrusted.invalid')[0],403)
        self.assertFalse(self.ledger.exists())
        self.assertEqual(self.req('POST','/api/prepare',sample)[0],202)
        deadline=time.monotonic()+45
        while time.monotonic()<deadline:
            reply=json.loads(self.req('GET','/api/state')[1])
            if not reply['busy']:break
            time.sleep(.08)
        self.assertEqual(reply['phase'],'ready',reply['error'])
        self.assertEqual(self.ledger.read_text().splitlines(),[UID])
        self.assertEqual(reply['catalog']['enrichment'].get('requests',0),0)
        rows=reply['catalog']['shelves'];self.assertEqual([(r['service'],r['count']) for r in rows],[('books',1),('audiobooks',0)])
        entry=json.loads(self.req('GET','/api/shelf?index=0')[1])['items'][0]
        media=entry['media'];self.assertEqual(self.req('GET',media,Range='bytes=0-8')[0],206)
        self.assertEqual(self.req('GET','/media/../config.json')[0],404)
        self.assertEqual(self.req('GET','/download/apk')[0],404)
        self.assertEqual(self.req('GET','/download/zip')[0],200)
        digest=reply['catalog']['digest']
        self.assertEqual(self.req('POST','/api/build',{'uid':'007','digest':digest})[0],409)


if __name__=='__main__':
    unittest.main()
