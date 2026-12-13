"""Tests for the 1.30 intro job (catseye_intro_job): scope, provider matching, and above all that it never holds a
login while a TV holds or wants one. python3 -m unittest test_catseye_intro_job (from the hub folder)."""
import json
import os
import shutil
import subprocess
import stat
import tempfile
import threading
import time
import unittest

import catseye_hub as h
import catseye_intro_job as job
import catseye_intros as ci
from test_catseye_hub import Clock, new_hub, pair


def noise(n, seed):
    import random
    r = random.Random(seed)
    return [r.getrandbits(32) for _ in range(n)]


PW = "Sekr3tPw!"
DAY = 86_400_000


def resume(profile, ep_key, t, lid="111", prov="", title="Slow Horses", year=2022, tmdb="95480"):
    return ("p/%s/resume/%s" % (profile, ep_key), json.dumps({"kind": "e", "pos": 1, "dur": 2, "lid": lid, "prov": prov,
                                                                "title": title, "year": year, "tmdb": tmdb}), t)


class PureTest(unittest.TestCase):
    def test_title_matches_the_apps_neutral_id(self):
        self.assertEqual("matrix", job.norm_title("The Matrix (1999) (FR)"))
        self.assertEqual("lawandorder", job.norm_title("Law & Order"))
        self.assertEqual("pokemon", job.norm_title("Pokémon"))

    def test_scope_newest_first_one_per_season_skips_done_tried_and_old(self):
        now = 100 * DAY
        rows = [resume("a", "s.tmdb.1.s01e03", now - 5),
                resume("b", "s.tmdb.1.s01e04", now - 9),          # same season: one target
                resume("a", "s.tmdb.2.s03e01", now - 1),          # newest
                resume("a", "s.tmdb.3.s01e01", now - 1),          # this episode already has its intro
                resume("a", "s.tmdb.4.s02e02", now - 1),          # tried yesterday
                resume("a", "s.tmdb.5.s01e01", now - 40 * DAY),   # stale
                ("p/a/resume/m.tmdb.9", json.dumps({"kind": "m"}), now)]
        out = job.scope(rows, ["s.tmdb.3.s01e01"], {"s.tmdb.4|2": now - DAY}, now)
        self.assertEqual([("s.tmdb.2", 3), ("s.tmdb.1", 1)], [(t["show"], t["season"]) for t in out])
        self.assertEqual(3, out[1]["episode"])
        self.assertEqual([], job.scope(rows[4:5], [], {"s.tmdb.4|2": now - 8 * DAY - 1}, now)[1:])
        self.assertEqual(1, len(job.scope(rows[4:5], [], {"s.tmdb.4|2": now - 8 * DAY}, now)))

    def test_scope_is_per_episode_not_per_season(self):  # review 1.30 #5
        now = 100 * DAY
        rows = [resume("a", "s.tmdb.1.s01e05", now - 1)]
        # Episodes 1 to 3 matched: episode 5 is still worth a scan (it used to be skipped with its whole season).
        self.assertEqual([5], [t["episode"] for t in job.scope(rows, ["s.tmdb.1.s01e01", "s.tmdb.1.s01e02", "s.tmdb.1.s01e03"], {}, now)])
        self.assertEqual([], job.scope(rows, ["s.tmdb.1.s01e05"], {}, now))               # matched, or undone by a viewer
        self.assertEqual([], job.scope(rows, [], {"s.tmdb.1|1|5": now - DAY}, now))        # a scan left it unmatched
        self.assertEqual(1, len(job.scope(rows, [], {"s.tmdb.1|1|4": now - DAY}, now)))    # another episode's mark
        self.assertEqual(1, len(job.scope(rows, [], {"s.tmdb.1|1": "junk"}, now)))         # a bad mark is ignored

    def test_series_matched_by_tmdb_then_title_and_year_else_none(self):
        raw = [{"series_id": 7, "name": "Slow Horses", "tmdb": "95480"}, {"series_id": 8, "name": "Dark", "releaseDate": "2017-12-01"},
               {"series_id": 9, "name": "Dark", "releaseDate": "2009-01-01"}, {"series_id": 10, "name": "Bluey"},
               {"series_id": None, "name": "Nope"}, {"name": "Nope"}, "junk"]
        series = [c for c in map(job.compact_series, raw) if c]
        self.assertEqual(4, len(series))                                 # rows without a usable id are dropped
        self.assertEqual("7", job.match_series(series, {"show": "s.tmdb.95480", "tmdb": "", "title": "x"}))
        self.assertEqual("8", job.match_series(series, {"show": "s.t.dark.2017", "title": "Dark", "year": 2017}))
        self.assertIsNone(job.match_series(series, {"show": "s.t.dark.", "title": "Dark", "year": None}))  # ambiguous
        self.assertEqual("10", job.match_series(series, {"show": "s.t.bluey.", "title": "Bluey (AU)", "year": None}))
        self.assertIsNone(job.match_series(series, {"show": "s.t.nope.", "title": "Nope", "year": None}))

    def test_picks_the_watched_episode_and_its_neighbours(self):
        info = {"episodes": {"2": [{"episode_num": n, "id": 500 + n, "container_extension": "mp4"} for n in range(1, 9)]}}
        self.assertEqual([(4, "504", "mp4"), (5, "505", "mp4"), (6, "506", "mp4")], job.pick_episodes(info, 2, 5))
        self.assertEqual([(1, "501", "mp4"), (2, "502", "mp4"), (3, "503", "mp4")], job.pick_episodes(info, 2, 1))
        self.assertEqual([], job.pick_episodes(info, 3, 1))
        # Some panels send a list of seasons (review 1.30: this raised AttributeError before).
        listed = {"episodes": [[{"season": 1, "episode_num": 1, "id": 11}], [{"season": 2, "episode_num": n, "id": 20 + n} for n in (1, 2, 3)]]}
        self.assertEqual([(1, "21", "mkv"), (2, "22", "mkv"), (3, "23", "mkv")], job.pick_episodes(listed, 2, 2))
        self.assertEqual([], job.pick_episodes({"episodes": "x"}, 1, 1))

    def test_stream_parses_an_array_in_small_chunks(self):
        import io
        rows = [{"series_id": i, "name": "Show %d" % i, "tmdb": str(1000 + i), "plot": "x" * 50} for i in range(200)]
        body = json.dumps(rows).encode() + b"  "
        got = list(job.iter_json_array(io.BytesIO(body).read, chunk=7))
        self.assertEqual(rows, got)
        self.assertEqual([1, 23, 456], list(job.iter_json_array(io.BytesIO(b"[1, 23 ,456]").read, chunk=2)))
        self.assertEqual([], list(job.iter_json_array(io.BytesIO(b" [ ] ").read)))
        for bad, kw in ((b'{"error": 1}', {}), (body, {"total_cap": 1000}), (b'[{"a": "' + b"y" * 5000 + b'"}]', {"obj_cap": 1000}),
                        (b"[1, 2", {})):
            with self.assertRaises(ValueError):
                list(job.iter_json_array(io.BytesIO(bad).read, chunk=64, **kw))

    def test_cgroup_memory_limit(self):
        d = tempfile.mkdtemp()
        os.makedirs(os.path.join(d, "system.slice", "catseye-hub.service"))
        with open(os.path.join(d, "cg"), "w") as f:
            f.write("0::/system.slice/catseye-hub.service\n")
        lim = os.path.join(d, "system.slice", "catseye-hub.service", "memory.max")
        for text, want in (("100663296\n", 96 * 1024 * 1024), ("max\n", None)):
            with open(lim, "w") as f:
                f.write(text)
            self.assertEqual(want, job.cgroup_memory_max(os.path.join(d, "cg"), d))
        self.assertIsNone(job.cgroup_memory_max(os.path.join(d, "missing"), d))

    def test_backoff_doubles_to_an_hour(self):
        self.assertEqual([60, 120, 240, 480, 960, 1920, 3600, 3600], [job.next_sleep(n) for n in range(8)])

    def test_connections_from_user_info(self):
        self.assertEqual((2, 1), job.connections({"user_info": {"max_connections": "2", "active_cons": 1}}))
        self.assertEqual((0, 0), job.connections({"user_info": {"max_connections": "lots"}}))
        self.assertEqual((0, 0), job.connections([]))

    def test_ffmpeg_raises_its_own_oom_score_first(self):
        cmd = job.ffmpeg_cmd("/usr/bin/ffmpeg", "/tmp/x/in.txt", 600, "/tmp/x/a.wav", oom_first=True)
        self.assertEqual(["/bin/sh", "-c"], cmd[:2])
        self.assertIn("oom_score_adj", cmd[2])
        self.assertEqual("/usr/bin/ffmpeg", cmd[4])

    def test_ffmpeg_reads_at_most_the_scan_length_of_input(self):  # review 1.30 #8: -t as an input option too
        cmd = job.ffmpeg_cmd("ffmpeg", "/tmp/x/in.txt", 600, "/tmp/x/a.wav", oom_first=False)
        i = cmd.index("-i")
        self.assertEqual(["-t", "600"], cmd[i - 2:i])
        self.assertEqual("600", cmd[cmd.index("-t", i) + 1])

    def test_an_api_call_has_a_wall_clock_deadline(self):  # review 1.30 #3
        import http.server
        class Trickle(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                self.send_response(200); self.end_headers()
                try:
                    self.wfile.write(b"[")
                    for i in range(200):  # one small row every 0.1 s: each read is quick, the whole answer is not
                        self.wfile.write(b'{"series_id": %d},' % i); self.wfile.flush(); time.sleep(0.1)
                    self.wfile.write(b"1]")
                except OSError:
                    pass
            def log_message(self, *a):
                pass
        srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Trickle)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        login = {"server": "http://127.0.0.1:%d" % srv.server_address[1], "username": "u", "password": PW}
        try:
            for params in ({"action": "get_series"}, {}):
                t0 = time.monotonic()
                with self.assertRaises(TimeoutError):
                    got = job.api(login, params, deadline_s=1.0)
                    list(got) if params else got
                self.assertLess(time.monotonic() - t0, 3.0)
        finally:
            srv.shutdown(); srv.server_close()

    def test_only_http_or_https_servers_and_handlers(self):  # second review nit: no file:, ftp: or data:
        for server in ("file:///etc", "ftp://p.example", "data:,x", ""):
            login = {"server": server, "username": "u", "password": PW}
            with self.assertRaises(ValueError):
                job.api(login, {})
            with self.assertRaises(ValueError):
                job.episode_url(login, "5", "mkv")
        kinds = {type(h).__name__ for h in job._opener().handlers}
        self.assertTrue({"HTTPHandler", "HTTPSHandler", "HTTPRedirectHandler"} <= kinds)
        self.assertFalse(kinds & {"FileHandler", "FTPHandler", "DataHandler", "ProxyHandler", "UnknownHandler"})

    def test_the_password_never_reaches_a_command_line(self):
        login = {"server": "http://p.example:80", "username": "u", "password": PW}
        cmd = job.ffmpeg_cmd("ffmpeg", "/tmp/x/in.txt", 600, "/tmp/x/a.wav")
        self.assertNotIn(PW, " ".join(cmd))
        self.assertIn(PW.replace("!", "%21"), job.episode_url(login, "5", "mkv"))


FAKE_FFMPEG = """#!/bin/sh
# Test stand-in: records that it ran, then either sleeps (a long download) or writes the output file (and exits with
# FAKE_RC when set: a download that failed part way).
for last; do :; done
echo run >> "$FAKE_LOG"
if [ -n "$FAKE_SLEEP" ]; then sleep "$FAKE_SLEEP"; fi
echo RIFF > "$last"
exit "${FAKE_RC:-0}"
"""


class ServeStartupTest(unittest.TestCase):
    def test_serve_with_the_intro_job_prints_the_right_hub_name(self):  # live bug 1.30.0: "Cats Eye hub 'None'"
        """`serve --intro-job` starts the job thread before the banner reads the hub's name. Here the job's start is a
        thread that uses the database (no lock) the whole time the banner is printed, 30 times over."""
        import contextlib
        import io
        real_start, real_serve, real_umask = job.IntroJob.start, h.HubServer.serve_forever, os.umask(0o077)
        os.umask(real_umask)
        d = tempfile.mkdtemp()
        db, key = os.path.join(d, "data", "hub.db"), os.path.join(d, "hub.key")
        with contextlib.redirect_stdout(io.StringIO()):
            h.main(["key-init", "--key-file", key])
        done, errors = threading.Event(), []
        def hammering_start(self_job):
            def loop():
                i = 0
                while not done.is_set():
                    i += 1
                    try:
                        self_job.hub.set_meta("hammer", i)
                        self_job.hub.meta("name")
                        self_job.hub.merge([{"k": "p/x/resume/m.%d" % (i % 20), "v": "{}", "t": i, "o": "tv"}])
                    except Exception as e:
                        errors.append(repr(e))
            for _ in range(2):
                threading.Thread(target=loop, daemon=True).start()
        def serve_once(srv):
            done.set()
            srv.shutdown()
        job.IntroJob.start, h.HubServer.serve_forever = hammering_start, serve_once
        try:
            for _ in range(30):
                done.clear()
                out = io.StringIO()
                with contextlib.redirect_stdout(out):
                    h.main(["serve", "--db", db, "--key-file", key, "--bind", "127.0.0.1", "--port", "0",
                            "--name", "Den hub", "--intro-job"])
                self.assertIn("Cats Eye hub 'Den hub'", out.getvalue())
                self.assertIn("intro job on", out.getvalue())
        finally:
            job.IntroJob.start, h.HubServer.serve_forever = real_start, real_serve
            done.set()
            os.umask(real_umask)
        self.assertEqual([], errors[:5])


class JobTest(unittest.TestCase):
    def setUp(self):
        self.c = Clock()
        self.hub = new_hub(self.c)
        self.admin, _ = pair(self.hub, "Mac", purpose="admin")
        self.tv, _ = pair(self.hub, "Living room")
        self.admin.add_login({"label": "KTV one", "server": "http://ktv.example:80", "username": "acct1", "password": PW})
        self.d = tempfile.mkdtemp()
        self.ff = os.path.join(self.d, "ffmpeg")
        with open(self.ff, "w") as f:
            f.write(FAKE_FFMPEG)
        os.chmod(self.ff, 0o755)
        os.environ["FAKE_LOG"] = os.path.join(self.d, "log")
        os.environ.pop("FAKE_SLEEP", None)
        os.environ.pop("FAKE_RC", None)
        self.calls, self.maxc, self.active, self.fail_series = [], 2, 0, False
        self.job = job.IntroJob(self.hub, ffmpeg=self.ff, fpcalc="/bin/true", fetch_api=self.api, seconds=5, memory_max=lambda: None)
        # A Continue Watching episode written by the pool's login (the quiet period then passes).
        self.prov = job.account_key("http://ktv.example:80", "acct1")
        self.hub.merge([{"k": k, "v": v, "t": self.c.t - 1000, "o": "tv"} for k, v, _ in [resume("p1", "s.tmdb.95480.s02e05", 0, prov=self.prov)]])
        self.c.t += job.QUIET_MS + 1

    def tearDown(self):
        os.environ.pop("FAKE_SLEEP", None)
        os.environ.pop("FAKE_RC", None)

    def api(self, login, params):
        self.calls.append(params.get("action", "user_info"))
        if "action" not in params:
            return {"user_info": {"max_connections": str(self.maxc), "active_cons": str(self.active)}}
        if self.fail_series and params["action"] == "get_series":
            raise OSError("provider down")
        if params["action"] == "get_series":
            return [{"series_id": 7, "name": "Slow Horses", "tmdb": "95480"}]
        return {"episodes": {"2": [{"episode_num": n, "id": 700 + n, "container_extension": "mkv"} for n in range(1, 7)]}}

    def runs(self):
        p = os.environ["FAKE_LOG"]
        if not os.path.exists(p):
            return 0
        with open(p) as f:
            return len(f.read().split())

    def test_the_database_is_safe_from_every_thread_while_the_job_runs(self):  # live bug 1.30.0
        """On the real hub, `serve --intro-job` printed "Cats Eye hub 'None'" and the mDNS thread died with
        sqlite3.InterfaceError: two threads used the one connection at once. Every use is serialized now, whether or
        not the caller holds the hub lock: here plain readers and writers hammer it with no lock while the job runs."""
        name, stop, errors, wrong = self.hub.name, threading.Event(), [], []
        def guard(fn):
            def loop():
                i = 0
                while not stop.is_set():
                    i += 1
                    try:
                        fn(i)
                    except Exception as e:
                        errors.append(repr(e))
            return threading.Thread(target=loop)
        def read_name(i):
            if self.hub.name != name:
                wrong.append(i)
        def mdns_like(i):
            if (self.hub.meta("name"), self.hub.meta("replaces"), self.hub.hub_id)[0] != name:
                wrong.append(i)
        def writer(i):
            self.hub.set_meta("hammer", i)
            self.hub.merge([{"k": "p/x/resume/m.%d" % (i % 50), "v": "{}", "t": i, "o": "tv"}])
        def records(i):
            self.hub.job_records("p/"); self.hub.all_records(); self.hub.job_intro_keys()
        def job_loop(i):
            self.job.once(); self.hub.job_end(); self.c.t += job.QUIET_MS + 1
        self.job.seconds = 1
        threads = [guard(f) for f in (read_name, read_name, mdns_like, writer, writer, records, job_loop)]
        for t in threads:
            t.start()
        time.sleep(2.5)
        stop.set()
        for t in threads:
            t.join(10)
        self.assertEqual([], errors[:5])
        self.assertEqual([], wrong[:5])
        self.assertEqual("ok", self.hub.db.execute("PRAGMA integrity_check").fetchone()[0])

    def test_off_by_default(self):
        hub = new_hub(Clock())
        self.assertIsNone(hub.job)
        self.assertIsNone(hub.job_begin(0))
        self.assertEqual({"on": False}, hub.admin_status()["intro_job"])

    def test_never_starts_while_a_tv_holds_or_recently_held_a_lease(self):
        st, l = self.tv.call("POST", "/v1/lease", {"purpose": "play"})
        self.assertEqual(200, st)
        self.assertIsNone(self.hub.job_begin(job.QUIET_MS))
        self.assertFalse(self.job.once())
        self.tv.call("POST", "/v1/lease/release", {"lease_id": l["lease_id"]})
        self.assertIsNone(self.hub.job_begin(job.QUIET_MS))        # just stopped: the next episode may be coming
        self.c.t += job.QUIET_MS - 1
        self.assertIsNone(self.hub.job_begin(job.QUIET_MS))
        self.c.t += 2
        self.assertIsNotNone(self.hub.job_begin(job.QUIET_MS))
        self.assertEqual(0, self.runs())

    def test_a_tv_lease_kills_the_download_first_and_the_job_never_takes_the_login_back(self):
        os.environ["FAKE_SLEEP"] = "30"
        done = []
        t = threading.Thread(target=lambda: done.append(self.job.once()))
        t.start()
        for _ in range(200):  # wait until the fake ffmpeg is running with the login
            if self.job.proc is not None and self.runs() >= 1:
                break
            time.sleep(0.02)
        proc = self.job.proc
        self.assertIsNotNone(proc)
        self.assertIsNotNone(self.hub.job_login)
        t0 = time.monotonic()
        st, l = self.tv.call("POST", "/v1/lease", {"purpose": "play"})
        self.assertEqual(200, st)                                    # answered at once, not 202/409
        self.assertLess(time.monotonic() - t0, 2.0)
        self.assertIsNotNone(proc.poll(), "the job's download must be dead before the TV is answered")
        self.assertIsNone(self.hub.job_login)
        t.join(5)
        self.assertEqual([True], done)
        self.assertEqual("gave way to a TV", self.job.last["result"])
        self.assertEqual({}, self.job.tried())                       # not marked: it tries again later
        self.assertIsNone(self.hub.job_begin(job.QUIET_MS))          # the TV holds a lease now
        n = self.runs()
        self.assertFalse(self.job.once())
        self.assertEqual(n, self.runs())                             # nothing new started while the TV streams
        # Its lease answer carries the login as always, plus settle_ms: the killed connection may still count briefly.
        self.assertIn("login_enc", l)
        self.assertEqual(8000, l["settle_ms"])
        self.tv.call("POST", "/v1/lease/release", {"lease_id": l["lease_id"]})
        self.c.t += 8000
        self.assertNotIn("settle_ms", self.tv.call("POST", "/v1/lease", {"purpose": "play"})[1])

    def test_job_begin_checks_live_leases_and_handovers_not_only_the_quiet_window(self):
        st, l = self.tv.call("POST", "/v1/lease", {"purpose": "play"})
        self.hub.tv_stream_at = 0                                    # quiet window alone would allow it
        self.assertIsNone(self.hub.job_begin(job.QUIET_MS))          # a live lease
        self.tv.call("POST", "/v1/lease/release", {"lease_id": l["lease_id"]})
        self.hub.tv_stream_at = 0
        self.hub.revoked["x"] = {"device_id": "d", "device_name": "Garage", "login_id": self.hub.logins()[0]["id"], "by": "Living room",
                                 "at": self.c.t, "told": None, "released": False, "until": self.c.t + 30_000}
        self.assertIsNone(self.hub.job_begin(job.QUIET_MS))          # a revoked holder that hasn't let go
        self.hub.revoked["x"]["released"] = True
        self.assertIsNotNone(self.hub.job_begin(job.QUIET_MS))

    def test_the_quiet_window_covers_a_hub_restart(self):
        c = Clock()
        hub = new_hub(c)
        pair(hub, "Mac", purpose="admin")[0].add_login({"label": "L", "server": "http://p.example:80", "username": "u", "password": PW})
        job.IntroJob(hub, ffmpeg=self.ff, fpcalc="/bin/true", fetch_api=self.api, memory_max=lambda: None)
        self.assertIsNone(hub.job_begin(job.QUIET_MS))               # just started: a TV may have been mid-episode
        c.t += job.QUIET_MS
        self.assertIsNotNone(hub.job_begin(job.QUIET_MS))

    def test_stop_now_reports_a_child_that_will_not_die(self):
        class Stuck:
            killed = False
            def poll(self): return None
            def kill(self): Stuck.killed = True
            def wait(self, timeout=None): raise job.subprocess.TimeoutExpired("ffmpeg", timeout)
        self.job.proc = Stuck()
        self.assertFalse(self.job.stop_now(timeout=0.01))
        self.assertTrue(Stuck.killed and self.job.stopped.is_set())
        self.job.proc = None
        self.assertTrue(self.job.stop_now())

    def test_a_download_that_wont_die_never_wedges_the_hub_or_goes_to_a_tv(self):  # review 1.30 #2
        class Stuck:
            alive = True
            def poll(self): return None if Stuck.alive else -9
            def kill(self): pass
            def wait(self, timeout=None):
                time.sleep(timeout or 0); raise job.subprocess.TimeoutExpired("ffmpeg", timeout)
        login = self.hub.job_begin(job.QUIET_MS)
        self.job.proc = Stuck()
        t0 = time.monotonic()
        st, out = self.tv.call("POST", "/v1/lease", {"purpose": "play"})
        self.assertLess(time.monotonic() - t0, 1.5)                  # the hub lock is held at most JOB_KILL_WAIT_S
        self.assertEqual(409, st)                                    # the only login still has the job's connection
        self.assertIsNone(self.hub.job_login)
        self.assertEqual(login["id"], self.hub.job_held())
        self.job.proc = None
        self.c.t += job.QUIET_MS + 1
        self.assertIsNone(self.hub.job_begin(job.QUIET_MS))          # nor does the job take it back meanwhile
        self.admin.add_login({"label": "KTV two", "server": "http://ktv.example:80", "username": "acct2", "password": PW})
        st, out = self.tv.call("POST", "/v1/lease", {"purpose": "play"})
        self.assertEqual(200, st)
        self.assertNotEqual(login["id"], out["login_id"])           # a second login is fine
        self.tv.call("POST", "/v1/lease/release", {"lease_id": out["lease_id"]})
        Stuck.alive = False                                          # it finally exits: the login is free again
        self.assertIsNone(self.hub.job_held())
        st, out = self.tv.call("POST", "/v1/lease", {"purpose": "play", "login_id": login["id"]})
        self.assertEqual(200, st)

    def test_run_backs_off_after_failures_and_resets(self):
        sleeps, results = [], iter([RuntimeError(), RuntimeError(), False, RuntimeError()])
        class Done(Exception):
            pass
        def fake_once():
            r = next(results)
            if isinstance(r, Exception):
                raise r
            return r
        def fake_sleep(n):
            sleeps.append(n)
            if len(sleeps) > 4:
                raise Done()
        self.job.once, self.job.sleep = fake_once, fake_sleep
        with self.assertRaises(Done):
            self.job.run()
        self.assertEqual([60, 120, 240, 60, 120], sleeps)

    def test_one_connection_logins_run_by_default(self):  # drain measured live 2026-12-12: freed in 0.5 s
        self.maxc = 1
        self.assertTrue(self.job.once())
        self.assertGreater(self.runs(), 0)

    def test_one_connection_logins_are_skipped_when_allow_single_is_off(self):
        self.maxc = 1
        self.job.allow_single = False
        self.assertTrue(self.job.once())
        self.assertEqual(0, self.runs())
        self.assertEqual(["user_info"], self.calls)
        self.assertIn("s.tmdb.95480|2", self.job.tried())            # not asked again for a week
        self.assertEqual("skipped a one-connection login", self.job.last["result"])

    def test_a_login_with_an_unreadable_limit_is_skipped(self):
        self.maxc = 0
        self.assertTrue(self.job.once())
        self.assertEqual(0, self.runs())
        self.assertEqual("skipped a login with an unreadable limit", self.job.last["result"])

    def test_a_login_busy_outside_cats_eye_is_left_alone(self):
        self.active = 1
        self.assertTrue(self.job.once())
        self.assertEqual(0, self.runs())
        self.assertEqual({}, self.job.tried())

    def test_an_undone_intro_is_never_matched_again(self):  # review 1.30 #5
        k = "intro/s.tmdb.95480.s02e05"
        self.hub.job_put_intros({"s.tmdb.95480.s02e05": (1000, 40_000)})
        self.hub.merge([{"k": k, "v": None, "t": self.c.t + 5, "o": "tv"}])  # a viewer's quick rewind: the TV deletes it
        self.assertIsNone(self.job.next_target())                    # the tombstone counts: not rescanned
        self.assertEqual(0, self.hub.job_put_intros({"s.tmdb.95480.s02e05": (2000, 41_000)}))  # never resurrected
        with self.hub.lock:                                          # 30 days on, the tombstone is cleaned up
            self.hub.db.execute("DELETE FROM records WHERE k=?", (k,)); self.hub.db.commit()
        self.assertIsNone(self.job.next_target())                    # still remembered as rejected
        self.assertEqual(0, self.hub.job_put_intros({"s.tmdb.95480.s02e05": (2000, 41_000)}))
        self.assertEqual(1, self.hub.job_put_intros({"s.tmdb.95480.s02e06": (2000, 41_000)}))

    def test_episode_five_is_matched_after_one_to_three_were(self):  # review 1.30 #5
        self.hub.job_put_intros({"s.tmdb.95480.s02e0%d" % n: (1000, 40_000) for n in (1, 2, 3)})
        target, _ = self.job.next_target()
        self.assertEqual((2, 5), (target["season"], target["episode"]))
        fps = iter([noise(300, 1), noise(300, 2), noise(300, 3)])  # nothing shared: no match this time
        orig = ci.fingerprint
        ci.fingerprint = lambda path, seconds, fpcalc=None: next(fps)
        try:
            self.assertTrue(self.job.once())
        finally:
            ci.fingerprint = orig
        self.assertIn("s.tmdb.95480|2", self.job.tried())

    def test_a_scan_that_misses_the_watched_episode_marks_only_that_episode(self):
        theme = noise(int(40 / ci.POINT_SECONDS), 1)
        fps = iter([noise(200, 2) + theme + noise(300, 3), noise(800, 4), noise(100, 6) + theme + noise(300, 7)])  # 4 and 6 share
        orig = ci.fingerprint
        ci.fingerprint = lambda path, seconds, fpcalc=None: next(fps)
        try:
            self.assertTrue(self.job.once())
        finally:
            ci.fingerprint = orig
        self.assertEqual(["s.tmdb.95480|2|5"], list(self.job.tried()))  # not the season: episodes 7+ still count
        self.assertIsNone(self.job.next_target())

    def test_tried_survives_a_damaged_meta_value(self):  # review 1.30 #11
        for bad in ("[]", "null", "3", "{oops"):
            self.hub.set_meta("intro_tried", bad)
            self.assertEqual({}, self.job.tried())
            self.job.mark_tried({"show": "s.tmdb.1", "season": 1})
            self.assertIn("s.tmdb.1|1", self.job.tried())

    def test_admin_status_reads_the_daily_caps_under_the_jobs_lock(self):  # review 1.30 #10
        done = []
        with self.job.plock:
            t = threading.Thread(target=lambda: done.append(self.job.state()))
            t.start()
            t.join(0.3)
            self.assertEqual([], done)                               # waits for the job's appends to finish
        t.join(2)
        self.assertEqual(1, len(done))
        with self.job.plock:
            t = threading.Thread(target=lambda: done.append(self.job.call_api({}, {})))
            t.start()
            t.join(0.3)
            self.assertEqual(1, len(done))
        t.join(2)
        self.assertEqual(2, len(done))

    def test_a_failed_or_stopped_download_leaves_no_audio_behind(self):  # review 1.30 #9
        login = self.hub.job_begin(job.QUIET_MS)
        work = tempfile.mkdtemp()
        os.environ["FAKE_RC"] = "1"                                  # wrote part of a.wav, then failed
        self.assertEqual([], self.job.fingerprint(login, "701", "mkv", work))
        self.assertEqual([], os.listdir(work))
        os.environ.pop("FAKE_RC")
        real_popen = job.subprocess.Popen
        def stop_after(cmd, **kw):                                   # a TV asks while the download runs
            p = real_popen(cmd, **kw); p.wait(); self.job.stopped.set(); return p
        job.subprocess.Popen = stop_after
        try:
            with self.assertRaises(job.Stopped):
                self.job.fingerprint(login, "701", "mkv", work)
        finally:
            job.subprocess.Popen = real_popen
            self.hub.job_end()
        self.assertEqual([], os.listdir(work))

    def test_a_season_from_a_login_outside_the_pool_is_skipped(self):
        self.hub.merge([{"k": k, "v": v, "t": self.c.t, "o": "tv"} for k, v, _ in [resume("p1", "s.tmdb.1.s01e01", 0, prov="0000000000000000")]])
        target, lid = self.job.next_target()
        self.assertEqual("s.tmdb.95480", target["show"])            # the newer foreign season is passed over
        self.hub.merge([{"k": "p/p1/resume/s.tmdb.95480.s02e05", "v": None, "t": self.c.t + 1, "o": "tv"}])
        self.assertIsNone(self.job.next_target())

    def test_a_failed_series_list_waits_an_hour_without_counting_as_failures(self):  # review 1.30 #6
        self.fail_series = True
        with self.assertRaises(OSError):
            self.job.once()
        self.assertEqual(1, self.calls.count("get_series"))
        n = len(self.calls)
        for _ in range(5):                                           # within the hour: no call at all, no failure
            self.assertFalse(self.job.once())
        self.assertEqual(n, len(self.calls))
        self.assertEqual("series list unavailable", self.job.last["result"])
        self.assertEqual({"s.tmdb.95480|2": 1}, self.job.failures)   # only the real failure counts
        self.assertEqual({}, self.job.tried())                       # the season isn't set aside for a week
        self.assertIsNone(self.hub.job_login)
        sleeps, results = [], []
        class Done(Exception):
            pass
        def fake_sleep(n):
            sleeps.append(n)
            if len(sleeps) > 3:
                raise Done()
        self.job.sleep = fake_sleep
        with self.assertRaises(Done):
            self.job.run()                                           # and run() doesn't back off for it
        self.assertEqual([60, 60, 60, 60], sleeps)
        self.c.t += job.SERIES_FAILED_MS
        self.fail_series = False
        self.assertTrue(self.job.once())                             # an hour later it is asked again
        self.assertEqual(2, self.calls.count("get_series"))

    def test_failures_in_a_row_set_the_season_aside(self):
        self.fail_series = True
        for _ in range(job.MAX_FAILURES):
            with self.assertRaises(OSError):
                self.job.once()
            self.c.t += job.SERIES_FAILED_MS
        self.assertIn("s.tmdb.95480|2", self.job.tried())            # three real failures: a week off

    def test_the_series_list_is_matched_as_it_streams_never_kept(self):  # review 1.30 #4
        big = [{"series_id": i, "name": "Show %d" % i, "tmdb": str(100000 + i)} for i in range(20000)]
        big.insert(15000, {"series_id": 7, "name": "Slow Horses", "tmdb": "95480"})
        orig = self.api
        self.api = lambda login, params: iter(big) if params.get("action") == "get_series" else orig(login, params)
        self.job.fetch_api = self.api
        login = self.hub.job_begin(job.QUIET_MS)
        target, _ = self.job.next_target()
        self.assertEqual("7", self.job.series_id(login, target))
        self.hub.job_end()
        def sizes(o, seen=None):
            seen = seen or set()
            if id(o) in seen:
                return 0
            seen.add(id(o))
            if isinstance(o, dict):
                return max([len(o)] + [sizes(v, seen) for v in o.values()])
            if isinstance(o, (list, tuple, set)):
                return max([len(o)] + [sizes(v, seen) for v in o])
            return 0
        held = {k: v for k, v in vars(self.job).items() if k not in ("hub", "_target", "_args", "_kwargs")}
        self.assertLess(sizes(held), 1000)                           # nothing list-shaped of the provider's size
        named = [{"series_id": i, "name": "Slow Horses"} for i in range(1, 500)]  # a title alone: kept rows are capped
        self.job.fetch_api = lambda login, params: iter(named)
        self.assertIsNone(self.job.series_id(dict(login), {"show": "s.t.slowhorses.", "title": "Slow Horses", "year": None}))


    def test_api_calls_have_a_daily_cap(self):
        self.job.calls = [self.c.t] * (job.DAILY_API_CALLS - 2)
        self.assertFalse(self.job.once())
        self.assertEqual([], self.calls)
        self.job.calls = [self.c.t - 86_400_001] * job.DAILY_API_CALLS
        self.assertTrue(self.job.once())

    def test_refuses_to_start_under_a_low_memory_limit(self):
        self.job.memory_max = lambda: 96 * 1024 * 1024
        self.assertFalse(self.job.once())
        self.assertEqual([], self.calls)
        self.assertIsNone(self.hub.job_login)
        self.assertIn("memory", self.job.last["result"])
        self.job.memory_max = lambda: 256 * 1024 * 1024
        self.assertTrue(self.job.once())

    def test_quiet_is_checked_before_records_are_read(self):
        self.tv.call("POST", "/v1/lease", {"purpose": "play"})
        self.job.next_target = lambda: self.fail("read the records while a TV streamed")
        self.assertFalse(self.job.once())

    def test_a_lease_request_between_begin_and_download_stops_it_before_it_starts(self):
        login = self.hub.job_begin(job.QUIET_MS)
        self.assertIsNotNone(login)
        self.assertEqual(200, self.tv.call("POST", "/v1/lease", {"purpose": "play"})[0])
        with self.assertRaises(job.Stopped):
            self.job.fingerprint(login, "701", "mkv", tempfile.mkdtemp())
        self.assertEqual(0, self.runs())

    def test_matches_a_season_and_the_records_sync_to_tvs(self):
        theme = noise(int(40 / ci.POINT_SECONDS), 1)
        fps = iter([noise(200, 2) + theme + noise(300, 3), noise(400, 4) + theme + noise(100, 5), noise(100, 6) + theme + noise(300, 7)])
        orig = ci.fingerprint
        ci.fingerprint = lambda path, seconds, fpcalc=None: next(fps)
        try:
            self.assertTrue(self.job.once())
        finally:
            ci.fingerprint = orig
        self.assertEqual(3, self.runs())
        self.assertEqual(["user_info", "get_series", "get_series_info"], self.calls)
        self.assertIsNone(self.hub.job_login)
        st, out = self.tv.call("POST", "/v1/sync", {"cursor": 0, "changes": []})
        intros = {r["k"]: json.loads(r["v"]) for r in out["changes"] if r["k"].startswith("intro/")}
        self.assertEqual({"intro/s.tmdb.95480.s02e04", "intro/s.tmdb.95480.s02e05", "intro/s.tmdb.95480.s02e06"}, set(intros))
        e4 = intros["intro/s.tmdb.95480.s02e04"]
        self.assertAlmostEqual(200 * ci.POINT_SECONDS * 1000, e4["start"], delta=600)
        self.assertAlmostEqual(40_000, e4["end"] - e4["start"], delta=1500)
        self.assertEqual("match", e4["src"])
        self.assertEqual({}, self.job.tried())                       # matched: its records say so, per episode
        self.assertFalse(self.job.once())                             # episode done: no more work
        self.assertNotIn(PW, json.dumps(self.hub.admin_status()))

    def test_the_list_file_asks_ffmpeg_to_check_certificates(self):  # second review: ffmpeg < 8 doesn't by default
        seen = {}
        real_popen = job.subprocess.Popen
        def spy(cmd, **kw):
            with open(cmd[cmd.index("-i") + 1]) as f:
                seen["list"] = f.read().splitlines()
            return real_popen(cmd, **kw)
        job.subprocess.Popen = spy
        self.job.ca_file = "/etc/ssl/certs/ca-certificates.crt"
        try:
            login = self.hub.job_begin(job.QUIET_MS)
            self.job.fingerprint(login, "701", "mkv", tempfile.mkdtemp())
        finally:
            job.subprocess.Popen = real_popen
            self.hub.job_end()
        self.assertTrue(seen["list"][0].startswith("file 'http://ktv.example:80/series/"))
        self.assertEqual(["option tls_verify 1", "option ca_file '/etc/ssl/certs/ca-certificates.crt'"], seen["list"][1:])

    def test_the_series_list_stops_at_a_tmdb_match(self):  # second review nit
        read, closed = [], []
        def rows():
            try:
                for i in range(1000):
                    read.append(i)
                    yield {"series_id": 7, "name": "Slow Horses", "tmdb": "95480"} if i == 10 else {"series_id": i, "name": "x%d" % i}
            finally:
                closed.append(True)
        self.job.fetch_api = lambda login, params: rows()
        login = self.hub.job_begin(job.QUIET_MS)
        target, _ = self.job.next_target()
        self.assertEqual("7", self.job.series_id(login, target))
        self.hub.job_end()
        self.assertEqual(11, len(read))
        self.assertEqual([True], closed)

    def test_list_file_is_private_and_removed(self):
        seen = {}
        real_popen = job.subprocess.Popen

        def spy(cmd, **kw):
            lst = cmd[cmd.index("-i") + 1]
            seen["mode"] = stat.S_IMODE(os.stat(lst).st_mode)
            with open(lst) as f:
                seen["has_pw"] = PW.replace("!", "%21") in f.read()
            seen["argv_pw"] = any(PW in a or PW.replace("!", "%21") in a for a in cmd)
            return real_popen(cmd, **kw)
        job.subprocess.Popen = spy
        try:
            login = self.hub.job_begin(job.QUIET_MS)
            work = tempfile.mkdtemp()
            self.job.fingerprint(login, "701", "mkv", work)
        finally:
            job.subprocess.Popen = real_popen
            self.hub.job_end()
        self.assertEqual(0o600, seen["mode"])
        self.assertTrue(seen["has_pw"])
        self.assertFalse(seen["argv_pw"])
        self.assertEqual([], os.listdir(work))


@unittest.skipUnless(shutil.which("ffmpeg") and shutil.which("fpcalc"), "needs ffmpeg and fpcalc")
class RealFetchTest(unittest.TestCase):
    """The real download path: ffmpeg reads an Xtream-style episode URL (from the private list file) over HTTP from a
    local server, keeps 10 minutes of audio at most, and fpcalc fingerprints it; two episodes share a theme."""

    def test_three_generated_episodes_over_http(self):
        import functools
        import http.server
        from test_catseye_intros import RealAudioTest
        d = tempfile.mkdtemp()
        mk = RealAudioTest._clip
        series = os.path.join(d, "series", "acct1", "pw", )
        os.makedirs(series)
        for sid, parts in (("701", [("other", 30, 11), ("theme", 40), ("other", 60, 12)]),
                           ("702", [("other", 75, 21), ("theme", 40), ("other", 40, 22)])):
            wav = mk(None, d, "e" + sid, *parts)
            subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", wav, "-c:a", "libopus", "-f", "matroska",
                            os.path.join(series, sid + ".mkv")], check=True)
        handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=d)
        handler.log_message = lambda *a: None
        srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        try:
            hub = new_hub(Clock())
            j = job.IntroJob(hub, seconds=120)
            login = {"id": "x", "server": "http://127.0.0.1:%d" % srv.server_address[1], "username": "acct1", "password": "pw"}
            work = tempfile.mkdtemp()
            fps = {n: j.fingerprint(login, sid, "mkv", work) for n, sid in ((1, "701"), (2, "702"))}
            self.assertEqual([], os.listdir(work))
        finally:
            srv.shutdown(); srv.server_close()
        self.assertTrue(all(fps.values()))
        got = ci.intros_for(fps)
        self.assertAlmostEqual(got[1][1], 70, delta=1.5)
        self.assertAlmostEqual(got[2][1], 115, delta=1.5)

    def test_an_https_episode_is_refused_without_a_trusted_certificate(self):
        """Second review: the episode URL holds the password, so ffmpeg must check the provider's certificate. Debian's
        ffmpeg 7.1 doesn't by default (8.0+ does), and options on ffmpeg's command line don't reach the file the concat
        demuxer opens; the per-file options in the list do. Proved both ways here: a self-signed server is refused with
        the system CA bundle (no request reaches it), and accepted when ca_file names its own certificate (so the
        option really reaches the https open; this Mac's ffmpeg 9 would refuse it otherwise)."""
        import functools
        import http.server
        import ssl
        d = tempfile.mkdtemp()
        key, cert = os.path.join(d, "k.pem"), os.path.join(d, "c.pem")
        subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", key, "-out", cert, "-days", "1",
                        "-subj", "/CN=127.0.0.1", "-addext", "subjectAltName=IP:127.0.0.1"], check=True, capture_output=True)
        series = os.path.join(d, "series", "acct1", "pw")
        os.makedirs(series)
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "sine=f=440:d=20", "-c:a", "libopus",
                        os.path.join(series, "701.mkv")], check=True)
        got = []
        handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=d)
        handler.log_message = lambda self, *a: got.append(self.path)
        srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(cert, key)
        srv.socket = ctx.wrap_socket(srv.socket, server_side=True)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        try:
            hub = new_hub(Clock())
            login = {"id": "x", "server": "https://127.0.0.1:%d" % srv.server_address[1], "username": "acct1", "password": "pw"}
            work = tempfile.mkdtemp()
            refused = job.IntroJob(hub, seconds=20).fingerprint(login, "701", "mkv", work)
            self.assertEqual([], refused)
            self.assertEqual([], got)                                # the password-bearing path was never sent
            trusted = job.IntroJob(hub, seconds=20, ca_file=cert).fingerprint(login, "701", "mkv", work)
            self.assertTrue(trusted)
            self.assertEqual([], os.listdir(work))
        finally:
            srv.shutdown(); srv.server_close()


if __name__ == "__main__":
    unittest.main()
