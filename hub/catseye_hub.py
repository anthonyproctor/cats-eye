#!/usr/bin/env python3
"""
Cats Eye home hub: profiles, lists, history and resume points for every TV in the house, plus the shared
provider-login pool and stream leases. Python 3 standard library only, plus SQLite. Light enough for a
Raspberry Pi 3. Protocol: docs/hub-protocol.md (the app's built-in hub speaks the same protocol).

    python3 catseye_hub.py serve [--port 8765] [--db PATH] [--key-file PATH] [--name NAME] [--mdns]
    python3 catseye_hub.py code             # show the 6-digit pairing code (pair a TV with it)
    python3 catseye_hub.py status           # counts only
    python3 catseye_hub.py move-from http://OLD:PORT --code 123456 --self-url http://THIS:PORT

Privacy: this program never logs request bodies, tokens, logins or list contents. Logins are encrypted at rest
with a key file kept apart from the database.
"""
import argparse
import base64
import hashlib
import hmac
import ipaddress
import json
import os
import secrets
import socket
import sqlite3
import struct
import sys
import threading
import time
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

VERSION = 1
CODE_TTL = 10 * 60_000
LEASE_TTL = 45_000
PAIR_PER_MINUTE = 5
WRONG_BEFORE_ROTATE = 10
MAX_BODY = 4 * 1024 * 1024


def now_ms():
    return int(time.time() * 1000)


# --------------------------------------------------------------------------- cipher ("hsc1", same as the app)

def _hmac(key, *parts):
    h = hmac.new(key, digestmod=hashlib.sha256)
    for p in parts:
        h.update(p)
    return h.digest()


def _stream(enc_key, nonce, data):
    out = bytearray(len(data))
    i = 0
    off = 0
    while off < len(data):
        block = _hmac(enc_key, nonce, struct.pack(">Q", i))
        for j in range(min(32, len(data) - off)):
            out[off + j] = data[off + j] ^ block[j]
        off += 32
        i += 1
    return bytes(out)


def hsc1_encrypt(key, plain, nonce=None):
    nonce = nonce or secrets.token_bytes(16)
    enc, mac = _hmac(key, b"enc"), _hmac(key, b"mac")
    ct = _stream(enc, nonce, plain)
    tag = _hmac(mac, b"hsc1", nonce, ct)
    return "hsc1." + base64.urlsafe_b64encode(nonce + ct + tag).decode().rstrip("=")


def hsc1_decrypt(key, token):
    if not isinstance(token, str) or not token.startswith("hsc1."):
        return None
    s = token[5:]
    try:
        raw = base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))
    except Exception:
        return None
    if len(raw) < 48:
        return None
    nonce, ct, tag = raw[:16], raw[16:-32], raw[-32:]
    enc, mac = _hmac(key, b"enc"), _hmac(key, b"mac")
    if not hmac.compare_digest(tag, _hmac(mac, b"hsc1", nonce, ct)):
        return None
    return _stream(enc, nonce, ct)


def transfer_key(token):
    return _hmac(token.encode(), b"catseye-move-v1")


def sha256_hex(s):
    return hashlib.sha256(s.encode()).hexdigest()


# --------------------------------------------------------------------------- network rules

TAILSCALE4 = ipaddress.ip_network("100.64.0.0/10")
TAILSCALE6 = ipaddress.ip_network("fd7a:115c:a1e0::/48")


def allowed(ip):
    """Home network and Tailscale only: RFC 1918, link-local, ULA, loopback, 100.64.0.0/10, fd7a:115c:a1e0::/48."""
    try:
        a = ipaddress.ip_address(ip)
    except ValueError:
        return False
    if isinstance(a, ipaddress.IPv6Address) and a.ipv4_mapped:
        a = a.ipv4_mapped
    if isinstance(a, ipaddress.IPv4Address):
        return a.is_private and not a.is_unspecified and (
            a in ipaddress.ip_network("10.0.0.0/8") or a in ipaddress.ip_network("172.16.0.0/12")
            or a in ipaddress.ip_network("192.168.0.0/16") or a.is_loopback or a.is_link_local) or a in TAILSCALE4
    return a.is_loopback or a.is_link_local or a in ipaddress.ip_network("fc00::/7") or a in TAILSCALE6


# --------------------------------------------------------------------------- merge rules

def beats(a, b):
    """Last writer wins: later timestamp; on a tie the larger origin id."""
    return a["t"] > b["t"] or (a["t"] == b["t"] and a["o"] > b["o"])


def correct_skew(rec, device_now, hub_now):
    offset = hub_now - device_now
    t = rec["t"] + offset if abs(offset) > 2000 else rec["t"]
    return dict(rec, t=min(t, hub_now))


def valid_record(r):
    return (isinstance(r, dict) and isinstance(r.get("k"), str) and isinstance(r.get("t"), int)
            and isinstance(r.get("o"), str) and (r.get("v") is None or isinstance(r.get("v"), str)))


# --------------------------------------------------------------------------- the hub

class Hub:
    def __init__(self, db_path, key, clock=now_ms, name=None):
        self.clock = clock
        self.key = key
        self.lock = threading.RLock()
        self.db = sqlite3.connect(db_path, check_same_thread=False)
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.executescript("""
            CREATE TABLE IF NOT EXISTS meta(k TEXT PRIMARY KEY, v TEXT);
            CREATE TABLE IF NOT EXISTS records(k TEXT PRIMARY KEY, v TEXT, t INTEGER, o TEXT, seq INTEGER);
            CREATE INDEX IF NOT EXISTS records_seq ON records(seq);
            CREATE TABLE IF NOT EXISTS devices(id TEXT PRIMARY KEY, name TEXT, token_hash TEXT, role TEXT, last_seen INTEGER);
        """)
        if self.meta("hub_id") is None:
            self.set_meta("hub_id", secrets.token_hex(8))
            self.set_meta("seq", "0")
        if name:
            self.set_meta("name", name)
        if self.meta("name") is None:
            self.set_meta("name", socket.gethostname() or "Hub")
        self.leases = {}
        self.attempts = {}
        self.wrong_total = 0
        self.on_code = None  # callback(code) when a new pairing code is made

    # meta
    def meta(self, k):
        row = self.db.execute("SELECT v FROM meta WHERE k=?", (k,)).fetchone()
        return row[0] if row else None

    def set_meta(self, k, v):
        with self.db:
            if v is None:
                self.db.execute("DELETE FROM meta WHERE k=?", (k,))
            else:
                self.db.execute("INSERT INTO meta(k,v) VALUES(?,?) ON CONFLICT(k) DO UPDATE SET v=excluded.v", (k, str(v)))

    @property
    def hub_id(self):
        return self.meta("hub_id")

    @property
    def name(self):
        return self.meta("name")

    # pairing code
    def rotate(self):
        code = "".join(str(secrets.randbelow(10)) for _ in range(6))
        self.set_meta("code", code)
        self.set_meta("code_expires", self.clock() + CODE_TTL)
        self.wrong_total = 0
        if self.on_code:
            self.on_code(code)
        return code

    def current_code(self):
        with self.lock:
            if self.meta("code") is None or self.clock() > int(self.meta("code_expires") or 0):
                return self.rotate()
            return self.meta("code")

    # secrets
    def read_secrets(self):
        ct = self.meta("secrets")
        plain = hsc1_decrypt(self.key, ct) if ct else None
        return json.loads(plain) if plain else {}

    def write_secrets(self, obj):
        self.set_meta("secrets", hsc1_encrypt(self.key, json.dumps(obj, separators=(",", ":")).encode()))

    def logins(self):
        return [l for l in self.read_secrets().get("logins") or [] if isinstance(l, dict)]

    # records
    def all_records(self):
        return [{"k": k, "v": v, "t": t, "o": o} for k, v, t, o in self.db.execute("SELECT k,v,t,o FROM records")]

    def merge(self, recs):
        changed = 0
        seq = int(self.meta("seq") or 0)
        with self.db:
            for r in recs:
                cur = self.db.execute("SELECT v,t,o FROM records WHERE k=?", (r["k"],)).fetchone()
                if cur is None or beats(r, {"v": cur[0], "t": cur[1], "o": cur[2]}):
                    seq += 1
                    self.db.execute("INSERT INTO records(k,v,t,o,seq) VALUES(?,?,?,?,?) ON CONFLICT(k) DO UPDATE SET "
                                    "v=excluded.v,t=excluded.t,o=excluded.o,seq=excluded.seq",
                                    (r["k"], r["v"], r["t"], r["o"], seq))
                    changed += 1
            self.db.execute("INSERT INTO meta(k,v) VALUES('seq',?) ON CONFLICT(k) DO UPDATE SET v=excluded.v", (str(seq),))
        return changed

    # requests ---------------------------------------------------------------
    def auth(self, header):
        token = (header or "").replace("Bearer ", "", 1).strip()
        if not token:
            return None
        h = sha256_hex(token)
        for row in self.db.execute("SELECT id,name,token_hash,role FROM devices"):
            if hmac.compare_digest(row[2], h):
                with self.db:
                    self.db.execute("UPDATE devices SET last_seen=? WHERE id=?", (self.clock(), row[0]))
                return {"id": row[0], "name": row[1], "role": row[3]}
        return None

    def handle(self, method, path, auth_header, body, source):
        with self.lock:
            return self._handle(method, path, auth_header, body, source)

    def _handle(self, method, path, auth_header, body, source):
        if not allowed(source):
            return 403, {"error": "not_allowed"}
        p = path.split("?")[0].rstrip("/")
        moved = self.meta("moved_to")
        if method == "GET" and p == "/v1/hello":
            return 200, {"service": "catseye-hub", "version": VERSION, "hub_id": self.hub_id, "name": self.name,
                         "devices": self.db.execute("SELECT COUNT(*) FROM devices").fetchone()[0],
                         "moved_to": moved, "replaces": self.meta("replaces")}
        try:
            m = json.loads(body) if body else {}
            if not isinstance(m, dict):
                m = {}
        except ValueError:
            m = None
        if method == "POST" and p == "/v1/pair":
            return self.pair(m, source)
        if moved and p != "/v1/admin/export":
            return 409, {"error": "moved", "moved_to": moved, "hub_id": self.meta("moved_hub_id")}
        dev = self.auth(auth_header)
        if dev is None:
            return 401, {"error": "unauthorized"}
        if m is None:
            return 400, {"error": "bad_request"}
        if method == "POST" and p == "/v1/sync":
            return self.sync(dev, m)
        if method == "GET" and p == "/v1/secrets":
            return 200, self.read_secrets()
        if method == "PUT" and p == "/v1/secrets":
            self.write_secrets(m)
            return 200, {"ok": True}
        if method == "POST" and p == "/v1/lease":
            return self.lease(dev, m)
        if method == "POST" and p == "/v1/lease/heartbeat":
            return self.heartbeat(dev, m)
        if method == "POST" and p == "/v1/lease/release":
            self.leases.pop(m.get("lease_id"), None)
            return 200, {"ok": True}
        if method == "GET" and p == "/v1/devices":
            return 200, {"devices": [{"id": r[0], "name": r[1], "role": r[2], "last_seen": r[3]}
                                     for r in self.db.execute("SELECT id,name,role,last_seen FROM devices")]}
        if method == "GET" and p == "/v1/admin/export":
            if dev["role"] != "hub":
                return 403, {"error": "hub_role_needed"}
            return self.export((auth_header or "").replace("Bearer ", "", 1).strip())
        if method == "POST" and p == "/v1/admin/moved":
            if dev["role"] != "hub":
                return 403, {"error": "hub_role_needed"}
            self.set_meta("moved_to", m.get("moved_to"))
            self.set_meta("moved_hub_id", m.get("hub_id"))
            self.leases.clear()
            return 200, {"ok": True}
        return 404, {"error": "not_found"}

    def pair(self, m, source):
        now = self.clock()
        q = [t for t in self.attempts.get(source, []) if now - t <= 60_000]
        if len(q) >= PAIR_PER_MINUTE:
            self.attempts[source] = q
            return 429, {"error": "too_many_attempts"}
        q.append(now)
        self.attempts[source] = q
        if not isinstance(m, dict):
            return 400, {"error": "bad_request"}
        code = self.current_code()
        if not hmac.compare_digest(str(m.get("code", "")).encode(), code.encode()):
            self.wrong_total += 1
            if self.wrong_total >= WRONG_BEFORE_ROTATE:
                self.rotate()
            return 403, {"error": "wrong_code"}
        role = "hub" if m.get("role") == "hub" else "device"
        did = m.get("device_id")
        if not (isinstance(did, str) and 8 <= len(did) <= 64 and all(c.isalnum() or c in "_-" for c in did)):
            did = secrets.token_hex(8)
        token = secrets.token_hex(32)
        name = str(m.get("device_name") or "Device")[:40]
        with self.db:
            self.db.execute("INSERT INTO devices(id,name,token_hash,role,last_seen) VALUES(?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET "
                            "name=excluded.name,token_hash=excluded.token_hash,role=excluded.role,last_seen=excluded.last_seen",
                            (did, name, sha256_hex(token), role, now))
        self.rotate()
        return 200, {"token": token, "device_id": did, "hub_id": self.hub_id, "name": self.name}

    def sync(self, dev, m):
        now = self.clock()
        device_now = m.get("now") if isinstance(m.get("now"), int) else now
        incoming = [correct_skew(r, device_now, now) for r in (m.get("changes") or []) if valid_record(r)]
        self.merge(incoming)
        cursor = m.get("cursor") if isinstance(m.get("cursor"), int) else 0
        sent = {r["k"] for r in incoming}
        out = [{"k": k, "v": v, "t": t, "o": o} for k, v, t, o, s in self.db.execute("SELECT k,v,t,o,seq FROM records")
               if s > cursor or k in sent]
        return 200, {"now": now, "cursor": int(self.meta("seq") or 0), "changes": out}

    def expire(self):
        now = self.clock()
        for k in [k for k, l in self.leases.items() if l["expires"] < now]:
            del self.leases[k]

    def lease(self, dev, m):
        self.expire()
        logins = self.logins()
        if not logins:
            return 404, {"error": "no_logins"}
        exclude = set(x for x in (m.get("exclude") or []) if isinstance(x, str))
        held = {l["login_id"] for l in self.leases.values()}
        free = next((l for l in logins if l.get("id") and l["id"] not in held and l["id"] not in exclude), None)
        if free is None:
            return 409, {"error": "busy", "holders": [{"device": l["device_name"], "login_id": l["login_id"], "purpose": l["purpose"]}
                                                    for l in self.leases.values()]}
        lid = secrets.token_hex(12)
        self.leases[lid] = {"login_id": free["id"], "device_id": dev["id"], "device_name": dev["name"],
                            "expires": self.clock() + LEASE_TTL, "purpose": str(m.get("purpose") or "play")}
        return 200, {"lease_id": lid, "login_id": free["id"], "ttl": LEASE_TTL // 1000}

    def heartbeat(self, dev, m):
        self.expire()
        l = self.leases.get(m.get("lease_id"))
        if not l or l["device_id"] != dev["id"]:
            return 410, {"error": "lease_gone"}
        l["expires"] = self.clock() + LEASE_TTL
        return 200, {"ok": True, "ttl": LEASE_TTL // 1000}

    def export(self, token):
        devices = [{"id": r[0], "name": r[1], "token_hash": r[2], "role": r[3]}
                   for r in self.db.execute("SELECT id,name,token_hash,role FROM devices WHERE role != 'hub'")]
        plain = json.dumps(self.read_secrets(), separators=(",", ":")).encode()
        return 200, {"hub_id": self.hub_id, "name": self.name, "records": self.all_records(), "devices": devices,
                     "secrets": hsc1_encrypt(transfer_key(token), plain)}

    # moving -----------------------------------------------------------------
    def import_from(self, export, token):
        self.merge([r for r in export.get("records") or [] if valid_record(r)])
        with self.db:
            for d in export.get("devices") or []:
                if isinstance(d, dict) and d.get("id") and d.get("token_hash"):
                    self.db.execute("INSERT OR IGNORE INTO devices(id,name,token_hash,role,last_seen) VALUES(?,?,?,?,0)",
                                    (d["id"], str(d.get("name") or "Device")[:40], d["token_hash"], d.get("role") or "device"))
        theirs = hsc1_decrypt(transfer_key(token), export.get("secrets") or "")
        if theirs:
            theirs = json.loads(theirs)
            ours = self.read_secrets()
            logins = {}
            for l in (theirs.get("logins") or []) + (ours.get("logins") or []):
                if isinstance(l, dict) and l.get("id"):
                    logins[l["id"]] = l
            self.write_secrets({"logins": list(logins.values()),
                                "opensubtitles": ours.get("opensubtitles") or theirs.get("opensubtitles")})
        self.set_meta("replaces", export.get("hub_id"))

    def mint_device(self, name, role="device"):
        did, token = secrets.token_hex(8), secrets.token_hex(32)
        with self.db:
            self.db.execute("INSERT INTO devices(id,name,token_hash,role,last_seen) VALUES(?,?,?,?,?)",
                            (did, name[:40], sha256_hex(token), role, self.clock()))
        return did, token

    def fingerprint(self):
        live = sorted((r for r in self.all_records() if r["v"] is not None and r["k"].startswith(("profile/", "p/", "cfg/"))),
                      key=lambda r: r["k"])
        md = hashlib.sha256()
        for r in live:
            md.update((r["k"] + "\0" + r["v"] + "\1").encode())
        return len(live), md.hexdigest()[:16]


def move_hub(new_hub, call_old, code, self_url):
    """'Move hub here': pair with the old hub as a hub, copy everything, then tell it where the hub went."""
    st, pr = call_old("POST", "/v1/pair", {"code": code, "device_name": new_hub.name, "role": "hub"}, None)
    if st != 200:
        raise RuntimeError("Pairing with the old hub failed: %s" % pr.get("error"))
    token = pr["token"]
    st, exp = call_old("GET", "/v1/admin/export", None, token)
    if st != 200:
        raise RuntimeError("Export failed (%s)" % st)
    new_hub.import_from(exp, token)
    _, old_token = new_hub.mint_device(pr.get("name") or "Old hub")
    call_old("POST", "/v1/admin/moved", {"moved_to": self_url, "hub_id": new_hub.hub_id, "device_token": old_token}, token)
    return pr.get("hub_id")


def http_caller(base):
    def call(method, path, obj, token):
        data = json.dumps(obj).encode() if obj is not None and method != "GET" else None
        req = urllib.request.Request(base.rstrip("/") + path, data=data, method=method,
                                     headers={"Content-Type": "application/json", **({"Authorization": "Bearer " + token} if token else {})})
        try:
            with urllib.request.urlopen(req, timeout=20) as r:
                return r.status, json.loads(r.read() or b"{}")
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read() or b"{}")
    return call


# --------------------------------------------------------------------------- HTTP

def make_handler(hub):
    class Handler(BaseHTTPRequestHandler):
        server_version = "catseye-hub"
        sys_version = ""

        def log_message(self, *args):  # never log requests
            pass

        def _go(self, method):
            n = int(self.headers.get("Content-Length") or 0)
            if n > MAX_BODY:
                return self._send(413, {"error": "too_large"})
            body = self.rfile.read(n).decode("utf-8", "replace") if n else ""
            status, obj = hub.handle(method, self.path, self.headers.get("Authorization"), body, self.client_address[0])
            self._send(status, obj)

        def _send(self, status, obj):
            data = json.dumps(obj, separators=(",", ":")).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(data)

        def do_GET(self):
            self._go("GET")

        def do_POST(self):
            self._go("POST")

        def do_PUT(self):
            self._go("PUT")
    return Handler


# --------------------------------------------------------------------------- mDNS (just enough to be found)

def lan_ip():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("10.255.255.255", 1))  # no packet is sent; this only picks the outgoing interface
        return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"
    finally:
        s.close()


def _name(n):
    return b"".join(bytes([len(p)]) + p.encode() for p in n.rstrip(".").split(".")) + b"\0"


def _read_name(data, off):
    labels, jumped, end = [], False, off
    for _ in range(64):
        ln = data[off]
        if ln == 0:
            off += 1
            break
        if ln & 0xC0 == 0xC0:
            if not jumped:
                end = off + 2
            off = ((ln & 0x3F) << 8) | data[off + 1]
            jumped = True
            continue
        labels.append(data[off + 1: off + 1 + ln].decode("utf-8", "replace"))
        off += 1 + ln
    return ".".join(labels).lower() + ".", (end if jumped else off)


class Mdns(threading.Thread):
    """Answers _catseye._tcp.local queries with PTR, SRV, TXT and A records. Announces at start."""
    SERVICE = "_catseye._tcp.local."

    def __init__(self, hub, port):
        super().__init__(daemon=True)
        self.hub, self.port = hub, port
        self.sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
        self.sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        if hasattr(socket, "SO_REUSEPORT"):
            self.sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)
        self.sock.bind(("", 5353))
        self.sock.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, socket.inet_aton("224.0.0.251") + socket.inet_aton("0.0.0.0"))
        self.sock.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 255)

    def answer(self):
        inst = "%s.%s" % (self.hub.name.replace(".", " ")[:40], self.SERVICE)
        host = "catseye-%s.local." % self.hub.hub_id[:8]
        txt = [b"v=1", ("hub_id=%s" % self.hub.hub_id).encode()]
        if self.hub.meta("replaces"):
            txt.append(("replaces=%s" % self.hub.meta("replaces")).encode())
        txt_rdata = b"".join(bytes([len(t)]) + t for t in txt)
        recs = [
            (_name(self.SERVICE), 12, 0x0001, 4500, _name(inst)),
            (_name(inst), 33, 0x8001, 120, struct.pack(">HHH", 0, 0, self.port) + _name(host)),
            (_name(inst), 16, 0x8001, 4500, txt_rdata),
            (_name(host), 1, 0x8001, 120, socket.inet_aton(lan_ip())),
        ]
        out = struct.pack(">HHHHHH", 0, 0x8400, 0, len(recs), 0, 0)
        for name, rtype, cls, ttl, rdata in recs:
            out += name + struct.pack(">HHIH", rtype, cls, ttl, len(rdata)) + rdata
        return out

    def run(self):
        for _ in range(2):
            self.sock.sendto(self.answer(), ("224.0.0.251", 5353))
            time.sleep(1)
        while True:
            try:
                data, addr = self.sock.recvfrom(9000)
                if len(data) < 12 or data[2] & 0x80:  # ignore responses
                    continue
                qd = struct.unpack(">H", data[4:6])[0]
                off, hit = 12, False
                for _ in range(qd):
                    name, off = _read_name(data, off)
                    off += 4
                    if name == self.SERVICE or name.endswith("." + self.SERVICE):
                        hit = True
                if hit:
                    self.sock.sendto(self.answer(), ("224.0.0.251", 5353))
            except Exception:
                continue


# --------------------------------------------------------------------------- command line

def load_key(path):
    """The secrets key lives in its own file (0600), apart from the database."""
    if not os.path.exists(path):
        os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, "wb") as f:
            f.write(secrets.token_bytes(32))
    with open(path, "rb") as f:
        key = f.read()
    if len(key) != 32:
        sys.exit("The key file must hold 32 bytes: %s" % path)
    return key


def main(argv=None):
    ap = argparse.ArgumentParser(description="Cats Eye home hub")
    ap.add_argument("command", choices=["serve", "code", "status", "move-from"])
    ap.add_argument("url", nargs="?")
    ap.add_argument("--db", default=os.environ.get("CATSEYE_DB", "/var/lib/catseye-hub/hub.db"))
    ap.add_argument("--key-file", default=os.environ.get("CATSEYE_KEY", "/etc/catseye-hub/hub.key"))
    ap.add_argument("--port", type=int, default=int(os.environ.get("CATSEYE_PORT", "8765")))
    ap.add_argument("--bind", default=os.environ.get("CATSEYE_BIND", "0.0.0.0"))
    ap.add_argument("--name")
    ap.add_argument("--mdns", action="store_true")
    ap.add_argument("--code")
    ap.add_argument("--self-url")
    a = ap.parse_args(argv)
    os.makedirs(os.path.dirname(os.path.abspath(a.db)), exist_ok=True)
    hub = Hub(a.db, load_key(a.key_file), name=a.name)
    if a.command == "code":
        print("Pairing code: %s  (valid about 10 minutes)" % hub.current_code())
    elif a.command == "status":
        n, fp = hub.fingerprint()
        devs = hub.db.execute("SELECT COUNT(*) FROM devices").fetchone()[0]
        print("Hub %s (%s): %d records, %d devices, %d logins, fingerprint %s%s" % (
            hub.name, hub.hub_id, n, devs, len(hub.logins()), fp, ", moved to " + hub.meta("moved_to") if hub.meta("moved_to") else ""))
    elif a.command == "move-from":
        if not (a.url and a.code and a.self_url):
            sys.exit("move-from needs the old hub's URL, --code and --self-url")
        old = move_hub(hub, http_caller(a.url), a.code, a.self_url)
        n, fp = hub.fingerprint()
        print("Moved hub %s here: %d records, fingerprint %s. Devices will follow." % (old, n, fp))
    else:
        hub.on_code = lambda c: print("Pairing code: %s  (valid about 10 minutes)" % c, flush=True)
        # Always show a code at start (a fresh one if the stored one expired).
        print("Pairing code: %s  (valid about 10 minutes)" % hub.current_code(), flush=True) if hub.meta("code") and \
            hub.clock() <= int(hub.meta("code_expires") or 0) else hub.rotate()
        srv = ThreadingHTTPServer((a.bind, a.port), make_handler(hub))
        if a.mdns:
            try:
                Mdns(hub, a.port).start()
            except OSError as e:
                print("mDNS off (%s). Devices can still use the address." % e.strerror, flush=True)
        print("Cats Eye hub '%s' on port %d. Sync only works while this hub is on." % (hub.name, a.port), flush=True)

        def rotate_loop():  # show a fresh code when the old one expires
            while True:
                time.sleep(30)
                with hub.lock:
                    if hub.clock() > int(hub.meta("code_expires") or 0):
                        hub.rotate()
        threading.Thread(target=rotate_loop, daemon=True).start()
        srv.serve_forever()


if __name__ == "__main__":
    main()
