"""Tests for the standalone hub, protocol v2: python3 -m unittest test_catseye_hub (from the hub folder)."""
import hashlib
import hmac
import json
import os
import secrets
import socket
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


if __name__ == "__main__":
    unittest.main()
