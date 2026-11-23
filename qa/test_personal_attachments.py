"""Only synthetic owner records and media. The inventory must never dereference an asset."""
import hashlib
import importlib.util
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))
from personal_attachments import Attachments
from personal_music_kit_fixture import create as create_music_kit

spec = importlib.util.spec_from_file_location("build_personal", ROOT / "scripts/build-personal.py")
builder = importlib.util.module_from_spec(spec)
spec.loader.exec_module(builder)
OWNER = "70000000000001"


def save(path, document):
    path.write_text(json.dumps(document, ensure_ascii=False), encoding="utf-8")


class PersonalAttachmentsChecks(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.base = tempfile.TemporaryDirectory()
        cls.fixture = Path(cls.base.name)
        subprocess.run([sys.executable, ROOT / "qa/create-personal-fixture.py", "--output", cls.fixture], check=True)

    @classmethod
    def tearDownClass(cls):
        cls.base.cleanup()

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.source = self.root / "owner"
        shutil.copytree(self.fixture, self.source)
        self.entries = json.loads((self.source / "media-by-id.json").read_bytes())["items"]
        self.locations = {"kinopoisk": self.source / "OTT.html"}

    def manifest(self, rows, owner=OWNER, directory=None):
        save((directory or self.source) / "media-by-id.json", {"schemaVersion": 1, "ownerUid": owner, "items": rows})

    def catalog(self, locations=None, **kwargs):
        folder, _ = builder.prepare(OWNER, locations or self.locations, self.root / "out", **kwargs)
        return json.loads((folder / "assets/personal/catalog.json").read_bytes())

    def test_exact_ott_plays_and_duplicate_shares_only_its_bytes(self):
        key = self.entries[0]["id"]
        for source in ["kinopoisk.json", "OTT.html"]:
            with self.subTest(source=source):
                model = self.catalog({"kinopoisk": self.source / source})
                first, second, repeat = model["shelves"]["cinema"][0]["items"]
                self.assertEqual(first, repeat)
                self.assertEqual(first["id"], key)
                data = (self.source / "downloads/quartz.mp4").read_bytes()
                self.assertEqual(first["media"], "asset:///personal/assets/" + hashlib.sha256(data).hexdigest() + ".mp4")
                self.assertEqual(len({first["image"], first["cinemaLogo"], first["cinemaBackdrop"]}), 3)
                self.assertNotIn("cinemaLogo", second)
                self.assertNotIn("media", second)
                self.assertTrue(second["image"].startswith("asset:///"))
                self.assertEqual(model["shelves"]["cinema"][1]["items"], [])

    def test_root_override_preempts_remote_source_and_preserves_same_title(self):
        nested = self.source / "provider"
        nested.mkdir()
        value = json.loads((self.source / "kinopoisk.json").read_bytes())
        a, b, c = value["shelves"][0]["items"]
        a["image"] = c["image"] = "https://example.org/obsolete.png"
        b.update(title=a["title"], image="separate.png")
        Image.new("RGB", (25, 18), "red").save(nested / "separate.png")
        save(nested / "export.json", value)
        with patch("personal_assets._remote", side_effect=AssertionError("Unexpected network media request")):
            result = self.catalog({"kinopoisk": nested / "export.json"}, source_folder=self.source)
        a, b, c = result["shelves"]["cinema"][0]["items"]
        self.assertEqual(a, c)
        self.assertEqual(a["title"], b["title"])
        self.assertNotEqual(a["image"], b["image"])
        self.assertNotIn("media", b)

    def test_ambiguous_identity_owner_typo_and_invalid_path(self):
        base = self.entries[0]
        (self.source / "escape").symlink_to(self.root)
        (self.root / "outside").write_bytes(b"outside")
        for rows, owner in [
            ([base, base], OWNER), ([base], "123"), ([dict(base, tiem="film")], OWNER),
            ([dict(base, type=[])], OWNER), ([dict(base, id="unknown")], OWNER),
            ([dict(base, type="playlist")], OWNER), ([dict(base, media="../outside")], OWNER),
            ([dict(base, media="escape/outside")], OWNER), ([dict(base, media="https://example.org/v")], OWNER),
            ([dict(base, media="absent.mp4")], OWNER), ([dict(base, media="cover.png")], OWNER),
        ]:
            self.manifest(rows, owner)
            with self.subTest(rows=rows, owner=owner), self.assertRaises(ValueError):
                self.catalog(allow_missing_media=True)

    def test_conflicting_global_and_provider_manifests_fail(self):
        clone = self.source / "sibling"
        shutil.copytree(self.fixture, clone)
        with self.assertRaisesRegex(ValueError, "same catalog key"):
            Attachments(OWNER, {"kinopoisk": clone / "OTT.html"}, self.source)

    def test_verified_audio_for_all_children_and_book_reader(self):
        music = self.source / "music.json"
        doc = json.loads(music.read_bytes())
        track = doc["tracks"][0]
        track["audioSha256"] = hashlib.sha256((self.source / "preview.m4a").read_bytes()).hexdigest()
        track["preview"] = "removed/old.m4a"
        save(music, doc)
        self.manifest([
            {"type": "track", "id": track["id"], "media": "preview.m4a"},
            {"type": "book", "id": "yb-qa-print-ledger", "textAsset": "chapter.txt"},
        ])
        model = self.catalog({"bookmate": self.source / "bookmate.json", "music": music})
        places = [item for entries in model["children"].values() for item in entries if item["id"] == track["id"]]
        self.assertGreaterEqual(len(places), 3)
        for item in places:
            self.assertEqual(Path(item["media"]).stem, track["audioSha256"])
        book = model["shelves"]["books"][0]["items"][0]
        self.assertEqual(book["media"], book["textAsset"])
        track["audioSha256"] = "0" * 64
        save(music, doc)
        with self.assertRaisesRegex(ValueError, "SHA-256"):
            self.catalog({"bookmate": self.source / "bookmate.json", "music": music})

    def test_companion_directory_overrides_verified_native_kit_media(self):
        kit = self.root / "music-kit"
        _, registry = create_music_kit(kit, OWNER, media=self.source)
        directory = kit / ("personalized-music-" + OWNER)
        pack = json.loads((directory / "content-pack.json").read_bytes())
        original = directory / "media/preview.m4a"
        original.rename(directory / "download.m4a")
        self.manifest([{"type": "track", "id": track["id"], "media": "download.m4a"}
                       for track in pack["tracks"]], directory=directory)
        model = self.catalog({"music": registry})
        first = model["children"]["station:" + model["musicWave"]["mainId"]][0]
        self.assertEqual(first["audioSha256"], hashlib.sha256((directory / "download.m4a").read_bytes()).hexdigest())
        self.assertEqual(Path(first["media"]).stem, first["audioSha256"])

    def test_folder_inventory_accepts_explicit_choice_of_html_or_neutral_export(self):
        command = [sys.executable, ROOT / "scripts/build-personal.py", "--uid", OWNER, "--folder", self.source,
                   "--kinopoisk", self.source / "OTT.html", "--output", self.root / "out", "--inventory"]
        rows = json.loads(subprocess.check_output(command))
        self.assertEqual(sum(row["type"] == "ott-title" for row in rows), 2)
        self.assertTrue(any(row["type"] == "audiobook" for row in rows))
        self.assertFalse((self.root / "out").exists())

    def test_inventory_prints_only_unique_keys_titles_without_media_or_changing_output(self):
        self.manifest([dict(self.entries[0], media="missing")])
        command = [sys.executable, ROOT / "scripts/build-personal.py", "--uid", OWNER, "--inventory", "--kinopoisk",
                   self.source / "OTT.html", "--output", self.root / "out"]
        rows = json.loads(subprocess.check_output(command))
        self.assertEqual(len(rows), 2)
        self.assertEqual(rows[0]["id"], self.entries[0]["id"])
        self.assertTrue(all(set(row) == {"type", "id", "title"} for row in rows))
        self.assertFalse((self.root / "out").exists())


if __name__ == "__main__":
    unittest.main()
