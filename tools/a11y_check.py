#!/usr/bin/env python3
"""
Accessibility check for Cats Eye on an emulator or test device (read-only: it only runs `uiautomator dump`).

  python3 tools/a11y_check.py --serial emulator-5580

--serial is required, and only an emulator is accepted (a serial starting with "emulator-" that also reports
ro.kernel.qemu=1). It never touches a household TV.

Run it on each main screen (Home, Movies, Shows, Live, Guide, a detail page, the player, Settings, the setup
entry screen, Who's watching). It fails if any focusable node has no label of its own and no labeled node with
the same bounds inside it (within 6 px on each edge: a focus border insets the control by a few pixels), and
prints the focused node's label. A label on a smaller part of the control (its text, an icon) doesn't count.

Why "inside it": tv-material Surfaces expose the focusable node and the control's semantics as separate nodes with
identical bounds. TalkBack reads the label from the child; uiautomator shows it on the child.
"""
import os, re, shutil, subprocess, sys, xml.etree.ElementTree as ET

# adb from PATH, else the Android SDK's usual place.
ADB = shutil.which("adb") or os.path.expanduser("~/Library/Android/sdk/platform-tools/adb")


def dump(serial):
    adb = [ADB] + (["-s", serial] if serial else [])
    subprocess.run(adb + ["shell", "uiautomator", "dump", "/sdcard/ui.xml"], check=True, capture_output=True)
    return subprocess.run(adb + ["shell", "cat", "/sdcard/ui.xml"], check=True, capture_output=True, text=True).stdout


def bounds(n):
    return [int(x) for x in re.findall(r"-?\d+", n.get("bounds") or "")]


def same_box(a, b, tol=6):
    ba, bb = bounds(a), bounds(b)
    return len(ba) == 4 and len(bb) == 4 and all(abs(x - y) <= tol for x, y in zip(ba, bb))


def label(n):
    return (n.get("content-desc") or n.get("text") or "").strip()


def check(xml_text, package="me.proctor.shieldplayer"):
    root = ET.fromstring(xml_text)
    problems, focused = [], None
    for n in root.iter("node"):
        if n.get("package") != package or n.get("focusable") != "true":
            continue
        # Exactly the rule in the docstring: its own label, or a labeled node with the same bounds inside it.
        name = label(n) or next((label(c) for c in n.iter("node") if c is not n and same_box(c, n) and label(c)), "")
        if n.get("focused") == "true":
            focused = name or "(no label)"
        if not name:
            problems.append(n.get("bounds"))
    return problems, focused


def emulator_only(serial):
    """Refuses anything that isn't an emulator."""
    if not serial or not serial.startswith("emulator-"):
        sys.exit("Refusing: --serial must name an emulator (emulator-NNNN). This tool never runs on a household TV.")
    qemu = subprocess.run([ADB, "-s", serial, "shell", "getprop", "ro.kernel.qemu"], capture_output=True, text=True).stdout.strip()
    if qemu != "1":
        sys.exit("Refusing: %s doesn't report itself as an emulator." % serial)


if __name__ == "__main__":
    if "--serial" not in sys.argv or sys.argv.index("--serial") + 1 >= len(sys.argv):
        sys.exit("usage: a11y_check.py --serial emulator-NNNN")
    serial = sys.argv[sys.argv.index("--serial") + 1]
    emulator_only(serial)
    problems, focused = check(dump(serial))
    print("focused:", focused)
    if problems:
        print("unlabeled focusable nodes at:", ", ".join(problems))
        sys.exit(1)
    print("every focusable node has a label")
