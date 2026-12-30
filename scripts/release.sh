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
#    1.33: the ESPN cookies too (espn_s2 and SWID from ~/.config/espn-draft/config.json and, if there,
#    ~/.config/cats-eye-espn/espn.json; plain, URL-encoded and decoded, with and without braces, any case), and
#    anything shaped like an espn_s2 value. Python reads the files itself: no value is ever in argv or the
#    environment. UTF-16 forms too. On the owner's machine (~/.config/cats-eye exists) a missing or unreadable
#    cookie file stops the release; on anyone else's copy the value check is skipped with a note.
#    1.46: and two household first names (hashed), except in the GitHub address, a copyright line and the About credit.
#    1.50: and the Google app ID and secret (scripts/google_id.py): never in the repo, and in an APK only when this
#    release was started with CATSEYE_GOOGLE=on, a build for the owner's house. That one is called ...-house.apk, so
#    publishing can't pick it up by its name.
# 2. Tests: app unit tests, hub and CLI tests, the a11y checker's tests.
# 3. Build: the signed release APK (signing comes from ~/Documents/cats-eye-signing/keystore.properties).
# 4. Signer check: apksigner verifies the APK and its certificate must match the release key.
# 5. Scan: scripts/scan.py runs semgrep, bandit, osv-scanner, pip-audit (if the hub has dependencies), detekt and
#    MobSF on this Mac. It fails on any HIGH or CRITICAL finding or a scanner that didn't finish; everything else goes
#    to build/release/scan-report.md. Nothing is suppressed: a false positive is reported, never silenced.
# 4b. Look around first (1.37): the preview's sources go through the privacy guard, and tools/preview_assets.py checks
#    the release APK's assets and raw files against docs/design/demo-art/preview-assets.sha256, their metadata, and its
#    dex for debug-only names.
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
GOOGLE="${CATSEYE_GOOGLE:-off}"
case "$GOOGLE" in on|off) ;; *) fail "CATSEYE_GOOGLE is on or off" ;; esac
echo "Cats Eye $VERSION (versionCode $CODE)"

# ---- 1. privacy guard (patterns are matched, never echoed)
guard() { # guard <label> <NUL-separated file list on stdin>: fails if any file holds a planted pattern from $PATTERNS
  # The list goes through a temp file: the heredoc below is python's stdin, so a pipe into python would be lost
  # (final check 1.17 M3: the guard used to read an empty list and always pass).
  local list rc
  list=$(mktemp) || return 1
  cat > "$list"
  python3 - "$1" "$PATTERNS" "$list" <<'PY'
import hashlib, os, re, sys
label, pfile, lfile = sys.argv[1], sys.argv[2], sys.argv[3]
pats = [l.rstrip("\n") for l in open(pfile, encoding="utf-8") if l.strip()]
# A "hex:" line is a byte pattern (1.33: UTF-16 forms of the cookies); anything else is matched as UTF-8 text.
pats = [bytes.fromhex(p[4:]) if p.startswith("hex:") else p.encode() for p in pats]
regexes = [re.compile(rb"/Users/[a-z][a-z0-9_-]+/(?!Library/Android)"), re.compile(rb"/home/[a-z][a-z0-9_-]+/"),
           re.compile(rb"-----BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY-----"), re.compile(rb"(?:store|key)Password\s*[=: ]\s*(?![\w.]+\()[^\s=]"),
           re.compile(rb"(?i)espn_s2[\"'\s:=]+[\"']?[A-Za-z0-9%+/=_.-]{80,}")]  # 1.33: an espn_s2 value, whoever's
allow = {"scripts/release.sh"}
# 1.46: two first names from the owner's household never ship in the public repo (hashed, so this file doesn't name them).
# Words are split at case and punctuation, so the GitHub account in a URL and the About credit are other words and pass.
# Allowed: a copyright line, and ESPN's captured player lists (athletes share the names). Not run on the APK's binaries.
NAMES = {"502913bfdd49eab564282dff101e6d167321237eeec66eedb2a438ed80fdeaa0",
         "40a85d705de4f99101f6463a304a4db17395530d1277043a03c51af3ddda2016"}
# And one phrase about who a household is, hashed the same way: joined, hyphenated or as two words.
PHRASE = "d24801f8ce837e126c995c880408cb863456fcf19af7a513fb4e96033e3b4cd6"
PHRASE_ONE = "4bdfe50a18b0f4a67137ef25f900cabb0b39de34f382695d2f7c99e08d9bec81"  # its singular, only when hyphenated
_seen = {}
def _hash(w):
    if w not in _seen:
        _seen[w] = hashlib.sha256(w.lower()).hexdigest()
    return _seen[w]
def phrase_household(line):
    t = re.findall(rb"([A-Za-z]+)([^A-Za-z]*)", line)
    for i, (a, sep) in enumerate(t):
        if len(a) == 6 and _hash(a) == PHRASE:
            return True
        if i + 1 < len(t) and sep in (b"-", b" "):
            w = a + t[i + 1][0]
            if (len(w) == 6 and _hash(w) == PHRASE) or (len(w) == 5 and sep == b"-" and _hash(w) == PHRASE_ONE):
                return True
    return False
def names_household(path, data):
    if label == "apk" or path.startswith("app/src/test/resources/schedules/"):
        return False
    return any(hashlib.sha256(w.lower()).hexdigest() in NAMES for line in data.split(b"\n") if b"copyright" not in line.lower()
               for w in set(re.findall(rb"[A-Z]?[a-z]+|[A-Z]+(?![a-z])", line))) or any(phrase_household(line) for line in data.split(b"\n"))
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
    hits = [p for p in pats if p in data] + [r.pattern.decode() for r in regexes if r.search(data)]
    if names_household(path, data):
        hits.append("a household name or detail")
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
# ---- 1a. secret patterns (written to the 600 temp file; CATSEYE_SECRET_HOME stands in for $HOME in tests only)
python3 - "$PATTERNS" <<'PY' || fail "couldn't read a secret file (values not shown)"
import json, os, sys, urllib.parse
out = []
top = os.environ.get("CATSEYE_SECRET_HOME") or os.path.expanduser("~")
home = os.path.join(top, ".config/cats-eye")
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
# 1.33: ESPN cookies (the Mac's espn-draft file, and the 1.9 staging copy if it's still there).
for rel, required in ((".config/espn-draft/config.json", True), (".config/cats-eye-espn/espn.json", False)):
    p = os.path.join(top, rel)
    if not os.path.lexists(p):  # a dangling link is a broken file, not a missing one
        if required and os.path.isdir(home):  # the owner's machine (~/.config/cats-eye): fail closed (review N2)
            sys.exit("privacy guard: no ESPN cookie file at ~/%s; refusing to release blind" % rel)
        if required:  # someone's own copy of the public repo: no cookies to look for; the espn_s2 shape check still runs
            print("privacy guard: no ~/.config/cats-eye here, so no ESPN cookie values to check (the espn_s2 shape check still runs)")
        continue
    try:
        d = json.load(open(p))
        vals = [str(d[k]).strip() for k in ("espn_s2", "swid", "SWID") if isinstance(d, dict) and d.get(k)]
    except (OSError, ValueError):
        sys.exit("privacy guard: can't read ~/%s; refusing to release blind" % rel)
    if not (isinstance(d, dict) and d.get("espn_s2")):
        sys.exit("privacy guard: ~/%s has no espn_s2; refusing to release blind" % rel)
    for v in vals:
        for form in {v, v.strip("{}"), urllib.parse.unquote(v), urllib.parse.quote(v, safe=""), v.upper(), v.lower(),
                     v.strip("{}").upper(), v.strip("{}").lower()}:
            if len(form) >= 8 and "\n" not in form:
                out.append(form)
                out.append("hex:" + form.encode("utf-16-le").hex())  # review N2: the UTF-16 form (Java and dex strings)
open(sys.argv[1], "w", encoding="utf-8").write("\n".join(out) + "\n")
PY
git ls-files -z | guard "repo" || fail "remove the private strings above before releasing"
python3 scripts/google_id.py repo || fail "the Google app ID must never be in the repo"
echo "privacy guard: repo clean"

# ---- 2. tests
(cd hub && python3 -m unittest -q test_catseye_hub test_catseye_cli test_catseye_feeds) || fail "hub tests failed"
(cd tools && python3 -m unittest -q test_a11y_check test_cold_start test_problem_log test_scrub_fantasy_fixture test_preview_assets) || fail "a11y checker, cold start, problem log, fixture scrubber or preview check tool tests failed"
node tools/test_setup_page.mjs || fail "the setup page's own script failed its test"
(cd scripts && python3 -m unittest -q test_scan test_release test_google_id) || fail "scan gate tests failed"

# ---- 3. build
if [ "$GOOGLE" = on ]; then # tests never run with the ID in the build
  ./gradlew --no-daemon -q testDebugUnitTest || fail "app tests failed"
  ./gradlew --no-daemon -q assembleRelease -PcatseyeGoogle=on || fail "build failed"
else
  ./gradlew --no-daemon -q testDebugUnitTest assembleRelease -PcatseyeGoogle=off || fail "build or app tests failed"
fi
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
if [ "$GOOGLE" = on ]; then python3 scripts/google_id.py apk --meant "$APK"; else python3 scripts/google_id.py apk "$APK"; fi || fail "the Google app ID check failed on the APK"
echo "privacy guard: APK clean"

# ---- 4b. 1.37 Look around first (spec "1.37", A4 checks 1 to 4 and 6; check 5 is PreviewNetTest plus the soak).
# The private-strings guard runs over the preview's own sources and assets by name too (the APK guard above already
# read the same bytes packaged), then preview_assets.py reads the APK itself: every asset and raw file on the
# allowlist with its hash, no image or clip metadata, no debug-only name in any dex or resources.arsc. The store,
# network and real-names tests ran with the app tests in step 3 (PreviewStoreTest, PreviewNetTest, PreviewNamesTest).
{ git ls-files -z -- app/src/main/assets/preview app/src/main/res/raw app/src/main/java/me/proctor/shieldplayer/preview; } | guard "preview" || fail "the preview catalog or its assets hold a private string"
python3 tools/preview_assets.py --apk "$APK" || fail "the preview checks failed (allowlist, metadata or a debug-only name in the APK)"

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
for name in ("catseye_hub.py", "catseye-hub.service", "catseye-hub.avahi.service"):
    var = "SUM_" + re.sub(r"[.-]", "_", name)
    digest = hashlib.sha256(open("hub/" + name, "rb").read()).hexdigest()
    s = re.sub(r'%s="[0-9a-f]{64}"' % var, '%s="%s"' % (var, digest), s)
open("hub/install.sh", "w").write(s)
PY
grep -q "CATSEYE_REF:-v$VERSION}" hub/install.sh || fail "couldn't set install.sh's REF to v$VERSION"
if ! git diff --quiet -- hub/install.sh; then echo "install.sh checksums and REF updated: commit hub/install.sh with this release."; fi

mkdir -p build/release
OUT="build/release/cats-eye-$VERSION.apk"
[ "$GOOGLE" = on ] && OUT="build/release/cats-eye-$VERSION-house.apk"
cp "$APK" "$OUT"
(cd build/release && shasum -a 256 "$(basename "$OUT")" > SHA256SUMS && for f in catseye_hub.py catseye_feeds.py catseye-feeds.service catseye-hub.service catseye-hub.avahi.service install.sh; do (cd "$ROOT/hub" && shasum -a 256 "$f"); done >> SHA256SUMS)
echo "Built $OUT ($(du -h "$OUT" | cut -f1)). Checksums in build/release/SHA256SUMS. Publishing is up to you."
