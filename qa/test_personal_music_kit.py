"""Music kit ownership, companions, topology and playback tests with synthetic records."""

import json
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "scripts"))
from personal_music import load_music_export
from personal_music_kit_fixture import create


class MusicKitChecks(unittest.TestCase):
    uid = "0000123"

    @classmethod
    def setUpClass(cls):
        cls.generated = tempfile.TemporaryDirectory()
        create(Path(cls.generated.name), cls.uid)

    @classmethod
    def tearDownClass(cls):
        cls.generated.cleanup()

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        shutil.copytree(self.generated.name, self.root, dirs_exist_ok=True)
        self.registry = self.root / "music-users.json"
        self.pack = self.root / ("personalized-music-" + self.uid) / "content-pack.json"

    def change(self, path, edit):
        value = json.loads(path.read_text())
        edit(value)
        path.write_text(json.dumps(value))

    def test_star_steps_queues_and_navigation(self):
        doc = load_music_export(self.pack, self.uid)
        wave, children = doc["musicWave"], doc["children"]
        main_id = wave["mainId"]
        self.assertEqual(len(wave["contextIds"]), 6)
        self.assertEqual(len(wave["nestedContextIds"]), 4)
        self.assertEqual([s["id"] for s in doc["stations"]], [main_id, *wave["contextIds"]])
        self.assertEqual(wave["eligibleByContext"][main_id], wave["contextIds"])
        self.assertEqual(wave["eligibleByContext"][wave["contextIds"][0]], wave["nestedContextIds"])
        self.assertEqual(
            wave["eligibleByContext"][wave["nestedContextIds"][0]],
            [wave["contextIds"][0], wave["nestedContextIds"][1]],
        )
        self.assertEqual(
            wave["contexts"][main_id]["introTrackIds"], ["qa-track-0", "qa-track-1", "qa-track-2"]
        )
        for key, c in wave["contexts"].items():
            playlist = children["station:" + key]
            self.assertEqual(playlist[0]["id"], c["previewTrackId"])
            self.assertCountEqual([row["id"] for row in playlist], c["poolTrackIds"])
            self.assertEqual(c["item"]["id"], key)
        expected = ["qa-track-1", "qa-track-2", "qa-track-0"]
        self.assertEqual([t["id"] for t in children["station:" + wave["contextIds"][0]]], expected)

    def test_presentation_assets_and_replies(self):
        result = load_music_export(self.registry, self.uid)
        ctx = result["musicWave"]["contexts"]["qa-context-0"]
        self.assertEqual(
            (ctx["shapeKey"], ctx["colorKey"], ctx["baseColor"], ctx["additionalColor"]),
            ("jazz", "orchid", "#944C99", "#D9C4DB"),
        )
        self.assertEqual(ctx["item"]["image"], ctx["artworkAsset"])
        self.assertTrue((self.root / ctx["artworkAsset"]).is_file())
        self.assertEqual(ctx["photoCrop"], {"x": 0, "y": 0, "width": 1, "height": 1})
        track = result["children"]["station:my-wave"][0]
        self.assertNotEqual(track["waveCutout"], track["artistImage"])
        self.assertEqual(track["replyLink"], "Развернуть")
        self.assertEqual(track["replyMeta"]["origin"], "synthetic-fixture")
        self.assertNotEqual(track["reply"], track["replyExpanded"])
        self.assertEqual(track["duration"], 31)
        self.assertTrue(track["audioIsPreview"])
        self.assertEqual(track["albumTitle"], "Проверочный альбом 0")
        self.assertEqual([r["id"] for r in result["children"]["album:qa-release-0"]], ["qa-track-0"])
        self.assertEqual(len(result["music"][-1]["items"]), 3)
        for field in ("media", "image", "waveCutout", "artistImage"):
            self.assertTrue((self.root / track[field]).is_file(), field)
        self.assertNotIn("source-evidence", json.dumps(result))

    def test_registry_picks_exact_owner_without_default(self):
        with self.assertRaisesRegex(ValueError, "no unique entry"):
            load_music_export(self.registry, "123")
        with self.assertRaisesRegex(ValueError, "different UID"):
            load_music_export(self.pack, "123")
        self.change(self.registry, lambda d: d["users"].append(dict(d["users"][0])))
        with self.assertRaisesRegex(ValueError, "no unique entry"):
            load_music_export(self.registry, self.uid)

    def test_missing_files_and_pending_evidence(self):
        evidence = self.pack.parent / "sources/source-evidence.json"
        self.change(evidence, lambda v: v.update(status="pending"))
        with self.assertRaisesRegex(ValueError, "source evidence"):
            load_music_export(self.pack, self.uid)
        self.change(evidence, lambda v: v.update(status="partial_verified"))
        (self.pack.parent / "media/preview.m4a").unlink()
        with self.assertRaisesRegex(ValueError, "missing referenced media"):
            load_music_export(self.pack, self.uid)

    def test_foreign_companion_and_changed_audio(self):
        manifest = self.pack.parent / "player-replies.json"
        self.change(manifest, lambda v: v.update(uid="123"))
        with self.assertRaisesRegex(ValueError, "different UID"):
            load_music_export(self.pack, self.uid)
        self.change(manifest, lambda v: v.update(uid=self.uid))
        with (self.pack.parent / "media/preview.m4a").open("ab") as audio:
            audio.write(b"invalid-after-export")
        with self.assertRaisesRegex(ValueError, "SHA-256"):
            load_music_export(self.pack, self.uid)

    def test_unavailable_photo_and_orphan_preview(self):
        self.change(self.pack, lambda d: d["tracks"][0].update(artistPhotoUrl="../unrelated.jpg"))
        with self.assertRaisesRegex(ValueError, "Unsafe relative"):
            load_music_export(self.pack, self.uid)
        self.change(self.pack, lambda d: d["tracks"][0].update(artistPhotoUrl="media/portrait.png"))
        self.change(self.pack, lambda d: d["contexts"][0].update(previewTrackId="unknown"))
        with self.assertRaisesRegex(ValueError, "not in the context pool"):
            load_music_export(self.pack, self.uid)


if __name__ == "__main__":
    unittest.main()
