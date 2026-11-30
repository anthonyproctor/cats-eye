"""Tests for release.sh's install.sh step: python3 -m unittest test_release (from the scripts folder)."""
import hashlib
import os
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def step6():
    """The Python that release.sh runs to rewrite hub/install.sh (taken from the script, so the test runs the real thing)."""
    text = (ROOT / "scripts/release.sh").read_text()
    m = re.search(r"# ---- 6\..*?\npython3 - \"v\$VERSION\" <<'PY'\n(.*?)\nPY\n", text, re.S)
    assert m, "release.sh step 6 not found"
    return m.group(1)


class InstallShTest(unittest.TestCase):
    def test_release_sets_the_tag_and_checksums_in_install_sh(self):  # release check item 9
        d = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, d)
        shutil.copytree(ROOT / "hub", d / "hub", ignore=shutil.ignore_patterns("__pycache__"))
        s = (d / "hub/install.sh").read_text()
        s = re.sub(r'CATSEYE_REF:-v[^}]*}', "CATSEYE_REF:-v1.8.1}", s)
        s = re.sub(r"cats-eye/v[^/]*/hub/install\.sh", "cats-eye/v1.8.1/hub/install.sh", s)
        (d / "hub/install.sh").write_text(s)
        subprocess.run([sys.executable, "-", "v7.7.7"], input=step6(), text=True, cwd=d, check=True)
        out = (d / "hub/install.sh").read_text()
        self.assertIn('REF="${CATSEYE_REF:-v7.7.7}"', out)
        self.assertIn("cats-eye/v7.7.7/hub/install.sh", out)
        self.assertNotIn("v1.8.1", out)
        want = hashlib.sha256((d / "hub/catseye_hub.py").read_bytes()).hexdigest()
        self.assertIn('SUM_catseye_hub_py="%s"' % want, out)

    def test_the_committed_install_sh_matches_this_release(self):
        """The committed install.sh names this version's tag and this hub's checksum (so 1.13.0's v1.8.1 can't recur)."""
        version = re.search(r'versionName = "(.*)"', (ROOT / "app/build.gradle.kts").read_text()).group(1)
        s = (ROOT / "hub/install.sh").read_text()
        self.assertIn('REF="${CATSEYE_REF:-v%s}"' % version, s)
        self.assertIn("cats-eye/v%s/hub/install.sh" % version, s)
        self.assertIn(hashlib.sha256((ROOT / "hub/catseye_hub.py").read_bytes()).hexdigest(), s)


if __name__ == "__main__":
    unittest.main()
