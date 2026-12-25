"""Tests for the standalone hub, protocol v2: python3 -m unittest test_catseye_hub (from the hub folder)."""
import contextlib
import hashlib
import hmac
import io
import json
import os
import re
import secrets
import socket
import subprocess
import tempfile
import threading

import loopback
import time
import unittest
import urllib.request

import catseye_hub as h

VECTOR = "hsc1.ZGVmZ2hpamtsbW5vcHFyczPse0uYkuQvg0a_k87gK-EpwAoMs6_ANGm8dTsUszrhHNXqlI2zf5o"  # same as the app's test
LAN = "192.168.1.20"
N0 = "00112233445566778899aabbccddeeff"


class Clock:
    def __init__(self):
        self.t = 1_800_000_000_000

    def __call__(self):
        return self.t


def new_hub(clock=None, key=bytes(32), name="Test hub"):
    d = tempfile.mkdtemp()
    return h.Hub(os.path.join(d, "hub.db"), key, clock=clock or Clock(), name=name)


def direct(hub, source=LAN):
    """A transport straight into Hub.handle (no sockets)."""
    def call(method, path, obj):
        st, out, _, _ = hub.handle(method, path, {}, json.dumps(obj).encode() if obj is not None else b"", source)
        return st, out
    return call


class Dev:
    """A paired device calling hub.handle with v2 signatures, and checking the hub's signature on every answer."""

    def __init__(self, hub, did, secret, source=LAN):
        self.hub, self.id, self.key, self.source = hub, did, h.device_key(secret), source
        self.box_pub = hub.box_pub  # what pairing pinned
        self.last_nonce = None

    def sealed(self, path, field, inner):
        return lambda n: {field: h.seal_to(self.box_pub, json.dumps(inner).encode(), h.seal_aad(path, n))}

    def add_login(self, login):
        return self.call("POST", "/v1/logins/add", self.sealed("/v1/logins/add", "login_enc", login))

    def set_key(self, name, value):
        return self.call("POST", "/v1/admin/keys", self.sealed("/v1/admin/keys", "value_enc", {"name": name, "value": value}))

    def approve(self, code):
        return self.call("POST", "/v1/admin/invite/approve", self.sealed("/v1/admin/invite/approve", "code_enc", {"code": code}))

    def call(self, method, path, obj=None, ts=None, nonce=None, tamper=False):
        ts = str(ts if ts is not None else self.hub.clock())
        nonce = nonce or secrets.token_hex(16)
        if callable(obj):
            obj = obj(nonce)
        body = json.dumps(obj).encode() if obj is not None else b""
        self.last_nonce = nonce
        sig = "0" * 64 if tamper else h.request_sig(self.key, method, path, ts, nonce, body)
        st, out, extra, data = self.hub.handle(method, path, {"x-ce-device": self.id, "x-ce-ts": ts, "x-ce-nonce": nonce, "x-ce-sig": sig}, body, self.source)
        if st not in (401, 429):
            assert hmac.compare_digest(extra.get("X-CE-Sig", ""), h.response_sig(self.key, nonce, st, data)), "hub signature"
        return st, out

    def sync(self, changes, cursor=0, now=None):
        return self.call("POST", "/v1/sync", {"now": now if now is not None else self.hub.clock(), "cursor": cursor, "changes": changes})

    def decrypt(self, token):
        return json.loads(h.hsc1_decrypt(h.payload_key(self.key, self.last_nonce), token))


def pair(hub, name="Living room TV", purpose="device", did=None, extra=None):
    code = hub.new_code(purpose)
    base = direct(hub)
    call = (lambda m, p, o: base(m, p, dict(o, **extra))) if extra else base
    st, r, secret = h.pair_with_code(None, code, name, did, call=call)
    assert st == 200, r
    return Dev(hub, r["device_id"], secret), r


def rec(k, v, t, o):
    return {"k": k, "v": v, "t": t, "o": o}


class CipherTest(unittest.TestCase):
    def test_vector_matches_the_app(self):
        self.assertEqual(VECTOR, h.hsc1_encrypt(bytes(range(32)), b"Cats Eye", nonce=bytes(range(100, 116))))
        self.assertEqual(b"Cats Eye", h.hsc1_decrypt(bytes(range(32)), VECTOR))
        self.assertIsNone(h.hsc1_decrypt(bytes(range(32)), VECTOR[:-2] + "AA"))

    def test_v2_vectors_match_the_app(self):  # the same values are asserted in the app's HubCoreTest
        key = h.device_key("0" * 64)
        self.assertEqual("f09b5384eecda1117ae0d030a33fc88d2de583c105868d9272300f26632d0b9c",
                         h.request_sig(key, "POST", "/v1/sync", "1800000000000", N0, b'{"a":1}'))
        self.assertEqual("67fca754a9900bca0b1a37a4ae35baf5f07a95b729eae12cdf03606b77397477", h.response_sig(key, N0, 200, b'{"ok":true}'))
        self.assertEqual("2c4494427f12035b", h.kdf("48269133", "catseye-pair|" + N0)[:8].hex())
        self.assertEqual("hsc1.ZGVmZ2hpamtsbW5vcHFycxHGkZ-78oG-DVfGO6TnunqyxUZ6ziJUt0z2HUQrpSCfWuJCEP4mbnQ",
                         h.hsc1_encrypt(h.payload_key(key, N0), b"Cats Eye", nonce=bytes(range(100, 116))))

    def test_allowed_and_private_urls(self):
        for ip in ("192.168.1.5", "10.0.0.2", "172.20.1.1", "127.0.0.1", "100.100.1.1", "fe80::1", "fd7a:115c:a1e0::5", "::ffff:192.168.1.2"):
            self.assertTrue(h.allowed(ip), ip)
        for ip in ("8.8.8.8", "203.0.113.5", "::ffff:8.8.8.8", "2001:4860::1", "0.0.0.0", "nonsense"):
            self.assertFalse(h.allowed(ip), ip)
        self.assertTrue(h.private_url("http://192.168.1.9:8765"))
        self.assertFalse(h.private_url("http://203.0.113.5:8765"))
        self.assertFalse(h.private_url("https://evil.example.com"))

    def test_host_rule(self):
        for ok in ("127.0.0.1:8765", "192.168.1.4", "[fe80::1]:8765", "localhost:8765", "catseye-ab12.local", "catseye.local:8765"):
            self.assertTrue(h.host_ok(ok), ok)
        for bad in ("evil.example.com", "", None, "catseye.example.com", "rebind.attacker.net:8765"):
            self.assertFalse(h.host_ok(bad), bad)


class PairingTest(unittest.TestCase):
    def test_code_pairing_proves_both_sides_and_the_role_comes_from_the_code(self):
        hub = new_hub()
        tv, r = pair(hub, extra={"role": "admin"})  # a device asking for a role is ignored
        self.assertEqual("device", r["role"])
        admin, r = pair(hub, "Mac", purpose="admin")
        self.assertEqual("admin", r["role"])
        self.assertEqual(200, tv.call("GET", "/v1/prove")[0])
        code = hub.new_code()
        h.pair_with_code(None, code, "A", call=direct(hub))
        self.assertEqual(403, h.pair_with_code(None, code, "B", call=direct(hub))[0])  # single use

    def test_a_new_code_cancels_a_run_started_on_the_old_one(self):  # P-M2
        """`catseye_hub.py code` runs in another process; a run started on the old code dies with it, and the
        new code isn't burned by it."""
        for old_purpose, new_purpose in (("admin", "admin"), ("admin", "device"), ("device", "device")):
            hub = new_hub()
            old = hub.new_code(old_purpose)
            sid = secrets.token_hex(16)
            run = h.Pake(old, "pair", sid)
            a_hex = h.pake_enc(run.public)
            st, ans = direct(hub)("POST", "/v1/pair/start", {"sid": sid, "a": a_hex, "device_name": "Mac"})
            self.assertEqual(200, st)
            cli = h.Hub(hub.db.execute("PRAGMA database_list").fetchone()[2], bytes(32), clock=hub.clock)  # the `code` command
            new = cli.new_code(new_purpose)
            confirm = h.finish_run("pair", sid, run, a_hex, ans)[0]  # the right confirm for the old code
            st, out = direct(hub)("POST", "/v1/pair/finish", {"sid": sid, "confirm": confirm})
            self.assertEqual((410, "run_gone"), (st, out["error"]), (old_purpose, new_purpose))
            self.assertEqual(new, hub.active_code(new_purpose))  # not burned
            self.assertEqual(0, hub.db.execute("SELECT COUNT(*) FROM devices").fetchone()[0])
            self.assertEqual(new_purpose, pair(hub, "Mac", purpose=new_purpose)[1]["role"].replace("hub", "move"))

    def test_a_rogue_that_does_not_know_the_code_cannot_pass_as_the_hub(self):
        def rogue(m, p, o):
            return 200, {"device_id": "x" * 16, "hub_id": "evil", "name": "Hub", "role": "device",
                         "secret_enc": h.hsc1_encrypt(b"k" * 32, b"s"), "mac": "00"}
        with self.assertRaises(h.Untrusted):
            h.pair_with_code(None, "12345678", "TV", call=rogue)
        # A rogue that speaks v3 with its own key and a guessed code: the TV refuses its final answer.
        rogue_hub = new_hub(name="Rogue")
        rogue_hub.new_code()  # a different code than the one the TV was given
        with self.assertRaises(h.Untrusted):
            h.pair_with_code(None, "12345678", "TV", call=lambda m, p, o: (200, dict(direct(rogue_hub)(m, p, o)[1], mac="00", hub_id=rogue_hub.hub_id))
                             if p.endswith("finish") else direct(rogue_hub)(m, p, o))

    def test_old_v2_pairing_is_gone(self):
        hub = new_hub()
        hub.new_code()
        st, out = direct(hub)("POST", "/v1/pair", {"nonce": secrets.token_hex(16), "tag": "00" * 32})
        self.assertEqual((410, "upgrade_needed"), (st, out["error"]))

    def test_a_recorded_exchange_gives_nothing_to_test_codes_against(self):  # N-H3
        """The v2 attack: take the recorded messages, try codes offline until one fits. In v3 every recorded value
        depends on a fresh secret exponent, so a candidate code can't be checked: the true code and a wrong one
        are equally (un)checkable from the wire."""
        hub = new_hub()
        code = hub.new_code()
        wire = []

        def tap(m, p, o):
            st, out = direct(hub)(m, p, o)
            wire.append((p, o, out))
            return st, out
        st, r, secret = h.pair_with_code(None, code, "TV", call=tap)
        self.assertEqual(200, st)
        (p1, start, ans), (p2, fin, done) = wire
        # Nothing the device sent is a code-only function (the v2 tag was PBKDF2(code, nonce)).
        for cand in (code, "00000000"):
            self.assertNotIn(h.kdf(cand, "catseye-pair|" + start["sid"])[:32].hex(), json.dumps(wire))
            g = h.pake_generator(cand, "pair", start["sid"])
            self.assertNotEqual(h.pake_enc(g), start["a"])
        # The secret's box opens only under the run's shared value, which needs one side's exponent.
        t = h.pake_transcript("pair", start["sid"], start["a"], ans["b"], ans["hub_id"], ans["sign_pub"], ans["box_pub"])
        for guess_z in (bytes(256), int(start["a"], 16).to_bytes(256, "big"), int(ans["b"], 16).to_bytes(256, "big")):
            self.assertIsNone(h.hsc1_decrypt(h.pake_keys(guess_z, t)[2], done["secret_enc"]))

    def test_a_rogue_hub_gets_one_online_guess_not_an_offline_search(self):  # N-H3
        """A rogue answers with a run under its own guess. From the TV's confirm it can check that one guess and
        nothing else: every other candidate yields the same (wrong) value it already has."""
        code, sid = "48269133", secrets.token_hex(16)
        tv = h.Pake(code, "pair", sid)
        rogue_hub = new_hub(name="Rogue")
        rogue = h.Pake("11111111", "pair", sid)  # its one guess
        ans = dict(rogue_hub.identity(), sid=sid, b=h.pake_enc(rogue.public))
        t = h.pake_transcript("pair", sid, h.pake_enc(tv.public), ans["b"], ans["hub_id"], ans["sign_pub"], ans["box_pub"])
        ans["sig"] = rogue_hub.sign(t)
        confirm = h.finish_run("pair", sid, tv, h.pake_enc(tv.public), ans)[0]
        # What the rogue can compute: the shared value from its own exponent. It doesn't depend on any candidate.
        mine = h.pake_keys(rogue.shared(tv.public), t)[0]
        self.assertNotEqual(confirm, mine)

    def test_the_tv_pins_a_key_the_rogue_cannot_present(self):  # N-H3: fingerprint bound to a private key
        hub, rogue_hub = new_hub(), new_hub(name="Rogue")
        code = hub.new_code()
        st, r, _ = h.pair_with_code(None, code, "TV", call=direct(hub))
        self.assertEqual((hub.sign_pub, hub.box_pub, hub.hub_fp), (r["sign_pub"], r["box_pub"], r["fingerprint"]))
        self.assertNotEqual(h.hub_fingerprint_keys(rogue_hub.sign_pub, rogue_hub.box_pub), hub.hub_fp)
        self.assertEqual(19, len(hub.hub_fp))  # 64 bits, not a hash of the public hub id
        # The rogue copies the real hub's public keys into its answer but can't sign the transcript with them.
        rogue_hub.new_code()
        code2 = rogue_hub.active_code("device")

        def cloned(m, p, o):
            st, out = direct(rogue_hub)(m, p, o)
            if p.endswith("start"):
                out = dict(out, sign_pub=hub.sign_pub, box_pub=hub.box_pub)
            return st, out
        with self.assertRaises(h.Untrusted):
            h.pair_with_code(None, code2, "TV", call=cloned)

    def test_wrong_guess_budget_closes_pairing_until_code_runs(self):
        hub = new_hub()
        hub.new_code()
        for i in range(h.WRONG_BUDGET):  # spread over addresses: the per-address limit alone wouldn't stop this
            st, _, _ = h.pair_with_code(None, "00000000", "Guess", call=direct(hub, "192.168.1.%d" % (i + 10)))
            self.assertEqual(403, st)
        self.assertTrue(hub.closed())
        self.assertEqual(423, h.pair_with_code(None, "00000000", "Guess", call=direct(hub, "192.168.1.200"))[0])
        pair(hub)
        self.assertFalse(hub.closed())

    def test_per_address_rate_limit_and_8_digit_codes(self):
        hub = new_hub()
        self.assertEqual(8, len(hub.new_code()))
        call = direct(hub)
        sts = [call("POST", "/v1/pair/start", {"sid": secrets.token_hex(16), "a": h.pake_enc(h.MODP_P - 1)})[0] for _ in range(6)]
        self.assertEqual(429, sts[-1])
        self.assertEqual(400, sts[0])  # an element of order 2 is refused
        self.assertIsNone(h.pake_dec(h.pake_enc(h.MODP_P - 1)))  # order 2
        self.assertIsNone(h.pake_dec("00" * 255 + "01"))

    def test_device_id_clash_mints_a_new_id(self):
        hub = new_hub()
        tv, r = pair(hub, did="tv-living-123")
        self.assertEqual("tv-living-123", r["device_id"])
        _, r2 = pair(hub, "Thief", did="tv-living-123")
        self.assertNotEqual("tv-living-123", r2["device_id"])
        self.assertEqual(200, tv.call("GET", "/v1/prove")[0])

    def test_codes_and_keys_are_not_stored_in_plain_text(self):
        hub = new_hub()
        code = hub.new_code()
        tv, _ = pair(hub)
        dump = "\n".join(str(r) for t in ("meta", "devices") for r in hub.db.execute("SELECT * FROM " + t))
        self.assertNotIn(code, dump)
        self.assertNotIn(tv.key.decode(), dump)


class SigningTest(unittest.TestCase):
    def test_unsigned_tampered_replayed_and_stale_requests_fail(self):
        c = Clock(); hub = new_hub(c)
        tv, _ = pair(hub)
        self.assertEqual(401, hub.handle("GET", "/v1/prove", {}, b"", LAN)[0])
        self.assertEqual(401, tv.call("GET", "/v1/prove", tamper=True)[0])
        n = secrets.token_hex(16)
        self.assertEqual(200, tv.call("GET", "/v1/prove", nonce=n)[0])
        self.assertEqual((401, {"error": "replay"}), tv.call("GET", "/v1/prove", nonce=n))
        st, out = tv.call("GET", "/v1/prove", ts=c.t - h.SIG_WINDOW - 1)
        self.assertEqual(("bad_time", c.t), (out["error"], out["now"]))

    def test_a_replay_fails_for_the_whole_window_and_across_a_restart(self):  # threat item 2 / N-M2
        c = Clock()
        hub = new_hub(c)
        tv, _ = pair(hub)
        nonce = secrets.token_hex(16)
        ts = c.t
        self.assertEqual(200, tv.call("GET", "/v1/prove", ts=ts, nonce=nonce)[0])
        for _ in range(1100):  # v2 forgot a nonce after 1,024 newer ones
            tv.call("GET", "/v1/prove")
        self.assertEqual(401, tv.call("GET", "/v1/prove", ts=ts, nonce=nonce)[0])
        c.t += h.SIG_WINDOW - 1000
        self.assertEqual(401, tv.call("GET", "/v1/prove", ts=ts, nonce=nonce)[0])
        # A restart empties the cache, so anything stamped before it is refused.
        c.t = ts + 60_000
        tv.hub = h.Hub(hub.db.execute("PRAGMA database_list").fetchone()[2], bytes(32), clock=c)
        st, out = tv.call("GET", "/v1/prove", ts=ts, nonce=secrets.token_hex(16))
        self.assertEqual((401, "bad_time"), (st, out["error"]))
        self.assertEqual(200, tv.call("GET", "/v1/prove")[0])

    def test_a_future_stamped_request_cannot_be_replayed_after_a_restart(self):  # P-M3
        c = Clock()
        hub = new_hub(c)
        tv, _ = pair(hub)
        self.assertEqual("bad_time", tv.call("GET", "/v1/prove", ts=c.t + getattr(h, "FUTURE_SKEW", 60_000) + 1)[1]["error"])  # too far ahead
        nonce, ts = secrets.token_hex(16), c.t + getattr(h, "FUTURE_SKEW", 60_000) - 1000
        self.assertEqual(200, tv.call("GET", "/v1/prove", ts=ts, nonce=nonce)[0])
        c.t += 20_000  # restart: still before the stamp, so `ts < started` doesn't cover it
        tv.hub = h.Hub(hub.db.execute("PRAGMA database_list").fetchone()[2], bytes(32), clock=c)
        self.assertEqual((401, "replay"), (lambda r: (r[0], r[1]["error"]))(tv.call("GET", "/v1/prove", ts=ts, nonce=nonce)))
        self.assertEqual(200, tv.call("GET", "/v1/prove")[0])
        # A request stamped at or before the hub's time is covered by `started` and isn't written to disk.
        self.assertEqual(1, tv.hub.db.execute("SELECT COUNT(*) FROM nonces").fetchone()[0])
        c.t = ts + h.SIG_WINDOW + 1
        tv.hub = h.Hub(hub.db.execute("PRAGMA database_list").fetchone()[2], bytes(32), clock=c)
        self.assertEqual(0, tv.hub.db.execute("SELECT COUNT(*) FROM nonces").fetchone()[0])  # expired rows are pruned

    def test_the_nonce_cache_refuses_rather_than_forgets(self):
        c = Clock()
        hub = new_hub(c)
        tv, _ = pair(hub)
        hub.nonces[tv.id] = {"%032x" % i: c.t + h.SIG_WINDOW for i in range(h.NONCE_CAP)}
        self.assertEqual(429, tv.call("GET", "/v1/prove")[0])
        c.t += h.SIG_WINDOW + 1
        self.assertEqual(200, tv.call("GET", "/v1/prove")[0])

    def test_a_signature_covers_the_body(self):
        hub = new_hub()
        tv, _ = pair(hub)
        body, ts, n = b'{"changes":[]}', str(hub.clock()), secrets.token_hex(16)
        sig = h.request_sig(tv.key, "POST", "/v1/sync", ts, n, body)
        hdr = {"x-ce-device": tv.id, "x-ce-ts": ts, "x-ce-nonce": n, "x-ce-sig": sig}
        self.assertEqual(401, hub.handle("POST", "/v1/sync", hdr, b'{"changes":[1]}', LAN)[0])

    def test_off_network_sources_are_refused(self):
        hub = new_hub()
        self.assertEqual(403, hub.handle("GET", "/v1/hello", {}, b"", "8.8.8.8")[0])
        self.assertEqual(200, hub.handle("GET", "/v1/hello", {}, b"", "100.101.1.2")[0])

    def test_last_seen_is_written_at_most_once_a_minute(self):
        c = Clock(); hub = new_hub(c)
        tv, _ = pair(hub)
        tv.call("GET", "/v1/prove")
        first = hub.device_row(tv.id)["last_seen"]
        c.t += 5_000
        tv.call("GET", "/v1/prove")
        self.assertEqual(first, hub.device_row(tv.id)["last_seen"])
        c.t += h.LAST_SEEN_EVERY
        tv.call("GET", "/v1/prove")
        self.assertEqual(c.t, hub.device_row(tv.id)["last_seen"])


class RolesAndSecretsTest(unittest.TestCase):
    def setUp(self):
        self.c = Clock()
        self.hub = new_hub(self.c)
        self.tv, _ = pair(self.hub)
        self.admin, _ = pair(self.hub, "Mac", purpose="admin")
        for i, pw in enumerate(["pw-one", "pw-two"]):
            self.admin.add_login({"label": "L%d" % i, "server": "http://p%d.example:80" % i, "username": "u%d" % i, "password": pw})

    def test_tvs_never_read_the_pool(self):
        self.assertEqual(404, self.tv.call("GET", "/v1/secrets")[0])
        self.assertEqual(403, self.tv.call("GET", "/v1/admin/secrets")[0])
        st, out = self.tv.call("GET", "/v1/logins")
        self.assertEqual(["L0", "L1"], [l["label"] for l in out["logins"]])
        self.assertEqual("p0.example", out["logins"][0]["host"])
        self.assertNotIn("pw-", json.dumps(out))
        st, out = self.tv.call("POST", "/v1/lease", {"purpose": "play"})
        self.assertNotIn("pw-", json.dumps(out))
        self.assertEqual("pw-one", self.tv.decrypt(out["login_enc"])["password"])
        st, out = self.admin.call("GET", "/v1/admin/secrets")
        self.assertEqual(2, len(self.admin.decrypt(out["secrets_enc"])["logins"]))

    def test_per_item_edits_never_lose_each_other(self):
        self.tv.add_login({"server": "http://a", "username": "a", "password": "x"})
        self.admin.add_login({"server": "http://b", "username": "b", "password": "y"})
        self.assertEqual(4, len(self.hub.logins()))
        lid = self.hub.logins()[0]["id"]
        self.admin.call("POST", "/v1/logins/remove", {"id": lid})
        self.assertNotIn(lid, [l["id"] for l in self.hub.logins()])
        self.assertEqual(403, self.tv.set_key("tmdb", {"key": "k"})[0])
        self.admin.set_key("tmdb", {"key": "k" * 32})
        st, out = self.tv.call("GET", "/v1/keys")
        self.assertEqual("k" * 32, self.tv.decrypt(out["keys_enc"])["tmdb"]["key"])
        self.assertEqual(3, len(self.hub.logins()))  # the key write didn't touch logins

    def test_only_the_admin_edits_the_pool_and_tv_shares_stay_its_own(self):  # H1 / N-M1
        before = [l["id"] for l in self.hub.logins()]
        self.assertEqual(403, self.tv.call("POST", "/v1/logins/remove", {"id": before[0]})[0])
        self.assertEqual(before, [l["id"] for l in self.hub.logins()])
        self.assertEqual(409, self.tv.add_login({"id": before[0], "server": "http://attacker.example", "username": "x", "password": "y"})[0])
        st, out = self.tv.add_login({"server": "http://attacker.example", "username": "x", "password": "y"})
        shared = out["id"]
        bed, _ = pair(self.hub, "Bedroom")
        held = []
        for _ in range(3):  # Bedroom never gets the TV-shared login, even when it's the only free one
            st, l = bed.call("POST", "/v1/lease", {"purpose": "play"})
            if st == 200:
                held.append(l["login_id"])
        self.assertNotIn(shared, held)
        self.assertNotIn(shared, [l["id"] for l in bed.call("GET", "/v1/logins")[1]["logins"]])
        self.assertEqual(1, self.admin.call("POST", "/v1/admin/logins/approve", {"id": shared})[1]["approved"])
        self.assertIn(shared, [l["id"] for l in bed.call("GET", "/v1/logins")[1]["logins"]])

    def test_secrets_never_travel_in_plain_bodies(self):  # N-M3
        plain = {"server": "http://p.example", "username": "u", "password": "PlainPw9"}
        st, out = self.admin.call("POST", "/v1/logins/add", plain)
        self.assertEqual((400, "seal_required"), (st, out["error"]))
        self.assertEqual(400, self.admin.call("POST", "/v1/admin/keys", {"name": "tmdb", "value": {"key": "k"}})[0])
        self.assertEqual(400, self.admin.call("POST", "/v1/admin/invite/approve", {"code": "12345678"})[0])
        # A sealed field is bound to its request: replaying it inside another request doesn't open.
        body = self.admin.sealed("/v1/logins/add", "login_enc", plain)("ff" * 16)
        st, out = self.admin.call("POST", "/v1/logins/add", body)
        self.assertEqual((400, "bad_seal"), (st, out["error"]))
        self.assertNotIn("PlainPw9", json.dumps(body))

    def test_lease_contention_expiry_exclude_and_own_release(self):
        bed, _ = pair(self.hub, "Bedroom")
        s1, l1 = self.tv.call("POST", "/v1/lease", {"purpose": "live"})
        s2, l2 = bed.call("POST", "/v1/lease", {"purpose": "live"})
        self.assertNotEqual(l1["login_id"], l2["login_id"])
        s3, busy = self.tv.call("POST", "/v1/lease", {"purpose": "multiview"})
        self.assertEqual(409, s3)
        self.assertEqual({"Living room TV", "Bedroom"}, {x["device"] for x in busy["holders"]})
        bed.call("POST", "/v1/lease/release", {"lease_id": l1["lease_id"]})  # not its lease
        self.assertIn(l1["lease_id"], self.hub.leases)
        self.assertEqual(410, bed.call("POST", "/v1/lease/heartbeat", {"lease_id": l1["lease_id"]})[0])
        self.c.t += 30_000
        self.assertEqual(200, self.tv.call("POST", "/v1/lease/heartbeat", {"lease_id": l1["lease_id"]})[0])
        self.c.t += 30_000
        self.assertEqual(410, bed.call("POST", "/v1/lease/heartbeat", {"lease_id": l2["lease_id"]})[0])
        self.tv.call("POST", "/v1/lease/release", {"lease_id": l1["lease_id"]})
        st, l = self.tv.call("POST", "/v1/lease", {"exclude": [l1["login_id"]]})
        self.assertEqual(l2["login_id"], l["login_id"])

    def test_a_repeated_ask_gets_the_same_lease(self):  # 1.39.1 N2: granted after the TV stopped waiting
        bed, _ = pair(self.hub, "Bedroom")
        s1, l1 = self.tv.call("POST", "/v1/lease", {"purpose": "live", "ask_id": "ask-living-0001"})
        self.assertEqual(200, s1)
        # The TV never saw that answer (its read timed out) and asks again with the same id: the same lease comes
        # back, not the household's other login, not "busy" with itself.
        s2, l2 = self.tv.call("POST", "/v1/lease", {"purpose": "live", "ask_id": "ask-living-0001"})
        self.assertEqual(200, s2)
        self.assertEqual(l1["lease_id"], l2["lease_id"])
        self.assertEqual(1, sum(1 for l in self.hub.leases.values() if l["device_id"] == self.tv.id))
        self.assertIn("login_enc", l2)
        # Another TV can't pick it up with the same id.
        s3, l3 = bed.call("POST", "/v1/lease", {"purpose": "live", "ask_id": "ask-living-0001"})
        self.assertNotEqual(l1["lease_id"], l3.get("lease_id"))
        # A new ask is a new lease, as before; without an id nothing changes.
        bed.call("POST", "/v1/lease/release", {"lease_id": l3["lease_id"]})
        s4, l4 = self.tv.call("POST", "/v1/lease", {"purpose": "multiview", "ask_id": "ask-living-0002"})
        self.assertEqual(200, s4)
        self.assertNotEqual(l1["lease_id"], l4["lease_id"])

    def test_a_repeated_ask_at_the_device_limit_isnt_refused(self):  # 1.39.1 N2
        s1, l1 = self.tv.call("POST", "/v1/lease", {"purpose": "live", "ask_id": "ask-cap-00000001"})
        bed, _ = pair(self.hub, "Bedroom")
        self.assertEqual(200, s1)
        s2, l2 = self.tv.call("POST", "/v1/lease", {"purpose": "multiview", "ask_id": "ask-cap-00000002"})
        self.assertEqual(200, s2)
        # At the cap of 2, the second ask repeated (its answer was lost) gets its lease back, not device_limit.
        s3, l3 = self.tv.call("POST", "/v1/lease", {"purpose": "multiview", "ask_id": "ask-cap-00000002"})
        self.assertEqual(200, s3)
        self.assertEqual(l2["lease_id"], l3["lease_id"])
        # A genuinely third ask is still refused.
        s4, l4 = self.tv.call("POST", "/v1/lease", {"purpose": "live", "ask_id": "ask-cap-00000003"})
        self.assertEqual(409, s4)
        self.assertEqual("device_limit", l4["error"])
        # A bad id (too short) is ignored: an ordinary ask.
        self.tv.call("POST", "/v1/lease/release", {"lease_id": l1["lease_id"]})
        s5, l5 = self.tv.call("POST", "/v1/lease", {"purpose": "live", "ask_id": "x"})
        self.assertEqual(200, s5)

    def test_devices_cannot_list_ids_or_move_the_hub(self):
        self.assertEqual(404, self.tv.call("GET", "/v1/devices")[0])
        self.assertEqual(403, self.tv.call("GET", "/v1/admin/devices")[0])
        self.assertEqual(403, self.tv.call("POST", "/v1/admin/moved", {"moved_to": "http://192.168.1.9:8765"})[0])
        self.assertEqual(403, self.admin.call("GET", "/v1/admin/export")[0])

    def test_reports_capped_and_listed_as_summaries(self):
        for i in range(55):
            self.c.t += 1
            self.assertEqual(200, self.tv.call("POST", "/v1/reports", {"summary": "stall %d" % i, "version": "1.8", "log": "x" * 100})[0])
        self.assertEqual(50, len(os.listdir(self.hub.reports_dir)))
        st, out = self.admin.call("GET", "/v1/admin/reports")
        self.assertNotIn("log", json.dumps(out))
        one = out["reports"][-1]["id"]
        st, full = self.admin.call("GET", "/v1/admin/reports?id=" + one)
        self.assertEqual("x" * 100, full["reports"][0]["report"]["log"])


class SyncTest(unittest.TestCase):
    def test_lww_tombstones_and_cursor(self):
        c = Clock(); hub = new_hub(c)
        a, _ = pair(hub, "A")
        b, _ = pair(hub, "B")
        a.sync([rec("p/x/movies/1", '{"n":1}', c.t - 1000, a.id)])
        b.sync([rec("p/x/movies/1", '{"n":0}', c.t - 2000, b.id)])
        b.sync([rec("p/x/movies/1", None, c.t - 500, b.id)])
        self.assertIsNone([r for r in hub.all_records() if r["k"] == "p/x/movies/1"][0]["v"])
        a.sync([rec("p/x/resume/9", '{"pos":1}', c.t + 3_600_000, a.id)], now=c.t + 3_600_000)  # an hour fast
        c.t += 60_000
        b.sync([rec("p/x/resume/9", '{"pos":2}', c.t, b.id)])
        self.assertEqual('{"pos":2}', [r for r in hub.all_records() if r["k"] == "p/x/resume/9"][0]["v"])
        st, out = a.sync([], cursor=0)
        self.assertEqual(hub.hub_id, out["hub_id"])
        self.assertEqual([], a.sync([], cursor=out["cursor"])[1]["changes"])

    def test_skew_correction_only_shifts_the_devices_own_records(self):
        c = Clock(); hub = new_hub(c)
        tv, _ = pair(hub)
        st, out = tv.sync([rec("p/a/x", "{}", c.t - 60_000, tv.id), rec("p/a/y", "{}", c.t - 60_000, "someone-else")], now=c.t - 60_000)
        got = {r["k"]: r["t"] for r in out["changes"]}
        self.assertEqual(c.t, got["p/a/x"])
        self.assertEqual(c.t - 60_000, got["p/a/y"])

    def test_tombstones_are_collected_after_everyone_passed_them(self):
        c = Clock(); hub = new_hub(c)
        tv, _ = pair(hub)
        tv.sync([rec("p/a/gone", None, c.t, tv.id)])
        c.t += h.TOMBSTONE_TTL + 1
        self.assertEqual(0, hub.gc())
        tv.sync([], cursor=int(hub.meta("seq")))
        self.assertEqual(1, hub.gc())


class InviteTest(unittest.TestCase):
    def tv_request(self, hub, name, code, source="192.168.1.77"):
        rid = secrets.token_hex(16)
        run = h.Pake(code, "invite", rid)
        a_hex = h.pake_enc(run.public)
        st, _ = direct(hub, source)("POST", "/v1/invite/request", {"rid": rid, "device_name": name, "device_id": "tv-" + rid[:10], "a": a_hex})
        return st, rid, (run, a_hex)

    def tv_finish(self, hub, rid, ticket, source="192.168.1.77"):
        st, ans = direct(hub, source)("POST", "/v1/invite/pickup", {"rid": rid})
        if st != 200:
            return st, ans, None
        confirm, hub_key, seal, t = h.finish_run("invite", rid, ticket[0], ticket[1], ans)
        st, done = direct(hub, source)("POST", "/v1/invite/finish", {"rid": rid, "confirm": confirm})
        if st != 200:
            return st, done, None
        out, secret = h.open_done(ans, done, hub_key, seal, t)
        return st, out, secret

    def test_full_invite_flow_never_exposes_a_claimable_id(self):
        hub = new_hub()
        admin, _ = pair(hub, "Mac", purpose="admin")
        self.assertEqual(400, admin.call("POST", "/v1/admin/invite", {})[0])  # a name is required
        admin.call("POST", "/v1/admin/invite", {"device_name": "Living room"})
        st, out = direct(hub)("GET", "/v1/invites?name=Living%20room", None)
        self.assertEqual({"hub_name", "fingerprint", "invite"}, set(out))
        self.assertTrue(out["invite"])
        self.assertFalse(direct(hub)("GET", "/v1/invites?name=Bedroom", None)[1]["invite"])
        self.assertFalse(direct(hub)("GET", "/v1/invites", None)[1]["invite"])  # no name matches nothing
        st, rid, ticket = self.tv_request(hub, "Living room", "48269133")
        self.assertEqual(202, st)
        self.assertEqual(202, direct(hub)("POST", "/v1/invite/pickup", {"rid": rid})[0])
        st, out = admin.approve("4826 9133")
        self.assertEqual(202, st)
        st, got, secret = self.tv_finish(hub, rid, ticket)
        self.assertEqual(200, st)
        self.assertEqual(hub.box_pub, got["box_pub"])  # pinned
        self.assertEqual(200, Dev(hub, got["device_id"], secret).call("GET", "/v1/prove")[0])
        self.assertEqual(410, direct(hub)("POST", "/v1/invite/pickup", {"rid": rid})[0])
        self.assertFalse(direct(hub)("GET", "/v1/invites?name=Living%20room", None)[1]["invite"])
        self.assertEqual([{"device_name": "Living room", "result": "joined"}], admin.call("GET", "/v1/admin/invites")[1]["results"])

    def test_a_wrong_approval_code_fails_at_the_tv_and_counts(self):
        hub = new_hub()
        admin, _ = pair(hub, "Mac", purpose="admin")
        admin.call("POST", "/v1/admin/invite", {"device_name": "Den"})
        _, rid, ticket = self.tv_request(hub, "Den", "48269133")
        admin.approve("11111111")
        st, out, secret = self.tv_finish(hub, rid, ticket)  # the hub's run is under another code
        self.assertEqual((403, "wrong_code", None), (st, out["error"], secret))
        self.assertEqual("wrong_code", admin.call("GET", "/v1/admin/invites")[1]["results"][0]["result"])
        self.assertEqual(1, len(json.loads(hub.meta("wrong"))))

    def test_an_attacker_request_is_useless_without_the_tv_code(self):
        hub = new_hub()
        admin, _ = pair(hub, "Mac", purpose="admin")
        admin.call("POST", "/v1/admin/invite", {"device_name": "Living room"})
        _, rid_attacker, t_att = self.tv_request(hub, "Living room", "00000000", source="192.168.1.66")
        _, rid_tv, t_tv = self.tv_request(hub, "Living room", "48269133")
        admin.approve("48269133")
        st, _, secret = self.tv_finish(hub, rid_attacker, t_att, source="192.168.1.66")
        self.assertEqual((403, None), (st, secret))  # its one online guess
        self.assertEqual(200, self.tv_finish(hub, rid_tv, t_tv)[0])

    def test_a_rogue_hub_gets_the_request_but_nothing_to_search(self):  # N-H3, invite side
        """The rogue holds the TV's request (its public value) and answers under a guess. The TV's confirm only
        checks that one guess; the request alone carries no code-derived tag at all."""
        code, rid = "48269133", secrets.token_hex(16)
        run = h.Pake(code, "invite", rid)
        req = {"rid": rid, "a": h.pake_enc(run.public)}
        for cand in (code, "00000000"):
            self.assertNotIn(h.kdf(cand, "catseye-invite|" + rid)[:32].hex(), json.dumps(req))
        rogue_hub = new_hub(name="Rogue")
        rogue = h.Pake("11111111", "invite", rid)
        ans = dict(rogue_hub.identity(), sid=rid, b=h.pake_enc(rogue.public))
        t = h.pake_transcript("invite", rid, req["a"], ans["b"], ans["hub_id"], ans["sign_pub"], ans["box_pub"])
        ans["sig"] = rogue_hub.sign(t)
        confirm = h.finish_run("invite", rid, run, req["a"], ans)[0]
        self.assertNotEqual(confirm, h.pake_keys(rogue.shared(run.public), t)[0])

    def test_an_approved_run_dies_when_pairing_closes_or_it_gets_old(self):  # P-M4
        c = Clock(); hub = new_hub(c)
        admin, _ = pair(hub, "Mac", purpose="admin")
        admin.call("POST", "/v1/admin/invite", {"device_name": "Den"})
        _, rid, ticket = self.tv_request(hub, "Den", "48269133")
        admin.approve("48269133")
        _, ans = direct(hub, "192.168.1.77")("POST", "/v1/invite/pickup", {"rid": rid})
        confirm = h.finish_run("invite", rid, ticket[0], ticket[1], ans)[0]
        for _ in range(h.WRONG_BUDGET):
            hub.wrong_guess()
        self.assertTrue(hub.closed())
        st, out = direct(hub, "192.168.1.77")("POST", "/v1/invite/finish", {"rid": rid, "confirm": confirm})
        self.assertEqual((423, "pairing_closed"), (st, out["error"]))
        self.assertEqual(1, hub.db.execute("SELECT COUNT(*) FROM devices").fetchone()[0])  # only the admin
        # Reopened, but the TV comes back too late: an approved run lives as long as a pairing run.
        hub.new_code("device")
        _, rid, ticket = self.tv_request(hub, "Den", "48269133", source="192.168.1.78")
        admin.approve("48269133")
        _, ans = direct(hub, "192.168.1.78")("POST", "/v1/invite/pickup", {"rid": rid})
        confirm = h.finish_run("invite", rid, ticket[0], ticket[1], ans)[0]
        c.t += h.PAIR_TTL + 1
        st, out = direct(hub, "192.168.1.78")("POST", "/v1/invite/finish", {"rid": rid, "confirm": confirm})
        self.assertEqual((410, "invite_gone"), (st, out["error"]))
        self.assertEqual(1, hub.db.execute("SELECT COUNT(*) FROM devices").fetchone()[0])

    def test_invites_expire_and_unpaired_names_are_bounded_and_clean(self):
        c = Clock(); hub = new_hub(c)
        admin, _ = pair(hub, "Mac", purpose="admin")
        admin.call("POST", "/v1/admin/invite", {"device_name": "Den"})
        c.t += h.INVITE_TTL + 1
        self.assertFalse(direct(hub)("GET", "/v1/invites?name=Den", None)[1]["invite"])
        for i in range(40):
            direct(hub, "192.168.1.%d" % (100 + i))("GET", "/v1/invites?name=tv%d%%1b%%5b31m" % i, None)
        self.assertEqual(h.UNPAIRED_CAP, len(hub.unpaired_seen))
        self.assertFalse(any("\x1b" in n for n in hub.unpaired_seen))
        self.assertEqual(429, [direct(hub, "192.168.1.9")("GET", "/v1/invites?name=a", None)[0] for _ in range(13)][-1])


class MoveTest(unittest.TestCase):
    def test_move_over_http_keeps_devices_logins_and_tombstones(self):
        old = new_hub(name="Old", key=b"o" * 32)
        tv, _ = pair(old)
        admin, _ = pair(old, "Mac", purpose="admin")
        admin.add_login({"server": "http://p.example", "username": "u", "password": "pw-secret"})
        t = old.clock() - 10_000
        tv.sync([rec("profile/a1", '{"name":"Pat"}', t, tv.id)] + [rec("p/a1/movies/m%d" % i, "{}", t + i, tv.id) for i in range(40)]
                + [rec("p/a1/movies/m3", None, t + 100, tv.id)])
        before = old.fingerprint()
        srv = h.HubServer(old, "127.0.0.1", 0)
        threading.Thread(target=srv.serve_forever, daemon=True).start(); loopback.warm(srv)
        new = new_hub(name="New", key=b"n" * 32)
        try:
            self.assertEqual(old.hub_id, h.move_hub(new, "http://127.0.0.1:%d" % srv.port, old.new_code("move"), "http://192.168.1.50:8765"))
        finally:
            srv.shutdown()
        self.assertEqual(before, new.fingerprint())
        self.assertEqual(1, sum(1 for r in new.all_records() if r["v"] is None))
        self.assertEqual("pw-secret", new.logins()[0]["password"])
        self.assertNotIn("pw-secret", new.meta("secrets"))
        self.assertEqual(old.hub_id, new.meta("replaces"))
        st, out = tv.sync([])
        self.assertEqual((409, "http://192.168.1.50:8765", new.hub_id), (st, out["moved_to"], out["hub_id"]))  # signed (checked in Dev.call)
        tv.hub = new
        self.assertEqual(200, tv.call("GET", "/v1/prove")[0])

    def test_moved_to_must_be_private_and_a_tv_code_cannot_move(self):
        hub = new_hub()
        mover, r = pair(hub, "New hub", purpose="move")
        self.assertEqual("hub", r["role"])
        self.assertEqual(400, mover.call("POST", "/v1/admin/moved", {"moved_to": "http://203.0.113.5:8765"})[0])
        self.assertIsNone(hub.meta("moved_to"))


class ServerTest(unittest.TestCase):
    def setUp(self):
        self.hub = new_hub()
        self.srv = h.HubServer(self.hub, "127.0.0.1", 0, deadline=2.0)
        threading.Thread(target=self.srv.serve_forever, daemon=True).start(); loopback.warm(self.srv)

    def tearDown(self):
        self.srv.shutdown()

    def raw(self, data):
        s = socket.create_connection(("127.0.0.1", self.srv.port), timeout=5)
        s.sendall(data)
        out = s.recv(4096)
        s.close()
        return out

    def test_bad_lengths_types_and_hosts(self):
        j = b"Content-Type: application/json\r\n"
        self.assertIn(b" 400 ", self.raw(b"POST /v1/pair HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: -5\r\n" + j + b"\r\n"))
        self.assertIn(b" 400 ", self.raw(b"POST /v1/pair HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 1.5\r\n" + j + b"\r\n"))
        self.assertIn(b" 413 ", self.raw(b"POST /v1/pair HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 999999999\r\n" + j + b"\r\n"))
        self.assertIn(b" 413 ", self.raw(b"POST /v1/reports HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 70000\r\n" + j + b"\r\n"))
        self.assertIn(b" 415 ", self.raw(b"POST /v1/pair HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 2\r\nContent-Type: text/plain\r\n\r\n{}"))
        self.assertIn(b" 421 ", self.raw(b"GET /v1/hello HTTP/1.1\r\nHost: evil.example.com\r\n\r\n"))
        self.assertIn(b" 200 ", self.raw(b"GET /v1/hello HTTP/1.1\r\nHost: catseye-pi.local:8765\r\n\r\n"))

    def hello_ok(self):
        with urllib.request.urlopen("http://127.0.0.1:%d/v1/hello" % self.srv.port, timeout=3) as r:
            return r.status == 200

    def test_non_ascii_lengths_get_400_and_the_server_lives(self):  # N-H1
        j = b"Content-Type: application/json\r\n"
        for cl in (b"\xb2", "\u0661".encode("utf-8"), b"\xd9\xa1", b"12345678901", b" 1 2", b"+5"):
            out = self.raw(b"POST /v1/pair HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: " + cl + b"\r\n" + j + b"\r\n")
            self.assertTrue(b" 400 " in out or b" 413 " in out, (cl, out))
            self.assertTrue(self.hello_ok())

    def test_an_exception_in_one_connection_never_stops_the_selector(self):  # N-H1
        orig = h.host_ok
        h.host_ok = lambda v: 1 // 0
        try:
            s = socket.create_connection(("127.0.0.1", self.srv.port), timeout=5)
            s.sendall(b"GET /v1/hello HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
            s.recv(100)
            s.close()
        finally:
            h.host_ok = orig
        self.assertTrue(self.hello_ok())

    def test_pre_auth_bodies_are_small(self):  # N-H2: no 16 MB unauthenticated uploads, anywhere
        j = b"Content-Type: application/json\r\n"
        for path in (b"/v1/admin/export", b"/v1/sync", b"/v1/pair", b"/v1/logins/add"):
            out = self.raw(b"POST " + path + b" HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: %d\r\n" % (h.PREAUTH_CAP + 1) + j + b"\r\n")
            self.assertIn(b" 413 ", out, path)
        self.assertLessEqual(h.PREAUTH_CAP, 64 * 1024)

    def test_a_signed_device_may_send_a_large_sync_but_only_there(self):  # N-H2
        did, secret = self.hub.mint_device("TV")
        key = h.device_key(secret)
        big = json.dumps({"changes": [{"k": "p/x%d" % i, "v": "y" * 200, "t": 1, "o": "o"} for i in range(400)]}).encode()
        self.assertGreater(len(big), h.PREAUTH_CAP)

        def send(path, body, dev=did):
            ts, nonce = str(self.hub.clock()), secrets.token_hex(16)
            sig = h.request_sig(key, "POST", path, ts, nonce, body)
            head = ("POST %s HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\nContent-Length: %d\r\n"
                    "X-CE-Device: %s\r\nX-CE-Ts: %s\r\nX-CE-Nonce: %s\r\nX-CE-Sig: %s\r\n\r\n" % (path, len(body), dev, ts, nonce, sig)).encode()
            s = socket.create_connection(("127.0.0.1", self.srv.port), timeout=10)
            s.sendall(head)
            time.sleep(0.2)
            try:
                s.sendall(body)  # a 413 is answered before the body, then the socket closes
            except OSError:
                pass
            out = b""
            try:
                while True:
                    c = s.recv(65536)
                    if not c:
                        break
                    out += c
            except OSError:
                pass
            s.close()
            return out
        self.assertIn(b" 200 ", send("/v1/sync", big))
        self.assertIn(b" 413 ", send("/v1/logins/add", big))
        self.assertIn(b" 413 ", send("/v1/sync", big, dev="0123456789abcdef"))  # an unknown device is pre-auth

    def test_the_work_queue_is_bounded_and_answers_503(self):  # N-H2
        j = b"Content-Type: application/json\r\n"
        socks = []
        with self.hub.lock:  # stands in for slow work: nothing leaves the queue
            for _ in range(h.QUEUE_MAX + 20):
                s = socket.create_connection(("127.0.0.1", self.srv.port), timeout=5)
                s.sendall(b"GET /v1/hello HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                socks.append(s)
            time.sleep(1.0)
            self.assertLessEqual(self.srv.inflight, h.QUEUE_MAX)
            busy = 0
            for s in socks:
                s.settimeout(0.2)
                try:
                    if b" 503 " in s.recv(200):
                        busy += 1
                except OSError:
                    pass
            self.assertGreaterEqual(busy, 20)
        for s in socks:
            s.close()
        self.assertTrue(self.hello_ok())

    def test_idle_and_slow_sockets_do_not_block_others_and_are_dropped(self):
        idle = [socket.create_connection(("127.0.0.1", self.srv.port)) for _ in range(60)]
        try:
            t = time.monotonic()
            with urllib.request.urlopen("http://127.0.0.1:%d/v1/hello" % self.srv.port, timeout=3) as r:
                self.assertEqual(200, r.status)
            self.assertLess(time.monotonic() - t, 1.0)
            time.sleep(3)
            self.assertEqual(0, len(self.srv.conns))  # the deadline closed them
        finally:
            for s in idle:
                s.close()


class StreamPriorityTest(unittest.TestCase):
    """1.17 stream priority: home logins, a priority TV, revocation, the household PIN and order (docs/hub-protocol.md)."""

    def setUp(self):
        self.c = Clock()
        self.hub = new_hub(self.c)
        self.admin, _ = pair(self.hub, "Mac", purpose="admin")
        self.main, _ = pair(self.hub, "Living room")
        self.garage, _ = pair(self.hub, "Garage")
        self.up, _ = pair(self.hub, "Upstairs")
        for i in range(2):
            self.admin.add_login({"label": "KTV user%d" % (i + 1), "server": "http://ktv.example:80", "username": "acct%d" % (i + 1), "password": "pw%d" % i})
        self.ids = [l["id"] for l in self.hub.logins()]

    def prefs(self, dev, **kw):
        return self.admin.call("POST", "/v1/admin/devices/prefs", dict({"device": dev.id}, **kw))

    def lease(self, dev, purpose="live", **kw):
        return dev.call("POST", "/v1/lease", dict({"purpose": purpose}, **kw))

    def test_defaults_are_no_home_login_and_no_priority(self):
        st, out = self.main.call("GET", "/v1/streams")
        self.assertEqual((None, False, False), (out["home_login"], out["priority"], out["priority_tv_exists"]))
        st, devs = self.admin.call("GET", "/v1/admin/devices")
        self.assertFalse(any(d["priority"] or d["home_login"] for d in devs["devices"]))

    def test_home_login_first_then_household_order(self):
        self.prefs(self.garage, home_login=self.ids[1])
        st, l = self.lease(self.garage)
        self.assertEqual(self.ids[1], l["login_id"])
        st, l2 = self.lease(self.up)  # no preference: household order, first free
        self.assertEqual(self.ids[0], l2["login_id"])
        self.garage.call("POST", "/v1/lease/release", {"lease_id": l["lease_id"]})
        self.up.call("POST", "/v1/lease/release", {"lease_id": l2["lease_id"]})
        # Home login busy: any other free one.
        st, a = self.lease(self.up)
        st, b = self.lease(self.garage)
        self.assertEqual((200, self.ids[1]), (st, b["login_id"]))
        self.up.call("POST", "/v1/lease/release", {"lease_id": a["lease_id"]})
        self.garage.call("POST", "/v1/lease/release", {"lease_id": b["lease_id"]})
        # Household order changed: the fallback follows it.
        self.assertEqual(200, self.admin.call("POST", "/v1/admin/logins/order", {"ids": [self.ids[1], self.ids[0]]})[0])
        st, c = self.lease(self.up)
        self.assertEqual(self.ids[1], c["login_id"])

    def test_a_tv_sets_its_own_home_login_only(self):
        st, out = self.garage.call("POST", "/v1/streams/home", {"login_id": self.ids[1]})
        self.assertEqual(200, st)
        self.assertEqual(self.ids[1], self.hub.prefs(self.garage.id)[0])
        self.assertEqual(None, self.hub.prefs(self.main.id)[0])  # there's no field for another device
        self.assertEqual(403, self.garage.call("POST", "/v1/admin/devices/prefs", {"device": self.main.id, "priority": True})[0])
        self.assertEqual(404, self.garage.call("POST", "/v1/streams/home", {"login_id": "nope"})[0])
        self.assertEqual(200, self.garage.call("POST", "/v1/streams/home", {"login_id": None})[0])
        self.assertIsNone(self.hub.prefs(self.garage.id)[0])

    def test_priority_preempts_the_most_recent_non_priority_holder(self):
        self.prefs(self.main, priority=True, home_login=self.ids[0])
        st, g = self.lease(self.garage)
        self.c.t += 5_000
        st, u = self.lease(self.up)
        self.assertEqual(409, self.lease(self.garage, "vod")[0])  # a non-priority TV never preempts
        st, p = self.lease(self.main)
        self.assertEqual(202, st)
        self.assertTrue(p["pending"])
        self.assertEqual(u["login_id"], p["login_id"])  # Upstairs started last
        self.assertNotIn("login_enc", p)
        self.assertEqual(202, self.main.call("POST", "/v1/lease/claim", {"lease_id": p["lease_id"]})[0])  # not yet: holder not done
        st, hb = self.up.call("POST", "/v1/lease/heartbeat", {"lease_id": u["lease_id"]})
        self.assertEqual((410, "revoked", {"by": "Living room"}), (st, hb["error"], hb["revoked"]))
        self.assertEqual(200, self.garage.call("POST", "/v1/lease/heartbeat", {"lease_id": g["lease_id"]})[0])
        self.up.call("POST", "/v1/lease/release", {"lease_id": u["lease_id"]})
        st, got = self.main.call("POST", "/v1/lease/claim", {"lease_id": p["lease_id"]})
        self.assertEqual(200, st)
        self.assertEqual("acct2", self.main.decrypt(got["login_enc"])["username"])
        self.assertEqual(410, self.up.call("POST", "/v1/lease/heartbeat", {"lease_id": u["lease_id"]})[0])
        st, status = self.admin.call("GET", "/v1/admin/status")
        self.assertEqual([("Living room", "Upstairs", "KTV user2")], [(e["by"], e["from"], e["login"]) for e in status["preemptions"]])
        self.c.t += 3_700_000
        st, status = self.admin.call("GET", "/v1/admin/status")
        self.assertEqual([], status["preemptions"])  # an hour later it's gone from status

    def test_a_repeated_priority_ask_bumps_only_one_tv(self):  # 1.39.1 re-check R1
        self.prefs(self.main, priority=True, home_login=self.ids[0])
        st, g = self.lease(self.garage)
        self.c.t += 5_000
        st, u = self.lease(self.up)
        st, p1 = self.lease(self.main, ask_id="ask-priority-0001")
        self.assertEqual(202, st)
        # The answer was lost; the same ask again waits on the same handover, and Garage keeps its stream.
        st, p2 = self.lease(self.main, ask_id="ask-priority-0001")
        self.assertEqual(202, st)
        self.assertEqual(p1["lease_id"], p2["lease_id"])
        self.assertEqual(p1["login_id"], p2["login_id"])
        self.assertTrue(p2["pending"])
        self.assertNotIn("login_enc", p2)
        self.assertEqual(1, len(self.hub.revoked))
        self.assertEqual(200, self.garage.call("POST", "/v1/lease/heartbeat", {"lease_id": g["lease_id"]})[0])
        st, status = self.admin.call("GET", "/v1/admin/status")
        self.assertEqual(["Upstairs"], [e["from"] for e in status["preemptions"]])

    def test_priority_never_preempts_priority_and_only_for_main_streams(self):
        self.prefs(self.main, priority=True)
        self.prefs(self.garage, priority=True)
        st, a = self.lease(self.garage)
        st, b = self.lease(self.up)
        self.assertEqual(409, self.lease(self.main, "guide-preview")[0])
        self.assertEqual(409, self.lease(self.main, "test")[0])
        self.assertEqual(409, self.lease(self.main, login_id=b["login_id"])[0])  # naming a login never preempts
        st, p = self.lease(self.main)
        self.assertEqual((202, b["login_id"]), (st, p["login_id"]))  # Upstairs, never the priority Garage
        st, q = self.lease(self.garage)
        self.assertEqual(409, st)  # both now held by priority TVs: nobody is bumped
        self.assertEqual(200, self.garage.call("POST", "/v1/lease/heartbeat", {"lease_id": a["lease_id"]})[0])

    def test_a_silent_holder_is_waited_out_to_its_lease_deadline(self):
        """Final check 1.17 H4: no fixed grace. A holder that never answers keeps the login until its own lease
        deadline (plus the margin a TV that can't renew needs to stop); only then does the priority TV get it."""
        self.prefs(self.main, priority=True)
        self.lease(self.garage); self.c.t += 1
        st, u = self.lease(self.up)
        self.c.t += 10_000
        self.assertEqual(200, self.up.call("POST", "/v1/lease/heartbeat", {"lease_id": u["lease_id"]})[0])
        deadline = self.c.t + h.LEASE_TTL
        self.c.t += 1_000
        st, p = self.lease(self.main)
        self.assertEqual(202, st)
        for t in (3_000, 10_000, 30_000):  # long past the old 3 s and 1.5 s grants
            self.c.t = deadline - h.LEASE_TTL + 1_000 + t
            st, out = self.main.call("POST", "/v1/lease/claim", {"lease_id": p["lease_id"]})
            self.assertEqual(202, st)
            self.assertGreater(out["wait_s"], 0)
        self.c.t = deadline + h.SILENT_MARGIN - 1
        self.assertEqual(202, self.main.call("POST", "/v1/lease/claim", {"lease_id": p["lease_id"]})[0])
        self.c.t += 1
        self.assertEqual(200, self.main.call("POST", "/v1/lease/claim", {"lease_id": p["lease_id"]})[0])

    def test_a_told_holder_keeps_the_login_until_it_releases(self):
        """A reachable holder that was told (an old 1.16 TV, or one slow to close its connections) still holds the
        login: the priority TV gets it the moment the release arrives, never before."""
        self.prefs(self.main, priority=True)
        self.lease(self.garage); self.c.t += 1; st, u = self.lease(self.up)
        st, p = self.lease(self.main)
        self.c.t += 2_000
        self.assertEqual(410, self.up.call("POST", "/v1/lease/heartbeat", {"lease_id": u["lease_id"]})[0])  # told
        self.c.t += 20_000
        self.assertEqual(202, self.main.call("POST", "/v1/lease/claim", {"lease_id": p["lease_id"]})[0])
        self.assertEqual(409, self.lease(self.up, login_id=u["login_id"])[0])  # an old TV's re-take is refused
        self.up.call("POST", "/v1/lease/release", {"lease_id": u["lease_id"]})
        self.assertEqual(200, self.main.call("POST", "/v1/lease/claim", {"lease_id": p["lease_id"]})[0])

    def test_no_double_use_with_old_and_silent_tvs(self):
        """The property test again, with the holders the fixed grace got wrong: 1.16 TVs (15 s beat, stop on a revoke
        but never release it) and TVs that drop off the hub's network mid-stream (they play on until 5 s before their
        own lease deadline, as a TV that can't renew does). At no step does a login carry two streams."""
        import random
        bumped = 0
        for seed in range(20):
            rnd = random.Random(1000 + seed)
            hub = new_hub(Clock())
            admin, _ = pair(hub, "Mac", purpose="admin")
            for i in range(rnd.choice([1, 2])):
                admin.add_login({"label": "L%d" % i, "server": "http://p.example", "username": "u%d" % i, "password": "p"})
            tvs = []
            for i in range(rnd.choice([2, 3, 4])):
                hub.clock.t += 61_000
                d, _ = pair(hub, "TV%d" % i)
                if rnd.random() < 0.4:
                    admin.call("POST", "/v1/admin/devices/prefs", {"device": d.id, "priority": True})
                old = rnd.random() < 0.5
                tvs.append({"dev": d, "state": "idle", "lease": None, "login": None, "next": 0, "next_beat": 0, "deadline": 0,
                            "beat": 15_000 if old else h.PLAY_BEAT * 1000, "releases": not old, "offline": False})
            for _ in range(2500):
                hub.clock.t += 100
                now = hub.clock.t
                for tv in rnd.sample(tvs, len(tvs)):
                    d = tv["dev"]
                    if tv["state"] == "idle" and now >= tv["next"] and rnd.random() < 0.05:
                        tv["offline"] = False
                        st, l = d.call("POST", "/v1/lease", {"purpose": "live"})
                        if st == 200:
                            tv.update(state="playing", lease=l["lease_id"], login=l["login_id"], next_beat=now + tv["beat"], deadline=now + h.LEASE_TTL)
                        elif st == 202:
                            tv.update(state="pending", lease=l["lease_id"], login=l["login_id"], next=now + 500)
                        else:
                            tv["next"] = now + 2000
                    elif tv["state"] == "pending" and now >= tv["next"]:
                        st, l = d.call("POST", "/v1/lease/claim", {"lease_id": tv["lease"]})
                        if st == 200:
                            tv.update(state="playing", next_beat=now + tv["beat"], deadline=now + h.LEASE_TTL)
                        elif st == 202 and rnd.random() < 0.01:  # gives up (Back): its pending lease goes back
                            d.call("POST", "/v1/lease/release", {"lease_id": tv["lease"]})
                            tv.update(state="idle", lease=None, login=None, next=now + 1000)
                        elif st == 202:
                            tv["next"] = now + 500
                        else:
                            tv.update(state="idle", lease=None, login=None)
                    elif tv["state"] == "playing":
                        if tv["offline"]:
                            if now > tv["deadline"] - 5_000:  # can't renew: stops on its own, can't tell the hub
                                tv.update(state="idle", lease=None, login=None, next=now + 30_000)
                        elif rnd.random() < 0.002:
                            tv["offline"] = True
                        elif rnd.random() < 0.003:
                            d.call("POST", "/v1/lease/release", {"lease_id": tv["lease"]})
                            tv.update(state="idle", lease=None, login=None, next=now + 1000)
                        elif now >= tv["next_beat"]:
                            st, out = d.call("POST", "/v1/lease/heartbeat", {"lease_id": tv["lease"]})
                            if st == 200:
                                tv.update(next_beat=now + tv["beat"], deadline=now + h.LEASE_TTL)
                            else:
                                lid = tv["lease"]
                                tv.update(state="idle", lease=None, login=None, next=now + 30_000)
                                if tv["releases"]:
                                    d.call("POST", "/v1/lease/release", {"lease_id": lid})
                    using = collections_counter(t["login"] for t in tvs if t["state"] == "playing")
                    self.assertTrue(all(n == 1 for n in using.values()), "seed %d at %d: %s" % (seed, now, using))
            bumped += len(hub.preemptions)
        self.assertGreater(bumped, 10)

    def test_a_bumped_login_stays_held_when_the_priority_tv_gives_up(self):
        """Final check 1.17 H3: Living room (priority) bumps Upstairs, then releases its pending lease before Upstairs
        has let go. A third TV asking must not get Upstairs' login while Upstairs may still be streaming."""
        self.c.t += 61_000  # pairing is rate limited per address
        kitchen, _ = pair(self.hub, "Kitchen")
        self.prefs(self.main, priority=True)
        st, g = self.lease(self.garage); self.c.t += 1
        st, u = self.lease(self.up)
        st, p = self.lease(self.main)
        self.assertEqual((202, u["login_id"]), (st, p["login_id"]))
        self.main.call("POST", "/v1/lease/release", {"lease_id": p["lease_id"]})  # Back while "Taking the stream"
        st, k = self.lease(kitchen)
        self.assertEqual(409, st)  # refused: Upstairs hasn't stopped
        self.assertIn("Upstairs", [x["device"] for x in k["holders"]])
        self.assertEqual(409, self.lease(kitchen, login_id=u["login_id"])[0])
        # Garage stops: Kitchen gets Garage's login, never Upstairs'.
        self.garage.call("POST", "/v1/lease/release", {"lease_id": g["lease_id"]})
        st, k = self.lease(kitchen)
        self.assertEqual((200, g["login_id"]), (st, k["login_id"]))
        # The priority TV asks again: it waits on the same handover (no second revoke), and gets it once Upstairs lets go.
        st, p2 = self.lease(self.main)
        self.assertEqual((202, u["login_id"]), (st, p2["login_id"]))
        self.assertEqual(1, len(self.hub.preemptions))
        self.assertEqual(410, self.up.call("POST", "/v1/lease/heartbeat", {"lease_id": u["lease_id"]})[0])
        self.up.call("POST", "/v1/lease/release", {"lease_id": u["lease_id"]})
        self.assertEqual(200, self.main.call("POST", "/v1/lease/claim", {"lease_id": p2["lease_id"]})[0])
        self.assertEqual(409, self.lease(self.up)[0])  # both logins in use again; Upstairs isn't priority

    def test_revocation_comes_only_from_the_lease_logic(self):
        self.prefs(self.main, priority=True)
        st, g = self.lease(self.garage)
        # No request names another device's lease to revoke or release it.
        for path in ("/v1/lease/release", "/v1/lease/heartbeat", "/v1/lease/claim"):
            self.up.call("POST", path, {"lease_id": g["lease_id"]})
        self.assertEqual(404, self.up.call("POST", "/v1/lease/revoke", {"lease_id": g["lease_id"]})[0])
        self.assertEqual(403, self.garage.call("POST", "/v1/admin/devices/prefs", {"device": self.garage.id, "priority": True})[0])
        self.assertEqual(200, self.garage.call("POST", "/v1/lease/heartbeat", {"lease_id": g["lease_id"]})[0])
        self.assertEqual({}, self.hub.revoked)

    def test_household_pin_gate_is_enforced_by_the_hub(self):
        edit = lambda dev, inner: dev.call("POST", "/v1/streams/household", dev.sealed("/v1/streams/household", "edit_enc", inner))
        self.assertEqual((403, "no_pin_set"), (lambda r: (r[0], r[1]["error"]))(edit(self.garage, {"op": "priority", "on": True, "pin": "1234"})))
        self.assertEqual(400, self.garage.call("POST", "/v1/streams/household", {"op": "priority", "on": True, "pin": "1234"})[0])  # sealed only
        # Only the admin creates or changes the PIN: a TV can't, not even the first time (release lead, 1.17).
        for op in ("set_pin", "change_pin", "remove_pin"):
            self.assertEqual((403, "pin_admin_only"), (lambda r: (r[0], r[1]["error"]))(edit(self.main, {"op": op, "new_pin": "2468"})))
        self.assertFalse(self.hub.read_secrets().get("admin_pin"))
        self.assertEqual(403, self.main.call("POST", "/v1/admin/pin", self.main.sealed("/v1/admin/pin", "pin_enc", {"pin": "2468"}))[0])
        self.assertFalse(self.hub.read_secrets().get("admin_pin"))
        self.assertEqual(200, self.admin.call("POST", "/v1/admin/pin", self.admin.sealed("/v1/admin/pin", "pin_enc", {"pin": "2468"}))[0])
        self.assertEqual((403, "pin_admin_only"), (lambda r: (r[0], r[1]["error"]))(edit(self.garage, {"op": "set_pin", "new_pin": "1111"})))
        self.assertEqual((403, "pin_admin_only"), (lambda r: (r[0], r[1]["error"]))(edit(self.garage, {"op": "set_pin", "new_pin": "1111", "pin": "2468"})))  # even with the right PIN
        self.assertTrue(self.hub.pin_ok("2468"))
        self.assertEqual((403, "wrong_pin"), (lambda r: (r[0], r[1]["error"]))(edit(self.garage, {"op": "priority", "on": True, "pin": "1111"})))
        self.assertFalse(self.hub.prefs(self.garage.id)[1])
        self.assertEqual(200, edit(self.main, {"op": "priority", "on": True, "pin": "2468"})[0])
        self.assertTrue(self.hub.prefs(self.main.id)[1])
        self.assertEqual(200, edit(self.main, {"op": "rename", "id": self.ids[0], "label": "Main", "pin": "2468"})[0])
        self.assertEqual(200, edit(self.main, {"op": "add", "label": "Mom's service", "server": "http://other.example", "username": "mom", "password": "s3cret", "pin": "2468"})[0])
        added = self.hub.logins()[-1]
        self.assertNotIn("shared_by", added)  # PIN-approved: a household login
        self.assertEqual(200, edit(self.main, {"op": "order", "ids": [added["id"]], "pin": "2468"})[0])
        self.assertEqual(added["id"], self.hub.logins()[0]["id"])
        self.assertEqual(200, edit(self.main, {"op": "remove", "id": added["id"], "pin": "2468"})[0])
        self.assertEqual(["Main", "KTV user2"], [l["label"] for l in self.hub.logins()])
        for _ in range(h.PIN_WRONG_BUDGET):
            edit(self.up, {"op": "priority", "on": True, "pin": "0000"})
        self.assertEqual(423, edit(self.main, {"op": "priority", "on": False, "pin": "2468"})[0])  # locked, even the right one
        self.assertEqual(200, self.admin.call("POST", "/v1/admin/pin", self.admin.sealed("/v1/admin/pin", "pin_enc", {"pin": "1357"}))[0])
        self.assertEqual(200, edit(self.main, {"op": "priority", "on": False, "pin": "1357"})[0])
        self.assertEqual(403, self.garage.call("POST", "/v1/admin/pin", self.garage.sealed("/v1/admin/pin", "pin_enc", {"pin": "1"}))[0])

    def test_the_pin_wrong_guess_budget_survives_a_hub_restart(self):
        """Final check 1.17 M2: ten wrong PINs an hour, not ten per restart."""
        edit = lambda dev, inner: dev.call("POST", "/v1/streams/household", dev.sealed("/v1/streams/household", "edit_enc", inner))
        self.assertEqual(200, self.admin.call("POST", "/v1/admin/pin", self.admin.sealed("/v1/admin/pin", "pin_enc", {"pin": "2468"}))[0])
        for _ in range(h.PIN_WRONG_BUDGET - 1):
            self.assertEqual(403, edit(self.up, {"op": "priority", "on": True, "pin": "0000"})[0])
        restart = lambda: h.Hub(self.hub.db.execute("PRAGMA database_list").fetchone()[2], bytes(32), clock=self.c)
        hub2 = restart()
        for d in (self.up, self.main, self.admin):
            d.hub = hub2
        self.assertEqual(403, edit(self.up, {"op": "priority", "on": True, "pin": "0000"})[0])  # the last one of the hour
        hub3 = restart()
        for d in (self.up, self.main, self.admin):
            d.hub = hub3
        self.assertEqual((423, "pin_locked"), (lambda r: (r[0], r[1]["error"]))(edit(self.main, {"op": "priority", "on": True, "pin": "2468"})))
        self.assertTrue(self.main.call("GET", "/v1/streams")[1]["pin_locked"])
        # The window still slides: an hour after the first guesses, the budget is back.
        self.c.t += h.WRONG_WINDOW + 1
        self.assertEqual(200, edit(self.main, {"op": "priority", "on": True, "pin": "2468"})[0])
        # And a new PIN from the admin starts a fresh budget, also across a restart.
        for _ in range(h.PIN_WRONG_BUDGET):
            edit(self.up, {"op": "priority", "on": True, "pin": "0000"})
        self.assertEqual(200, self.admin.call("POST", "/v1/admin/pin", self.admin.sealed("/v1/admin/pin", "pin_enc", {"pin": "1357"}))[0])
        hub4 = restart()
        for d in (self.up, self.main, self.admin):
            d.hub = hub4
        self.assertEqual(200, edit(self.main, {"op": "priority", "on": False, "pin": "1357"})[0])

    def test_streams_view_shows_labels_and_hosts_only(self):
        st, g = self.lease(self.garage)
        st, out = self.main.call("GET", "/v1/streams")
        text = json.dumps(out)
        for secret in ("pw0", "pw1", "acct1", "http://", ":80"):
            self.assertNotIn(secret, text)
        self.assertEqual(["KTV user1", "KTV user2"], [l["label"] for l in out["logins"]])
        self.assertEqual("ktv.example", out["logins"][0]["host"])
        self.assertEqual([{"device": "Garage", "login": "KTV user1", "this_tv": False, "purpose": "live"}], out["streams"])

    def test_n_logins_across_two_providers(self):
        for i in range(3):
            self.admin.add_login({"label": "Other %d" % i, "server": "http://other.example", "username": "o%d" % i, "password": "x"})
        tvs = []
        for i in range(4):
            self.c.t += 61_000  # pairing is rate limited per address
            tvs.append(pair(self.hub, "TV %d" % i)[0])
        got = [self.lease(tv, host="other.example") for tv in tvs]
        self.assertEqual([200, 200, 200, 409], [st for st, _ in got])
        other = {l["id"] for l in self.hub.logins() if "other" in l["server"]}
        self.assertTrue(all(l["login_id"] in other for st, l in got if st == 200))
        self.assertEqual(self.ids[0], self.lease(self.garage, host="ktv.example")[1]["login_id"])
        self.prefs(self.main, priority=True)
        st, p = self.lease(self.main, host="other.example")
        self.assertEqual(202, st)
        self.assertIn(p["login_id"], other)  # preempts within its own provider
        self.assertEqual(200, self.lease(self.up, host="nowhere.example")[0])  # unknown host: any free login, as before

    def test_no_double_use_of_a_login_at_any_instant(self):
        """A property test on a simulated clock: TVs start, stop and get bumped at random, heartbeating every PLAY_BEAT
        seconds and claiming every 500 ms. At no step does a login carry two streams (a TV streams from the moment it
        has a usable lease until it has stopped)."""
        import random
        bumped = 0
        for seed in range(25):
            rnd = random.Random(seed)
            hub = new_hub(Clock())
            admin, _ = pair(hub, "Mac", purpose="admin")
            for i in range(rnd.choice([1, 2, 3])):
                admin.add_login({"label": "L%d" % i, "server": "http://p.example", "username": "u%d" % i, "password": "p"})
            tvs = []
            for i in range(rnd.choice([2, 3, 4, 5])):
                hub.clock.t += 61_000  # pairing is rate limited per address
                d, _ = pair(hub, "TV%d" % i)
                if rnd.random() < 0.4:
                    admin.call("POST", "/v1/admin/devices/prefs", {"device": d.id, "priority": True})
                tvs.append({"dev": d, "state": "idle", "lease": None, "login": None, "next_beat": 0, "next": 0})
            step = 100
            for _ in range(1500):
                hub.clock.t += step
                now = hub.clock.t
                for tv in rnd.sample(tvs, len(tvs)):
                    d = tv["dev"]
                    if tv["state"] == "idle" and now >= tv["next"] and rnd.random() < 0.05:
                        st, l = d.call("POST", "/v1/lease", {"purpose": "live"})
                        if st == 200:
                            tv.update(state="playing", lease=l["lease_id"], login=l["login_id"], next_beat=now + h.PLAY_BEAT * 1000)
                        elif st == 202:
                            tv.update(state="pending", lease=l["lease_id"], login=l["login_id"], next=now + 500)
                        else:
                            tv["next"] = now + 2000
                    elif tv["state"] == "pending" and now >= tv["next"]:
                        st, l = d.call("POST", "/v1/lease/claim", {"lease_id": tv["lease"]})
                        if st == 200:
                            tv.update(state="playing", next_beat=now + h.PLAY_BEAT * 1000)
                        elif st == 202:
                            tv["next"] = now + 500
                        else:
                            tv.update(state="idle", lease=None, login=None)
                    elif tv["state"] == "playing":
                        if rnd.random() < 0.003:  # the viewer stops
                            d.call("POST", "/v1/lease/release", {"lease_id": tv["lease"]})
                            tv.update(state="idle", lease=None, login=None, next=now + 1000)
                        elif now >= tv["next_beat"]:
                            st, out = d.call("POST", "/v1/lease/heartbeat", {"lease_id": tv["lease"]})
                            if st == 200:
                                tv["next_beat"] = now + h.PLAY_BEAT * 1000
                            else:  # revoked (or gone): stop first, then give the slot back
                                lid = tv["lease"]
                                tv.update(state="idle", lease=None, login=None, next=now + 30_000)
                                d.call("POST", "/v1/lease/release", {"lease_id": lid})
                    using = collections_counter(t["login"] for t in tvs if t["state"] == "playing")
                    self.assertTrue(all(n == 1 for n in using.values()), "seed %d at %d: %s" % (seed, now, using))
            bumped += len(hub.preemptions)
        self.assertGreater(bumped, 20)  # the runs really exercised preemption


def collections_counter(it):
    import collections
    return collections.Counter(it)


class MultiviewLeaseTest(unittest.TestCase):
    """1.35 multiview Part 1 (ideas multiview design, section 1 and the adopted second opinion 2, 3, 5, 6)."""

    def setUp(self):
        self.c = Clock()
        self.hub = new_hub(self.c)
        self.admin, _ = pair(self.hub, "Mac", purpose="admin")
        self.main, _ = pair(self.hub, "Living room")
        self.garage, _ = pair(self.hub, "Garage")
        self.up, _ = pair(self.hub, "Upstairs")
        for i in range(2):
            self.admin.add_login({"label": "KTV user%d" % (i + 1), "server": "http://ktv.example:80", "username": "acct%d" % (i + 1), "password": "pw-secret-%d" % i})
        self.ids = [l["id"] for l in self.hub.logins()]

    def prefs(self, dev, **kw):
        return self.admin.call("POST", "/v1/admin/devices/prefs", dict({"device": dev.id}, **kw))

    def lease(self, dev, purpose="live", **kw):
        return dev.call("POST", "/v1/lease", dict({"purpose": purpose}, **kw))

    def beat(self, dev, lid, **kw):
        return dev.call("POST", "/v1/lease/heartbeat", dict({"lease_id": lid}, **kw))

    def claim(self, dev, lid):
        return dev.call("POST", "/v1/lease/claim", {"lease_id": lid})

    def release(self, dev, lid):
        return dev.call("POST", "/v1/lease/release", {"lease_id": lid})

    def advance(self, ms, beats=(), claims=()):
        """Moves the clock in 2 s steps, renewing [beats] and claiming [claims] ((device, lease id) pairs) as TVs do."""
        end = self.c.t + ms
        while self.c.t < end:
            self.c.t = min(end, self.c.t + 2_000)
            for d, lid in beats:
                self.beat(d, lid)
            for d, lid in claims:
                self.claim(d, lid)

    def test_multiview_preempts_only_for_a_priority_tv(self):
        st, a = self.lease(self.main)                    # tile A
        st, g = self.lease(self.garage)
        self.assertEqual(409, self.lease(self.main, "multiview")[0])  # not priority: nobody is bumped
        self.assertEqual(0, len(self.hub.preemptions))
        self.prefs(self.main, priority=True)
        st, b = self.lease(self.main, "multiview")
        self.assertEqual((202, g["login_id"]), (st, b["login_id"]))
        self.assertEqual(410, self.beat(self.garage, g["lease_id"])[0])

    def test_never_a_priority_tvs_lease_never_its_own_never_for_a_named_login(self):
        self.prefs(self.main, priority=True)
        self.prefs(self.garage, priority=True)
        st, a = self.lease(self.main)
        st, g = self.lease(self.garage)
        self.assertEqual(409, self.lease(self.main, "multiview")[0])   # Garage is priority; tile A is its own
        self.prefs(self.garage, priority=False)
        self.assertEqual(409, self.lease(self.main, "multiview", login_id=g["login_id"])[0])  # naming a login never preempts
        self.assertEqual(200, self.beat(self.main, a["lease_id"])[0])
        self.assertEqual(200, self.beat(self.garage, g["lease_id"])[0])
        self.assertEqual(0, len(self.hub.preemptions))

    def test_the_cap_is_two_leases_and_pending_counts(self):
        st, a = self.lease(self.garage)
        st, b = self.lease(self.garage, "multiview")
        self.assertEqual((200, 200), (st, 200))
        st, out = self.lease(self.garage, "multiview")
        self.assertEqual((409, "device_limit"), (st, out["error"]))
        self.release(self.garage, b["lease_id"])
        # Pending counts: the priority TV holds tile A and waits on tile B; a third ask is refused without a bump.
        self.release(self.garage, a["lease_id"])
        self.prefs(self.main, priority=True)
        st, a = self.lease(self.main)
        st, g = self.lease(self.garage)
        st, p = self.lease(self.main, "multiview")
        self.assertEqual(202, st)
        st, out = self.lease(self.main, "multiview")
        self.assertEqual((409, "device_limit"), (st, out["error"]))
        self.assertEqual(1, len(self.hub.preemptions))

    def test_the_device_cap_is_checked_before_any_victim(self):
        """A third ask from a priority TV never bumps anyone (it used to be able to bump two TVs with two `live`)."""
        self.c.t += 61_000
        kitchen, _ = pair(self.hub, "Kitchen")
        self.admin.add_login({"label": "KTV user3", "server": "http://ktv.example:80", "username": "acct3", "password": "pw3"})
        self.prefs(self.main, priority=True)
        st, a = self.lease(self.main)
        st, b = self.lease(self.main, "multiview")
        self.assertEqual(200, st)
        st, k = self.lease(kitchen)
        self.assertEqual(200, st)
        st, out = self.lease(self.main, "live")
        self.assertEqual((409, "device_limit"), (st, out["error"]))
        self.assertEqual(0, len(self.hub.preemptions))
        self.assertEqual(200, self.beat(kitchen, k["lease_id"])[0])

    def test_the_cap_is_checked_before_an_orphan_handover_and_counts_revoked_holds(self):
        self.prefs(self.main, priority=True)
        st, g1 = self.lease(self.garage)
        st, g2 = self.lease(self.garage, "multiview")
        st, p = self.lease(self.main)
        self.assertEqual(202, st)
        self.assertEqual(g2["login_id"], p["login_id"])     # the multiview tile, not Garage's main game
        self.release(self.main, p["lease_id"])               # the priority TV gives up: an orphaned handover
        # Garage hasn't let go of tile B yet: its revoked hold still counts, so it can't take a third lease.
        st, out = self.lease(self.garage)
        self.assertEqual((409, "device_limit"), (st, out["error"]))
        # The priority TV holding two already never waits on the orphan either.
        st, a = self.lease(self.up)                          # nothing free; Upstairs isn't priority
        self.assertEqual(409, st)
        self.assertEqual(0, len([r for r in self.hub.revoked.values() if r["device_id"] == self.up.id]))
        self.release(self.garage, g2["lease_id"])            # Garage let go: down to one lease, so it may ask again
        st, again = self.lease(self.garage)
        self.assertEqual((200, g2["login_id"]), (st, again["login_id"]))

    def test_victim_prefers_a_multiview_tile_then_the_newest(self):
        self.c.t += 61_000
        kitchen, _ = pair(self.hub, "Kitchen")
        self.admin.add_login({"label": "KTV user3", "server": "http://ktv.example:80", "username": "acct3", "password": "pw3"})
        self.prefs(self.main, priority=True)
        st, gm = self.lease(self.garage, "multiview")        # oldest, but a tile
        self.c.t += 5_000
        st, u = self.lease(self.up)
        self.c.t += 5_000
        st, k = self.lease(kitchen)                         # newest main game
        st, p = self.lease(self.main)
        self.assertEqual((202, gm["login_id"]), (st, p["login_id"]))
        self.assertEqual(410, self.beat(self.garage, gm["lease_id"])[0])
        self.assertEqual(200, self.beat(kitchen, k["lease_id"])[0])
        # No tile left: the newest main game, as in 1.17.
        self.release(self.garage, gm["lease_id"])
        self.assertEqual(200, self.claim(self.main, p["lease_id"])[0])
        st, q = self.lease(self.main, "vod")
        self.assertEqual((202, k["login_id"]), (st, q["login_id"]))

    def test_the_heartbeat_carries_the_tile_role(self):
        self.prefs(self.main, priority=True)
        st, ga = self.lease(self.garage)
        self.c.t += 5_000
        st, gb = self.lease(self.garage, "multiview")
        # Tile B became the only game (tile A closed): it says live, and tile A's old lease says multiview.
        self.assertEqual(200, self.beat(self.garage, gb["lease_id"], purpose="live")[0])
        self.assertEqual(200, self.beat(self.garage, ga["lease_id"], purpose="multiview")[0])
        purposes = {l["device"] + "/" + l["purpose"] for l in self.admin.call("GET", "/v1/admin/status")[1]["leases"]}
        self.assertEqual({"Garage/live", "Garage/multiview"}, purposes)
        st, p = self.lease(self.main)
        self.assertEqual((202, ga["login_id"]), (st, p["login_id"]))   # the tile, though it started first
        # A role outside live/multiview is ignored, and a preview or test lease never becomes a tile.
        self.release(self.garage, ga["lease_id"]); self.release(self.garage, gb["lease_id"])
        self.c.t += 61_000
        st, pv = self.lease(self.up, "guide-preview")
        self.assertEqual(200, self.beat(self.up, pv["lease_id"], purpose="multiview")[0])
        self.assertEqual(200, self.beat(self.up, pv["lease_id"], purpose="admin")[0])
        self.assertEqual("guide-preview", self.hub.leases[pv["lease_id"]]["purpose"])

    def test_a_multiview_preempt_never_bumps_the_same_tv_twice_in_five_minutes(self):
        self.prefs(self.main, priority=True)
        st, a = self.lease(self.main)
        st, g = self.lease(self.garage)
        st, b = self.lease(self.main, "multiview")
        self.assertEqual(202, st)
        self.release(self.garage, g["lease_id"])
        self.assertEqual(200, self.claim(self.main, b["lease_id"])[0])
        # Multiview ends; Garage takes the login back (Try again), and the living room asks for a second game again.
        self.release(self.main, b["lease_id"])
        self.c.t += 30_000
        st, g = self.lease(self.garage)
        self.assertEqual(200, st)
        st, out = self.lease(self.main, "multiview")
        self.assertEqual(409, st)
        self.assertEqual(1, len(self.hub.preemptions))
        self.assertEqual(200, self.beat(self.garage, g["lease_id"])[0])
        # A main stream (not a tile) still preempts as in 1.17: the rule is only for multiview.
        st, v = self.lease(self.up, "vod")
        self.assertEqual(409, st)
        # Five minutes after the bump, a tile may bump Garage again.
        held = [(self.garage, g["lease_id"]), (self.main, a["lease_id"])]
        self.advance(h.MV_REPEAT_MS - 30_000 - 1, beats=held)
        self.assertEqual(409, self.lease(self.main, "multiview")[0])
        self.advance(1, beats=held)
        self.assertEqual(202, self.lease(self.main, "multiview")[0])

    def test_the_rule_never_blocks_a_main_stream_preempt(self):
        self.prefs(self.main, priority=True)
        st, g = self.lease(self.garage)
        self.c.t += 1_000
        st, u = self.lease(self.up)
        st, b = self.lease(self.main, "multiview")
        self.assertEqual((202, u["login_id"]), (st, b["login_id"]))  # Upstairs (newest)
        self.release(self.up, u["lease_id"])
        self.claim(self.main, b["lease_id"])
        self.release(self.main, b["lease_id"])
        self.c.t += 1_000
        st, u = self.lease(self.up)
        st, p = self.lease(self.main, "live")
        self.assertEqual((202, u["login_id"]), (st, p["login_id"]))  # live bumps the same TV again: 1.17 rule

    def test_settle_ms_after_a_handover(self):
        self.prefs(self.main, priority=True)
        st, a = self.lease(self.main)
        self.assertNotIn("settle_ms", a)                     # a free login: no settle
        st, g = self.lease(self.garage)
        st, b = self.lease(self.main, "multiview")
        self.assertNotIn("settle_ms", b)
        self.assertEqual(410, self.beat(self.garage, g["lease_id"])[0])
        self.release(self.garage, g["lease_id"])
        st, got = self.claim(self.main, b["lease_id"])
        self.assertEqual(200, st)
        self.assertEqual(h.SETTLE_MS, got["settle_ms"])
        self.assertEqual("acct2", self.main.decrypt(got["login_enc"])["username"])

    def test_settle_ms_after_a_silent_holders_deadline(self):
        self.prefs(self.main, priority=True)
        st, a = self.lease(self.main)
        st, g = self.lease(self.garage)
        st, b = self.lease(self.main, "multiview")
        # Garage never hears (switched off): Living room keeps claiming until Garage's deadline plus the margin.
        self.advance(h.LEASE_TTL + h.SILENT_MARGIN - 1, beats=[(self.main, a["lease_id"])], claims=[(self.main, b["lease_id"])])
        self.assertEqual(202, self.claim(self.main, b["lease_id"])[0])
        self.c.t += 1
        st, got = self.claim(self.main, b["lease_id"])
        self.assertEqual((200, h.SETTLE_MS), (st, got.get("settle_ms")))

    def test_a_revoke_of_one_tile_leaves_the_other_renewing(self):
        self.prefs(self.main, priority=True)
        st, ga = self.lease(self.garage)
        self.c.t += 1_000
        st, gb = self.lease(self.garage, "multiview")
        st, p = self.lease(self.main)
        self.assertEqual((202, gb["login_id"]), (st, p["login_id"]))
        st, out = self.beat(self.garage, gb["lease_id"])
        self.assertEqual((410, "revoked"), (st, out["error"]))
        for _ in range(5):
            self.c.t += 2_000
            self.assertEqual(200, self.beat(self.garage, ga["lease_id"])[0])
        self.release(self.garage, gb["lease_id"])
        self.assertEqual(200, self.claim(self.main, p["lease_id"])[0])
        self.assertEqual(200, self.beat(self.garage, ga["lease_id"])[0])

    def test_a_second_tile_never_leases_a_login_the_tv_shared_itself(self):
        """Review S1: a TV's own shared login (shared_by, maybe someone else's account) is never a multiview tile's."""
        st, _ = self.main.add_login({"label": "Own", "server": "http://ktv.example:80", "username": "acct-own", "password": "pw-own"})
        self.assertEqual(200, st)
        own = next(l["id"] for l in self.hub.logins() if l.get("shared_by") == self.main.id)
        st, a = self.lease(self.main)
        st, b = self.lease(self.main, "multiview", exclude=[a["login_id"]])
        self.assertEqual(200, st)
        self.assertNotEqual(own, b["login_id"])
        self.release(self.main, b["lease_id"])
        # Both household logins busy elsewhere: no fallback to the shared one (busy), and naming it is refused too.
        st, g = self.lease(self.garage)
        st, out = self.lease(self.main, "multiview", exclude=[a["login_id"]])
        self.assertEqual(409, st)
        self.assertEqual(409, self.lease(self.main, "multiview", login_id=own)[0])
        self.assertTrue(all(l["login_id"] != own for l in self.hub.leases.values() if l["purpose"] == "multiview"))
        # A pool with only shared logins: no_logins for a tile (a main stream may still use its own share, as before).
        hub2 = new_hub(Clock())
        tv, _ = pair(hub2, "Den")
        tv.add_login({"label": "Own", "server": "http://ktv.example:80", "username": "acct-own", "password": "pw-own"})
        self.assertEqual(404, tv.call("POST", "/v1/lease", {"purpose": "multiview"})[0])
        self.assertEqual(200, tv.call("POST", "/v1/lease", {"purpose": "live"})[0])

    def test_the_no_repeat_rule_survives_a_hub_restart(self):
        """Review N3: mv_bumped is kept in the hub database (only entries still inside the 5 minutes)."""
        self.prefs(self.main, priority=True)
        st, a = self.lease(self.main)
        st, g = self.lease(self.garage)
        st, b = self.lease(self.main, "multiview")
        self.assertEqual(202, st)
        path = self.hub.db.execute("PRAGMA database_list").fetchone()[2]
        again = h.Hub(path, bytes(32), clock=self.c, name="Test hub")  # the hub restarts (leases are in memory)
        self.assertIn(self.garage.id, again.mv_bumped)
        self.c.t += h.MV_REPEAT_MS
        later = h.Hub(path, bytes(32), clock=self.c, name="Test hub")
        self.assertEqual({}, later.mv_bumped)

    def test_status_and_log_show_multiview_with_device_names_only(self):
        import contextlib, io
        self.prefs(self.main, priority=True)
        st, a = self.lease(self.main)
        st, g = self.lease(self.garage)
        log = io.StringIO()
        with contextlib.redirect_stdout(log):
            st, b = self.lease(self.main, "multiview")
        self.assertEqual(202, st)
        self.assertIn("Living room took a stream from Garage", log.getvalue())
        st, status = self.admin.call("GET", "/v1/admin/status")
        self.assertIn(("Living room", "multiview", True), [(l["device"], l["purpose"], l["pending"]) for l in status["leases"]])
        text = log.getvalue() + json.dumps(status)
        for secret in ("acct1", "acct2", "pw-secret-0", "pw-secret-1", "ktv.example"):
            self.assertNotIn(secret, text)
        st, busy = self.lease(self.up, "multiview")
        self.assertEqual(409, st)
        self.assertNotIn("acct", json.dumps(busy))
        self.assertNotIn("ktv.example", json.dumps(busy))


class SetupSecurityTest(unittest.TestCase):
    """1.38 household setup security: code --setup, create_pin, tv_code, self-rename, devices remove, the helper gate
    (first-run-design A5 and the adopted second opinion)."""

    def setUp(self):
        self.c = Clock()
        self.hub = new_hub(self.c)
        self.admin, _ = pair(self.hub, "Mac", purpose="admin")

    def edit(self, dev, inner):
        return (lambda r: (r[0], r[1].get("error")))(dev.call("POST", "/v1/streams/household", dev.sealed("/v1/streams/household", "edit_enc", inner)))

    def set_pin(self, pin):
        return self.admin.call("POST", "/v1/admin/pin", self.admin.sealed("/v1/admin/pin", "pin_enc", {"pin": pin}))[0]

    def setup_until(self, dev):
        return self.hub.db.execute("SELECT setup_until FROM devices WHERE id=?", (dev.id,)).fetchone()[0]

    # setup code ------------------------------------------------------------------
    def test_setup_code_mints_a_device_with_a_60_minute_right_kept_in_sqlite(self):
        tv, r = pair(self.hub, "Living room", purpose="setup")
        self.assertEqual("device", r["role"])
        self.assertEqual(self.c.t + 60 * 60_000, self.setup_until(tv))
        plain, _ = pair(self.hub, "Garage")
        self.assertIsNone(self.setup_until(plain))
        again = h.Hub(self.hub.db_path, bytes(32), clock=self.c)  # survives a restart: it lives in the database
        self.assertEqual(self.c.t + 60 * 60_000, again.db.execute("SELECT setup_until FROM devices WHERE id=?", (tv.id,)).fetchone()[0])

    def test_setup_code_is_refused_once_a_pin_exists(self):
        self.assertEqual(200, self.set_pin("2468"))
        with self.assertRaises(h.PinExists):
            self.hub.new_code("setup")

    def test_setup_right_is_granted_only_if_no_pin_exists_at_finish(self):
        code = self.hub.new_code("setup")
        sid = secrets.token_hex(16)
        run = h.Pake(code, "pair", sid)
        a_hex = h.pake_enc(run.public)
        st, ans = direct(self.hub)("POST", "/v1/pair/start", {"sid": sid, "a": a_hex, "device_name": "TV"})
        self.assertEqual(200, st)
        sec = self.hub.read_secrets(); sec["admin_pin"] = self.hub.pin_record("1357"); self.hub.write_secrets(sec)  # a PIN lands meanwhile
        confirm, hub_key, seal, t = h.finish_run("pair", sid, run, a_hex, ans)
        st, done = direct(self.hub)("POST", "/v1/pair/finish", {"sid": sid, "confirm": confirm})
        self.assertEqual(200, st)
        self.assertIsNone(self.hub.db.execute("SELECT setup_until FROM devices WHERE id=?", (done["device_id"],)).fetchone()[0])

    # create_pin --------------------------------------------------------------------
    def test_create_pin_only_from_the_setup_device_in_its_window_and_once(self):
        tv, _ = pair(self.hub, "Living room", purpose="setup")
        guest, _ = pair(self.hub, "Guest")
        self.assertEqual((403, "pin_admin_only"), self.edit(guest, {"op": "create_pin", "new_pin": "2468"}))
        self.assertEqual(400, tv.call("POST", "/v1/streams/household", {"op": "create_pin", "new_pin": "2468"})[0])  # sealed only
        self.assertEqual((400, "bad_pin"), self.edit(tv, {"op": "create_pin", "new_pin": "12"}))
        self.assertEqual((200, None), self.edit(tv, {"op": "create_pin", "new_pin": "2468"}))
        self.assertTrue(self.hub.pin_ok("2468"))
        self.assertIsNone(self.setup_until(tv))
        self.assertEqual((403, "pin_admin_only"), self.edit(tv, {"op": "create_pin", "new_pin": "1111"}))  # one use
        self.assertTrue(self.hub.pin_ok("2468"))
        # the new PIN works for the old ops; other ops still never carry new_pin
        self.assertEqual((200, None), self.edit(tv, {"op": "priority", "on": True, "pin": "2468"}))
        self.assertEqual((403, "pin_admin_only"), self.edit(tv, {"op": "priority", "on": True, "pin": "2468", "new_pin": "1"}))

    def test_a_pin_beside_a_valid_seal_is_refused(self):  # 1.38 review L1
        tv, _ = pair(self.hub, "Living room", purpose="setup")
        for clear in ({"new_pin": "2468"}, {"pin": "2468"}):
            sealed = tv.sealed("/v1/streams/household", "edit_enc", {"op": "create_pin"})
            st, out = tv.call("POST", "/v1/streams/household", lambda n, sealed=sealed, clear=clear: dict(sealed(n), **clear))
            self.assertEqual((400, "seal_required"), (st, out.get("error")), clear)
        self.assertFalse(self.hub.read_secrets().get("admin_pin"))
        self.assertIsNotNone(self.setup_until(tv))  # the right wasn't spent
        self.assertEqual((200, None), self.edit(tv, {"op": "create_pin", "new_pin": "2468"}))  # sealed, it still works

    def test_create_pin_after_60_minutes_is_setup_expired(self):
        tv, _ = pair(self.hub, "Living room", purpose="setup")
        self.c.t += 60 * 60_000 + 1
        self.assertEqual((403, "setup_expired"), self.edit(tv, {"op": "create_pin", "new_pin": "2468"}))
        self.assertFalse(self.hub.read_secrets().get("admin_pin"))

    def test_create_pin_when_a_pin_exists_is_409(self):
        tv, _ = pair(self.hub, "Living room", purpose="setup")
        sec = self.hub.read_secrets(); sec["admin_pin"] = self.hub.pin_record("1357"); self.hub.write_secrets(sec)
        self.assertEqual((409, "pin_exists"), self.edit(tv, {"op": "create_pin", "new_pin": "2468"}))
        self.assertTrue(self.hub.pin_ok("1357"))

    def test_create_pin_is_checked_before_no_pin_set(self):  # second opinion #6: household_edit check order
        tv, _ = pair(self.hub, "Living room", purpose="setup")
        self.assertEqual((403, "no_pin_set"), self.edit(tv, {"op": "priority", "on": True, "pin": "1234"}))
        self.assertEqual((200, None), self.edit(tv, {"op": "create_pin", "new_pin": "2468"}))

    def test_a_replayed_create_pin_fails(self):
        tv, _ = pair(self.hub, "Living room", purpose="setup")
        nonce = secrets.token_hex(16)
        body = tv.sealed("/v1/streams/household", "edit_enc", {"op": "create_pin", "new_pin": "2468"})
        self.assertEqual(200, tv.call("POST", "/v1/streams/household", body, nonce=nonce)[0])
        self.assertEqual((401, "replay"), (lambda r: (r[0], r[1]["error"]))(tv.call("POST", "/v1/streams/household", body, nonce=nonce)))

    def test_every_pin_change_clears_every_setup_right(self):  # second opinion #3
        for how in ("set", "off", "reset", "setup_code"):
            hub = new_hub(self.c)
            admin, _ = pair(hub, "Mac", purpose="admin")
            tv, _ = pair(hub, "TV", purpose="setup")
            if how == "set":
                admin.call("POST", "/v1/admin/pin", admin.sealed("/v1/admin/pin", "pin_enc", {"pin": "2468"}))
            elif how == "off":
                admin.call("POST", "/v1/admin/pin", admin.sealed("/v1/admin/pin", "pin_enc", {"pin": None}))
            elif how == "reset":
                hub.pin_reset()
            else:
                hub.new_code("setup")
            self.assertIsNone(hub.db.execute("SELECT setup_until FROM devices WHERE id=?", (tv.id,)).fetchone()[0], how)
            if how != "set":
                self.assertEqual((403, "pin_admin_only"), (lambda r: (r[0], r[1].get("error")))(tv.call("POST", "/v1/streams/household",
                                 tv.sealed("/v1/streams/household", "edit_enc", {"op": "create_pin", "new_pin": "1111"}))), how)

    def test_pin_reset_clears_the_pin_and_its_budget(self):
        self.assertEqual(200, self.set_pin("2468"))
        self.hub.pin_wrong_guess()
        self.hub.pin_reset()
        self.assertFalse(self.hub.read_secrets().get("admin_pin"))
        self.assertEqual([], self.hub.pin_wrongs())

    def test_streams_shows_setup_until_for_this_tv_only_while_no_pin(self):  # second opinion #6
        tv, _ = pair(self.hub, "Living room", purpose="setup")
        guest, _ = pair(self.hub, "Guest")
        self.assertEqual(self.c.t + 60 * 60_000, tv.call("GET", "/v1/streams")[1]["setup_until"])
        self.assertIsNone(guest.call("GET", "/v1/streams")[1]["setup_until"])
        self.c.t += 60 * 60_000 + 1
        self.assertIsNone(tv.call("GET", "/v1/streams")[1]["setup_until"])

    # tv_code -----------------------------------------------------------------------
    def test_tv_code_needs_the_pin_counts_wrong_pins_and_comes_back_encrypted(self):
        self.assertEqual(200, self.set_pin("2468"))
        tv, _ = pair(self.hub, "Living room")
        self.assertEqual((403, "wrong_pin"), self.edit(tv, {"op": "tv_code", "pin": "0000"}))
        self.assertEqual(1, len(self.hub.pin_wrongs()))
        st, out = tv.call("POST", "/v1/streams/household", tv.sealed("/v1/streams/household", "edit_enc", {"op": "tv_code", "pin": "2468"}))
        self.assertEqual(200, st)
        self.assertNotIn("code", out)
        got = tv.decrypt(out["code_enc"])
        self.assertEqual(8, len(got["code"]))
        self.assertEqual(self.c.t + h.CODE_TTL, got["expires"])
        self.assertNotIn(got["code"], json.dumps(out))
        new, r = None, None
        st, r, _ = h.pair_with_code(None, got["code"], "Bedroom", call=direct(self.hub))
        self.assertEqual((200, "device"), (st, r["role"]))  # role device only
        self.assertIsNone(self.hub.db.execute("SELECT setup_until FROM devices WHERE id=?", (r["device_id"],)).fetchone()[0])
        for _ in range(h.PIN_WRONG_BUDGET):
            self.edit(tv, {"op": "tv_code", "pin": "0000"})
        self.assertEqual((423, "pin_locked"), self.edit(tv, {"op": "tv_code", "pin": "2468"}))

    def test_tv_code_never_burns_a_live_admin_or_move_code(self):  # second opinion #4
        self.assertEqual(200, self.set_pin("2468"))
        tv, _ = pair(self.hub, "Living room")
        for purpose in ("admin", "move"):
            code = self.hub.new_code(purpose)
            self.assertEqual((409, "code_busy"), self.edit(tv, {"op": "tv_code", "pin": "2468"}))
            self.assertEqual(code, self.hub.active_code(purpose))
            self.hub.burn_code(purpose)

    def test_tv_code_expires_in_10_minutes_and_one_is_live_at_a_time(self):
        self.assertEqual(200, self.set_pin("2468"))
        tv, _ = pair(self.hub, "Living room")
        get = lambda: tv.decrypt(tv.call("POST", "/v1/streams/household", tv.sealed("/v1/streams/household", "edit_enc", {"op": "tv_code", "pin": "2468"}))[1]["code_enc"])["code"]
        first = get()
        second = get()
        self.assertEqual(403, h.pair_with_code(None, first, "Old", call=direct(self.hub))[0])
        self.c.t += h.CODE_TTL + 1
        self.assertEqual(403, h.pair_with_code(None, second, "Late", call=direct(self.hub))[0])

    def test_tv_code_never_resets_the_wrong_guess_budget_or_reopens_pairing(self):  # lead decision 4
        self.assertEqual(200, self.set_pin("2468"))
        tv, _ = pair(self.hub, "Living room")
        for i in range(3):
            self.hub.wrong_guess()
        st, out = tv.call("POST", "/v1/streams/household", tv.sealed("/v1/streams/household", "edit_enc", {"op": "tv_code", "pin": "2468"}))
        self.assertEqual(200, st)
        self.assertEqual(3, len(json.loads(self.hub.meta("wrong"))))       # the budget is untouched
        for i in range(h.WRONG_BUDGET):
            self.hub.wrong_guess()
        self.assertTrue(self.hub.closed())
        self.assertEqual((423, "pairing_closed"), self.edit(tv, {"op": "tv_code", "pin": "2468"}))
        self.assertTrue(self.hub.closed())                                  # only the hub shell reopens it
        self.hub.new_code("device")
        self.assertFalse(self.hub.closed())

    # fuzz finds (lead decision 5): badly typed bodies answer 400, never an exception -------------
    def test_badly_typed_sync_and_login_remove_answer_400(self):
        tv, _ = pair(self.hub, "Living room")
        for body in ({"new_pin": "\u00e9\x00<>", "changes": 366936}, {"changes": "abc"}, {"changes": {"k": 1}}, {"changes": [1, "x", None]}):
            st, out = tv.call("POST", "/v1/sync", body)
            if body["changes"] == [1, "x", None]:
                self.assertEqual(200, st)                                    # a list of junk is just no valid records
            else:
                self.assertEqual((400, "bad_request"), (st, out.get("error")), body)
        for bad in ([], {}, 1.5, True):
            st, out = self.admin.call("POST", "/v1/logins/remove", {"sid": "\u00e9\x00<>", "op": True, "rid": 0.66, "id": bad})
            self.assertEqual((400, "bad_request"), (st, out.get("error")), bad)
        self.assertEqual(200, self.admin.call("POST", "/v1/logins/remove", {"id": "nope"})[0])

    # pairing budget ------------------------------------------------------------------
    def test_pair_start_answers_429_when_full_and_never_evicts(self):  # second opinion #7
        code = self.hub.new_code("setup")
        sid = secrets.token_hex(16)
        run = h.Pake(code, "pair", sid)
        a_hex = h.pake_enc(run.public)
        self.assertEqual(200, direct(self.hub, "192.168.1.5")("POST", "/v1/pair/start", {"sid": sid, "a": a_hex, "device_name": "Real TV"})[0])
        sts = []
        for i in range(h.PENDING_CAP + 2):  # an attacker on many addresses
            other = h.Pake("00000000", "pair", secrets.token_hex(16))
            sts.append(direct(self.hub, "192.168.2.%d" % (i + 10))("POST", "/v1/pair/start", {"sid": secrets.token_hex(16), "a": h.pake_enc(other.public)})[0])
        self.assertEqual(429, sts[-1])
        self.assertIn(sid, self.hub.pair_runs)  # the real TV's run was never evicted
        self.assertEqual(h.PENDING_CAP, len(self.hub.pair_runs))

    # 1.38 review M1: a host that starts runs and never finishes them can't jam pairing.
    def _start(self, source):
        run = h.Pake("00000000", "pair", secrets.token_hex(16))
        return direct(self.hub, source)("POST", "/v1/pair/start", {"sid": secrets.token_hex(16), "a": h.pake_enc(run.public)})[0]

    def _flood(self, sources, minutes):
        """Each source starts 5 runs a minute (its rate limit) and finishes none, for [minutes] of hub clock."""
        for _ in range(minutes * 5):
            for src in sources:
                self._start(src)
            self.hub.clock.t += 12_000

    def test_one_address_holds_at_most_two_live_runs(self):
        self.hub.new_code("setup")
        self.assertEqual([200, 200, 429], [self._start("192.168.9.9") for _ in range(3)])
        self.assertEqual(200, self._start("192.168.9.10"))  # another address still gets a run

    def test_an_expired_unfinished_run_counts_as_a_wrong_guess(self):
        self.hub.new_code()
        self.assertEqual(200, self._start("192.168.9.9"))
        self.hub.clock.t += h.PAIR_TTL + 1
        self._start("192.168.9.10")  # any start sweeps expired runs
        self.assertEqual(1, len(json.loads(self.hub.meta("wrong") or "[]")))

    def test_a_real_tv_pairs_while_one_address_floods(self):
        code = self.hub.new_code("setup")
        self._flood(["192.168.9.9"], 7)  # the reviewer's probe: 7 minutes of 5 starts a minute
        self.assertFalse(self.hub.closed())
        st, r, _ = h.pair_with_code(None, code, "Real TV", call=direct(self.hub, "192.168.1.5"))
        self.assertEqual(200, st, r)

    def test_a_real_tv_pairs_while_two_addresses_flood_right_after_code(self):
        self._flood(["192.168.9.9", "fd00::9"], 3)
        code = self.hub.new_code("setup")  # the shell's `code` clears the runs; both refill at once
        self._flood(["192.168.9.9", "fd00::9"], 1)
        st, r, _ = h.pair_with_code(None, code, "Real TV", call=direct(self.hub, "192.168.1.5"))
        self.assertEqual(200, st, r)
        self.assertEqual(1, self.hub.db.execute("SELECT COUNT(*) FROM devices WHERE setup_until IS NOT NULL").fetchone()[0])

    def test_a_wide_flood_closes_pairing_visibly_and_code_reopens_it(self):
        self.hub.new_code()
        sources = ["192.168.8.%d" % i for i in range(10, 20)]  # ten addresses fill every slot
        for _ in range(3):
            for src in sources:
                self._start(src); self._start(src)
            self.hub.clock.t += h.PAIR_TTL + 1
        self._start("192.168.8.99")  # sweeps the last expired runs
        self.assertTrue(self.hub.closed())
        self.assertEqual(423, self._start("192.168.1.5"))
        code = self.hub.new_code()  # only the hub shell reopens it
        st, _, _ = h.pair_with_code(None, code, "Real TV", call=direct(self.hub, "192.168.1.5"))
        self.assertEqual(200, st)

    def test_a_racing_attacker_never_ends_up_with_a_setup_right(self):
        code = self.hub.new_code("setup")
        for i in range(h.WRONG_BUDGET - 1):
            st, _, _ = h.pair_with_code(None, "%08d" % i if "%08d" % i != code else "99999999", "Attacker", call=direct(self.hub, "192.168.3.%d" % (i + 10)))
            self.assertEqual(403, st)
        st, r, secret = h.pair_with_code(None, code, "Real TV", call=direct(self.hub, "192.168.1.5"))
        self.assertEqual(200, st)
        rights = [row for row in self.hub.db.execute("SELECT name FROM devices WHERE setup_until IS NOT NULL")]
        self.assertEqual([("Real TV",)], rights)

    def test_the_setup_code_shares_the_one_wrong_guess_budget(self):
        self.hub.new_code("setup")
        for i in range(h.WRONG_BUDGET):
            h.pair_with_code(None, "00000000", "Guess", call=direct(self.hub, "10.0.0.%d" % (i + 10)))
        self.assertTrue(self.hub.closed())
        self.assertIsNone(self.hub.active_code("setup"))

    # self-rename and devices remove -------------------------------------------------
    def test_a_tv_renames_itself_only_and_names_stay_unique_and_clean(self):
        tv, _ = pair(self.hub, "SHIELD Android TV")
        other, _ = pair(self.hub, "Bedroom")
        self.assertEqual(200, tv.call("POST", "/v1/device/name", {"name": "Living room\x00<b>"})[0])
        self.assertEqual("Living room<b>", self.hub.device_row(tv.id)["name"])
        self.assertEqual((409, "name_taken"), (lambda r: (r[0], r[1]["error"]))(tv.call("POST", "/v1/device/name", {"name": "Bedroom"})))
        self.assertEqual(400, tv.call("POST", "/v1/device/name", {"name": "   "})[0])
        self.assertEqual("Bedroom", self.hub.device_row(other.id)["name"])
        self.assertEqual(400, tv.call("POST", "/v1/device/name", {"device": other.id, "name": "X"})[0])  # no naming another TV

    def test_devices_remove_is_admin_only_and_revokes_the_device(self):
        tv, _ = pair(self.hub, "Lease pass emulator")
        other, _ = pair(self.hub, "Bedroom")
        self.assertEqual(403, other.call("POST", "/v1/admin/devices/remove", {"device": tv.id})[0])
        self.assertEqual(200, self.admin.call("POST", "/v1/admin/devices/remove", {"device": "Lease pass emulator"})[0])
        self.assertIsNone(self.hub.device_row(tv.id))
        self.assertEqual(401, tv.call("GET", "/v1/prove")[0])
        self.assertEqual(404, self.admin.call("POST", "/v1/admin/devices/remove", {"device": "nobody"})[0])
        pair(self.hub, "Twin"); pair(self.hub, "Spare")
        self.hub.db.execute("UPDATE devices SET name='Twin' WHERE name='Spare'")
        self.assertEqual(409, self.admin.call("POST", "/v1/admin/devices/remove", {"device": "Twin"})[0])  # ambiguous: by id
        self.assertEqual(400, self.admin.call("POST", "/v1/admin/devices/remove", {"device": self.admin.id})[0])  # not itself

    def test_hub_defaults_to_cats_eye_hub_and_hello_says_the_hub_version(self):
        d = tempfile.mkdtemp()
        hub = h.Hub(os.path.join(d, "hub.db"), bytes(32), clock=self.c)
        self.assertEqual("Cats Eye hub", hub.name)
        st, out = direct(hub)("GET", "/v1/hello", None)
        self.assertEqual((3, h.HUB_VERSION), (out["version"], out["hub_version"]))

    def test_hub_shell_code_setup_and_pin_reset(self):
        import contextlib, io
        old_umask = os.umask(0o022)
        self.addCleanup(os.umask, old_umask)  # main() sets umask 077 for the process; give it back for later tests
        d = tempfile.mkdtemp()
        db, key = os.path.join(d, "hub.db"), os.path.join(d, "hub.key")
        h.main(["key-init", "--key-file", key])
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            h.main(["code", "--setup", "--db", db, "--key-file", key])
        self.assertIn("Code to set up your first TV", buf.getvalue())
        hub = h.Hub(db, h.load_key(key))
        self.assertIsNotNone(hub.active_code("setup"))
        sec = hub.read_secrets(); sec["admin_pin"] = hub.pin_record("2468"); hub.write_secrets(sec)
        with self.assertRaises(SystemExit) as e:
            h.main(["code", "--setup", "--db", db, "--key-file", key])
        self.assertIn("A PIN is already set", str(e.exception))
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            h.main(["pin-reset", "--db", db, "--key-file", key])
        self.assertIn("PIN removed.", buf.getvalue())
        self.assertFalse(h.Hub(db, h.load_key(key)).read_secrets().get("admin_pin"))

    # helper gate (CRITICAL, second opinion #1) ------------------------------------------
    def test_a_helper_can_never_approve_an_invite_or_read_a_secret(self):
        self.admin.add_login({"label": "L", "server": "http://p.example:80", "username": "u", "password": "pw-secret"})
        did, secret = self.hub.mint("AI helper", "helper")
        helper = Dev(self.hub, did, secret)
        refused = [("POST", "/v1/admin/invite/approve", helper.sealed("/v1/admin/invite/approve", "code_enc", {"code": "12345678"})),
                   ("POST", "/v1/lease", {"purpose": "live"}), ("POST", "/v1/lease/claim", {}), ("POST", "/v1/lease/heartbeat", {}),
                   ("GET", "/v1/keys", None), ("GET", "/v1/admin/secrets", None), ("GET", "/v1/admin/export", None),
                   ("POST", "/v1/logins/add", helper.sealed("/v1/logins/add", "login_enc", {"label": "x", "server": "http://x.example", "username": "a", "password": "b"})),
                   ("POST", "/v1/logins/remove", {"id": "x"}), ("POST", "/v1/streams/home", {"login_id": None}),
                   ("POST", "/v1/streams/household", helper.sealed("/v1/streams/household", "edit_enc", {"op": "tv_code", "pin": "1"})),
                   ("POST", "/v1/admin/pin", helper.sealed("/v1/admin/pin", "pin_enc", {"pin": "1234"})),
                   ("POST", "/v1/admin/keys", helper.sealed("/v1/admin/keys", "value_enc", {"name": "tmdb", "value": None})),
                   ("POST", "/v1/admin/logins/approve", {"id": "x"}), ("POST", "/v1/admin/devices/remove", {"device": "x"}),
                   ("POST", "/v1/admin/devices/prefs", {"device": "x"}), ("GET", "/v1/admin/reports?id=x", None),
                   ("POST", "/v1/sync", {"now": self.c.t, "cursor": 0, "changes": []}), ("GET", "/v1/feeds/bets", None),
                   ("POST", "/v1/device/name", {"name": "x"}), ("GET", "/v1/admin/feeds", None)]
        for method, path, obj in refused:
            st, out = helper.call(method, path, obj)
            self.assertEqual((403, "helper_not_allowed"), (st, out.get("error")), path)
            self.assertNotIn("pw-secret", json.dumps(out))
        for method, path in (("GET", "/v1/prove"), ("GET", "/v1/admin/status"), ("GET", "/v1/admin/devices"), ("GET", "/v1/admin/invites")):
            self.assertEqual(200, helper.call(method, path)[0], path)

    def test_an_unknown_role_is_refused_everything_but_prove(self):
        did, secret = self.hub.mint("Odd", "wizard")
        odd = Dev(self.hub, did, secret)
        self.assertEqual(200, odd.call("GET", "/v1/prove")[0])
        for method, path in (("GET", "/v1/keys"), ("POST", "/v1/lease"), ("GET", "/v1/admin/status")):
            self.assertEqual(403, odd.call(method, path, {} if method == "POST" else None)[0], path)


class IntroRemovalTest(unittest.TestCase):
    """1.36: the 1.30 intro finder is removed. A hub DB it wrote to still opens and works, and the old flag is ignored."""

    def test_an_old_db_with_intro_records_and_bookkeeping_opens_and_works(self):
        c = Clock()
        old = new_hub(c)
        path = old.db.execute("PRAGMA database_list")[0][2]
        tv, _ = pair(old, "Living room")
        admin, _ = pair(old, "Mac", purpose="admin")
        admin.add_login({"label": "KTV", "server": "http://ktv.example:80", "username": "acct1", "password": "pw1"})
        old.merge([rec("intro/s.tmdb.95480.s02e05", '{"start":62000,"end":102000,"src":"match"}', c.t, "hub"),
                   rec("intro/s.tmdb.95480.s02e06", None, c.t, "tv")])
        old.set_meta("intro_tried", '{"s.tmdb.95480.s02":1800000000000}')
        old.set_meta("intro_rejected", '["s.tmdb.95480.s02e06"]')
        c.t += 1000
        hub = h.Hub(path, bytes(32), clock=c, name="Test hub")
        self.assertIsNone(hub.meta("intro_tried"))         # the job's bookkeeping is dropped
        self.assertIsNone(hub.meta("intro_rejected"))
        tv.hub = admin.hub = hub
        st, out = tv.sync([rec("p/a/resume/x", '{"pos":1}', c.t, tv.id)])
        self.assertEqual(200, st)
        keys = {r["k"] for r in out["changes"]}
        self.assertIn("intro/s.tmdb.95480.s02e05", keys)   # old records are left alone, as ordinary records
        self.assertIn("p/a/resume/x", keys)
        st, got = tv.call("POST", "/v1/lease", {"purpose": "live"})
        self.assertEqual(200, st)
        self.assertNotIn("settle_ms", got)
        st, status = admin.call("GET", "/v1/admin/status")
        self.assertEqual(200, st)
        self.assertNotIn("intro_job", status)
        h.Hub(path, bytes(32), clock=c, name="Test hub")    # opening again is a no-op

    def test_serve_with_the_old_intro_job_flag_starts_and_says_it_is_ignored(self):
        import subprocess
        import sys
        d = tempfile.mkdtemp()
        key, db = os.path.join(d, "hub.key"), os.path.join(d, "hub.db")
        here = os.path.dirname(os.path.abspath(__file__))
        run = lambda *a, **kw: subprocess.run([sys.executable, os.path.join(here, "catseye_hub.py")] + list(a), cwd=d, capture_output=True, text=True, timeout=30, **kw)
        self.assertEqual(0, run("key-init", "--key-file", key).returncode)
        st = run("status", "--intro-job", "--db", db, "--key-file", key)
        self.assertEqual(0, st.returncode, st.stderr)
        self.assertIn("--intro-job is ignored", st.stdout)
        p = subprocess.Popen([sys.executable, os.path.join(here, "catseye_hub.py"), "serve", "--intro-job", "--db", db, "--key-file", key,
                              "--port", "0", "--bind", "127.0.0.1"], cwd=d, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        try:
            lines = []
            deadline = time.time() + 20
            while time.time() < deadline:
                line = p.stdout.readline()
                if not line:
                    break
                lines.append(line)
                if "Cats Eye hub" in line:
                    break
            out = "".join(lines)
            self.assertIn("--intro-job is ignored", out)
            self.assertIn("Cats Eye hub", out)
            self.assertIsNone(p.poll(), out)                 # still serving
        finally:
            p.terminate()
            p.wait(10)
            p.stdout.close()


class DatabaseLockTest(unittest.TestCase):  # 1.30.1: one connection, many threads
    def test_a_transaction_holds_the_database_until_it_ends(self):
        """Another thread's write waits for an open `with hub.db:` transaction instead of landing inside it."""
        hub = new_hub()
        inside, release, wrote = threading.Event(), threading.Event(), threading.Event()
        def tx():
            with hub.db:
                hub.db.execute("INSERT INTO meta(k,v) VALUES('tx','1')")
                inside.set()
                release.wait(5)
        a = threading.Thread(target=tx)
        a.start()
        self.assertTrue(inside.wait(5))
        b = threading.Thread(target=lambda: (hub.set_meta("other", "2"), wrote.set()))
        b.start()
        self.assertFalse(wrote.wait(0.3))                  # waits: the transaction is still open
        release.set()
        a.join(5); b.join(5)
        self.assertTrue(wrote.is_set())
        self.assertEqual(("1", "2"), (hub.meta("tx"), hub.meta("other")))

    def test_rows_are_fetched_and_counted_under_the_lock(self):
        hub = new_hub()
        rows = hub.db.execute("SELECT k FROM meta")
        self.assertIsInstance(rows, list)                  # nothing left to step outside the lock
        self.assertIsNotNone(rows.fetchone())
        hub.merge([{"k": "a", "v": None, "t": 1, "o": "tv"}])
        self.assertEqual(1, hub.db.execute("DELETE FROM records WHERE v IS NULL").rowcount)
        self.assertIsNone(hub.db.execute("SELECT k FROM records").fetchone())


class AvahiAdTest(unittest.TestCase):
    """1.40.1: the avahi ad that install.sh writes carries the same hub_id as the hub's own mDNS ad."""
    HERE = os.path.dirname(os.path.abspath(__file__))

    def setUp(self):
        self.d = tempfile.mkdtemp()
        self.addCleanup(__import__("shutil").rmtree, self.d)
        self.db, self.key = os.path.join(self.d, "data", "hub.db"), os.path.join(self.d, "keys", "hub.key")

    def cli(self, *args):
        buf, mask = io.StringIO(), os.umask(0o022)
        try:
            with contextlib.redirect_stdout(buf):
                h.main(list(args) + ["--db", self.db, "--key-file", self.key])
        finally:
            os.umask(mask)  # main() sets 077 for the process; later tests (the fetcher's modes) need theirs back
        return buf.getvalue().strip()

    def own_ad_txt(self, hub):
        m = h.Mdns.__new__(h.Mdns)  # answer() only, no socket
        m.hub, m.port = hub, 8765
        pkt = m.answer()
        i = pkt.index(b"hub_id=")
        return pkt[i:i + pkt[i - 1]].decode()

    def avahi_with_id(self, hub_id):
        """Runs install.sh's own avahi_with_id over the shipped template; returns (exit code, the TXT records)."""
        with open(os.path.join(self.HERE, "install.sh")) as f:
            text = f.read()
        fn = re.search(r"\navahi_with_id\(\) \{.*?\n\}\n", text, re.S)
        self.assertIsNotNone(fn, "install.sh avahi_with_id() not found")
        out = os.path.join(self.d, "out.service")
        r = subprocess.run(["bash", "-c", fn.group(0) + 'avahi_with_id "$1" "$2" "$3"', "x", hub_id,
                            os.path.join(self.HERE, "catseye-hub.avahi.service"), out])
        if r.returncode:
            return r.returncode, None
        with open(os.path.join(self.HERE, "catseye-hub.avahi.service")) as f:
            tmpl = f.read()
        with open(out) as f:
            got = f.read()
        # Exactly the shipped ad with one line added after v=2 (so it stays a well-formed avahi service group).
        v2 = "<txt-record>v=2</txt-record>\n"
        self.assertEqual(tmpl.replace(v2, v2 + "    <txt-record>hub_id=%s</txt-record>\n" % hub_id), got)
        return 0, re.findall(r"<txt-record>(.*?)</txt-record>", got)

    def test_hub_id_on_a_new_install_makes_the_database_and_matches_the_hub(self):
        self.cli("key-init")
        hid = self.cli("hub-id")
        self.assertRegex(hid, r"^[0-9a-f]{16}$")
        hub = h.Hub(self.db, h.load_key(self.key))
        self.assertEqual(hid, hub.hub_id)
        self.assertEqual("hub_id=" + hid, self.own_ad_txt(hub))

    def test_hub_id_reads_a_running_hub_without_writing(self):
        self.cli("key-init")
        hub = h.Hub(self.db, h.load_key(self.key))
        hub.set_meta("code", "12345678")  # Hub() would clear this; hub-id must not open it that way
        self.assertEqual(hub.hub_id, self.cli("hub-id"))
        self.assertEqual("12345678", hub.meta("code"))
        self.assertEqual(hub.hub_id, h.read_hub_id(self.db))
        self.assertIsNone(h.read_hub_id(os.path.join(self.d, "none.db")))

    def test_the_installed_avahi_ad_carries_the_same_hub_id_as_the_hubs_own(self):
        self.cli("key-init")
        hid = self.cli("hub-id")
        rc, txt = self.avahi_with_id(hid)
        self.assertEqual(0, rc)
        self.assertEqual(["v=2", "hub_id=" + hid], txt)
        self.assertIn("hub_id=" + hid, txt)
        self.assertIn(self.own_ad_txt(h.Hub(self.db, h.load_key(self.key))), txt)

    def test_a_bad_id_writes_nothing(self):
        for bad in ("", "Couldn't read", "0123456789abcdeg", "0123456789abcdef0", "</txt-record>x"):
            self.assertEqual(1, self.avahi_with_id(bad)[0], bad)

    def test_install_sh_checks_the_template_before_adding_the_id(self):
        with open(os.path.join(self.HERE, "install.sh")) as f:
            s = f.read()
        fetch, key, hid = (s.index('fetch catseye-hub.avahi.service "$TMP/avahi.service"'), s.index("catseye_hub.py\" key-init"),
                           s.index("catseye_hub.py\" hub-id"))
        self.assertLess(key, hid)
        self.assertLess(fetch, hid)
        self.assertNotIn("fetch catseye-hub.avahi.service /etc/avahi", s)  # never installed straight from the download


if __name__ == "__main__":
    unittest.main()
