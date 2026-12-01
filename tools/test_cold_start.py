import unittest

import cold_start as c


class ColdStartTest(unittest.TestCase):
    def test_reads_total_time(self):
        out = "Starting: Intent { cmp=me.proctor.shieldplayer/.MainActivity }\nStatus: ok\nLaunchState: COLD\nTotalTime: 1245\nWaitTime: 1304\n"
        self.assertEqual(1245, c.total_time(out))
        self.assertIsNone(c.total_time("Status: timeout"))

    def test_reads_fully_drawn(self):
        log = ("I ActivityTaskManager: Displayed me.proctor.shieldplayer/.MainActivity: +1s245ms\n"
               "I ActivityTaskManager: Fully drawn me.proctor.shieldplayer/.MainActivity: +2s31ms\n")
        self.assertEqual(2031, c.fully_drawn(log))
        self.assertEqual(870, c.fully_drawn("I ActivityTaskManager: Fully drawn me.proctor.shieldplayer/.MainActivity: +870ms"))
        self.assertIsNone(c.fully_drawn("I ActivityTaskManager: Fully drawn com.other.app/.Main: +1s0ms"))

    def test_verdict(self):
        self.assertEqual(True, c.verdict([1000, 1200, 1100], [2000, 2500, 2100], 3000)[0])
        ok, line = c.verdict([1000], [6000, 6100, 5900], 5000)
        self.assertFalse(ok)
        self.assertIn("first usable screen 6000 ms", line)
        self.assertFalse(c.verdict([1000], [], 5000)[0])

    def test_fails_when_runs_miss_fully_drawn(self):
        ok, line = c.verdict([900] * 5, [2000], 4000, runs=5)
        self.assertFalse(ok)
        self.assertIn("4 of 5 runs", line)
        self.assertTrue(c.verdict([900] * 5, [2000, 2100, 2050, 1990], 4000, runs=5)[0])  # one miss in five is fine
        self.assertFalse(c.verdict([900] * 5, [2000, 2100, 2050], 4000, runs=5)[0])

    def test_refuses_a_real_tv(self):
        with self.assertRaises(SystemExit):
            c.main(["--serial", "192.0.2.10:5555", "--runs", "1"])


if __name__ == "__main__":
    unittest.main()
