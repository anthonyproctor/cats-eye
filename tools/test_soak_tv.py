"""Pure parts of soak_tv: the demo server it stores, and how it reads "Cats Eye is in front and playing". Run from tools/."""
import re
import unittest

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

    def test_look_hero_plays_on_one_ok(self):
        tv = self._tv(["Resume S4:E3 | Resume"])
        self.assertTrue(tv.start_vod())
        self.assertEqual([23], tv.keys)

    def test_pills_continue_watching_card_plays_on_one_ok(self):
        tv = self._tv(["Movie: Night of the Living Dead, 37% watched"])
        self.assertTrue(tv.start_vod())
        self.assertEqual([23], tv.keys)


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


if __name__ == "__main__":
    unittest.main()
