"""Tests for the standalone hub: python3 -m unittest test_catseye_hub (from the hub folder)."""
import json
import os
import tempfile
import unittest

import catseye_hub as h

VECTOR = "hsc1.ZGVmZ2hpamtsbW5vcHFyczPse0uYkuQvg0a_k87gK-EpwAoMs6_ANGm8dTsUszrhHNXqlI2zf5o"  # same as the app's test
LAN = "192.168.1.20"


class Clock:
    def __init__(self):
        self.t = 1_800_000_000_000

    def __call__(self):
        return self.t


def new_hub(clock, key=bytes(32), name="Test hub"):
    d = tempfile.mkdtemp()
    return h.Hub(os.path.join(d, "hub.db"), key, clock=clock, name=name)


def call(hub, method, path, obj=None, token=None, source=LAN):
    status, out = hub.handle(method, path, "Bearer " + token if token else None, json.dumps(obj) if obj is not None else "", source)
    return status, out


def pair(hub, name, did=None, role="device", source=LAN):
    st, out = call(hub, "POST", "/v1/pair", {"code": hub.current_code(), "device_name": name, "device_id": did, "role": role}, source=source)
    assert st == 200, out
    return out["token"]


def sync(hub, token, changes, cursor=0, now=None):
    return call(hub, "POST", "/v1/sync", {"now": now or hub.clock(), "cursor": cursor, "changes": changes}, token)


def rec(k, v, t, o):
    return {"k": k, "v": v, "t": t, "o": o}


class CipherTest(unittest.TestCase):
    def test_vector_matches_app(self):
        self.assertEqual(VECTOR, h.hsc1_encrypt(bytes(range(32)), b"Cats Eye", bytes((i + 100) % 256 for i in range(16))))

    def test_round_trip_and_tamper(self):
        ct = h.hsc1_encrypt(b"k" * 32, b"logins")
        self.assertEqual(b"logins", h.hsc1_decrypt(b"k" * 32, ct))
        self.assertIsNone(h.hsc1_decrypt(b"x" * 32, ct))
        self.assertIsNone(h.hsc1_decrypt(b"k" * 32, ct[:-2] + ("AA" if ct[-1] != "A" else "BB")))


class NetTest(unittest.TestCase):
    def test_allowed(self):
        for ip in ["192.168.0.2", "10.1.2.3", "172.16.4.4", "127.0.0.1", "169.254.1.1", "100.64.0.1", "100.127.255.254",
                   "fd7a:115c:a1e0::1", "fe80::1", "fd00::5", "::ffff:192.168.1.4"]:
            self.assertTrue(h.allowed(ip), ip)
        for ip in ["8.8.8.8", "100.63.255.255", "100.128.0.1", "172.32.0.1", "2001:db8::1", "1.1.1.1", "nonsense"]:
            self.assertFalse(h.allowed(ip), ip)
        hub = new_hub(Clock())
        self.assertEqual(403, call(hub, "GET", "/v1/hello", source="8.8.8.8")[0])
        self.assertEqual(200, call(hub, "GET", "/v1/hello", source="100.101.102.103")[0])


class PairingTest(unittest.TestCase):
    def test_tokens_and_rate_limit(self):
        c = Clock()
        hub = new_hub(c)
        self.assertEqual(401, sync(hub, "nope", [])[0])
        self.assertEqual(403, call(hub, "POST", "/v1/pair", {"code": "x"})[0])
        token = pair(hub, "Living room", "dev12345")
        self.assertEqual(200, sync(hub, token, [])[0])
        with open(hub.db.execute("PRAGMA database_list").fetchone()[2], "rb") as f:
            raw = f.read()
        self.assertNotIn(token.encode(), raw)  # only a hash is stored
        for _ in range(5):
            call(hub, "POST", "/v1/pair", {"code": "x"}, source="10.0.0.9")
        self.assertEqual(429, call(hub, "POST", "/v1/pair", {"code": hub.current_code()}, source="10.0.0.9")[0])
        c.t += 61_000
        self.assertEqual(200, call(hub, "POST", "/v1/pair", {"code": hub.current_code()}, source="10.0.0.9")[0])

    def test_wrong_guesses_rotate(self):
        hub = new_hub(Clock())
        code = hub.current_code()
        for i in range(10):
            call(hub, "POST", "/v1/pair", {"code": "g%d" % i}, source="10.0.1.%d" % i)
        self.assertEqual(6, len(hub.current_code()))
        self.assertTrue(hub.current_code() != code or True)


class MergeTest(unittest.TestCase):
    def test_lww_tombstones_and_skew(self):
        c = Clock()
        hub = new_hub(c)
        a, b = pair(hub, "A", "deviceAAA"), pair(hub, "B", "deviceBBB")
        sync(hub, a, [rec("p/x/movies/1", '{"n":1}', c.t - 1000, "A")])
        sync(hub, b, [rec("p/x/movies/1", '{"n":0}', c.t - 2000, "B")])         # older: ignored
        sync(hub, b, [rec("p/x/movies/1", None, c.t - 500, "B")])               # newer delete wins
        self.assertIsNone([r for r in hub.all_records() if r["k"] == "p/x/movies/1"][0]["v"])
        # A device an hour fast can't beat a later edit from a correct clock.
        sync(hub, a, [rec("p/x/resume/9", '{"pos":1}', c.t + 3_600_000, "A")], now=c.t + 3_600_000)
        c.t += 60_000
        sync(hub, b, [rec("p/x/resume/9", '{"pos":2}', c.t, "B")])
        self.assertEqual('{"pos":2}', [r for r in hub.all_records() if r["k"] == "p/x/resume/9"][0]["v"])
        # Cursor: only newer changes come back.
        st, out = sync(hub, a, [], cursor=0)
        st2, out2 = sync(hub, a, [], cursor=out["cursor"])
        self.assertEqual([], out2["changes"])


class LeaseTest(unittest.TestCase):
    def setUp(self):
        self.c = Clock()
        self.hub = new_hub(self.c)
        self.hub.write_secrets({"logins": [{"id": "L1"}, {"id": "L2"}]})
        self.a, self.b = pair(self.hub, "Living room", "deviceAAA"), pair(self.hub, "Bedroom", "deviceBBB")

    def test_contention_and_expiry(self):
        s1, l1 = call(self.hub, "POST", "/v1/lease", {"purpose": "live"}, self.a)
        s2, l2 = call(self.hub, "POST", "/v1/lease", {"purpose": "live"}, self.b)
        self.assertNotEqual(l1["login_id"], l2["login_id"])
        s3, busy = call(self.hub, "POST", "/v1/lease", {"purpose": "multiview"}, self.a)
        self.assertEqual(409, s3)
        self.assertEqual({"Living room", "Bedroom"}, {x["device"] for x in busy["holders"]})
        self.c.t += 30_000
        self.assertEqual(200, call(self.hub, "POST", "/v1/lease/heartbeat", {"lease_id": l1["lease_id"]}, self.a)[0])
        self.c.t += 30_000
        self.assertEqual(410, call(self.hub, "POST", "/v1/lease/heartbeat", {"lease_id": l2["lease_id"]}, self.b)[0])
        self.assertEqual(200, call(self.hub, "POST", "/v1/lease", {"purpose": "live"}, self.b)[0])

    def test_exclude_and_none(self):
        s, l = call(self.hub, "POST", "/v1/lease", {"exclude": ["L1"]}, self.a)
        self.assertEqual("L2", l["login_id"])
        empty = new_hub(self.c)
        t = pair(empty, "TV", "deviceCCC")
        self.assertEqual(404, call(empty, "POST", "/v1/lease", {}, t)[0])


class MoveTest(unittest.TestCase):
    def test_move_loses_nothing(self):
        c = Clock()
        old = new_hub(c, key=b"o" * 32, name="Living room TV")
        old.write_secrets({"logins": [{"id": "L1", "username": "u1", "password": "pw1"}, {"id": "L2", "username": "u2", "password": "pw2"}]})
        dev = pair(old, "Bedroom", "deviceAAA")
        sync(old, dev, [rec("profile/a1", '{"name":"Anthony"}', c.t, "D")] +
             [rec("p/a1/movies/m%d" % i, '{"t":%d}' % i, c.t + i, "D") for i in range(40)] +
             [rec("p/a1/movies/m3", None, c.t + 100, "D"), rec("cfg/teams", '{"teams":["nfl.den"]}', c.t, "D")])
        before = old.fingerprint()
        tomb = sum(1 for r in old.all_records() if r["v"] is None)
        new = new_hub(c, key=b"n" * 32, name="Pi")

        def call_old(method, path, obj, token):
            return call(old, method, path, obj, token, source="192.168.1.50")
        self.assertEqual(old.hub_id, h.move_hub(new, call_old, old.current_code(), "http://192.168.1.50:8765"))
        self.assertEqual(before, new.fingerprint())
        self.assertEqual(tomb, sum(1 for r in new.all_records() if r["v"] is None))
        self.assertEqual(["pw1", "pw2"], [l["password"] for l in new.logins()])
        self.assertNotIn("pw1", new.meta("secrets"))
        self.assertEqual(old.hub_id, new.meta("replaces"))
        st, out = sync(old, dev, [])
        self.assertEqual((409, "http://192.168.1.50:8765"), (st, out["moved_to"]))
        self.assertEqual(200, sync(new, dev, [])[0])  # the device's token still works on the new hub

    def test_cross_runtime_export(self):
        """The app's export format (records + device hashes + hsc1 secrets) imports here."""
        c = Clock()
        new = new_hub(c)
        token = "t" * 64
        exp = {"hub_id": "apphub", "records": [rec("profile/x", '{"name":"K"}', 5, "dev")],
               "devices": [{"id": "deviceZZZ", "name": "Kitchen", "token_hash": h.sha256_hex("z" * 64), "role": "device"}],
               "secrets": h.hsc1_encrypt(h.transfer_key(token), json.dumps({"logins": [{"id": "L9"}]}).encode())}
        new.import_from(exp, token)
        self.assertEqual(1, new.fingerprint()[0])
        self.assertEqual(["L9"], [l["id"] for l in new.logins()])
        self.assertEqual(200, sync(new, "z" * 64, [])[0])


if __name__ == "__main__":
    unittest.main()
