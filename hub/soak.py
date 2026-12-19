#!/usr/bin/env python3
"""
Hub soak: runs a real hub (a subprocess, temp folder, loopback only) under household load, then abuse, and
fails on the thresholds from the 1.8 review. Nothing leaves this machine.

    python3 soak.py --minutes 10 [--speed 6]

Load (at --speed 1, real household rates; --speed N runs N times as fast): 4 TVs syncing every 60 s, one of them
playing (a resume point every 10 s and a lease heartbeat every 2 s, the 1.17 playing beat), a status report every 2 minutes, the admin
asking for status every minute and a problem report every 30 minutes.
Fails if, after a one-minute warm-up: RSS grows more than 5 MB, the hub runs more than 12 threads, p99 sync is
over 200 ms, the database plus WAL keeps growing on updates only, or anything answers 5xx.
Abuse phase: 300 idle sockets, a negative Content-Length, 20 concurrent 4 MB bodies. The hub must stay under
96 MB and /v1/hello must answer within 1 s throughout.
Fantasy (1.33, on unless --no-feeds): a catseye-feeds fetcher runs in this process against the scrubbed fixtures
(hub/fixtures/fantasy, with a planted cookie, SWID and member names), rewriting its snapshots every few seconds, with a
forced ESPN auth outage in the middle. Every TV is on the Fantasy allowlist and polls /v1/feeds/fantasy every 30 s.
Fails if an answer lacks the league, isn't flagged during the outage, or carries a planted value.
Multiview (1.35): a second TV holds two tiles (two leases, `live` and `multiview`, each on the 2 s beat with its tile
role), closes and reopens its second tile every 30 s, and asks for a third lease each time. Fails if a tile loses its
lease, a reopen is refused, or the third ask isn't `device_limit`.
Setup security (1.38): a TV pairs with `code --setup` and makes the household PIN once; a second create_pin, and one
from an ordinary TV, are refused. Then, under the load above, the setup TV asks for a TV code behind the PIN every
30 s (encrypted answer, never a plain code), a wrong PIN goes in every 10 minutes (never reaching the lock), and a TV
switched to the 1.40 helper role (in the database: it isn't mintable yet) tries the routes a helper must never reach
every 20 s. Fails if a TV code is refused or comes plain, a wrong PIN is accepted, a helper call answers anything but
`403 helper_not_allowed` (its allowed `GET /v1/prove` must answer 200), or the PIN locks.
"""
import argparse
import json
import os
import random
import socket
import statistics
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import catseye_hub as h  # noqa: E402
import catseye_feeds as cf  # noqa: E402

FIX = os.path.join(HERE, "fixtures", "fantasy")
PLANTED = ("AEBsoakPlantedS2cookie%2Bnot%2Freal0123456789", "{99999999-8888-7777-6666-555555555555}", "SoakPlantedMember")


def fixture_fetch(state):
    """ESPN, answered from the fixtures with private fields planted back in. state["auth"] True means 401s."""
    def fetch(url, headers, cap=cf.BODY_CAP, deadline=cf.DEADLINE):
        assert cf.allowed(url) and cf.headers_ok(url, headers), "the soak's fetcher went off the allowlist"
        if state["auth"] and "proTeamSchedules_wl" not in url:
            return 401, b""
        name = next(n for k, n in (("mStatus", "status"), ("mSettings", "settings"), ("mTeam", "team_standings"), ("mBoxscore", "boxscore_live"),
                                   ("mRoster", "roster"), ("proTeamSchedules_wl", "proteam_week")) if "view=" + k in url)
        with open(os.path.join(FIX, name + ".json")) as f:
            obj = json.load(f)
        obj["members"] = [{"id": PLANTED[1], "firstName": PLANTED[2], "lastName": PLANTED[2]}]
        for t in obj.get("teams") or []:
            t.update(owners=[PLANTED[1]], logo="https://i.pinimg.com/soak.png")
        for m in obj.get("schedule") or []:
            m.get("home", {})["totalPointsLive"] = round(random.uniform(0, 150), 2)  # a changing score: a real rewrite
        state["calls"] += 1
        return 200, json.dumps(obj).encode()
    return fetch


def rss_kb(pid):
    out = subprocess.run(["ps", "-o", "rss=", "-p", str(pid)], capture_output=True, text=True).stdout.strip()
    return int(out or 0)


def threads(pid):
    if os.path.isdir("/proc/%d/task" % pid):
        return len(os.listdir("/proc/%d/task" % pid))
    out = subprocess.run(["ps", "-M", "-p", str(pid)], capture_output=True, text=True).stdout.strip().splitlines()
    return max(0, len(out) - 1)


def free_port():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    p = s.getsockname()[1]
    s.close()
    return p


class Soak:
    def __init__(self, minutes, speed, feeds=True):
        self.minutes, self.speed, self.with_feeds = minutes, speed, feeds
        self.dir = tempfile.mkdtemp(prefix="catseye-soak-")
        self.db, self.key = os.path.join(self.dir, "data", "hub.db"), os.path.join(self.dir, "hub.key")
        self.port = free_port()
        self.base = "http://127.0.0.1:%d" % self.port
        self.errors5xx = 0
        self.failures = []
        self.mv_cycles = 0
        self.sync_ms = []
        self.lock = threading.Lock()
        self.stop = threading.Event()
        self.calls = 0
        self.feeds_dir = os.path.join(self.dir, "feeds")
        self.fstate = {"auth": False, "calls": 0, "polls": 0, "leagues": 0, "flagged": 0}

    def log(self):
        self.log_path = os.path.join(self.dir, "hub.log")
        return open(self.log_path, "w")

    def hub_log(self):
        try:
            with open(self.log_path) as f:
                return f.read()
        except (OSError, AttributeError):
            return ""

    def hub_cmd(self, *args):
        return subprocess.run([sys.executable, os.path.join(HERE, "catseye_hub.py")] + list(args) + ["--db", self.db, "--key-file", self.key],
                              capture_output=True, text=True, check=True).stdout

    def code(self, *flags):
        out = self.hub_cmd("code", *flags)
        return "".join(ch for ch in out.split(":")[1].split("(")[0] if ch.isdigit())

    def start(self):
        h.init_key(self.key)
        self.hub_cmd("status")  # creates the database
        os.makedirs(os.path.join(self.feeds_dir, "want"))
        os.makedirs(os.path.join(self.feeds_dir, "out"))
        self.proc = subprocess.Popen([sys.executable, os.path.join(HERE, "catseye_hub.py"), "serve", "--db", self.db, "--key-file", self.key,
                                      "--port", str(self.port), "--bind", "127.0.0.1"],
                                     stdout=self.log(), stderr=subprocess.STDOUT, env=dict(os.environ, CATSEYE_FEEDS_STATE=self.feeds_dir))
        for _ in range(50):
            try:
                urllib.request.urlopen(self.base + "/v1/hello", timeout=1).read()
                return
            except OSError:
                time.sleep(0.1)
        raise SystemExit("hub didn't start")

    def pair(self, name, purpose="device"):
        for _ in range(3):
            code = self.code(*({"admin": ["--admin"], "setup": ["--setup"]}.get(purpose, [])))
            st, r, secret = h.pair_with_code(self.base, code, name, "%s-%08x" % (name.lower().replace(" ", ""), random.getrandbits(32)))
            if st != 429:
                break
            time.sleep(61)  # pairing allows 5 starts a minute from one address; the 1.38 phase pairs 7 devices
        assert st == 200, r
        self.box_pub = r["box_pub"]  # pinned at pairing; secrets are sealed to it
        return r["device_id"], h.device_key(secret)

    def call(self, dev, method, path, obj=None, timed=False):
        t = time.monotonic()
        st, out, nonce = h.signed_call(self.base, dev[0], dev[1], method, path, obj, timeout=10)
        ms = (time.monotonic() - t) * 1000
        with self.lock:
            self.calls += 1
            if st >= 500:
                self.errors5xx += 1
            if timed:
                self.sync_ms.append(ms)
        return st, out

    def every(self, seconds, fn):
        def run():
            next_at = time.monotonic() + random.random() * seconds / self.speed
            while not self.stop.is_set():
                wait = next_at - time.monotonic()
                if wait > 0 and self.stop.wait(wait):
                    return
                try:
                    fn()
                except Exception as e:  # a failed call is a finding, not a crash of the soak
                    with self.lock:
                        self.failures.append("%s: %s" % (fn.__name__, type(e).__name__))
                next_at += seconds / self.speed
        t = threading.Thread(target=run, daemon=True)
        t.start()
        return t

    def tv(self, dev, idx, playing):
        cursor = [0]
        clock = [int(time.time() * 1000)]

        def sync():
            changes = [{"k": "p/prof%d/movies/m.%d" % (idx, random.randrange(200)), "v": '{"t":1}', "t": int(time.time() * 1000), "o": dev[0]}] if random.random() < 0.2 else []
            st, out = self.call(dev, "POST", "/v1/sync", {"now": int(time.time() * 1000), "cursor": cursor[0], "changes": changes}, timed=True)
            if st == 200:
                cursor[0] = out["cursor"]
        sync.__name__ = "sync"
        self.every(60, sync)

        def status():
            self.call(dev, "POST", "/v1/status", {"screen": "Player" if playing else "Home", "title": "Soak %d" % idx, "version": "1.8.1"})
        status.__name__ = "status"
        self.every(120, status)
        if playing:
            st, lease = self.call(dev, "POST", "/v1/lease", {"purpose": "vod"})
            lid = lease.get("lease_id")

            def resume():
                clock[0] += 10_000
                self.call(dev, "POST", "/v1/sync", {"now": int(time.time() * 1000), "cursor": cursor[0], "changes": [
                    {"k": "p/prof%d/resume/m.soak" % idx, "v": json.dumps({"pos": clock[0]}), "t": int(time.time() * 1000), "o": dev[0]}]}, timed=True)
            resume.__name__ = "resume"
            self.every(10, resume)

            def heartbeat():
                st, _ = self.call(dev, "POST", "/v1/lease/heartbeat", {"lease_id": lid})
                if st != 200:
                    raise RuntimeError("lease lost")
            heartbeat.__name__ = "heartbeat"
            self.every(lease.get("beat") or 15, heartbeat)  # 1.17: every PLAY_BEAT (2 s) while playing

            def report():
                self.call(dev, "POST", "/v1/reports", {"app": "Cats Eye", "version": "1.8.1", "summary": "soak", "errors": []})
            report.__name__ = "report"
            self.every(1800, report)

    def multiview_tv(self, dev):
        """1.35: two tiles on one TV, a churning second tile and a third ask that must be refused."""
        tiles = {}

        def take(role):
            st, out = self.call(dev, "POST", "/v1/lease", {"purpose": role})
            if st != 200:
                raise RuntimeError("tile %s refused (%s)" % (role, st))
            tiles[role] = out["lease_id"]
        take("live")
        take("multiview")

        def beat():
            for role, lid in list(tiles.items()):
                st, _ = self.call(dev, "POST", "/v1/lease/heartbeat", {"lease_id": lid, "purpose": role})
                if st != 200:
                    raise RuntimeError("tile lease lost")
        beat.__name__ = "multiview_beat"
        self.every(2, beat)

        def churn():
            st, out = self.call(dev, "POST", "/v1/lease", {"purpose": "multiview"})
            if st != 409 or out.get("error") != "device_limit":
                raise RuntimeError("third lease not refused (%s)" % st)
            lid = tiles.pop("multiview")
            self.call(dev, "POST", "/v1/lease/release", {"lease_id": lid})
            with self.lock:
                self.mv_cycles += 1
            take("multiview")
        churn.__name__ = "multiview_churn"
        self.every(30, churn)

    def household(self, dev, inner):
        body = json.dumps(inner).encode()
        return self.call(dev, "POST", "/v1/streams/household",
                         lambda n: {"edit_enc": h.seal_to(self.box_pub, body, h.seal_aad("/v1/streams/household", n))})

    def setup_security(self, setup_tv, plain_tv, helper):
        """1.38: first PIN from the setup TV, then TV codes, wrong PINs and helper refusals under load."""
        pin = "%06d" % random.randrange(10 ** 6)  # made up per run, never printed
        st, out = self.household(plain_tv, {"op": "create_pin", "new_pin": pin})
        assert (st, out.get("error")) == (403, "pin_admin_only"), "ordinary TV create_pin: %s" % st
        st, out = self.household(setup_tv, {"op": "create_pin", "new_pin": pin})
        assert st == 200, "setup TV create_pin: %s %s" % (st, out.get("error"))
        st, out = self.household(setup_tv, {"op": "create_pin", "new_pin": pin})
        assert st == 403, "second create_pin: %s" % st
        self.sec = {"tv_codes": 0, "wrong_pins": 0, "helper_refusals": 0}

        def tv_code():
            st, out = self.household(setup_tv, {"op": "tv_code", "pin": pin})
            assert st == 200 and "code_enc" in out and "code" not in out, "tv_code %s" % st
            with self.lock:
                self.sec["tv_codes"] += 1

        def wrong_pin():
            st, out = self.household(setup_tv, {"op": "tv_code", "pin": "0" if pin != "0000" else "1111"})
            assert (st, out.get("error")) == (403, "wrong_pin"), "wrong PIN answered %s %s" % (st, out.get("error"))
            with self.lock:
                self.sec["wrong_pins"] += 1

        refused = [("POST", "/v1/lease", {"purpose": "play"}), ("GET", "/v1/keys", None), ("GET", "/v1/admin/secrets", None),
                   ("GET", "/v1/admin/export", None), ("POST", "/v1/logins/remove", {"id": "x"}), ("GET", "/v1/streams", None)]

        def helper_calls():
            st, _ = self.call(helper, "GET", "/v1/prove")
            assert st == 200, "helper prove %s" % st
            for method, path, obj in refused:
                st, out = self.call(helper, method, path, obj)
                assert (st, out.get("error")) == (403, "helper_not_allowed"), "helper %s %s answered %s" % (method, path, st)
            st, out = self.household(helper, {"op": "create_pin", "new_pin": pin})
            assert (st, out.get("error")) == (403, "helper_not_allowed"), "helper create_pin answered %s" % st
            with self.lock:
                self.sec["helper_refusals"] += len(refused) + 1
        wrong_pin()  # one now, so even a 2-minute run checks it
        # Wrong PINs every 10 real minutes whatever --speed is, so a fast run never reaches the 10-an-hour lock.
        for fn, every in ((tv_code, 30), (wrong_pin, 600 * self.speed), (helper_calls, 20)):
            self.every(every, fn)

    def fetcher(self):
        """A catseye-feeds fetcher on the fixtures, a pass every 5 s (at --speed 1), with an auth outage in the middle."""
        cfg = os.path.join(self.dir, "feeds-config")
        os.makedirs(cfg, mode=0o700)
        with open(os.path.join(cfg, "espn.json"), "w") as f:
            json.dump({"espn_s2": PLANTED[0], "swid": PLANTED[1], "league_id": 123456, "team_id": 12, "season": 2026}, f)
        os.chmod(os.path.join(cfg, "espn.json"), 0o600)
        feeds = cf.Feeds(cfg, self.feeds_dir, fetch=fixture_fetch(self.fstate))
        start = time.time()

        def run():
            feeds.fantasy_once()
            half = self.minutes * 60 / 2
            if half - 30 <= time.time() - start <= half + 30 and not self.fstate["auth"]:
                self.fstate["auth"] = True
            elif time.time() - start > half + 30 and self.fstate["auth"]:
                self.fstate["auth"] = False
                cfg_file = os.path.join(cfg, "espn.json")
                os.utime(cfg_file, ns=(time.time_ns(), time.time_ns()))  # a "fresh cookie": the fetcher tries again
            feeds.until["fantasy"] = 0
        run.__name__ = "fetcher"
        run()
        self.every(5, run)

    def fantasy_tv(self, dev):
        def poll():
            st, out, nonce = h.signed_call(self.base, dev[0], dev[1], "GET", "/v1/feeds/fantasy", None, timeout=10)
            with self.lock:
                self.calls += 1
                self.fstate["polls"] += 1
                if st >= 500:
                    self.errors5xx += 1
            if st != 200:
                raise RuntimeError("fantasy %d" % st)
            plain = h.hsc1_decrypt(h.payload_key(dev[1], nonce), out["data_enc"]).decode()
            if any(p in plain or p.strip("{}") in plain for p in PLANTED) or "pinimg" in plain:
                raise RuntimeError("a planted value reached a TV")
            lg = json.loads(plain).get("league")
            if lg is None:
                raise RuntimeError("no league")
            with self.lock:
                self.fstate["leagues"] += 1
                if lg["error"] == "auth" and lg["stale"]:
                    self.fstate["flagged"] += 1
        poll.__name__ = "fantasy_poll"
        self.every(30, poll)

    def db_bytes(self):
        return sum(os.path.getsize(self.db + s) for s in ("", "-wal") if os.path.exists(self.db + s))

    def hello_ms(self):
        t = time.monotonic()
        urllib.request.urlopen(self.base + "/v1/hello", timeout=5).read()
        return (time.monotonic() - t) * 1000

    def abuse(self):
        print("abuse: 300 idle sockets, a negative Content-Length, 20 concurrent 4 MB bodies, 40 x 16 MB to export, a request flood", flush=True)
        worst_hello, peak_rss = 0.0, 0
        idle = []
        for _ in range(300):
            try:
                idle.append(socket.create_connection(("127.0.0.1", self.port), timeout=2))
            except OSError:
                pass
        worst_hello = max(worst_hello, self.hello_ms())
        s = socket.create_connection(("127.0.0.1", self.port), timeout=5)
        s.sendall(b"POST /v1/pair HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: -1\r\nContent-Type: application/json\r\n\r\n")
        neg = s.recv(200)
        s.close()
        if b" 400 " not in neg:
            self.failures.append("negative Content-Length not refused")
        body = b"x" * (4 * 1024 * 1024)

        def big():
            try:
                c = socket.create_connection(("127.0.0.1", self.port), timeout=10)
                c.sendall(b"POST /v1/sync HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\nContent-Length: %d\r\n\r\n" % len(body))
                try:
                    c.sendall(body)
                except OSError:
                    pass  # refused early: that's the point
                c.close()
            except OSError:
                pass
        def export16():  # N-H2: unauthenticated 16 MB uploads to the export path
            try:
                c = socket.create_connection(("127.0.0.1", self.port), timeout=10)
                c.sendall(b"POST /v1/admin/export HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\nContent-Length: %d\r\n\r\n" % (16 << 20))
                try:
                    for _ in range(64):
                        c.sendall(b"x" * (256 << 10))
                except OSError:
                    pass
                c.close()
            except OSError:
                pass

        def flood():  # N-H2: many complete requests at once; the queue is bounded and answers 503 beyond it
            for _ in range(50):
                try:
                    c = socket.create_connection(("127.0.0.1", self.port), timeout=5)
                    c.sendall(b"GET /v1/hello HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                    c.close()
                except OSError:
                    pass
        ts = [threading.Thread(target=big) for _ in range(20)] + [threading.Thread(target=export16) for _ in range(40)] + \
             [threading.Thread(target=flood) for _ in range(10)]
        for t in ts:
            t.start()
        for _ in range(10):
            worst_hello = max(worst_hello, self.hello_ms())
            peak_rss = max(peak_rss, rss_kb(self.proc.pid))
            time.sleep(0.2)
        for t in ts:
            t.join()
        time.sleep(11)  # past the request deadline: idle sockets are closed by the hub
        worst_hello = max(worst_hello, self.hello_ms())
        peak_rss = max(peak_rss, rss_kb(self.proc.pid))
        for c in idle:
            c.close()
        return worst_hello, peak_rss

    def run(self):
        self.start()
        try:
            return self.run_started()
        finally:
            if self.proc.poll() is None:  # never leave a hub behind, even when setup fails
                self.proc.terminate()

    def run_started(self):
        tvs = [self.pair("TV %d" % i) for i in range(4)]
        admin = self.pair("Admin", "admin")
        login = json.dumps({"label": "Soak", "server": "http://provider.invalid", "username": "u", "password": "p"}).encode()
        st, _ = self.call(admin, "POST", "/v1/logins/add", lambda n: {"login_enc": h.seal_to(self.box_pub, login, h.seal_aad("/v1/logins/add", n))})
        assert st == 200, st
        for i in (2, 3):  # 1.35: two more logins, so one TV can hold two tiles beside the playing one
            more = json.dumps({"label": "Soak %d" % i, "server": "http://provider.invalid", "username": "u%d" % i, "password": "p"}).encode()
            st, _ = self.call(admin, "POST", "/v1/logins/add", lambda n, more=more: {"login_enc": h.seal_to(self.box_pub, more, h.seal_aad("/v1/logins/add", n))})
            assert st == 200, st
        # 1.38 setup security: the setup TV pairs last (a new code burns the others), and a helper made in the database.
        setup_tv = self.pair("Setup TV", "setup")
        helper = self.pair("Helper")
        import sqlite3
        with sqlite3.connect(self.db, timeout=10) as db:
            db.execute("UPDATE devices SET role='helper' WHERE id=?", (helper[0],))
        self.setup_security(setup_tv, tvs[2], helper)
        for i, d in enumerate(tvs):
            self.tv(d, i, playing=(i == 0))
        self.multiview_tv(tvs[1])
        if self.with_feeds:
            value = json.dumps({"name": "feeds", "value": {"fantasy": [d[0] for d in tvs]}}).encode()
            st, _ = self.call(admin, "POST", "/v1/admin/keys", lambda n: {"value_enc": h.seal_to(self.box_pub, value, h.seal_aad("/v1/admin/keys", n))})
            assert st == 200, st
            self.fetcher()
            for d in tvs:
                self.fantasy_tv(d)

        def admin_status():
            self.call(admin, "GET", "/v1/admin/status")
        admin_status.__name__ = "admin_status"
        self.every(60, admin_status)
        warm = min(60, self.minutes * 60 / 5)
        time.sleep(warm)
        rss0, db0 = rss_kb(self.proc.pid), self.db_bytes()
        max_threads, samples = 0, []
        end = time.time() + self.minutes * 60 - warm
        while time.time() < end:
            time.sleep(10)
            r, th = rss_kb(self.proc.pid), threads(self.proc.pid)
            max_threads = max(max_threads, th)
            samples.append(r)
            print("t+%4ds rss %6.1f MB threads %2d calls %d" % (int(time.time() - end + self.minutes * 60 - warm), r / 1024, th, self.calls), flush=True)
        self.stop.set()
        time.sleep(1)
        rss1, db1 = rss_kb(self.proc.pid), self.db_bytes()
        hello, peak = self.abuse()
        alive = self.proc.poll() is None
        self.proc.terminate()
        p99 = statistics.quantiles(self.sync_ms, n=100)[98] if len(self.sync_ms) >= 100 else max(self.sync_ms or [0])
        result = {
            "minutes": self.minutes, "speed": self.speed, "calls": self.calls, "syncs": len(self.sync_ms),
            "rss_start_mb": round(rss0 / 1024, 1), "rss_end_mb": round(rss1 / 1024, 1), "rss_growth_mb": round((rss1 - rss0) / 1024, 2),
            "max_threads": max_threads, "p50_sync_ms": round(statistics.median(self.sync_ms), 1) if self.sync_ms else None, "p99_sync_ms": round(p99, 1),
            "db_wal_growth_kb": round((db1 - db0) / 1024, 1), "errors_5xx": self.errors5xx, "call_failures": len(self.failures),
            "abuse_peak_rss_mb": round(peak / 1024, 1), "abuse_worst_hello_ms": round(hello, 1), "alive_after_abuse": alive,
            "multiview_cycles": self.mv_cycles, "setup_security": dict(self.sec),
        }
        fails = []
        if result["rss_growth_mb"] > 5: fails.append("RSS grew %.1f MB" % result["rss_growth_mb"])
        if max_threads > 12: fails.append("%d threads" % max_threads)
        if p99 > 200: fails.append("p99 sync %.0f ms" % p99)
        if db1 - db0 > 1024 * 1024: fails.append("database grew %.0f KB on updates" % ((db1 - db0) / 1024))
        if self.errors5xx: fails.append("%d 5xx answers" % self.errors5xx)
        if self.failures: fails.append("%d failed calls (%s)" % (len(self.failures), ", ".join(sorted(set(self.failures))[:5])))
        if peak > 96 * 1024: fails.append("abuse RSS %.0f MB" % (peak / 1024))
        if hello > 1000: fails.append("/v1/hello took %.0f ms under abuse" % hello)
        if not alive: fails.append("hub died under abuse")
        if self.mv_cycles < max(1, int(self.minutes * 60 * self.speed / 30) - 2): fails.append("only %d multiview cycles" % self.mv_cycles)
        if self.sec["tv_codes"] < max(1, int(self.minutes * 60 * self.speed / 30) - 2): fails.append("only %d TV codes" % self.sec["tv_codes"])
        if self.sec["helper_refusals"] < 7: fails.append("helper refusals never ran")
        log = self.hub_log()  # 1.30.1: a thread that died (the mDNS thread) shows up only here
        if "Traceback" in log or "Error" in log: fails.append("the hub printed an error: %s" % log.strip().splitlines()[-1][:120])
        if "Cats Eye hub 'None'" in log: fails.append("the hub didn't know its name")
        if self.with_feeds:
            result["fantasy"] = dict(self.fstate)
            if not self.fstate["leagues"]: fails.append("no Fantasy answer carried the league")
            if self.minutes >= 2 and not self.fstate["flagged"]: fails.append("the auth outage was never flagged to a TV")
            if self.fstate["leagues"] and self.fstate["flagged"] == self.fstate["leagues"]: fails.append("the league never recovered from the outage")
            want = sorted(os.listdir(os.path.join(self.feeds_dir, "want")))
            if want != ["fantasy.want", "feeds.want"]: fails.append("want files %s (expected fantasy.want and, for old fetchers, feeds.want)" % want)
        result["result"] = "FAIL: " + "; ".join(fails) if fails else "PASS"
        print(json.dumps(result, indent=1))
        return 1 if fails else 0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--minutes", type=float, default=10)
    ap.add_argument("--speed", type=float, default=1)
    ap.add_argument("--no-feeds", action="store_true", help="leave out the Fantasy fetcher and polling (1.33)")
    a = ap.parse_args()
    sys.exit(Soak(a.minutes, a.speed, not a.no_feeds).run())


if __name__ == "__main__":
    main()
