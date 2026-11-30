"""Tests for scripts/scan.py's gate and report: python3 -m unittest test_scan (from the scripts folder)."""
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import scan  # noqa: E402

ACCEPTED_KEY = next(iter(scan.ACCEPTED))


def accepted_finding():
    tool, rule, message = ACCEPTED_KEY
    return scan.finding(tool, "HIGH", rule, "APK (network)", message)


class ReportTest(unittest.TestCase):
    def test_an_accepted_item_is_not_counted_under_the_gating_heading(self):  # release check item 10
        out = Path(tempfile.mkdtemp()) / "r.md"
        gate = scan.write_report(out, "9.9", {"MobSF": [accepted_finding()]}, {}, {}, [])
        text = out.read_text()
        self.assertEqual([], gate)
        self.assertIn("**Gate: PASS** (0 HIGH or CRITICAL findings)", text)
        self.assertIn("## HIGH and CRITICAL (these fail the gate): 0", text)
        self.assertIn("## Accepted (not gating)", text)
        # A real HIGH still lands under the heading.
        real = scan.finding("bandit", "HIGH", "B999 x", "hub/x.py:1", "real")
        scan.write_report(out, "9.9", {"MobSF": [accepted_finding()], "bandit": [real]}, {}, {}, [])
        self.assertIn("## HIGH and CRITICAL (these fail the gate): 1", out.read_text())


class GateTest(unittest.TestCase):
    """M5: a scanner that reports an error on a file it was asked to scan never lets the gate pass."""

    def run_main(self, semgrep_errors):
        out = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, out)
        steps = {"semgrep": lambda raw: ([], semgrep_errors), "bandit": lambda raw: ([], []),
                 "osv": lambda raw, req: ([], []), "pip_audit": lambda raw, req: ([], [], ""),
                 "detekt": lambda raw: ([], []), "mobsf": lambda raw, apk: ([], [], "")}
        with mock.patch.multiple(scan, **steps), mock.patch.object(sys, "argv", ["scan.py", "--out", os.path.relpath(out, scan.ROOT)]):
            try:
                scan.main()
                code = 0
            except SystemExit as e:
                code = e.code
        return code, (Path(out) / "scan-report.md").read_text()

    def test_a_scanner_error_fails_the_gate_and_says_so(self):
        code, text = self.run_main(["app/src/x.kt: Syntax error"])
        self.assertEqual(1, code)
        self.assertIn("**Gate: FAIL**", text)
        self.assertIn("scanners that didn't finish: semgrep", text)
        self.assertIn("semgrep DID NOT FINISH", text)

    def test_a_clean_run_passes(self):
        code, text = self.run_main([])
        self.assertEqual(0, code)
        self.assertIn("**Gate: PASS**", text)


class SemgrepScopeTest(unittest.TestCase):
    def test_binary_media_is_out_of_semgrep_scope(self):
        """The MPEG-TS demo clip isn't TypeScript. Checked against semgrep itself when it's installed."""
        self.assertTrue(any(p.endswith("/res/raw/*.ts") for p in scan.SEMGREP_EXCLUDE))
        exe = shutil.which("semgrep")
        if not exe or not (scan.ROOT / "app/src/debug/res/raw/demo_ts.ts").exists():
            self.skipTest("semgrep or the demo clip isn't here")
        rule = Path(tempfile.mkdtemp()) / "rule.yml"
        rule.write_text("rules:\n- id: noop\n  languages: [typescript]\n  pattern: foo()\n  message: x\n  severity: INFO\n")
        cmd = [exe, "scan", "--metrics=off", "--disable-version-check", "--json", "--quiet", "--config", str(rule)]
        for p in scan.SEMGREP_EXCLUDE:
            cmd += ["--exclude", p]
        got = subprocess.run(cmd + ["app/src"], cwd=scan.ROOT, capture_output=True, text=True,
                             env=dict(os.environ, SEMGREP_SEND_METRICS="off"))
        scanned = json.loads(got.stdout)["paths"]["scanned"]
        self.assertNotIn("app/src/debug/res/raw/demo_ts.ts", scanned)


if __name__ == "__main__":
    unittest.main()
