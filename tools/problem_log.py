#!/usr/bin/env python3
"""
Prints a Cats Eye TV's private problem log (1.22, docs/design/spec.md "1.22: problem log").

    python3 tools/problem_log.py --serial <adb serial> [--last 50] [--kind Audio] [--json]

The log lives in the app's own storage on the TV (at most 500 entries or 1 MB) and never leaves it on its own. This
tool reads it with one read-only command:

    adb -s <serial> shell dumpsys activity provider me.proctor.shieldplayer/.ProblemLogProvider catseye-problems

The last word asks for the log by name: a plain dumpsys (an Android bug report dumps every provider) gets nothing.

It never presses keys, takes screenshots, installs or opens anything. The app has to be running (it is whenever it's
been opened since the TV started); if it isn't, the tool says so and you open Cats Eye on that TV yourself. The same
lines also go to logcat under the tag CatsEyeProblem while the app runs.
"""
import argparse
import datetime
import json
import os
import subprocess
import sys

ADB = os.path.expanduser("~/Library/Android/sdk/platform-tools/adb")
PKG = "me.proctor.shieldplayer"
PROVIDER = PKG + "/.ProblemLogProvider"
BEGIN = "CATSEYE-PROBLEMS-BEGIN"
END = "CATSEYE-PROBLEMS-END"
DUMP_ARG = "catseye-problems"  # ProblemLogProvider.DUMP_ARG: without it the provider prints nothing


def command(serial):
    """The adb command that reads the log (read-only). Pure."""
    return [ADB, "-s", serial, "shell", "dumpsys", "activity", "provider", PROVIDER, DUMP_ARG]
LABELS = {"CRASH": "Crash", "STALL": "Stall", "REBUFFER": "Rebuffer", "AUDIO": "Audio", "VIDEO": "Video",
          "DISPLAY": "Display", "PLAYER": "Player error", "START": "Start",
          # 1.22.2: a tab switch or screen open, key to first frame ("Browse Movies in 112 ms (rows kept) from Browse Home")
          "NAVIGATION": "Navigation"}


def parse(dump):
    """The entries (dicts, oldest first) in a dumpsys answer, or None when the provider's block isn't there. Pure."""
    lines = (dump or "").splitlines()
    start = next((i for i, l in enumerate(lines) if l.strip().startswith(BEGIN)), None)
    if start is None:
        return None
    out = []
    for l in lines[start + 1:]:
        s = l.strip()
        if s.startswith(END):
            break
        if not s.startswith("{"):
            continue
        try:
            e = json.loads(s)
        except ValueError:
            continue
        if isinstance(e, dict) and "at" in e and "kind" in e:
            out.append(e)
    return out


def line(e):
    """One readable line for an entry. Pure."""
    when = datetime.datetime.fromtimestamp(int(e.get("at", 0)) / 1000).strftime("%Y-%m-%d %H:%M:%S")
    parts = [when, LABELS.get(e.get("kind"), str(e.get("kind"))), e.get("what", ""), e.get("title", ""), e.get("screen", ""),
             e.get("format", ""), e.get("mode", ""), e.get("v", "")]
    return "  ·  ".join(p for p in parts if p)


def select(entries, last=None, kind=None):
    """Filter by kind label or name (case-insensitive) and keep the newest [last]. Pure."""
    if kind:
        k = kind.lower()
        entries = [e for e in entries if k in (str(e.get("kind", "")).lower(), LABELS.get(e.get("kind"), "").lower())]
    if last:
        entries = entries[-last:]
    return entries


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--serial", required=True, help="adb serial, for example 192.0.2.10:5555 or emulator-5584")
    ap.add_argument("--last", type=int, default=0, help="only the newest N entries")
    ap.add_argument("--kind", help="only one kind: Crash, Stall, Rebuffer, Audio, Video, Display, Player error, Start, Navigation")
    ap.add_argument("--json", action="store_true", help="print the raw entries as JSON lines")
    a = ap.parse_args(argv)
    try:
        r = subprocess.run(command(a.serial), capture_output=True, text=True, timeout=30)
    except (OSError, subprocess.TimeoutExpired) as ex:
        print("problem_log: adb failed: %s" % ex.__class__.__name__, file=sys.stderr)
        return 2
    entries = parse(r.stdout)
    if entries is None:
        print("problem_log: no problem log from %s. Is Cats Eye 1.22 or later installed and opened since the TV started?" % a.serial,
              file=sys.stderr)
        return 1
    entries = select(entries, a.last or None, a.kind)
    if not entries:
        print("No problems recorded.")
        return 0
    for e in entries:
        print(json.dumps(e, ensure_ascii=False) if a.json else line(e))
    return 0


if __name__ == "__main__":
    sys.exit(main())
