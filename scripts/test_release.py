"""Tests for release.sh's install.sh step: python3 -m unittest test_release (from the scripts folder)."""
import hashlib
import json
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
        hub = (ROOT / "hub/catseye_hub.py").read_text()
        for mod in set(re.findall(r"^\s*import (catseye_\w+)", hub, re.M)):  # the hub's own modules ship with it (1.30 shipped without them once)
            name = mod + ".py"
            self.assertIn(hashlib.sha256((ROOT / "hub" / name).read_bytes()).hexdigest(), s)
            self.assertIn('fetch %s "$APP/%s"' % (name, name), s)
        for gone in ("catseye_intros.py", "catseye_intro_job.py"):  # 1.36: the intro finder is removed
            self.assertNotIn("fetch %s" % gone, s)


def guard_fn():
    """release.sh's guard() function, taken from the script so the test runs the real thing."""
    text = (ROOT / "scripts/release.sh").read_text()
    m = re.search(r"\nguard\(\) \{.*?\n\}\n", text, re.S)
    assert m, "release.sh guard() not found"
    return m.group(0)


class HubTestsTest(unittest.TestCase):
    def test_release_runs_every_hub_test_module(self):
        """1.30 second review: release.sh ran only three of the hub's five test modules."""
        line = next(l for l in (ROOT / "scripts/release.sh").read_text().splitlines() if "cd hub && python3 -m unittest" in l)
        mods = sorted(p.stem for p in (ROOT / "hub").glob("test_*.py"))
        self.assertEqual(mods, sorted(re.findall(r"\btest_\w+", line)))


class PrivacyGuardTest(unittest.TestCase):
    """Final check 1.17 M3: the guard read an empty stdin (the heredoc replaced the pipe) and always passed."""

    def run_guard(self, files, planted="planted-private-string-7f3a"):
        d = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, d)
        (d / "patterns").write_text(planted + "\n")
        for name, body in files.items():
            (d / name).write_text(body)
        script = guard_fn() + 'PATTERNS="$1"; shift; printf "%s\\0" "$@" | guard "test"\n'
        return subprocess.run(["bash", "-c", script, "guard-test", str(d / "patterns")] + list(files), cwd=d,
                              capture_output=True, text=True)

    def test_a_planted_string_in_a_listed_file_fails(self):
        r = self.run_guard({"clean.txt": "nothing here\n", "leak.txt": "x planted-private-string-7f3a y\n"})
        self.assertEqual(1, r.returncode, r.stdout + r.stderr)
        self.assertIn("leak.txt", r.stdout)
        self.assertNotIn("clean.txt", r.stdout)
        self.assertNotIn("planted-private-string-7f3a", r.stdout + r.stderr)  # matched, never echoed

    def test_a_home_path_fails(self):
        r = self.run_guard({"notes.md": "see /" + "home/someone/project\n"})  # built here, so this file holds no home path
        self.assertEqual(1, r.returncode, r.stdout + r.stderr)

    def test_clean_files_pass_and_are_counted(self):
        r = self.run_guard({"a.txt": "fine\n", "b.txt": "also fine\n"})
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        self.assertIn("2 files checked", r.stdout)

    def test_a_literal_signing_password_fails(self):
        pw = "store" + "Password"  # split so this file never matches the guard itself
        for body in (pw + ' = "hunter2"', pw + "=hunter2", pw + ' "hunter2"', "key" + "Password: hunter2"):
            r = self.run_guard({"build.gradle.kts": body + "\n"})
            self.assertEqual(1, r.returncode, body)

    def test_a_password_read_from_properties_passes(self):
        r = self.run_guard({"build.gradle.kts": "store" + "Password = props.getProperty(\"x\")\nkey" + "Password = signingProps.getProperty(\"y\")\n"})
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)

    def test_a_private_key_header_fails(self):
        r = self.run_guard({"k.pem": "-----BEGIN " + "PRIVATE KEY-----\nAAAA\n"})
        self.assertEqual(1, r.returncode, r.stdout + r.stderr)

    def test_a_household_first_name_fails(self):  # 1.46; the names are split so this file doesn't hold them
        for name in ("An" + "thony", "Kel" + "sey"):
            for body in ("// asked by %s" % name, "%s's row" % name, "val %s = 1" % name.lower(), "loading%sHome" % name, name.upper()):
                r = self.run_guard({"notes.md": "fine\n" + body + "\n"})
                self.assertEqual(1, r.returncode, body)
                self.assertNotIn(name.lower(), (r.stdout + r.stderr).lower())  # said, never named
            r = self.run_guard({"notes.md": "Copyright 2026 %s P\n" % name})
            self.assertEqual(0, r.returncode, r.stdout + r.stderr)

    def test_the_household_phrase_fails(self):  # split, so this file doesn't hold it
        a, b = "in", "laws"
        for body in ("the %s-%s' login" % (a, b), "%s %s" % (a.title(), b), "%s%s" % (a, b), "their %s-%s" % (a, b[:-1])):
            r = self.run_guard({"notes.md": "fine\n" + body + "\n"})
            self.assertEqual(1, r.returncode, body)
        r = self.run_guard({"notes.md": "in law and in practice; laws in force; log in, laws; drawin-laws2\n"})
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)

    def test_the_github_address_and_the_credit_pass(self):
        acct = "an" + "thonyproctor"
        r = self.run_guard({"README.md": "https://github.com/%s/cats-eye and %s.github.io/apps\nA Doersam / Proctor Production\n" % (acct, acct)})
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)

    def test_the_repo_itself_passes_the_guard(self):
        root = Path(__file__).resolve().parent.parent
        files = subprocess.run(["git", "ls-files"], cwd=root, capture_output=True, text=True, check=True).stdout.split()
        script = guard_fn() + 'PATTERNS="$1"; shift; printf "%s\\0" "$@" | guard "repo"\n'
        d = Path(tempfile.mkdtemp()); self.addCleanup(shutil.rmtree, d)
        (d / "patterns").write_text("zz-" + "repo-self-check-q81" + "\n")
        r = subprocess.run(["bash", "-c", script, "g", str(d / "patterns")] + files, cwd=root, capture_output=True, text=True)
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)

    def test_an_empty_list_fails(self):
        r = self.run_guard({})
        self.assertEqual(1, r.returncode, r.stdout + r.stderr)


def loader():
    """release.sh's secret-pattern loader (step 1a), taken from the script."""
    text = (ROOT / "scripts/release.sh").read_text()
    m = re.search(r"# ---- 1a\..*?\npython3 - \"\$PATTERNS\" <<'PY'[^\n]*\n(.*?)\nPY\n", text, re.S)
    assert m, "release.sh step 1a not found"
    return m.group(1)


class EspnCookieGuardTest(unittest.TestCase):
    """1.33: release.sh refuses the ESPN cookies in the repo or the APK, in any common form. Fake values only."""
    S2 = "AEBreleasePlanted%2BS2%2Fcookie" + "x" * 40
    SWID = "{ABCDEF01-2345-6789-ABCD-EF0123456789}"

    def setUp(self):
        self.d = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.d)
        self.home = self.d / "home"
        (self.home / ".config/espn-draft").mkdir(parents=True)
        (self.home / ".config/espn-draft/config.json").write_text(json.dumps({"espn_s2": self.S2, "swid": self.SWID, "league_id": "1", "team_id": 1}))

    def load(self):
        pats = self.d / "patterns"
        r = subprocess.run([sys.executable, "-", str(pats)], input=loader(), text=True, capture_output=True,
                           env=dict(os.environ, CATSEYE_SECRET_HOME=str(self.home)))
        return r, pats

    def guard(self, pats, files):
        for name, body in files.items():
            (self.d / name).write_text(body)
        script = guard_fn() + 'PATTERNS="$1"; shift; printf "%s\\0" "$@" | guard "test"\n'
        return subprocess.run(["bash", "-c", script, "g", str(pats)] + list(files), cwd=self.d, capture_output=True, text=True)

    def test_every_form_of_the_cookie_fails(self):
        r, pats = self.load()
        self.assertEqual(0, r.returncode, r.stderr)
        import urllib.parse
        for body in ("val s2 = \"%s\"" % self.S2, urllib.parse.unquote(self.S2), self.SWID.strip("{}").lower(), self.SWID.upper(),
                     urllib.parse.quote(self.SWID, safe="")):
            g = self.guard(pats, {"Leak.kt": body + "\n"})
            self.assertEqual(1, g.returncode, body)
            self.assertNotIn(self.S2, g.stdout + g.stderr)
            self.assertNotIn(self.SWID.strip("{}"), g.stdout + g.stderr)
        self.assertEqual(0, self.guard(pats, {"Clean.kt": "nothing\n"}).returncode)

    def test_an_espn_s2_shaped_value_fails_even_if_unknown(self):
        r, pats = self.load()
        g = self.guard(pats, {"cfg.json": '{"espn_s2": "%s"}\n' % ("Zq9" * 30)})
        self.assertEqual(1, g.returncode)

    def test_values_never_reach_argv_and_bad_files_refuse(self):
        text = (ROOT / "scripts/release.sh").read_text()
        self.assertIn('python3 - "$PATTERNS" <<\'PY\' || fail', text)  # only the temp file's path is an argument
        (self.home / ".config/espn-draft/config.json").write_text("{not json")
        r, _ = self.load()
        self.assertNotEqual(0, r.returncode)
        (self.home / ".config/espn-draft/config.json").write_text("{}")
        r, _ = self.load()
        self.assertNotEqual(0, r.returncode)
        (self.home / ".config/espn-draft/config.json").unlink()
        # Someone's own copy of the repo (no ~/.config/cats-eye): skipped with a note, and the shape check still runs.
        r, pats = self.load()
        self.assertEqual(0, r.returncode, r.stderr)
        self.assertIn("no ESPN cookie values to check", r.stdout)
        self.assertEqual(1, self.guard(pats, {"cfg.json": '{"espn_s2": "%s"}\n' % ("Zq9" * 30)}).returncode)
        # The owner's machine (~/.config/cats-eye exists): a missing cookie file fails closed (review N2).
        (self.home / ".config/cats-eye").mkdir()
        r, _ = self.load()
        self.assertNotEqual(0, r.returncode)
        self.assertIn("refusing to release blind", r.stdout + r.stderr)

    def test_utf16_forms_fail(self):
        r, pats = self.load()
        self.assertEqual(0, r.returncode, r.stderr)
        for v in (self.S2, self.SWID.strip("{}")):
            (self.d / "classes.dex").write_bytes(b"\x00\x01" + v.encode("utf-16-le") + b"\x00")
            script = guard_fn() + 'PATTERNS="$1"; shift; printf "%s\\0" "$@" | guard "test"\n'
            g = subprocess.run(["bash", "-c", script, "g", str(pats), "classes.dex"], cwd=self.d, capture_output=True, text=True)
            self.assertEqual(1, g.returncode, v[:4])
            self.assertNotIn(v, g.stdout + g.stderr)


if __name__ == "__main__":
    unittest.main()
