#!/usr/bin/env bash
# Builds a Cats Eye release locally and checks it. It never publishes anything: uploading the APK, tagging and
# writing release notes stay a separate, human step.
#
#   scripts/release.sh
#
# 1. Privacy guard: refuses if the repo (tracked files) or the APK holds a private string or a secret:
#    home-directory paths, private keys, keystore files, the TMDB or OpenSubtitles keys from ~/.config/cats-eye
#    (read here, compared, never printed), and any line of ~/.config/cats-eye/private-strings.txt (one per line:
#    names, addresses, anything that must never ship; that file stays outside the repo).
# 2. Tests: app unit tests, hub and CLI tests, the a11y checker's tests.
# 3. Build: the signed release APK (signing comes from ~/Documents/cats-eye-signing/keystore.properties).
# 4. Signer check: apksigner verifies the APK and its certificate must match the release key.
# 5. Scan: scripts/scan.py runs semgrep, bandit, osv-scanner, pip-audit (if the hub has dependencies), detekt and
#    MobSF on this Mac. It fails on any HIGH or CRITICAL finding or a scanner that didn't finish; everything else goes
#    to build/release/scan-report.md. Nothing is suppressed: a false positive is reported, never silenced.
# 6. Hub files: install.sh's checksums are rewritten for this release's hub files, and its REF (the default and the
#    download line in its header) is set to this release's tag, v<versionName>.
# Output: build/release/cats-eye-<version>.apk, build/release/SHA256SUMS and build/release/scan-report.md.
# Nothing is printed that's secret.
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT=$(pwd)
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
APKSIGNER=$(ls -d "$SDK"/build-tools/*/apksigner 2>/dev/null | sort | tail -1)
VERSION=$(grep -E 'versionName = "' app/build.gradle.kts | sed -E 's/.*"(.*)".*/\1/')
CODE=$(grep -E 'versionCode = ' app/build.gradle.kts | grep -oE '[0-9]+')
fail() { echo "release: $*" >&2; exit 1; }
echo "Cats Eye $VERSION (versionCode $CODE)"

# ---- 1. privacy guard (patterns are matched, never echoed)
guard() { # guard <label> <NUL-separated file list on stdin>: fails if any file holds a planted pattern from $PATTERNS
  # The list goes through a temp file: the heredoc below is python's stdin, so a pipe into python would be lost
  # (final check 1.17 M3: the guard used to read an empty list and always pass).
  local list rc
  list=$(mktemp) || return 1
  cat > "$list"
  python3 - "$1" "$PATTERNS" "$list" <<'PY'
import os, re, sys
label, pfile, lfile = sys.argv[1], sys.argv[2], sys.argv[3]
pats = [l.rstrip("\n") for l in open(pfile, encoding="utf-8") if l.strip()]
regexes = [re.compile(rb"/Users/[a-z][a-z0-9_-]+/(?!Library/Android)"), re.compile(rb"/home/[a-z][a-z0-9_-]+/"),
           re.compile(rb"-----BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY-----"), re.compile(rb"(?:store|key)Password\s*[=: ]\s*(?![\w.]+\()[^\s=]")]
allow = {"scripts/release.sh"}
bad = []
paths = [os.fsdecode(p) for p in open(lfile, "rb").read().split(b"\0") if p]
if not paths:
    print("Privacy guard (%s) got no files to check" % label)
    sys.exit(1)
checked = 0
for path in paths:
    if path in allow or not os.path.isfile(path):
        continue
    checked += 1
    data = open(path, "rb").read()
    hits = [p for p in pats if p.encode() in data] + [r.pattern.decode() for r in regexes if r.search(data)]
    if hits:
        bad.append("%s (%d match%s)" % (path, len(hits), "" if len(hits) == 1 else "es"))
if bad:
    print("Privacy guard (%s) found private strings in:" % label, *bad, sep="\n  ")
    sys.exit(1)
print("privacy guard (%s): %d files checked" % (label, checked))
PY
  rc=$?
  rm -f "$list"
  return $rc
}
PATTERNS=$(mktemp); trap 'rm -f "$PATTERNS"' EXIT
chmod 600 "$PATTERNS"
python3 - "$PATTERNS" <<'PY'
import json, os, sys
out = []
home = os.path.expanduser("~/.config/cats-eye")
for f, keys in (("tmdb.json", ("api_key_v3", "read_access_token")), ("opensubtitles.json", ("api_key", "password"))):
    try:
        d = json.load(open(os.path.join(home, f)))
        out += [str(d[k]) for k in keys if d.get(k) and len(str(d[k])) >= 8]
    except (OSError, ValueError):
        pass
try:
    out += [l.strip() for l in open(os.path.join(home, "private-strings.txt"), encoding="utf-8") if len(l.strip()) >= 3]
except OSError:
    pass
open(sys.argv[1], "w", encoding="utf-8").write("\n".join(out) + "\n")
PY
git ls-files -z | guard "repo" || fail "remove the private strings above before releasing"
echo "privacy guard: repo clean"

# ---- 2. tests
(cd hub && python3 -m unittest -q test_catseye_hub test_catseye_cli test_catseye_feeds test_catseye_intros test_catseye_intro_job) || fail "hub tests failed"
(cd tools && python3 -m unittest -q test_a11y_check test_cold_start test_problem_log) || fail "a11y checker, cold start or problem log tool tests failed"
(cd scripts && python3 -m unittest -q test_scan test_release) || fail "scan gate tests failed"

# ---- 3. build
./gradlew --no-daemon -q testDebugUnitTest assembleRelease || fail "build or app tests failed"
APK=app/build/outputs/apk/release/app-release.apk
[ -f "$APK" ] || fail "no release APK (is ~/Documents/cats-eye-signing/keystore.properties there?)"

# ---- 4. signer check (certificate digests are public; the key never leaves its file)
[ -n "$APKSIGNER" ] || fail "apksigner not found"
"$APKSIGNER" verify "$APK" >/dev/null || fail "the APK doesn't verify"
GOT=$("$APKSIGNER" verify --print-certs "$APK" | grep -m1 'SHA-256 digest' | awk '{print $NF}')
PROPS="$HOME/Documents/cats-eye-signing/keystore.properties"
WANT=$(python3 - "$PROPS" <<'PY'
import subprocess, sys
p = {}
for l in open(sys.argv[1]):
    if "=" in l and not l.lstrip().startswith("#"):
        k, v = l.split("=", 1); p[k.strip()] = v.strip()
cmd = ["keytool", "-list", "-v", "-keystore", p["storeFile"], "-alias", p["keyAlias"], "-storepass:env", "CE_SP"]
env = dict(__import__("os").environ, CE_SP=p["storePassword"])
out = subprocess.run(cmd, capture_output=True, text=True, env=env).stdout
line = next((l for l in out.splitlines() if "SHA256:" in l), "")
print(line.split("SHA256:")[1].strip().replace(":", "").lower() if line else "")
PY
)
[ -n "$WANT" ] && [ "$GOT" = "$WANT" ] || fail "the APK isn't signed with the release key"
echo "signer: release key ($GOT)"

# The APK itself must not carry a planted string either.
TMPX=$(mktemp -d); unzip -q "$APK" -d "$TMPX"
(cd "$TMPX" && find . -type f -print0 | guard "apk") || { rm -rf "$TMPX"; fail "the APK holds a private string"; }
rm -rf "$TMPX"
echo "privacy guard: APK clean"

# ---- 5. scan (local scanners only; see scripts/scan.py)
python3 scripts/scan.py --apk "$APK" || fail "the scan found HIGH or CRITICAL findings or didn't finish: see build/release/scan-report.md"
echo "scan: no HIGH or CRITICAL findings (report in build/release/scan-report.md)"

# ---- 6. install.sh checksums and release tag for this release's hub files
python3 - "v$VERSION" <<'PY'
import hashlib, re, sys
tag = sys.argv[1]
s = open("hub/install.sh").read()
s = re.sub(r'REF="\$\{CATSEYE_REF:-v[0-9][0-9A-Za-z.\-]*\}"', 'REF="${CATSEYE_REF:-%s}"' % tag, s)
s = re.sub(r"(cats-eye/)v[0-9][0-9A-Za-z.\-]*(/hub/install\.sh)", r"\g<1>%s\g<2>" % tag, s)
for name in ("catseye_hub.py", "catseye_intros.py", "catseye_intro_job.py", "catseye-hub.service", "catseye-hub.avahi.service"):
    var = "SUM_" + re.sub(r"[.-]", "_", name)
    digest = hashlib.sha256(open("hub/" + name, "rb").read()).hexdigest()
    s = re.sub(r'%s="[0-9a-f]{64}"' % var, '%s="%s"' % (var, digest), s)
open("hub/install.sh", "w").write(s)
PY
grep -q "CATSEYE_REF:-v$VERSION}" hub/install.sh || fail "couldn't set install.sh's REF to v$VERSION"
if ! git diff --quiet -- hub/install.sh; then echo "install.sh checksums and REF updated: commit hub/install.sh with this release."; fi

mkdir -p build/release
OUT="build/release/cats-eye-$VERSION.apk"
cp "$APK" "$OUT"
(cd build/release && shasum -a 256 "cats-eye-$VERSION.apk" > SHA256SUMS && for f in catseye_hub.py catseye_intros.py catseye_intro_job.py catseye_feeds.py catseye-feeds.service catseye-hub.service catseye-hub.avahi.service install.sh; do (cd "$ROOT/hub" && shasum -a 256 "$f"); done >> SHA256SUMS)
echo "Built $OUT ($(du -h "$OUT" | cut -f1)). Checksums in build/release/SHA256SUMS. Publishing is up to you."
