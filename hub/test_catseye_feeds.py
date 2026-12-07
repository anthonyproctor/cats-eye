"""catseye-feeds and the hub's /v1/feeds endpoints (1.9 Bets and Fantasy): python3 -m unittest test_catseye_feeds.

Fake keys and fake HTTP only. Nothing here reads a real key or cookie file or calls Kalshi or ESPN.
Each test names the threat-check MUST it covers (docs/design/threat-1.9.md).
"""
import base64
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

    def __call__(self, url, headers, cap=f.BODY_CAP, deadline=f.DEADLINE):
        assert f.allowed(url), url
        self.calls.append((url, dict(headers)))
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
        if f.FANTASY_HOST in url and "view=mMatchupScore" in url:
            self.matchup_filter = headers.get("x-fantasy-filter")
            # ESPN's ?scoringPeriodId=N&view=mMatchupScore&view=mTeam shape (checked live 2026-11-29, sample values), the
            # schedule already cut to one matchup period by the x-fantasy-filter header.
            side = lambda tid, live, proj: {"teamId": tid, "totalPoints": 0.0, "totalPointsLive": live, "totalProjectedPoints": 0.0,
                                            "totalProjectedPointsLive": proj, "cumulativeScore": {"wins": 0}, "pointsByScoringPeriod": {"13": live},
                                            "rosterForCurrentScoringPeriod": {"appliedStatTotal": live, "entries": []}, "winProbability": 0.6}
            return 200, json.dumps({"gameId": 1, "id": 123456, "scoringPeriodId": 13, "status": {"currentMatchupPeriod": 13},
                                    "members": [{"id": "{secret-owner}", "displayName": "secret-member"}],
                                    "teams": [{"id": 16, "name": "Sample Sixteen", "abbrev": "SIX", "owners": ["{secret-owner}"]},
                                              {"id": 3, "name": "Sample Three", "abbrev": "THR"},
                                              {"id": 5, "location": "Sample", "nickname": "Five", "abbrev": "FIV"}],
                                    "schedule": [{"id": 70, "matchupPeriodId": 13, "winner": "UNDECIDED", "home": side(5, 80.0, 99.0), "away": side(1, 70.0, 90.0)},
                                                 {"id": 71, "matchupPeriodId": 13, "winner": "UNDECIDED", "home": side(3, 98.1, 101.04),
                                                  "away": side(16, 112.444, 120.31)}]}).encode()
        if f.FANTASY_HOST in url:
            # ESPN's ?forTeamId=N&view=mRoster shape (checked live 2026-11-29, sample values): one team, its roster, and per
            # player stats for the season (scoringPeriodId 0) and per week (statSplitTypeId 1; source 0 actual, 1 projected).
            return 200, json.dumps({"gameId": 1, "id": 123456, "seasonId": 2026, "segmentId": 0, "scoringPeriodId": 13,
                                    "status": {"currentMatchupPeriod": 13, "isActive": True}, "draftDetail": {"drafted": True},
                                    "teams": [
                {"id": 3, "roster": {"entries": [
                    {"lineupSlotId": 2, "playerPoolEntry": {"player": {"fullName": "Sample Opp Back", "proTeamId": 12, "defaultPositionId": 2, "injuryStatus": "OUT",
                        "stats": [{"scoringPeriodId": 13, "statSourceId": 0, "appliedTotal": 9.5}, {"scoringPeriodId": 13, "statSourceId": 1, "appliedTotal": 11.0}]}}},
                    {"lineupSlotId": 20, "playerPoolEntry": {"player": {"fullName": "Sample Opp Bench", "proTeamId": 12, "defaultPositionId": 3}}}]}},
                {"id": 16, "autoPilotStatus": 0, "owners": ["{secret-owner}"], "roster": {"entries": [
                    {"lineupSlotId": 0, "playerId": 1, "status": "NORMAL", "injuryStatus": "ACTIVE",
                     "playerPoolEntry": {"id": 1, "onTeamId": 16, "appliedStatTotal": 210.5, "player": {
                         "fullName": "Sample Passer", "firstName": "Sample", "lastName": "Passer", "proTeamId": 7, "defaultPositionId": 1, "eligibleSlots": [0, 20, 21],
                         "stats": [{"scoringPeriodId": 0, "seasonId": 2026, "statSourceId": 0, "statSplitTypeId": 0, "appliedTotal": 210.5},
                                   {"scoringPeriodId": 0, "seasonId": 2026, "statSourceId": 1, "statSplitTypeId": 0, "appliedTotal": 280.0},
                                   {"scoringPeriodId": 12, "seasonId": 2026, "statSourceId": 0, "statSplitTypeId": 1, "appliedTotal": 22.1},
                                   {"scoringPeriodId": 13, "seasonId": 2026, "statSourceId": 0, "statSplitTypeId": 1, "appliedTotal": 14.36, "appliedStats": {"3": 14.36}},
                                   {"scoringPeriodId": 13, "seasonId": 2026, "statSourceId": 1, "statSplitTypeId": 1, "appliedTotal": 17.2}]}}},
                    {"lineupSlotId": 20, "playerId": 2, "injuryStatus": "QUESTIONABLE", "playerPoolEntry": {"player": {"fullName": "Bench Guy", "proTeamId": 23, "defaultPositionId": 3}}},
                    {"bad": 1}, 5]}}]}).encode()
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
            json.dump({"espn_s2": FAKE_S2, "swid": FAKE_SWID, "league_id": 123456, "team_id": 16}, fh)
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
        fetched = [u for u, _ in env.up.calls if f.FANTASY_HOST in u]
        self.assertEqual(["https://lm-api-reads.fantasy.espn.com/apis/v3/games/ffl/seasons/2026/segments/0/leagues/123456?forTeamId=16&view=mRoster",
                          "https://lm-api-reads.fantasy.espn.com/apis/v3/games/ffl/seasons/2026/segments/0/leagues/123456?scoringPeriodId=13&view=mMatchupScore&view=mTeam",
                          "https://lm-api-reads.fantasy.espn.com/apis/v3/games/ffl/seasons/2026/segments/0/leagues/123456?forTeamId=3&view=mRoster"], fetched)
        fan = json.load(open(os.path.join(env.state, "out", "fantasy.json")))
        self.assertTrue(h.feed_ok("fantasy", fan))
        # 1.23: injury status rides in game_id; the opponent's starters follow ours, slot "opp:...", never their bench.
        # 1.26: with their pro team, so the TV can name the opponent's players in the game on screen.
        self.assertEqual([("Sample Passer", "DEN", "QB", "QB", 17.2, 14.36, None), ("Bench Guy", "PIT", "WR", "Bench", None, None, "QUESTIONABLE"),
                          ("Sample Opp Back", "KC", "RB", "opp:RB", 11.0, 9.5, None)],
                         [(r["player"], r["pro_team"], r["position"], r["slot"], r["projected"], r["actual"], r["game_id"]) for r in fan["rows"]])
        raw = open(bets).read() + open(os.path.join(env.state, "out", "fantasy.json")).read()
        for leak in ("secret-member", "secret-owner", FAKE_S2, FAKE_KEY_ID):
            self.assertNotIn(leak, raw)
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

    def test_opponent_failure_keeps_our_roster(self):
        env = FeedsEnv()
        env.install()
        env.want()
        env.up.status = {"forTeamId=3&": 500}
        env.feeds.tick()
        fan = json.load(open(os.path.join(env.state, "out", "fantasy.json")))
        self.assertEqual(["Sample Passer", "Bench Guy"], [r["player"] for r in fan["rows"]])
        self.assertEqual(112.44, json.load(open(os.path.join(env.state, "out", "matchup.json")))["matchup"]["score"])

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
        self.assertTrue(h.feed_ok("matchup", mu))
        self.assertEqual({"matchup": {"period": 13, "score": 112.44, "projected": 120.3, "opp_name": "Sample Three", "opp_score": 98.1,
                                      "opp_projected": 101.0, "win_prob": 60}, "error": None}, mu)
        self.assertEqual({"schedule": {"filterMatchupPeriodIds": {"value": [13]}}}, json.loads(env.up.matchup_filter))
        self.assertIn("https://lm-api-reads.fantasy.espn.com/apis/v3/games/ffl/seasons/2026/segments/0/leagues/123456?scoringPeriodId=13&view=mMatchupScore&view=mTeam",
                      [u for u, _ in env.up.calls])
        raw = open(os.path.join(env.state, "out", "matchup.json")).read()
        for leak in ("secret-member", "secret-owner", FAKE_S2):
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

    def test_matchup_failure_keeps_the_roster(self):
        env = FeedsEnv()
        env.install()
        env.want()
        env.up.status = {"view=mMatchupScore": 500}
        env.feeds.tick()
        fan = json.load(open(os.path.join(env.state, "out", "fantasy.json")))
        self.assertEqual((None, 2), (fan["error"], len(fan["rows"])))
        self.assertFalse(os.path.exists(os.path.join(env.state, "out", "matchup.json")))
        env.up.status = {"view=mMatchupScore": 401}
        env.feeds.until = {"bets": 0, "fantasy": 0}
        env.feeds.tick()
        self.assertEqual({"matchup": None, "error": "auth"}, json.load(open(os.path.join(env.state, "out", "matchup.json"))))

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
        self.assertEqual(("Sample Three", 112.44), (data["matchup"]["opp_name"], data["matchup"]["score"]))
        self.assertTrue(h.feed_ok("fantasy", {k: v for k, v in data.items() if k != "matchup"}))
        self.assertFalse(h.feed_ok("fantasy", data))  # the file itself stays the old schema; the hub adds matchup
        mp = os.path.join(self.env.state, "out", "matchup.json")
        with open(mp, "w") as fh:
            json.dump({"matchup": {"period": 13, "score": True, "projected": None, "opp_name": "x", "opp_score": None, "opp_projected": None}, "error": None}, fh)
        os.utime(mp, (time.time() + 5, time.time() + 5))
        self.assertIsNone(self.tv.decrypt(self.tv.call("GET", "/v1/feeds/fantasy")[1]["data_enc"])["matchup"])  # off schema: dropped
        os.remove(mp)
        self.assertIsNone(self.tv.decrypt(self.tv.call("GET", "/v1/feeds/fantasy")[1]["data_enc"])["matchup"])
        self.assertEqual(404, self.tv.call("GET", "/v1/feeds/matchup")[0])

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
        for planted in (FAKE_S2, FAKE_SWID, FAKE_KEY_ID, "BEGIN PRIVATE KEY"):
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


if __name__ == "__main__":
    unittest.main()
