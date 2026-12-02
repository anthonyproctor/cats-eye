import unittest

import problem_log as p

DUMP = """PROVIDER ProblemLogProvider{1a2b me.proctor.shieldplayer/.ProblemLogProvider} pid=1234
  Client:
    CATSEYE-PROBLEMS-BEGIN 4
    {"at":1764608191000,"kind":"DISPLAY","what":"Display mode switch to 23.976 Hz (before playback)","screen":"Movie player","title":"Test Show S1:E1","format":"","mode":"3840x2160 @ 60","v":"1.22.0"}
    {"at":1764608192000,"kind":"AUDIO","what":"HDMI audio caps dropped (none)","screen":"Movie player","title":"Test Show S1:E1","format":"HEVC 3840x2160, EAC3","mode":"3840x2160 @ 23.976","v":"1.22.0"}
    not json
    {"at":1764608195000,"kind":"START","what":"Time to first audio: 4100 ms","screen":"Movie player","title":"Test Show S1:E1","format":"","mode":"","v":"1.22.0"}
    {"at":1764608196000,"kind":"NAVIGATION","what":"Browse Movies in 112 ms (rows kept) from Browse Home","screen":"Browse Movies","title":"","format":"","mode":"","v":"1.22.2"}
    CATSEYE-PROBLEMS-END
"""


class ProblemLogToolTest(unittest.TestCase):
    def test_parses_the_provider_block(self):
        e = p.parse(DUMP)
        self.assertEqual(4, len(e))
        self.assertEqual("AUDIO", e[1]["kind"])

    def test_no_block_is_none(self):
        self.assertIsNone(p.parse("No providers match: me.proctor.shieldplayer/.ProblemLogProvider"))
        self.assertEqual([], p.parse("CATSEYE-PROBLEMS-BEGIN 0\nCATSEYE-PROBLEMS-END"))

    def test_asks_for_the_log_by_name(self):
        cmd = p.command("emulator-5584")
        self.assertEqual(["dumpsys", "activity", "provider", p.PROVIDER, "catseye-problems"], cmd[4:])
        self.assertEqual(["-s", "emulator-5584"], cmd[1:3])

    def test_line_and_select(self):
        e = p.parse(DUMP)
        self.assertIn("Audio", p.line(e[1]))
        self.assertIn("Test Show S1:E1", p.line(e[1]))
        self.assertEqual(1, len(p.select(e, kind="audio")))
        self.assertEqual(1, len(p.select(e, kind="Start")))
        self.assertEqual(["NAVIGATION"], [x["kind"] for x in p.select(e, last=1)])

    def test_navigation_kind(self):
        e = p.parse(DUMP)
        nav = p.select(e, kind="Navigation")
        self.assertEqual(1, len(nav))
        self.assertIn("Navigation", p.line(nav[0]))
        self.assertIn("112 ms", p.line(nav[0]))


if __name__ == "__main__":
    unittest.main()
