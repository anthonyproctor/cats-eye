"""Pure parts of soak_tv: the demo server it stores, and how it reads "Cats Eye is in front and playing". Run from tools/."""
import re
import unittest
import sys
from unittest import mock

import soak_tv as s

ACTIVITIES_FRONT = """ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)
Display #0 (activities from top to bottom):
  * Task{8f1c2d #31 type=standard A=10142:me.proctor.shieldplayer U=0 visible=true}
  ResumedActivity: ActivityRecord{5b2e9a1 u0 me.proctor.shieldplayer/.MainActivity t31}
 mFocusedApp=ActivityRecord{5b2e9a1 u0 me.proctor.shieldplayer/.MainActivity t31}
"""
ACTIVITIES_LAUNCHER = """  mResumedActivity: ActivityRecord{77aa01 u0 com.google.android.tvlauncher/.MainActivity t2}
  topResumedActivity=ActivityRecord{77aa01 u0 com.google.android.tvlauncher/.MainActivity t2}
"""
AUDIO = """  players:
  AudioPlaybackConfiguration piid:63 deviceId:2 type:android.media.AudioTrack u/pid:10142/4021 state:started attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MOVIE flags=0x800 tags= bundle=null sessionId:281
  AudioPlaybackConfiguration piid:71 deviceId:2 type:android.media.AudioTrack u/pid:10088/990 state:paused attr:AudioAttributes: usage=USAGE_MEDIA
"""


class DemoServerTest(unittest.TestCase):
    def test_stores_exactly_what_demo_mode_matches(self):
        # DemoMode.isDemo() compares the trimmed, lowercased bare name with these three.
        with open(s.os.path.join(s.HERE, "..", "app", "src", "debug", "java", "me", "proctor", "shieldplayer", "DemoMode.kt")) as fh:
            src = fh.read()
        names = {m.group(2) for m in re.finditer(r'const val (SERVER|STRESS|PUBLIC) = "([^"]+)"', src)}
        self.assertEqual(set(s.DEMO_SERVERS), names)
        for raw, want in (("demo-public", "demo-public"), ("http://demo-public", "demo-public"), (" HTTPS://Demo-Public/ ", "demo-public"),
                          ("demo", "demo"), ("stress", "stress")):
            self.assertEqual(want, s.demo_server(raw), raw)

    def test_refuses_a_server_that_isnt_a_demo(self):
        for raw in ("", None, "demo-public.example.com", "http://192.168.1.5:8080", "demo public", "http://demo-public/x"):
            with self.assertRaises(SystemExit):
                s.demo_server(raw)

    def test_ensure_demo_login_stores_the_bare_name_and_clears_the_rest(self):
        class FakeAdmin:
            def __init__(self):
                self.logins = [{"id": "a1", "server": "http://demo-public"}, {"id": "b2", "server": "http://provider.example"}]

            def secrets(self):
                return {"logins": [dict(l) for l in self.logins]}

            def remove_login(self, lid):
                self.logins = [l for l in self.logins if l["id"] != lid]

            def add_login(self, login):
                self.logins.append(dict(login, id="c3"))
        hub = s.Hub(None, None, 8798)
        hub.admin = FakeAdmin()
        self.assertTrue(hub.ensure_demo_login("http://demo-public", "SoakPlanted-x"))
        self.assertEqual(["demo-public"], [l["server"] for l in hub.admin.logins])


class HubAdminTest(unittest.TestCase):
    """Protocol 3: the admin client must carry the pinned hub box key, or every add_login fails (sealing)."""

    def _admin_json(self, cfg):
        import json, tempfile
        fh = tempfile.NamedTemporaryFile("w", suffix=".json", delete=False)
        json.dump(cfg, fh); fh.close()
        self.addCleanup(s.os.remove, fh.name)
        return fh.name

    def test_admin_client_gets_the_pinned_box_key(self):
        s.sys.path.insert(0, s.os.path.join(s.HERE, "..", "hub"))
        try:
            import catseye_hub  # noqa: F401  (needs the cryptography package, as the hub does)
        except ImportError:
            self.skipTest("cryptography not installed")
        path = self._admin_json({"secret": "ab" * 32, "device_id": "dev12345", "box_pub": "BOXPUB"})
        hub = s.Hub(None, None, 8798, path)
        self.assertEqual("BOXPUB", hub.admin.box_pub)

    def test_refuses_an_admin_json_without_a_hub_key(self):
        path = self._admin_json({"secret": "ab" * 32, "device_id": "dev12345"})
        with self.assertRaises(SystemExit):
            s.Hub(None, None, 8798, path)


class StartVodTest(unittest.TestCase):
    """The VOD start never answers the exit prompt and only presses OK on Featured, then on Play/Resume."""

    def _tv(self, foci):
        tv = s.Tv("emulator-0")
        tv.keys, seq = [], list(foci)
        tv.relaunch = lambda: None
        tv.wait_for_show_hero = lambda: True
        tv.focused = lambda: seq.pop(0) if seq else ""
        tv.key = lambda *codes, gap=0.6: tv.keys.extend(codes)
        return tv

    def test_featured_then_resume_plays(self):
        tv = self._tv(["Featured: next episode, Show", "Play Resume S4:E3 | Resume"])
        self.assertTrue(tv.start_vod())
        self.assertEqual([23, 23], tv.keys)

    def test_exit_prompt_is_closed_with_back_not_answered(self):
        tv = self._tv(["Stay | Stay", "Home , selected", "Featured: x", "Resume S1:E1"])
        self.assertTrue(tv.start_vod())
        self.assertEqual([4, 22, 23, 23], tv.keys)

    def test_gives_up_without_pressing_ok_elsewhere(self):
        tv = self._tv(["Rows", "Rows", "Rows"])
        self.assertFalse(tv.start_vod())
        self.assertNotIn(23, tv.keys)

    # 1.32 (1.34 and 1.35 soaks): a Look's hero or a Continue Watching card is never resumed. The VOD phase starts a
    # show from Season 1, Episode 1 on the Shows tab, so short demo episodes can't run out inside the phase.
    SHOW_PATH = ["Home, current", "Home, current", "Movies | Movies", "Shows | Shows"]
    EPISODE_1 = ["Play S1:E1 | Play S1:E1", "Season 1, selected | Season 1", "Episode 1: Episode 1, 54 min | E1"]

    def test_look_hero_starts_a_show_from_episode_1(self):
        tv = self._tv(["Resume S4:E3 | Resume"] + self.SHOW_PATH + ["Show: The Silent Harbor"] + self.EPISODE_1)
        self.assertTrue(tv.start_vod())
        #            nav Up x3    Right x2  Shows  show  Down to seasons  OK Season 1, Down  OK Episode 1
        self.assertEqual([19, 19, 19, 22, 22, 23, 23, 20, 23, 20, 23], tv.keys)

    def test_continue_watching_is_stepped_past_not_resumed(self):
        # The Shows tab opens on Continue Watching (S4:E5, near the end): Down to a show card, then Episode 1.
        tv = self._tv(["Movie: Night of the Living Dead, 37% watched"] + self.SHOW_PATH +
                      ["The Hollow Station Files, S4:E5, 49% watched", "Show: The Hollow Station Files",
                       "Resume S4:E5 | Resume", "Season 4, selected | Season 4", "Season 3 | Season 3", "Season 2 | Season 2",
                       "Season 1 | Season 1", "Episode 1: Episode 1, 54 min | E1"])
        self.assertTrue(tv.start_vod())
        self.assertEqual([19, 19, 19, 22, 22, 23, 20, 23, 20, 21, 21, 21, 23, 20, 23], tv.keys)
        self.assertEqual(4, tv.keys.count(23))  # Shows, the show, Season 1, Episode 1: never OK on the resume card

    def test_gives_up_if_episode_1_isnt_reached(self):
        tv = self._tv(["Play | Play"] + self.SHOW_PATH + ["Show: The Silent Harbor", "Play S1:E1", "Season 1, selected", "More like this"])
        self.assertFalse(tv.start_vod())
        self.assertEqual(3, tv.keys.count(23))  # Shows, the show, Season 1; never one on what it can't name

    def test_no_show_card_never_presses_ok_on_a_movie(self):
        tv = self._tv(["Play | Play"] + self.SHOW_PATH + ["Movie: Glass Archive Files"] * 6)
        self.assertFalse(tv.start_vod())
        self.assertEqual(1, tv.keys.count(23))  # only the Shows tab's OK


class NextCardTest(unittest.TestCase):
    """Between episodes the Next Episode card's countdown is autoplay: playback() presses Play now once."""

    CARD = '<node text="NEXT EPISODE" /><node text="S1:E3  Episode 3" /><node text="▶  Play now  ·  7 s" focused="true" />'

    def test_next_card_up(self):
        self.assertTrue(s.next_card_up(self.CARD))
        self.assertFalse(s.next_card_up('<node text="Next episode  ⏭" />'))  # the overlay's button, not the card
        self.assertFalse(s.next_card_up(None))

    def _tv(self, uis, playing):
        tv = s.Tv("emulator-0")
        tv.keys, seq, plays = [], list(uis), list(playing)
        tv.front = lambda: s.PKG
        tv.pid = lambda: "42"
        def sh(*args, timeout=30):
            if args[:1] == ("cat",):
                return seq.pop(0) if seq else ""
            if args[:2] == ("dumpsys", "audio"):
                return "started" if (plays.pop(0) if plays else False) else ""
            return ""
        tv.sh = sh
        tv.key = lambda *codes, gap=0.6: tv.keys.extend(codes)
        return tv

    def test_card_is_pressed_once_and_the_next_episode_counts(self):
        orig = s.audio_started
        s.audio_started = lambda dump, pid: dump == "started"
        try:
            tv = self._tv([self.CARD, self.CARD, ""], [False, False, True])
            st = tv.playback(tries=3, gap=0)
        finally:
            s.audio_started = orig
        self.assertTrue(st["playing"])
        self.assertEqual([23], tv.keys)  # one Play now, not one per read

    def test_no_card_presses_nothing(self):
        orig = s.audio_started
        s.audio_started = lambda dump, pid: dump == "started"
        try:
            tv = self._tv(["", "", ""], [False, False, False])
            st = tv.playback(tries=3, gap=0)
        finally:
            s.audio_started = orig
        self.assertFalse(st["playing"])
        self.assertEqual([], tv.keys)

class StartLiveNavTest(unittest.TestCase):
    """Live is reached through a side menu (Left, then Down) or top tabs (Up, then Right), checked by focus."""

    def _tv(self, foci):
        tv = s.Tv("emulator-0")
        tv.keys, seq = [], list(foci)
        tv.relaunch = lambda: None
        tv.focused = lambda: seq.pop(0) if seq else ""
        tv.key = lambda *codes, gap=0.6: tv.keys.extend(codes)
        tv.channel_position = lambda: "3 of 40"
        return tv

    def test_side_menu_runs_down(self):
        tv = self._tv(["Featured: x", "Home , selected"])
        self.assertEqual(20, tv.to_nav())
        self.assertEqual([19, 19, 19, 21], tv.keys)

    def test_top_tabs_run_right(self):
        tv = self._tv(["Home, current"])
        self.assertEqual(22, tv.to_nav())
        self.assertEqual([19, 19, 19], tv.keys)

    def test_top_tabs_reach_live_and_a_channel(self):
        tv = self._tv(["Home, current", "Home, current", "Live", "Channel 1: Sports One"])
        self.assertTrue(tv.start_live())
        self.assertEqual([19, 19, 19, 22, 23, 23], tv.keys)

    def test_top_tabs_live_last_is_reached_without_turning_back(self):
        # 1.22.2's top tabs: Home, Movies, Shows, Live. The old walk turned back at Movies and never got there.
        tv = self._tv(["Home, current", "Home, current | Home", "Movies | Movies", "Shows | Shows", "Live | Live",
                       "NFL | NFL", "Channel 3: STARLINE SPORTS", "Channel 1: NORTHWIND SPORTS 1"])
        self.assertTrue(tv.start_live())
        self.assertEqual([19, 19, 19, 22, 22, 22, 23, 20, 20, 23], tv.keys)

    def test_reaches_channel_1_past_the_1_31_card_rows(self):
        # Live since 1.31 (household with teams): Your Teams, Coming Up, Leagues, Sports on Now, Recently Watched
        # (a list of one: Back, next row), then the first category row. Past the old 6-Down limit.
        rows = ["Avalanche | COL", "Broncos at Jets", "NFL | NFL", "Channel 3: STARLINE SPORTS", "Channel 1: NORTHWIND SPORTS 1",
                "Channel 9: MAPLE ONE", "Channel 1: NORTHWIND SPORTS 1"]
        tv = self._tv(["Home, current", "Home, current", "Live"] + rows)
        positions = ["1 of 1", "1 of 40"]
        tv.channel_position = lambda: positions.pop(0)
        self.assertTrue(tv.start_live())
        self.assertEqual([19, 19, 19, 22, 23, 20, 20, 20, 20, 23, 4, 20, 20, 23], tv.keys)
        self.assertEqual(6, tv.keys[tv.keys.index(23) + 1:].count(20))  # six Downs: the old limit's last chance used up

    def test_gives_up_after_the_row_limit_without_pressing_ok_on_a_card_row(self):
        tv = self._tv(["Home, current", "Home, current", "Live"] + ["NFL | NFL"] * 40)
        self.assertFalse(tv.start_live())
        self.assertEqual(1, tv.keys.count(23))  # only the Live tab's OK
        self.assertEqual(s.Tv.ROWS_TO_CHANNEL, tv.keys.count(20))

    def test_no_nav_never_presses_ok(self):
        tv = self._tv(["Rows"] * 12)
        self.assertFalse(tv.start_live())
        self.assertNotIn(23, tv.keys)


class LaunchTest(unittest.TestCase):
    """A launch that another app's dialog covers (the TV launcher's onboarding) is started again, at most [tries]."""

    def _tv(self, fronts):
        tv = s.Tv("emulator-0")
        tv.starts, seq = [], list(fronts)
        tv.sh = lambda *a: (tv.starts.append(a) if a[:2] == ("am", "start") else None) or ("me.proctor.shieldplayer/.MainActivity" if a[:1] == ("cmd",) else "")
        tv.front = lambda: seq.pop(0) if seq else None
        return tv

    def test_relaunches_when_the_launcher_dialog_is_on_top(self):
        tv = self._tv(["com.google.android.tvlauncher", "me.proctor.shieldplayer"])
        self.assertTrue(tv.launch(wait=0))
        self.assertEqual(2, len(tv.starts))

    def test_gives_up_after_tries(self):
        tv = self._tv(["com.google.android.tvlauncher"] * 5)
        self.assertFalse(tv.launch(tries=3, wait=0))
        self.assertEqual(3, len(tv.starts))


class PlaybackParseTest(unittest.TestCase):
    def test_resumed_package(self):
        self.assertEqual("me.proctor.shieldplayer", s.resumed_package(ACTIVITIES_FRONT))
        self.assertEqual("com.google.android.tvlauncher", s.resumed_package(ACTIVITIES_LAUNCHER))
        self.assertIsNone(s.resumed_package(""))

    def test_audio_started_only_for_that_pid_and_state(self):
        self.assertTrue(s.audio_started(AUDIO, "4021"))
        self.assertFalse(s.audio_started(AUDIO, "990"))     # paused
        self.assertFalse(s.audio_started(AUDIO, "402"))     # a prefix of another pid
        self.assertFalse(s.audio_started(AUDIO, ""))        # no process

    def test_hero_has_episodes(self):
        self.assertTrue(s.hero_has_episodes('<node text="" content-desc="Episodes" /><node text="Play" />'))
        self.assertTrue(s.hero_has_episodes('<node text="Episodes" content-desc="" />'))
        self.assertFalse(s.hero_has_episodes('<node text="Details" content-desc="Details" /><node text="Episodes left" />'))
        self.assertFalse(s.hero_has_episodes(None))

    def test_one_channel_list(self):
        self.assertTrue(s.one_channel_list("1 of 1"))
        self.assertFalse(s.one_channel_list("1 of 6"))
        self.assertFalse(s.one_channel_list(None))
        self.assertFalse(s.one_channel_list("11 of 12"))

    def test_overlay_position(self):
        self.assertEqual(s.overlay_position('<node text="2 of 6" />'), "2 of 6")
        self.assertEqual(s.overlay_position('<node text="2 of 6  ·  Profile: Me" />'), "2 of 6")  # two or more profiles
        self.assertIsNone(s.overlay_position('<node text="12 of 6x" />'))
        self.assertIsNone(s.overlay_position(None))

    def test_launcher_component(self):
        out = "priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=false\nme.proctor.shieldplayer/.MainActivity\n"
        self.assertEqual("me.proctor.shieldplayer/.MainActivity", s.launcher_component(out))
        self.assertIsNone(s.launcher_component("No activity found\n"))

    def test_playback_fails_names_each_bad_phase(self):
        checks = {"vod_start": {"front": "com.google.android.tvlauncher", "playing": False},
                  "vod_end": {"front": s.PKG, "playing": True},
                  "zap_start": {"front": s.PKG, "playing": False, "reconnecting": True},
                  "zap_end": {"front": None, "playing": False}}
        fails = s.playback_fails(checks)
        self.assertEqual(3, len(fails))
        self.assertIn("vod_start: Cats Eye wasn't in front (com.google.android.tvlauncher was)", fails)
        self.assertIn("zap_start: Cats Eye was in front but not playing (Reconnecting)", fails)
        self.assertIn("zap_end: Cats Eye wasn't in front (nothing was)", fails)
        self.assertEqual([], s.playback_fails({"vod_start": {"front": s.PKG, "playing": True}}))


class ZapCountsStartTest(unittest.TestCase):
    """The zap check counts the channel zapping started on, so one zap that lands passes (it took ~7 minutes before)."""

    def test_one_landed_zap_after_the_start_passes(self):
        seen = s.zap_positions("1 of 40", ["2 of 40"])
        self.assertEqual(["1 of 40", "2 of 40"], seen)
        self.assertTrue(s.zap_changed(seen))

    def test_without_the_start_one_zap_was_not_enough(self):
        self.assertFalse(s.zap_changed(s.zap_positions(None, ["2 of 40"])))

    def test_missed_overlays_and_a_stuck_channel_still_fail(self):
        self.assertEqual(["1 of 40"], s.zap_positions("1 of 40", [None, ""]))
        self.assertFalse(s.zap_changed(s.zap_positions("1 of 40", [None, "1 of 40", "1 of 40"])))
        self.assertFalse(s.zap_changed(s.zap_positions(None, [])))

    def test_start_live_records_where_it_tuned(self):
        tv = s.Tv("emulator-5554")
        self.assertIsNone(tv.start_position)
        focus = iter(["Channel 1: News"])
        with mock.patch.object(tv, "relaunch"), mock.patch.object(tv, "to_nav", return_value="side"), \
                mock.patch.object(tv, "to_live_tab", return_value=True), mock.patch.object(tv, "key"), \
                mock.patch.object(tv, "focused", side_effect=lambda: next(focus, "")), \
                mock.patch.object(tv, "channel_position", return_value="1 of 40"), mock.patch.object(s.time, "sleep"):
            self.assertTrue(tv.start_live())
        self.assertEqual("1 of 40", tv.start_position)


if __name__ == "__main__":
    unittest.main()


class MultiviewSoakTest(unittest.TestCase):
    """1.36 --multiview: the plan, the log parsing and the verdict (pure; no TV)."""

    def test_full_plan_is_twenty_swaps_at_each_interval_with_the_companion_open_half_the_time(self):
        plan = s.multiview_plan(20 * 60)
        swaps = [s for s in plan if s[0] == "swaps"]
        by = {}
        for _, interval, count, open_ in swaps:
            by.setdefault(interval, 0)
            by[interval] += count
        self.assertEqual({1: 20, 5: 20, 30: 20}, by)
        self.assertEqual(plan[0], ("warm", 45))  # past the 30 s spoiler delay before the first swap
        opened = sum(c * i for _, i, c, o in swaps if o); closed = sum(c * i for _, i, c, o in swaps if not o)
        self.assertTrue(opened > 0 and closed > 0)
        self.assertEqual("toggle", plan[-1][0])
        self.assertLessEqual(sum(s[1] if s[0] != "swaps" else s[1] * s[2] for s in plan), 20 * 60)

    def test_short_plan_keeps_at_least_three_swaps_per_interval(self):
        plan = s.multiview_plan(120)
        self.assertTrue(all(s[2] >= 3 for s in plan if s[0] == "swaps" and s[1] != 30))
        self.assertTrue(sum(s[2] for s in plan if s[0] == "swaps" and s[1] == 30) >= 3)

    LOG = ("12-13 15:37:45.768  3051  3051 I CatsEyeMv: state=starting slots=1\n"
           "12-13 15:37:45.770  3051  3051 I CatsEyeMv: state=two slots=2\n"
           "12-13 15:38:45.000  3051  3051 I CatsEyeMv: swap_drawn ms=48 held=false fresh=false tile=B open=false espn_calls=10\n"
           "12-13 15:38:46.000  3051  3051 I CatsEyeMv: swap_drawn ms=61 held=true fresh=true tile=A open=true espn_calls=10\n"
           "12-13 15:39:00.000  3051  3051 I CatsEyeMv: state=one slots=1\n")

    def test_parses_swaps_and_states(self):
        sw = s.parse_swaps(self.LOG)
        self.assertEqual([48, 61], [w["ms"] for w in sw])
        self.assertTrue(sw[1]["held"] and sw[1]["fresh"] and sw[1]["open"])
        self.assertEqual([("starting", 1), ("two", 2), ("one", 1)], s.parse_states(self.LOG))

    def test_p95_and_slope(self):
        self.assertEqual(95, s.p95(list(range(1, 101))))
        self.assertIsNone(s.p95([]))
        flat = [{"t": 60 * i, "pss_kb": 200_000} for i in range(10)]
        self.assertAlmostEqual(0.0, s.pss_slope_mb_per_min(flat))
        climb = [{"t": 60 * i, "pss_kb": 200_000 + 2048 * i} for i in range(10)]
        self.assertAlmostEqual(2.0, s.pss_slope_mb_per_min(climb), places=3)

    def test_verdict(self):
        ok = [{"ms": 50, "held": False, "fresh": False}] * 60
        flat = [{"t": 60 * i, "pss_kb": 200_000} for i in range(10)]
        states = [("starting", 1), ("two", 2), ("one", 1)]
        self.assertEqual([], s.multiview_verdict(60, ok, 4, states, flat, [], False, 0))
        self.assertTrue(any("p95" in f for f in s.multiview_verdict(60, [{"ms": 900, "held": False, "fresh": False}] * 60, 4, states, flat, [], False, 0)))
        self.assertTrue(any("Holding" in f for f in s.multiview_verdict(60, ok[:-1] + [{"ms": 50, "held": True, "fresh": False}], 4, states, flat, [], False, 0)))
        self.assertEqual([], s.multiview_verdict(60, ok[:-1] + [{"ms": 50, "held": True, "fresh": True}], 4, states, flat, [], False, 0))
        self.assertTrue(any("drawn" in f for f in s.multiview_verdict(60, ok[:50], 4, states, flat, [], False, 0)))
        self.assertTrue(any("ESPN" in f for f in s.multiview_verdict(60, ok, 40, states, flat, [], False, 0)))
        self.assertTrue(any("collapsed" in f for f in s.multiview_verdict(60, ok, 4, [("two", 2), ("one", 1), ("two", 2), ("one", 1)], flat, [], False, 0)))
        self.assertTrue(any("slots" in f for f in s.multiview_verdict(60, ok, 4, states, flat, [], False, 1)))
        self.assertTrue(any("planted" in f for f in s.multiview_verdict(60, ok, 4, states, flat, ["x"], False, 0)))

    def test_dry_run_touches_nothing(self):
        import io, contextlib
        out = io.StringIO()
        with mock.patch.object(sys, "argv", ["s.py", "--serial", "emulator-5580", "--minutes", "20", "--dry-run"]), \
                mock.patch.object(s.subprocess, "run", side_effect=AssertionError("touched the TV")), contextlib.redirect_stdout(out):
            s.main()
        self.assertIn('"plan"', out.getvalue())


class MultiviewHoldsTest(unittest.TestCase):
    """QA N1: an unmatched panel or a missing summary after a swap counts as a failure, like Holding."""

    def test_unmatched_and_missing_summary_fail(self):
        line = "I CatsEyeMv: swap_drawn ms=40 held=false fresh=false tile=B open=true espn_calls=3 matched=%s summary=%s\n"
        flat = [{"t": 60 * i, "pss_kb": 200_000} for i in range(10)]
        states = [("two", 2), ("one", 1)]
        ok = s.parse_swaps(line % ("true", "true") * 3)
        self.assertEqual([], s.multiview_verdict(3, ok, 2, states, flat, [], False, 0))
        bad = s.parse_swaps(line % ("false", "true") + line % ("true", "false") + line % ("true", "true"))
        f = s.multiview_verdict(3, bad, 2, states, flat, [], False, 0)
        self.assertTrue(any("unmatched" in x for x in f) and any("plays or stats" in x for x in f))

    def test_old_lines_still_parse(self):
        w = s.parse_swaps("I CatsEyeMv: swap_drawn ms=40 held=false fresh=false tile=B open=true espn_calls=3\n")[0]
        self.assertTrue(w["matched"] and w["summary"])


class PreviewNetworkTest(unittest.TestCase):
    """1.37 --preview: the outside view of the network (netstats per UID, the emulator's full capture)."""
    NET = """UID stats:
  Pending bytes: 10
  History since boot:
  ident=[{type=9}] uid=10092 set=DEFAULT tag=0x0
    NetworkStatsHistory: bucketDuration=7200
      st=1 rb=100 rp=1 tb=50 tp=1 op=0
      st=2 rb=1 rp=1 tb=2 tp=1 op=0
  ident=[{type=9}] uid=10092 set=FOREGROUND tag=0x0
    NetworkStatsHistory: bucketDuration=7200
      st=1 rb=7 rp=1 tb=0 tp=0 op=0
  ident=[{type=9}] uid=1020 set=DEFAULT tag=0x0
    NetworkStatsHistory: bucketDuration=7200
      st=1 rb=40 rp=1 tb=60 tp=1 op=0
UID tag stats:
  ident=[{type=9}] uid=10092 set=DEFAULT tag=0x10
      st=1 rb=999 rp=1 tb=999 tp=1 op=0
"""

    def test_uid_bytes_sums_every_set_and_skips_tags(self):
        self.assertEqual(160, s.uid_bytes(self.NET, 10092))
        self.assertEqual(100, s.uid_bytes(self.NET, 1020))
        self.assertEqual(0, s.uid_bytes(self.NET, 4242))

    @staticmethod
    def pcap(packets):
        import struct
        out = struct.pack("<IHHiIII", 0xa1b2c3d4, 2, 4, 0, 0, 65535, 1)
        for t, sp, dp, body in packets:
            udp = struct.pack(">HHHH", sp, dp, 8 + len(body), 0) + body
            ip = bytes([0x45, 0]) + struct.pack(">H", 20 + len(udp)) + b"\0" * 5 + bytes([17]) + b"\0" * 10
            frame = b"\0" * 12 + b"\x08\x00" + ip + udp
            out += struct.pack("<IIII", int(t), 0, len(frame), len(frame)) + frame
        return out

    @staticmethod
    def dns_query(name):
        q = b"".join(bytes([len(p)]) + p.encode() for p in name.split(".")) + b"\0"
        return b"\x12\x34\x01\x00\x00\x01\x00\x00\x00\x00\x00\x00" + q + b"\x00\x01\x00\x01"

    def test_pcap_window_mdns_and_dns_names(self):
        data = self.pcap([(100, 5353, 5353, self.dns_query("_catseye._tcp.local")), (120, 5353, 5353, self.dns_query("_googlecast._tcp.local")), (200, 40000, 53, self.dns_query("site.api.espn.com")),
                          (210, 40001, 53, self.dns_query("connectivitycheck.gstatic.com")), (900, 5353, 5353, b"y")])
        pk = s.pcap_packets(data, 150, 800)
        self.assertEqual(2, len(pk))  # the espn and gstatic lookups; both mDNS packets are before 150
        names = s.dns_names(pk)
        self.assertEqual({"site.api.espn.com", "connectivitycheck.gstatic.com"}, names)
        fails = s.preview_network_verdict(0, 0, s.pcap_packets(data), names)  # (app bytes, NSD client windows)
        self.assertTrue(any("_catseye._tcp.local" in f for f in fails), fails)
        self.assertFalse(any("googlecast" in f for f in fails), fails)  # the TV's own Cast service isn't the app
        self.assertTrue(any("site.api.espn.com" in f for f in fails))
        self.assertFalse(any("gstatic" in f for f in fails))

    def test_clean_window_passes_and_uid_traffic_fails(self):
        self.assertEqual([], s.preview_network_verdict(0, 0, [], set()))
        self.assertEqual(2, len(s.preview_network_verdict(12, 3, [], set())))

    def test_capture_clock_offset_and_windows(self):
        import tempfile, os
        data = self.pcap([(1000 + 25200, 5353, 5353, b"a"), (1100 + 25200, 40000, 53, self.dns_query("x.example"))])
        self.assertEqual(25200, s.pcap_clock_offset(data, 1100))
        with tempfile.NamedTemporaryFile(delete=False) as f:
            f.write(data)
        self.addCleanup(os.unlink, f.name)
        os.utime(f.name, (1100, 1100))
        self.assertEqual(1, len(s.pcap_in_windows(f.name, [(980, 1020)])))
        # Second opinion #3: the start is never trimmed; it reaches back 10 s (the capture lags the host's clock).
        self.assertEqual(1, len(s.pcap_in_windows(f.name, [(1005, 1030)])), "a start-up packet stamped before the window opened")
        self.assertEqual(0, len(s.pcap_in_windows(f.name, [(1011, 1030)])))
        self.assertEqual(1, len(s.pcap_in_windows(f.name, [(970, 1008)])), "the end isn't trimmed (a short window kept whole)")
        self.assertEqual(0, len(s.pcap_in_windows(f.name, [(970, 999)])))
        self.assertEqual(1, len(s.pcap_in_windows(f.name, [(1006, 1007)])), "a 1 s window still sees its start-up")
        self.assertEqual(0, len(s.pcap_in_windows(f.name, [(1020, 1090)])))

    def test_old_process_sockets_and_foreign_peers(self):  # re-check R3
        proc = ("  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n"
                "   0: 0F02000A:C4DA 0672528C:01BB 01 00000000:00000000 00:00000000 00000000 10092        0 1\n"
                "   1: 0F02000A:C4DB 0477D9AC:01BB 01 00000000:00000000 00:00000000 00000000 10050        0 2\n"
                "   2: 0000000000000000FFFF00000F02000A:9C40 0000000000000000FFFF0000047BD9AC:01BB 01 0:0 0:0 0 10092 0 3\n")
        flows = s.app_socket_flows(proc, 10092)
        self.assertEqual({("140.82.114.6", 443, 50394), ("172.217.123.4", 443, 40000)}, flows)
        self.assertEqual(2, len(s.app_sockets(proc, 10092)))
        emu = "10.0.2.15"
        s.EMU_IPS.clear(); s.EMU_IPS.add(emu)
        pk = [(1, "tcp", emu, "140.82.114.6", 50394, 443, 40, b""), (1, "tcp", "140.82.114.6", emu, 443, 50394, 40, b""),
              (2, "udp", emu, "172.217.1.1", 5000, 443, 1200, b""), (3, "tcp", emu, "93.184.216.34", 41000, 443, 60, b""),
              (4, "udp", emu, "10.0.2.3", 5001, 53, 50, b""), (5, "udp", emu, "224.0.0.251", 5353, 5353, 80, b"")]
        tr = s.window_traffic(pk, {("140.82.114.6", 443, 50394)})
        self.assertEqual(80, tr.teardown)
        self.assertEqual((40, 40), (tr.old_tx, tr.old_rx), "egress and ingress on the old socket apart (second re-check S2)")
        unknown = tr.unknown
        self.assertEqual({("172.217.1.1", 443, "udp"): 1200, ("93.184.216.34", 443, "tcp"): 60}, unknown)
        foreign = {k: v for k, v in unknown.items() if not s.system_peer(k[0], {})}
        self.assertEqual({("93.184.216.34", 443, "tcp"): 60}, foreign, "Google's ranges are the system's")
        self.assertTrue(s.system_peer("93.184.216.34", {"93.184.216.34": {"connectivitycheck.gstatic.com"}}))
        # Windows start at the old process's exit as the capture saw it (its FIN), else 10 s before OK.
        import struct, tempfile, os
        def frame(t, src, dst, sp, dp, flags):
            ip = struct.pack(">BBHHHBBH4s4s", 0x45, 0, 40, 0, 0, 64, 6, 0, bytes(map(int, src.split("."))), bytes(map(int, dst.split("."))))
            tcp = struct.pack(">HHIIBBHHH", sp, dp, 0, 0, 0x50, flags, 0, 0, 0)
            pkt = b"\0" * 12 + b"\x08\x00" + ip + tcp
            return struct.pack("<IIII", int(t), int((t % 1) * 1e6), len(pkt), len(pkt)) + pkt
        cap = struct.pack("<IHHiIII", 0xa1b2c3d4, 2, 4, 0, 0, 65535, 1) + frame(999.0, "10.0.2.15", "1.2.3.4", 5, 6, 0x10) + \
            frame(1000.6, emu, "140.82.114.6", 50394, 443, 0x11)
        self.assertEqual([(1000.6, 1010, True)], [(round(x, 1), y, z) for x, y, z in s.anchored_windows(cap, 0, [(1000, 1010)], {("140.82.114.6", 443, 50394)})])
        self.assertEqual([(990, 1010, False)], s.anchored_windows(cap, 0, [(1000, 1010)], set()))
        # The verdict: the old process's teardown is allowed for, nothing more; a foreign peer or a socket fails.
        self.assertEqual([], s.preview_network_verdict(80, 0, [], set(), 80, {}, set()))
        self.assertEqual(1, len(s.preview_network_verdict(81, 0, [], set(), 80, {}, set())))
        self.assertEqual(1, len(s.preview_network_verdict(0, 0, [], set(), 0, foreign, set())))
        self.assertEqual(1, len(s.preview_network_verdict(0, 0, [], set(), 0, {}, {("1.2.3.4", 443, 5, "01")})))


class SecondReCheckTest(unittest.TestCase):  # review-1.37-recheck, second re-check S1, S2, S3, S5
    def setUp(self):
        s.EMU_IPS.clear(); s.EMU_IPS.add("10.0.2.15")

    def test_s1_a_known_name_decides_and_gcp_customers_are_not_google(self):
        self.assertFalse(s.system_peer("34.120.1.1", {}), "GCP customer ranges are out")
        self.assertFalse(s.system_peer("35.190.1.1", {}))
        self.assertTrue(s.system_peer("142.250.1.1", {}), "Google's own range, with no name in the capture")
        self.assertFalse(s.system_peer("142.250.1.1", {"142.250.1.1": {"api.example-app.com"}}), "a known app name wins over the range")
        for n in ("r1.googlevideo.com", "www.youtube.com", "i.ytimg.com", "lh3.googleusercontent.com"):
            self.assertFalse(s.system_peer("142.250.9.9", {"142.250.9.9": {n}}), n)
        self.assertTrue(s.system_peer("142.250.9.9", {"142.250.9.9": {"connectivitycheck.gstatic.com"}}))

    def test_s2_sends_and_receipts_judged_apart(self):
        # The old socket's capture shows 40 out and 160 in; the UID was charged 40 out and 80 in, plus one 60 B SYN.
        self.assertEqual(1, len(s.preview_network_verdict(180, 0, [], set(), 200, {}, set(), app_rx_tx=(80, 100), old_rx_tx=(160, 40))),
                         "the in-bytes' slack can't hide a send")
        self.assertEqual([], s.preview_network_verdict(120, 0, [], set(), 200, {}, set(), app_rx_tx=(80, 40), old_rx_tx=(160, 40)))

    def test_s3_old_socket_bytes_count_from_ok(self):
        old = {("140.82.114.6", 443, 50394)}
        pk = [(999.5, "tcp", "10.0.2.15", "140.82.114.6", 50394, 443, 40, b""), (1000.2, "tcp", "10.0.2.15", "140.82.114.6", 50394, 443, 52, b"")]
        self.assertEqual(52, s.window_traffic(pk, old, old_since=[(1000, 1010)]).old_tx, "before OK isn't the UID counters' span")

    def test_s5_ipv6_aaaa_addresses_and_proc_net(self):
        import socket, struct
        v6 = socket.inet_pton(socket.AF_INET6, "2001:db8::5"); peer = socket.inet_pton(socket.AF_INET6, "2607:f8b0::1")
        l4 = struct.pack(">HHIIBBHHH", 40000, 443, 0, 0, 0x50, 0x02, 0, 0, 0)
        ip6 = struct.pack(">IHBB", 0x60000000, len(l4), 6, 64) + v6 + peer
        pkt = b"\0" * 12 + b"\x86\xdd" + ip6 + l4
        cap = struct.pack("<IHHiIII", 0xa1b2c3d4, 2, 4, 0, 0, 65535, 1) + struct.pack("<IIII", 1000, 0, len(pkt), len(pkt)) + pkt
        f = s.pcap_flows(cap)
        self.assertEqual([("tcp", "2001:db8::5", "2607:f8b0::1", 40000, 443)], [x[1:6] for x in f])
        s.EMU_IPS.add("2001:db8::5")
        self.assertEqual({("2607:f8b0::1", 443, "tcp"): f[0][6]}, s.window_traffic(f, set()).unknown)
        # AAAA answer
        q = b"\x03api\x07example\x03com\x00"
        ans = b"\xc0\x0c" + struct.pack(">HHIH", 28, 1, 60, 16) + peer
        body = struct.pack(">HHHHHH", 1, 0x8180, 1, 1, 0, 0) + q + b"\x00\x1c\x00\x01" + ans
        self.assertEqual({"2607:f8b0::1": {"api.example.com"}}, s.dns_answers([(0, "udp", "10.0.2.3", "10.0.2.15", 53, 5000, 0, body, 0)]))
        self.assertEqual({"10.0.2.16", "fec0::5054:ff:fe12:3456"}, s.emu_addresses(
            "1: lo: <LOOPBACK>\n    inet 127.0.0.1/8 scope host lo\n    inet6 ::1/128 scope host\n"
            "2: wlan0: <UP>\n    inet 10.0.2.16/24 brd 10.0.2.255 scope global wlan0\n"
            "    inet6 fec0::5054:ff:fe12:3456/64 scope site dynamic\n    inet6 fe80::5054:ff:fe12:3456/64 scope link\n"))
        self.assertFalse(s.proc_net_ok("cat: /proc/net/tcp: Permission denied"))
        self.assertTrue(s.proc_net_ok("  sl  local_address rem_address   st\n"))
        self.assertEqual("2607:f8b0::1", s.proc_ip("B0F80726000000000000000001000000"))
        self.assertEqual(1, len(s.preview_network_verdict(0, 0, [], set(), 0, {}, set(), window_packets=0)), "a window that saw nothing fails")


class EmuAddressesReadTest(unittest.TestCase):  # review 1.39 M2
    def test_every_soak_reads_the_emulator_addresses(self):
        import inspect
        for fn in (s.soak, s.soak_multiview):
            self.assertIn("read_emu_addresses(tv)", inspect.getsource(fn), fn.__name__)

    def test_read_emu_addresses_sets_them(self):
        class FakeTv:
            def sh(self, *a):
                return "2: eth0: <UP>\n    inet 10.0.2.16/24 scope global eth0\n"
        try:
            self.assertEqual({"10.0.2.16"}, s.read_emu_addresses(FakeTv()))
            self.assertEqual({"10.0.2.16"}, s.EMU_IPS)
        finally:
            s.EMU_IPS.clear(); s.EMU_IPS.add("10.0.2.15")
