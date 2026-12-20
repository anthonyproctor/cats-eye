#!/usr/bin/env python3
"""
Cats Eye home hub: profiles, lists, history and resume points for every TV in the house, plus the shared
provider-login pool and stream leases. Python 3 and SQLite, plus Debian's python3-cryptography (v3 keys). Light enough for a
Raspberry Pi 3. Protocol: docs/hub-protocol.md, version 3 (pairing: docs/design/pairing-v3.md; the app's built-in hub speaks the same protocol).

    python3 catseye_hub.py serve [--port 8765] [--db PATH] [--key-file PATH] [--name NAME] [--mdns]
    python3 catseye_hub.py code [--admin | --move]   # an 8-digit code: pair a TV, the admin CLI, or a new hub
    python3 catseye_hub.py status                    # counts only
    python3 catseye_hub.py move-from http://OLD:PORT --code 12345678 --self-url http://THIS:PORT
    python3 catseye_hub.py key-init | reports

Privacy: never logs request bodies, codes, keys, logins or list contents. Logins, device keys and codes are
encrypted at rest with a key file kept apart from the database.
"""
import argparse
import base64
import calendar
import collections
import concurrent.futures
import hashlib
import hmac
import ipaddress
import json
import math
import os
import re
import secrets
import selectors
import socket
import sqlite3
import struct
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

from cryptography.exceptions import InvalidSignature, InvalidTag
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF

VERSION = 3
HUB_VERSION = "1.40.1"           # the hub release (VERSION is the protocol)
SETUP_TTL = 60 * 60_000          # 1.38: a TV paired with `code --setup` may create the first PIN within this
CODE_DIGITS = 8
CODE_TTL = 10 * 60_000
LEASE_TTL = 45_000
SETTLE_MS = 8_000                 # 1.35: how long after a revoke handover a lease answer says settle_ms
SILENT_MARGIN = 5_000             # a holder that can't renew stops by its lease deadline (1.17 TVs 5 s before it,
                                  # 1.16 TVs within about 5 s after it): a bumped login is held this much past it
PLAY_BEAT = 2                     # seconds between lease heartbeats while playing (1.17 priority: a revoke lands fast)
PREEMPT_PURPOSES = ("live", "vod", "play", "multiview")  # a priority TV preempts only for a main stream or (1.35) a
                                  # multiview tile; never for tests or guide previews
DEVICE_LEASE_CAP = 2              # 1.35: leases one device may hold at once (pending and revoked-but-holding count)
MV_REPEAT_MS = 5 * 60_000         # 1.35: a multiview preempt never bumps the same device twice within this
BEAT_PURPOSES = ("live", "multiview")  # 1.35: a heartbeat may switch its own lease between these (the tile role)
PREEMPT_LOG = 3600_000            # preemptions shown in status for an hour
PIN_RE = re.compile(r"[0-9]{4,8}")
PIN_WRONG_BUDGET = 10             # wrong household admin PINs per hour, then PIN writes are locked for the rest of it
PAIR_PER_MINUTE = 5
WRONG_BUDGET = 20                 # wrong guesses (pair codes and invite approvals) per hour, then pairing closes
WRONG_WINDOW = 3600_000
KDF_ITER = 100_000
SIG_WINDOW = 10 * 60_000          # how old a signed request may be
FUTURE_SKEW = 60_000              # how far ahead of the hub's clock it may be stamped (P-M3; clients retry on bad_time)
NONCE_CAP = 4096                  # nonces remembered per device for the whole window; beyond this, refuse (never evict)
PAIR_TTL = 2 * 60_000             # a started pairing run (or an approved invite run) must finish within this
INVITE_TTL = 72 * 3600_000
INVITE_REQ_TTL = 10 * 60_000
PENDING_CAP = 10
PAIR_RUNS_PER_ADDR = 2            # 1.38 review M1: live pairing runs one address may hold (of PENDING_CAP in all)
UNPAIRED_CAP = 20
ATTEMPT_IPS_CAP = 1000
STATUS_TTL = 10 * 60_000
TOMBSTONE_TTL = 30 * 86_400_000
BODY_CAP = 256 * 1024             # a signed /v1/sync from a known device (the only large inbound body)
REPORT_CAP = 64 * 1024
PREAUTH_CAP = 16 * 1024           # every other request, and anything not from a known device with a fresh time (N-H2)
BUFFER_BUDGET = 24 * 1024 * 1024  # all bodies being read at once, across connections
LENGTH_RE = re.compile(r"[0-9]{1,10}")
TS_RE = re.compile(r"[0-9]{1,16}")
HEADER_CAP = 16 * 1024
REQUEST_DEADLINE = 10.0
WORKERS = 10                      # requests handled at once; up to MAX_OPEN connections wait cheaply in the selector
QUEUE_MAX = 2 * WORKERS           # complete requests waiting for or in a worker; more get 503 (N-H2)
MAX_OPEN = 512                    # connections being read plus requests queued
LAST_SEEN_EVERY = 60_000
PURPOSES = {"device": "device", "admin": "admin", "move": "hub", "setup": "device"}
# 1.38: what each role may call once signed in. Anything not listed answers 403; an unknown role gets only /v1/prove.
# helper (the 1.40 AI role, not mintable yet) never leases, reads keys or secrets, approves an invite or touches the PIN.
HELPER_ALLOWED = {("GET", "/v1/prove"), ("GET", "/v1/admin/status"), ("GET", "/v1/admin/devices"), ("GET", "/v1/admin/invites"),
                  ("POST", "/v1/admin/invite"), ("POST", "/v1/admin/devices/rename"), ("POST", "/v1/status")}
KNOWN_ROLES = ("device", "admin", "hub")
FEEDS_DIR = os.environ.get("CATSEYE_FEEDS_STATE", "/var/lib/catseye-feeds")
FEEDS = ("bets", "fantasy")
SEALED = {"/v1/logins/add": "login_enc", "/v1/admin/keys": "value_enc", "/v1/admin/invite/approve": "code_enc",
          "/v1/streams/household": "edit_enc", "/v1/admin/pin": "pin_enc"}
FEED_CAP = 64 * 1024
FEED_STALE = 10 * 60


def now_ms():
    return int(time.time() * 1000)


def clean(s, n=40):
    """Names from the network: no control characters, bounded."""
    return re.sub(r"[\x00-\x1f\x7f-\x9f]", "", str(s or ""))[:n]


def query_param(path, name):
    return urllib.parse.parse_qs(urllib.parse.urlparse(path).query).get(name, [""])[0]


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


def sha256_hex(s):
    return hashlib.sha256(s.encode() if isinstance(s, str) else s).hexdigest()


# --------------------------------------------------------------------------- v2 signing (same as the app)

def device_key(secret):
    """The signing key both sides derive from a device's secret."""
    return sha256_hex(secret).encode()


def request_sig(key, method, path, ts, nonce, body):
    msg = "catseye-v2\n%s\n%s\n%s\n%s\n%s" % (method, path, ts, nonce, sha256_hex(body or b""))
    return hmac.new(key, msg.encode(), hashlib.sha256).hexdigest()


def response_sig(key, nonce, status, body):
    msg = "catseye-v2-resp\n%s\n%d\n%s" % (nonce, status, sha256_hex(body or b""))
    return hmac.new(key, msg.encode(), hashlib.sha256).hexdigest()


def payload_key(key, nonce):
    return _hmac(key, b"payload", nonce.encode())


def kdf(code, salt):
    return hashlib.pbkdf2_hmac("sha256", code.encode(), salt.encode(), KDF_ITER, 64)


# --------------------------------------------------------------------------- v3 pairing (docs/design/pairing-v3.md)
#
# SPEKE (ISO/IEC 11770-4, with identities and both public values in the key confirmation) over the RFC 3526
# 2048-bit MODP group. The generator comes from the one-time code, so neither a recorded exchange nor a rogue
# hub or TV gets anything to test code guesses against offline: each run is one online guess at most. The hub
# also signs the transcript with its P-256 identity key, which the device pins. Modular exponentiation is
# Python's built-in pow (the cryptography package's FFDH can't take a code-derived generator); exponents are
# fresh per run.

MODP_P = int(
    "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74020BBEA63B139B22514A08798E3404DDEF9519B3CD"
    "3A431B302B0A6DF25F14374FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7EDEE386BFB5A899FA5AE9F"
    "24117C4B1FE649286651ECE45B3DC2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F83655D23DCA3AD961C62F356208552"
    "BB9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3BE39E772C180E86039B2783A2EC07A28FB5C55DF0"
    "6F4C52C9DE2BCBF6955817183995497CEA956AE515D2261898FA051015728E5A8AACAA68FFFFFFFFFFFFFFFF", 16)
MODP_Q = (MODP_P - 1) // 2
PAKE_LEN = 256          # bytes in a group element
PAKE_EXP_BITS = 320     # ephemeral exponent size (NIST SP 800-56A: at least 2x the 112-bit strength)


def pake_generator(code, kind, sid):
    """g = H(kind, sid, code)^2 mod p: in the prime-order subgroup, and unrelated across codes."""
    h = b"".join(hashlib.sha512(("catseye-pake-v3|%d|%s|%s|%s" % (i, kind, sid, code)).encode()).digest() for i in range(5))
    g = pow(int.from_bytes(h, "big") % MODP_P, 2, MODP_P)
    if g in (0, 1):  # never happens for a hash output; refuse rather than run with a weak generator
        raise ValueError("bad generator")
    return g


def pake_valid(y):
    return isinstance(y, int) and 1 < y < MODP_P - 1 and pow(y, MODP_Q, MODP_P) == 1


def pake_enc(y):
    return y.to_bytes(PAKE_LEN, "big").hex()


def pake_dec(s):
    if not isinstance(s, str) or not re.fullmatch(r"[0-9a-f]{%d}" % (2 * PAKE_LEN), s):
        return None
    y = int(s, 16)
    return y if pake_valid(y) else None


class Pake:
    """One side of one SPEKE run."""

    def __init__(self, code, kind, sid):
        g = pake_generator(code, kind, sid)
        self.x = secrets.randbits(PAKE_EXP_BITS) | (1 << (PAKE_EXP_BITS - 1))
        self.public = pow(g, self.x, MODP_P)

    def shared(self, peer):
        z = pow(peer, self.x, MODP_P)
        if z in (0, 1, MODP_P - 1):
            raise ValueError("bad peer value")
        return z.to_bytes(PAKE_LEN, "big")


def pake_transcript(kind, sid, a_hex, b_hex, hub_id, sign_pub, box_pub):
    return hashlib.sha256(("catseye-v3|%s|%s|%s|%s|%s|%s|%s" % (kind, sid, a_hex, b_hex, hub_id, sign_pub, box_pub)).encode()).digest()


def pake_keys(z, t):
    """(device confirm, hub confirm key, seal key) from the shared value and the transcript hash."""
    return (_hmac(z, b"dev-confirm", t).hex(), _hmac(z, b"hub-confirm", t), _hmac(z, b"seal", t))


def hub_done_mac(hub_key, t, device_id, hub_id, role, secret_enc):
    return hmac.new(hub_key, t + ("|%s|%s|%s|%s" % (device_id, hub_id, role, secret_enc)).encode(), hashlib.sha256).hexdigest()


# --------------------------------------------------------------------------- hub identity (P-256), pinned by devices

def b64(b):
    return base64.b64encode(b).decode()


def unb64(s):
    try:
        return base64.b64decode(s, validate=True)
    except (ValueError, TypeError):
        return None


def spki(pub):
    return b64(pub.public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo))


def load_spki(s):
    try:
        k = serialization.load_der_public_key(unb64(s) or b"")
    except (ValueError, TypeError):
        return None
    return k if isinstance(k, ec.EllipticCurvePublicKey) and isinstance(k.curve, ec.SECP256R1) else None


def hub_fingerprint_keys(sign_pub, box_pub):
    """What a person compares: 64 bits of SHA-256 over both identity keys."""
    h = sha256_hex("catseye-hub-v3|%s|%s" % (sign_pub, box_pub))[:16].upper()
    return " ".join(h[i:i + 4] for i in range(0, 16, 4))


def verify_hub_sig(sign_pub, data, sig_b64):
    k = load_spki(sign_pub)
    sig = unb64(sig_b64 or "")
    if k is None or not sig:
        return False
    try:
        k.verify(sig, data, ec.ECDSA(hashes.SHA256()))
        return True
    except InvalidSignature:
        return False


def _seal_key(z, eph, aad):
    return HKDF(algorithm=hashes.SHA256(), length=32, salt=eph, info=b"catseye-ecs1|" + aad).derive(z)


def seal_to(box_pub, plain, aad):
    """ECIES to the pinned hub box key: ephemeral P-256 ECDH, HKDF-SHA256, AES-256-GCM. "ecs1." + b64url(eph || iv || ct)."""
    pub = load_spki(box_pub) if isinstance(box_pub, str) else box_pub
    eph = ec.generate_private_key(ec.SECP256R1())
    eph_pub = eph.public_key().public_bytes(serialization.Encoding.X962, serialization.PublicFormat.UncompressedPoint)
    iv = secrets.token_bytes(12)
    ct = AESGCM(_seal_key(eph.exchange(ec.ECDH(), pub), eph_pub, aad)).encrypt(iv, plain, aad)
    return "ecs1." + base64.urlsafe_b64encode(eph_pub + iv + ct).decode().rstrip("=")


def open_sealed(box_priv, token, aad):
    if not isinstance(token, str) or not token.startswith("ecs1.") or len(token) > 400_000:
        return None
    try:
        raw = base64.urlsafe_b64decode(token[5:] + "=" * (-len(token[5:]) % 4))
        if len(raw) < 65 + 12 + 16:
            return None
        eph_pub, iv, ct = raw[:65], raw[65:77], raw[77:]
        peer = ec.EllipticCurvePublicKey.from_encoded_point(ec.SECP256R1(), eph_pub)
        return AESGCM(_seal_key(box_priv.exchange(ec.ECDH(), peer), eph_pub, aad)).decrypt(iv, ct, aad)
    except (ValueError, InvalidTag, TypeError):
        return None


def seal_aad(path, nonce):
    """Sealed fields are bound to the one request that carries them."""
    return ("%s|%s" % (path.split("?")[0], nonce)).encode()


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


def private_url(url):
    """'moved' and repoints only ever go to a home-network address."""
    try:
        u = urllib.parse.urlparse(url)
        return u.scheme == "http" and u.hostname is not None and allowed(u.hostname)
    except ValueError:
        return False


def host_ok(host_header):
    """DNS-rebinding guard: an IP literal, localhost, catseye*.local or <this host>.local."""
    if not host_header:
        return False
    h = host_header.strip().lower()
    if h.startswith("["):
        h = h[1:h.find("]")] if "]" in h else h
    elif h.count(":") == 1:
        h = h.split(":")[0]
    try:
        ipaddress.ip_address(h)
        return True
    except ValueError:
        pass
    me = (socket.gethostname() or "").lower().split(".")[0]
    return h in ("localhost", me + ".local") or (h.startswith("catseye") and h.endswith(".local"))


# --------------------------------------------------------------------------- merge rules

def beats(a, b):
    """Last writer wins: later timestamp; on a tie the larger origin id."""
    return a["t"] > b["t"] or (a["t"] == b["t"] and a["o"] > b["o"])


def correct_skew(rec, device_now, hub_now, device_id):
    """Only the device's own records are shifted by its clock offset (M3)."""
    if rec["o"] != device_id:
        return dict(rec, t=min(rec["t"], hub_now))
    offset = hub_now - device_now
    t = rec["t"] + offset if abs(offset) > 2000 else rec["t"]
    return dict(rec, t=min(t, hub_now))


def valid_record(r):
    return (isinstance(r, dict) and isinstance(r.get("k"), str) and len(r["k"]) <= 512 and isinstance(r.get("t"), int)
            and isinstance(r.get("o"), str) and len(r["o"]) <= 64
            and (r.get("v") is None or (isinstance(r.get("v"), str) and len(r["v"]) <= 16384)))


# --------------------------------------------------------------------------- Game Companion feeds (1.9)

FEED_SCHEMA = {
    "bets": {"ticker": str, "title": str, "side": str, "count": int, "avg_price": (int, type(None)), "last_price": (int, type(None)),
             "status": str, "result": str},
    "fantasy": {"player": str, "pro_team": str, "position": str, "slot": str, "projected": (int, float, type(None)),
                "actual": (int, float, type(None)), "game_id": (str, type(None))},
}


MATCHUP_SCHEMA = {"period": int, "score": (int, float, type(None)), "projected": (int, float, type(None)), "opp_name": str,
                  "opp_score": (int, float, type(None)), "opp_projected": (int, float, type(None))}
# 1.24: ESPN's chance to win (whole percent). Optional, so a fetcher from before 1.24 still passes.
MATCHUP_OPTIONAL = {"win_prob": (int, type(None))}


def matchup_ok(snap):
    """matchup.json: {"matchup": the fixed schema or null, "error"}."""
    if not isinstance(snap, dict) or set(snap) != {"matchup", "error"} or snap["error"] not in (None, "auth"):
        return False
    m = snap["matchup"]
    if m is None:
        return True
    if not (isinstance(m, dict) and set(MATCHUP_SCHEMA) <= set(m) <= set(MATCHUP_SCHEMA) | set(MATCHUP_OPTIONAL) and len(m["opp_name"]) <= 60):
        return False
    both = dict(MATCHUP_SCHEMA, **MATCHUP_OPTIONAL)
    if not all(_typed(m[k], both[k]) for k in m):
        return False
    return m.get("win_prob") is None or 0 <= m["win_prob"] <= 100


def _typed(v, t):
    """isinstance, but true/false is never a number and a float must be finite (1.33: Python's json reads NaN)."""
    if isinstance(v, bool) or not isinstance(v, t):
        return False
    return not isinstance(v, float) or math.isfinite(v)


def feed_ok(name, snap):
    """A snapshot from the catseye-feeds fetcher, trusted only as data: the fixed schema or nothing."""
    if name == "matchup":
        return matchup_ok(snap)
    if name == "league":
        return league_ok(snap)
    if name == "around":
        return around_ok(snap)
    if not isinstance(snap, dict) or set(snap) - {"rows", "error"} or not isinstance(snap.get("rows"), list) or len(snap["rows"]) > 100:
        return False
    if snap.get("error") not in (None, "auth", "too_large"):
        return False
    schema = FEED_SCHEMA[name]
    return all(isinstance(r, dict) and set(r) == set(schema) and all(_typed(r[k], t) for k, t in schema.items())
               for r in snap["rows"])


# 1.33: league.json, the Fantasy page's data. It rides as `league` inside /v1/feeds/fantasy (no new endpoint), checked
# here on a fixed schema: exact keys, types (true/false is never a number), finite numbers in bounds, short clean text,
# capped counts. Anything off it means league: null, with the rest of the answer intact.
_TEXT_BAD = re.compile(r"[\x00-\x1f\x7f-\x9f\u061c\u200b-\u200f\u202a-\u202e\u2060-\u2069\ufeff]")
NFL_ABBR = {"ATL", "BUF", "CHI", "CIN", "CLE", "DAL", "DEN", "DET", "GB", "TEN", "IND", "KC", "LV", "LAR", "MIA", "MIN", "NE",
            "NO", "NYG", "NYJ", "PHI", "ARI", "PIT", "LAC", "SF", "SEA", "TB", "WSH", "CAR", "JAX", "BAL", "HOU"}
LEAGUE_KEYS = {"v", "as_of", "error", "season", "week", "matchup_period", "final_week", "regular_weeks", "week_kind",
               "round", "next_round", "me", "opp", "lineup", "opp_lineup", "standings", "games"}
LEAGUE_DATA = LEAGUE_KEYS - {"v", "as_of", "error"}


def _i(v, lo, hi, null=False):
    return (null and v is None) or (type(v) is int and lo <= v <= hi)


def _f(v, lo, hi, null=True):
    """A finite number in [lo, hi] (int or float, never a bool), or None when [null]."""
    if v is None:
        return null
    return type(v) in (int, float) and math.isfinite(v) and lo <= v <= hi


def _t(v, n, null=False, choices=None):
    if v is None:
        return null
    return isinstance(v, str) and len(v) <= n and not _TEXT_BAD.search(v) and (choices is None or v in choices)


def _keys(d, keys):
    return isinstance(d, dict) and set(d) == keys


LG_TEAM = {"id", "name", "abbrev", "wins", "losses", "ties", "seed", "score", "projected", "win_prob"}
LG_SLOT = {"slot", "player_id", "name", "position", "pro_team", "actual", "projected", "injury", "event_id"}
LG_STAND = {"id", "name", "abbrev", "wins", "losses", "ties", "pf", "pa", "seed", "streak", "clinch"}
LG_GAME = {"pro_team", "event_id", "kickoff", "at_home", "opp", "final"}
SLOT_NAMES = {"QB", "RB", "WR", "TE", "D/ST", "K", "Bench", "IR", "FLEX", "Starter"}
POSITION_NAMES = {"QB", "RB", "WR", "TE", "K", "D/ST", ""}
INJURIES = {"OUT", "DOUBTFUL", "QUESTIONABLE", "INJURY_RESERVE", "SUSPENSION", "DAY_TO_DAY"}
EVENT_ID = re.compile(r"[0-9]{1,15}")


def _lg_team(t):
    return (_keys(t, LG_TEAM) and _i(t["id"], 1, 999) and _t(t["name"], 40) and _t(t["abbrev"], 6)
            and all(_i(t[k], 0, 30, null=True) for k in ("wins", "losses", "ties")) and _i(t["seed"], 1, 20, null=True)
            and _f(t["score"], -100, 500) and _f(t["projected"], -100, 500) and _i(t["win_prob"], 0, 100, null=True))


def _lg_slot(r):
    if not _keys(r, LG_SLOT) or type(r["player_id"]) is not int:
        return False
    pid = r["player_id"]
    return ((1 <= pid < 10 ** 12 or -16999 <= pid <= -16000) and _t(r["slot"], 10, choices=SLOT_NAMES) and _t(r["name"], 40)
            and _t(r["position"], 4, choices=POSITION_NAMES) and _t(r["pro_team"], 3, choices=NFL_ABBR | {""})
            and _f(r["actual"], -50, 300) and _f(r["projected"], -50, 300) and _t(r["injury"], 14, null=True, choices=INJURIES)
            and (r["event_id"] is None or (isinstance(r["event_id"], str) and EVENT_ID.fullmatch(r["event_id"]) is not None)))


def _lg_stand(r):
    return (_keys(r, LG_STAND) and _i(r["id"], 1, 999) and _t(r["name"], 40) and _t(r["abbrev"], 6)
            and all(_i(r[k], 0, 30, null=True) for k in ("wins", "losses", "ties")) and _f(r["pf"], 0, 20000) and _f(r["pa"], 0, 20000)
            and _i(r["seed"], 1, 20, null=True) and _t(r["streak"], 3) and re.fullmatch(r"([WLT][0-9]{1,2})?", r["streak"]) is not None
            and _t(r["clinch"], 1, choices={"", "x", "z"}))


def _lg_game(g, season):
    lo, hi = calendar.timegm((season, 8, 1, 0, 0, 0)) * 1000, calendar.timegm((season + 1, 3, 1, 0, 0, 0)) * 1000
    return (_keys(g, LG_GAME) and _t(g["pro_team"], 3, choices=NFL_ABBR) and isinstance(g["event_id"], str)
            and EVENT_ID.fullmatch(g["event_id"]) is not None and _i(g["kickoff"], lo, hi) and type(g["at_home"]) is bool
            and _t(g["opp"], 3, choices=NFL_ABBR | {""}) and type(g["final"]) is bool)


def league_ok(snap):
    """league.json from catseye-feeds: the full shape, or the empty one (every data field null) with an error."""
    if not _keys(snap, LEAGUE_KEYS) or not _i(snap["v"], 1, 1) or snap["error"] not in (None, "auth", "too_large"):
        return False
    if not _i(snap["as_of"], 0, 10 ** 14, null=True):
        return False
    if all(snap[k] is None for k in LEAGUE_DATA):
        return snap["error"] is not None
    s = snap
    if not (_i(s["season"], 2000, 2100) and _i(s["week"], 1, 30) and _i(s["matchup_period"], 1, 30) and _i(s["final_week"], 1, 30, null=True)
            and _i(s["regular_weeks"], 1, 30, null=True) and s["as_of"] is not None
            and _t(s["week_kind"], 8, choices={"regular", "playoff", "bye", "none", "off"}) and _t(s["round"], 20)
            and _t(s["next_round"], 20, null=True) and _lg_team(s["me"]) and (s["opp"] is None or _lg_team(s["opp"]))):
        return False
    lists = (("lineup", 20, _lg_slot), ("opp_lineup", 20, _lg_slot), ("standings", 20, _lg_stand), ("games", 40, lambda g: _lg_game(g, s["season"])))
    return all(isinstance(s[k], list) and len(s[k]) <= n and all(ok(x) for x in s[k]) for k, n, ok in lists)



# 1.40: around.json, every other matchup this period plus the season's phase and end (docs/hub-protocol.md, around). Its
# own file and its own key in the fantasy answer: anything off it means around: null, his own matchup untouched.
AROUND_KEYS = {"v", "as_of", "error", "season", "phase", "week", "matchup_period", "me_out", "champion", "my_place",
               "draft_ms", "next_season", "places", "matchups", "games"}
AR_MATCHUP = {"id", "round", "tier", "state", "winner", "home", "away", "home_lineup", "away_lineup"}


def _ar_matchup(m):
    return (_keys(m, AR_MATCHUP) and _i(m["id"], 0, 10 ** 6) and _t(m["round"], 20) and _t(m["tier"], 12, choices={"regular", "playoff", "consolation"})
            and _t(m["state"], 5, choices={"pre", "live", "final"}) and _t(m["winner"], 4, null=True, choices={"home", "away", "tie"})
            and _lg_team(m["home"]) and _lg_team(m["away"])
            and all(isinstance(m[k], list) and len(m[k]) <= 10 and all(_lg_slot(r) for r in m[k]) for k in ("home_lineup", "away_lineup")))


def around_ok(snap):
    if not _keys(snap, AROUND_KEYS) or not _i(snap["v"], 1, 1) or snap["error"] not in (None, "auth", "too_large", "unavailable"):
        return False
    if not _i(snap["as_of"], 0, 10 ** 14, null=True) or not all(isinstance(snap[k], list) for k in ("matchups", "games", "places")):
        return False
    if snap["phase"] is None:  # the empty shape: an error, no data
        return snap["error"] is not None and not snap["matchups"] and not snap["games"] and not snap["places"] and all(
            snap[k] is None for k in AROUND_KEYS - {"v", "as_of", "error", "matchups", "games", "places"})
    s = snap
    champ = s["champion"]
    return (_i(s["season"], 2000, 2100) and _t(s["phase"], 8, choices={"regular", "playoffs", "done", "off"}) and _i(s["week"], 1, 30)
            and _i(s["matchup_period"], 1, 30) and type(s["me_out"]) is bool and _i(s["my_place"], 1, 40, null=True)
            and (champ is None or (_keys(champ, {"id", "name"}) and _i(champ["id"], 1, 999) and _t(champ["name"], 40)))
            and _i(s["draft_ms"], 0, 10 ** 14, null=True) and _i(s["next_season"], 2000, 2101, null=True)
            and len(s["matchups"]) <= 10 and all(_ar_matchup(m) for m in s["matchups"])
            and len(s["games"]) <= 40 and all(_lg_game(g, s["season"]) for g in s["games"])
            and len(s["places"]) <= 20 and all(_keys(p, {"id", "place"}) and _i(p["id"], 1, 999) and _i(p["place"], 1, 40) for p in s["places"]))


class FeedReader:
    """The hub's side of the fetcher: reads its snapshot files (never the key or cookies, which it can't see) and
    touches a want file so the fetcher wakes. File reads happen outside the hub's main lock."""

    def __init__(self, state_dir):
        self.out = os.path.join(state_dir, "out")
        self.want_dir = os.path.join(state_dir, "want")
        self.lock = threading.Lock()
        self.snaps = {}  # name -> (mtime_ns, snapshot or None)

    def refresh(self, name):
        path = os.path.join(self.out, name + ".json")
        try:
            st = os.stat(path)
        except OSError:
            with self.lock:
                self.snaps.pop(name, None)
            return
        with self.lock:
            if name in self.snaps and self.snaps[name][0] == st.st_mtime_ns:
                return
        snap = None
        if st.st_size <= FEED_CAP:
            try:
                with open(path, "rb") as f:
                    snap = json.loads(f.read(FEED_CAP + 1))
            except (OSError, ValueError, RecursionError):  # a deep [[[[ under 64 KB (review N4)
                snap = None
            if not feed_ok(name, snap):
                snap = None
        with self.lock:
            self.snaps[name] = (st.st_mtime_ns, snap)

    def get(self, name):
        with self.lock:
            return self.snaps.get(name)

    def poke(self, name):
        """Wakes the fetcher for one feed (1.33: bets.want or fantasy.want, so Fantasy doesn't also poll Kalshi).
        For 1.33 only, feeds.want too: a fetcher from before 1.33 reads only that file, so a hub installed alone
        would otherwise stop Bets and Fantasy (review S2). A 1.33 fetcher ignores it once a per-feed file exists."""
        if name not in FEEDS:
            return
        for want in (os.path.join(self.want_dir, name + ".want"), os.path.join(self.want_dir, "feeds.want")):
            try:
                os.utime(want)
            except FileNotFoundError:
                try:
                    with open(want, "a"):
                        pass
                except OSError:
                    pass
            except OSError:
                pass


def valid_feeds_allow(v):
    return (isinstance(v, dict) and set(v) <= set(FEEDS)
            and all(isinstance(v[k], list) and len(v[k]) <= 50 and all(isinstance(d, str) and re.fullmatch(r"[A-Za-z0-9_-]{8,64}", d) for d in v[k]) for k in v))


# --------------------------------------------------------------------------- the hub

class Rows(list):
    """A statement's rows, fetched while the lock was held (so nobody steps the cursor later, outside it)."""
    rowcount = -1

    def fetchone(self):
        return self[0] if self else None

    def fetchall(self):
        return list(self)


class LockedDB:
    """The hub's one sqlite connection, serialized on the hub's lock (1.30.1). Every statement runs and is fully
    fetched under the lock, and `with db:` holds the lock for the whole transaction, so no thread (HTTP handlers,
    the mDNS responder, the startup banner, the CLI commands) can use the connection at the same
    time as another, whether or not its caller remembered to take the lock. The lock is the hub's re-entrant lock,
    so code that already holds it is unaffected."""

    def __init__(self, conn, lock):
        self.conn, self.lock = conn, lock

    def execute(self, sql, params=()):
        with self.lock:
            cur = self.conn.execute(sql, params)
            rows = Rows(cur.fetchall())
            rows.rowcount = cur.rowcount
            return rows

    def executescript(self, script):
        with self.lock:
            return self.conn.executescript(script)

    def commit(self):
        with self.lock:
            self.conn.commit()

    def close(self):
        with self.lock:
            self.conn.close()

    def __enter__(self):
        self.lock.acquire()
        try:
            self.conn.__enter__()
        except BaseException:
            self.lock.release()
            raise
        return self

    def __exit__(self, *exc):
        try:
            return self.conn.__exit__(*exc)
        finally:
            self.lock.release()


class PinExists(Exception):
    """`code --setup` once a PIN is set."""


class Hub:
    def __init__(self, db_path, key, clock=now_ms, name=None, feeds_dir=None):
        self.clock = clock
        self.db_path = db_path
        self.feeds = FeedReader(feeds_dir or FEEDS_DIR)
        self.key = key
        self.lock = threading.RLock()
        self.reports_dir = os.path.join(os.path.dirname(os.path.abspath(db_path)), "reports")
        os.makedirs(os.path.dirname(os.path.abspath(db_path)), mode=0o700, exist_ok=True)
        self.db = LockedDB(sqlite3.connect(db_path, check_same_thread=False), self.lock)
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.executescript("""
            CREATE TABLE IF NOT EXISTS meta(k TEXT PRIMARY KEY, v TEXT);
            CREATE TABLE IF NOT EXISTS records(k TEXT PRIMARY KEY, v TEXT, t INTEGER, o TEXT, seq INTEGER);
            CREATE INDEX IF NOT EXISTS records_seq ON records(seq);
            CREATE TABLE IF NOT EXISTS devices(id TEXT PRIMARY KEY, name TEXT, token_hash TEXT, role TEXT, last_seen INTEGER);
            CREATE TABLE IF NOT EXISTS nonces(did TEXT, nonce TEXT, until INTEGER, PRIMARY KEY(did, nonce));
        """)
        cols = [r[1] for r in self.db.execute("PRAGMA table_info(devices)")]
        if "cursor" not in cols:
            self.db.execute("ALTER TABLE devices ADD COLUMN cursor INTEGER DEFAULT 0")
        if "home_login" not in cols:  # 1.17 stream priority: defaults are no home login and not priority
            self.db.execute("ALTER TABLE devices ADD COLUMN home_login TEXT")
        if "priority" not in cols:
            self.db.execute("ALTER TABLE devices ADD COLUMN priority INTEGER DEFAULT 0")
        if "setup_until" not in cols:  # 1.38: the setup right lives here (never in memory, never in an export)
            self.db.execute("ALTER TABLE devices ADD COLUMN setup_until INTEGER")
        with self.db:  # v1 kept token hashes in plain text; they're v2 keys now, so encrypt them
            for did, th in list(self.db.execute("SELECT id, token_hash FROM devices")):
                if th and not th.startswith("enc:"):
                    self.db.execute("UPDATE devices SET token_hash=? WHERE id=?", ("enc:" + hsc1_encrypt(self.key, th.encode()), did))
        if self.meta("hub_id") is None:
            self.set_meta("hub_id", secrets.token_hex(8))
            self.set_meta("seq", "0")
        if name:
            self.set_meta("name", clean(name))
        if self.meta("name") is None:
            self.set_meta("name", "Cats Eye hub")  # 1.38 (F19): not the hostname
        self.set_meta("code", None)  # v1 kept the code in plain text
        # 1.36: the 1.30 intro finder is gone. Its bookkeeping in meta is dropped; `intro/` records an older hub wrote
        # stay as ordinary records (TVs from 1.36 on ignore them), so nothing a TV synced is rewritten here.
        for k in ("intro_tried", "intro_rejected"):
            if self.meta(k) is not None:
                self.set_meta(k, None)
        self.set_meta("code_expires", None)
        self.load_identity()
        self.started = self.clock()  # requests stamped before this start are refused (the nonce cache is new)
        self.pair_runs = collections.OrderedDict()  # sid -> started v3 pairing run
        self.invite_results = collections.OrderedDict()  # device name -> "joined" | "wrong_code"
        self.leases = {}
        self.revoked = {}                         # lease id -> a lease the hub took back for a priority TV
        self.preemptions = collections.deque(maxlen=50)
        self.mv_bumped = self.load_mv_bumped()    # 1.35: device id -> when a multiview preempt last took its lease
        self.attempts = collections.OrderedDict()
        self.status = {}
        self.unpaired_seen = collections.OrderedDict()
        self.pending = collections.OrderedDict()  # rid -> invite request
        self.approved = {}                        # rid -> pickup payload
        self.nonces = {}                          # device id -> {nonce: when it can no longer be replayed}
        with self.db:  # P-M3: future-stamped nonces outlive a restart (the `started` check covers the rest)
            self.db.execute("DELETE FROM nonces WHERE until < ?", (self.started,))
        for did, n, until in self.db.execute("SELECT did, nonce, until FROM nonces"):
            self.nonces.setdefault(did, {})[n] = until
        self.seen_write = {}
        self.syncs = 0
        self.refresh_known()

    def refresh_known(self):
        """Device ids, readable by the selector thread without the lock (it only decides how much body to read)."""
        self.known = frozenset(r[0] for r in self.db.execute("SELECT id FROM devices"))

    def body_cap(self, method, path, headers):
        """How much body the selector may buffer for this request, before the signature can be checked (N-H2).
        Only a fresh request from a known device gets more than PREAUTH_CAP, and only on the routes that need it."""
        p = path.split("?")[0].rstrip("/")
        want = BODY_CAP if p == "/v1/sync" else REPORT_CAP if p == "/v1/reports" else PREAUTH_CAP
        if want == PREAUTH_CAP:
            return want
        did, ts = headers.get("x-ce-device"), headers.get("x-ce-ts") or ""
        if did not in self.known or not TS_RE.fullmatch(ts) or abs(self.clock() - int(ts)) > SIG_WINDOW:
            return PREAUTH_CAP
        return want

    # identity: P-256 keys that devices pin (sign: transcripts; box: sealed request fields) -----------
    def load_identity(self):
        plain = hsc1_decrypt(self.key, self.meta("identity") or "")
        ident = json.loads(plain) if plain else None
        if not ident:
            def pk(k):
                return b64(k.private_bytes(serialization.Encoding.DER, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
            ident = {"sign": pk(ec.generate_private_key(ec.SECP256R1())), "box": pk(ec.generate_private_key(ec.SECP256R1()))}
            self.set_meta("identity", hsc1_encrypt(self.key, json.dumps(ident).encode()))
        self.sign_priv = serialization.load_der_private_key(unb64(ident["sign"]), None)
        self.box_priv = serialization.load_der_private_key(unb64(ident["box"]), None)
        self.sign_pub, self.box_pub = spki(self.sign_priv.public_key()), spki(self.box_priv.public_key())
        self.hub_fp = hub_fingerprint_keys(self.sign_pub, self.box_pub)

    def sign(self, data):
        return b64(self.sign_priv.sign(data, ec.ECDSA(hashes.SHA256())))

    def identity(self):
        return {"hub_id": self.hub_id, "name": self.name, "sign_pub": self.sign_pub, "box_pub": self.box_pub, "fingerprint": self.hub_fp}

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

    # codes: encrypted at rest; the purpose (and so the role) is chosen here, never by the device ----------
    def new_code(self, purpose="device", reopen=True):
        """`catseye_hub.py code`: a fresh code for [purpose]. Also reopens pairing after the wrong-guess budget.
        One code is live at a time (v3: a pairing run is keyed to a single code). 1.38: a setup code is refused once a
        PIN exists, and making one clears every older setup right."""
        with self.lock:
            if purpose == "setup":
                if self.read_secrets().get("admin_pin"):
                    raise PinExists()
                self.clear_setup_rights()
            for p in PURPOSES:
                self.burn_code(p)
            self.pair_runs.clear()
            code = "".join(str(secrets.randbelow(10)) for _ in range(CODE_DIGITS))
            self.set_meta("code_" + purpose, hsc1_encrypt(self.key, code.encode()))
            self.set_meta("code_%s_exp" % purpose, self.clock() + CODE_TTL)
            if reopen:  # only the hub shell (`code`) resets the wrong-guess budget and reopens pairing; tv_code never does
                self.set_meta("wrong", "[]")
                self.set_meta("closed", None)
            return code

    def active_code(self, purpose):
        if self.clock() > int(self.meta("code_%s_exp" % purpose) or 0):
            return None
        plain = hsc1_decrypt(self.key, self.meta("code_" + purpose) or "")
        return plain.decode() if plain else None

    def clear_setup_rights(self):
        with self.db:
            self.db.execute("UPDATE devices SET setup_until=NULL")

    def setup_until(self, did):
        row = self.db.execute("SELECT setup_until FROM devices WHERE id=?", (did,)).fetchone()
        return row[0] if row else None

    def pin_reset(self):
        """`catseye_hub.py pin-reset` (a shell on the hub already holds hub.key, so this grants nothing new)."""
        with self.lock:
            sec = self.read_secrets()
            sec.pop("admin_pin", None)
            self.write_secrets(sec)
            self.set_meta("pin_wrong", None)
            self.clear_setup_rights()

    def burn_code(self, purpose):
        self.set_meta("code_" + purpose, None)
        self.set_meta("code_%s_exp" % purpose, None)

    def wrong_guess(self):
        now = self.clock()
        w = [t for t in json.loads(self.meta("wrong") or "[]") if now - t < WRONG_WINDOW] + [now]
        self.set_meta("wrong", json.dumps(w[-(WRONG_BUDGET + 5):]))
        if len(w) >= WRONG_BUDGET:
            self.set_meta("closed", "1")
            for p in PURPOSES:
                self.burn_code(p)

    def closed(self):
        return self.meta("closed") == "1"

    def rate_ok(self, source, limit=PAIR_PER_MINUTE):
        now = self.clock()
        q = [t for t in self.attempts.pop(source, []) if now - t <= 60_000]
        if len(q) >= limit:
            self.attempts[source] = q
            return False
        self.attempts[source] = q + [now]
        while len(self.attempts) > ATTEMPT_IPS_CAP:
            self.attempts.popitem(last=False)
        return True

    # devices --------------------------------------------------------------------
    def device_row(self, did):
        r = self.db.execute("SELECT id,name,token_hash,role,last_seen,cursor FROM devices WHERE id=?", (did,)).fetchone()
        if not r:
            return None
        th = r[2] or ""
        key = hsc1_decrypt(self.key, th[4:]) if th.startswith("enc:") else th.encode()
        return {"id": r[0], "name": r[1], "key": key, "role": r[3], "last_seen": r[4] or 0, "cursor": r[5] or 0}

    def mint(self, name, role, want_id=None):
        """A new device. A requested id that's already taken is never reused (no takeover)."""
        did = want_id if isinstance(want_id, str) and re.fullmatch(r"[A-Za-z0-9_-]{8,64}", want_id) else None
        if did is None or self.device_row(did) is not None:
            did = secrets.token_hex(8)
        secret = secrets.token_hex(32)
        with self.db:
            self.db.execute("INSERT INTO devices(id,name,token_hash,role,last_seen,cursor) VALUES(?,?,?,?,?,0)",
                            (did, clean(name) or "Device", "enc:" + hsc1_encrypt(self.key, device_key(secret)), role, self.clock()))
        self.refresh_known()
        return did, secret

    def rename_device(self, ref, new):
        """Admin: rename a device by its id or its current name (1.17: two TVs shared "SHIELD Android TV")."""
        new = clean(new).strip()
        if not isinstance(ref, str) or not ref.strip() or not new:
            return 400, {"error": "bad_request"}
        rows = list(self.db.execute("SELECT id,name FROM devices"))
        hit = [r for r in rows if r[0] == ref] or [r for r in rows if r[1] == ref]
        if not hit:
            return 404, {"error": "no_device"}
        if len(hit) > 1:
            return 409, {"error": "ambiguous", "ids": [r[0] for r in hit]}
        did = hit[0][0]
        if any(r[1] == new and r[0] != did for r in rows):
            return 409, {"error": "name_taken"}
        with self.db:
            self.db.execute("UPDATE devices SET name=? WHERE id=?", (new, did))
        self.refresh_known()
        return 200, {"ok": True, "id": did, "name": new}

    def mint_device(self, name, role="device"):
        return self.mint(name, role)

    # secrets --------------------------------------------------------------------
    def read_secrets(self):
        ct = self.meta("secrets")
        plain = hsc1_decrypt(self.key, ct) if ct else None
        return json.loads(plain) if plain else {}

    def write_secrets(self, obj):
        self.set_meta("secrets", hsc1_encrypt(self.key, json.dumps(obj, separators=(",", ":")).encode()))

    def logins(self):
        return [l for l in self.read_secrets().get("logins") or [] if isinstance(l, dict)]

    # records --------------------------------------------------------------------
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

    def gc(self):
        """Tombstones older than 30 days that every device has synced past (M4)."""
        low = self.db.execute("SELECT MIN(cursor) FROM devices WHERE role = 'device'").fetchone()[0]
        if low is None:
            return 0
        with self.db:
            return self.db.execute("DELETE FROM records WHERE v IS NULL AND t < ? AND seq <= ?",
                                   (self.clock() - TOMBSTONE_TTL, low)).rowcount

    # requests -------------------------------------------------------------------
    def verify(self, method, path, headers, body):
        """Returns (device with its key and the request nonce, None) or (None, (status, error))."""
        did, ts, nonce, sig = (headers.get(h) for h in ("x-ce-device", "x-ce-ts", "x-ce-nonce", "x-ce-sig"))
        if not (did and ts and nonce and sig) or not re.fullmatch(r"[0-9a-f]{16,64}", nonce) or not TS_RE.fullmatch(ts):
            return None, (401, {"error": "unauthorized"})
        dev = self.device_row(did)
        if dev is None or not dev["key"] or not hmac.compare_digest(request_sig(dev["key"], method, path, ts, nonce, body), sig):
            return None, (401, {"error": "unauthorized"})
        now, t = self.clock(), int(ts)
        # Too old, too far ahead (P-M3), or stamped before this start (the nonce cache can't vouch for it).
        if now - t > SIG_WINDOW or t - now > FUTURE_SKEW or t < self.started:
            return None, (401, {"error": "bad_time", "now": now})
        seen = self.nonces.setdefault(did, {})  # nonce -> when it can no longer be replayed
        if len(seen) > NONCE_CAP // 2:
            for n in [n for n, until in seen.items() if until < now]:
                del seen[n]
        if nonce in seen and seen[nonce] >= now:
            return None, (401, {"error": "replay"})
        if len(seen) >= NONCE_CAP:  # never forget a live nonce to make room
            return None, (429, {"error": "too_many_requests"})
        seen[nonce] = max(t, now) + SIG_WINDOW
        if t > now:
            # Stamped ahead of the hub's clock: after a restart, `t < started` might not cover it yet, so the nonce is
            # kept on disk until it expires (P-M3). Requests stamped at or before now need no write.
            with self.db:
                self.db.execute("DELETE FROM nonces WHERE until < ?", (now,))
                self.db.execute("INSERT OR REPLACE INTO nonces(did, nonce, until) VALUES(?,?,?)", (did, nonce, seen[nonce]))
        if now - self.seen_write.get(did, 0) > LAST_SEEN_EVERY:  # don't wear the SD card
            self.seen_write[did] = now
            with self.db:
                self.db.execute("UPDATE devices SET last_seen=? WHERE id=?", (now, did))
        return dict(dev, nonce=nonce), None

    def handle(self, method, path, headers, body, source):
        """Returns (status, obj, extra_headers, body_bytes). [headers] keys are lowercase."""
        if path.startswith("/v1/feeds/") and path[len("/v1/feeds/"):] in FEEDS:
            self.feeds.refresh(path[len("/v1/feeds/"):])  # a small file read, outside the main lock
            if path == "/v1/feeds/fantasy":
                self.feeds.refresh("matchup")
                self.feeds.refresh("league")
                self.feeds.refresh("around")  # 1.40
        with self.lock:
            if isinstance(body, str):
                body = body.encode()
            status, obj, dev = self._handle(method, path, headers or {}, body or b"", source)
            data = json.dumps(obj, separators=(",", ":")).encode()
            extra = {"X-CE-Sig": response_sig(dev["key"], dev["nonce"], status, data)} if dev is not None else {}
            return status, obj, extra, data

    def _handle(self, method, path, headers, body, source):
        if not allowed(source):
            return 403, {"error": "not_allowed"}, None
        p = path.split("?")[0].rstrip("/")
        if method == "GET" and p == "/v1/hello":
            return 200, dict(self.identity(), service="catseye-hub", version=VERSION, hub_version=HUB_VERSION, now=self.clock()), None
        try:
            m = json.loads(body) if body else {}
            if not isinstance(m, dict):
                m = None
        except ValueError:
            m = None
        if method == "POST" and p == "/v1/pair":
            return 410, {"error": "upgrade_needed", "version": VERSION}, None
        if method == "POST" and p == "/v1/pair/start":
            return self.pair_start(m, source) + (None,)
        if method == "POST" and p == "/v1/pair/finish":
            return self.pair_finish(m, source) + (None,)
        if method == "POST" and p == "/v1/invite/finish":
            return self.invite_finish(m, source) + (None,)
        if method == "GET" and p == "/v1/invites":
            return self.list_invites(query_param(path, "name"), source) + (None,)
        if method == "POST" and p == "/v1/invite/request":
            return self.invite_request(m, source) + (None,)
        if method == "POST" and p == "/v1/invite/pickup":
            return self.invite_pickup(m, source) + (None,)
        dev, err = self.verify(method, path, headers, body)
        if dev is None:
            return err + (None,)
        moved = self.meta("moved_to")
        if moved and not (dev["role"] == "hub" and p in ("/v1/admin/export", "/v1/admin/moved")):
            return 409, {"error": "moved", "moved_to": moved, "hub_id": self.meta("moved_hub_id")}, dev
        if m is None:
            return 400, {"error": "bad_request"}, dev
        if p in SEALED:  # secrets travel sealed to this hub's box key, bound to this request (never in plain text)
            field = SEALED[p]
            # 1.38 review L1: a PIN (or new PIN) beside a valid seal is refused too, never merged in from the clear.
            if any(k in m for k in ("password", "value", "code", "pin", "new_pin")) or field not in m:
                return 400, {"error": "seal_required"}, dev
            plain = open_sealed(self.box_priv, m.get(field), seal_aad(p, dev["nonce"]))
            try:
                inner = json.loads(plain) if plain is not None else None
            except ValueError:
                inner = None
            if not isinstance(inner, dict):
                return 400, {"error": "bad_seal"}, dev
            m = dict({k: v for k, v in m.items() if k != field}, **inner)
        st, out = self.route(dev, method, p, path, m)
        return st, out, dev

    def route(self, dev, method, p, path, m):
        role = dev["role"]
        if role == "helper" and (method, p) not in HELPER_ALLOWED:
            return 403, {"error": "helper_not_allowed"}
        if role not in KNOWN_ROLES and role != "helper" and (method, p) != ("GET", "/v1/prove"):
            return 403, {"error": "role_not_allowed"}
        if method == "GET" and p == "/v1/prove":
            return 200, dict(self.identity(), ok=True, now=self.clock())
        if method == "POST" and p == "/v1/sync":
            return self.sync(dev, m)
        if method == "POST" and p == "/v1/lease":
            return self.lease(dev, m)
        if method == "POST" and p == "/v1/lease/heartbeat":
            return self.heartbeat(dev, m)
        if method == "POST" and p == "/v1/lease/claim":
            return self.claim(dev, m)
        if method == "POST" and p == "/v1/lease/release":
            return self.release(dev, m)
        if method == "GET" and p == "/v1/streams":
            return self.streams_view(dev)
        if method == "POST" and p == "/v1/streams/home":
            # A TV sets its own home login only (no PIN: it decides nothing for anyone else). The device is the signer.
            lid = m.get("login_id")
            if lid is not None and lid not in [l["id"] for l in self.leasable(dev)]:
                return 404, {"error": "no_such_login"}
            self.set_prefs(dev["id"], home=lid)
            return 200, {"ok": True, "home_login": lid}
        if method == "POST" and p == "/v1/streams/household":
            return self.household_edit(dev, m)
        if method == "POST" and p == "/v1/device/name":  # 1.38: a TV names itself (this device only)
            if role != "device" or set(m) - {"name"}:
                return 400, {"error": "bad_request"}
            return self.rename_device(dev["id"], m.get("name"))
        if method == "GET" and p == "/v1/logins":
            return 200, {"logins": [{"id": l.get("id"), "label": l.get("label"), "host": urllib.parse.urlparse(l.get("server") or "").hostname}
                                    for l in self.logins() if role == "admin" or not l.get("shared_by") or l.get("shared_by") == dev["id"]]}
        if method == "POST" and p == "/v1/logins/add":
            return self.add_login(m, dev)
        if method == "POST" and p == "/v1/logins/remove":
            if role != "admin":  # H1: only the admin edits the household pool
                return 403, {"error": "admin_role_needed"}
            return self.remove_login(m)
        if method == "GET" and p == "/v1/keys":
            sec = self.read_secrets()
            keys = {k: sec.get(k) for k in ("opensubtitles", "tmdb") if sec.get(k)}
            return 200, {"keys_enc": hsc1_encrypt(payload_key(dev["key"], dev["nonce"]), json.dumps(keys).encode())}
        if method == "POST" and p == "/v1/status":
            st = {k: clean(m.get(k), 120) for k in ("screen", "title", "profile", "version")}
            st["at"] = self.clock()
            self.status[dev["id"]] = st
            return 200, {"ok": True}
        if method == "POST" and p == "/v1/reports":
            return self.save_report(dev, m)
        if p.startswith("/v1/feeds/"):
            return self.feed(dev, method, p, path, m)
        if p in ("/v1/admin/export", "/v1/admin/moved"):
            if role != "hub":
                return 403, {"error": "hub_role_needed"}
            if p == "/v1/admin/export":
                return self.export(dev)
            if not private_url(m.get("moved_to") or ""):
                return 400, {"error": "moved_to_not_private"}
            self.set_meta("moved_to", m.get("moved_to"))
            self.set_meta("moved_hub_id", m.get("hub_id"))
            self.leases.clear()
            self.revoked.clear()
            return 200, {"ok": True}
        if p.startswith("/v1/admin/"):
            if role not in ("admin", "helper"):  # a helper got here only through HELPER_ALLOWED
                return 403, {"error": "admin_role_needed"}
            if method == "GET" and p == "/v1/admin/status":
                return 200, self.admin_status()
            if method == "GET" and p == "/v1/admin/devices":
                return 200, {"devices": [{"id": r[0], "name": r[1], "role": r[2], "last_seen": r[3], "home_login": r[4], "priority": bool(r[5])}
                                         for r in self.db.execute("SELECT id,name,role,last_seen,home_login,priority FROM devices")]}
            if method == "POST" and p == "/v1/admin/devices/rename":
                return self.rename_device(m.get("device"), m.get("name"))
            if method == "POST" and p == "/v1/admin/devices/remove":
                return self.remove_device(m.get("device"), dev)
            if method == "POST" and p == "/v1/admin/devices/prefs":
                return self.admin_device_prefs(m)  # only the admin sets priority for any device
            if method == "POST" and p == "/v1/admin/pin":
                pin = m.get("pin")
                sec = self.read_secrets()
                if pin is None:
                    sec.pop("admin_pin", None)
                elif isinstance(pin, str) and PIN_RE.fullmatch(pin):
                    sec["admin_pin"] = self.pin_record(pin)
                else:
                    return 400, {"error": "bad_pin"}
                self.write_secrets(sec)
                self.set_meta("pin_wrong", None)  # a new PIN starts a fresh wrong-guess budget
                self.clear_setup_rights()  # 1.38: every PIN change ends every setup right (set and off alike)
                return 200, {"ok": True, "pin_set": pin is not None}
            if method == "POST" and p == "/v1/admin/logins/order":
                return self.order_logins(m)
            if method == "POST" and p == "/v1/admin/logins/rename":
                return self.rename_login(m)
            if method == "GET" and p == "/v1/admin/secrets":
                return 200, {"secrets_enc": hsc1_encrypt(payload_key(dev["key"], dev["nonce"]), json.dumps(self.read_secrets()).encode())}
            if method == "POST" and p == "/v1/admin/logins/approve":
                sec = self.read_secrets()
                hit = [l for l in sec.get("logins") or [] if l.get("id") == m.get("id")]
                for l in hit:
                    l.pop("shared_by", None)
                self.write_secrets(sec)
                return 200, {"ok": True, "approved": len(hit)}
            if method == "POST" and p == "/v1/admin/keys":
                if m.get("name") not in ("opensubtitles", "tmdb", "feeds") or not isinstance(m.get("value"), (dict, type(None))):
                    return 400, {"error": "bad_key"}
                if m["name"] == "feeds" and m.get("value") is not None and not valid_feeds_allow(m["value"]):
                    return 400, {"error": "bad_key"}
                sec = self.read_secrets()
                sec[m["name"]] = m.get("value")
                self.write_secrets(sec)
                return 200, {"ok": True}
            if method == "POST" and p == "/v1/admin/invite":
                return self.create_invite(m)
            if method == "GET" and p == "/v1/admin/invites":
                now = self.clock()
                return 200, {"invites": [{"device_name": i["device_name"], "expires": i["expires"]} for i in self.invites()],
                             "results": [{"device_name": n, "result": r} for n, r in self.invite_results.items()],
                             "pending": [{"device_name": r["device_name"], "age_s": (now - r["at"]) // 1000} for r in self.pending.values()],
                             "unpaired_seen": [{"name": n, "at": t} for n, t in self.unpaired_seen.items()]}
            if method == "POST" and p == "/v1/admin/invite/approve":
                return self.invite_approve(m)
            if method == "GET" and p == "/v1/admin/feeds":
                allow = self.read_secrets().get("feeds") or {}
                out = {}
                for name in FEEDS:
                    self.feeds.refresh(name)
                    got = self.feeds.get(name)
                    snap = got[1] if got else None
                    out[name] = {"allowed_devices": len(allow.get(name) or []), "snapshot": got is not None,
                                 "as_of": got[0] // 1_000_000 if got else None, "rows": len(snap["rows"]) if snap else None,
                                 "error": (snap or {}).get("error") if got and snap else ("off_schema" if got else None)}
                return 200, out
            if method == "GET" and p == "/v1/admin/reports":
                return 200, self.read_reports(query_param(path, "id") or None)
        return 404, {"error": "not_found"}

    # feeds (1.9 Bets and Fantasy) -------------------------------------------------
    def feed(self, dev, method, p, path, m):
        """No query, no body: nothing a TV sends can reach the fetcher or upstream. Allowlisted devices only."""
        name = p[len("/v1/feeds/"):]
        if method != "GET" or name not in FEEDS:
            return 404, {"error": "not_found"}
        if "?" in path or m:
            return 400, {"error": "no_parameters"}
        if dev["role"] not in ("device", "admin"):
            return 403, {"error": "device_role_needed"}
        if dev["id"] not in ((self.read_secrets().get("feeds") or {}).get(name) or []):
            return 403, {"error": "not_allowed_here"}
        self.feeds.poke(name)
        got = self.feeds.get(name)
        if got is None:
            return 404, {"error": "not_configured"}
        mtime_ms, snap = got[0] // 1_000_000, got[1]
        stale = snap is None or self.clock() - mtime_ms > FEED_STALE * 1000
        data = snap if snap is not None else {"rows": [], "error": None}
        if name == "fantasy":
            mu = self.feeds.get("matchup")  # its own file; a fresh, on-schema one rides along with the roster
            fresh = mu is not None and mu[1] is not None and self.clock() - mu[0] // 1_000_000 <= FEED_STALE * 1000
            data = dict(data, matchup=mu[1]["matchup"] if fresh else None)
            # 1.33: the Fantasy page's data. Never dropped for age alone: it keeps its own as_of (the last good fetch)
            # and gets a stale flag, so the page can say "last updated 4:12 PM" through an ESPN outage.
            lg = self.feeds.get("league")
            data["league"] = None
            if lg is not None and lg[1] is not None:
                old = self.clock() - lg[0] // 1_000_000 > FEED_STALE * 1000 and lg[1]["week_kind"] != "off"  # off-season: 6-hour checks
                data["league"] = dict(lg[1], stale=lg[1]["error"] is not None or old)
            # 1.40: Around the league and the season's end. Missing (a fetcher from before 1.40) or off-schema: null,
            # and the TV says "League scores unavailable" under his own matchup.
            ar = self.feeds.get("around")
            data["around"] = None
            if ar is not None and ar[1] is not None:
                old = self.clock() - ar[0] // 1_000_000 > FEED_STALE * 1000 and ar[1]["phase"] not in ("done", "off")
                data["around"] = dict(ar[1], stale=ar[1]["error"] is not None or old)
        try:
            plain = json.dumps(data, separators=(",", ":"), allow_nan=False).encode()
        except ValueError:  # can't happen past the schema checks; never send NaN either way
            plain, stale = json.dumps({"rows": [], "error": None}, separators=(",", ":")).encode(), True
        return 200, {"as_of": mtime_ms, "stale": stale, "data_enc": hsc1_encrypt(payload_key(dev["key"], dev["nonce"]), plain)}

    # pairing v3 (docs/design/pairing-v3.md) ---------------------------------------
    def _run_answer(self, kind, sid, a_hex, code):
        """The hub's half of one SPEKE run: its public value, the transcript and the keys (kept until finish)."""
        a = pake_dec(a_hex)
        if a is None:
            return None
        run = Pake(code, kind, sid)
        b_hex = pake_enc(run.public)
        t = pake_transcript(kind, sid, a_hex, b_hex, self.hub_id, self.sign_pub, self.box_pub)
        dev_confirm, hub_key, seal = pake_keys(run.shared(a), t)
        answer = dict(self.identity(), sid=sid, b=b_hex, sig=self.sign(t))
        return answer, {"t": t, "confirm": dev_confirm, "hub_key": hub_key, "seal": seal, "at": self.clock()}

    def _done(self, st, did, secret, role):
        enc = hsc1_encrypt(st["seal"], secret.encode())
        return {"device_id": did, "hub_id": self.hub_id, "name": self.name, "role": role, "secret_enc": enc,
                "mac": hub_done_mac(st["hub_key"], st["t"], did, self.hub_id, role, enc)}

    def _expire_runs(self):
        """1.38 review M1: a run started and never finished is a guess that never showed its hand. It counts toward
        the shared 20-an-hour budget, so holding slots open closes pairing where the hub says so (and `code` reopens
        it), instead of jamming it silently."""
        now = self.clock()
        gone = [k for k, v in self.pair_runs.items() if now - v["at"] > PAIR_TTL]
        for sid in gone:
            del self.pair_runs[sid]
        for _ in gone:
            self.wrong_guess()

    def pair_start(self, m, source):
        """Every start is one online guess, so it counts against the per-address limit; the answer reveals
        nothing about the code (no confirmation value comes from the hub before the device proves itself)."""
        if not self.rate_ok(source):
            return 429, {"error": "too_many_attempts"}
        if self.closed():
            return 423, {"error": "pairing_closed"}
        if not isinstance(m, dict) or not re.fullmatch(r"[0-9a-f]{32}", str(m.get("sid", ""))):
            return 400, {"error": "bad_request"}
        live = [(p, c) for p, c in ((p, self.active_code(p)) for p in PURPOSES) if c]
        if not live:
            return 403, {"error": "no_code"}
        purpose, code = live[0]
        got = self._run_answer("pair", m["sid"], m.get("a"), code)
        if got is None:
            return 400, {"error": "bad_request"}
        answer, st = got
        self._expire_runs()
        # 1.38 review M1: one address holds at most PAIR_RUNS_PER_ADDR live runs, so one or two flooding hosts
        # leave room for a real TV; then the total cap. Both refuse, never evict a run already started (a real TV's).
        if sum(1 for r in self.pair_runs.values() if r.get("src") == source) >= PAIR_RUNS_PER_ADDR:
            return 429, {"error": "too_many_attempts"}
        if len(self.pair_runs) >= PENDING_CAP:
            return 429, {"error": "too_many_attempts"}
        # The run is tied to this exact code (its stored ciphertext is fresh for every `code`), so a new code made by
        # the CLI in another process cancels it (P-M2).
        self.pair_runs[m["sid"]] = dict(st, purpose=purpose, code_ref=self.meta("code_" + purpose), name=m.get("device_name"), want_id=m.get("device_id"), src=source)
        return 200, answer

    def pair_finish(self, m, source):
        if not self.rate_ok("fin:" + source, 10):
            return 429, {"error": "too_many_attempts"}
        self._expire_runs()
        st = self.pair_runs.pop(m.get("sid"), None) if isinstance(m, dict) and isinstance(m.get("sid"), str) else None
        if st is None:
            return 410, {"error": "run_gone"}
        if self.closed():
            return 423, {"error": "pairing_closed"}
        if not self.active_code(st["purpose"]) or self.meta("code_" + st["purpose"]) != st["code_ref"]:
            return 410, {"error": "run_gone"}  # its code was replaced, used or expired: the run went with it (P-M2)
        if not hmac.compare_digest(str(m.get("confirm", "")), st["confirm"]):
            self.wrong_guess()
            return 403, {"error": "wrong_code"}
        self.burn_code(st["purpose"])
        self.pair_runs.clear()
        role = PURPOSES[st["purpose"]]
        did, secret = self.mint(st["name"], role, st["want_id"])
        if st["purpose"] == "setup" and not self.read_secrets().get("admin_pin"):  # checked at finish, not at `code`
            with self.db:
                self.db.execute("UPDATE devices SET setup_until=? WHERE id=?", (self.clock() + SETUP_TTL, did))
        return 200, self._done(st, did, secret, role)

    # status ---------------------------------------------------------------------
    def admin_status(self):
        self.expire()
        now = self.clock()
        devices = []
        labels0 = {l.get("id"): l.get("label") for l in self.logins()}
        for did, name, role, seen, home, prio in self.db.execute("SELECT id,name,role,last_seen,home_login,priority FROM devices"):
            st = self.status.get(did)
            devices.append({"id": did, "name": name, "role": role, "last_seen": seen, "now": st if st and now - st["at"] <= STATUS_TTL else None,
                            "home_login": labels0.get(home) if home else None, "priority": bool(prio)})
        labels = {l.get("id"): l.get("label") for l in self.logins()}
        leases = [{"device": l["device_name"], "login": labels.get(l["login_id"], "Login"), "purpose": l["purpose"],
                   "seconds_left": max(0, (l["expires"] - now) // 1000), "pending": bool(l.get("pending"))} for l in self.leases.values()]
        return {"hub": {"name": self.name, "hub_id": self.hub_id, "version": VERSION, "hub_version": HUB_VERSION, "fingerprint": self.hub_fp},
                "devices": devices, "leases": leases, "logins": len(self.logins()), "pairing_closed": self.closed(),
                "login_order": [labels.get(l.get("id")) or "Login" for l in self.logins()],
                "pin_set": bool(self.read_secrets().get("admin_pin")),
                "preemptions": [{"ago_s": (now - e["at"]) // 1000, "by": e["by"], "from": e["from"], "login": labels.get(e["login_id"], "Login")}
                                for e in self.preemptions]}

    # invites --------------------------------------------------------------------
    def invites(self):
        try:
            items = json.loads(self.meta("invites") or "[]")
        except ValueError:
            items = []
        now = self.clock()
        return [i for i in items if isinstance(i, dict) and not i.get("used") and i.get("expires", 0) > now and i.get("device_name")]

    def create_invite(self, m):
        name = clean(m.get("device_name"))
        if not name:
            return 400, {"error": "device_name_needed"}
        inv = {"device_name": name, "expires": self.clock() + INVITE_TTL, "used": False}
        self.set_meta("invites", json.dumps([i for i in self.invites() if i["device_name"].lower() != name.lower()] + [inv]))
        self.unpaired_seen.pop(name, None)
        return 200, {"device_name": name, "expires": inv["expires"], "fingerprint": self.hub_fp}

    def invite_for(self, name):
        name = clean(name).lower()
        return next((i for i in self.invites() if i["device_name"].lower() == name), None) if name else None

    def list_invites(self, name, source):
        if not self.rate_ok("list:" + source, 12):
            return 429, {"error": "too_many_attempts"}
        name = clean(name)
        if name:
            self.unpaired_seen.pop(name, None)
            self.unpaired_seen[name] = self.clock()
            while len(self.unpaired_seen) > UNPAIRED_CAP:
                self.unpaired_seen.popitem(last=False)
        return 200, {"hub_name": self.name, "fingerprint": self.hub_fp, "invite": self.invite_for(name) is not None}

    def invite_request(self, m, source):
        if not self.rate_ok("inv:" + source):
            return 429, {"error": "too_many_attempts"}
        if self.closed():
            return 423, {"error": "pairing_closed"}
        if not isinstance(m, dict) or not re.fullmatch(r"[0-9a-f]{32}", str(m.get("rid", ""))) or pake_dec(m.get("a")) is None:
            return 400, {"error": "bad_request"}
        if self.invite_for(m.get("device_name")) is None:
            return 404, {"error": "no_invite"}
        now = self.clock()
        for rid in [r for r, v in self.pending.items() if now - v["at"] > INVITE_REQ_TTL]:
            del self.pending[rid]
        self.pending[m["rid"]] = {"device_name": clean(m.get("device_name")), "device_id": m.get("device_id"), "a": m["a"], "at": now}
        while len(self.pending) > PENDING_CAP:
            self.pending.popitem(last=False)
        return 202, {"ok": True}

    def invite_approve(self, m):
        """The admin typed the TV's code. Each live request gets the hub's half of a SPEKE run under that code;
        only the TV that showed the code can finish it (anyone else gets one online guess). The result shows up
        in /v1/admin/invites once the TV finishes."""
        if self.closed():
            return 423, {"error": "pairing_closed"}
        code = "".join(ch for ch in str(m.get("code", "")) if ch in "0123456789")
        if len(code) != CODE_DIGITS:
            return 400, {"error": "bad_code"}
        now = self.clock()
        staged = 0
        for rid, req in list(self.pending.items()):
            if now - req["at"] > INVITE_REQ_TTL or self.invite_for(req["device_name"]) is None:
                del self.pending[rid]
                continue
            got = self._run_answer("invite", rid, req["a"], code)
            if got is None:
                continue
            answer, st = got
            self.approved[rid] = dict(st, answer=answer, device_name=req["device_name"], want_id=req.get("device_id"))
            self.invite_results.pop(req["device_name"], None)
            staged += 1
        if not staged:
            return 404, {"error": "no_request"}
        return 202, {"staged": staged, "fingerprint": self.hub_fp}

    def invite_pickup(self, m, source):
        if not self.rate_ok("pickup:" + source, 30):
            return 429, {"error": "too_many_attempts"}
        rid = m.get("rid") if isinstance(m, dict) else None
        if not isinstance(rid, str):
            return 400, {"error": "bad_request"}
        now = self.clock()
        for r in [r for r, v in self.approved.items() if now - v["at"] > PAIR_TTL]:
            del self.approved[r]
        if rid in self.approved:
            return 200, self.approved[rid]["answer"]
        return (202, {"pending": True}) if rid in self.pending else (410, {"error": "invite_gone"})

    def invite_finish(self, m, source):
        if not self.rate_ok("fin:" + source, 10):
            return 429, {"error": "too_many_attempts"}
        rid = m.get("rid") if isinstance(m, dict) else None
        st = self.approved.pop(rid, None) if isinstance(rid, str) else None
        if st is None:
            return 410, {"error": "invite_gone"}
        self.pending.pop(rid, None)
        name = st["device_name"]
        if self.closed():  # closed after this run was approved: it's dead, and its confirm isn't checked (P-M4)
            return 423, {"error": "pairing_closed"}
        if self.clock() - st["at"] > PAIR_TTL:  # approved too long ago (P-M4)
            return 410, {"error": "invite_gone"}
        if not hmac.compare_digest(str(m.get("confirm", "")), st["confirm"]):
            self.wrong_guess()
            self._result(name, "wrong_code")
            return 403, {"error": "wrong_code"}
        if self.invite_for(name) is None:
            return 410, {"error": "invite_gone"}
        did, secret = self.mint(name, "device", st.get("want_id"))
        for other in [r for r, v in self.pending.items() if v["device_name"].lower() == name.lower()]:
            del self.pending[other]  # any other request for this name (an attacker's) is now dead
        for other in [r for r, v in self.approved.items() if v["device_name"].lower() == name.lower()]:
            del self.approved[other]
        items = json.loads(self.meta("invites") or "[]")
        for i in items:
            if str(i.get("device_name", "")).lower() == name.lower() and not i.get("used"):
                i["used"] = True  # single use
        self.set_meta("invites", json.dumps(items))
        self.unpaired_seen.pop(name, None)
        self._result(name, "joined")
        return 200, self._done(st, did, secret, "device")

    def _result(self, name, result):
        self.invite_results.pop(name, None)
        self.invite_results[name] = result
        while len(self.invite_results) > PENDING_CAP:
            self.invite_results.popitem(last=False)

    # logins: one item at a time, so concurrent edits never lose each other ------------
    def add_login(self, m, dev=None):
        """An admin adds to the household pool. A TV may share its own login (the viewer chose "Share"), but that
        login stays its own until an admin approves it: other TVs never lease it, and it can't replace anything."""
        by_tv = dev is not None and dev["role"] != "admin"
        server, user, pw = str(m.get("server") or "").strip(), str(m.get("username") or ""), str(m.get("password") or "")
        if not server or not user or len(server) > 300 or len(user) > 200 or len(pw) > 300:
            return 400, {"error": "bad_login"}
        sec = self.read_secrets()
        logins = [l for l in sec.get("logins") or [] if isinstance(l, dict)]
        lid = m.get("id") if isinstance(m.get("id"), str) and re.fullmatch(r"[0-9a-f]{6,32}", m.get("id")) else secrets.token_hex(6)
        same = next((l for l in logins if l.get("id") == lid), None)
        if same is not None:
            if by_tv and same.get("shared_by") != dev["id"]:
                return 409, {"error": "id_taken"}
            return 200, {"ok": True, "id": lid}  # a retried add
        new = {"id": lid, "label": clean(m.get("label")) or "Login %d" % (len(logins) + 1), "server": server, "username": user, "password": pw}
        if by_tv:
            new["shared_by"] = dev["id"]
        logins.append(new)
        sec["logins"] = logins
        self.write_secrets(sec)
        return 200, {"ok": True, "id": lid}

    # sync -----------------------------------------------------------------------
    def sync(self, dev, m):
        now = self.clock()
        device_now = m.get("now") if isinstance(m.get("now"), int) else now
        changes = m.get("changes") or []
        if not isinstance(changes, list):  # fuzz find: an int or string here used to raise (500)
            return 400, {"error": "bad_request"}
        incoming = [correct_skew(r, device_now, now, dev["id"]) for r in changes if valid_record(r)]
        self.merge(incoming)
        cursor = m.get("cursor") if isinstance(m.get("cursor"), int) and m.get("cursor") >= 0 else 0
        out = {k: {"k": k, "v": v, "t": t, "o": o} for k, v, t, o in self.db.execute("SELECT k,v,t,o FROM records WHERE seq > ?", (cursor,))}
        sent = [r["k"] for r in incoming]
        for i in range(0, len(sent), 500):
            chunk = sent[i:i + 500]
            for k, v, t, o in self.db.execute("SELECT k,v,t,o FROM records WHERE k IN (%s)" % ",".join("?" * len(chunk)), chunk):
                out[k] = {"k": k, "v": v, "t": t, "o": o}
        with self.db:
            self.db.execute("UPDATE devices SET cursor=? WHERE id=?", (cursor, dev["id"]))
        self.syncs += 1
        if self.syncs % 200 == 0:
            self.gc()
        if self.syncs % 100 == 0:
            self.db.execute("PRAGMA wal_checkpoint(TRUNCATE)")  # the WAL file doesn't grow on updates only
        return 200, {"hub_id": self.hub_id, "now": now, "cursor": int(self.meta("seq") or 0), "changes": list(out.values())}

    def save_report(self, dev, m):
        """A problem report from a TV (already redacted on the TV, at most 64 KB). Keeps the last 50."""
        os.makedirs(self.reports_dir, mode=0o700, exist_ok=True)
        name = "%d-%s.json" % (self.clock(), "".join(c for c in dev["name"] if c.isalnum())[:20] or "tv")
        with open(os.path.join(self.reports_dir, name), "w") as f:
            json.dump({"device": dev["name"], "received": self.clock(), "report": m}, f, indent=1)
        for old in sorted(os.listdir(self.reports_dir))[:-50]:
            os.remove(os.path.join(self.reports_dir, old))
        return 200, {"ok": True, "id": name}

    def read_reports(self, rid=None):
        """Summaries for the list; one whole report with ?id=."""
        out = []
        if os.path.isdir(self.reports_dir):
            for f in sorted(os.listdir(self.reports_dir))[-20:]:
                if rid and f != rid:
                    continue
                try:
                    with open(os.path.join(self.reports_dir, f)) as fh:
                        r = json.load(fh)
                except (OSError, ValueError):
                    continue
                rep = r.get("report") or {}
                out.append(dict(r, id=f) if rid else {"id": f, "device": clean(r.get("device")), "received": r.get("received"),
                                                       "app": clean(rep.get("app")), "version": clean(rep.get("version"), 20),
                                                       "summary": clean(rep.get("summary"), 120)})
        return {"reports": out}

    # leases (stream priority: docs/hub-protocol.md "Leases") -----------------------
    def expire(self):
        now = self.clock()
        for k in [k for k, l in self.leases.items() if l["expires"] < now]:
            del self.leases[k]
        # A revoked lease is remembered as long as its holder could still think it's live, so its heartbeat hears why.
        for k in [k for k, r in self.revoked.items() if now - r["at"] > LEASE_TTL + 15_000]:
            del self.revoked[k]
        while self.preemptions and now - self.preemptions[0]["at"] > PREEMPT_LOG:
            self.preemptions.popleft()
        for k in [k for k, at in self.mv_bumped.items() if now - at >= MV_REPEAT_MS]:
            del self.mv_bumped[k]

    def prefs(self, did):
        r = self.db.execute("SELECT home_login, priority FROM devices WHERE id=?", (did,)).fetchone()
        return (r[0], bool(r[1])) if r else (None, False)

    def leasable(self, dev):
        """The logins [dev] may lease, in household order (the pool's order): never another TV's unapproved share."""
        return [l for l in self.logins() if l.get("id") and (not l.get("shared_by") or l.get("shared_by") == dev["id"])]

    @staticmethod
    def host_of(login):
        try:
            return (urllib.parse.urlparse(login.get("server") or "").hostname or "").lower()
        except ValueError:
            return ""

    def lease(self, dev, m):
        """A free login: this TV's home login first, then the household order. A priority TV with none free takes
        the login of the most recently started non-priority holder; the hub revokes that lease and the priority TV
        gets the login once the holder has released it, or once the holder's lease deadline has passed."""
        self.expire()
        # 1.39.1 N2: a TV that gave up waiting for an answer asks again with the same ask id. If the first ask was
        # granted after all, the same lease is handed back (not a second login, not "busy" with itself, and not
        # this TV's device limit). Ids are per device, so no TV can pick up another's lease.
        ask = m.get("ask_id")
        if isinstance(ask, str) and 8 <= len(ask) <= 64:
            for lid, l in self.leases.items():
                if l["device_id"] == dev["id"] and l.get("ask_id") == ask:
                    if l.get("pending"):
                        # 1.39.1 re-check R1: a priority TV's repeated ask waits on the same handover; it never
                        # bumps a second TV. The same 202 answer grant() gave.
                        return 202, {"lease_id": lid, "login_id": l["login_id"], "ttl": LEASE_TTL // 1000, "beat": PLAY_BEAT,
                                     "pending": True, "retry_ms": 500}
                    login = next((x for x in self.leasable(dev) if x.get("id") == l["login_id"]), None)
                    if login is not None:
                        return 200, self.lease_answer(dev, lid, login)
        else:
            ask = None
        if self.device_leases(dev) >= DEVICE_LEASE_CAP:
            # 1.35: checked before anything is granted, waited on or revoked, so a third ask never bumps anyone.
            return 409, {"error": "device_limit", "limit": DEVICE_LEASE_CAP}
        logins = self.leasable(dev)
        purpose = clean(m.get("purpose") or "play", 20)
        if purpose == "multiview":
            # 1.35 review S1: a second tile plays only on an approved household login, never a login this TV shared
            # itself (its own, possibly someone else's account, such as the in-laws').
            logins = [l for l in logins if not l.get("shared_by")]
        if not logins:
            return 404, {"error": "no_logins"}
        host = m.get("host")
        if isinstance(host, str) and host:  # the TV's catalog is from one provider: lease only that provider's logins
            same = [l for l in logins if self.host_of(l) == host.lower()]
            logins = same or logins
        exclude = set(x for x in (m.get("exclude") or []) if isinstance(x, str))
        # A revoked lease whose holder hasn't let go still holds its login (final check 1.17 H3): nobody else gets it
        # in the gap, even if the priority TV that bumped it gives up its pending lease.
        held = {l["login_id"] for l in self.leases.values()} | set(self.still_held())
        want = m.get("login_id")
        home, prio = self.prefs(dev["id"])
        if isinstance(want, str):
            pick = [l for l in logins if l.get("id") == want]
        else:
            pick = sorted(logins, key=lambda l: 0 if home and l["id"] == home else 1)  # stable: household order after home
        pick = [l for l in pick if l["id"] not in exclude]
        free = next((l for l in pick if l["id"] not in held), None)
        if free is not None:
            return self.grant(dev, free, purpose, ask_id=ask)
        if prio and want is None and purpose in PREEMPT_PURPOSES:
            # A login already taken back for a priority TV that then gave up: wait on that handover, no new revoke.
            orphan = self.orphan_revoke({l["id"] for l in pick})
            if orphan is not None:
                return self.grant(dev, next(l for l in pick if l["id"] == self.revoked[orphan]["login_id"]), purpose, pending=orphan, ask_id=ask)
            victim = self.victim(dev, {l["id"] for l in pick}, purpose)
            if victim is not None:
                return self.preempt(dev, victim, next(l for l in pick if l["id"] == self.leases[victim]["login_id"]), purpose, ask_id=ask)
        return 409, {"error": "busy", "holders": [{"device": l["device_name"], "purpose": l["purpose"]} for l in self.leases.values()] +
                     [{"device": r["device_name"], "purpose": "stopping"} for r in self.revoked.values() if self.holding(r)]}

    def holding(self, r):
        """A revoked lease still holds its login until its holder releases it or its lease deadline passes."""
        return not r["released"] and self.clock() < r["until"]

    def still_held(self):
        """Login ids held by revoked leases whose holders haven't let go yet."""
        return {r["login_id"]: k for k, r in self.revoked.items() if self.holding(r)}

    def orphan_revoke(self, ids):
        """A still-holding revoked lease on one of [ids] that no pending lease is waiting on any more."""
        leased = {l["login_id"] for l in self.leases.values()}  # a pending lease or a handed-over one: not an orphan
        return next((k for k, r in self.revoked.items() if r["login_id"] in ids and r["login_id"] not in leased and self.holding(r)), None)

    def load_mv_bumped(self):
        """1.35 review N3: the no-repeat rule survives a hub restart (kept in meta; only entries still inside the window)."""
        try:
            d = json.loads(self.meta("mv_bumped") or "{}")
        except ValueError:
            d = {}
        now = self.clock()
        if not isinstance(d, dict):
            return {}
        return {k: v for k, v in d.items() if isinstance(k, str) and isinstance(v, (int, float)) and 0 <= now - v < MV_REPEAT_MS}

    def save_mv_bumped(self):
        """Written only when a multiview preempt happens (never on a timer); expired entries are dropped first."""
        now = self.clock()
        live = {k: v for k, v in self.mv_bumped.items() if now - v < MV_REPEAT_MS}
        self.set_meta("mv_bumped", json.dumps(live, separators=(",", ":")) if live else None)

    def device_leases(self, dev):
        """1.35: the leases [dev] holds now: granted, pending, and revoked ones it hasn't let go of yet."""
        return (sum(1 for l in self.leases.values() if l["device_id"] == dev["id"])
                + sum(1 for r in self.revoked.values() if r["device_id"] == dev["id"] and self.holding(r)))

    def victim(self, dev, ids, purpose="live"):
        """The lease to take back, on one of [ids], held by a non-priority device other than [dev]: a multiview tile
        first (1.35: that TV goes back to one game instead of losing it), then the most recently started. For a
        multiview ask, never a device a multiview preempt already bumped in the last MV_REPEAT_MS."""
        best = None
        busy = self.still_held()
        rank = lambda l: (l.get("purpose") == "multiview", l["started"])
        for lid, l in self.leases.items():
            if l["login_id"] not in ids or l["device_id"] == dev["id"] or l.get("pending") or l["login_id"] in busy:
                continue
            if self.prefs(l["device_id"])[1]:
                continue  # a priority device is never preempted
            if purpose == "multiview" and l["device_id"] in self.mv_bumped:
                continue  # 1.35: a second tile doesn't bump the same TV again and again
            if best is None or rank(l) > rank(self.leases[best]):
                best = lid
        return best

    def grant(self, dev, login, purpose, pending=None, ask_id=None):
        lid = secrets.token_hex(12)
        now = self.clock()
        self.leases[lid] = {"login_id": login["id"], "device_id": dev["id"], "device_name": dev["name"], "expires": now + LEASE_TTL,
                            "purpose": purpose, "started": now, "pending": pending, "ask_id": ask_id}
        if pending:
            return 202, {"lease_id": lid, "login_id": login["id"], "ttl": LEASE_TTL // 1000, "beat": PLAY_BEAT, "pending": True, "retry_ms": 500}
        return 200, self.lease_answer(dev, lid, login)

    def lease_answer(self, dev, lid, login, handover=False):
        body = {k: login.get(k) for k in ("id", "label", "server", "username", "password")}
        out = {"lease_id": lid, "login_id": login["id"], "ttl": LEASE_TTL // 1000, "beat": PLAY_BEAT,
               "login_enc": hsc1_encrypt(payload_key(dev["key"], dev["nonce"]), json.dumps(body).encode())}
        if handover:
            # 1.35: after a revoke handover the bumped TV's connection may still be counted for a moment, so a TV
            # rechecks the login for a few seconds instead of giving it up (older TVs ignore this).
            out["settle_ms"] = SETTLE_MS
        return out

    def preempt(self, dev, vlid, login, purpose, ask_id=None):
        v = self.leases.pop(vlid)
        now = self.clock()
        if purpose == "multiview":
            self.mv_bumped[v["device_id"]] = now
            self.save_mv_bumped()
        self.revoked[vlid] = {"device_id": v["device_id"], "device_name": v["device_name"], "login_id": v["login_id"],
                              "by": dev["name"], "at": now, "told": None, "released": False, "until": v["expires"] + SILENT_MARGIN}
        self.preemptions.append({"at": now, "by": dev["name"], "from": v["device_name"], "login_id": v["login_id"]})
        # Device names only: never a login, label, address or key in the log.
        print("stream priority: %s took a stream from %s" % (dev["name"], v["device_name"]), flush=True)
        return self.grant(dev, login, purpose, pending=vlid, ask_id=ask_id)

    def handover_ready(self, l):
        """No double use at any instant (owner, 1.17): the holder released, or its lease deadline passed (a silent
        holder stops on its own by then: a TV stops 5 s before its deadline when it can't renew). No fixed grace."""
        r = self.revoked.get(l["pending"])
        return r is None or not self.holding(r)

    def claim(self, dev, m):
        self.expire()
        lid = m.get("lease_id")
        l = self.leases.get(lid) if isinstance(lid, str) else None
        if not l or l["device_id"] != dev["id"]:
            return 410, {"error": "lease_gone"}
        if l.get("pending") and not self.handover_ready(l):
            l["expires"] = max(l["expires"], self.clock() + LEASE_TTL)  # still asking: keep the reservation alive
            r = self.revoked.get(l["pending"])
            return 202, {"lease_id": lid, "pending": True, "retry_ms": 500,
                         "wait_s": max(0, (r["until"] - self.clock() + 999) // 1000) if r else 0}
        login = next((x for x in self.leasable(dev) if x["id"] == l["login_id"]), None)
        if login is None:
            del self.leases[lid]
            return 410, {"error": "lease_gone"}
        handover = bool(l.get("pending"))
        l["pending"] = None
        l["expires"] = self.clock() + LEASE_TTL
        return 200, self.lease_answer(dev, lid, login, handover=handover)

    def heartbeat(self, dev, m):
        self.expire()
        lid = m.get("lease_id")
        r = self.revoked.get(lid) if isinstance(lid, str) else None
        if r and r["device_id"] == dev["id"]:
            if r["told"] is None:
                r["told"] = self.clock()
            return 410, {"error": "revoked", "revoked": {"by": r["by"]}}
        l = self.leases.get(lid) if isinstance(lid, str) else None
        if not l or l["device_id"] != dev["id"]:
            return 410, {"error": "lease_gone"}
        l["expires"] = self.clock() + LEASE_TTL
        role = m.get("purpose")
        if role in BEAT_PURPOSES and l["purpose"] in BEAT_PURPOSES:
            l["purpose"] = role  # 1.35: a tile that became the only game says "live"; a second tile says "multiview"
        return 200, {"ok": True, "ttl": LEASE_TTL // 1000, "beat": PLAY_BEAT}

    def release(self, dev, m):
        lid = m.get("lease_id")
        if not isinstance(lid, str):
            return 200, {"ok": True}
        l = self.leases.get(lid)
        if l and l["device_id"] == dev["id"]:  # own leases only
            del self.leases[lid]
        r = self.revoked.get(lid)
        if r and r["device_id"] == dev["id"]:
            r["released"] = True  # the bumped TV stopped: the priority TV may start now
        return 200, {"ok": True}

    # stream preferences and the household admin PIN --------------------------------
    def set_prefs(self, did, home=False, priority=None):
        if home is not False:
            self.db.execute("UPDATE devices SET home_login=? WHERE id=?", (home, did))
        if priority is not None:
            self.db.execute("UPDATE devices SET priority=? WHERE id=?", (1 if priority else 0, did))
        self.db.commit()

    def streams_view(self, dev):
        """What Settings > Streams on this TV shows: labels and hosts only, never a password or a full address."""
        self.expire()
        home, prio = self.prefs(dev["id"])
        logins = self.leasable(dev)
        labels = {l["id"]: l.get("label") or "Login" for l in logins}
        streams = [{"device": l["device_name"], "login": labels.get(l["login_id"], "Login"), "this_tv": l["device_id"] == dev["id"],
                    "purpose": l["purpose"]} for l in self.leases.values() if l["login_id"] in labels]
        any_prio = self.db.execute("SELECT COUNT(*) FROM devices WHERE priority=1").fetchone()[0] > 0
        pin_set = bool(self.read_secrets().get("admin_pin"))
        su = self.setup_until(dev["id"])
        return 200, {"setup_until": su if su and su > self.clock() and not pin_set else None,
                     "home_login": home if home in labels else None, "priority": prio, "priority_tv_exists": any_prio,
                     "pin_set": bool(self.read_secrets().get("admin_pin")), "pin_locked": self.pin_locked(),
                     "logins": [{"id": l["id"], "label": labels[l["id"]], "host": self.host_of(l) or None} for l in logins],
                     "streams": streams}

    def pin_wrongs(self):
        """Times of wrong household admin PINs in the last hour. Kept in the database like pairing's "wrong", so a
        hub restart doesn't reset the budget (final check 1.17 M2)."""
        now = self.clock()
        try:
            w = json.loads(self.meta("pin_wrong") or "[]")
        except ValueError:
            w = []
        return [t for t in w if isinstance(t, (int, float)) and now - t <= WRONG_WINDOW]

    def pin_wrong_guess(self):
        w = self.pin_wrongs() + [self.clock()]
        self.set_meta("pin_wrong", json.dumps(w[-(PIN_WRONG_BUDGET + 5):]))

    def pin_locked(self):
        return len(self.pin_wrongs()) >= PIN_WRONG_BUDGET

    @staticmethod
    def pin_record(pin):
        salt = secrets.token_hex(16)
        return {"salt": salt, "hash": hashlib.pbkdf2_hmac("sha256", pin.encode(), bytes.fromhex(salt), KDF_ITER).hex()}

    def pin_ok(self, pin):
        rec = self.read_secrets().get("admin_pin")
        if not rec or not isinstance(pin, str) or not PIN_RE.fullmatch(pin):
            return False
        got = hashlib.pbkdf2_hmac("sha256", pin.encode(), bytes.fromhex(rec["salt"]), KDF_ITER).hex()
        return hmac.compare_digest(got, rec["hash"])

    def household_edit(self, dev, m):
        """A TV changing household stream settings: needs the household admin PIN, checked here (not just in the
        UI). Wrong PINs count toward an hourly budget. Only the admin (catseye settings admin-pin, /v1/admin/pin) creates
        or changes the PIN; a TV can only enter it, even when none is set yet."""
        if dev["role"] not in ("device", "admin"):
            return 403, {"error": "device_role_needed"}
        op = m.get("op")
        sec = self.read_secrets()
        if op == "create_pin":  # 1.38: checked before no_pin_set (second opinion #6)
            return self.create_pin(dev, m, sec)
        if op in ("set_pin", "change_pin", "remove_pin") or "new_pin" in m:
            return 403, {"error": "pin_admin_only"}  # release lead, 1.17: never from a TV, even the first time
        if not sec.get("admin_pin"):
            return 403, {"error": "no_pin_set"}
        if self.pin_locked():
            return 423, {"error": "pin_locked"}
        if not self.pin_ok(m.get("pin")):
            self.pin_wrong_guess()
            return 403, {"error": "wrong_pin"}
        if op == "priority":
            self.set_prefs(dev["id"], priority=bool(m.get("on")))  # a TV sets its own priority only
            return 200, {"ok": True, "priority": bool(m.get("on"))}
        if op == "add":
            return self.add_login(m, None)  # PIN-approved: it joins the household pool
        if op == "rename":
            return self.rename_login(m)
        if op == "remove":
            return self.remove_login(m)
        if op == "order":
            return self.order_logins(m)
        if op == "tv_code":
            return self.tv_code(dev)
        return 400, {"error": "bad_op"}

    def create_pin(self, dev, m, sec):
        """1.38: the first household PIN, from the TV that paired with `code --setup`, once, within 60 minutes, and
        only while no PIN exists. Sealed like every household edit (the SEALED table refuses a plain body)."""
        su = self.setup_until(dev["id"])
        if not su or set(m) - {"op", "new_pin"}:
            return 403, {"error": "pin_admin_only"}
        if su <= self.clock():
            return 403, {"error": "setup_expired"}
        if sec.get("admin_pin"):
            return 409, {"error": "pin_exists"}
        pin = m.get("new_pin")
        if not isinstance(pin, str) or not PIN_RE.fullmatch(pin):
            return 400, {"error": "bad_pin"}
        sec["admin_pin"] = self.pin_record(pin)
        self.write_secrets(sec)
        self.set_meta("pin_wrong", None)
        self.clear_setup_rights()
        return 200, {"ok": True, "pin_set": True}

    def tv_code(self, dev):
        """1.38 (D2): a PIN-holding TV shows a one-time TV code (role device only), sealed to the asking TV. It never
        burns a live admin or move code."""
        if any(self.active_code(p) for p in ("admin", "move")):
            return 409, {"error": "code_busy"}
        if self.closed():
            return 423, {"error": "pairing_closed"}
        code = self.new_code("device", reopen=False)
        payload = {"code": code, "expires": int(self.meta("code_device_exp")), "fingerprint": self.hub_fp}
        return 200, {"ok": True, "code_enc": hsc1_encrypt(payload_key(dev["key"], dev["nonce"]), json.dumps(payload).encode())}

    def remove_device(self, ref, by):
        """1.38: `catseye devices remove`. Admin only; by id or an unambiguous name; never the hub role or itself."""
        if not isinstance(ref, str) or not ref.strip():
            return 400, {"error": "bad_request"}
        rows = list(self.db.execute("SELECT id,name,role FROM devices"))
        hit = [r for r in rows if r[0] == ref] or [r for r in rows if r[1] == ref]
        if not hit:
            return 404, {"error": "no_device"}
        if len(hit) > 1:
            return 409, {"error": "ambiguous", "ids": [r[0] for r in hit]}
        did, name, role = hit[0]
        if did == by["id"] or role == "hub":
            return 400, {"error": "cannot_remove"}
        with self.db:
            self.db.execute("DELETE FROM devices WHERE id=?", (did,))
            self.db.execute("DELETE FROM nonces WHERE did=?", (did,))
        for lid in [k for k, l in self.leases.items() if l.get("device_id") == did]:
            del self.leases[lid]
        self.status.pop(did, None)
        self.nonces.pop(did, None)
        self.refresh_known()
        return 200, {"ok": True, "id": did, "name": name}

    def rename_login(self, m):
        sec = self.read_secrets()
        label = clean(m.get("label"))
        if not label:
            return 400, {"error": "bad_label"}
        hit = [l for l in sec.get("logins") or [] if l.get("id") == m.get("id")]
        for l in hit:
            l["label"] = label
        self.write_secrets(sec)
        return (200, {"ok": True}) if hit else (404, {"error": "no_such_login"})

    def remove_login(self, m):
        if not isinstance(m.get("id"), str):  # fuzz find: a list id used to raise in sqlite (500)
            return 400, {"error": "bad_request"}
        sec = self.read_secrets()
        before = len(sec.get("logins") or [])
        sec["logins"] = [l for l in sec.get("logins") or [] if l.get("id") != m.get("id")]
        self.write_secrets(sec)
        self.db.execute("UPDATE devices SET home_login=NULL WHERE home_login=?", (m.get("id"),))
        self.db.commit()
        return 200, {"ok": True, "removed": before - len(sec["logins"])}

    def order_logins(self, m):
        """The household order (the fallback when a TV has no home login). Ids not named keep their place after."""
        ids = m.get("ids")
        if not isinstance(ids, list) or not all(isinstance(x, str) for x in ids) or len(ids) > 100:
            return 400, {"error": "bad_order"}
        sec = self.read_secrets()
        logins = sec.get("logins") or []
        rank = {x: i for i, x in enumerate(ids)}
        sec["logins"] = sorted(logins, key=lambda l: rank.get(l.get("id"), len(ids)))
        self.write_secrets(sec)
        return 200, {"ok": True, "order": [l.get("id") for l in sec["logins"]]}

    def admin_device_prefs(self, m):
        ref = m.get("device")
        rows = [r for r in self.db.execute("SELECT id, name, role FROM devices") if r[0] == ref or str(r[1]).lower() == str(ref or "").lower()]
        if len(rows) != 1:
            return 404, {"error": "no_such_device"}
        did, name, role = rows[0]
        if role == "hub":
            return 400, {"error": "not_a_tv"}
        home = False
        if "home_login" in m:
            home = m["home_login"]
            if home is not None and home not in [l.get("id") for l in self.logins()]:
                return 404, {"error": "no_such_login"}
        prio = m.get("priority") if isinstance(m.get("priority"), bool) else None
        self.set_prefs(did, home=home, priority=prio)
        h, p = self.prefs(did)
        return 200, {"ok": True, "device": name, "home_login": h, "priority": p}

    # moving ---------------------------------------------------------------------
    def export(self, dev):
        devices = []
        for (did,) in list(self.db.execute("SELECT id FROM devices WHERE role != 'hub'")):
            d = self.device_row(did)
            home, prio = self.prefs(did)
            devices.append({"id": d["id"], "name": d["name"], "role": d["role"], "key": d["key"].decode(), "home_login": home, "priority": prio})
        private = json.dumps({"devices": devices, "secrets": self.read_secrets()}).encode()
        return 200, {"hub_id": self.hub_id, "name": self.name, "records": self.all_records(),
                     "private_enc": hsc1_encrypt(payload_key(dev["key"], dev["nonce"]), private)}

    def import_from(self, export, private):
        """[private] is the decrypted {"devices", "secrets"} part of an export. Devices keep their keys."""
        self.merge([r for r in export.get("records") or [] if valid_record(r)])
        with self.db:
            for d in private.get("devices") or []:
                if isinstance(d, dict) and d.get("id") and d.get("key") and self.device_row(d["id"]) is None:
                    self.db.execute("INSERT INTO devices(id,name,token_hash,role,last_seen,cursor) VALUES(?,?,?,?,0,0)",
                                    (d["id"], clean(d.get("name")) or "Device", "enc:" + hsc1_encrypt(self.key, d["key"].encode()),
                                     d.get("role") if d.get("role") in ("device", "admin") else "device"))
                    self.db.execute("UPDATE devices SET home_login=?, priority=? WHERE id=?",
                                    (d.get("home_login") if isinstance(d.get("home_login"), str) else None, 1 if d.get("priority") is True else 0, d["id"]))
        self.refresh_known()
        theirs = private.get("secrets") or {}
        ours = self.read_secrets()
        logins = {}
        for l in (theirs.get("logins") or []) + (ours.get("logins") or []):
            if isinstance(l, dict) and l.get("id"):
                logins[l["id"]] = l
        merged = {"logins": list(logins.values())}
        for k in ("opensubtitles", "tmdb", "admin_pin"):
            merged[k] = ours.get(k) or theirs.get(k)
        self.write_secrets(merged)
        self.set_meta("replaces", export.get("hub_id"))

    def fingerprint(self):
        live = sorted((r for r in self.all_records() if r["v"] is not None and r["k"].startswith(("profile/", "p/", "cfg/"))),
                      key=lambda r: r["k"])
        md = hashlib.sha256()
        for r in live:
            md.update((r["k"] + "\0" + r["v"] + "\1").encode())
        return len(live), md.hexdigest()[:16]


# --------------------------------------------------------------------------- a v2 client (CLI, moves, tests)

class Untrusted(Exception):
    """A response that wasn't signed by the hub we paired with."""


def signed_call(base, device_id, key, method, path, obj=None, timeout=20, offset=0, nonce=None):
    """One signed request; the response must carry the hub's signature. Returns (status, obj, nonce).
    [obj] may be a function of the nonce (for bodies that encrypt something for this one request)."""
    nonce = nonce or secrets.token_hex(16)
    make = obj
    if callable(obj):
        obj = obj(nonce)
    body = json.dumps(obj, separators=(",", ":")).encode() if obj is not None and method != "GET" else b""
    ts = str(now_ms() + offset)
    headers = {"X-CE-Device": device_id, "X-CE-Ts": ts, "X-CE-Nonce": nonce, "X-CE-Sig": request_sig(key, method, path, ts, nonce, body)}
    if body:
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(base.rstrip("/") + path, data=body or None, method=method, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            status, data, sig = r.status, r.read(), r.headers.get("X-CE-Sig")
    except urllib.error.HTTPError as e:
        status, data, sig = e.code, e.read(), e.headers.get("X-CE-Sig")
    if status in (401, 429) and not sig:  # hubs refuse without signing; nothing in it is trusted beyond a retry hint
        try:
            err = json.loads(data or b"{}")
        except ValueError:
            err = {"error": "unauthorized"}
        if err.get("error") == "bad_time" and isinstance(err.get("now"), int) and offset == 0:
            return signed_call(base, device_id, key, method, path, make, timeout, offset=err["now"] - now_ms())  # a fresh nonce (and seal)
        return status, err, nonce
    if not sig or not hmac.compare_digest(sig, response_sig(key, nonce, status, data)):
        raise Untrusted("That address didn't prove it's your hub.")
    return status, json.loads(data or b"{}"), nonce


def plain_call(base, method, path, obj=None, timeout=20):
    body = json.dumps(obj).encode() if obj is not None else None
    req = urllib.request.Request(base.rstrip("/") + path, data=body, method=method, headers={"Content-Type": "application/json"} if body else {})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, json.loads(r.read() or b"{}")
    except urllib.error.HTTPError as e:
        try:
            return e.code, json.loads(e.read() or b"{}")
        except ValueError:
            return e.code, {"error": "http_%d" % e.code}


def finish_run(kind, sid, run, a_hex, answer):
    """Client side of a v3 run: checks the hub's identity signature over the transcript and derives the keys.
    Returns (confirm to send, hub confirm key, seal key, transcript). Raises Untrusted on anything off."""
    b = pake_dec(answer.get("b")) if isinstance(answer, dict) else None
    sign_pub, box_pub, hub_id = (answer.get(k) for k in ("sign_pub", "box_pub", "hub_id")) if b else (None, None, None)
    if b is None or answer.get("sid") != sid or not isinstance(hub_id, str) or load_spki(sign_pub) is None or load_spki(box_pub) is None:
        raise Untrusted("That hub's answer wasn't a pairing answer. Not paired.")
    t = pake_transcript(kind, sid, a_hex, answer["b"], hub_id, sign_pub, box_pub)
    if not verify_hub_sig(sign_pub, t, answer.get("sig")):
        raise Untrusted("That hub didn't sign its answer. Not paired.")
    dev_confirm, hub_key, seal = pake_keys(run.shared(b), t)
    return dev_confirm, hub_key, seal, t


def open_done(answer, done, hub_key, seal, t):
    """The hub's last message: it proves it knew the code (MAC under the run's key), then the secret opens."""
    if not isinstance(done, dict) or done.get("hub_id") != answer.get("hub_id"):
        raise Untrusted("That hub doesn't know the code. Not paired.")
    want = hub_done_mac(hub_key, t, done.get("device_id"), done.get("hub_id"), done.get("role"), done.get("secret_enc"))
    secret = hsc1_decrypt(seal, done.get("secret_enc"))
    if not hmac.compare_digest(want, str(done.get("mac", ""))) or not secret:
        raise Untrusted("That hub doesn't know the code. Not paired.")
    return dict(done, sign_pub=answer["sign_pub"], box_pub=answer["box_pub"],
                fingerprint=hub_fingerprint_keys(answer["sign_pub"], answer["box_pub"])), secret.decode()


def pair_with_code(base, code, device_name, device_id=None, call=None):
    """v3 code pairing, client side: SPEKE under the code, so nothing on the wire (or sent to a rogue) lets anyone
    test code guesses offline. Returns (status, resp with the hub's pinned keys, secret)."""
    code = "".join(ch for ch in str(code) if ch in "0123456789")
    call = call or (lambda m, p, o: plain_call(base, m, p, o))
    sid = secrets.token_hex(16)
    run = Pake(code, "pair", sid)
    a_hex = pake_enc(run.public)
    st, r = call("POST", "/v1/pair/start", {"sid": sid, "a": a_hex, "device_name": device_name, "device_id": device_id})
    if st != 200:
        return st, r, None
    confirm, hub_key, seal, t = finish_run("pair", sid, run, a_hex, r)
    st, done = call("POST", "/v1/pair/finish", {"sid": sid, "confirm": confirm})
    if st != 200:
        return st, done, None
    out, secret = open_done(r, done, hub_key, seal, t)
    return st, out, secret


def move_hub(new_hub, old_base, code, self_url):
    """'Move hub here': pair with the old hub using its move code, take the export, tell it where the hub went."""
    st, pr, secret = pair_with_code(old_base, code, new_hub.name)
    if st != 200:
        raise RuntimeError("Pairing with the old hub failed: %s" % pr.get("error"))
    if pr.get("role") != "hub":
        raise RuntimeError("That was a TV code. Run `code --move` on the old hub.")
    key = device_key(secret)
    st, exp, nonce = signed_call(old_base, pr["device_id"], key, "GET", "/v1/admin/export", timeout=60)
    if st != 200:
        raise RuntimeError("Export failed (%s)" % st)
    private = json.loads(hsc1_decrypt(payload_key(key, nonce), exp.get("private_enc")) or b"{}")
    with new_hub.lock:
        new_hub.import_from(exp, private)
    # An old in-app hub carries on as a normal device of this hub: hand it credentials, encrypted for it alone.
    with new_hub.lock:
        old_id, old_secret = new_hub.mint(exp.get("name") or "Old hub", "device")

    def moved_body(n):
        creds = json.dumps({"device_id": old_id, "secret": old_secret}).encode()
        return {"moved_to": self_url, "hub_id": new_hub.hub_id, "device_enc": hsc1_encrypt(payload_key(key, n), creds)}
    st, _, _ = signed_call(old_base, pr["device_id"], key, "POST", "/v1/admin/moved", moved_body)
    if st != 200:
        raise RuntimeError("The old hub didn't take the forwarding note (%s)" % st)
    return pr.get("hub_id")


# --------------------------------------------------------------------------- HTTP: one selector thread, 10 workers

class HubServer:
    """Reads whole requests on one selector thread (idle or slow sockets cost no threads), checks the peer at
    accept, enforces the Host rule, the body caps and a 10 s deadline, then hands complete requests to WORKERS
    workers through a queue of at most QUEUE_MAX (503 beyond). A bad request only ever drops its own connection."""

    def __init__(self, hub, bind, port, deadline=REQUEST_DEADLINE, workers=WORKERS):
        self.hub, self.deadline = hub, deadline
        self.sock = socket.socket(socket.AF_INET6 if ":" in bind else socket.AF_INET)
        self.sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.sock.bind((bind, port))
        self.sock.listen(128)
        self.sock.setblocking(False)
        self.port = self.sock.getsockname()[1]
        self.sel = selectors.DefaultSelector()
        self.sel.register(self.sock, selectors.EVENT_READ, None)
        self.pool = concurrent.futures.ThreadPoolExecutor(max_workers=workers)
        self.conns = collections.OrderedDict()
        self.inflight = 0            # requests handed to the pool and not yet answered
        self.inflight_lock = threading.Lock()
        self.buffered = 0            # body bytes held by connections being read
        self.running = True

    def serve_forever(self):
        while self.running:
            try:
                events = self.sel.select(timeout=0.5)
            except (OSError, ValueError):
                break
            for k, _ in events:
                try:
                    if k.data is None:
                        self._accept()
                    else:
                        self._read(k.fileobj)
                except Exception:  # N-H1: one connection's problem never leaves the loop
                    if k.data is not None:
                        self._drop(k.fileobj)
            now = time.monotonic()
            for c, st in list(self.conns.items()):
                if now - st["start"] > self.deadline:
                    self._drop(c)

    def shutdown(self):
        self.running = False
        time.sleep(0.6)
        for c in list(self.conns):
            self._drop(c)
        try:
            self.sel.close()
            self.sock.close()
        except OSError:
            pass
        self.pool.shutdown(wait=False)

    def _accept(self):
        try:
            c, addr = self.sock.accept()
        except OSError:
            return
        if not allowed(addr[0]):  # before anything is read
            c.close()
            return
        c.setblocking(False)
        self.conns[c] = {"start": time.monotonic(), "buf": bytearray(), "peer": addr[0], "need": None}
        self.sel.register(c, selectors.EVENT_READ, "c")
        while self.conns and len(self.conns) + self.inflight > MAX_OPEN:
            self._drop(next(iter(self.conns)))

    def _drop(self, c):
        st = self.conns.pop(c, None)
        if st is not None:
            self.buffered -= len(st["buf"])
        try:
            self.sel.unregister(c)
        except Exception:
            pass
        try:
            c.close()
        except OSError:
            pass

    def _read(self, c):
        st = self.conns.get(c)
        if st is None:
            return
        try:
            chunk = c.recv(65536)
        except (BlockingIOError, InterruptedError):
            return
        except OSError:
            return self._drop(c)
        if not chunk:
            return self._drop(c)
        if self.buffered + len(chunk) > BUFFER_BUDGET:
            return self._finish(c, 503, {"error": "busy"})
        st["buf"] += chunk
        self.buffered += len(chunk)
        if st["need"] is None:
            end = st["buf"].find(b"\r\n\r\n")
            if end < 0:
                if len(st["buf"]) > HEADER_CAP:
                    return self._finish(c, 431, {"error": "headers_too_large"})
                return
            head = bytes(st["buf"][:end]).decode("iso-8859-1")
            del st["buf"][:end + 4]
            self.buffered -= end + 4
            lines = head.split("\r\n")
            parts = lines[0].split(" ")
            if len(parts) != 3:
                return self._finish(c, 400, {"error": "bad_request"})
            headers = {}
            for l in lines[1:]:
                if ":" in l:
                    k, v = l.split(":", 1)
                    headers[k.strip().lower()] = v.strip()
            st["method"], st["path"], st["headers"] = parts[0], parts[1], headers
            if not host_ok(headers.get("host")):
                return self._finish(c, 421, {"error": "wrong_host"})
            cl = headers.get("content-length", "0").strip()
            if not LENGTH_RE.fullmatch(cl):  # ASCII digits only: '²' and '١' pass str.isdigit() but not int() (N-H1)
                return self._finish(c, 400, {"error": "bad_length"})
            n = int(cl)
            if n > self.hub.body_cap(parts[0], parts[1], headers):
                return self._finish(c, 413, {"error": "too_large"})
            if n and parts[0] in ("POST", "PUT") and not headers.get("content-type", "").lower().startswith("application/json"):
                return self._finish(c, 415, {"error": "json_only"})
            st["need"] = n
        if len(st["buf"]) >= st["need"]:
            if self.inflight >= QUEUE_MAX:
                return self._finish(c, 503, {"error": "busy"})
            body = bytes(st["buf"][:st["need"]])
            self.buffered -= len(st["buf"])
            self.conns.pop(c, None)
            self.sel.unregister(c)
            c.setblocking(True)
            c.settimeout(self.deadline)
            with self.inflight_lock:
                self.inflight += 1
            try:
                self.pool.submit(self._work, c, st["method"], st["path"], st["headers"], body, st["peer"])
            except RuntimeError:  # shutting down
                with self.inflight_lock:
                    self.inflight -= 1
                c.close()

    def _work(self, c, method, path, headers, body, peer):
        try:
            try:
                status, _, extra, data = self.hub.handle(method, path, headers, body, peer)
            except Exception:
                status, extra, data = 500, {}, b'{"error":"server_error"}'
            self._send(c, status, data, extra)
        finally:
            with self.inflight_lock:
                self.inflight -= 1

    def _finish(self, c, status, obj):
        st = self.conns.pop(c, None)
        if st is not None:
            self.buffered -= len(st["buf"])
        try:
            self.sel.unregister(c)
        except Exception:
            pass
        c.setblocking(True)
        c.settimeout(2)
        self._send(c, status, json.dumps(obj).encode(), {})

    def _send(self, c, status, data, extra):
        head = "HTTP/1.1 %d %s\r\nContent-Type: application/json\r\nContent-Length: %d\r\nCache-Control: no-store\r\nConnection: close\r\n" % (
            status, "OK" if status < 400 else "Error", len(data))
        for k, v in extra.items():
            head += "%s: %s\r\n" % (k, v)
        try:
            c.sendall(head.encode() + b"\r\n" + data)
        except OSError:
            pass
        finally:
            try:
                c.close()
            except OSError:
                pass


# --------------------------------------------------------------------------- mDNS (address discovery only)

def lan_ip():
    """The LAN address, skipping Tailscale (100.64/10) and Docker (172.17/16) where possible."""
    cands = []
    for probe in ("192.168.255.255", "10.255.255.255", "172.31.255.255"):
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            s.connect((probe, 1))  # no packet is sent; this only picks the outgoing interface
            cands.append(s.getsockname()[0])
        except OSError:
            pass
        finally:
            s.close()
    for ip in cands:
        a = ipaddress.ip_address(ip)
        if a not in TAILSCALE4 and a not in ipaddress.ip_network("172.17.0.0/16") and not a.is_loopback:
            return ip
    return cands[0] if cands else "127.0.0.1"


def _name(n):
    return b"".join(bytes([len(p.encode()[:63])]) + p.encode()[:63] for p in n.rstrip(".").split(".")) + b"\0"


def _read_name(data, off):
    labels, jumped, end = [], False, off
    for _ in range(64):
        if off >= len(data):
            raise ValueError("short packet")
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
    """Answers _catseye._tcp.local queries with PTR, SRV, TXT and A records."""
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
        with self.hub.lock:  # the DB isn't shared between threads without the lock
            name, hub_id, replaces = self.hub.name, self.hub.hub_id, self.hub.meta("replaces")
        inst = "%s.%s" % (re.sub(r"[.\x00-\x1f]", " ", name)[:40], self.SERVICE)
        host = "catseye-%s.local." % hub_id[:8]
        txt = [b"v=2", ("hub_id=%s" % hub_id).encode()]
        if replaces:
            txt.append(("replaces=%s" % replaces).encode())
        txt_rdata = b"".join(bytes([len(t)]) + t for t in txt)
        recs = [
            (_name(self.SERVICE), 12, 0x0001, 4500, _name(inst)),
            (_name(inst), 33, 0x8001, 120, struct.pack(">HHH", 0, 0, self.port) + _name(host)),
            (_name(inst), 16, 0x8001, 4500, txt_rdata),
            (_name(host), 1, 0x8001, 120, socket.inet_aton(lan_ip())),
        ]
        out = struct.pack(">HHHHHH", 0, 0x8400, 0, len(recs), 0, 0)
        for nm, rtype, cls, ttl, rdata in recs:
            out += nm + struct.pack(">HHIH", rtype, cls, ttl, len(rdata)) + rdata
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
                for _ in range(min(qd, 16)):
                    name, off = _read_name(data, off)
                    off += 4
                    if name == self.SERVICE or name.endswith("." + self.SERVICE):
                        hit = True
                if hit:
                    self.sock.sendto(self.answer(), ("224.0.0.251", 5353))
            except Exception:
                continue


# --------------------------------------------------------------------------- command line

def init_key(path):
    """Creates the 32-byte secrets key (mode 600) if it doesn't exist. Never overwrites an existing key."""
    if os.path.exists(path):
        return False
    os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "wb") as f:
        f.write(secrets.token_bytes(32))
    return True


def load_key(path):
    """The secrets key lives in its own file (0600), apart from the database."""
    if not os.path.exists(path):
        try:
            init_key(path)
        except OSError as e:
            sys.exit("No hub key at %s and it can't be created here (%s).\n"
                     "Create it once with:  sudo -u catseye python3 catseye_hub.py key-init --key-file %s\n"
                     "(the systemd unit keeps that folder read-only on purpose)." % (path, e.strerror, path))
    with open(path, "rb") as f:
        key = f.read()
    if len(key) != 32:
        sys.exit("The key file must hold 32 bytes: %s" % path)
    return key


def read_hub_id(db):
    """The hub_id already in the database, read only (the service may be running), or None if there isn't one yet."""
    if not os.path.exists(db):
        return None
    try:
        c = sqlite3.connect("file:%s?mode=ro" % urllib.parse.quote(os.path.abspath(db)), uri=True)
        try:
            row = c.execute("SELECT v FROM meta WHERE k='hub_id'").fetchone()
        finally:
            c.close()
    except sqlite3.Error:
        return None
    return row[0] if row else None


def secure_data_dir(db):
    """Data folder 700, database files 600 (M12)."""
    d = os.path.dirname(os.path.abspath(db))
    os.makedirs(d, mode=0o700, exist_ok=True)
    try:
        os.chmod(d, 0o700)
        for f in os.listdir(d):
            if f.startswith(os.path.basename(db)):
                os.chmod(os.path.join(d, f), 0o600)
    except OSError:
        pass


def main(argv=None):
    os.umask(0o077)
    ap = argparse.ArgumentParser(description="Cats Eye home hub")
    ap.add_argument("command", choices=["serve", "code", "status", "move-from", "key-init", "reports", "pin-reset", "hub-id"])
    ap.add_argument("url", nargs="?")
    ap.add_argument("--db", default=os.environ.get("CATSEYE_DB", "/var/lib/catseye-hub/hub.db"))
    ap.add_argument("--key-file", default=os.environ.get("CATSEYE_KEY", "/etc/catseye-hub/hub.key"))
    ap.add_argument("--port", type=int, default=int(os.environ.get("CATSEYE_PORT", "8765")))
    ap.add_argument("--bind", default=os.environ.get("CATSEYE_BIND", "0.0.0.0"))
    ap.add_argument("--name")
    ap.add_argument("--mdns", action="store_true")
    ap.add_argument("--intro-job", action="store_true", help=argparse.SUPPRESS)  # 1.36: removed; accepted so old units still start
    ap.add_argument("--admin", action="store_true", help="code: pair the catseye admin CLI")
    ap.add_argument("--move", action="store_true", help="code: let a new hub take over")
    ap.add_argument("--setup", action="store_true", help="code: pair the first TV, which may then create the household PIN (60 minutes)")
    ap.add_argument("--code")
    ap.add_argument("--self-url")
    a = ap.parse_args(argv)
    if a.intro_job:
        print("--intro-job is ignored: the intro finder was removed in 1.36.", flush=True)
    if a.command == "key-init":
        made = init_key(a.key_file)
        print(("Created the hub key at %s (back it up separately)." if made else "Key already exists at %s; left unchanged.") % a.key_file)
        return
    if a.command == "hub-id":
        # 1.40.1: install.sh puts this in the avahi ad, so it carries the same hub_id as the hub's own (Mdns). Read only
        # when the database has one (a running hub is left alone); a first install makes the database here, as serve would.
        hid = read_hub_id(a.db)
        if hid is None:
            secure_data_dir(a.db)
            hid = Hub(a.db, load_key(a.key_file)).hub_id
            secure_data_dir(a.db)
        print(hid)
        return
    secure_data_dir(a.db)
    hub = Hub(a.db, load_key(a.key_file), name=a.name)
    secure_data_dir(a.db)
    if a.command == "code":
        purpose = "admin" if a.admin else "move" if a.move else "setup" if a.setup else "device"
        what = {"device": "pair a TV", "admin": "pair the catseye CLI (catseye pair URL CODE)", "move": "move the hub (move-from ... --code)",
                "setup": "set up your first TV (it can make the household PIN for 60 minutes)"}[purpose]
        try:
            c = hub.new_code(purpose)
        except PinExists:
            sys.exit("A PIN is already set. Change it with catseye settings admin-pin, or reset it on the hub with catseye_hub.py pin-reset.")
        print("Code to %s: %s %s  (10 minutes, works once)" % (what, c[:4], c[4:]))
        print("Hub fingerprint: %s" % hub.hub_fp)
    elif a.command == "pin-reset":
        hub.pin_reset()
        print("PIN removed. Make a new one with catseye_hub.py code --setup, or catseye settings admin-pin.")
    elif a.command == "status":
        n, fp = hub.fingerprint()
        devs = hub.db.execute("SELECT COUNT(*) FROM devices").fetchone()[0]
        print("Hub %s (%s, fingerprint %s): %d records, %d devices, %d logins, content %s%s%s" % (
            hub.name, hub.hub_id, hub.hub_fp, n, devs, len(hub.logins()), fp,
            ", moved to " + hub.meta("moved_to") if hub.meta("moved_to") else "",
            ", pairing closed (run code to reopen)" if hub.closed() else ""))
    elif a.command == "reports":
        reps = hub.read_reports()["reports"]
        if not reps:
            print("No problem reports yet.")
        for r in reps[-10:]:
            print("%s  %s  %s %s  %s" % (r["id"].split("-")[0], r["device"], r["app"], r["version"], r["summary"][:60]))
        if reps:
            print("Full reports: %s" % hub.reports_dir)
    elif a.command == "move-from":
        if not (a.url and a.code and a.self_url):
            sys.exit("move-from needs the old hub's URL, --code (from `code --move` on the old hub) and --self-url")
        if not private_url(a.self_url):
            sys.exit("--self-url must be a home-network address")
        old = move_hub(hub, a.url, a.code, a.self_url)
        n, fp = hub.fingerprint()
        print("Moved hub %s here: %d records, content %s. Devices will follow." % (old, n, fp))
    else:
        srv = HubServer(hub, a.bind, a.port)
        if a.mdns:
            try:
                Mdns(hub, srv.port).start()
            except OSError as e:
                print("mDNS off (%s). Devices can still use the address." % e.strerror, flush=True)
        print("Cats Eye hub '%s' (fingerprint %s) on port %d. Pair a TV: run `catseye_hub.py code`." % (
            hub.name, hub.hub_fp, srv.port), flush=True)
        srv.serve_forever()


if __name__ == "__main__":
    main()
