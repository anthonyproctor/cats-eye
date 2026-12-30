"""Keeps the Google app ID and secret where they belong (1.50).

  python3 scripts/google_id.py repo              no file git tracks, or would add, may hold either one: always
  python3 scripts/google_id.py tree <folder>     the same for a plain folder (publish.sh's copy of the source)
  python3 scripts/google_id.py apk <file.apk>    the APK must hold neither
  python3 scripts/google_id.py apk --meant <file.apk>   a build meant to have Google Drive: the APK must hold both

The values come from ~/.config/cats-eye/google-oauth.properties (id=..., secret=...), are read here and compared, and are
never printed, put in an argument or in the environment. Without that file only the shapes of such values are looked for.
Exit 0 is clean; anything else stops the release. CATSEYE_SECRET_HOME stands in for the home folder in tests only.
"""
import io
import os
import re
import subprocess
import sys
import zipfile

PROPS = ".config/cats-eye/google-oauth.properties"
SHAPES = (("a Google app ID", re.compile(rb"\d{6,}-[a-z0-9]{20,}\.apps\.googleusercontent\.com")),
          ("a Google app secret", re.compile(rb"GOCSPX-[A-Za-z0-9_-]{20,}")))
# The same shapes as 16-bit text.
SHAPES += tuple((n, re.compile(rx.pattern)) for n, rx in (
    ("a Google app secret", re.compile(rb"G\x00O\x00C\x00S\x00P\x00X\x00-\x00(?:[A-Za-z0-9_-]\x00){20,}")),
    ("a Google app ID", re.compile(rb"(?:\d\x00){6,}-\x00(?:[a-z0-9]\x00){20,}\.\x00a\x00p\x00p\x00s\x00"))))


def values(home):
    """{"id": ..., "secret": ...}, or None when there's no file. A file that's there but unusable stops the release."""
    path = os.path.join(home, PROPS)
    if not os.path.lexists(path):
        return None
    try:
        with open(path, encoding="utf-8") as f:
            pairs = dict((p.strip() for p in line.split("=", 1)) for line in f if "=" in line and not line.lstrip().startswith("#"))
    except (OSError, ValueError):
        sys.exit("google id: can't read ~/%s; refusing" % PROPS)
    out = {k: pairs.get(k, "") for k in ("id", "secret")}
    if any(len(v) < 8 for v in out.values()):
        sys.exit("google id: ~/%s is missing its id or its secret; refusing (values not shown)" % PROPS)
    return out


def forms(vals):
    out = []
    for name, v in (vals or {}).items():
        keep = {v, v.lower()}
        if name == "id":
            keep.add(v.split(".apps.")[0])
        for f in keep:
            if len(f) >= 8:
                out += [("the app's " + name, f.encode()), ("the app's " + name, f.encode("utf-16-le"))]
    return out


def hits(data, known):
    return sorted({n for n, f in known if f in data} | {n for n, rx in SHAPES if rx.search(data)})


def tree_files(folder):
    for root, dirs, files in os.walk(folder):
        dirs[:] = [d for d in dirs if d != ".git"]
        for f in files:
            yield os.path.join(root, f)


def zip_entries(z, prefix="", depth=0):
    for i in z.infolist():
        if i.is_dir():
            continue
        data = z.read(i)
        yield prefix + i.filename, data
        if depth < 2 and i.filename.lower().endswith((".zip", ".jar", ".apk", ".aar")):
            try:
                inner = zipfile.ZipFile(io.BytesIO(data))
            except zipfile.BadZipFile:
                continue
            yield from zip_entries(inner, prefix + i.filename + "!", depth + 1)


def refuse_any(files, known, what):
    bad, n = [], 0
    for path in files:
        if os.path.islink(path) or not os.path.isfile(path):
            continue
        n += 1
        with open(path, "rb") as f:
            got = hits(f.read(), known)
        if got:
            bad.append("%s (%s)" % (path, ", ".join(got)))
    if not n:
        sys.exit("google id: no files to check; refusing")
    if bad:
        sys.exit("google id: found in the %s (values not shown):\n  %s" % (what, "\n  ".join(bad)))
    print("google id: %d files in the %s, none holds it" % (n, what))


def main(argv):
    vals = values(os.environ.get("CATSEYE_SECRET_HOME") or os.path.expanduser("~"))
    known = forms(vals)
    if argv == ["repo"]:
        names = subprocess.run(["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"], capture_output=True, check=True).stdout
        return refuse_any([os.fsdecode(p) for p in names.split(b"\0") if p], known, "repo")
    if len(argv) == 2 and argv[0] == "tree":
        return refuse_any(tree_files(argv[1]), known, "source")
    if len(argv) in (2, 3) and argv[0] == "apk" and (len(argv) == 2 or argv[1] == "--meant"):
        meant = len(argv) == 3
        found, n = set(), 0
        with open(argv[-1], "rb") as f:
            found |= set(hits(f.read(), known))
        with zipfile.ZipFile(argv[-1]) as z:
            for _, data in zip_entries(z):
                n += 1
                found |= set(hits(data, known))
        if not n:
            sys.exit("google id: that APK is empty; refusing")
        if not meant:
            if found:
                sys.exit("google id: this APK holds %s and wasn't meant to (values not shown)" % ", ".join(sorted(found)))
            print("google id: the APK doesn't hold it")
            return None
        if vals is None:
            sys.exit("google id: a build meant to have Google Drive needs ~/%s" % PROPS)
        lost = [k for k in ("id", "secret") if "the app's " + k not in found]
        if lost:
            sys.exit("google id: this APK was meant to have Google Drive and doesn't hold the app's %s" % " or ".join(lost))
        print("google id: the APK holds it, as meant")
        return None
    sys.exit(__doc__)


if __name__ == "__main__":
    main(sys.argv[1:])
