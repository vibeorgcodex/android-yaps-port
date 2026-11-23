#!/usr/bin/env python3
"""Offline regression checks for the owner-supplied music export."""

import copy
import json
from pathlib import Path
import plistlib
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
from personal_music import load_music_export, normalize


class PersonalMusicChecks(unittest.TestCase):
    uid = "123"

    def catalog(self):
        return {
            "schemaVersion": 1,
            "ownerUid": self.uid,
            "format": "music-export",
            "artists": [
                {"id": "a", "title": "Artist A", "image": "assets/artist.webp"},
                {"id": "b", "title": "Artist B"},
            ],
            "tracks": [
                {
                    "id": "x",
                    "title": "One",
                    "artistIds": ["a", "b"],
                    "albumId": "m",
                    "preview": "assets/preview.m4a",
                    "duration": 31,
                    "waveBucket": "#754CBC",
                },
                {
                    "id": "y",
                    "title": "Two",
                    "artistIds": ["b"],
                    "preview": "https://audio.example/clip.ogg",
                },
                {"id": "z", "title": "Three"},
            ],
            "albums": [
                {"id": "m", "title": "First record", "image": "assets/album.jpg", "artistIds": ["a"]}
            ],
            "playlists": [
                {"id": "p", "title": "Saved mix", "trackIds": ["y", "x", "y"]},
                {"id": "q", "title": "New list", "trackIds": []},
            ],
            "stations": [
                {
                    "id": "s",
                    "title": "Jazz",
                    "trackIds": ["x", "y"],
                    "artistIds": ["a"],
                    "image": "https://art.example/jazz.png",
                    "waveCutout": "assets/artist-cutout.png",
                }
            ],
            "shelves": [
                {
                    "id": "personal",
                    "title": "Selections",
                    "items": ["playlist:p", "album:m", "artist:a", "track:x"],
                },
                {"title": "More", "items": []},
            ],
        }

    def test_order_relations_and_media(self):
        source = self.catalog()
        before = copy.deepcopy(source)
        data = normalize(source, self.uid)
        self.assertEqual(source, before)
        self.assertEqual([s["title"] for s in data["music"]], ["Selections", "More"])
        self.assertEqual(
            [i["type"] for i in data["music"][0]["items"]], ["playlist", "album", "artist", "track"]
        )
        self.assertEqual(data["music"][1]["items"], [])
        linked = data["children"]
        self.assertEqual([t["id"] for t in linked["playlist:p"]], ["y", "x", "y"])
        self.assertEqual(linked["playlist:q"], [])
        self.assertEqual([t["id"] for t in linked["artist:a"]], ["x"])
        self.assertEqual([t["id"] for t in linked["artist:b"]], ["x", "y"])
        self.assertEqual([t["id"] for t in linked["album:m"]], ["x"])
        self.assertEqual(linked["station:s"], [linked["album:m"][0], linked["playlist:p"][0]])
        track = linked["station:s"][0]
        self.assertEqual(
            (
                track["media"],
                track["artistId"],
                track["artistImage"],
                track["relatedId"],
                track["albumTitle"],
            ),
            ("assets/preview.m4a", "a", "assets/artist.webp", "m", "First record"),
        )
        self.assertEqual(
            (track["image"], track["duration"], track["waveBucket"], track["subtitle"]),
            ("assets/album.jpg", 31, "#754CBC", "Artist A, Artist B"),
        )
        self.assertEqual(data["stations"][0]["waveCutout"], "assets/artist-cutout.png")
        self.assertEqual(data["stations"][0]["artistImage"], "assets/artist.webp")
        self.assertEqual(linked["station:s"][1]["media"], "https://audio.example/clip.ogg")
        self.assertNotIn("artistImage", linked["station:s"][1])

    def test_unavailable_metadata_and_empty_station(self):
        data = normalize(
            {
                "ownerUid": self.uid,
                "tracks": [{"id": "x", "title": "One"}],
                "stations": [{"id": "s", "title": "Empty", "trackIds": []}],
            },
            self.uid,
        )
        self.assertNotIn("media", data["music"][0]["items"][0])
        self.assertNotIn("image", data["stations"][0])
        self.assertEqual(data["children"]["station:s"], [])
        self.assertEqual(data["music"][0]["title"], "Треки")

    def test_owner_and_input_integrity(self):
        paths = [
            ("tracks", "artistIds", ["missing"]),
            ("playlists", "trackIds", ["missing"]),
            ("shelves", "items", ["album:missing"]),
            ("artists", "ownerUid", "987"),
            ("shelves", "ownerUid", "987"),
            ("tracks", "duration", True),
            ("tracks", "waveBucket", "#xyzxyz"),
        ]
        for group, field, val in paths:
            with self.subTest(group=group, field=field):
                payload = self.catalog()
                payload[group][0][field] = val
                with self.assertRaises(ValueError):
                    normalize(payload, self.uid)
        with self.assertRaises(ValueError):
            normalize(self.catalog(), "987")
        with self.assertRaises(ValueError):
            normalize({"stations": []}, self.uid)
        duplicate = self.catalog()
        duplicate["tracks"].append(duplicate["tracks"][0])
        with self.assertRaises(ValueError):
            normalize(duplicate, self.uid)
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "sample.json"
            path.write_text('{"ownerUid":"999","ownerUid":"123","tracks":[]}')
            with self.assertRaises(ValueError):
                load_music_export(path, self.uid)

    def test_resources_do_not_export_credentials_or_external_files(self):
        for url in (
            "http://audio.example/clip.mp3",
            "https://name:pass@audio.example/x",
            "https://audio.example/clip?access_token=fake",
            "file:///private/library/song",
            "../local/clip",
            "assets/%2e%2e/x",
            "//internal/path",
            "/abs/owner/private",
        ):
            with self.subTest(url=url):
                payload = self.catalog()
                payload["tracks"][0]["preview"] = url
                with self.assertRaises(ValueError):
                    normalize(payload, self.uid)

    def test_signed_references_only_for_build_materialization(self):
        private = "https://audio.example/clip?X-Amz-Signature=test-value&X-Amz-Expires=60"
        source = self.catalog()
        source["tracks"][0]["preview"] = private
        source["stations"][0]["waveCutout"] = private
        with self.assertRaises(ValueError) as failure:
            normalize(source, self.uid)
        self.assertNotIn("test-value", str(failure.exception))
        material = normalize(source, self.uid, allow_temporary_media=True)
        self.assertEqual(material["children"]["station:s"][0]["media"], private)
        self.assertEqual(material["stations"][0]["waveCutout"], private)
        for field in ["url", "preview"]:
            with self.subTest(field=field):
                src = copy.deepcopy(source)
                src["tracks"][0][field] = (
                    private if field == "url" else "https://audio.example/x?oauth_token=test-value"
                )
                with self.assertRaises(ValueError) as failure:
                    normalize(src, self.uid, allow_temporary_media=True)
                self.assertNotIn("test-value", str(failure.exception))

    def test_owner_provided_apple_music_xml(self):
        lib = {
            "Tracks": {
                "8": {
                    "Name": "One",
                    "Artist": "Composer",
                    "Album": "Record",
                    "Track ID": 8,
                    "Persistent ID": "A1",
                    "Total Time": 62500,
                    "Location": "file:///private/user/Music.mp3",
                },
                "10": {"Name": "Two", "Track ID": 10, "Persistent ID": "A2"},
                "11": {"Name": "Video", "Track ID": 11, "Movie": True},
            },
            "Playlists": [
                {"Name": "Everything", "Master": True},
                {
                    "Name": "Ordered",
                    "Playlist Persistent ID": "F9",
                    "Playlist Items": [{"Track ID": i} for i in [10, 8, 10, 11]],
                },
            ],
        }
        source = {
            "ownerUid": self.uid,
            "format": "apple-music-xml",
            "xml": plistlib.dumps(lib).decode(),
            "resources": {"track:A1": {"preview": "assets/clip.m4a", "image": "assets/front.jpg"}},
            "stations": [{"id": "s", "title": "Station", "trackIds": ["A1"]}],
        }
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "music.json"
            path.write_text(json.dumps(source), encoding="utf-8")
            data = load_music_export(path, self.uid)
            file_source = dict(source)
            (Path(folder) / "Library.xml").write_text(file_source.pop("xml"), encoding="utf-8")
            file_source["xmlFile"] = "Library.xml"
            path.write_text(json.dumps(file_source), encoding="utf-8")
            self.assertEqual(load_music_export(path, self.uid), data)
            path.write_text(json.dumps({**file_source, "xmlFile": "../Library.xml"}), encoding="utf-8")
            with self.assertRaises(ValueError):
                load_music_export(path, self.uid)
        first = data["children"]["station:s"][0]
        self.assertEqual(
            (first["title"], first["subtitle"], first["albumTitle"], first["duration"]),
            ("One", "Composer", "Record", 62),
        )
        self.assertEqual((first["media"], first["image"]), ("assets/clip.m4a", "assets/front.jpg"))
        self.assertEqual([t["id"] for t in data["children"]["playlist:F9"]], ["A2", "A1", "A2"])
        self.assertNotIn("file:///private/", json.dumps(data))
        self.assertNotIn("media", data["children"]["playlist:F9"][0])
        for xml in ("not an XML catalog", "<plist><dict/></plist>"):
            with self.assertRaises(ValueError):
                normalize({**source, "xml": xml}, self.uid)


if __name__ == "__main__":
    unittest.main()
