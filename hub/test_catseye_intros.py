"""Tests for catseye_intros (1.29): the matcher on fingerprint lists, and end to end on generated audio when ffmpeg
and fpcalc are installed."""
import os
import random
import shutil
import subprocess
import tempfile
import unittest

import catseye_intros as ci


def noise(n, seed):
    r = random.Random(seed)
    return [r.getrandbits(32) for _ in range(n)]


class MatcherTest(unittest.TestCase):
    def test_finds_a_shared_stretch_at_different_spots(self):
        pts = lambda s: int(s / ci.POINT_SECONDS)
        theme = noise(pts(40), 1)
        a = noise(pts(30), 2) + theme + noise(pts(60), 3)
        b = noise(pts(75), 4) + theme + noise(pts(40), 5)
        (sa, ea), (sb, eb) = ci.shared_segment(a, b)
        self.assertAlmostEqual(sa, 30, delta=0.5); self.assertAlmostEqual(ea, 70, delta=0.5)
        self.assertAlmostEqual(sb, 75, delta=0.5); self.assertAlmostEqual(eb, 115, delta=0.5)

    def test_survives_a_little_noise_in_the_theme(self):
        pts = lambda s: int(s / ci.POINT_SECONDS)
        theme = noise(pts(40), 1)
        r = random.Random(9)
        noisy = [v ^ (1 << r.randrange(32)) if r.random() < 0.3 else v for v in theme]  # one bit off here and there
        a = noise(pts(20), 2) + theme + noise(pts(20), 3)
        b = noise(pts(50), 4) + noisy + noise(pts(20), 5)
        m = ci.shared_segment(a, b)
        self.assertIsNotNone(m)
        self.assertAlmostEqual(m[0][1] - m[0][0], 40, delta=1.5)

    def test_too_short_or_too_long_is_not_an_intro(self):
        pts = lambda s: int(s / ci.POINT_SECONDS)
        sting = noise(pts(6), 1)
        self.assertIsNone(ci.shared_segment(noise(pts(30), 2) + sting + noise(pts(30), 3), noise(pts(10), 4) + sting + noise(pts(30), 5)))
        same = noise(pts(300), 7)  # the same file twice (or a long recap): not an intro
        self.assertIsNone(ci.shared_segment(same, list(same)))

    def test_nothing_shared(self):
        self.assertIsNone(ci.shared_segment(noise(2000, 1), noise(2000, 2)))
        self.assertIsNone(ci.shared_segment([], noise(10, 1)))

    def test_silence_or_hum_is_never_an_intro(self):  # review 1.30 #7
        pts = lambda s: int(s / ci.POINT_SECONDS)
        for quiet in ([0] * pts(40), [627964279] * pts(40)):  # digital silence, and fpcalc's value for it
            a = noise(pts(30), 2) + quiet + noise(pts(60), 3)
            b = noise(pts(75), 4) + quiet + noise(pts(40), 5)
            self.assertEqual([], ci.candidate_shifts(a, b))  # a value repeated all over votes for nothing
            self.assertIsNone(ci.shared_segment(a, b))
        # A hum cycling through a few values (none repeated enough to be skipped as a vote) still isn't a theme.
        hum = (noise(20, 9) * 20)[:pts(40)]
        self.assertIsNone(ci.shared_segment(noise(pts(30), 2) + hum + noise(pts(60), 3), noise(pts(75), 4) + hum + noise(pts(40), 5)))
        # A real theme after a shared silent cold open is still found.
        theme = noise(pts(40), 1)
        m = ci.shared_segment(noise(pts(30), 2) + [0] * pts(5) + theme + noise(pts(60), 3),
                              noise(pts(75), 4) + [0] * pts(5) + theme + noise(pts(40), 5))
        self.assertIsNotNone(m)
        self.assertAlmostEqual(m[0][1], 75, delta=0.5)

    def test_intros_for_a_season(self):
        pts = lambda s: int(s / ci.POINT_SECONDS)
        theme = noise(pts(35), 1)
        fps = {"e1": noise(pts(10), 2) + theme + noise(pts(30), 3),
               "e2": noise(pts(90), 4) + theme + noise(pts(30), 5),
               "e3": noise(pts(200), 6)}  # this one has no intro (a cold-open special)
        got = ci.intros_for(fps)
        self.assertEqual({"e1", "e2"}, set(got))
        self.assertAlmostEqual(got["e2"][0], 90, delta=0.5)


@unittest.skipUnless(shutil.which("ffmpeg") and shutil.which("fpcalc"), "needs ffmpeg and fpcalc")
class RealAudioTest(unittest.TestCase):
    def _clip(self, d, name, *parts):
        """Concatenates generated audio parts: ("theme", secs) is the shared music, ("other", secs, seed) is not."""
        files = []
        for i, p in enumerate(parts):
            f = os.path.join(d, "%s_%d.wav" % (name, i))
            if p[0] == "theme":
                src = "aevalsrc=0.4*sin(2*PI*(220+110*floor(mod(t\\,8)))*t)+0.3*sin(2*PI*(330+55*floor(mod(t*2\\,6)))*t):s=11025:d=%d" % p[1]
            else:
                src = "anoisesrc=d=%d:c=pink:r=11025:a=0.5:seed=%d" % (p[1], p[2])
            subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", src, "-ac", "1", f], check=True)
            files.append(f)
        lst = os.path.join(d, name + ".txt")
        with open(lst, "w") as fh:
            fh.write("".join("file '%s'\n" % f for f in files))
        out = os.path.join(d, name + ".wav")
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "concat", "-safe", "0", "-i", lst, "-c", "copy", out], check=True)
        return out

    def test_finds_the_theme_in_two_generated_episodes(self):
        with tempfile.TemporaryDirectory() as d:
            e1 = self._clip(d, "e1", ("other", 30, 11), ("theme", 40), ("other", 60, 12))
            e2 = self._clip(d, "e2", ("other", 75, 21), ("theme", 40), ("other", 40, 22))
            got = ci.intros_for({"e1": ci.fingerprint(e1), "e2": ci.fingerprint(e2)})
            self.assertIn("e1", got); self.assertIn("e2", got)
            # Where you land (the end) is what matters and is tight. The start reads up to ~3 s early: Chromaprint's
            # filters look a couple of seconds ahead, so the match begins just before the music does (harmless: the
            # Skip button only shows a little sooner).
            self.assertAlmostEqual(got["e1"][1], 70, delta=1); self.assertAlmostEqual(got["e2"][1], 115, delta=1)
            self.assertTrue(27 <= got["e1"][0] <= 30.5); self.assertTrue(72 <= got["e2"][0] <= 75.5)


if __name__ == "__main__":
    unittest.main()
