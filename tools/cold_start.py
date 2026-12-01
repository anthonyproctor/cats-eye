#!/usr/bin/env python3
"""
Cold start on an EMULATOR (it refuses anything else), for 1.21 "runs well on cheap boxes".

    python3 tools/cold_start.py --serial emulator-5584 [--runs 5] [--budget-ms 4000]

Before running: the debug or release build is installed and signed in (any catalog). Each run force-stops the app,
starts it with `am start -W` and reads two times the system logs itself:
  * first frame: `am start -W`'s TotalTime (the first frame of any screen, the splash included);
  * first usable screen: the "Fully drawn" line, which Cats Eye reports (reportFullyDrawn) on the frame after the
    saved catalog is open and Home has its rows (or the sign-in screen, when there's no saved login).
Prints each run and the medians, and fails (exit 1) when the median first usable screen is over --budget-ms.
Read-only toward the household: emulator serials only, no keys pressed, nothing installed.
"""
import argparse
import os
import re
import statistics
import subprocess
import sys
import time

ADB = os.path.expanduser("~/Library/Android/sdk/platform-tools/adb")
PKG = "me.proctor.shieldplayer"
ACTIVITY = PKG + "/.MainActivity"
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from a11y_check import emulator_only  # noqa: E402  (the same refusal: emulator serials only)

# The spec's budget (docs/design/spec.md, 1.21 cold start): first usable screen on the low-end emulator profile.
DEFAULT_BUDGET_MS = 4000

_TOTAL = re.compile(r"^TotalTime:\s*(\d+)", re.M)
_FULLY = re.compile(r"Fully drawn " + re.escape(ACTIVITY) + r":\s*\+(?:(\d+)s)?(\d+)ms")


def total_time(am_output):
    """TotalTime in ms from `am start -W`, or None."""
    m = _TOTAL.search(am_output or "")
    return int(m.group(1)) if m else None


def fully_drawn(logcat):
    """The last "Fully drawn" time for Cats Eye in a logcat dump, in ms, or None ("+1s234ms" is 1234)."""
    found = None
    for m in _FULLY.finditer(logcat or ""):
        found = int(m.group(1) or 0) * 1000 + int(m.group(2))
    return found


def verdict(firsts, usables, budget_ms, runs=None):
    """(ok, line): the medians and whether the first usable screen is inside the budget. Pure.

    Review 1.21-b N6: when more than one run in five never reported "Fully drawn", it fails (a median of the few that
    did would hide a startup that often never finishes)."""
    if not usables:
        return False, "no Fully drawn line: is the build installed and does it report it (1.21 or later)?"
    runs = runs if runs is not None else len(usables)
    missing = runs - len(usables)
    if missing * 5 > runs:
        return False, "%d of %d runs never reported Fully drawn" % (missing, runs)
    mf = statistics.median(firsts) if firsts else None
    mu = statistics.median(usables)
    line = "median first frame %s ms, first usable screen %d ms (budget %d ms, %d runs)" % (
        "%d" % mf if mf is not None else "-", mu, budget_ms, len(usables))
    return mu <= budget_ms, line


def adb(serial, *args, timeout=60):
    return subprocess.run([ADB, "-s", serial, *args], capture_output=True, text=True, timeout=timeout).stdout


def run_once(serial):
    adb(serial, "shell", "am", "force-stop", PKG)
    time.sleep(1.5)
    adb(serial, "logcat", "-c")
    out = adb(serial, "shell", "am", "start", "-W", "-n", ACTIVITY)
    first = total_time(out)
    usable = None
    for _ in range(40):  # up to 20 s for the catalog to open
        usable = fully_drawn(adb(serial, "logcat", "-d", "-s", "ActivityTaskManager:I", "ActivityManager:I"))
        if usable is not None:
            break
        time.sleep(0.5)
    return first, usable


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--serial", required=True)
    ap.add_argument("--runs", type=int, default=5)
    ap.add_argument("--budget-ms", type=int, default=DEFAULT_BUDGET_MS)
    a = ap.parse_args(argv)
    emulator_only(a.serial)
    firsts, usables = [], []
    for i in range(a.runs):
        f, u = run_once(a.serial)
        print("run %d: first frame %s ms, first usable screen %s ms" % (i + 1, f, u))
        if f is not None:
            firsts.append(f)
        if u is not None:
            usables.append(u)
    ok, line = verdict(firsts, usables, a.budget_ms, a.runs)
    print(("PASS: " if ok else "FAIL: ") + line)
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
