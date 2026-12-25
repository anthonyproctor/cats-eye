#!/usr/bin/env python3
"""Local security and quality scan for a Cats Eye release. Nothing leaves the Mac except rule and database downloads.

    python3 scripts/scan.py --apk build/release/cats-eye-1.8.1.apk

Runs, in order:
  semgrep     rule packs p/kotlin, p/python, p/secrets, p/owasp-top-ten (the packs are downloaded; code is not sent,
              --metrics=off, no login, no version check)
  bandit      hub/
  osv-scanner the app's release runtime dependencies (a lockfile is written from Gradle's resolved tree) and any
              hub requirements file, matched against OSV databases downloaded to the local cache (offline matching)
  pip-audit   hub requirements files, if there are any. The hub's one dependency, python3-cryptography, comes from
              Debian apt (install.sh, Dockerfile), not pip, so there is no requirements file and pip-audit has nothing
              to check; the report says so. Debian security updates (apt) cover that package.
  detekt      app Kotlin sources (correctness, performance, style)
  MobSF       static analysis of the APK on a local server bound to 127.0.0.1, with every outbound call pointed at a
              dead local proxy and the domain malware lookup off

The gate fails (exit 1) on any HIGH or CRITICAL finding, or if a scanner is missing, breaks, or reports an error on
a file it was asked to scan (an incomplete scan never passes, M5). Everything is written to build/release/scan-report.md; raw tool output goes to build/release/scan/.
There are no ignore, baseline or suppression files: a false positive at high severity is reported to a person, not
silenced.
"""
import argparse
import json
import os
import re
import secrets
import shutil
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
HOME = Path.home()
MOBSF_VENV = HOME / ".local/share/mobsf-venv"
MOBSF_HOME = HOME / ".local/share/mobsf-home"
SEMGREP_PACKS = ("p/kotlin", "p/python", "p/secrets", "p/owasp-top-ten")
SEMGREP_TARGETS = ("app/src", "app/build.gradle.kts", "build.gradle.kts", "settings.gradle.kts", "hub", "tools", "scripts")
# Binary media isn't source: semgrep guesses a language from the extension (an MPEG-TS clip, `demo_ts.ts`, reads as
# TypeScript and fails to parse). Scope, not suppression: these paths are never scanned, whatever they hold.
SEMGREP_EXCLUDE = tuple("**/res/raw/*.%s" % ext for ext in ("ts", "m2ts", "mp4", "mkv", "webm", "mp3", "aac", "ogg", "wav"))
KOTLIN_SOURCES = ("app/src/main/java", "app/src/release/java")
OSV_DB_URL = "https://osv-vulnerabilities.storage.googleapis.com/%s/all.zip"
GATE = ("CRITICAL", "HIGH")
# Risks the owner accepted in writing (SECURITY.md, "Accepted risks"). Exact matches only: tool, rule and title.
# Each is still listed in every report; it just doesn't fail the gate. Nothing else may be added here without them.
ACCEPTED = {
    ("MobSF", "network", "Base config is insecurely configured to permit clear text traffic to all domains"):
        "Accepted by the owner 2026-11-29: the provider only serves http (see SECURITY.md).",
}
ORDER = {"CRITICAL": 0, "HIGH": 1, "MEDIUM": 2, "UNKNOWN": 3, "LOW": 4, "INFO": 5, "QUALITY": 6}


class ScanError(Exception):
    pass


def finding(tool, severity, rule, where, message, note=""):
    return {"tool": tool, "severity": severity, "rule": rule, "where": where,
            "message": " ".join(str(message).split())[:300], "note": note}


def need(binary):
    path = shutil.which(binary)
    if not path:
        raise ScanError("%s is not installed (brew install %s)" % (binary, binary))
    return path


def run(cmd, ok=(0,), **kw):
    p = subprocess.run(cmd, cwd=ROOT, capture_output=True, text=True, **kw)
    if p.returncode not in ok:
        tail = (p.stderr or p.stdout).strip().splitlines()[-5:]
        raise ScanError("%s exited %d: %s" % (Path(cmd[0]).name, p.returncode, " | ".join(tail)))
    return p


# ---- semgrep
def semgrep(out):
    exe = need("semgrep")
    raw = out / "semgrep.json"
    cmd = [exe, "scan", "--metrics=off", "--disable-version-check", "--json", "-o", str(raw), "--quiet"]
    for pack in SEMGREP_PACKS:
        cmd += ["--config", pack]
    for pattern in SEMGREP_EXCLUDE:
        cmd += ["--exclude", pattern]
    env = dict(os.environ, SEMGREP_SEND_METRICS="off", SEMGREP_ENABLE_VERSION_CHECK="0")
    run(cmd + [t for t in SEMGREP_TARGETS if (ROOT / t).exists()], ok=(0, 1), env=env)
    data = json.loads(raw.read_text())
    sev = {"CRITICAL": "CRITICAL", "ERROR": "HIGH", "HIGH": "HIGH", "WARNING": "MEDIUM", "MEDIUM": "MEDIUM",
           "INFO": "LOW", "LOW": "LOW"}
    res = []
    for r in data.get("results", []):
        meta = r["extra"].get("metadata", {})
        note = "impact %s, confidence %s" % (meta.get("impact", "?"), meta.get("confidence", "?"))
        res.append(finding("semgrep", sev.get(r["extra"].get("severity", ""), "UNKNOWN"), r["check_id"],
                           "%s:%d" % (r["path"], r["start"]["line"]), r["extra"].get("message", ""), note))
    errors = ["%s: %s" % (e.get("path", "?"), str(e.get("type"))[:60]) for e in data.get("errors", [])]
    return res, errors


# ---- bandit
def bandit(out):
    exe = need("bandit")
    raw = out / "bandit.json"
    run([exe, "-q", "-r", "hub", "-f", "json", "-o", str(raw)], ok=(0, 1))
    data = json.loads(raw.read_text())
    res = [finding("bandit", r["issue_severity"], "%s %s" % (r["test_id"], r["test_name"]),
                   "%s:%d" % (r["filename"], r["line_number"]), r["issue_text"],
                   "confidence %s" % r["issue_confidence"]) for r in data.get("results", [])]
    errors = ["%s: %s" % (e.get("filename"), e.get("reason")) for e in data.get("errors", [])]
    return res, errors


# ---- osv-scanner (offline matching against downloaded OSV databases)
def gradle_lockfile(out):
    """Writes a gradle.lockfile from the app's resolved release runtime classpath (what ships in the APK)."""
    p = run(["./gradlew", "--no-daemon", "-q", ":app:dependencies", "--configuration", "releaseRuntimeClasspath"])
    deps = set()
    for line in p.stdout.splitlines():
        m = re.search(r"--- ([\w.\-]+):([\w.\-]+):(\S+?)(?: -> (\S+))?(?: \([*cn]\))?\s*$", line)
        if m:
            g, a, v, resolved = m.groups()
            deps.add("%s:%s:%s" % (g, a, resolved or v))
    if not deps:
        raise ScanError("Gradle listed no release dependencies")
    lock = out / "gradle.lockfile"
    lock.write_text("".join("%s=releaseRuntimeClasspath\n" % d for d in sorted(deps)) + "empty=\n")
    return lock


def osv_db(ecosystem):
    # osv-scanner 2.x reads offline databases from <user cache>/osv-scalibr/<ecosystem>/all.zip. curl fetches them
    # (its own download can stall on IPv6 here); the zip is the public OSV export, so only the URL request leaves.
    db = HOME / "Library/Caches/osv-scalibr" / ecosystem / "all.zip"
    if not db.exists() or time.time() - db.stat().st_mtime > 12 * 3600:
        db.parent.mkdir(parents=True, exist_ok=True)
        tmp = db.with_suffix(".part")
        run(["curl", "-fsS", "--retry", "2", "-o", str(tmp), OSV_DB_URL % ecosystem])
        tmp.replace(db)


def cvss_band(score):
    if score >= 9:
        return "CRITICAL"
    if score >= 7:
        return "HIGH"
    if score >= 4:
        return "MEDIUM"
    return "LOW" if score > 0 else "UNKNOWN"


def osv(out, requirements):
    exe = need("osv-scanner")
    targets = [("gradle.lockfile", gradle_lockfile(out), "Maven")]
    targets += [("requirements.txt", r, "PyPI") for r in requirements]
    for _, _, eco in targets:
        osv_db(eco)
    raw = out / "osv.json"
    cmd = [exe, "scan", "source", "--offline", "--offline-vulnerabilities", "--format", "json"]
    for kind, path, _ in targets:
        cmd += ["-L", "%s:%s" % (kind, path)]
    p = run(cmd, ok=(0, 1))
    raw.write_text(p.stdout)
    data = json.loads(p.stdout or "{}")
    res = []
    for r in data.get("results") or []:
        for pkg in r.get("packages", []):
            name = "%s@%s" % (pkg["package"]["name"], pkg["package"]["version"])
            vulns = {v["id"]: v for v in pkg.get("vulnerabilities", [])}
            for g in pkg.get("groups", []):
                score = g.get("max_severity") or ""
                ids = g.get("ids", [])
                v = vulns.get(ids[0], {}) if ids else {}
                if score:
                    sev = cvss_band(float(score))
                else:
                    ghsa = (v.get("database_specific") or {}).get("severity", "")
                    sev = {"MODERATE": "MEDIUM"}.get(ghsa, ghsa) or "UNKNOWN"
                fixed = sorted({e["fixed"] for a in v.get("affected", []) for rg in a.get("ranges", [])
                                for e in rg.get("events", []) if "fixed" in e})
                res.append(finding("osv-scanner", sev, ", ".join(ids + v.get("aliases", [])), name,
                                   v.get("summary", ""), "CVSS %s; fixed in %s" % (score or "n/a", ", ".join(fixed) or "?")))
    return res, []


# ---- pip-audit (only when the hub has third-party dependencies)
def pip_audit(out, requirements):
    if not requirements:
        return [], [], ("skipped: no hub requirements file. The hub's one dependency, python3-cryptography, comes from "
                        "Debian apt (install.sh), which pip-audit can't check; apt security updates cover it")
    exe = need("pip-audit")
    res = []
    for req in requirements:
        raw = out / ("pip-audit-%s.json" % req.name)
        p = run([exe, "-r", str(req), "--format", "json"], ok=(0, 1))
        raw.write_text(p.stdout)
        for dep in json.loads(p.stdout or "{}").get("dependencies", []):
            for v in dep.get("vulns", []):
                # pip-audit gives no severity, so any known vulnerability counts as HIGH until a person looks.
                res.append(finding("pip-audit", "HIGH", v["id"], "%s@%s (%s)" % (dep["name"], dep["version"], req.name),
                                   v.get("description", ""), "fixed in %s" % (", ".join(v.get("fix_versions", [])) or "?")))
    return res, [], ""


# ---- detekt
def detekt(out):
    exe = need("detekt")
    sarif, txt = out / "detekt.sarif", out / "detekt.txt"
    inputs = ",".join(s for s in KOTLIN_SOURCES if (ROOT / s).exists())
    # Exit 2 means "issues found"; anything else non-zero is a crash.
    run([exe, "--input", inputs, "--report", "sarif:%s" % sarif, "--report", "txt:%s" % txt], ok=(0, 2))
    res = []
    for r in json.loads(sarif.read_text())["runs"][0].get("results", []):
        loc = r["locations"][0]["physicalLocation"]
        path = os.path.relpath(loc["artifactLocation"]["uri"].replace("file://", ""), ROOT)
        # detekt has no severity tiers (every SARIF result is "warning"), so it never gates.
        res.append(finding("detekt", "QUALITY", r["ruleId"].replace("detekt.", ""),
                           "%s:%d" % (path, loc["region"]["startLine"]), r["message"]["text"]))
    return res, []


# ---- MobSF (local server, static analysis only)
def free_port():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
    s.close()
    return port


def mobsf(out, apk):
    exe = MOBSF_VENV / "bin/mobsf"
    if not exe.exists():
        raise ScanError("MobSF is not installed in %s" % MOBSF_VENV.relative_to(HOME))
    if not apk or not Path(apk).is_file():
        raise ScanError("no APK to scan")
    MOBSF_HOME.mkdir(parents=True, exist_ok=True)
    key, port = secrets.token_hex(32), free_port()
    dead = "http://127.0.0.1:9"  # nothing listens here, so any outbound call from MobSF fails on the Mac
    java = os.environ.get("JAVA_HOME", "")
    env = dict(os.environ, MOBSF_HOME_DIR=str(MOBSF_HOME), MOBSF_API_KEY=key, MOBSF_DOMAIN_MALWARE_SCAN="0",
               MOBSF_UPSTREAM_PROXY_ENABLED="1", MOBSF_UPSTREAM_PROXY_TYPE="http", MOBSF_UPSTREAM_PROXY_IP="127.0.0.1",
               MOBSF_UPSTREAM_PROXY_PORT="9", MOBSF_VT_ENABLED="0", MOBSF_VT_UPLOAD="0",
               HTTP_PROXY=dead, HTTPS_PROXY=dead, http_proxy=dead, https_proxy=dead, ALL_PROXY=dead,
               NO_PROXY="", no_proxy="")
    if java:
        env["MOBSF_JAVA_DIRECTORY"] = str(Path(java) / "bin") + "/"
    log = open(out / "mobsf-server.log", "w")
    server = subprocess.Popen([str(exe), "127.0.0.1:%d" % port], cwd=str(MOBSF_HOME), env=env,
                              stdout=log, stderr=subprocess.STDOUT)
    base = "http://127.0.0.1:%d" % port
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def api(endpoint, fields=None, upload=None, timeout=60):
        headers = {"X-Mobsf-Api-Key": key}
        if upload:
            boundary = uuid.uuid4().hex
            body = ("--%s\r\nContent-Disposition: form-data; name=\"file\"; filename=\"%s\"\r\n"
                    "Content-Type: application/octet-stream\r\n\r\n" % (boundary, Path(upload).name)).encode()
            body += Path(upload).read_bytes() + ("\r\n--%s--\r\n" % boundary).encode()
            headers["Content-Type"] = "multipart/form-data; boundary=%s" % boundary
        else:
            body = urllib.parse.urlencode(fields or {}).encode()
            headers["Content-Type"] = "application/x-www-form-urlencoded"
        req = urllib.request.Request(base + endpoint, data=body, headers=headers)
        with opener.open(req, timeout=timeout) as r:
            return json.loads(r.read().decode())

    try:
        for _ in range(180):
            if server.poll() is not None:
                raise ScanError("MobSF server exited (see build/release/scan/mobsf-server.log)")
            try:
                opener.open(base + "/login/", timeout=2)
                break
            except (urllib.error.URLError, OSError):
                time.sleep(1)
        else:
            raise ScanError("MobSF server didn't start in 3 minutes")
        up = api("/api/v1/upload", upload=apk)
        api("/api/v1/scan", {"hash": up["hash"]}, timeout=3600)
        report = api("/api/v1/report_json", {"hash": up["hash"]}, timeout=600)
        card = api("/api/v1/scorecard", {"hash": up["hash"]}, timeout=600)
        (out / "mobsf.json").write_text(json.dumps(report, indent=1))
        (out / "mobsf-scorecard.json").write_text(json.dumps(card, indent=1))
        # Drop MobSF's own copy of this scan (it keeps each upload, ~485 MB, forever). The reports above are what
        # the release keeps; a failed delete never fails the scan.
        try:
            api("/api/v1/delete_scan", {"hash": up["hash"]}, timeout=120)
        except (urllib.error.URLError, OSError, ValueError):
            print("scan: MobSF delete_scan failed; remove ~/.local/share/mobsf-home/uploads by hand")
    except urllib.error.HTTPError as e:
        raise ScanError("MobSF API error %d on %s" % (e.code, e.url))
    finally:
        server.terminate()
        try:
            server.wait(timeout=20)
        except subprocess.TimeoutExpired:
            server.kill()
        log.close()
    sev = {"high": "HIGH", "warning": "MEDIUM", "hotspot": "MEDIUM", "info": "LOW"}
    res = []
    for level, label in sev.items():
        for item in card.get(level, []) or []:
            res.append(finding("MobSF", label, item.get("section", "?"), "APK (%s)" % item.get("section", "?"),
                               item.get("title", ""), "MobSF level %s" % level))
    note = "security score %s/100" % card.get("security_score", "?")
    return res, [], note


# ---- report
def md_escape(s):
    return str(s).replace("|", "\\|").replace("\n", " ")


def write_report(path, version, results, notes, errors, failed_tools):
    all_f = sorted((f for fs in results.values() for f in fs), key=lambda f: (ORDER.get(f["severity"], 9), f["tool"]))
    accepted = [f for f in all_f if (f["tool"], f["rule"], f["message"]) in ACCEPTED]
    gate = [f for f in all_f if f["severity"] in GATE and f not in accepted]
    lines = ["# Cats Eye %s scan report" % version, "",
             "Generated %s by scripts/scan.py. Every scanner ran on this Mac." % time.strftime("%Y-%m-%d %H:%M %Z"), ""]
    verdict = "FAIL" if gate or failed_tools else "PASS"
    lines += ["**Gate: %s** (%d HIGH or CRITICAL finding%s%s)" % (
        verdict, len(gate), "" if len(gate) == 1 else "s",
        "; scanners that didn't finish: " + ", ".join(failed_tools) if failed_tools else ""), ""]
    if accepted:
        lines += ["## Accepted (not gating)", ""] + ["- %s %s: %s. %s" % (
            f["tool"], f["severity"], md_escape(f["message"]), ACCEPTED[(f["tool"], f["rule"], f["message"])])
            for f in accepted] + [""]
    lines += ["| Tool | CRITICAL | HIGH | MEDIUM | UNKNOWN | LOW | INFO | QUALITY | Note |",
              "|---|---|---|---|---|---|---|---|---|"]
    for tool, fs in results.items():
        counts = [sum(1 for f in fs if f["severity"] == s) for s in ("CRITICAL", "HIGH", "MEDIUM", "UNKNOWN", "LOW", "INFO", "QUALITY")]
        lines.append("| %s | %s | %s |" % (tool, " | ".join(map(str, counts)), md_escape(notes.get(tool, ""))))
    for tool, errs in errors.items():
        if errs:
            lines += ["", "%s DID NOT FINISH: %d file%s it was asked to scan failed (this fails the gate): %s" % (
                tool, len(errs), "" if len(errs) == 1 else "s", md_escape("; ".join(errs[:10])))]
    for title, sevs in (("HIGH and CRITICAL (these fail the gate)", GATE), ("MEDIUM", ("MEDIUM",)),
                        ("UNKNOWN severity (needs a look)", ("UNKNOWN",)), ("LOW and INFO", ("LOW", "INFO"))):
        # Accepted items are listed once, under "Accepted (not gating)", and never counted as gating.
        fs = [f for f in all_f if f["severity"] in sevs and f not in accepted]
        lines += ["", "## %s: %d" % (title, len(fs)), ""]
        if fs:
            lines += ["| Severity | Tool | Rule | Where | Message | Note |", "|---|---|---|---|---|---|"]
            lines += ["| %s | %s | %s | %s | %s | %s |" % tuple(md_escape(f[k]) for k in
                      ("severity", "tool", "rule", "where", "message", "note")) for f in fs]
    q = [f for f in all_f if f["severity"] == "QUALITY"]
    if q:
        by_rule = {}
        for f in q:
            by_rule.setdefault(f["rule"], []).append(f)
        lines += ["", "## Kotlin quality (detekt, never gates): %d" % len(q), "", "| Rule | Count |", "|---|---|"]
        lines += ["| %s | %d |" % (r, len(v)) for r, v in sorted(by_rule.items(), key=lambda kv: -len(kv[1]))]
        lines += ["", "<details><summary>Every detekt finding</summary>", ""]
        lines += ["- %s %s: %s" % (f["where"], f["rule"], md_escape(f["message"])) for f in
                  sorted(q, key=lambda f: (f["rule"], f["where"]))]
        lines += ["", "</details>"]
    lines += ["", "Raw output: build/release/scan/. Suppressing a finding (ignore, baseline, nosec, MobSF suppression) is "
              "not allowed in this repo; report false positives instead.", ""]
    path.write_text("\n".join(lines))
    return gate


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", help="the built APK for MobSF")
    ap.add_argument("--out", default="build/release")
    a = ap.parse_args()
    out_dir = ROOT / a.out
    raw = out_dir / "scan"
    raw.mkdir(parents=True, exist_ok=True)
    version = re.search(r'versionName = "(.*)"', (ROOT / "app/build.gradle.kts").read_text()).group(1)
    requirements = sorted(p for p in (ROOT / "hub").glob("requirements*.txt"))
    results, notes, errors, failed = {}, {}, {}, []
    steps = [("semgrep", lambda: semgrep(raw)), ("bandit", lambda: bandit(raw)),
             ("osv-scanner", lambda: osv(raw, requirements)), ("pip-audit", lambda: pip_audit(raw, requirements)),
             ("detekt", lambda: detekt(raw)), ("MobSF", lambda: mobsf(raw, a.apk))]
    for name, step in steps:
        print("scan: %s ..." % name, flush=True)
        try:
            got = step()
            results[name], errors[name] = got[0], got[1]
            if len(got) > 2 and got[2]:
                notes[name] = got[2]
            if got[1]:  # a scanner error means part of the code wasn't scanned: the gate can't pass on that (M5)
                failed.append(name)
                notes[name] = "DID NOT FINISH: %d scan error%s (below)%s" % (
                    len(got[1]), "" if len(got[1]) == 1 else "s", "; " + notes[name] if notes.get(name) else "")
                print("scan: %s reported %d error(s): %s" % (name, len(got[1]), "; ".join(got[1][:3])), file=sys.stderr)
        except ScanError as e:
            results[name], errors[name] = [], []
            notes[name] = "DID NOT FINISH: %s" % e
            failed.append(name)
            print("scan: %s didn't finish: %s" % (name, e), file=sys.stderr)
    report = out_dir / "scan-report.md"
    gate = write_report(report, version, results, notes, errors, failed)
    for f in gate:
        print("  %s %s %s %s" % (f["severity"], f["tool"], f["where"], f["rule"]))
    print("scan: %d HIGH or CRITICAL; report in %s" % (len(gate), report.relative_to(ROOT)))
    if gate or failed:
        sys.exit(1)


if __name__ == "__main__":
    main()
