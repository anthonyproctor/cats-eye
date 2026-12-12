#!/usr/bin/env python3
"""
catseye_intros: finds a show's intro (theme song) by matching audio across its episodes. 1.29 (owner 12/7: "do the
skip intro theme song matching next").

How: the first SCAN_SECONDS of audio from two or more episodes of a season are fingerprinted with Chromaprint
(fpcalc -raw: one 32-bit value per ~0.124 s). Two episodes' fingerprints are lined up at every offset; where the
values agree (few differing bits) for MIN_INTRO to MAX_INTRO seconds in a row, that shared stretch is the intro,
with its own start in each episode. This is the same idea as Jellyfin's Intro Skipper.

This module is only the matcher (pure functions plus an fpcalc call). Fetching audio (through the hub's own
provider logins, lowest stream priority, only while no TV is streaming) and serving results to TVs are separate.
Standard library only; needs fpcalc (Debian: libchromaprint-tools).
"""
import json
import shutil
import subprocess

SCAN_SECONDS = 600           # first 10 minutes of each episode
POINT_SECONDS = 0.1238       # Chromaprint's step (4096 samples at 11025 Hz / 3)
MAX_BIT_DIFF = 6             # values this close (out of 32 bits) count as the same moment
MIN_INTRO = 15.0             # shorter shared stretches are stings, not intros
MAX_INTRO = 150.0
GAP_POINTS = 3               # a few noisy points don't break a run (about 0.4 s)
MIN_SHIFT_POINTS = 8         # an alignment needs this many identical values to be worth checking
TOP_SHIFTS = 25              # how many of the best-voted alignments are checked in full
COMMON_VALUE = 24            # a value seen more often than this (about 3 s) in one fingerprint is silence or hum: no vote
MIN_DISTINCT = 0.3           # a shared stretch needs this share of distinct values (silence and hum repeat one value)


def fingerprint(path, seconds=SCAN_SECONDS, fpcalc=None):
    """Raw Chromaprint values for the first [seconds] of an audio or video file (or URL fpcalc can read)."""
    exe = fpcalc or shutil.which("fpcalc")
    if not exe:
        raise RuntimeError("fpcalc not found (install libchromaprint-tools)")
    out = subprocess.run([exe, "-raw", "-json", "-length", str(int(seconds)), path],
                         capture_output=True, text=True, timeout=seconds + 120, check=True).stdout
    fp = json.loads(out).get("fingerprint") or []
    return [int(v) & 0xFFFFFFFF for v in fp]


def _same(a, b):
    return bin((a ^ b) & 0xFFFFFFFF).count("1") <= MAX_BIT_DIFF


def _longest_run(a, b, shift):
    """Longest stretch where a[i] matches b[i - shift] (gaps of up to GAP_POINTS forgiven). (start_a, end_a) in points."""
    lo = max(0, shift)
    hi = min(len(a), len(b) + shift)
    best = (0, 0)
    run_start = None
    last_match = None
    for i in range(lo, hi):
        if _same(a[i], b[i - shift]):
            if run_start is None or (last_match is not None and i - last_match > GAP_POINTS + 1):
                run_start = i
            last_match = i
            if last_match + 1 - run_start > best[1] - best[0]:
                best = (run_start, last_match + 1)
        elif last_match is not None and i - last_match > GAP_POINTS + 1:
            run_start = None
    return best


def candidate_shifts(a, b, top=TOP_SHIFTS):
    """Alignments worth checking: offsets where identical fingerprint values line up most often (an inverted index,
    so a pair takes a fraction of a second instead of trying every offset)."""
    where, count_a = {}, {}
    for j, v in enumerate(b):
        where.setdefault(v, []).append(j)
    for v in a:
        count_a[v] = count_a.get(v, 0) + 1
    votes = {}
    for i, v in enumerate(a):
        js = where.get(v, ())
        if v == 0 or len(js) > COMMON_VALUE or count_a[v] > COMMON_VALUE:
            continue  # silence (0) or a value repeated all over (hum): lines up everywhere, means nothing
        for j in js[:8]:
            votes[i - j] = votes.get(i - j, 0) + 1
    return [sh for sh, n in sorted(votes.items(), key=lambda kv: -kv[1])[:top] if n >= MIN_SHIFT_POINTS]


def shared_segment(a, b, min_s=MIN_INTRO, max_s=MAX_INTRO):
    """The longest stretch the two fingerprints share, as ((start_a, end_a), (start_b, end_b)) in seconds, or None.
    A stretch longer than [max_s] (a recap, or the same file twice) is not an intro."""
    if not a or not b:
        return None
    best = None
    best_len = 0
    for shift in candidate_shifts(a, b):
        s, e = _longest_run(a, b, shift)
        if e - s > best_len:
            best_len, best = e - s, (s, e, shift)
    if best is None:
        return None
    s, e, shift = best
    if len(set(a[s:e])) < MIN_DISTINCT * (e - s):
        return None  # mostly one or two repeated values: silence or hum, not a theme
    length = (e - s) * POINT_SECONDS
    if length < min_s or length > max_s:
        return None
    ta = (round(s * POINT_SECONDS, 1), round(e * POINT_SECONDS, 1))
    tb = (round((s - shift) * POINT_SECONDS, 1), round((e - shift) * POINT_SECONDS, 1))
    return ta, tb


def intros_for(fps):
    """{episode key: (start, end)} for every episode whose intro matched at least one other episode's.
    [fps] is {episode key: fingerprint}. Each episode keeps its longest match."""
    keys = list(fps)
    found = {}
    for i, ka in enumerate(keys):
        for kb in keys[i + 1:]:
            m = shared_segment(fps[ka], fps[kb])
            if not m:
                continue
            for k, seg in ((ka, m[0]), (kb, m[1])):
                if k not in found or seg[1] - seg[0] > found[k][1] - found[k][0]:
                    found[k] = seg
    return found


if __name__ == "__main__":
    import sys
    paths = sys.argv[1:]
    if len(paths) < 2:
        sys.exit("usage: catseye_intros.py EPISODE1 EPISODE2 [...]")
    res = intros_for({p: fingerprint(p) for p in paths})
    for p in paths:
        seg = res.get(p)
        print(p, "->", "no intro found" if seg is None else "intro %.1f s to %.1f s" % seg)
