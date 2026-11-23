import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
from personal_sources import source_locations


class Sources(unittest.TestCase):
    def test_local_input_precedes_configured_export_templates(self):
        with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, {
            "YAPS_KINOPOISK_EXPORT": "/exports/{uid}/cinema.json", "YAPS_MUSIC_EXPORT": "/unused.json"
        }, clear=True):
            with source_locations("0004", {"music": "/here/music.json"}, Path(tmp)) as sources:
                self.assertEqual(sources, {"kinopoisk": "/exports/0004/cinema.json", "music": "/here/music.json"})

    def test_local_agent_can_collect_for_an_exact_uid_and_prepared_sources_take_priority(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            fixture = root / 'collector.py'
            fixture.write_text('import sys,json,pathlib\np=pathlib.Path(sys.argv[2]) / "books.json"\np.write_text(json.dumps({"ownerUid":sys.argv[1]}))\n')
            config = root / 'sources.json'
            config.write_text(json.dumps({'schemaVersion':1,'sources':{
                'bookmate':{'argv':[sys.executable,str(fixture),'{uid}','{output}'],'entry':'books.json'}}}))
            with patch.dict(os.environ, {'YAPS_COLLECTOR_CONFIG': str(config)}):
                with source_locations('0004', {'music':'/packs/{uid}.json'},root) as sources:
                    private = Path(sources['bookmate'])
                    self.assertEqual(json.loads(private.read_bytes()), {'ownerUid':'0004'})
                    self.assertEqual(sources['music'],'/packs/0004.json')
                self.assertFalse(private.exists())
                with source_locations('0004', {'bookmate':'/local.json'},root) as sources:
                    self.assertEqual(sources['bookmate'],'/local.json')

    def test_refuses_escaped_export(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)
            config=root / 'config.json'
            config.write_text(json.dumps({'schemaVersion':1,'sources':{'music':{'argv':['/bin/true'],'entry':'../other'}}}))
            with patch.dict(os.environ, {'YAPS_COLLECTOR_CONFIG':str(config)}):
                with self.assertRaises(ValueError), source_locations('55',{},root):
                    pass
