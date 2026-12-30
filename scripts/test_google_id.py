"""Tests for the Google app ID check: python3 -m unittest test_google_id (from the scripts folder). Made-up values only."""
import os
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
# Put together here, so this file never holds the shapes itself.
ID = "123456789012-" + "abcdefghijklmnopqrstuvwxyz012345" + ".apps." + "googleusercontent.com"
SECRET = "GOC" + "SPX-" + "PLANTED_abcdefghijklmnopqrst"


class GoogleIdTest(unittest.TestCase):
    def setUp(self):
        self.d = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.d)
        self.home = self.d / "home"
        self.props = self.home / ".config/cats-eye/google-oauth.properties"
        self.props.parent.mkdir(parents=True)

    def have(self, text=None):
        self.props.write_text(text if text is not None else "id=%s\nsecret=%s\n" % (ID, SECRET))

    def check(self, *args, cwd=None):
        r = subprocess.run([sys.executable, str(ROOT / "scripts/google_id.py"), *map(str, args)], capture_output=True, text=True,
                           cwd=cwd or self.d, env=dict(os.environ, CATSEYE_SECRET_HOME=str(self.home)))
        for v in (ID, SECRET, ID.split(".")[0]):
            self.assertNotIn(v, r.stdout + r.stderr)  # matched, never shown
        return r.returncode

    def apk(self, *parts, name="a.apk"):
        with zipfile.ZipFile(self.d / name, "w", zipfile.ZIP_DEFLATED) as z:
            z.writestr("classes.dex", b"dex\n" + b"\0".join(parts))
        return self.d / name

    def test_an_ordinary_apk_must_not_hold_it(self):
        clean, both = self.apk(b"nothing"), self.apk(ID.encode(), SECRET.encode(), name="b.apk")
        for with_file in (False, True):
            if with_file:
                self.have()
            self.assertEqual(0, self.check("apk", clean))
            self.assertNotEqual(0, self.check("apk", both))
        for part in (ID.encode(), SECRET.encode(), SECRET.encode("utf-16-le"), ID.encode("utf-16-le"), ID.split(".")[0].encode()):
            self.assertNotEqual(0, self.check("apk", self.apk(part, name="c.apk")))

    def test_values_of_any_shape_are_found(self):
        self.have("id=some-other-looking-id\nsecret=another-kind-of-secret\n")
        self.assertNotEqual(0, self.check("apk", self.apk(b"another-kind-of-secret")))

    def test_a_build_meant_to_have_it_must_hold_both(self):
        both, one = self.apk(ID.encode(), SECRET.encode()), self.apk(ID.encode(), name="b.apk")
        self.assertNotEqual(0, self.check("apk", "--meant", both))  # no file to compare with
        self.have()
        self.assertEqual(0, self.check("apk", "--meant", both))
        self.assertNotEqual(0, self.check("apk", "--meant", one))
        self.assertNotEqual(0, self.check("apk", "--meant", self.apk(b"nothing", name="c.apk")))

    def test_the_repo_never_holds_it(self):
        repo = self.d / "repo"
        repo.mkdir()
        subprocess.run(["git", "init", "-q"], cwd=repo, check=True)
        (repo / ".gitignore").write_text("build/\n")
        (repo / "build").mkdir()
        (repo / "build/BuildConfig.java").write_text(ID)  # made by a build, never committed
        self.have()
        self.assertEqual(0, self.check("repo", cwd=repo))
        (repo / "new.txt").write_text("x " + SECRET)  # not even added yet
        self.assertNotEqual(0, self.check("repo", cwd=repo))
        self.assertNotEqual(0, self.check("tree", repo))

    def test_a_half_filled_file_stops_everything(self):
        clean = self.apk(b"nothing")
        for text in ("", "id=%s\n" % ID, "id=\nsecret=\n"):
            self.have(text)
            self.assertNotEqual(0, self.check("apk", clean), text and "half")

    def test_this_repo_is_clean(self):
        self.assertEqual(0, self.check("repo", cwd=ROOT))

    def test_release_and_build_use_it(self):
        s = (ROOT / "scripts/release.sh").read_text()
        self.assertLess(s.index("google_id.py repo"), s.index("./gradlew"))
        self.assertIn('else python3 scripts/google_id.py apk "$APK"; fi || fail', s)
        self.assertLess(s.index('google_id.py apk --meant "$APK"'), s.index('cp "$APK" "$OUT"'))
        self.assertIn("-house.apk", s)
        g = (ROOT / "app/build.gradle.kts").read_text()
        self.assertIn('gradleProperty("catseyeGoogle").orNull == "on"', g)
        self.assertNotIn("GOOGLE_ID=", g)
        self.assertEqual(1, len(re.findall(r"google-oauth\.properties\"\)", g)))


if __name__ == "__main__":
    unittest.main()
