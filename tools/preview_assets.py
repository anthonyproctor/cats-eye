#!/usr/bin/env python3
"""1.37 "Look around first": release checks on what the preview ships (docs/design/spec.md "1.37", A4 checks 1, 2, 4).

    tools/preview_assets.py --write            rewrite the allowlist from the source folders
    tools/preview_assets.py --apk APP.apk      check a built APK (release.sh runs this on the release APK)

The allowlist (docs/design/demo-art/preview-assets.sha256) names every file the APK may carry under assets/ and
res/raw/, with its SHA-256. The APK check fails on:
  1. any file under assets/ or res/raw/ that isn't listed, or doesn't match its hash, or a listed one that's missing;
  2. metadata: EXIF, XMP, IPTC or Photoshop blocks or comments in a JPEG; text, EXIF or time chunks in a PNG; clip tags
     beyond encoder, language, title and duration, any attachment stream, or a program or service name;
  4. any debug-only name in the dex files, resources.arsc or a Java classpath resource (FORBIDDEN below).
Java classpath resources (second opinion #7: files at the APK's root from src/main/resources or a library, outside
assets/, res/, lib/ and the dex) are checked too: the libraries' own (CLASSPATH_LIBRARY) are allowed by name and
scanned for debug-only names and metadata; anything else must be on the allowlist with its hash, like an asset.
It reads the APK's own bytes (the merged, packaged files), never the source folders, and prints names only.
"""
import argparse
import hashlib
import json
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import zipfile

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
MANIFEST = os.path.join(ROOT, "docs/design/demo-art/preview-assets.sha256")
SOURCES = [("assets/", os.path.join(ROOT, "app/src/main/assets")), ("assets/", os.path.join(ROOT, "ffmpeg-decoder/src/main/assets")),
           ("res/raw/", os.path.join(ROOT, "app/src/main/res/raw")), ("", os.path.join(ROOT, "app/src/main/resources"))]
# Written by the build itself (AGP's baseline profile from the libraries), so named but not hashed.
GENERATED = {"assets/dexopt/baseline.prof", "assets/dexopt/baseline.profm"}
# A release build shortens resource paths (res/raw/demo_ts.ts ships as res/nP.ts), so raw files are matched by
# hash: every res/ file of these kinds must be a listed raw file, and every listed raw file must be there.
RAW_KINDS = (".ts", ".mkv", ".mp4", ".webm", ".mp3", ".ogg", ".wav", ".m4a", ".json", ".bin", ".txt", ".jpg", ".jpeg", ".srt")

# Debug-only code, data and test titles that must never reach a release APK (A4 check 4). Matched as bytes in every
# classes*.dex and resources.arsc. "stress" is matched as the debug server's quoted name only: the word itself is in
# ordinary Media3 and Kotlin strings.
FORBIDDEN = [b"real-fixture", b"demo-large", b"LargeDemo", b"simulatedLoginError", b"isStress", b"PublicDemo",
             b"DemoScores", b"MultiviewLeasePass", b"demo_vod_nosubs", b"night_of_the_living_dead",
             b"Night of the Living Dead", b"Twilight Zone", b"tt0063350", b"mv_demo_lease", b"demo_new_section",
             b"seed_learning", b"pub-tz", b"Debug build: servers", b"STRESS", b"\x06stress\x00", b"demo-public"]

# Classpath resources the libraries ship (Kotlin's builtins, coroutines' debug probes stub, META-INF version and
# service files). Anything else at the APK's root that isn't the manifest, a dex, resources.arsc, assets/, res/ or
# lib/ is a classpath resource the app added, and must be on the allowlist.
CLASSPATH_LIBRARY = ("META-INF/", "kotlin/", "DebugProbesKt.bin")
APK_STRUCTURE = ("assets/", "res/", "lib/")
# Pictures, clips and subtitles are never a library's business: under a library path they need the allowlist too.
MEDIA_KINDS = (".png", ".webp", ".gif", ".jpg", ".jpeg", ".ts", ".mkv", ".mp4", ".webm", ".mp3", ".ogg", ".wav", ".m4a", ".srt")


def is_classpath(n):
    """A Java classpath resource: not the manifest, a dex, resources.arsc or under assets/, res/ or lib/."""
    return not (n.startswith(APK_STRUCTURE) or n == "AndroidManifest.xml" or n == "resources.arsc"
                or (n.startswith("classes") and n.endswith(".dex")))


CLIP_TAGS = {"encoder", "language", "title", "duration"}
TS_DEFAULTS = {"service_name": "Service01", "service_provider": "FFmpeg"}


def sha(data):
    return hashlib.sha256(data).hexdigest()


def write():
    lines = []
    for prefix, folder in SOURCES:
        for dirpath, _, files in os.walk(folder):
            for f in files:
                p = os.path.join(dirpath, f)
                rel = prefix + os.path.relpath(p, folder).replace(os.sep, "/")
                lines.append("%s  %s" % (sha(open(p, "rb").read()), rel))
    lines.sort(key=lambda l: l.split("  ", 1)[1])
    with open(MANIFEST, "w") as fh:
        fh.write("# Every file a release APK may carry under assets/ and res/raw/ (tools/preview_assets.py --write).\n")
        fh.write("\n".join(lines) + "\n")
    print("wrote %d entries to %s" % (len(lines), os.path.relpath(MANIFEST, ROOT)))


def read_manifest():
    out = {}
    for l in open(MANIFEST):
        l = l.strip()
        if l and not l.startswith("#"):
            h, name = l.split("  ", 1)
            out[name] = h
    return out


def jpeg_metadata(data):
    """Names of metadata blocks in a JPEG (APP1 Exif/XMP, APP13 IPTC/Photoshop, COM comments, any APP2+ but ICC)."""
    found, i = [], 2
    if data[:2] != b"\xff\xd8":
        return ["not a JPEG"]
    while i + 4 <= len(data):
        if data[i] != 0xFF:
            break
        m = data[i + 1]
        if m in (0xD9, 0xDA):  # end, or start of scan: no metadata after this
            break
        n = struct.unpack(">H", data[i + 2:i + 4])[0]
        body = data[i + 4:i + 2 + n]
        if m == 0xE1:
            found.append("XMP" if body.startswith(b"http://ns.adobe.com/xap") else "EXIF")
        elif m == 0xED:
            found.append("IPTC")
        elif m == 0xFE:
            found.append("comment")
        elif 0xE2 <= m <= 0xEF and not body.startswith(b"ICC_PROFILE"):
            found.append("APP%d" % (m - 0xE0))
        i += 2 + n
    return found


def png_metadata(data):
    found, i = [], 8
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        return ["not a PNG"]
    while i + 8 <= len(data):
        n, kind = struct.unpack(">I4s", data[i:i + 8])
        if kind in (b"tEXt", b"zTXt", b"iTXt", b"eXIf", b"tIME"):
            found.append(kind.decode())
        i += 12 + n
    return found


def clip_metadata(path):
    """Clip tags outside the allowed set, attachment streams, and program or service names (needs ffprobe)."""
    ff = shutil.which("ffprobe")
    if not ff:
        return ["ffprobe not found (brew install ffmpeg)"]
    out = subprocess.run([ff, "-v", "error", "-show_format", "-show_streams", "-show_programs", "-of", "json", path],
                         capture_output=True, text=True)
    if out.returncode != 0:
        return ["ffprobe failed"]
    d = json.loads(out.stdout)
    bad = []
    for where, tags in [("format", d.get("format", {}).get("tags", {}))] + \
            [("stream %d" % s.get("index", 0), s.get("tags", {})) for s in d.get("streams", [])]:
        for k, v in (tags or {}).items():
            if k.lower() not in CLIP_TAGS:
                bad.append("%s tag %s" % (where, k))
            elif any(x in str(v) for x in ("/Users/", "/home/", "\\Users\\", "@")):
                bad.append("%s tag %s holds a path or address" % (where, k))
    for s in d.get("streams", []):
        if s.get("codec_type") in ("attachment", "data"):
            bad.append("stream %d is an %s" % (s.get("index", 0), s.get("codec_type")))
    for p in d.get("programs", []):
        # An MPEG-TS always names its service; only ffmpeg's own defaults are allowed (nothing about who made it).
        extra = {k: v for k, v in (p.get("tags") or {}).items() if TS_DEFAULTS.get(k) != v}
        if extra:
            bad.append("program tags %s" % sorted(extra))
    return bad


def check_apk(apk):
    problems = []
    want = read_manifest()
    z = zipfile.ZipFile(apk)
    raw_want = {h: n for n, h in want.items() if n.startswith("res/raw/")}
    names = [n for n in z.namelist() if not n.endswith("/") and
             (n.startswith("assets/") or (n.startswith("res/") and n.lower().endswith(RAW_KINDS)))]
    classpath = [n for n in z.namelist() if not n.endswith("/") and is_classpath(n)]
    raw_seen = set()
    tmp = tempfile.mkdtemp()
    try:
        for n in sorted(names):
            data = z.read(n)
            if n.startswith("res/"):
                if sha(data) in raw_want:
                    raw_seen.add(sha(data))
                else:
                    problems.append("a raw file that isn't on the allowlist: %s" % n)
            elif n in GENERATED:
                pass
            elif n not in want:
                problems.append("not on the allowlist: %s" % n)
            elif sha(data) != want[n]:
                problems.append("changed since the allowlist was written: %s" % n)
            low = n.lower()
            if low.endswith((".jpg", ".jpeg")):
                problems += ["%s: %s" % (n, m) for m in jpeg_metadata(data)]
            elif low.endswith(".png"):
                problems += ["%s: %s" % (n, m) for m in png_metadata(data)]
            elif low.endswith((".mkv", ".ts", ".mp4", ".webm")):
                p = os.path.join(tmp, os.path.basename(n))
                open(p, "wb").write(data)
                problems += ["%s: %s" % (n, m) for m in clip_metadata(p)]
        for n in sorted(classpath):
            data = z.read(n)
            if n.startswith(CLASSPATH_LIBRARY) and not n.lower().endswith(MEDIA_KINDS):
                pass  # a library's own file: scanned below for debug-only names
            elif n not in want:
                problems.append("a classpath resource that isn't on the allowlist: %s" % n)
            elif sha(data) != want[n]:
                problems.append("changed since the allowlist was written: %s" % n)
            low = n.lower()
            if low.endswith((".jpg", ".jpeg")):
                problems += ["%s: %s" % (n, m) for m in jpeg_metadata(data)]
            elif low.endswith(".png"):
                problems += ["%s: %s" % (n, m) for m in png_metadata(data)]
            problems += ["%s holds the debug-only name %r" % (n, f.decode(errors="replace")) for f in FORBIDDEN if f in data]
        for n, h in want.items():
            if n.startswith("res/raw/"):
                if h not in raw_seen:
                    problems.append("listed but not in the APK: %s" % n)
            elif n not in names and n not in classpath:
                problems.append("listed but not in the APK: %s" % n)
        for n in z.namelist():
            if (n.startswith("classes") and n.endswith(".dex")) or n == "resources.arsc":
                data = z.read(n)
                problems += ["%s holds the debug-only name %r" % (n, f.decode(errors="replace")) for f in FORBIDDEN if f in data]
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
    if problems:
        print("preview checks failed:", *problems, sep="\n  ")
        return 1
    print("preview checks: %d assets and clips match the allowlist, %d classpath resources checked, no metadata, "
          "no debug-only names in the dex" % (len(names), len(classpath)))
    return 0


def main(argv=None):
    a = argparse.ArgumentParser()
    a.add_argument("--write", action="store_true")
    a.add_argument("--apk")
    o = a.parse_args(argv)
    if o.write:
        write()
        return 0
    if o.apk:
        return check_apk(o.apk)
    a.print_help()
    return 2


if __name__ == "__main__":
    sys.exit(main())
