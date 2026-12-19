"""Tests for preview_assets.py: python3 -m unittest test_preview_assets (from the tools folder)."""
import hashlib
import io
import os
import shutil
import struct
import tempfile
import unittest
import zipfile
from unittest import mock

import preview_assets as pa

JPEG_PLAIN = b"\xff\xd8" + b"\xff\xdb\x00\x04\x00\x00" + b"\xff\xda\x00\x02" + b"\x00" * 8 + b"\xff\xd9"
JPEG_EXIF = b"\xff\xd8" + b"\xff\xe1\x00\x0aExif\x00\x00ab" + JPEG_PLAIN[2:]
JPEG_XMP = b"\xff\xd8" + b"\xff\xe1\x00\x1ehttp://ns.adobe.com/xap/1.0/" + JPEG_PLAIN[2:]


def png(*chunks):
    out = b"\x89PNG\r\n\x1a\n"
    for kind, body in chunks:
        out += struct.pack(">I4s", len(body), kind) + body + b"\0\0\0\0"
    return out


class PreviewAssetsTest(unittest.TestCase):
    def setUp(self):
        self.d = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.d)
        self.manifest = os.path.join(self.d, "m.sha256")
        p = mock.patch.object(pa, "MANIFEST", self.manifest)
        p.start(); self.addCleanup(p.stop)

    def apk(self, files, listed):
        with open(self.manifest, "w") as fh:
            fh.write("# test\n" + "".join("%s  %s\n" % (hashlib.sha256(b).hexdigest(), n) for n, b in listed.items()))
        path = os.path.join(self.d, "a.apk")
        with zipfile.ZipFile(path, "w") as z:
            for n, b in files.items():
                z.writestr(n, b)
        return path

    def run_check(self, files, listed):
        out = io.StringIO()
        with mock.patch("sys.stdout", out):
            rc = pa.check_apk(self.apk(files, listed))
        return rc, out.getvalue()

    def test_clean_apk_passes(self):
        files = {"assets/preview/art/a.jpg": JPEG_PLAIN, "assets/preview/logos/b.png": png((b"IHDR", b"x" * 13), (b"IEND", b"")),
                 "classes.dex": b"dex\nPreviewCatalog\0", "assets/dexopt/baseline.prof": b"x"}
        rc, out = self.run_check(files, {k: v for k, v in files.items() if k.startswith("assets/preview")})
        self.assertEqual(0, rc, out)

    def test_unlisted_and_changed_and_missing_assets_fail(self):
        rc, out = self.run_check({"assets/preview/art/new.jpg": JPEG_PLAIN, "assets/preview/art/a.jpg": JPEG_PLAIN + b"x"},
                                 {"assets/preview/art/a.jpg": JPEG_PLAIN, "assets/preview/art/gone.jpg": JPEG_PLAIN})
        self.assertEqual(1, rc)
        self.assertIn("not on the allowlist: assets/preview/art/new.jpg", out)
        self.assertIn("changed since the allowlist was written: assets/preview/art/a.jpg", out)
        self.assertIn("listed but not in the APK: assets/preview/art/gone.jpg", out)

    def test_raw_files_are_matched_by_hash_under_short_names(self):
        rc, out = self.run_check({"res/xY.mkv": b"clip-bytes"}, {"res/raw/demo_vod.mkv": b"other"})
        self.assertEqual(1, rc)
        self.assertIn("a raw file that isn't on the allowlist: res/xY.mkv", out)
        self.assertIn("listed but not in the APK: res/raw/demo_vod.mkv", out)

    def test_image_metadata_fails(self):
        for name, data, what in [("a.jpg", JPEG_EXIF, "EXIF"), ("b.jpg", JPEG_XMP, "XMP"),
                                 ("c.png", png((b"IHDR", b"x" * 13), (b"tEXt", b"Author\0me"), (b"IEND", b"")), "tEXt")]:
            n = "assets/preview/art/" + name
            rc, out = self.run_check({n: data}, {n: data})
            self.assertEqual(1, rc, name)
            self.assertIn("%s: %s" % (n, what), out)

    def test_debug_only_names_in_the_dex_fail(self):
        for bad in [b"LargeDemo", b"real-fixture", b"demo-large", b"PublicDemo", b"simulatedLoginError", b"Night of the Living Dead"]:
            rc, out = self.run_check({"classes2.dex": b"dex\n" + bad + b"\0"}, {})
            self.assertEqual(1, rc, bad)
            self.assertIn(bad.decode(), out)

    def test_clip_tags_beyond_the_allowed_set_fail(self):
        ff = mock.Mock(returncode=0, stdout='{"format":{"tags":{"encoder":"Lavf","comment":"made on /Users/someone"}},'
                                              '"streams":[{"index":0,"codec_type":"attachment","tags":{"language":"eng"}}],'
                                              '"programs":[{"tags":{"service_name":"Service01","service_provider":"Someone"}}]}')
        with mock.patch.object(pa.shutil, "which", return_value="/bin/ffprobe"), mock.patch.object(pa.subprocess, "run", return_value=ff):
            bad = pa.clip_metadata("/x.mkv")
        self.assertIn("format tag comment", bad)
        self.assertIn("stream 0 is an attachment", bad)
        self.assertIn("program tags ['service_provider']", bad)

    def test_classpath_resources_are_checked(self):
        """Second opinion #7: files at the APK's root (src/main/resources or a library's) are checked too."""
        lib = {"kotlin/collections/collections.kotlin_builtins": b"k", "META-INF/androidx.core_core.version": b"1",
               "DebugProbesKt.bin": b"x", "AndroidManifest.xml": b"m", "resources.arsc": b"r", "classes.dex": b"d"}
        rc, out = self.run_check(lib, {})
        self.assertEqual(0, rc, out)
        self.assertIn("3 classpath resources checked", out)
        rc, out = self.run_check(dict(lib, **{"preview/extra.json": b"{}", "META-INF/pic.png": png((b"IHDR", b"x" * 13))}), {})
        self.assertEqual(1, rc)
        self.assertIn("a classpath resource that isn't on the allowlist: preview/extra.json", out)
        self.assertIn("a classpath resource that isn't on the allowlist: META-INF/pic.png", out)
        rc, out = self.run_check(dict(lib, **{"preview/extra.json": b"{}"}), {"preview/extra.json": b"{}"})
        self.assertEqual(0, rc, out)
        rc, out = self.run_check(dict(lib, **{"META-INF/x.properties": b"name=PublicDemo"}), {})
        self.assertEqual(1, rc)
        self.assertIn("META-INF/x.properties holds the debug-only name 'PublicDemo'", out)

    def test_the_committed_allowlist_matches_the_source_folders(self):
        """So a changed or new preview asset can't ship without the allowlist being rewritten on purpose."""
        with mock.patch.object(pa, "MANIFEST", os.path.join(self.d, "fresh")):
            with mock.patch("sys.stdout", io.StringIO()):
                pa.write()
            fresh = open(os.path.join(self.d, "fresh")).read()
        self.assertEqual(open(os.path.join(pa.ROOT, "docs/design/demo-art/preview-assets.sha256")).read(), fresh)


    def test_no_keep_rule_names_debug_code(self):
        """R8 is off today (isMinifyEnabled = false), so nothing is kept or dropped by rules; if it's ever turned on, no
        keep rule may name the debug-only demo code (the dex check above still reads the APK either way)."""
        bad = []
        for dirpath, _, files in os.walk(pa.ROOT):
            if "/build" in dirpath or "/.git" in dirpath or "/.gradle" in dirpath:
                continue
            for f in files:
                if f.endswith((".pro", ".txt")) and ("proguard" in f or "rules" in f):
                    text = open(os.path.join(dirpath, f), errors="replace").read()
                    bad += ["%s: %s" % (f, w) for w in ("DemoMode", "LargeDemo", "PublicDemo", "MultiviewLeasePass", "src/debug") if w in text]
        self.assertEqual([], bad)
        gradle = open(os.path.join(pa.ROOT, "app/build.gradle.kts")).read()
        self.assertNotIn("keep", gradle.lower().split("buildtypes")[1].split("buildfeatures")[0].replace("keystore", ""))


if __name__ == "__main__":
    unittest.main()
