"""Tests for catseye_cli against a real test hub on localhost: python3 -m unittest test_catseye_cli (from the hub folder)."""
import io
import json
import os
import re
import stat
import sys
import tempfile
import threading

import loopback
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import catseye_cli as cli
import catseye_hub as h
from test_catseye_hub import Dev


def serve(handler):
    srv = ThreadingHTTPServer(("127.0.0.1", 0), handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start(); loopback.warm(srv)
    return srv, "http://127.0.0.1:%d" % srv.server_address[1]


class FakeProvider(BaseHTTPRequestHandler):
    """A mock Xtream provider: user 'good' works."""
    def log_message(self, *a):
        pass

    def do_GET(self):
        ok = "username=good" in self.path
        body = json.dumps({"user_info": {"auth": 1 if ok else 0, "status": "Active", "active_cons": "0", "max_connections": "2"}}).encode()
        self.send_response(200); self.send_header("Content-Type", "application/json"); self.end_headers(); self.wfile.write(body)


class CliTest(unittest.TestCase):
    def setUp(self):
        d = tempfile.mkdtemp()
        self.hub = h.Hub(os.path.join(d, "hub.db"), bytes(32), name="Test hub")
        self.srv = h.HubServer(self.hub, "127.0.0.1", 0)
        threading.Thread(target=self.srv.serve_forever, daemon=True).start(); loopback.warm(self.srv)
        self.url = "http://127.0.0.1:%d" % self.srv.port
        self.cfg = os.path.join(d, "admin.json")
        self.lines = []

    def tearDown(self):
        self.srv.shutdown()

    def run_cli(self, *args, stdin=None):
        self.lines = []
        old = sys.stdin
        sys.stdin = io.StringIO(stdin or "")
        try:
            code = cli.main(["--config", self.cfg] + list(args), out=self.lines.append)
        finally:
            sys.stdin = old
        return code or 0

    def hub_put_teams(self, teams):
        """Writes cfg/teams straight into the hub, as an older tool or a bad import could have."""
        self.hub.merge([{"k": "cfg/teams", "v": json.dumps({"teams": teams}), "t": self.hub.clock(), "o": "legacy"}])

    def pair(self):
        self.assertEqual(0, self.run_cli("pair", self.url, self.hub.new_code("admin")))

    def test_pair_saves_private_config_as_admin(self):
        code = self.hub.new_code("admin")
        self.assertEqual(2, self.run_cli("pair", self.url, "00000000" if code != "00000000" else "11111111"))
        self.assertEqual(2, self.run_cli("pair", self.url, self.hub.new_code("device")))  # a TV code is refused
        self.pair()
        self.assertIn("fingerprint " + self.hub.hub_fp, self.lines[0])
        self.assertEqual(0o600, stat.S_IMODE(os.stat(self.cfg).st_mode))
        with open(self.cfg) as f:
            cfg = json.load(f)
        role = self.hub.db.execute("SELECT role FROM devices WHERE id=?", (cfg["device_id"],)).fetchone()[0]
        self.assertEqual("admin", role)
        self.assertNotIn(cfg["secret"], "\n".join(self.lines))  # the secret is never printed

    def test_a_rogue_at_the_saved_address_is_refused(self):
        self.pair()
        with open(self.cfg) as f:
            cfg = json.load(f)
        other = h.Hub(os.path.join(tempfile.mkdtemp(), "hub.db"), b"r" * 32, name="Test hub")
        srv = h.HubServer(other, "127.0.0.1", 0)
        threading.Thread(target=srv.serve_forever, daemon=True).start(); loopback.warm(srv)
        try:
            cfg["hub_url"] = "http://127.0.0.1:%d" % srv.port
            with open(self.cfg, "w") as f:
                json.dump(cfg, f)
            self.assertEqual(2, self.run_cli("status"))
            self.assertIn("pair again", self.lines[0].lower())
        finally:
            srv.shutdown()

    def test_a_pin_says_when_it_was_changed(self):
        """1.51 (pinAt): a TV that knew the old PIN must see that this one is later, also when its own clock is ahead."""
        self.pair()
        ahead = int(time.time() * 1000) + 50_000
        for at in (None, ahead):
            v = {"name": "Riley", "pin": "OLD", "order": 1}
            if at:
                v["pinAt"] = at
            self.hub.merge([{"k": "profile/r%s" % bool(at), "v": json.dumps(v), "t": self.hub.clock(), "o": "tv"}])
            for pin in ("1234", "off"):
                key = "profile/r%s" % bool(at)
                old = next(r for r in self.hub.all_records() if r["k"] == key)
                self.assertEqual(0, self.run_cli("profiles", "pin", key[8:], pin), self.lines)
                new = next(r for r in self.hub.all_records() if r["k"] == key)
                self.assertGreater(json.loads(new["v"])["pinAt"], max(old["t"], json.loads(old["v"]).get("pinAt") or 0))
        at = json.loads(new["v"])["pinAt"]
        self.run_cli("profiles", "color", key[8:], "#102030")  # nothing about the PIN
        self.assertEqual(at, json.loads(next(r for r in self.hub.all_records() if r["k"] == key)["v"])["pinAt"])

    def test_import_drops_episode_marks_from_an_old_export(self):
        """1.51: a TV with Google Drive keeps each episode's time beside the list. In an old export those times are old, so the
        episodes in it would lose to a later mark: restored without them, the list counts as made now."""
        self.pair()
        d = tempfile.mkdtemp()
        exp = os.path.join(d, "export.json")
        lst = {"codes": ["s01e01"], "marks": {"s01e01": [5, 1], "s01e02": [6, 0]}, "all": 1}
        recs = {"p/x/watched/s.1": lst, "p/x/seen/s.1": dict(lst), "p/x/view/marks": {"marks": 1, "all": 2}, "p/x/fav/c.1": None}
        with open(exp, "w") as f:
            json.dump({"format": "catseye-export", "records": recs}, f)
        self.run_cli("import", exp)
        have = {r["k"]: json.loads(r["v"]) for r in self.hub.all_records() if r["v"]}
        self.assertEqual({"codes": ["s01e01"]}, have["p/x/watched/s.1"])
        self.assertEqual({"codes": ["s01e01"]}, have["p/x/seen/s.1"])
        self.assertEqual({"marks": 1, "all": 2}, have["p/x/view/marks"])  # only the episode lists

    def test_export_replaces_a_world_readable_file_and_refuses_symlinks(self):
        self.pair()
        d = tempfile.mkdtemp()
        exp = os.path.join(d, "export.json")
        with open(exp, "w") as f:
            f.write("old")
        os.chmod(exp, 0o644)
        self.run_cli("export", exp, "--with-logins")
        self.assertEqual(0o600, stat.S_IMODE(os.stat(exp).st_mode))
        link = os.path.join(d, "link.json")
        os.symlink(exp, link)
        self.assertEqual(2, self.run_cli("export", link, "--with-logins"))

    def test_logins_password_from_stdin_never_printed(self):
        self.pair()
        prov, purl = serve(FakeProvider)
        try:
            self.run_cli("logins", "add", "--label", "Second", "--server", purl, "--username", "good", stdin="s3cret-pass\n")
            self.assertIn("Login Second added", self.lines[0])
            self.run_cli("logins", "list")
            self.assertIn("Second", self.lines[0]); self.assertIn("on 127.0.0.1", self.lines[0])
            self.assertNotIn("s3cret", "\n".join(self.lines)); self.assertNotIn("good", "\n".join(self.lines))
            self.assertEqual("s3cret-pass", self.hub.logins()[0]["password"])
            self.run_cli("logins", "test", "Second")
            self.assertIn("Works", self.lines[0])
            self.run_cli("logins", "remove", "Second")
            self.assertEqual([], self.hub.logins())
        finally:
            prov.shutdown()

    def test_profiles_teams_lineup_home_settings(self):
        self.pair()
        self.run_cli("profiles", "add", "Pat"); self.run_cli("profiles", "add", "Robin")
        self.run_cli("profiles", "rename", "Robin", "Robyn")
        self.run_cli("profiles", "avatar", "Pat", "cat.orange")
        self.run_cli("profiles", "color", "Pat", "#E0457B")
        self.run_cli("profiles", "pin", "Robyn", "1234")
        self.run_cli("profiles", "list")
        out = "\n".join(self.lines)
        self.assertIn("Pat", out); self.assertIn("Robyn (PIN)", out); self.assertIn("cat.orange", out); self.assertIn("#E0457B", out)
        recs = {r["k"]: json.loads(r["v"]) for r in self.hub.all_records() if r["v"]}
        robyn = next((k, v) for k, v in recs.items() if k.startswith("profile/") and v["name"] == "Robyn")
        self.assertEqual(cli.pin_hash("1234", robyn[0][len("profile/"):]), robyn[1]["pin"])  # same hash as the app's PinHash
        self.run_cli("teams", "set", "nfl.den,nhl.col")
        self.assertEqual({"teams": ["nfl.den", "nhl.col"]}, json.loads(next(r["v"] for r in self.hub.all_records() if r["k"] == "cfg/teams")))
        # 1.18: display names are refused (2026-11-30 a list of names reached cfg/teams and a later save emptied it).
        code = self.run_cli("teams", "set", "Broncos,Nuggets")
        self.assertNotEqual(0, code)
        self.assertIn("Not team keys", "\n".join(self.lines))
        self.assertEqual({"teams": ["nfl.den", "nhl.col"]}, json.loads(next(r["v"] for r in self.hub.all_records() if r["k"] == "cfg/teams")))
        # Review 1.18-b MED B: no teams (or ",") never empties the household's teams without --clear.
        for args in (("teams", "set"), ("teams", "set", ",")):
            self.assertNotEqual(0, self.run_cli(*args))
            self.assertIn("--clear", "\n".join(self.lines))
        teams = lambda: json.loads(next(r["v"] for r in self.hub.all_records() if r["k"] == "cfg/teams"))
        self.assertEqual({"teams": ["nfl.den", "nhl.col"]}, teams())
        # LOW C: an entry that names no team (a legacy name) is shown by list and dropped by clean, teams kept.
        self.hub_put_teams(["nfl.den", "Giants"])
        self.run_cli("teams", "list")
        self.assertIn("can't tell which team: Giants", "\n".join(self.lines))
        self.run_cli("teams", "clean")
        self.assertEqual({"teams": ["nfl.den"]}, teams())
        self.assertEqual(0, self.run_cli("teams", "set", "--clear"))
        self.assertEqual({"teams": []}, teams())
        self.run_cli("lineup", "hide", "Pat", "FR | Cinema")
        pat = next(k for k, v in recs.items() if k.startswith("profile/") and v["name"] == "Pat")[len("profile/"):]
        rules = json.loads(next(r["v"] for r in self.hub.all_records() if r["k"] == "p/%s/lineup/rules" % pat))
        self.assertEqual(["fr | cinema"], rules["cats"])
        # L5: a section hidden on a 1.14 TV lives in lineup/hide; show clears it there too.
        self.run_cli("settings", "set", "p/%s/lineup/hide" % pat, '{"v":1,"secs":["l:fr | cinema","m:news"],"pfx":[],"show":[]}')
        self.run_cli("lineup", "show", "Pat", "FR | Cinema")
        hide = json.loads(next(r["v"] for r in self.hub.all_records() if r["k"] == "p/%s/lineup/hide" % pat))
        self.assertEqual(["m:news"], hide["secs"])
        self.run_cli("home", "pin", "Pat", "my_shows", "2")
        self.assertEqual({"pins": {"my_shows": 2}}, json.loads(next(r["v"] for r in self.hub.all_records() if r["k"] == "p/%s/home/pins" % pat)))
        self.run_cli("home", "reset", "Pat", "--unpin")
        self.assertIsNone(next(r["v"] for r in self.hub.all_records() if r["k"] == "p/%s/home/pins" % pat))
        self.run_cli("settings", "set", "p/%s/cfg/layout" % pat, '{"layout":"CINEMA"}')
        self.run_cli("settings", "get", "p/%s/cfg/layout" % pat)
        self.assertIn("CINEMA", self.lines[0])

    def test_keys_from_files_status_devices_export_import_reports_invites(self):
        self.pair()
        d = tempfile.mkdtemp()
        with open(os.path.join(d, "tmdb.json"), "w") as f:
            json.dump({"api_key_v3": "0123456789abcdef0123456789abcdef"}, f)
        with open(os.path.join(d, "os.json"), "w") as f:
            json.dump({"api_key": "os-key-value"}, f)
        self.run_cli("tmdb", "set-key", "--from-file", os.path.join(d, "tmdb.json"))
        self.run_cli("subtitles", "set-key", "--from-file", os.path.join(d, "os.json"))
        self.assertNotIn("0123456789abcdef", "\n".join(self.lines))
        sec = self.hub.read_secrets()
        self.assertEqual("0123456789abcdef0123456789abcdef", sec["tmdb"]["key"]); self.assertEqual("os-key-value", sec["opensubtitles"]["key"])
        # A TV reports what it's doing; the CLI reads it without touching the screen.
        code = self.hub.new_code()
        st, r, secret = h.pair_with_code(self.url, code, "Living room TV", "tv-living-123")
        tv = Dev(self.hub, r["device_id"], secret)
        tv.call("POST", "/v1/status", {"screen": "Live TV", "title": "Rink Report", "version": "1.8"})
        self.run_cli("now-playing"); self.assertEqual("Living room TV: Live TV — Rink Report", self.lines[0])
        self.run_cli("status"); self.assertIn("Live TV: Rink Report (v1.8)", "\n".join(self.lines))
        self.run_cli("profiles", "add", "Pat")
        exp = os.path.join(d, "export.json")
        self.run_cli("export", exp, "--with-logins")
        self.assertEqual(0o600, stat.S_IMODE(os.stat(exp).st_mode))
        self.run_cli("import", exp); self.assertIn("Imported", self.lines[0])
        tv.call("POST", "/v1/reports", {"app": "Cats Eye", "version": "1.8", "summary": "No errors recorded", "log": "detail"})
        self.run_cli("reports"); self.assertIn("No errors recorded", self.lines[0]); self.assertNotIn("detail", self.lines[0])
        self.run_cli("reports", self.lines[0].split()[0]); self.assertIn("detail", "\n".join(self.lines))
        self.assertEqual(2, self.run_cli("invite"))  # a name is required
        self.run_cli("invite", "--device-name", "Bedroom"); self.assertIn("Invite ready for Bedroom", self.lines[0])
        self.run_cli("invites"); self.assertIn("Bedroom", self.lines[0])
        rid = "ab" * 16
        run = h.Pake("48269133", "invite", rid)
        a_hex = h.pake_enc(run.public)
        h.plain_call(self.url, "POST", "/v1/invite/request", {"rid": rid, "device_name": "Bedroom", "a": a_hex})
        self.run_cli("invites"); self.assertIn("waiting for approval: Bedroom", "\n".join(self.lines))
        joined = {}

        def tv():  # the TV polls, then finishes the exchange it started
            for _ in range(100):
                st, ans = h.plain_call(self.url, "POST", "/v1/invite/pickup", {"rid": rid})
                if st == 200:
                    confirm, hub_key, seal, t = h.finish_run("invite", rid, run, a_hex, ans)
                    st, done = h.plain_call(self.url, "POST", "/v1/invite/finish", {"rid": rid, "confirm": confirm})
                    joined["out"] = h.open_done(ans, done, hub_key, seal, t)
                    return
                time.sleep(0.1)
        th = threading.Thread(target=tv)
        th.start()
        self.run_cli("invite", "approve", "4826 9133"); th.join()
        self.assertIn("Approved. Bedroom joined", self.lines[0])
        self.assertEqual(self.hub.box_pub, joined["out"][0]["box_pub"])
        self.assertNotIn("48269133", json.dumps(self.hub.status))

    def test_devices_show_ids_and_rename_by_id_or_name(self):
        """1.17: two TVs both called "SHIELD Android TV" made status and feeds allow ambiguous."""
        self.pair()
        ids = []
        for want in ("tv-shield-aaaa1111", "tv-shield-bbbb2222"):
            st, r, secret = h.pair_with_code(self.url, self.hub.new_code(), "SHIELD Android TV", want)
            ids.append(r["device_id"])
        self.run_cli("status")
        text = "\n".join(self.lines)
        for i in ids: self.assertIn(i, text)  # ids are shown, so a shared name can still be told apart
        self.assertNotEqual(0, self.run_cli("devices", "rename", "SHIELD Android TV", "Bedroom"))
        self.assertIn("More than one device", "\n".join(self.lines))
        self.assertEqual(0, self.run_cli("devices", "rename", ids[0], "Living room Shield"))
        self.assertIn("Renamed %s to Living room Shield." % ids[0], self.lines)
        self.assertNotEqual(0, self.run_cli("devices", "rename", ids[1], "Living room Shield"))  # names stay unique
        self.assertEqual(0, self.run_cli("devices", "rename", "SHIELD Android TV", "Bedroom Shield"))  # now unambiguous
        names = {r[0]: r[1] for r in self.hub.db.execute("SELECT id,name FROM devices")}
        self.assertEqual("Living room Shield", names[ids[0]]); self.assertEqual("Bedroom Shield", names[ids[1]])
        self.assertNotEqual(0, self.run_cli("devices", "rename", "Nobody", "X"))
        # Admin only: a TV can't rename anything.
        st, r, secret = h.pair_with_code(self.url, self.hub.new_code(), "Kitchen TV", "tv-kitchen-cccc3333")
        tv = Dev(self.hub, r["device_id"], secret)
        st, _ = tv.call("POST", "/v1/admin/devices/rename", {"device": ids[0], "name": "Mine"})
        self.assertEqual(403, st)
        self.assertEqual("Living room Shield", {r[0]: r[1] for r in self.hub.db.execute("SELECT id,name FROM devices")}[ids[0]])

    def test_devices_remove_by_id_or_name(self):
        """1.38: two stale "Lease pass emulator" records needed a way out that wasn't editing hub.db."""
        self.pair()
        ids = []
        for want in ("emu-lease-aaaa1111", "emu-lease-bbbb2222"):
            st, r, secret = h.pair_with_code(self.url, self.hub.new_code(), "Lease pass emulator", want)
            ids.append(r["device_id"])
        self.assertNotEqual(0, self.run_cli("devices", "remove", "Lease pass emulator"))
        self.assertIn("More than one device", "\n".join(self.lines))
        self.assertEqual(0, self.run_cli("devices", "remove", ids[0]))
        self.assertIn("Removed Lease pass emulator (%s). It has to pair again to come back." % ids[0], self.lines)
        self.assertEqual(0, self.run_cli("devices", "remove", "Lease pass emulator"))  # now unambiguous
        self.assertEqual([], [r for r in self.hub.db.execute("SELECT id FROM devices WHERE name='Lease pass emulator'")])
        self.assertNotEqual(0, self.run_cli("devices", "remove", "Nobody"))
        self.assertIn("catseye: No device called Nobody.", self.lines)
        self.assertNotEqual(0, self.run_cli("devices", "remove"))

    def test_stream_priority_commands(self):
        self.pair()
        for i, label in enumerate(("KTV main", "KTV second")):
            self.assertEqual(0, self.run_cli("logins", "add", "--label", label, "--server", "http://ktv.example", "--username", "acct%d" % i, stdin="pw%d\n" % i))
        tvs = {}
        for name in ("Living room", "Garage"):
            st, r, secret = h.pair_with_code(self.url, self.hub.new_code(), name)
            tvs[name] = Dev(self.hub, r["device_id"], secret)
        self.assertEqual(0, self.run_cli("devices", "priority", "Living room", "on"))
        self.assertIn("priority TV", self.lines[0])
        self.assertEqual(0, self.run_cli("devices", "home-login", "living room", "KTV main"))
        self.assertEqual(["Living room prefers KTV main."], self.lines)
        self.assertEqual(0, self.run_cli("devices", "home-login", "Garage", "KTV second"))
        self.assertEqual(2, self.run_cli("devices", "home-login", "Garage", "Nope"))
        self.assertEqual(2, self.run_cli("devices", "priority", "Nobody", "on"))
        self.assertEqual(2, self.run_cli("devices", "priority", "Garage", "maybe"))
        lv, ga = tvs["Living room"], tvs["Garage"]
        st, g = ga.call("POST", "/v1/lease", {"purpose": "live"})
        st, g2 = ga.call("POST", "/v1/lease", {"purpose": "vod"})  # Garage takes both
        st, p = lv.call("POST", "/v1/lease", {"purpose": "live"})
        self.assertEqual(202, st)
        self.run_cli("status")
        text = "\n".join(self.lines)
        self.assertIn("Living room: priority TV, home login KTV main", text)
        self.assertIn("Garage: not priority, home login KTV second", text)
        self.assertIn("stream: Garage is using", text)
        self.assertRegex(text, r"stream: Living room is using KTV (main|second) \(live, starting\)")
        self.assertRegex(text, r"moved \d+ s ago: Living room took KTV (main|second) from Garage")
        self.run_cli("now-playing")
        self.assertRegex("\n".join(self.lines), r"Living room took KTV (main|second) from Garage")
        self.assertEqual(0, self.run_cli("logins", "order", "KTV second,KTV main"))
        self.assertEqual(["Household order: KTV second, KTV main."], self.lines)
        self.assertEqual(0, self.run_cli("logins", "rename", "KTV second", "Second"))
        self.assertEqual(["Second", "KTV main"], [l["label"] for l in self.hub.logins()])
        self.assertEqual(0, self.run_cli("settings", "admin-pin", stdin="13579\n"))
        self.assertTrue(self.hub.pin_ok("13579"))
        self.assertNotIn("13579", "\n".join(self.lines))
        self.assertEqual(2, self.run_cli("settings", "admin-pin", stdin="12\n"))
        self.assertEqual(0, self.run_cli("settings", "admin-pin", "--off"))
        self.assertFalse(self.hub.read_secrets().get("admin_pin"))
        self.assertEqual(0, self.run_cli("devices", "home-login", "Garage", "none"))
        self.assertIsNone(self.hub.prefs(ga.id)[0])
        for line in self.lines:
            self.assertNotIn("pw", line)

    def test_tv_without_hub_uses_code(self):
        class FakeTv(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_POST(self):
                n = int(self.headers.get("Content-Length") or 0)
                body = self.rfile.read(n).decode()
                if self.path == "/login":
                    if "code=48291355" in body:
                        self.send_response(303); self.send_header("Location", "/"); self.send_header("Set-Cookie", "ce_setup=abc; Path=/"); self.end_headers()
                    else:
                        self.send_response(401); self.end_headers()
                    return
                ok = "ce_setup=abc" in (self.headers.get("Cookie") or "")
                self.send_response(200 if ok else 401); self.send_header("Content-Type", "application/json"); self.end_headers()
                self.wfile.write(json.dumps({"ok": ok, "message": "Login added." if ok else "sign in"}).encode())

            def do_GET(self):
                ok = "ce_setup=abc" in (self.headers.get("Cookie") or "")
                self.send_response(200 if ok else 401); self.send_header("Content-Type", "application/json"); self.end_headers()
                self.wfile.write(json.dumps({"ok": ok, "state": {"device": "Den TV", "logins": [], "profiles": [], "hub": {"status": "Not syncing"}}}).encode())
        srv, url = serve(FakeTv)
        try:
            self.assertEqual(2, self.run_cli("--tv", url, "--code", "11111111", "status"))
            self.run_cli("--tv", url, "--code", "4829 1355", "status"); self.assertIn("TV Den TV", self.lines[0])
            self.run_cli("--tv", url, "--code", "48291355", "logins", "add", "--server", "http://x", "--username", "u", stdin="pw\n")
            self.assertEqual(["Login added."], self.lines)
        finally:
            srv.shutdown()


if __name__ == "__main__":
    unittest.main()


class PrivacyGuardTest(unittest.TestCase):
    """Plants a secret login and checks it never shows up in CLI output, hub output or files outside the encrypted store."""
    SECRET = "pw-PLANTED-7Q2x"
    USER = "user-PLANTED-k3"
    PATH = "/PLANTED-path"

    def test_planted_secrets_never_leak(self):
        d = tempfile.mkdtemp()
        os.environ["HOME"] = d  # temp HOME (periodic-work rule 9)
        cfg = os.path.join(d, "admin.json")
        key = os.path.join(d, "hub.key")
        db = os.path.join(d, "data", "hub.db")
        h.init_key(key)
        hub = h.Hub(db, h.load_key(key), name="Guard hub")
        srv = h.HubServer(hub, "127.0.0.1", 0)
        threading.Thread(target=srv.serve_forever, daemon=True).start(); loopback.warm(srv)
        url = "http://127.0.0.1:%d" % srv.port
        lines = []

        def run(*args, stdin=""):
            old = sys.stdin
            sys.stdin = io.StringIO(stdin)
            try:
                cli.main(["--config", cfg] + list(args), out=lines.append)
            finally:
                sys.stdin = old
        try:
            run("pair", url, hub.new_code("admin"))
            run("logins", "add", "--label", "Planted", "--server", "http://10.255.255.1:1" + self.PATH, "--username", self.USER, stdin=self.SECRET + "\n")
            st, r, secret = h.pair_with_code(url, hub.new_code(), "Den", "tv-guard-00")
            for args in (("logins", "list"), ("logins", "test", "Planted"), ("devices", "home-login", "Den", "Planted"), ("devices", "priority", "Den", "on"),
                         ("logins", "rename", "Planted", "Planted"), ("status",), ("devices",), ("now-playing",), ("invites",), ("reports",)):
                run(*args)
            run("settings", "admin-pin", stdin="2468\n")
            run("export", os.path.join(d, "export.json"))  # without --with-logins
            # A TV leases the login and reports a problem (the TV redacts its report; the hub stores it as given).
            st, r, secret = h.pair_with_code(url, hub.new_code(), "TV", "tv-guard-01")
            signed = h.signed_call(url, r["device_id"], h.device_key(secret), "POST", "/v1/lease", {"purpose": "play"})
            self.assertEqual(200, signed[0])
            self.assertNotIn(self.SECRET, json.dumps(signed[1]))  # only ciphertext on the wire
            run("reports")
            # 1.35 multiview: a second tile on the same TV (one login only: busy), then the third ask (device_limit),
            # a tile role on the heartbeat, and status and now-playing while two leases are held.
            mv = h.signed_call(url, r["device_id"], h.device_key(secret), "POST", "/v1/lease", {"purpose": "multiview"})
            self.assertEqual(409, mv[0])
            hb = h.signed_call(url, r["device_id"], h.device_key(secret), "POST", "/v1/lease/heartbeat", {"lease_id": signed[1]["lease_id"], "purpose": "multiview"})
            self.assertEqual(200, hb[0])  # renewed; "play" isn't a tile role, so it stays "play"
            h.signed_call(url, r["device_id"], h.device_key(secret), "POST", "/v1/lease/release", {"lease_id": signed[1]["lease_id"]})
            mv = h.signed_call(url, r["device_id"], h.device_key(secret), "POST", "/v1/lease", {"purpose": "multiview"})
            self.assertEqual(200, mv[0])
            run("status"); run("now-playing")
            self.assertIn("stream: TV is using Planted (multiview)", "\n".join(lines))
        finally:
            srv.shutdown()
        out = "\n".join(lines)
        for planted in (self.SECRET, self.USER, self.PATH):
            self.assertNotIn(planted, out)
        # Nothing on disk but the encrypted database holds it, and the database doesn't hold it in the clear.
        for root, _, files in os.walk(d):
            for f in files:
                with open(os.path.join(root, f), "rb") as fh:
                    self.assertNotIn(self.SECRET.encode(), fh.read(), f)

    def test_hub_serve_prints_no_codes_or_secrets(self):
        d = tempfile.mkdtemp()
        key, db = os.path.join(d, "hub.key"), os.path.join(d, "hub.db")
        import subprocess
        here = os.path.dirname(os.path.abspath(__file__))
        p = subprocess.Popen([sys.executable, os.path.join(here, "catseye_hub.py"), "serve", "--db", db, "--key-file", key, "--port", "0", "--bind", "127.0.0.1"],
                             stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        try:
            time.sleep(1.5)
        finally:
            p.terminate()
        out = p.communicate(timeout=5)[0].decode()
        self.assertIn("fingerprint", out)
        # No pairing code in the log (journald). The hex fingerprint can look like one ("8E1C 5979 1686 D958"), so it's
        # taken out first; it was a random flake before.
        self.assertNotRegex(re.sub(r"fingerprint [0-9A-F]{4}( [0-9A-F]{4}){3}", "fingerprint", out), r"\b\d{4} ?\d{4}\b")
        self.assertEqual(0o700, os.stat(d).st_mode & 0o777)
        self.assertEqual(0o600, os.stat(db).st_mode & 0o777)
