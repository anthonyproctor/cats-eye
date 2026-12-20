"""catseye-feeds and the hub's /v1/feeds endpoints (1.9 Bets and Fantasy): python3 -m unittest test_catseye_feeds.

Fake keys and fake HTTP only. Nothing here reads a real key or cookie file or calls Kalshi or ESPN.
Each test names the threat-check MUST it covers (docs/design/threat-1.9.md).
"""
import base64
import email.utils
import io
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import threading

import loopback
import time
import unittest
from unittest import mock
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from cryptography.exceptions import InvalidSignature  # the fetcher's one dependency (apt python3-cryptography)
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec, ed25519, padding, rsa

import catseye_cli as cli
import catseye_feeds as f
import catseye_hub as h
from test_catseye_hub import Clock, pair

SEED = bytes(range(32))
FAKE_KEY_ID = "fake0000-1111-2222-3333-PLANTEDKEYID"
FAKE_S2 = "AEBplantedS2cookieValue%2Bnot%2Freal0123456789"
FAKE_SWID = "{11111111-2222-3333-4444-555555555555}"
PLANTED_TITLE = "PLANTED-market-title-7Q2"
# 1.33: private things ESPN's answers carry, planted so tests can prove the fetcher strips them.
PLANTED_FIRST, PLANTED_LAST, PLANTED_TEAM_LOGO = "PlantedFirstName", "PlantedLastName", "https://i.pinimg.com/originals/planted-logo.png"
FIXTURES = os.path.join(os.path.dirname(os.path.abspath(__file__)), "fixtures", "fantasy")
FANTASY_TEAM = 12  # the fixtures' fake id for the configured team


def fixture(name):
    with open(os.path.join(FIXTURES, name)) as fh:
        return json.load(fh)


def plant(obj):
    """ESPN's private fields, as mTeam and the boxscore really carry them (fake values)."""
    obj = json.loads(json.dumps(obj))
    obj["members"] = [{"id": FAKE_SWID, "displayName": "planted-member", "firstName": PLANTED_FIRST, "lastName": PLANTED_LAST,
                       "notificationSettings": [{"id": FAKE_SWID, "enabled": True}]}]
    for t in obj.get("teams") or []:
        t.update(owners=[FAKE_SWID], primaryOwner=FAKE_SWID, logo=PLANTED_TEAM_LOGO, logoType="CUSTOM_VALID")
    return obj


def ed_pem(seed=SEED):
    """The fixed-seed ed25519 test key as PKCS8 PEM, written by cryptography (no key text in the source)."""
    key = ed25519.Ed25519PrivateKey.from_private_bytes(seed)
    return key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                             serialization.NoEncryption()).decode()


def made_pem(kind, fmt="pkcs8", password=None):
    """A private key PEM made by cryptography itself: ed25519, rsa (2048), ec (P-256, which the fetcher must refuse)."""
    obj = {"ed25519": lambda: ed25519.Ed25519PrivateKey.generate(),
           "rsa": lambda: rsa.generate_private_key(public_exponent=65537, key_size=2048),
           "ec": lambda: ec.generate_private_key(ec.SECP256R1())}[kind]()
    enc = serialization.BestAvailableEncryption(password) if password else serialization.NoEncryption()
    form = serialization.PrivateFormat.PKCS8 if fmt == "pkcs8" else serialization.PrivateFormat.TraditionalOpenSSL
    return obj, obj.private_bytes(serialization.Encoding.PEM, form, enc).decode()


def pss_verify(pub, sig, msg):
    """Verifies the way Kalshi does: PSS, MGF1(SHA-256), salt 32 (the digest length), SHA-256. Raises on a bad one."""
    pub.verify(sig, msg, padding.PSS(mgf=padding.MGF1(hashes.SHA256()), salt_length=32), hashes.SHA256())


def owner_style_key_dir(mode=0o600):
    """Shaped like the owner's folder (kalshi.json, kalshi_ed25519.pem, .pub), with fake contents."""
    d = tempfile.mkdtemp()
    with open(os.path.join(d, "kalshi.json"), "w") as fh:
        json.dump({"api_key_id": FAKE_KEY_ID}, fh)
    os.chmod(os.path.join(d, "kalshi.json"), 0o600)
    p = os.path.join(d, "kalshi_ed25519.pem")
    with open(p, "w") as fh:
        fh.write(ed_pem())
    os.chmod(p, mode)
    with open(os.path.join(d, "kalshi_ed25519.pub"), "w") as fh:
        fh.write("public part")
    return d


class FakeUpstream:
    """Answers like Kalshi and ESPN fantasy and records each call."""

    def __init__(self):
        self.calls, self.status, self.matchup_filter = [], {}, None
        self.espn_calls, self.box, self.pro, self.status_obj = [], None, None, None
        self.team_obj, self.next_season = None, None  # 1.40: mTeam override; next season's mSettings (None: 404)

    def __call__(self, url, headers, cap=f.BODY_CAP, deadline=f.DEADLINE):
        assert f.allowed(url) and f.headers_ok(url, headers), url
        self.calls.append((url, dict(headers)))
        if f.FANTASY_HOST in url:
            low = {k.lower(): v for k, v in headers.items()}
            q = url.split("?", 1)[1]
            short = "mBoxscore" if "mBoxscore" in q else q.split("&")[0] if "mRoster" in q else q.split("view=")[1]
            self.espn_calls.append((short, "cookie" in low, low.get("x-fantasy-filter")))
        for frag, st in self.status.items():
            if frag in url:
                return st, b""
        if "/portfolio/positions" in url:
            # Kalshi's real shapes (OpenAPI MarketPosition / Settlement, checked 2026-11-29): fixed-point strings only.
            # total_traded_dollars includes contracts already sold, so the average comes from market_exposure_dollars.
            return 200, json.dumps({"cursor": "", "event_positions": [], "market_positions": [
                {"ticker": "KXNFLGAME-26NOV29DENPIT-DEN", "exchange_index": 0, "position_fp": "10.00", "total_traded_dollars": "7.1000",
                 "market_exposure_dollars": "5.8000", "realized_pnl_dollars": "0.3000", "fees_paid_dollars": "0.1400",
                 "last_updated_ts": "2026-11-29T18:00:00Z", "netting_enabled": False, "member_id": "secret-member"},
                {"ticker": "KXNFLGAME-26NOV29KCLV-KC", "exchange_index": 0, "position_fp": "-3.00", "total_traded_dollars": "1.2000",
                 "market_exposure_dollars": "1.2000", "realized_pnl_dollars": "0.0000", "fees_paid_dollars": "0.0300"},
                {"ticker": "KXNHLGAME-26NOV28COLDAL-COL", "position_fp": "0.00", "total_traded_dollars": "4.0000", "market_exposure_dollars": "0.0000"},
                "junk"]}).encode()
        if "/portfolio/settlements" in url:
            return 200, json.dumps({"cursor": "", "settlements": [
                {"ticker": "KXNBAGAME-26NOV28DENLAL-DEN", "exchange_index": 0, "event_ticker": "KXNBAGAME-26NOV28DENLAL", "market_result": "yes",
                 "yes_count_fp": "5.00", "yes_total_cost_dollars": "2.5000", "no_count_fp": "0.00", "no_total_cost_dollars": "0.0000",
                 "revenue": 500, "settled_time": "2026-11-29T06:00:00Z", "fee_cost": "0.0500"},
                {"ticker": "KXNHLGAME-26NOV27COLVGK-VGK", "exchange_index": 0, "event_ticker": "KXNHLGAME-26NOV27COLVGK", "market_result": "yes",
                 "yes_count_fp": "0.00", "yes_total_cost_dollars": "0.0000", "no_count_fp": "4.00", "no_total_cost_dollars": "1.6000",
                 "revenue": 0, "settled_time": "2026-11-28T06:00:00Z", "fee_cost": "0.0400"}]}).encode()
        if "/markets?series_ticker=" in url:
            # 1.23: Kalshi's public market list (checked live 2026-12-06: *_dollars prices, yes_sub_title the team).
            code = sorted(f.game_date_codes())[0]
            series = url.split("series_ticker=")[1].split("&")[0]
            if series != "KXNFLGAME":
                return 200, b'{"cursor":"","markets":[]}'
            return 200, json.dumps({"cursor": "", "markets": [
                {"ticker": "KXNFLGAME-%sMIADEN-DEN" % code, "event_ticker": "KXNFLGAME-%sMIADEN" % code, "yes_sub_title": "Denver",
                 "title": "Miami at Denver Winner?", "last_price_dollars": "0.9200", "yes_bid_dollars": "0.9100", "status": "active"},
                {"ticker": "KXNFLGAME-%sMIADEN-MIA" % code, "yes_sub_title": "Miami", "last_price_dollars": "0.0900", "status": "active"},
                {"ticker": "KXNFLGAME-26JAN01AAABBB-AAA", "yes_sub_title": "Not today", "last_price_dollars": "0.5000"},
                {"ticker": "KXNFLGAME-%sMIADEN-XX" % code, "yes_sub_title": "No price"}, "junk"]}).encode()
        if "/markets?tickers=" in url:
            return 200, json.dumps({"cursor": "", "markets": [{"ticker": "KXNFLGAME-26NOV29DENPIT-DEN", "event_ticker": "KXNFLGAME-26NOV29DENPIT",
                                                               "title": PLANTED_TITLE, "yes_sub_title": "Denver", "last_price_dollars": "0.6100",
                                                               "yes_bid_dollars": "0.6000", "status": "active", "result": ""}]}).encode()
        if f.FANTASY_HOST in url:
            return self.espn(url, headers)
        return 404, b""

    def espn(self, url, headers):
        """ESPN fantasy, answered from the scrubbed fixtures (hub/fixtures/fantasy) with private fields planted back in."""
        low = {k.lower(): v for k, v in headers.items()}
        if "view=proTeamSchedules_wl" in url:
            return 200, json.dumps(self.pro or fixture("proteam_week.json")).encode()
        if "view=mStatus" in url:
            return 200, json.dumps(self.status_obj or fixture("status.json")).encode()
        if "view=mSettings" in url and "/seasons/2027/" in url:
            return (200, json.dumps(self.next_season).encode()) if self.next_season is not None else (404, b"")
        if "view=mSettings" in url:
            st = fixture("settings.json")
            st["settings"]["name"] = "planted league name"
            return 200, json.dumps(st).encode()
        if "view=mTeam" in url:
            return 200, json.dumps(plant(self.team_obj or fixture("team_standings.json"))).encode()
        if "view=mBoxscore" in url:
            self.matchup_filter = low.get("x-fantasy-filter")
            return 200, json.dumps(plant(self.box if self.box is not None else fixture("boxscore_live.json"))).encode()
        if "view=mRoster" in url:
            return 200, json.dumps(plant(fixture("roster.json"))).encode()
        return 404, b""


class FeedsEnv:
    def __init__(self):
        self.root = tempfile.mkdtemp()
        self.config = os.path.join(self.root, "etc-feeds")
        self.state = os.path.join(self.root, "var-feeds")
        os.makedirs(os.path.join(self.state, "want"))
        self.up = FakeUpstream()
        self.feeds = f.Feeds(self.config, self.state, fetch=self.up)

    def want(self):
        with open(self.feeds.want, "w"):
            pass
        os.utime(self.feeds.want)

    def install(self):
        f.install_kalshi(owner_style_key_dir(), config_dir=self.config)
        cookie = os.path.join(self.root, "espn.json")
        with open(cookie, "w") as fh:
            json.dump({"espn_s2": FAKE_S2, "swid": FAKE_SWID, "league_id": 123456, "team_id": FANTASY_TEAM}, fh)
        f.install_fantasy(cookie, season=2026, config_dir=self.config)


# --------------------------------------------------------------------------- signing and key files

class SigningTest(unittest.TestCase):
    MSG = b"1700000000000GET/trade-api/v2/portfolio/positions"

    def test_ed25519_rfc8032_vector_1(self):
        seed = bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
        key = f.parse_private_key(ed_pem(seed))
        self.assertEqual("ed25519", key["type"])
        pub = key["obj"].public_key()
        raw = pub.public_bytes(serialization.Encoding.Raw, serialization.PublicFormat.Raw)
        self.assertEqual("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a", raw.hex())
        sig = f.sign(key, b"")
        self.assertEqual("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b", sig.hex())
        ed25519.Ed25519PublicKey.from_public_bytes(raw).verify(sig, b"")
        with self.assertRaises(InvalidSignature):
            pub.verify(sig, b"x")

    def test_no_hand_rolled_crypto_left(self):
        for name in ("_inv", "_xrecover", "_add", "_mul", "_encode_point", "_decode_point", "_h512", "ed25519_public",
                     "ed25519_sign", "ed25519_verify", "_mgf1", "_pss_encode", "rsa_pss_sign", "rsa_pss_verify", "_der", "_seq",
                     "_rsa_from_pkcs1", "OID_RSA", "OID_ED25519"):
            self.assertFalse(hasattr(f, name), name)
        self.assertNotIn("hashlib", open(f.__file__).read())

    def test_keys_made_by_cryptography_sign_and_verify_through_sign(self):
        for kind, fmt in (("ed25519", "pkcs8"), ("rsa", "pkcs8"), ("rsa", "traditional")):
            obj, pem = made_pem(kind, fmt)
            key = f.parse_private_key(pem)
            self.assertEqual(kind, key["type"], fmt)
            sig = f.sign(key, self.MSG)
            if kind == "ed25519":
                obj.public_key().verify(sig, self.MSG)
                with self.assertRaises(InvalidSignature):
                    obj.public_key().verify(sig, b"x")
            else:
                self.assertEqual(256, len(sig))
                pss_verify(obj.public_key(), sig, self.MSG)
                self.assertNotEqual(sig, f.sign(key, self.MSG))  # a fresh random salt each time
                with self.assertRaises(InvalidSignature):
                    pss_verify(obj.public_key(), sig, b"x")

    def test_bad_keys_give_a_code_only(self):
        _, ec_pem = made_pem("ec")
        _, enc_pem = made_pem("rsa", password=b"pw-123")
        _, ed = made_pem("ed25519")
        body = ed.split("\n")[1]
        broken = ed.replace(body, body[:24])  # cut short: no longer DER
        cases = ((ec_pem, "key_bad_format"), (enc_pem, "key_encrypted"), ("not a key", "key_bad_format"),
                 (broken, "key_bad_format"), (ed.replace("PRIVATE KEY", "EC PRIVATE KEY"), "key_bad_format"),
                 ("-----BEGIN PUBLIC KEY-----\nMCowBQYDK2VwAyEA\n-----END PUBLIC KEY-----\n", "key_bad_format"))
        for pem, code in cases:
            with self.assertRaises(f.KeyProblem) as e:
                f.parse_private_key(pem)
            self.assertEqual(code, str(e.exception))
            self.assertEqual((code,), e.exception.args)  # nothing from the key rides along
            self.assertIsNone(e.exception.__cause__)
        traditional_enc = rsa.generate_private_key(public_exponent=65537, key_size=2048).private_bytes(
            serialization.Encoding.PEM, serialization.PrivateFormat.TraditionalOpenSSL, serialization.BestAvailableEncryption(b"pw")).decode()
        with self.assertRaises(f.KeyProblem) as e:
            f.parse_private_key(traditional_enc)
        self.assertEqual("key_encrypted", str(e.exception))

    def test_missing_cryptography_is_a_code_not_a_traceback(self):
        gone = {m: None for m in ("cryptography", "cryptography.exceptions", "cryptography.hazmat.primitives",
                                  "cryptography.hazmat.primitives.asymmetric")}
        with mock.patch.dict(sys.modules, gone):
            with self.assertRaises(f.KeyProblem) as e:
                f.parse_private_key(ed_pem())
        self.assertEqual("crypto_missing", str(e.exception))
        self.assertIn("python3-cryptography", f.HINTS["crypto_missing"])

    @unittest.skipUnless(shutil.which("openssl"), "openssl not installed")
    def test_signatures_verify_with_openssl(self):
        d = tempfile.mkdtemp()
        msg = self.MSG
        with open(os.path.join(d, "m"), "wb") as fh:
            fh.write(msg)
        with open(os.path.join(d, "ed.pem"), "w") as fh:
            fh.write(ed_pem())
        if subprocess.run(["openssl", "pkey", "-in", os.path.join(d, "ed.pem"), "-pubout", "-out", os.path.join(d, "ed.pub")], capture_output=True).returncode == 0:
            with open(os.path.join(d, "ed.sig"), "wb") as fh:
                fh.write(f.sign(f.parse_private_key(ed_pem()), msg))
            r = subprocess.run(["openssl", "pkeyutl", "-verify", "-pubin", "-inkey", os.path.join(d, "ed.pub"), "-rawin", "-in", os.path.join(d, "m"),
                                "-sigfile", os.path.join(d, "ed.sig")], capture_output=True)
            if b"rawin" not in r.stderr and b"unknown option" not in r.stderr:
                self.assertEqual(0, r.returncode, r.stderr)
        _, pem = made_pem("rsa", "traditional")
        with open(os.path.join(d, "rsa.pem"), "w") as fh:
            fh.write(pem)
        subprocess.run(["openssl", "rsa", "-in", os.path.join(d, "rsa.pem"), "-pubout", "-out", os.path.join(d, "rsa.pub")], capture_output=True, check=True)
        with open(os.path.join(d, "rsa.sig"), "wb") as fh:
            fh.write(f.sign(f.parse_private_key(pem), msg))
        r = subprocess.run(["openssl", "dgst", "-sha256", "-sigopt", "rsa_padding_mode:pss", "-sigopt", "rsa_pss_saltlen:32", "-verify",
                            os.path.join(d, "rsa.pub"), "-signature", os.path.join(d, "rsa.sig"), os.path.join(d, "m")], capture_output=True)
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)

    def test_key_folder_shapes_and_problems(self):
        c = f.load_kalshi(owner_style_key_dir())
        self.assertEqual((FAKE_KEY_ID, "ed25519"), (c["key_id"], c["key"]["type"]))
        for path, code in ((owner_style_key_dir(mode=0o644), "key_too_open"), ("/nonexistent/kalshi", "key_not_found")):
            with self.assertRaises(f.KeyProblem) as e:
                f.load_kalshi(path)
            self.assertEqual(code, str(e.exception))
        d = tempfile.mkdtemp()
        with open(os.path.join(d, "x.pem"), "w") as fh:
            fh.write("-----BEGIN ENCRYPTED PRIVATE KEY-----\nAAAA\n-----END ENCRYPTED PRIVATE KEY-----\n")
        os.chmod(os.path.join(d, "x.pem"), 0o600)
        with open(os.path.join(d, "key_id"), "w") as fh:
            fh.write(FAKE_KEY_ID)
        with self.assertRaises(f.KeyProblem) as e:
            f.load_kalshi(d)
        self.assertEqual("key_encrypted", str(e.exception))

    def test_kalshi_headers_sign_path_without_query(self):
        hd = f.kalshi_headers(f.load_kalshi(owner_style_key_dir()), "GET", "/trade-api/v2/portfolio/positions?limit=1", now_ms=1700000000000)
        pub = f.parse_private_key(ed_pem())["obj"].public_key()
        pub.verify(base64.b64decode(hd["KALSHI-ACCESS-SIGNATURE"]), b"1700000000000GET/trade-api/v2/portfolio/positions")


# --------------------------------------------------------------------------- M5: pinned, GET only, no redirects

class UpstreamRulesTest(unittest.TestCase):
    def test_m5_only_allowlisted_https_get_paths(self):
        ok = ["https://api.elections.kalshi.com/trade-api/v2/portfolio/positions?limit=100&count_filter=position",
              "https://api.elections.kalshi.com/trade-api/v2/markets?tickers=KXNFLGAME-26NOV29DENPIT-DEN",
              "https://lm-api-reads.fantasy.espn.com/apis/v3/games/ffl/seasons/2026/segments/0/leagues/123456?forTeamId=16&view=mRoster"]
        for u in ok:
            self.assertTrue(f.allowed(u), u)
        for u in ("http://api.elections.kalshi.com/trade-api/v2/portfolio/positions?limit=1",
                  "https://api.elections.kalshi.com/trade-api/v2/portfolio/orders?limit=1",
                  "https://api.elections.kalshi.com/trade-api/v2/portfolio/balance?",
                  "https://evil.example/trade-api/v2/portfolio/positions?limit=1",
                  "https://api.elections.kalshi.com:8443/trade-api/v2/portfolio/positions?limit=1",
                  "https://u:p@api.elections.kalshi.com/trade-api/v2/portfolio/positions?limit=1",
                  "https://lm-api-reads.fantasy.espn.com/apis/v3/games/ffl/seasons/2026/segments/0/leagues/1/transactions/",
                  "https://lm-api-reads.fantasy.espn.com/apis/v3/games/ffl/seasons/2026/segments/0/leagues/1?view=mRoster&view=mTeam"):
            self.assertFalse(f.allowed(u), u)
            with self.assertRaises(f.FetchProblem):
                f.https_get(u, {})  # raises before any socket opens

    def test_m5_a_302_gets_no_second_request_and_no_cookie(self):
        hits = []

        class Elsewhere(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_GET(self):
                hits.append(dict(self.headers))
                self.send_response(200); self.end_headers(); self.wfile.write(b"{}")
        other = ThreadingHTTPServer(("127.0.0.1", 0), Elsewhere)
        threading.Thread(target=other.serve_forever, daemon=True).start(); loopback.warm(other)

        class Redirector(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_GET(self):
                self.send_response(302); self.send_header("Location", "http://127.0.0.1:%d/steal" % other.server_address[1]); self.end_headers()
        red = ThreadingHTTPServer(("127.0.0.1", 0), Redirector)
        threading.Thread(target=red.serve_forever, daemon=True).start(); loopback.warm(red)
        try:
            req = urllib.request.Request("http://127.0.0.1:%d/" % red.server_address[1])
            req.add_unredirected_header("Cookie", "espn_s2=" + FAKE_S2)
            with self.assertRaises(urllib.error.HTTPError) as e:
                f._opener(f._Watch(5)).open(req, timeout=5)
            self.assertEqual(302, e.exception.code)
            time.sleep(0.2)
            self.assertEqual([], hits)
        finally:
            red.shutdown(); other.shutdown()

    def _drip(self, phase):
        """A local server that drips one byte every 0.2 s, in the status line and headers or in the body."""
        class Drip(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_GET(self):
                try:
                    if phase == "headers":
                        for ch in b"HTTP/1.1 200 OK\r\nX-Slow: " + b"a" * 500:
                            self.wfile.write(bytes([ch])); self.wfile.flush(); time.sleep(0.2)
                    else:
                        self.send_response(200); self.send_header("Content-Length", "500"); self.end_headers()
                        for _ in range(500):
                            self.wfile.write(b"x"); self.wfile.flush(); time.sleep(0.2)
                except OSError:
                    pass
        srv = ThreadingHTTPServer(("127.0.0.1", 0), Drip)
        srv.daemon_threads = True
        threading.Thread(target=srv.serve_forever, daemon=True).start(); loopback.warm(srv)
        return srv

    def test_m6_deadline_holds_against_a_drip(self):
        url = "https://api.elections.kalshi.com/trade-api/v2/portfolio/positions?limit=1"
        for phase in ("headers", "body"):
            srv = self._drip(phase)
            local = "http://127.0.0.1:%d/" % srv.server_address[1]
            real = urllib.request.Request.__init__

            def to_local(req, u, *a, **k):  # the allowlist still sees the real URL; the socket goes to the drip
                real(req, local if u == url else u, *a, **k)
            out = []

            def call():
                t = time.monotonic()
                try:
                    out.append(f.https_get(url, {}, deadline=2.0))
                except f.FetchProblem as e:
                    out.append(str(e))
                out.append(time.monotonic() - t)
            try:
                with mock.patch.object(urllib.request.Request, "__init__", to_local):
                    th = threading.Thread(target=call, daemon=True)
                    th.start()
                    th.join(6)
                self.assertFalse(th.is_alive(), "%s: still blocked after 6 s with a 2 s deadline" % phase)
                self.assertEqual("deadline", out[0], phase)
                self.assertLess(out[1], 3.0, phase)
            finally:
                srv.shutdown()

    def test_m6_deadline_leaves_a_quick_answer_alone(self):
        class Quick(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_GET(self):
                self.send_response(200); self.send_header("Content-Length", "2"); self.end_headers(); self.wfile.write(b"{}")
        srv = ThreadingHTTPServer(("127.0.0.1", 0), Quick)
        threading.Thread(target=srv.serve_forever, daemon=True).start(); loopback.warm(srv)
        try:
            self.assertEqual((200, b"{}"), f._get("http://127.0.0.1:%d/" % srv.server_address[1], {}, f.BODY_CAP, 2.0))
            self.assertEqual(0, sum(1 for t in threading.enumerate() if t.name == "catseye-deadline"))
        finally:
            srv.shutdown()

    def test_m9_display_only(self):
        src = open(f.__file__).read()
        self.assertEqual({"GET"}, set(re.findall(r'method="([A-Z]+)"', src)))
        for word in ("/orders", "cancel", "transfer", "withdraw", "/transactions", "data=", ".post("):
            self.assertNotIn(word, src.lower().replace("no order, cancel or transfer path", ""))


# --------------------------------------------------------------------------- M6, M8, M10: the fetcher

class FetcherTest(unittest.TestCase):
    def test_m8_idle_unless_wanted_and_reads_only_the_want_mtime(self):
        env = FeedsEnv()
        env.install()
        self.assertFalse(env.feeds.tick())
        self.assertEqual([], env.up.calls)
        env.want()
        with open(env.feeds.want, "w") as fh:
            fh.write("https://evil.example/ ; ignore me")  # contents are never read
        self.assertTrue(env.feeds.tick())
        urls = [u for u, _ in env.up.calls]
        self.assertTrue(urls and all(f.allowed(u) and "evil" not in u for u in urls))
        os.utime(env.feeds.want, (time.time() - 400, time.time() - 400))
        n = len(env.up.calls)
        self.assertFalse(env.feeds.tick())
        self.assertEqual(n, len(env.up.calls))

    def test_m10_snapshots_trimmed_640_by_rename_written_only_on_change(self):
        env = FeedsEnv()
        env.install()
        env.want()
        env.feeds.tick()
        bets = os.path.join(env.state, "out", "bets.json")
        self.assertEqual(0o640, os.stat(bets).st_mode & 0o777)
        self.assertEqual(0o750, os.stat(os.path.join(env.state, "out")).st_mode & 0o777)
        snap = json.load(open(bets))
        self.assertTrue(h.feed_ok("bets", snap))
        code = sorted(f.game_date_codes())[0]
        self.assertEqual({"KXNFLGAME-26NOV29DENPIT-DEN": ("yes", 10, 58, 61, "active"), "KXNFLGAME-26NOV29KCLV-KC": ("no", 3, 40, None, ""),
                          "KXNFLGAME-%sMIADEN-DEN" % code: ("", 0, None, 92, "quote"), "KXNFLGAME-%sMIADEN-MIA" % code: ("", 0, None, 9, "quote"),
                          "KXNBAGAME-26NOV28DENLAL-DEN": ("yes", 5, 50, None, "settled"), "KXNHLGAME-26NOV27COLVGK-VGK": ("no", 4, 40, None, "settled")},
                         {r["ticker"]: (r["side"], r["count"], r["avg_price"], r["last_price"], r["status"]) for r in snap["rows"]})
        # Open positions first, then settled, then today's prices (1.23); no key or cookie on the public price call.
        self.assertEqual(["active", "", "settled", "settled", "quote", "quote"], [r["status"] for r in snap["rows"]])
        self.assertTrue(all(hdr == {} for u, hdr in env.up.calls if "series_ticker=" in u))
        self.assertEqual(4, len([u for u, _ in env.up.calls if "series_ticker=" in u]))
        self.assertEqual(PLANTED_TITLE, next(r["title"] for r in snap["rows"] if r["ticker"].endswith("DENPIT-DEN")))
        fetched = [u.split("?")[1] for u, _ in env.up.calls if f.FANTASY_HOST in u]
        self.assertEqual(["view=mStatus", "view=mSettings", "view=proTeamSchedules_wl", "view=mTeam", "forTeamId=%d&view=mRoster" % FANTASY_TEAM,
                          "scoringPeriodId=14&view=mBoxscore&view=mMatchupScore"], fetched)
        fan = json.load(open(os.path.join(env.state, "out", "fantasy.json")))
        lg = json.load(open(os.path.join(env.state, "out", "league.json")))
        self.assertTrue(h.feed_ok("fantasy", fan))
        self.assertTrue(h.feed_ok("league", lg))
        # The companion's rows now come from the boxscore: his whole lineup, injury tags from the 15-minute roster (the
        # boxscore has none), then the opponent's starters as "opp:<slot>" (1.23), never their bench.
        mine = [r for r in fan["rows"] if not r["slot"].startswith("opp:")]
        self.assertEqual([(r["name"], r["slot"], r["pro_team"], r["projected"], r["actual"], r["injury"]) for r in lg["lineup"]],
                         [(r["player"], r["slot"], r["pro_team"], r["projected"], r["actual"], r["game_id"]) for r in mine])
        self.assertEqual(1, sum(1 for r in mine if r["game_id"] == "OUT"))
        opp = [r for r in fan["rows"] if r["slot"].startswith("opp:")]
        self.assertEqual(sum(1 for r in lg["opp_lineup"] if r["slot"] not in ("Bench", "IR")), len(opp))
        self.assertTrue(all(r["game_id"] is None for r in opp))
        raw = "".join(open(os.path.join(env.state, "out", n + ".json")).read() for n in ("bets", "fantasy", "matchup", "league"))
        for leak in (FAKE_S2, FAKE_SWID, FAKE_SWID.strip("{}"), FAKE_KEY_ID, PLANTED_FIRST, PLANTED_LAST, "planted-member", "pinimg", "//",
                     "planted league name", "123456"):
            self.assertNotIn(leak, raw)
        for n in ("fantasy", "matchup", "league"):
            self.assertEqual(0o640, os.stat(os.path.join(env.state, "out", n + ".json")).st_mode & 0o777)
        ino = os.stat(bets).st_ino
        self.assertFalse(env.feeds.write("bets", snap))  # unchanged: no rewrite (only the mtime moves)
        self.assertEqual(ino, os.stat(bets).st_ino)

    def test_quote_rows_and_date_codes(self):
        # 2026-12-06 18:00 UTC is 1 PM Eastern: today only. 2026-12-07 04:00 UTC is 11 PM Eastern on the 6th.
        # 2026-12-07 09:00 UTC is 4 AM Eastern: today and yesterday (a late game still on).
        self.assertEqual({"26DEC06"}, f.game_date_codes(1796580000))
        self.assertEqual({"26DEC06"}, f.game_date_codes(1796616000))
        self.assertEqual({"26DEC07", "26DEC06"}, f.game_date_codes(1796634000))
        rows = f.quote_rows({"markets": [{"ticker": "KXNBAGAME-26DEC06AAABBB-AAA", "yes_sub_title": "A" * 300, "last_price_dollars": "0.4250"},
                                         {"ticker": "KXNBAGAME-26DEC06AAABBB-BBB", "yes_bid_dollars": "0.5500"},
                                         {"ticker": "KXNBAGAME-26DEC06AAABBB-CCC", "last_price_dollars": "4.00"},
                                         {"ticker": "lowercase-26DEC06-x", "last_price_dollars": "0.10"},
                                         {"ticker": "KXNBAGAME-26DEC05AAABBB-AAA", "last_price_dollars": "0.10"}]}, {"26DEC06"}, 10)
        self.assertEqual([("KXNBAGAME-26DEC06AAABBB-AAA", 42), ("KXNBAGAME-26DEC06AAABBB-BBB", 55)], [(r["ticker"], r["last_price"]) for r in rows])
        self.assertEqual(120, len(rows[0]["title"]))
        self.assertTrue(h.feed_ok("bets", {"rows": rows, "error": None}))
        self.assertEqual(1, len(f.quote_rows({"markets": [{"ticker": "KXNBAGAME-26DEC06AAABBB-A%d" % i, "last_price_dollars": "0.1"} for i in range(5)]}, {"26DEC06"}, 1)))

    def test_prices_never_push_settlements_out(self):
        q = [{"ticker": "KXQ-%d" % i, "title": "", "side": "", "count": 0, "avg_price": None, "last_price": 5, "status": "quote", "result": ""} for i in range(200)]
        st = {"settlements": [{"ticker": "S%d" % i, "market_result": "yes", "yes_count_fp": "1.00", "yes_total_cost_dollars": "0.5"} for i in range(50)]}
        rows = f.bets_rows({"market_positions": [{"ticker": "P", "position_fp": "1.00", "market_exposure_dollars": "0.5"}]}, st, {}, q)
        self.assertEqual(100, len(rows))
        self.assertEqual([1, f.SETTLED_ROWS, 100 - 1 - f.SETTLED_ROWS], [sum(1 for r in rows if r["status"] == k) for k in ("", "settled", "quote")])
        self.assertEqual("S0", next(r for r in rows if r["status"] == "settled")["ticker"])  # Kalshi's newest first

    def test_price_failure_keeps_the_positions(self):
        env = FeedsEnv()
        env.install()
        env.want()
        env.up.status = {"series_ticker=": 500}
        env.feeds.tick()
        snap = json.load(open(os.path.join(env.state, "out", "bets.json")))
        self.assertEqual(4, len(snap["rows"]))
        self.assertNotIn("quote", [r["status"] for r in snap["rows"]])

    def test_an_optional_call_failing_keeps_the_rest(self):
        """1.33: standings, schedule, settings and roster failing only leave their part out (tried again in 15 min)."""
        env = FeedsEnv()
        env.install()
        env.want()
        env.up.status = {"view=mTeam": 500, "proTeamSchedules_wl": 500, "view=mSettings": 500, "view=mRoster": 500}
        env.feeds.tick()
        lg = json.load(open(os.path.join(env.state, "out", "league.json")))
        self.assertTrue(h.feed_ok("league", lg))
        self.assertEqual(([], [], "Week 14"), (lg["standings"], lg["games"], lg["round"]))
        self.assertTrue(lg["lineup"] and all(r["event_id"] is None and r["injury"] is None for r in lg["lineup"]))
        self.assertIsNotNone(json.load(open(os.path.join(env.state, "out", "matchup.json")))["matchup"])
        now = env.feeds.clock()
        self.assertTrue(all(now + 800 < env.feeds.fx["at"][k] <= now + f.RETRY_SOON for k in ("team", "pro", "settings", "roster")))

    def test_bets_rows_fixed_point_and_legacy_fields(self):
        rows = f.bets_rows({"market_positions": [{"ticker": "A", "position_fp": "2.50", "market_exposure_dollars": "1.0000"},
                                                 {"ticker": "B", "position": -2, "total_traded": 90}]},
                           {"settlements": [{"ticker": "C", "market_result": "no", "yes_count": 0, "no_count": 3, "no_total_cost": 120},
                                            {"ticker": "D", "market_result": "no", "yes_count_fp": "0.00", "no_count_fp": "0.00"}]},
                           {"markets": [{"ticker": "A", "last_price_dollars": "0.4250"}]})
        self.assertEqual([("A", "yes", 2, 40, 42), ("B", "no", 2, 45, None), ("C", "no", 3, 40, None), ("D", "no", 0, None, None)],
                         [(r["ticker"], r["side"], r["count"], r["avg_price"], r["last_price"]) for r in rows])

    def test_matchup_snapshot(self):
        env = FeedsEnv()
        env.install()
        env.want()
        env.feeds.tick()
        mu = json.load(open(os.path.join(env.state, "out", "matchup.json")))
        lg = json.load(open(os.path.join(env.state, "out", "league.json")))
        self.assertTrue(h.feed_ok("matchup", mu))
        self.assertEqual({"matchup": {"period": 14, "score": lg["me"]["score"], "projected": lg["me"]["projected"], "opp_name": lg["opp"]["name"],
                                      "opp_score": lg["opp"]["score"], "opp_projected": lg["opp"]["projected"], "win_prob": lg["me"]["win_prob"]},
                          "error": None}, mu)
        self.assertTrue(lg["opp"]["name"].startswith("Sample "))
        # 1.40: the filter is pinned to the period (integers only): every matchup this week in one call, never the season.
        self.assertEqual({"schedule": {"filterMatchupPeriodIds": {"value": [14]}}}, json.loads(env.up.matchup_filter))
        raw = open(os.path.join(env.state, "out", "matchup.json")).read()
        for leak in ("planted-member", FAKE_SWID, FAKE_S2):
            self.assertNotIn(leak, raw)
        self.assertEqual(0o640, os.stat(os.path.join(env.state, "out", "matchup.json")).st_mode & 0o777)

    def test_win_probability_from_espn(self):
        """1.24: ESPN's winProbability (0 to 1) rides along as a whole percent; junk is None, never a crash."""
        obj = {"teams": [{"id": 5, "name": "Sample Rivals"}],
               "schedule": [{"matchupPeriodId": 13, "home": {"teamId": 5, "totalPointsLive": 83.4, "winProbability": 0.1},
                             "away": {"teamId": 16, "totalPointsLive": 125.62, "totalProjectedPointsLive": 130.5167871, "winProbability": 0.9}}]}
        self.assertEqual(90, f.matchup_row(obj, 16, 13)["win_prob"])
        self.assertEqual(10, f.matchup_row(obj, 5, 13)["win_prob"])
        for junk in ("0.9", True, 1.5, -0.1, None):
            obj["schedule"][0]["away"]["winProbability"] = junk
            self.assertIsNone(f.matchup_row(obj, 16, 13)["win_prob"], junk)
        good = {"period": 13, "score": 1.0, "projected": 2.0, "opp_name": "x", "opp_score": 1.0, "opp_projected": 2.0}
        self.assertTrue(h.feed_ok("matchup", {"matchup": good, "error": None}))  # a fetcher from before 1.24
        self.assertTrue(h.feed_ok("matchup", {"matchup": dict(good, win_prob=90), "error": None}))
        self.assertTrue(h.feed_ok("matchup", {"matchup": dict(good, win_prob=None), "error": None}))
        for bad in (101, -1, True, 0.9, "90"):
            self.assertFalse(h.feed_ok("matchup", {"matchup": dict(good, win_prob=bad), "error": None}), bad)
        self.assertFalse(h.feed_ok("matchup", {"matchup": dict(good, extra=1), "error": None}))

    def test_matchup_row_shapes(self):
        obj = {"teams": [{"id": 2, "location": "Loc", "nickname": "Nick"}],
               "schedule": [{"matchupPeriodId": 4, "home": {"teamId": 16, "totalPoints": 101.5, "totalProjectedPoints": "x"}, "away": {"teamId": 2, "totalPoints": 99}},
                            {"matchupPeriodId": 5, "home": {"teamId": 16, "totalPointsLive": 3.0}}, "junk", {"matchupPeriodId": 6}]}
        self.assertEqual({"period": 4, "score": 101.5, "projected": None, "opp_name": "Loc Nick", "opp_score": 99, "opp_projected": None, "win_prob": None},
                         f.matchup_row(obj, 16, 4))
        self.assertEqual({"period": 5, "score": 3.0, "projected": None, "opp_name": "", "opp_score": None, "opp_projected": None, "win_prob": None},
                         f.matchup_row(obj, 16, 5))  # a bye: no away side
        self.assertIsNone(f.matchup_row(obj, 16, 6))
        self.assertIsNone(f.matchup_row({"schedule": "x", "teams": 5}, 16, 4))

    def test_boxscore_failure_keeps_the_last_snapshots(self):
        env = FeedsEnv()
        env.install()
        env.want()
        env.feeds.tick()
        before = {n: open(os.path.join(env.state, "out", n + ".json")).read() for n in ("fantasy", "matchup", "league")}
        env.up.status = {"view=mBoxscore": 500}
        env.feeds.until = {"bets": 0, "fantasy": 0}
        env.feeds.tick()
        self.assertEqual(before, {n: open(os.path.join(env.state, "out", n + ".json")).read() for n in before})
        self.assertEqual(1, env.feeds.fails["fantasy"])

    def test_m6_hostile_upstream(self):
        env = FeedsEnv()
        env.install()
        env.want()
        deep = b"[" * 10_000 + b"]" * 10_000
        many = json.dumps({"market_positions": [{"ticker": "KX-%d" % i, "position_fp": "1.00", "total_traded_dollars": "0.10"} for i in range(10_000)]}).encode()
        huge_str = json.dumps({"market_positions": [{"ticker": "KXA", "position": 1}]}).encode()
        for body in (deep, b"\xff\xfe", b"[]", many):
            env.up.calls.clear()
            env.feeds.fetch = lambda url, headers, cap=f.BODY_CAP, deadline=f.DEADLINE, body=body: (200, body if "positions" in url else b'{"settlements":[]}')
            env.feeds.until = {"bets": 0, "fantasy": 0}
            env.feeds.tick()
        snap = json.load(open(os.path.join(env.state, "out", "bets.json")))
        self.assertLessEqual(len(snap["rows"]), f.BETS_ROWS)
        self.assertTrue(h.feed_ok("bets", snap))
        long = f.bets_rows({"market_positions": [{"ticker": "Z" * (1024 * 1024), "position": 1}]}, {}, {"markets": [{"ticker": "Z" * (1024 * 1024), "title": "t" * (1024 * 1024)}]})
        self.assertLessEqual(len(long[0]["ticker"]), 64)
        self.assertLessEqual(len(long[0]["title"]), 120)
        self.assertIsNotNone(huge_str)

        class Resp:
            status = 200

            def read(self, n):
                return b"x" * n

            def __enter__(self):
                return self

            def __exit__(self, *a):
                return False
        with mock.patch.object(f, "_opener", lambda watch: type("O", (), {"open": lambda self, req, timeout: Resp()})()):
            with self.assertRaises(f.FetchProblem) as e:
                f.https_get("https://api.elections.kalshi.com/trade-api/v2/portfolio/positions?limit=1", {})  # 5 MB+ never buffered
            self.assertEqual("too_large", str(e.exception))

    def test_m8_backoff_and_auth_errors(self):
        env = FeedsEnv()
        env.install()
        env.want()
        now = [time.time()]
        env.feeds.clock = lambda: now[0]
        env.up.status["/portfolio/"] = 401
        env.feeds.tick()
        self.assertEqual({"rows": [], "error": "auth"}, json.load(open(os.path.join(env.state, "out", "bets.json"))))
        env.up.status["/portfolio/"] = 500
        waits = []
        for _ in range(12):
            env.feeds.failed("bets", "status_500")
            waits.append(env.feeds.until["bets"] - now[0])
        self.assertEqual(f.BACKOFF_MAX, max(waits))


# --------------------------------------------------------------------------- 1.33: the Fantasy page (docs/design/threat-1.33.md)

ESPN = "https://lm-api-reads.fantasy.espn.com/apis/v3/games/ffl/seasons/2026"
LEAGUE = ESPN + "/segments/0/leagues/123456"
GOLDEN = os.path.join(FIXTURES, "league_golden.json")


def kickoffs():
    """Week 14's kickoffs (ms) for games not yet official in the fixture (Thursday's is final)."""
    return sorted(g["kickoff"] for g in f.parse_pro_games(fixture("proteam_week.json"), 14, 2026).values() if not g["final"])


class Clocked:
    """A FeedsEnv on a fake clock (seconds), with the fantasy want file touched at that clock."""

    def __init__(self, t):
        self.env = FeedsEnv()
        self.env.install()
        self.now = [t]
        self.env.feeds.clock = lambda: self.now[0]
        self.env.feeds.rand = lambda a, b: b  # the jitter's top end

    def want(self, name="fantasy"):
        p = os.path.join(self.env.state, "want", name + ".want")
        open(p, "a").close()
        os.utime(p, (self.now[0], self.now[0]))

    def tick(self, at=None):
        if at is not None:
            self.now[0] = at
        self.want()
        n = len(self.env.up.espn_calls)
        self.env.feeds.tick()
        return [c[0] for c in self.env.up.espn_calls[n:]]

    def snap(self, name):
        with open(os.path.join(self.env.state, "out", name + ".json")) as fh:
            return json.load(fh)


class LeagueTest(unittest.TestCase):
    T0 = None

    def setUp(self):
        self.T0 = kickoffs()[0] / 1000 - 3 * 3600  # Sunday morning, 3 hours before the first kickoff

    def test_golden_league_from_fixtures(self):
        c = Clocked(self.T0)
        c.tick()
        lg = c.snap("league")
        if os.environ.get("CATSEYE_UPDATE_GOLDEN"):
            with open(GOLDEN, "w") as fh:
                json.dump(lg, fh, indent=1, sort_keys=True)
                fh.write("\n")
        self.assertEqual(fixture("league_golden.json"), lg)
        self.assertTrue(h.feed_ok("league", lg))
        self.assertLess(len(json.dumps(lg)), 16 * 1024)
        self.assertEqual(("regular", "Week 14", None, 14), (lg["week_kind"], lg["round"], lg["next_round"], lg["matchup_period"]))
        self.assertEqual(["QB", "RB", "RB", "WR", "WR", "TE", "FLEX", "D/ST", "K"], [r["slot"] for r in lg["lineup"]][:9])
        dst = [r for r in lg["lineup"] + lg["opp_lineup"] if r["slot"] == "D/ST"]
        self.assertTrue(dst and all(-16999 <= r["player_id"] <= -16000 and r["name"].endswith(" D/ST") for r in dst))
        self.assertEqual(FANTASY_TEAM, lg["me"]["id"])
        self.assertEqual(lg["standings"][0]["id"], FANTASY_TEAM)  # seed 1
        played = {r["pro_team"] for r in lg["lineup"] + lg["opp_lineup"]}
        self.assertTrue({g["pro_team"] for g in lg["games"]} <= played)
        self.assertTrue(all(r["event_id"] == next((g["event_id"] for g in lg["games"] if g["pro_team"] == r["pro_team"]), None)
                            for r in lg["lineup"]))

    def test_missing_projection_is_null_never_zero(self):
        box = fixture("boxscore_live.json")
        e = box["schedule"][0]["home"]["rosterForCurrentScoringPeriod"]["entries"][0]
        e["playerPoolEntry"]["player"]["stats"] = []
        c = Clocked(self.T0)
        c.env.up.box = box
        c.tick()
        row = next(r for r in c.snap("league")["lineup"] + c.snap("league")["opp_lineup"] if r["player_id"] == e["playerId"])
        self.assertEqual((None, None), (row["projected"], row["actual"]))

    def test_playoff_bye_week(self):
        status = fixture("status.json")
        status["scoringPeriodId"] = status["status"]["currentMatchupPeriod"] = status["status"]["latestScoringPeriod"] = 15
        for sched in ([], [{"id": 90, "matchupPeriodId": 15, "playoffTierType": "WINNERS_BRACKET", "winner": "UNDECIDED",
                            "home": {"teamId": FANTASY_TEAM, "totalPoints": 0.0, "rosterForCurrentScoringPeriod": {"entries": []}}}]):
            c = Clocked(self.T0 + 7 * 86400)
            c.env.up.status_obj = status
            box = fixture("boxscore_live.json")
            box["scoringPeriodId"], box["schedule"] = 15, sched
            c.env.up.box = box
            c.tick()
            lg = c.snap("league")
            if not sched:  # a golden bye-week league.json, for the Fantasy page's own tests (1.34)
                if os.environ.get("CATSEYE_UPDATE_GOLDEN"):
                    with open(os.path.join(FIXTURES, "league_bye_golden.json"), "w") as fh:
                        json.dump(lg, fh, indent=1, sort_keys=True)
                        fh.write("\n")
                self.assertEqual(fixture("league_bye_golden.json"), lg)
            self.assertTrue(h.feed_ok("league", lg))
            self.assertEqual(("bye", "Quarterfinal", "Semifinal", None, []), (lg["week_kind"], lg["round"], lg["next_round"], lg["opp"], lg["opp_lineup"]))
            self.assertEqual(len(fixture("roster.json")["teams"][0]["roster"]["entries"]), len(lg["lineup"]))  # his roster, from mRoster
            self.assertEqual({"matchup": None, "error": None}, c.snap("matchup"))
            self.assertEqual(("z", 1), (lg["standings"][0]["clinch"], lg["standings"][0]["seed"]))  # seeds 1 and 2 sit out round 1
            self.assertEqual(["z", "z", "x", "x", "x", "x", "", ""], [r["clinch"] for r in lg["standings"]][:8])
            self.assertTrue(c.snap("fantasy")["rows"])

    def test_round_labels(self):
        cases = [((14, 14, 6), "Week 14"), ((15, 14, 6), "Quarterfinal"), ((16, 14, 6), "Semifinal"), ((17, 14, 6), "Final"),
                 ((15, 14, 4), "Semifinal"), ((16, 14, 4), "Final"), ((15, 13, 6, "LOSERS_CONSOLATION_LADDER"), "Consolation"),
                 ((9, None, None), "Week 9"), ((15, 14, None), "Playoffs"), ((19, 14, 6), "Playoffs")]
        for args, want in cases:
            self.assertEqual(want, f.round_label(*args), args)

    def test_typed_ids_bounded_numbers_clean_text(self):
        """Antigravity HIGH 2 and 3 (design review): finite numbers only, never true/false as a number, typed ids."""
        def entry(**k):
            pl = dict({"fullName": "Sample Player", "proTeamId": 7, "defaultPositionId": 1,
                       "stats": [{"scoringPeriodId": 14, "statSourceId": 0, "appliedTotal": 12.5}]}, **k.pop("player", {}))
            return dict({"lineupSlotId": 0, "playerId": 9200001, "playerPoolEntry": {"player": pl}}, **k)
        self.assertEqual(12.5, f.lineup_row(entry(), 14)["actual"])
        for bad in (True, False, -5, -17000, 10 ** 13, "9200001", 1.5, 0):
            self.assertIsNone(f.lineup_row(entry(playerId=bad, player={"id": None}), 14), bad)
        self.assertEqual(-16007, f.lineup_row(entry(playerId=-16007), 14)["player_id"])
        nan = json.loads('{"v": NaN, "i": Infinity}')
        for v in (nan["v"], nan["i"], True, 1e9, "12.5x", None):
            self.assertIsNone(f.lineup_row(entry(player={"stats": [{"scoringPeriodId": 14, "statSourceId": 0, "appliedTotal": v}]}), 14)["actual"], v)
        self.assertIsNone(f.lineup_row(entry(player={"stats": [{"scoringPeriodId": 14, "statSourceId": True, "appliedTotal": 3}]}), 14)["actual"])
        row = f.lineup_row(entry(player={"fullName": "A\u202eB\u200bC\x00" + "x" * (1024 * 1024), "proTeamId": 99}), 14)
        self.assertEqual(("ABC" + "x" * 37, ""), (row["name"], row["pro_team"]))
        self.assertIsNone(f.parse_status({"scoringPeriodId": True, "status": {}}))
        self.assertIsNone(f.parse_status(json.loads('{"scoringPeriodId": NaN}')))
        self.assertIsNone(f._num(nan["v"]))
        self.assertIsNone(f._num(True))
        pro = {"settings": {"proTeams": [
            {"id": 7, "proGamesByScoringPeriod": {"14": [{"id": "401873112", "date": 1797184800000, "homeProTeamId": 20, "awayProTeamId": 7}]}},
            {"id": 20, "proGamesByScoringPeriod": {"14": [{"id": 401873112, "date": 4102444800000, "homeProTeamId": 20, "awayProTeamId": 7}]}},
            {"id": 12, "proGamesByScoringPeriod": {"14": [{"id": 10 ** 16, "date": 1797184800000, "homeProTeamId": 12, "awayProTeamId": 1}]}},
            {"id": 1, "proGamesByScoringPeriod": {"14": [{"id": 401873113, "date": 1797184800000, "homeProTeamId": 12, "awayProTeamId": 1, "statsOfficial": 1}]}},
            {"id": True, "proGamesByScoringPeriod": {"14": [{"id": 401873114, "date": 1797184800000, "homeProTeamId": 1, "awayProTeamId": 2}]}}]}}
        self.assertEqual({"ATL": {"pro_team": "ATL", "event_id": "401873113", "kickoff": 1797184800000, "at_home": False, "opp": "KC", "final": False}},
                         f.parse_pro_games(pro, 14, 2026))  # string id, kickoff outside the season, a 16-digit id, a bool team: dropped
        for bad in ({"league_id": True}, {"team_id": True}, {"season": True}, {"league_id": 1.0}):
            v = dict({"espn_s2": FAKE_S2, "swid": FAKE_SWID, "league_id": 123456, "team_id": 12, "season": 2026}, **bad)
            self.assertIsNone(f.valid_fantasy(v), bad)
        standings, _ = f.parse_teams({"teams": [{"id": 1, "name": "T", "playoffSeed": True, "record": {"overall": {
            "wins": True, "pointsFor": nan["v"], "streakType": "WIN", "streakLength": 3}}}]})
        self.assertEqual((None, None, None, "W3"), (standings[0]["seed"], standings[0]["wins"], standings[0]["pf"], standings[0]["streak"]))

    def test_snapshots_never_write_nan(self):
        env = FeedsEnv()
        for name, want in (("league", f.empty_league("too_large")), ("matchup", {"matchup": None, "error": None}),
                           ("fantasy", {"rows": [], "error": "too_large"})):
            env.feeds.write(name, {"x": float("nan")})
            got = json.load(open(os.path.join(env.state, "out", name + ".json")))
            self.assertEqual(want, got)
            self.assertTrue(h.feed_ok(name, got) or name == "fantasy" and got["error"] == "too_large")
        self.assertTrue(h.feed_ok("league", f.empty_league("too_large")))
        env.feeds.write("league", dict(f.empty_league("auth"), standings=["x" * 70000]))
        self.assertEqual(f.empty_league("too_large"), json.load(open(os.path.join(env.state, "out", "league.json"))))

    def test_strip_proofs_snapshots_logs_status(self):
        """Planted SWID, member names, owner ids, a league name and an outside logo reach no snapshot, log line or status."""
        c = Clocked(self.T0)
        buf, old = io.StringIO(), sys.stdout
        sys.stdout = buf
        try:
            c.tick()
            c.env.up.status = {"view=mTeam": 500}
            c.tick(self.T0 + 3600)
            c.env.up.status = {f.FANTASY_HOST: 401}
            c.tick(self.T0 + 7200)
        finally:
            sys.stdout = old
        out = buf.getvalue() + "\n".join(f.status_lines(c.env.state, c.env.config))
        for n in ("fantasy", "matchup", "league"):
            out += open(os.path.join(c.env.state, "out", n + ".json")).read()
        for leak in (FAKE_S2, FAKE_SWID, FAKE_SWID.strip("{}"), PLANTED_FIRST, PLANTED_LAST, "planted-member", "planted league name",
                     "pinimg", "https://", "123456", "CUSTOM_VALID"):
            self.assertNotIn(leak, out)
        self.assertIn("Fantasy page: regular", out)
        self.assertIn("fantasy: auth", out)

    def test_allowlist_1_33(self):
        f12 = {"x-fantasy-filter": f.box_filter(14, 12)}
        ok = [(LEAGUE + "?view=mStatus", {}), (LEAGUE + "?view=mTeam", {}), (LEAGUE + "?view=mSettings", {}),
              (LEAGUE + "?scoringPeriodId=14&view=mBoxscore&view=mMatchupScore", f12), (ESPN + "?view=proTeamSchedules_wl", {}),
              (LEAGUE + "?forTeamId=12&view=mRoster", {"Cookie": "espn_s2=%s; SWID=%s" % (FAKE_S2, FAKE_SWID)})]
        for u, hd in ok:
            self.assertTrue(f.allowed(u) and f.headers_ok(u, hd), u)
        cookie = {"Cookie": "espn_s2=%s; SWID=%s" % (FAKE_S2, FAKE_SWID)}
        bad = [(LEAGUE + "?view=mStatus&view=mTeam", {}), (LEAGUE + "?view=mTeam&view=mStatus", {}), (LEAGUE + "?view=kona_player_info", {}),
               (LEAGUE + "?view=mStatus&x=1", {}), (LEAGUE + "?view=mBoxscore&scoringPeriodId=14&view=mMatchupScore", f12),
               (LEAGUE + "?scoringPeriodId=1a&view=mBoxscore&view=mMatchupScore", f12), (LEAGUE + "?view=mMatchupScore&view=mTeam", {}),
               (LEAGUE + "?scoringPeriodId=14&view=mMatchupScore&view=mTeam", {}),  # the pre-1.33 call is gone
               (ESPN + "?view=proTeamSchedules_wl&x=1", {}), (ESPN + "/segments/0?view=proTeamSchedules_wl", {}),
               # headers: the boxscore never goes out without its filter; filters are integers only; no cookie on the
               # public schedule, to Kalshi, or in any other shape.
               (LEAGUE + "?scoringPeriodId=14&view=mBoxscore&view=mMatchupScore", {}),
               (LEAGUE + "?scoringPeriodId=14&view=mBoxscore&view=mMatchupScore", {"x-fantasy-filter": f12["x-fantasy-filter"].replace("[12]", '["12"]')}),
               (LEAGUE + "?scoringPeriodId=14&view=mBoxscore&view=mMatchupScore", {"x-fantasy-filter": '{"players":{"limit":5000}}'}),
               (ESPN + "?view=proTeamSchedules_wl", cookie), (ESPN + "?view=proTeamSchedules_wl", {"cookie": "x=1"}),
               ("https://api.elections.kalshi.com/trade-api/v2/markets?tickers=KXA", cookie),
               (LEAGUE + "?view=mTeam", {"Cookie": "espn_s2=%s; SWID=%s; other=1" % (FAKE_S2, FAKE_SWID)}),
               ("https://api.elections.kalshi.com/trade-api/v2/markets?tickers=KXA", f12)]
        with mock.patch.object(f, "_get", side_effect=AssertionError("a socket would open")):
            for u, hd in bad:
                with self.assertRaises(f.FetchProblem, msg=u):
                    f.https_get(u, hd)
        for p, t in (("14", 12), (True, 12), (14, True), (14, 1000), (0, 12), (14.0, 12)):
            with self.assertRaises(f.FetchProblem):
                f.box_filter(p, t)

    def test_no_cookie_on_the_public_schedule(self):
        c = Clocked(self.T0)
        c.tick()
        calls = c.env.up.espn_calls
        self.assertEqual([False], [ck for v, ck, _ in calls if v.startswith("proTeamSchedules_wl")])
        self.assertTrue(all(ck for v, ck, _ in calls if not v.startswith("proTeamSchedules_wl")))
        self.assertEqual([True], [flt is not None for v, _, flt in calls if v.startswith("mBoxscore")])

    def test_hostile_espn_answers_keep_the_last_good(self):
        c = Clocked(self.T0)
        c.tick()
        good = {n: c.snap(n) for n in ("fantasy", "matchup", "league")}
        real = c.env.feeds.fetch
        many = fixture("roster.json")
        many["teams"][0]["roster"]["entries"] = many["teams"][0]["roster"]["entries"][:1] * 10_000
        for body in (b"[" * 10_000 + b"]" * 10_000, b"\xff\xfe", b"[]", b'{"scoringPeriodId": NaN}', b'{"scoringPeriodId": true}'):
            c.env.feeds.fetch = lambda url, hd, cap=f.BODY_CAP, deadline=f.DEADLINE, body=body: (200, body) if "mStatus" in url else real(url, hd)
            c.env.feeds.until["fantasy"] = 0
            c.tick(c.now[0] + 10)
            self.assertEqual(good, {n: c.snap(n) for n in good}, body[:20])
        for odd in ({"teams": {"id": 12}}, {"teams": [{"id": 12, "roster": {"entries": {"x": 1}}}]}, {"teams": "x"}):
            c.env.feeds.fetch = lambda url, hd, cap=f.BODY_CAP, deadline=f.DEADLINE, odd=odd: (200, json.dumps(odd).encode()) if "mRoster" in url else real(url, hd)
            c.env.feeds.until["fantasy"] = 0
            c.env.feeds.fx["at"]["roster"] = 0
            before = c.snap("league")["as_of"]
            self.assertIn("mBoxscore", c.tick(c.now[0] + 10))  # an odd roster never stops the page updating
            self.assertGreater(c.snap("league")["as_of"], before)
            self.assertGreater(c.env.feeds.fx["at"]["roster"], c.now[0] + 800)  # and isn't retried every pass
        c.env.feeds.fetch = lambda url, hd, cap=f.BODY_CAP, deadline=f.DEADLINE: (200, json.dumps(many).encode()) if "mRoster" in url else real(url, hd)
        c.env.feeds.until["fantasy"] = 0
        c.env.feeds.fx["at"]["roster"] = 0
        c.tick(c.now[0] + 10)
        lg = c.snap("league")
        self.assertTrue(h.feed_ok("league", lg))
        self.assertLessEqual(len(lg["lineup"]), f.LINEUP_MAX)
        with self.assertRaises(f.FetchProblem):
            f._json(b"[" * 100_000 + b"]" * 100_000)  # RecursionError caught

    def test_auth_keeps_the_last_data_then_stops_until_the_settings_change(self):
        c = Clocked(self.T0)
        c.tick()
        good = {n: c.snap(n) for n in ("fantasy", "matchup", "league")}
        c.env.up.status = {f.FANTASY_HOST: 401}
        t = self.T0
        for i in range(3):
            t += f.BACKOFF_MAX
            self.assertEqual(["mStatus"], c.tick(t))
            self.assertEqual(t + f.BACKOFF_MAX, c.env.feeds.until["fantasy"])  # backs off to 10 minutes
            self.assertEqual(dict(good["league"], error="auth"), c.snap("league"))  # as_of unchanged: last good data, flagged
            self.assertEqual(dict(good["fantasy"], error="auth"), c.snap("fantasy"))
            self.assertEqual(dict(good["matchup"], error="auth"), c.snap("matchup"))
            for n in good:
                self.assertTrue(h.feed_ok(n, c.snap(n)))
        for _ in range(3):  # three in a row: no more calls, however long, until the settings file changes
            t += 3600
            self.assertEqual([], c.tick(t))
        cfg = os.path.join(c.env.config, "espn.json")
        os.chmod(cfg, 0o640)  # a permission or owner fix counts as a change too (ctime and mode), not only a new mtime
        os.chmod(cfg, 0o600)
        c.env.up.status = {}
        t += 60  # and it's tried at once, not at the end of the 10-minute back-off
        self.assertIn("mBoxscore", c.tick(t))
        self.assertIsNone(c.snap("league")["error"])
        self.assertEqual(0, c.env.feeds.fx["auth_fails"])

    def test_auth_with_no_earlier_data_and_bad_settings(self):
        c = Clocked(self.T0)
        c.env.up.status = {f.FANTASY_HOST: 403}
        c.tick()
        self.assertEqual(f.empty_league("auth"), c.snap("league"))
        self.assertEqual({"rows": [], "error": "auth"}, c.snap("fantasy"))
        self.assertTrue(h.feed_ok("league", c.snap("league")))
        c2 = Clocked(self.T0)
        with open(os.path.join(c2.env.config, "espn.json"), "w") as fh:
            json.dump({"espn_s2": FAKE_S2, "swid": FAKE_SWID, "league_id": True, "team_id": 12, "season": 2026}, fh)
        self.assertEqual([], c2.tick())
        self.assertEqual("auth", c2.snap("league")["error"])

    def test_fails_reset_only_after_the_snapshot_is_written(self):
        """Review N1."""
        c = Clocked(self.T0)
        c.tick()
        c.env.feeds.fails["fantasy"] = 2
        with mock.patch.object(f, "league_snapshot", side_effect=TypeError("odd")):
            c.tick(c.env.feeds.until["fantasy"])
        self.assertEqual(3, c.env.feeds.fails["fantasy"])
        c.tick(c.env.feeds.until["fantasy"])
        self.assertEqual(0, c.env.feeds.fails["fantasy"])

    def test_a_settings_change_ends_any_backoff(self):
        """Review N3: not only when stopped after three auth failures."""
        c = Clocked(self.T0)
        c.tick()
        c.env.up.status = {"view=mStatus": 500}
        for _ in range(6):
            c.tick(c.env.feeds.until["fantasy"])
        self.assertGreater(c.env.feeds.until["fantasy"] - c.now[0], 400)
        self.assertIsNone(c.env.feeds.fx["stopped"])
        c.env.up.status = {}
        cfg = os.path.join(c.env.config, "espn.json")
        os.chmod(cfg, 0o640)
        os.chmod(cfg, 0o600)
        self.assertIn("mBoxscore", c.tick(c.now[0] + 10))

    def test_retry_after(self):
        now = 1_800_000_000
        self.assertEqual([120, 1800, 0, None, None, None, 60, 0],
                         [f.retry_after(v, now) for v in ("120", "99999", "0", "-5", "soon", None,
                                                          email.utils.formatdate(now + 60, usegmt=True), email.utils.formatdate(now - 60, usegmt=True))])
        c = Clocked(self.T0)
        c.tick()
        body = f.Body(b"")
        body.retry_after = 1200
        real = c.env.feeds.fetch
        c.env.feeds.fetch = lambda url, hd, cap=f.BODY_CAP, deadline=f.DEADLINE: (429, body) if "mStatus" in url else real(url, hd)
        t = c.now[0] + 400
        c.tick(t)
        self.assertEqual(t + 1200, c.env.feeds.until["fantasy"])
        c.env.feeds.fetch = lambda url, hd, cap=f.BODY_CAP, deadline=f.DEADLINE: (503, b"") if "mStatus" in url else real(url, hd)
        c.tick(t + 1200)
        self.assertLessEqual(c.env.feeds.until["fantasy"], t + 1200 + 60)  # no Retry-After: the normal backoff
        # Review S1: "Retry-After: 1" never shortens the exponential backoff (it measured 331 calls an hour).
        short = f.Body(b"")
        short.retry_after = 1
        c.env.feeds.fetch = lambda url, hd, cap=f.BODY_CAP, deadline=f.DEADLINE: (429, short) if "mStatus" in url else real(url, hd)
        start, calls = c.now[0], 0
        while c.now[0] < start + 3600:
            n = len(c.env.up.calls)
            c.tick(max(c.env.feeds.until["fantasy"], c.now[0] + 10))
            calls += 1
        self.assertLessEqual(calls, 12)
        self.assertEqual(f.BACKOFF_MAX, round(c.env.feeds.until["fantasy"] - c.now[0]))

    def test_retry_after_header_read_from_a_real_answer(self):
        class Busy(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_GET(self):
                self.send_response(429)
                self.send_header("Retry-After", "90")
                self.send_header("Content-Length", "0")
                self.end_headers()
        srv = ThreadingHTTPServer(("127.0.0.1", 0), Busy)
        threading.Thread(target=srv.serve_forever, daemon=True).start(); loopback.warm(srv)
        try:
            st, body = f._get("http://127.0.0.1:%d/x" % srv.server_address[1], {}, f.BODY_CAP, 5)
        finally:
            srv.shutdown()
        self.assertEqual((429, 90), (st, body.retry_after))

    def test_cadence(self):
        """Design (d): 60 s (+-10) in a game window, 5 min outside it (under the hub's 10-minute stale limit), roster
        15 min, standings 30 min, schedule 6 h, settings daily, nothing unwanted, 6 h off-season."""
        k = kickoffs()[0] / 1000
        c = Clocked(k + 3600)
        self.assertEqual(["mStatus", "mSettings", "proTeamSchedules_wl", "mTeam", "forTeamId=12", "mBoxscore"],
                         c.tick())
        self.assertEqual(k + 3600 + f.FAST + f.JITTER, c.env.feeds.until["fantasy"])
        t = k + 3600
        seen = []
        while t < k + 3600 + 2000:
            t = c.env.feeds.until["fantasy"]
            seen.append((int(t - k - 3600), c.tick(t)))
        self.assertEqual(["mStatus", "mBoxscore"], seen[0][1])
        roster = [s for s, v in seen if any(x.startswith("forTeamId") for x in v)]
        team = [s for s, v in seen if "mTeam" in v]
        self.assertTrue(roster and 900 <= roster[0] < 900 + f.FAST + f.JITTER, roster)
        self.assertTrue(team and 1800 <= team[0] < 1800 + f.FAST + f.JITTER, team)
        self.assertFalse(any("mSettings" in v or "proTeamSchedules_wl" in v for _, v in seen))
        self.assertTrue(f.FAST + f.JITTER < 600)
        # Outside a game window: every 5 minutes.
        c2 = Clocked(k - 3 * 3600)
        c2.tick()
        self.assertEqual(k - 3 * 3600 + f.SLOW, c2.env.feeds.until["fantasy"])
        self.assertLess(f.SLOW, h.FEED_STALE)
        # Every game final: out of the window too.
        pro = fixture("proteam_week.json")
        for t_ in pro["settings"]["proTeams"]:
            for g in t_["proGamesByScoringPeriod"].get("14", []):
                g["statsOfficial"] = True
        c3 = Clocked(k + 3600)
        c3.env.up.pro = pro
        c3.tick()
        self.assertEqual(k + 3600 + f.SLOW, c3.env.feeds.until["fantasy"])
        # A bye week: no score to follow, so 5 minutes even while his players' games are on.
        status = fixture("status.json")
        status["scoringPeriodId"] = status["status"]["currentMatchupPeriod"] = 15
        k15 = sorted(g["kickoff"] for g in f.parse_pro_games(fixture("proteam_week.json"), 15, 2026).values())[0] / 1000
        c5 = Clocked(k15 + 3600)
        c5.env.up.status_obj = status
        box = fixture("boxscore_live.json")
        box["schedule"] = []
        c5.env.up.box = box
        c5.tick()
        self.assertEqual("bye", c5.snap("league")["week_kind"])
        self.assertTrue(f.in_game_window(c5.snap("league"), c5.now[0]))
        self.assertEqual(k15 + 3600 + f.SLOW, c5.env.feeds.until["fantasy"])
        # Unwanted for over 5 minutes: nothing at all.
        p = os.path.join(c2.env.state, "want", "fantasy.want")
        os.utime(p, (c2.now[0], c2.now[0]))
        c2.now[0] += f.WANT_FOR + 1
        n = len(c2.env.up.calls)
        self.assertFalse(c2.env.feeds.tick())
        self.assertEqual(n, len(c2.env.up.calls))
        # The schedule at 6 hours, the settings daily.
        c4 = Clocked(k - 12 * 3600)
        c4.tick()
        self.assertIn("proTeamSchedules_wl", c4.tick(k - 6 * 3600 + 1))
        self.assertNotIn("mSettings", c4.tick(k - 6 * 3600 + 400))
        self.assertIn("mSettings", c4.tick(k + 12 * 3600 + 1))

    def test_period_change_and_off_season(self):
        c = Clocked(self.T0)
        c.tick()
        status = fixture("status.json")
        status["scoringPeriodId"] = status["status"]["currentMatchupPeriod"] = 15
        c.env.up.status_obj = status
        self.assertEqual(["mStatus", "proTeamSchedules_wl", "mTeam", "forTeamId=12", "mBoxscore"],
                         c.tick(self.T0 + 300))
        status["status"]["isActive"] = False
        got = c.tick(self.T0 + 600)
        # 1.40: over, the last period's games once (the final's result) and a look for next season; no roster or schedule.
        self.assertEqual(["mStatus", "mBoxscore", "mSettings"], got)
        self.assertEqual("done", c.snap("around")["phase"])
        self.assertEqual(self.T0 + 600 + f.OFF_SEASON, c.env.feeds.until["fantasy"])
        lg = c.snap("league")
        self.assertEqual(("off", "Off-season", None), (lg["week_kind"], lg["round"], lg["opp"]))
        self.assertTrue(h.feed_ok("league", lg))
        # The hub doesn't call off-season data stale between its 6-hourly checks.
        clock = Clock()
        clock.t = int(time.time() * 1000) + 3 * 3600 * 1000
        hub = h.Hub(os.path.join(tempfile.mkdtemp(), "hub.db"), bytes(32), clock=clock, name="Hub", feeds_dir=c.env.state)
        admin, _ = pair(hub, "Admin", "admin")
        tv, _ = pair(hub, "TV")
        admin.set_key("feeds", {"fantasy": [tv.id]})
        st, r = tv.call("GET", "/v1/feeds/fantasy")
        self.assertFalse(tv.decrypt(r["data_enc"])["league"]["stale"])

    def test_split_want_files(self):
        """Antigravity MEDIUM (design review): an open Fantasy page doesn't poll Kalshi, and Bets doesn't poll ESPN."""
        for files, kalshi, espn in ((["fantasy"], False, True), (["bets"], True, False), (["feeds"], True, True),
                                    (["feeds", "fantasy"], False, True)):
            env = FeedsEnv()
            env.install()
            for n in files:
                p = os.path.join(env.state, "want", n + ".want")
                open(p, "w").close()
            if "feeds" in files and len(files) > 1:
                os.utime(os.path.join(env.state, "want", "feeds.want"), (time.time(), time.time()))
            env.feeds.tick()
            hosts = {u.split("/")[2] for u, _ in env.up.calls}
            self.assertEqual((kalshi, espn), (f.KALSHI_HOST in hosts, f.FANTASY_HOST in hosts), files)
        d = tempfile.mkdtemp()
        os.makedirs(os.path.join(d, "want"))
        r = h.FeedReader(d)
        r.poke("fantasy")
        r.poke("../evil")
        r.poke("matchup")
        # Review S2: feeds.want too, for a fetcher from before 1.33; a 1.33 fetcher ignores it (the ["feeds", "fantasy"] case).
        self.assertEqual(["fantasy.want", "feeds.want"], sorted(os.listdir(os.path.join(d, "want"))))


class StdinInstallTest(unittest.TestCase):
    """install-fantasy --from-file - (1.33): the cookie arrives on stdin through ssh, never in argv."""

    def run_install(self, data, *extra, config=None):
        config = config or os.path.join(tempfile.mkdtemp(), "etc-feeds")
        env = dict(os.environ, CATSEYE_FEEDS_CONFIG=config)
        p = subprocess.run([sys.executable, f.__file__, "install-fantasy", "--from-file", "-"] + list(extra), input=data,
                           capture_output=True, env=env, timeout=30)
        return p, config

    def test_stdin_install(self):
        # The Mac file's shape (espn-draft): league_id as a string, team_id, an extra "slot".
        mac = json.dumps({"league_id": "123456", "team_id": 12, "espn_s2": FAKE_S2, "swid": FAKE_SWID, "slot": 3}).encode()
        p, config = self.run_install(mac, "--season", "2026")
        self.assertEqual(0, p.returncode, p.stderr)
        dest = os.path.join(config, "espn.json")
        self.assertEqual(0o600, os.stat(dest).st_mode & 0o777)
        self.assertEqual(0o700, os.stat(config).st_mode & 0o777)
        self.assertEqual({"espn_s2": FAKE_S2, "swid": FAKE_SWID, "league_id": 123456, "team_id": 12, "season": 2026}, json.load(open(dest)))
        out = p.stdout + p.stderr
        for leak in (FAKE_S2.encode(), FAKE_SWID.encode(), FAKE_SWID.strip("{}").encode(), b"123456"):  # review N5: nor the league id
            self.assertNotIn(leak, out)
        # Too big, bad UTF-8, no cookies, a symlink where the file goes: refused, nothing echoed.
        for data in (mac + b" " * (64 * 1024), b"\xff\xfe" + mac, b'{"league_id": 1}'):
            p2, c2 = self.run_install(data)
            self.assertNotEqual(0, p2.returncode)
            self.assertFalse(os.path.exists(os.path.join(c2, "espn.json")))
            self.assertNotIn(FAKE_S2.encode(), p2.stdout + p2.stderr)
        c3 = os.path.join(tempfile.mkdtemp(), "etc-feeds")
        os.makedirs(c3)
        os.symlink("/tmp/elsewhere-espn.json", os.path.join(c3, "espn.json"))
        p3, _ = self.run_install(mac, "--season", "2026", config=c3)
        self.assertNotEqual(0, p3.returncode)
        self.assertIn(b"symlink", p3.stdout + p3.stderr)
        self.assertFalse(os.path.exists("/tmp/elsewhere-espn.json"))

    def test_espn_push_script_sends_the_cookie_on_stdin_only(self):
        """hub/espn-push.sh with a fake ssh: the cookie file goes to ssh's stdin; argv never holds a value."""
        d = tempfile.mkdtemp()
        home = os.path.join(d, "home")
        os.makedirs(os.path.join(home, ".config", "espn-draft"))
        cfg = os.path.join(home, ".config", "espn-draft", "config.json")
        with open(cfg, "w") as fh:
            json.dump({"league_id": "123456", "team_id": 12, "espn_s2": FAKE_S2, "swid": FAKE_SWID}, fh)
        os.chmod(cfg, 0o600)
        bindir = os.path.join(d, "bin")
        os.makedirs(bindir)
        log = os.path.join(d, "ssh.log")
        with open(os.path.join(bindir, "ssh"), "w") as fh:
            fh.write('#!/bin/sh\nprintf "ARGV %%s\\n" "$*" >> "%s"\nprintf "STDIN " >> "%s"\ncat >> "%s"\necho >> "%s"\n' % (log, log, log, log))
        os.chmod(os.path.join(bindir, "ssh"), 0o755)
        script = os.path.join(os.path.dirname(f.__file__), "espn-push.sh")
        env = dict(os.environ, HOME=home, PATH=bindir + os.pathsep + os.environ["PATH"], CATSEYE_HUB_SSH="me@hub.invalid")
        p = subprocess.run(["bash", script], capture_output=True, env=env, timeout=30)
        self.assertEqual(0, p.returncode, p.stderr)
        text = open(log).read()
        argv = "\n".join(l for l in text.splitlines() if l.startswith("ARGV"))
        stdin = "\n".join(l for l in text.splitlines() if l.startswith("STDIN"))
        self.assertIn("install-fantasy --from-file -", argv)
        self.assertIn("sudo -n", argv)
        self.assertIn(FAKE_S2, stdin)
        for leak in (FAKE_S2, FAKE_SWID.strip("{}")):
            self.assertNotIn(leak, argv)
            self.assertNotIn(leak.encode(), p.stdout + p.stderr)
        os.chmod(cfg, 0o644)
        p = subprocess.run(["bash", script], capture_output=True, env=env, timeout=30)
        self.assertNotEqual(0, p.returncode)  # not 600: refused before ssh


# --------------------------------------------------------------------------- M2, M3, M4, M7, M10, M12: the hub side

class HubFeedsTest(unittest.TestCase):
    def setUp(self):
        self.env = FeedsEnv()
        self.env.install()
        self.env.want()
        self.env.feeds.tick()
        self.clock = Clock()
        self.clock.t = int(time.time() * 1000)
        d = tempfile.mkdtemp()
        self.hub = h.Hub(os.path.join(d, "hub.db"), bytes(32), clock=self.clock, name="Hub", feeds_dir=self.env.state)
        self.admin, _ = pair(self.hub, "Admin", "admin")
        self.tv, _ = pair(self.hub, "Living room TV")
        self.other, _ = pair(self.hub, "Bedroom TV")

    def allow(self, **lists):
        st, _ = self.admin.set_key("feeds", lists)  # sealed to the pinned hub key (v3)
        self.assertEqual(200, st)

    def test_m3_signed_role_checked_allowlisted_and_sealed_for_one_request(self):
        self.assertEqual(401, self.tv.call("GET", "/v1/feeds/bets", tamper=True)[0])
        self.assertEqual(403, self.tv.call("GET", "/v1/feeds/bets")[0])  # default: nobody
        self.allow(bets=[self.tv.id])
        self.assertEqual(403, self.other.call("GET", "/v1/feeds/bets")[0])
        self.assertEqual(403, self.tv.call("GET", "/v1/feeds/fantasy")[0])
        hubdev, _ = pair(self.hub, "New hub", "move")
        self.assertEqual(403, hubdev.call("GET", "/v1/feeds/bets")[0])
        st, r = self.tv.call("GET", "/v1/feeds/bets")
        self.assertEqual(200, st)
        self.assertFalse(r["stale"])
        self.assertNotIn(PLANTED_TITLE, json.dumps(r))
        data = self.tv.decrypt(r["data_enc"])
        self.assertIn(PLANTED_TITLE, json.dumps(data))
        self.assertIsNone(h.hsc1_decrypt(h.payload_key(self.tv.key, "00" * 16), r["data_enc"]))  # another nonce can't open it
        self.assertEqual((400, "bad_key"), tuple(self.admin.set_key("feeds", {"bets": ["x"]})[1].get(k) if k else self.admin.set_key("feeds", {"bets": ["x"]})[0] for k in (None, "error")))

    def test_fantasy_answer_carries_a_fresh_matchup(self):
        self.allow(fantasy=[self.tv.id])
        st, r = self.tv.call("GET", "/v1/feeds/fantasy")
        self.assertEqual(200, st)
        data = self.tv.decrypt(r["data_enc"])
        lg = json.load(open(os.path.join(self.env.state, "out", "league.json")))
        self.assertEqual((lg["opp"]["name"], lg["me"]["score"]), (data["matchup"]["opp_name"], data["matchup"]["score"]))
        self.assertTrue(h.feed_ok("fantasy", {k: v for k, v in data.items() if k not in ("matchup", "league", "around")}))
        self.assertFalse(h.feed_ok("fantasy", data))  # the file itself stays the old schema; the hub adds matchup and league
        mp = os.path.join(self.env.state, "out", "matchup.json")
        with open(mp, "w") as fh:
            json.dump({"matchup": {"period": 13, "score": True, "projected": None, "opp_name": "x", "opp_score": None, "opp_projected": None}, "error": None}, fh)
        os.utime(mp, (time.time() + 5, time.time() + 5))
        self.assertIsNone(self.tv.decrypt(self.tv.call("GET", "/v1/feeds/fantasy")[1]["data_enc"])["matchup"])  # off schema: dropped
        os.remove(mp)
        self.assertIsNone(self.tv.decrypt(self.tv.call("GET", "/v1/feeds/fantasy")[1]["data_enc"])["matchup"])
        self.assertEqual(404, self.tv.call("GET", "/v1/feeds/matchup")[0])

    # ---- 1.33: league rides inside /v1/feeds/fantasy

    def fantasy(self, dev=None):
        dev = dev or self.tv
        st, r = dev.call("GET", "/v1/feeds/fantasy")
        return st, r, (dev.decrypt(r["data_enc"]) if st == 200 else None)

    def write_league(self, obj, raw=None, age=0):
        p = os.path.join(self.env.state, "out", "league.json")
        with open(p, "w") as fh:
            fh.write(raw if raw is not None else json.dumps(obj))
        t = time.time() - age
        os.utime(p, (t + 1, t + 1))  # a new mtime, so the hub reads it again

    def test_league_rides_in_the_fantasy_answer_for_allowed_devices_only(self):
        self.assertEqual(403, self.tv.call("GET", "/v1/feeds/fantasy")[0])
        self.allow(fantasy=[self.tv.id], bets=[self.other.id])
        self.assertEqual(403, self.other.call("GET", "/v1/feeds/fantasy")[0])
        st, r, data = self.fantasy()
        self.assertEqual(200, st)
        lg = json.load(open(os.path.join(self.env.state, "out", "league.json")))
        self.assertEqual(dict(lg, stale=False), data["league"])
        self.assertTrue(data["rows"] and data["matchup"])
        self.assertNotIn(lg["me"]["name"], json.dumps(r))  # sealed for this device and nonce
        st, r = self.other.call("GET", "/v1/feeds/bets")
        self.assertNotIn("league", self.other.decrypt(r["data_enc"]))  # never in the bets answer
        self.assertEqual(404, self.tv.call("GET", "/v1/feeds/league")[0])  # no new endpoint
        self.assertTrue(os.path.exists(os.path.join(self.env.state, "want", "fantasy.want")))
        self.assertTrue(os.path.exists(os.path.join(self.env.state, "want", "bets.want")))

    def test_off_schema_league_is_null_and_the_rest_stays(self):
        self.allow(fantasy=[self.tv.id])
        good = json.load(open(os.path.join(self.env.state, "out", "league.json")))
        rows = self.fantasy()[2]["rows"]

        def bad(path, value):
            obj = json.loads(json.dumps(good))
            cur = obj
            for k in path[:-1]:
                cur = cur[k]
            if value is KeyError:
                del cur[path[-1]]
            else:
                cur[path[-1]] = value
            return obj
        cases = [bad(["me", "wins"], True), bad(["me", "seed"], 1.0), bad(["week"], False), bad(["lineup", 0, "player_id"], "9200001"),
                 bad(["lineup", 0, "player_id"], -5), bad(["lineup", 0, "event_id"], "40187x"), bad(["lineup", 0, "pro_team"], "XXX"),
                 bad(["lineup", 0, "name"], "Sample\u202ePlayer"), bad(["lineup", 0, "name"], "x" * 41), bad(["lineup", 0, "slot"], "Captain"),
                 bad(["lineup", 0, "extra"], 1), bad(["lineup", 0, "injury"], "SICK"), bad(["standings", 0, "pf"], -1),
                 bad(["standings", 0, "streak"], "W999"), bad(["standings", 0, "clinch"], "y"), bad(["games", 0, "at_home"], 1),
                 bad(["games", 0, "kickoff"], 4102444800000), bad(["games", 0, "event_id"], 401873112), bad(["opp"], {"id": 1}),
                 bad(["lineup"], good["lineup"] * 3), bad(["standings"], good["standings"] * 2), bad(["week_kind"], "maybe"),
                 bad(["v"], 2), bad(["v"], True), bad(["v"], 1.0), bad(["lineup", 0, "event_id"], "\u0661\u0662\u0663"),
                 bad(["standings", 0, "streak"], "W\u0661"), bad(["error"], "nope"), bad(["stale"], False), bad(["games"], KeyError), bad(["as_of"], None),
                 dict({k: None for k in good}, v=1, as_of=None, error=None)]  # the empty shape needs an error
        for obj in cases:
            self.write_league(obj)
            st, r, data = self.fantasy()
            self.assertEqual(200, st)
            self.assertIsNone(data["league"], obj)
            self.assertEqual(rows, data["rows"])
            self.assertIsNotNone(data["matchup"])
        for raw in ('{"v": 1, "week": NaN}', json.dumps(good).replace('"projected": ' + json.dumps(good["me"]["projected"]), '"projected": NaN', 1),
                    json.dumps(good).replace(json.dumps(good["me"]["projected"]), "Infinity", 1), "[" * 5000 + "]" * 5000,
                    "[" * 32000 + "]" * 32000, "x" * (70 * 1024)):  # review N4: RecursionError under 64 KB
            self.write_league(None, raw=raw)
            st, r, data = self.fantasy()
            self.assertEqual(200, st)
            self.assertIsNone(data["league"])
            self.assertNotIn("NaN", h.hsc1_decrypt(h.payload_key(self.tv.key, self.tv.last_nonce), r["data_enc"]).decode())
        self.write_league(f.empty_league("too_large"))
        self.assertEqual(dict(f.empty_league("too_large"), stale=True), self.fantasy()[2]["league"])  # valid, flagged
        os.remove(os.path.join(self.env.state, "out", "league.json"))
        self.assertIsNone(self.fantasy()[2]["league"])

    def test_league_is_never_dropped_for_age_only_flagged(self):
        self.allow(fantasy=[self.tv.id])
        good = json.load(open(os.path.join(self.env.state, "out", "league.json")))
        self.write_league(good, age=11 * 60)
        mp = os.path.join(self.env.state, "out", "matchup.json")
        os.utime(mp, (time.time() - 11 * 60, time.time() - 11 * 60))
        st, r, data = self.fantasy()
        self.assertEqual(dict(good, stale=True), data["league"])  # kept, with its own as_of
        self.assertIsNone(data["matchup"])  # the companion's matchup is still dropped past FEED_STALE
        self.write_league(dict(good, error="auth"))
        self.assertEqual(dict(good, error="auth", stale=True), self.fantasy()[2]["league"])

    def test_old_schemas_refuse_nan_and_bools(self):
        nan = float("nan")
        row = {"player": "P", "pro_team": "DEN", "position": "QB", "slot": "QB", "projected": 1.0, "actual": 2.0, "game_id": None}
        self.assertTrue(h.feed_ok("fantasy", {"rows": [row], "error": None}))
        for k, v in (("projected", nan), ("actual", float("inf")), ("actual", True), ("projected", False)):
            self.assertFalse(h.feed_ok("fantasy", {"rows": [dict(row, **{k: v})], "error": None}), (k, v))
        mu = {"period": 14, "score": 1.0, "projected": 2.0, "opp_name": "x", "opp_score": None, "opp_projected": None, "win_prob": 50}
        self.assertTrue(h.feed_ok("matchup", {"matchup": mu, "error": None}))
        for k, v in (("score", nan), ("period", True), ("win_prob", True), ("opp_projected", float("-inf"))):
            self.assertFalse(h.feed_ok("matchup", {"matchup": dict(mu, **{k: v}), "error": None}), (k, v))

    def test_m4_no_query_no_body(self):
        self.allow(bets=[self.tv.id])
        self.assertEqual(400, self.tv.call("GET", "/v1/feeds/bets?league=nfl")[0])
        self.assertEqual(404, self.tv.call("POST", "/v1/feeds/bets", {"url": "https://evil.example"})[0])
        self.assertEqual(404, self.tv.call("GET", "/v1/feeds/../keys")[0])

    def test_m10_hub_ignores_oversized_or_off_schema_snapshots(self):
        self.allow(bets=[self.tv.id])
        out = os.path.join(self.env.state, "out", "bets.json")
        for bad in ({"rows": [{"ticker": "x"}], "error": None}, {"rows": [], "error": None, "extra": 1}, "x" * (70 * 1024)):
            with open(out, "w") as fh:
                fh.write(bad if isinstance(bad, str) else json.dumps(bad))
            st, r = self.tv.call("GET", "/v1/feeds/bets")
            self.assertEqual(200, st)
            self.assertTrue(r["stale"])
            self.assertEqual({"rows": [], "error": None}, self.tv.decrypt(r["data_enc"]))
        os.remove(out)
        self.assertEqual("not_configured", self.tv.call("GET", "/v1/feeds/bets")[1]["error"])

    def test_m2_m7_no_credential_in_the_hub_or_its_outputs(self):
        self.allow(bets=[self.tv.id], fantasy=[self.tv.id])
        seen = [json.dumps(self.tv.call("GET", "/v1/feeds/bets")[1]), json.dumps(self.tv.call("GET", "/v1/feeds/fantasy")[1])]
        data = self.tv.decrypt(json.loads(seen[-1])["data_enc"])
        self.assertIsNotNone(data["league"])
        seen.append(json.dumps(data))  # 1.33: what a TV can read, too
        st, r = self.admin.call("GET", "/v1/admin/secrets")
        seen.append(json.dumps(self.admin.decrypt(r["secrets_enc"])))
        st, r = self.admin.call("GET", "/v1/admin/feeds")
        seen.append(json.dumps(r))
        self.assertEqual(6, r["bets"]["rows"])  # 4 positions and settlements, 2 prices (1.23)
        hubdev, _ = pair(self.hub, "New hub", "move")
        st, exp = hubdev.call("GET", "/v1/admin/export")
        seen.append(json.dumps(exp))
        seen.append(json.dumps(hubdev.decrypt(exp["private_enc"])))
        seen.append(json.dumps(self.tv.decrypt(self.tv.call("GET", "/v1/keys")[1]["keys_enc"])))
        blob = "\n".join(seen)
        for planted in (FAKE_S2, FAKE_SWID, FAKE_SWID.strip("{}"), FAKE_KEY_ID, "BEGIN PRIVATE KEY", PLANTED_FIRST, PLANTED_LAST,
                        "planted-member", "pinimg", "planted league name"):
            self.assertNotIn(planted, blob)
        self.assertNotIn("feeds", json.loads(seen[-1]))  # /v1/keys stays TMDB and OpenSubtitles only
        with open(self.hub.db.execute("PRAGMA database_list").fetchone()[2], "rb") as fh:
            db = fh.read()
        for planted in (FAKE_S2, FAKE_KEY_ID):
            self.assertNotIn(planted.encode(), db)

    def test_m12_a_move_drops_the_allowlist_closed(self):
        self.allow(bets=[self.tv.id])
        hubdev, _ = pair(self.hub, "New hub", "move")
        st, exp = hubdev.call("GET", "/v1/admin/export")
        private = hubdev.decrypt(exp["private_enc"])
        new = h.Hub(os.path.join(tempfile.mkdtemp(), "hub.db"), bytes(32), clock=self.clock, name="New", feeds_dir=self.env.state)
        new.import_from(exp, private)
        from test_catseye_hub import Dev
        tv2 = Dev(new, self.tv.id, "x")
        tv2.key = self.tv.key  # same device key after a move
        self.assertEqual(403, tv2.call("GET", "/v1/feeds/bets")[0])
        self.assertNotIn("feeds", new.read_secrets())


# --------------------------------------------------------------------------- M7: CLI output; the owner steps

class CliFeedsTest(unittest.TestCase):
    def setUp(self):
        self.d = tempfile.mkdtemp()
        self.old_home = os.environ.get("HOME")
        os.environ["HOME"] = self.d  # temp HOME: the real ~/.config folders are never read
        self.env = FeedsEnv()
        self.hub = h.Hub(os.path.join(self.d, "hub.db"), bytes(32), name="Test hub", feeds_dir=self.env.state)
        self.srv = h.HubServer(self.hub, "127.0.0.1", 0)
        threading.Thread(target=self.srv.serve_forever, daemon=True).start(); loopback.warm(self.srv)
        self.url = "http://127.0.0.1:%d" % self.srv.port
        self.cfg = os.path.join(self.d, "admin.json")
        self.out = []
        self.run_cli("pair", self.url, self.hub.new_code("admin"))

    def tearDown(self):
        self.srv.shutdown()
        if self.old_home is not None:
            os.environ["HOME"] = self.old_home

    def run_cli(self, *args):
        lines = []
        old = sys.stdin
        sys.stdin = io.StringIO("")
        try:
            code = cli.main(["--config", self.cfg] + list(args), out=lines.append) or 0
        finally:
            sys.stdin = old
        self.out += lines
        self.lines = lines
        return code

    def test_owner_steps_and_feeds_allow_never_print_secrets(self):
        key = owner_style_key_dir()
        self.assertEqual(0, self.run_cli("kalshi", "set-key-path", key, "--feeds-config", self.env.config))
        self.assertIn("ed25519", self.lines[0])
        self.assertEqual(0o600, os.stat(os.path.join(self.env.config, "kalshi", "kalshi.pem")).st_mode & 0o777)
        self.assertEqual(0o700, os.stat(os.path.join(self.env.config, "kalshi")).st_mode & 0o777)
        self.assertEqual(2, self.run_cli("kalshi", "set-key-path", owner_style_key_dir(mode=0o644), "--feeds-config", self.env.config))
        cookie = os.path.join(self.d, "espn.env")
        with open(cookie, "w") as fh:
            fh.write("ESPN_S2=%s\nSWID=%s\n" % (FAKE_S2, FAKE_SWID.strip("{}")))
        self.assertEqual(0, self.run_cli("fantasy", "set", "--from-file", cookie, "--league", "123456", "--team", "16", "--season", "2026", "--feeds-config", self.env.config))
        self.assertEqual(FAKE_SWID, json.load(open(os.path.join(self.env.config, "espn.json")))["swid"])
        self.assertNotIn("123456", "\n".join(self.lines))  # review N5
        self.assertEqual(2, self.run_cli("fantasy", "set", "--from-file", cookie, "--feeds-config", self.env.config))  # no league or team
        st, r, secret = h.pair_with_code(self.url, self.hub.new_code(), "Living room TV", "tv-living-123")
        self.assertEqual(0, self.run_cli("feeds", "allow", "--bets", "Living room TV", "--fantasy", "Living room TV"))
        self.assertEqual({"bets": ["tv-living-123"], "fantasy": ["tv-living-123"]}, self.hub.read_secrets()["feeds"])
        self.env.want()
        self.env.feeds.tick()
        self.run_cli("feeds", "status")
        self.assertIn("1 device(s) allowed; 6 rows", self.lines[0])
        self.run_cli("feeds", "deny", "--bets", "Living room TV")
        self.assertEqual([], self.hub.read_secrets()["feeds"]["bets"])
        self.run_cli("export", os.path.join(self.d, "export.json"), "--with-logins")
        text = "\n".join(self.out) + open(os.path.join(self.d, "export.json")).read()
        for planted in (FAKE_S2, FAKE_SWID.strip("{}"), FAKE_KEY_ID, PLANTED_TITLE, "BEGIN"):
            self.assertNotIn(planted, text)
        status = "\n".join(f.status_lines(self.env.state, self.env.config))
        for planted in (FAKE_S2, FAKE_KEY_ID, PLANTED_TITLE):
            self.assertNotIn(planted, status)

    def test_fetcher_stdout_has_no_secrets(self):
        env = FeedsEnv()
        env.install()
        env.want()
        env.up.status["/portfolio/"] = 401
        env.up.status["fantasy"] = 500
        buf = io.StringIO()
        old = sys.stdout
        sys.stdout = buf
        try:
            env.feeds.tick()
        finally:
            sys.stdout = old
        for planted in (FAKE_S2, FAKE_KEY_ID, "123456", "https://"):
            self.assertNotIn(planted, buf.getvalue())
        self.assertIn("bets: auth", buf.getvalue())


# --------------------------------------------------------------------------- 1.40: around the league, the season's end

class AroundTest(unittest.TestCase):
    """around.json from a real week 15 league answer (playoff quarterfinals and consolation games, scrubbed to fake names)."""

    def parts(self, week=15):
        status = f.parse_status(fixture("status_w15.json"))
        sched = f.parse_settings(fixture("settings.json"))
        standings, out_of_it = f.parse_teams(fixture("team_w15.json"), status["mp"], sched)
        games = f.parse_pro_games(fixture("proteam_w15.json"), week, 2026)
        return status, sched, standings, out_of_it, games

    def build(self, now_ms, status=None, box=None, ranks=None, next_season=None, draft=None, out_of_it=None):
        st, sched, standings, ooi, games = self.parts()
        return f.around_snapshot(FANTASY_TEAM, 2026, status or st, sched, box if box is not None else fixture("league_box_w15.json"),
                                 standings, ooi if out_of_it is None else out_of_it, games, ranks or {}, next_season, draft, now_ms)

    def kicks(self):
        return sorted(g["kickoff"] for g in self.parts()[4].values())

    def test_scoreboard_parse(self):
        ar = self.build(self.kicks()[0] - 3600_000)
        self.assertTrue(h.around_ok(ar), ar)
        self.assertEqual("playoffs", ar["phase"])
        ms = ar["matchups"]
        # 7 entries in the period: his bye and the 2 seed's bye drop, so do byes; 5 games with two teams.
        self.assertEqual(5, len(ms))
        self.assertTrue(all(FANTASY_TEAM not in (m["home"]["id"], m["away"]["id"]) for m in ms))
        self.assertEqual(["playoff", "playoff", "consolation", "consolation", "consolation"], [m["tier"] for m in ms])
        self.assertEqual(["Quarterfinal"] * 2 + ["Consolation"] * 3, [m["round"] for m in ms])
        for m in ms:
            self.assertTrue(m["home"]["name"].startswith("Sample ") and m["away"]["name"].startswith("Sample "))
            self.assertIsNotNone(m["home"]["score"])
            self.assertIsNotNone(m["away"]["projected"])
            self.assertTrue(0 < len(m["home_lineup"]) <= f.AROUND_SIDE)
            self.assertFalse({"Bench", "IR"} & {r["slot"] for r in m["home_lineup"] + m["away_lineup"]})
            self.assertIsNone(m["winner"])
        used = {r["pro_team"] for m in ms for r in m["home_lineup"] + m["away_lineup"] if r["event_id"]}
        self.assertEqual(used, {g["pro_team"] for g in ar["games"]})
        self.assertLess(len(json.dumps(ar)), 32 * 1024)
        self.assertEqual(f.SNAPSHOT_CAP, 64 * 1024)

    def test_around_golden(self):
        """around_golden.json: the TV's tests read it (FantasyAroundTest). CATSEYE_UPDATE_GOLDEN=1 rewrites it."""
        pre = self.build(self.kicks()[0] - 60_000)
        ar = self.build(next(g["kickoff"] for g in pre["games"] if not g["final"]) + 3600_000)
        path = os.path.join(FIXTURES, "around_golden.json")
        if os.environ.get("CATSEYE_UPDATE_GOLDEN"):
            with open(path, "w") as fh:
                json.dump(ar, fh, indent=1, sort_keys=True)
                fh.write("\n")
        self.assertEqual(fixture("around_golden.json"), ar)

    def test_matchup_state_by_clock(self):
        k = self.kicks()
        before = self.build(k[0] - 60_000)
        self.assertEqual({"pre"}, {m["state"] for m in before["matchups"]})
        during = self.build(next(g["kickoff"] for g in before["games"] if not g["final"]) + 3600_000)
        self.assertIn("live", {m["state"] for m in during["matchups"]})
        self.assertTrue(f.around_live(during))
        after = self.build(k[-1] + f.GAME_LONG + 1)
        self.assertEqual({"final"}, {m["state"] for m in after["matchups"]})
        box = fixture("league_box_w15.json")
        box["schedule"][2]["winner"] = "AWAY"
        named = self.build(k[0] - 60_000, box=box)
        self.assertEqual(("final", "away"), (named["matchups"][1]["state"], named["matchups"][1]["winner"]))

    def test_state_selection(self):
        st = self.parts()[0]
        k = self.kicks()[0]
        self.assertEqual("playoffs", self.build(k, status=st)["phase"])
        self.assertEqual("regular", self.build(k, status=dict(st, mp=14, week=14))["phase"])
        # The championship is decided: ESPN moves past the final scoring period (or fills every final place).
        done = self.build(k, status=dict(st, week=18, mp=17), box={"schedule": []})
        self.assertEqual(("done", [], None), (done["phase"], done["matchups"], done["draft_ms"]))
        ranks = {i: i for i in range(1, 13)}
        ranked = self.build(k, status=dict(st, week=17, mp=17), box={"schedule": []}, ranks=ranks)
        self.assertEqual(("done", {"id": 1, "name": "Sample One"}, 12), (ranked["phase"], ranked["champion"], ranked["my_place"]))
        self.assertEqual([{"id": i, "place": i} for i in range(1, 13)], ranked["places"])
        self.assertEqual("done", self.build(k, status=dict(st, active=False))["phase"])
        # ESPN rolled the league over: next season's league answers.
        off = self.build(k, status=dict(st, week=18, mp=17), box={"schedule": []}, next_season=2027, draft=1819000000000)
        self.assertEqual(("off", 2027, 1819000000000), (off["phase"], off["next_season"], off["draft_ms"]))
        self.assertTrue(all(h.around_ok(x) for x in (done, ranked, off)))
        self.assertIsNone(f.parse_draft({"settings": {"draftSettings": {"date": 0}}}, 2027))
        self.assertEqual(1819000000000, f.parse_draft({"settings": {"draftSettings": {"date": 1819000000000}}}, 2027))

    def test_champion_from_the_final_when_ranks_are_not_in(self):
        st = self.parts()[0]
        box = {"schedule": [{"id": 99, "matchupPeriodId": 17, "playoffTierType": "WINNERS_BRACKET", "winner": "HOME",
                             "home": {"teamId": 2, "totalPoints": 130.5}, "away": {"teamId": 12, "totalPoints": 120.25}}]}
        ar = self.build(self.kicks()[0], status=dict(st, week=18, mp=17), box=box)
        self.assertEqual({"id": 2, "name": "Sample Two"}, ar["champion"])
        self.assertEqual([], ar["matchups"])  # his own final isn't an "other" game

    def test_eliminated_flag(self):
        k = self.kicks()[0]
        self.assertFalse(self.build(k)["me_out"])
        self.assertTrue(self.build(k, out_of_it={FANTASY_TEAM: True})["me_out"])

    def test_off_schema_and_errors(self):
        good = self.build(self.kicks()[0])
        for bad in (dict(good, phase="later"), dict(good, matchups=[dict(good["matchups"][0], state="soon")]),
                    dict(good, extra=1), dict(good, champion={"id": 1}), dict(good, matchups=good["matchups"] * 3)):
            self.assertFalse(h.around_ok(bad))
        for err in ("unavailable", "auth", "too_large"):
            self.assertTrue(h.around_ok(f.empty_around(err, 1)))
        self.assertFalse(h.around_ok(f.empty_around(None, 1)))
        odd = f.around_snapshot(FANTASY_TEAM, 2026, self.parts()[0], {}, {"schedule": [{"matchupPeriodId": 15, "home": {"teamId": 1},
                                "away": {"teamId": 2, "rosterForCurrentScoringPeriod": {"entries": 5}}}, 7, None]}, None, None, None, None, None, None, 0)
        self.assertTrue(h.around_ok(odd))  # an odd shape gives empty lineups, never a crash
        self.assertEqual([[], []], [odd["matchups"][0]["home_lineup"], odd["matchups"][0]["away_lineup"]])

    def test_fetcher_writes_around_and_a_bad_answer_keeps_his_matchup(self):
        c = Clocked(LeagueTest().setUp() or kickoffs()[0] / 1000 - 3 * 3600)
        c.env.up.box = fixture("league_box_w15.json")
        c.env.up.status_obj = fixture("status_w15.json")
        c.env.up.pro = fixture("proteam_w15.json")
        c.env.up.team_obj = fixture("team_w15.json")
        c.tick()
        ar, lg = c.snap("around"), c.snap("league")
        self.assertTrue(h.around_ok(ar) and h.feed_ok("league", lg))
        self.assertEqual((5, "bye"), (len(ar["matchups"]), lg["week_kind"]))
        with mock.patch.object(f, "around_snapshot", side_effect=KeyError("x")):
            c.tick(c.now[0] + f.SLOW + 1)
        self.assertEqual(("unavailable", []), (c.snap("around")["error"], c.snap("around")["matchups"]))
        self.assertTrue(h.feed_ok("league", c.snap("league")))
        self.assertEqual("bye", c.snap("league")["week_kind"])
        raw = open(os.path.join(c.env.state, "out", "around.json")).read() + json.dumps(ar)
        for leak in ("planted-member", FAKE_SWID, FAKE_S2):
            self.assertNotIn(leak, raw)

    def test_off_season_rollover_and_hub_answer(self):
        c = Clocked(kickoffs()[0] / 1000)
        st = fixture("status.json")
        st["scoringPeriodId"], st["status"]["currentMatchupPeriod"] = 18, 17
        c.env.up.status_obj = st
        c.tick()
        self.assertEqual("done", c.snap("around")["phase"])
        nxt = fixture("settings.json")
        nxt["settings"]["draftSettings"] = {"date": 1819000000000}
        c.env.up.next_season = nxt
        self.assertEqual([], c.tick(c.now[0] + 3600))  # over: one look every 6 hours
        c.tick(c.now[0] + f.OFF_SEASON + 1)
        ar = c.snap("around")
        self.assertEqual(("off", 2027, 1819000000000), (ar["phase"], ar["next_season"], ar["draft_ms"]))
        # A 401 on next season's league (not created yet, private) never stops the feed.
        c.env.up.next_season = None
        c.env.up.status["/seasons/2027/"] = 401
        c.tick(c.now[0] + f.OFF_SEASON + 1)
        self.assertEqual(0, c.env.feeds.fx["auth_fails"])
        self.assertEqual("done", c.snap("around")["phase"])
        # The hub carries it as `around`, not stale between 6-hour checks.
        clock = Clock()
        clock.t = int(time.time() * 1000) + 3 * 3600 * 1000
        hub = h.Hub(os.path.join(tempfile.mkdtemp(), "hub.db"), bytes(32), clock=clock, name="Hub", feeds_dir=c.env.state)
        admin, _ = pair(hub, "Admin", "admin")
        tv, _ = pair(hub, "TV")
        admin.set_key("feeds", {"fantasy": [tv.id]})
        st_, r = tv.call("GET", "/v1/feeds/fantasy")
        got = tv.decrypt(r["data_enc"])
        self.assertEqual(("done", False), (got["around"]["phase"], got["around"]["stale"]))
        self.assertIsNotNone(got["league"])
        os.remove(os.path.join(c.env.state, "out", "around.json"))  # a fetcher from before 1.40
        st_, r = tv.call("GET", "/v1/feeds/fantasy")
        got = tv.decrypt(r["data_enc"])
        self.assertIsNone(got["around"])
        self.assertIsNotNone(got["league"])


if __name__ == "__main__":
    unittest.main()
