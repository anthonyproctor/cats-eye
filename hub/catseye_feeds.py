#!/usr/bin/env python3
"""
catseye-feeds: the Game Companion's Bets and Fantasy fetcher (1.9). A separate program and user from the hub, with no
listening socket. Design and rules: docs/design/threat-1.9.md.

    sudo python3 catseye_feeds.py install-kalshi --from ~/.config/cats-eye-kalshi      # owner step, once
    sudo python3 catseye_feeds.py install-fantasy --from-file ~/.config/cats-eye-espn/espn.json --league N --team N
    python3 catseye_feeds.py run          # the service (catseye-feeds.service)
    python3 catseye_feeds.py status       # what's set up and when it last fetched (never the data)

- Secrets live only in /etc/catseye-feeds (700, files 600, owner catseye-feeds). The hub never holds them.
- It reads nothing a TV wrote except the mtime of /var/lib/catseye-feeds/want/feeds.want (the hub touches it when a
  TV asks). It fetches only while that's under 5 minutes old.
- Outbound: GET only, two pinned hosts, an allowlist of paths, no redirects (urllib would re-send the cookie), a
  1 MB cap and a 15 s deadline per call, backoff to 10 minutes. Errors are logged as host and status only.
- Output: small trimmed snapshots in /var/lib/catseye-feeds/out (750, group catseye, files 640, written by rename,
  only when they change). No account ids, emails, order ids or balance.
- Display only: there is no POST, PUT or DELETE anywhere in this file, and no order, cancel or transfer path.
Standard library plus `cryptography` for the Kalshi signature (apt python3-cryptography, 38 or newer; imported only
when a key is loaded). Ed25519, or RSA-PSS with SHA-256 and a 32-byte salt; checked against RFC 8032 and openssl in tests.
"""
import argparse
import base64
import http.client
import json
import os
import pwd
import re
import secrets
import socket
import stat
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

KALSHI_HOST = "api.elections.kalshi.com"
FANTASY_HOST = "lm-api-reads.fantasy.espn.com"
KALSHI_API = "/trade-api/v2"
CONFIG_DIR = os.environ.get("CATSEYE_FEEDS_CONFIG", "/etc/catseye-feeds")
STATE_DIR = os.environ.get("CATSEYE_FEEDS_STATE", "/var/lib/catseye-feeds")
BODY_CAP = 1024 * 1024
DEADLINE = 15.0
KEY_FILE_CAP = 16 * 1024
WANT_FOR = 300          # seconds a TV's ask keeps the fetcher awake
PERIOD = 60             # seconds between fetches while wanted
BACKOFF_MAX = 600
BETS_ROWS = 100
SETTLED_ROWS = 20  # 1.23 review A 1: the newest settlements keep their place ahead of the prices
FANTASY_ROWS = 30
OPP_ROWS = 20
# 1.23: Kalshi's game-winner series, for the live win price on the TV's Bets tab (public market data).
QUOTE_SERIES = ("KXNFLGAME", "KXNBAGAME", "KXNHLGAME", "KXNCAAFGAME")
# ESPN injury statuses worth showing (the TV mutes OUT, injured reserve and suspended players).
INJURY = {"OUT", "DOUBTFUL", "QUESTIONABLE", "INJURY_RESERVE", "SUSPENSION", "DAY_TO_DAY"}
SNAPSHOT_CAP = 64 * 1024
NFL_TEAMS = {1: "ATL", 2: "BUF", 3: "CHI", 4: "CIN", 5: "CLE", 6: "DAL", 7: "DEN", 8: "DET", 9: "GB", 10: "TEN", 11: "IND", 12: "KC",
             13: "LV", 14: "LAR", 15: "MIA", 16: "MIN", 17: "NE", 18: "NO", 19: "NYG", 20: "NYJ", 21: "PHI", 22: "ARI", 23: "PIT",
             24: "LAC", 25: "SF", 26: "SEA", 27: "TB", 28: "WSH", 29: "CAR", 30: "JAX", 33: "BAL", 34: "HOU"}
POSITIONS = {1: "QB", 2: "RB", 3: "WR", 4: "TE", 5: "K", 16: "D/ST"}
SLOTS = {0: "QB", 2: "RB", 4: "WR", 6: "TE", 16: "D/ST", 17: "K", 20: "Bench", 21: "IR", 23: "FLEX"}

def clean(s, n=60):
    return re.sub(r"[\x00-\x1f\x7f-\x9f]", "", str(s if s is not None else ""))[:n]


class KeyProblem(Exception):
    """A reason code only (never file contents or the path's secrets)."""


class FetchProblem(Exception):
    pass


# --------------------------------------------------------------------------- key files and signing (cryptography)

# Signing uses the `cryptography` package (Raspberry Pi OS / Debian: apt install python3-cryptography; 38 or newer).
# It's imported here, on first use, so the rest of this file (and the hub, which never imports it) works without it,
# and a Pi that lacks it gets a reason code instead of a traceback.

def _crypto():
    try:
        from cryptography.exceptions import UnsupportedAlgorithm
        from cryptography.hazmat.primitives import hashes, serialization
        from cryptography.hazmat.primitives.asymmetric import ed25519, padding, rsa
    except ImportError:
        raise KeyProblem("crypto_missing")
    return UnsupportedAlgorithm, hashes, serialization, ed25519, padding, rsa


_PEM = re.compile(r"-----BEGIN ((?:RSA )?PRIVATE KEY)-----[A-Za-z0-9+/=\s]+-----END \1-----")


def parse_private_key(pem_text):
    """An Ed25519 or RSA private key from PEM (PKCS#8, or PKCS#1 for RSA). Returns {"type": "ed25519"|"rsa", "obj":
    the cryptography key}; raises KeyProblem with a code only (never key bytes)."""
    if "ENCRYPTED" in pem_text:
        raise KeyProblem("key_encrypted")
    m = _PEM.search(pem_text)
    if not m:
        raise KeyProblem("key_bad_format")
    unsupported, _, serialization, ed25519, _, rsa = _crypto()
    try:
        obj = serialization.load_pem_private_key(m.group(0).encode("ascii"), password=None)
    except TypeError:  # it wants a password
        raise KeyProblem("key_encrypted") from None
    except (ValueError, unsupported):
        raise KeyProblem("key_bad_format") from None
    if isinstance(obj, ed25519.Ed25519PrivateKey):
        return {"type": "ed25519", "obj": obj}
    if isinstance(obj, rsa.RSAPrivateKey):
        return {"type": "rsa", "obj": obj}
    raise KeyProblem("key_bad_format")  # EC, DSA, X25519 and the rest: Kalshi takes Ed25519 or RSA


def sign(key, msg):
    """Ed25519 as is; RSA as Kalshi documents it: RSASSA-PSS, SHA-256, MGF1(SHA-256), salt length = digest (32)."""
    _, hashes, _, _, padding, _ = _crypto()
    if key["type"] == "ed25519":
        return key["obj"].sign(msg)
    return key["obj"].sign(msg, padding.PSS(mgf=padding.MGF1(hashes.SHA256()), salt_length=padding.PSS.DIGEST_LENGTH),
                           hashes.SHA256())


def _read_small(path, need_private=True):
    try:
        st = os.stat(path)
    except FileNotFoundError:
        raise KeyProblem("key_not_found")
    except OSError:
        raise KeyProblem("key_unreadable")
    if not stat.S_ISREG(st.st_mode) or st.st_size > KEY_FILE_CAP:
        raise KeyProblem("key_bad_format")
    if need_private and st.st_mode & 0o077:
        raise KeyProblem("key_too_open")  # group or others can read it: chmod 600 first
    try:
        with open(path, "r", encoding="utf-8", errors="strict") as f:
            return f.read(KEY_FILE_CAP)
    except (OSError, UnicodeDecodeError):
        raise KeyProblem("key_unreadable")


KEY_ID_NAMES = ("key_id", "api_key_id", "keyid", "apikeyid", "access_key", "kalshi_api_key_id", "kalshi_key_id", "api_key", "id")
KEY_FILE_NAMES = ("private_key_file", "private_key_path", "key_file", "key_path", "pem", "private_key")


def load_kalshi(path):
    """The Kalshi key id and private key from [path]: a folder (a kalshi.json or key_id file, plus exactly one .pem or
    .key), a JSON file naming the key file (or holding the PEM itself), or a .pem with a key_id file beside it.
    Raises KeyProblem(code). Nothing it reads is ever printed or logged."""
    path = os.path.abspath(os.path.expanduser(str(path or "")))
    try:
        os.stat(path)
    except FileNotFoundError:
        raise KeyProblem("key_not_found")
    except OSError:
        raise KeyProblem("key_unreadable")
    folder, pem_path, pem_text, key_id = None, None, None, None
    if os.path.isdir(path):
        folder = path
        if os.path.isfile(os.path.join(folder, "kalshi.json")):
            path = os.path.join(folder, "kalshi.json")
    if path.endswith(".json"):
        try:
            cfg = json.loads(_read_small(path))
        except ValueError:
            raise KeyProblem("key_bad_format")
        if not isinstance(cfg, dict):
            raise KeyProblem("key_bad_format")
        low = {str(k).lower(): v for k, v in cfg.items()}
        key_id = next((low[k] for k in KEY_ID_NAMES if isinstance(low.get(k), str)), None)
        pf = next((low[k] for k in KEY_FILE_NAMES if isinstance(low.get(k), str)), None)
        folder = os.path.dirname(path)
        if pf and "BEGIN" in pf:
            pem_text = pf
        elif pf:
            pem_path = os.path.join(folder, os.path.expanduser(pf))
    elif folder is None:
        pem_path, folder = path, os.path.dirname(path)
    if key_id is None:
        for n in ("key_id", "key_id.txt", "api_key_id"):
            p = os.path.join(folder, n)
            if os.path.isfile(p):
                key_id = _read_small(p, need_private=False).strip()
                break
    if pem_path is None and pem_text is None:
        try:
            pems = sorted(n for n in os.listdir(folder) if n.endswith((".pem", ".key")) and not n.startswith("."))
        except OSError:
            raise KeyProblem("key_unreadable")
        if len(pems) != 1:
            raise KeyProblem("key_not_found" if not pems else "key_ambiguous")
        pem_path = os.path.join(folder, pems[0])
    if not isinstance(key_id, str) or not re.fullmatch(r"[A-Za-z0-9-]{8,64}", key_id or ""):
        raise KeyProblem("key_id_missing")
    if pem_text is None:
        pem_text = _read_small(pem_path)
    return {"key_id": key_id, "key": parse_private_key(pem_text), "pem": pem_text}


def kalshi_headers(creds, method, path, now_ms=None):
    """Kalshi's request signature: base64(sign(timestamp_ms + METHOD + path-without-query))."""
    ts = str(now_ms if now_ms is not None else int(time.time() * 1000))
    msg = (ts + method + path.split("?")[0]).encode()
    return {"KALSHI-ACCESS-KEY": creds["key_id"], "KALSHI-ACCESS-TIMESTAMP": ts,
            "KALSHI-ACCESS-SIGNATURE": base64.b64encode(sign(creds["key"], msg)).decode()}



def _json(data):
    try:
        v = json.loads(data.decode("utf-8"))
    except (ValueError, UnicodeDecodeError, RecursionError):
        raise FetchProblem("bad_answer")
    if not isinstance(v, dict):
        raise FetchProblem("bad_answer")
    return v


def _num(v):
    if isinstance(v, bool):
        return None
    if isinstance(v, (int, float)):
        return v
    if isinstance(v, str) and re.fullmatch(r"-?\d{1,9}(\.\d{1,6})?", v):
        return float(v)
    return None


def _count(m, name):
    """Kalshi contract counts: the fixed-point *_fp strings ("10.00"), or a legacy integer field."""
    v = _num(m.get(name + "_fp"))
    return v if v is not None else _num(m.get(name))


def _cents(m, name):
    """Kalshi prices: integer cents, or the *_dollars strings (the only form the API sends since fixed point)."""
    v = _num(m.get(name))
    if v is not None:
        return int(v)
    d = _num(m.get(name + "_dollars"))
    return int(round(d * 100)) if d is not None else None



def valid_fantasy(v):
    """The settings `catseye fantasy set` sends. Returns a clean dict or None."""
    if not isinstance(v, dict):
        return None
    s2, swid = v.get("espn_s2"), v.get("swid")
    league, team, season = v.get("league_id"), v.get("team_id"), v.get("season")
    if not (isinstance(s2, str) and 20 <= len(s2) <= 2048 and re.fullmatch(r"[A-Za-z0-9%+/=_.-]+", s2)):
        return None
    if not (isinstance(swid, str) and re.fullmatch(r"\{[0-9A-Fa-f-]{36}\}", swid)):
        return None
    if not (isinstance(league, int) and 0 < league < 10 ** 12 and isinstance(team, int) and 0 < team < 1000
            and isinstance(season, int) and 2000 <= season <= 2100):
        return None
    return {"espn_s2": s2, "swid": swid, "league_id": league, "team_id": team, "season": season}




def kalshi_settings_path():
    return os.path.join(CONFIG_DIR, "kalshi")


def espn_settings_path():
    return os.path.join(CONFIG_DIR, "espn.json")


# --------------------------------------------------------------------------- fetching: GET only, pinned, no redirects

class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a, **k):
        return None  # a 3xx is an error: the cookie and the signature must never follow one


class _Watch:
    """The wall-clock deadline for one call. Every socket the call opens is registered here; when the deadline passes,
    a timer shuts them all down, so a server that drips one byte a second (during connect, TLS, headers or body)
    can't hold the fetcher past it. A per-read socket timeout alone resets on every byte."""

    def __init__(self, deadline):
        self.end = time.monotonic() + deadline
        self.fired = False
        self._socks = []
        self._lock = threading.Lock()
        self._done = threading.Event()
        self._thread = threading.Thread(target=self._wait, args=(deadline,), name="catseye-deadline", daemon=True)

    def _wait(self, deadline):
        if not self._done.wait(deadline):
            self.fire()

    def left(self):
        return self.end - time.monotonic()

    def add(self, sock):
        with self._lock:
            if self.fired:
                sock.close()
                raise socket.timeout("deadline")
            self._socks.append(sock)

    def fire(self):
        with self._lock:
            self.fired = True
            for sock in self._socks:
                try:
                    sock.shutdown(socket.SHUT_RDWR)
                except OSError:
                    pass

    def __enter__(self):
        self._thread.start()
        return self

    def __exit__(self, *a):
        self._done.set()
        self._thread.join()
        return False


def _opener(watch):
    """An opener for one call: no redirects, and every connection's socket registered with [watch]."""
    def watched(conn_class):
        class Conn(conn_class):
            def __init__(self, *a, **k):
                super().__init__(*a, **k)
                self._create_connection = self._watched_connection

            def _watched_connection(self, address, timeout, source_address=None):
                sock = socket.create_connection(address, max(0.05, min(timeout, watch.left())), source_address)
                watch.add(sock)  # the raw socket: shutting it down also ends a TLS handshake or read on top of it
                return sock
        return Conn

    class Http(urllib.request.HTTPHandler):
        def http_open(self, req):
            return self.do_open(watched(http.client.HTTPConnection), req)

    class Https(urllib.request.HTTPSHandler):
        def https_open(self, req):
            return self.do_open(watched(http.client.HTTPSConnection), req, context=self._context)

    return urllib.request.build_opener(_NoRedirect, Http, Https)

ALLOWED = (
    (KALSHI_HOST, re.compile(r"/trade-api/v2/portfolio/(positions|settlements)\?[A-Za-z0-9_=&]{0,80}")),
    (KALSHI_HOST, re.compile(r"/trade-api/v2/markets\?tickers=[A-Z0-9.,_-]{1,1400}")),
    # 1.23: the public win price for today's games (no key, no cookie; docs/design/threat-1.23.md).
    (KALSHI_HOST, re.compile(r"/trade-api/v2/markets\?series_ticker=(KXNFLGAME|KXNBAGAME|KXNHLGAME|KXNCAAFGAME)&status=open&limit=200")),
    (FANTASY_HOST, re.compile(r"/apis/v3/games/ffl/seasons/\d{4}/segments/0/leagues/\d{1,12}\?forTeamId=\d{1,3}&view=mRoster")),
    (FANTASY_HOST, re.compile(r"/apis/v3/games/ffl/seasons/\d{4}/segments/0/leagues/\d{1,12}\?scoringPeriodId=\d{1,2}&view=mMatchupScore&view=mTeam")),
)


def allowed(url):
    u = urllib.parse.urlsplit(url)
    if u.scheme != "https" or u.username or u.password or u.port not in (None, 443) or u.fragment:
        return False
    target = u.path + ("?" + u.query if u.query else "")
    return any(u.hostname == host and rx.fullmatch(target) for host, rx in ALLOWED)


def https_get(url, headers, cap=BODY_CAP, deadline=DEADLINE):
    """The only network call in this program. Returns (status, bytes). Raises FetchProblem with a code only."""
    if not allowed(url):
        raise FetchProblem("not_allowed")
    return _get(url, headers, cap, deadline)


def _get(url, headers, cap, deadline):
    """The fetch itself, for an already-allowed URL. [deadline] seconds covers connect, TLS, headers and body."""
    req = urllib.request.Request(url, method="GET")
    req.add_header("Accept", "application/json")
    req.add_header("User-Agent", "CatsEyeFeeds/1.9")
    for k, v in headers.items():
        req.add_unredirected_header(k, v)
    with _Watch(deadline) as watch:
        try:
            with _opener(watch).open(req, timeout=max(0.05, min(watch.left(), 10))) as r:
                status, chunks, n = r.status, [], 0
                while True:
                    if watch.left() <= 0:
                        raise FetchProblem("deadline")
                    b = r.read(65536)
                    if watch.fired:  # a shutdown reads as end of file: never hand back a cut-off body
                        raise FetchProblem("deadline")
                    if not b:
                        break
                    n += len(b)
                    if n > cap:
                        raise FetchProblem("too_large")
                    chunks.append(b)
                return status, b"".join(chunks)
        except urllib.error.HTTPError as e:
            try:
                e.close()
            except Exception:
                pass
            return e.code, b""
        except FetchProblem:
            raise
        except Exception:
            raise FetchProblem("deadline" if watch.fired else "unreachable")


# --------------------------------------------------------------------------- trimming to the fixed schemas

_QUOTE_TICKER = re.compile(r"[A-Z0-9]{2,20}-(\d{2}[A-Z]{3}\d{2})[A-Z0-9]{2,16}-[A-Z0-9]{1,8}")
_MONTHS = ("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC")


def game_date_codes(now=None):
    """Kalshi's date codes ("26DEC06") for today in US Eastern, and yesterday until 6 AM Eastern (a late game)."""
    now = time.time() if now is None else now
    try:
        from zoneinfo import ZoneInfo
        import datetime
        et = datetime.datetime.fromtimestamp(now, ZoneInfo("America/New_York"))
        days = [et] + ([et - datetime.timedelta(days=1)] if et.hour < 6 else [])
        return {"%02d%s%02d" % (d.year % 100, _MONTHS[d.month - 1], d.day) for d in days}
    except Exception:  # no tz database: UTC less five hours is close enough for a date code
        t = time.gmtime(now - 5 * 3600)
        return {"%02d%s%02d" % (t.tm_year % 100, _MONTHS[t.tm_mon - 1], t.tm_mday)}


def quote_rows(markets, codes, cap):
    """1.23: today's game-winner prices as rows the hub's fixed schema already takes: count 0, side "", status "quote",
    last_price the yes price in cents, title Kalshi's short yes title ("Denver"). Never a position."""
    rows = []
    for m in (markets.get("markets") or [])[:400]:
        if len(rows) >= cap:
            break
        if not isinstance(m, dict) or not isinstance(m.get("ticker"), str):
            continue
        t = _QUOTE_TICKER.fullmatch(m["ticker"])
        if not t or t.group(1) not in codes:
            continue
        price = _cents(m, "last_price")
        if price is None:
            price = _cents(m, "yes_bid")
        if price is None or not 0 <= price <= 100:
            continue
        rows.append({"ticker": clean(m["ticker"], 64), "title": clean(m.get("yes_sub_title"), 120), "side": "", "count": 0,
                     "avg_price": None, "last_price": price, "status": "quote", "result": ""})
    return rows


def bets_rows(positions, settlements, markets, quotes=()):
    """{ticker, title, side, count, avg_price, last_price, status, result}, at most 100 rows. Cents. Open positions
    first, then settled ones (Kalshi's newest first, at most 20), then (1.23) today's win prices ([quotes], status
    "quote") in whatever room is left. Prices never push a settlement out (review A 1)."""
    info = {}
    for m in (markets.get("markets") or [])[:200]:
        if isinstance(m, dict) and isinstance(m.get("ticker"), str):
            info[m["ticker"]] = m
    rows = []
    for p in (positions.get("market_positions") or [])[:1000]:
        if not isinstance(p, dict) or not isinstance(p.get("ticker"), str):
            continue
        n = _count(p, "position")
        if not n:
            continue
        m = info.get(p["ticker"], {})
        cost = _cents(p, "market_exposure")  # cost basis of the contracts still held; total_traded counts exits too
        if cost is None:
            cost = _cents(p, "total_traded")
        rows.append({"ticker": clean(p["ticker"], 64), "title": clean(m.get("title"), 120), "side": "yes" if n > 0 else "no",
                     "count": abs(int(n)), "avg_price": int(round(cost / abs(n))) if cost is not None else None,
                     "last_price": _cents(m, "last_price"), "status": clean(m.get("status"), 20), "result": clean(m.get("result"), 10)})
    settled = 0
    for s in (settlements.get("settlements") or [])[:1000]:
        if len(rows) >= BETS_ROWS or settled >= SETTLED_ROWS:
            break
        if not isinstance(s, dict) or not isinstance(s.get("ticker"), str):
            continue
        yes, no = _count(s, "yes_count") or 0, _count(s, "no_count") or 0
        cost = _cents(s, "yes_total_cost") if yes else _cents(s, "no_total_cost")
        cnt = int(yes or no)
        rows.append({"ticker": clean(s["ticker"], 64), "title": "", "side": "yes" if yes else "no", "count": cnt,
                     "avg_price": int(round(cost / cnt)) if cost is not None and cnt else None,
                     "last_price": None, "status": "settled", "result": clean(s.get("market_result"), 10)})
        settled += 1
    rows.extend(list(quotes)[:max(0, BETS_ROWS - len(rows))])
    return rows[:BETS_ROWS]


def injury(entry, player):
    """1.23: ESPN's injury status ("OUT", "QUESTIONABLE", ...) or None. It rides in the row's `game_id` field, which no
    TV read before 1.23 and the running hub already accepts as a string (docs/hub-protocol.md)."""
    for v in (player.get("injuryStatus"), entry.get("injuryStatus")):
        if isinstance(v, str) and v.upper() in INJURY:
            return v.upper()
    return None


def opp_rows(obj, opp_id):
    """1.23: the opponent's starters (never the bench), so a scoring play by their side can be named on the TV. Marked
    by slot "opp:<slot>". 1.26: their pro team is sent too, so the TV can name who in the game on screen plays for the
    opponent (every TV on this hub is 1.23 or newer, and those skip "opp:" rows when they look for your players)."""
    try:
        rows = fantasy_rows(obj, opp_id)
    except FetchProblem:
        return []
    out = []
    for r in rows:
        if r["slot"] in ("Bench", "IR"):
            continue
        out.append(dict(r, slot=clean("opp:" + r["slot"], 10), game_id=None))
        if len(out) >= OPP_ROWS:
            break
    return out


def fantasy_rows(obj, team_id):
    """{player, pro_team, position, slot, projected, actual, game_id} for the configured team only, at most 30 rows.
    Since 1.23 game_id carries the player's injury status (see injury())."""
    week = obj.get("scoringPeriodId") if isinstance(obj.get("scoringPeriodId"), int) else None
    team = next((t for t in (obj.get("teams") or [])[:40] if isinstance(t, dict) and t.get("id") == team_id), None)
    if team is None:
        raise FetchProblem("team_not_found")
    rows = []
    for e in ((team.get("roster") or {}).get("entries") or [])[:60]:
        if not isinstance(e, dict):
            continue
        pl = (e.get("playerPoolEntry") or {}).get("player") if isinstance(e.get("playerPoolEntry"), dict) else None
        if not isinstance(pl, dict):
            continue
        actual = projected = None
        for s in (pl.get("stats") or [])[:200]:
            if not isinstance(s, dict) or (week is not None and s.get("scoringPeriodId") != week):
                continue
            v = _num(s.get("appliedTotal"))
            if s.get("statSourceId") == 0:
                actual = round(v, 2) if v is not None else None
            elif s.get("statSourceId") == 1:
                projected = round(v, 1) if v is not None else None
        rows.append({"player": clean(pl.get("fullName"), 40), "pro_team": NFL_TEAMS.get(pl.get("proTeamId"), ""),
                     "position": POSITIONS.get(pl.get("defaultPositionId"), ""), "slot": SLOTS.get(e.get("lineupSlotId"), "Starter"),
                     "projected": projected, "actual": actual, "game_id": injury(e, pl)})
        if len(rows) >= FANTASY_ROWS:
            break
    return rows


def _pts(side, live, final, nd):
    v = _num(side.get(live))
    if v is None:
        v = _num(side.get(final))
    return round(v, nd) if v is not None else None


def matchup_row(obj, team_id, period):
    m = matchup_and_opp(obj, team_id, period)
    return m[0] if m else None


def _win(side):
    """1.24: ESPN's own chance to win for this side (winProbability, 0 to 1), as a whole percent 0 to 100, or None."""
    v = side.get("winProbability") if isinstance(side, dict) else None
    if isinstance(v, bool) or not isinstance(v, (int, float)) or not (0 <= v <= 1):
        return None
    return int(round(v * 100))


def matchup_and_opp(obj, team_id, period):
    """{period, score, projected, opp_name, opp_score, opp_projected, win_prob} for the configured team's matchup in [period], or
    None (a bye, or no matchup that week). Live totals when ESPN has them, else the final ones."""
    names = {}
    lst = lambda k: obj.get(k) if isinstance(obj.get(k), list) else []
    for t in lst("teams")[:40]:
        if isinstance(t, dict) and isinstance(t.get("id"), int):
            nm = t.get("name") if isinstance(t.get("name"), str) else " ".join(str(t.get(k) or "") for k in ("location", "nickname")).strip()
            names[t["id"]] = clean(nm, 40)
    for m in lst("schedule")[:300]:
        if not isinstance(m, dict) or m.get("matchupPeriodId") != period:
            continue
        home, away = (m.get("home") if isinstance(m.get("home"), dict) else {}), (m.get("away") if isinstance(m.get("away"), dict) else {})
        if home.get("teamId") == team_id:
            me, opp = home, away
        elif away.get("teamId") == team_id:
            me, opp = away, home
        else:
            continue
        opp_id = opp.get("teamId") if isinstance(opp.get("teamId"), int) and 0 < opp.get("teamId") < 1000 else None
        return ({"period": period, "score": _pts(me, "totalPointsLive", "totalPoints", 2),
                 "projected": _pts(me, "totalProjectedPointsLive", "totalProjectedPoints", 1),
                 "opp_name": names.get(opp.get("teamId"), "") if opp else "", "opp_score": _pts(opp, "totalPointsLive", "totalPoints", 2),
                 "opp_projected": _pts(opp, "totalProjectedPointsLive", "totalProjectedPoints", 1),
                 "win_prob": _win(me)}, opp_id)
    return None


# --------------------------------------------------------------------------- the fetcher

def _log(msg):
    print(msg, flush=True)  # host and status codes only, never bodies, headers, URLs with ids, or error text


class Feeds:
    def __init__(self, config_dir=None, state_dir=None, fetch=https_get, clock=time.time):
        self.config_dir = config_dir or CONFIG_DIR
        self.state_dir = state_dir or STATE_DIR
        self.out = os.path.join(self.state_dir, "out")
        self.want = os.path.join(self.state_dir, "want", "feeds.want")
        self.fetch, self.clock = fetch, clock
        self.fails = {"bets": 0, "fantasy": 0}
        self.until = {"bets": 0.0, "fantasy": 0.0}

    def wanted(self):
        """The only thing read from the hub's side: the mtime of the want file."""
        try:
            return self.clock() - os.stat(self.want).st_mtime < WANT_FOR
        except OSError:
            return False

    def write(self, name, snap):
        """Rename into place, 640, only when the content changed (else just the mtime, so the hub can tell it's fresh)."""
        os.makedirs(self.out, mode=0o750, exist_ok=True)
        path = os.path.join(self.out, name + ".json")
        data = json.dumps(snap, separators=(",", ":"), sort_keys=True).encode()
        if len(data) > SNAPSHOT_CAP:
            snap = {"rows": [], "error": "too_large"}
            data = json.dumps(snap, separators=(",", ":"), sort_keys=True).encode()
        try:
            with open(path, "rb") as f:
                if f.read(SNAPSHOT_CAP + 1) == data:
                    os.utime(path)
                    return False
        except OSError:
            pass
        tmp = path + ".tmp"
        fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC | getattr(os, "O_NOFOLLOW", 0), 0o640)
        with os.fdopen(fd, "wb") as f:
            f.write(data)
        os.chmod(tmp, 0o640)
        os.replace(tmp, path)
        return True

    def failed(self, name, code):
        self.fails[name] += 1
        self.until[name] = self.clock() + min(BACKOFF_MAX, 15 * 2 ** min(self.fails[name] - 1, 8))
        _log("%s: %s (retry in %ds)" % (name, code, int(self.until[name] - self.clock())))

    def bets_once(self):
        try:
            creds = load_kalshi(os.path.join(self.config_dir, "kalshi"))
        except KeyProblem as e:
            if str(e) == "key_not_found":
                return None  # not set up
            self.failed("bets", str(e))
            return self.write("bets", {"rows": [], "error": "auth"})
        out = {}
        try:
            for name, q in (("positions", "?limit=100&count_filter=position"), ("settlements", "?limit=100")):
                path = KALSHI_API + "/portfolio/" + name
                st, body = self.fetch("https://" + KALSHI_HOST + path + q, kalshi_headers(creds, "GET", path))
                if st in (401, 403):
                    raise FetchProblem("auth")
                if st != 200:
                    raise FetchProblem("status_%d" % st)
                out[name] = _json(body)
            tickers = sorted({p["ticker"] for p in (out["positions"].get("market_positions") or [])[:100]
                              if isinstance(p, dict) and isinstance(p.get("ticker"), str) and re.fullmatch(r"[A-Z0-9._-]{1,64}", p["ticker"])})[:20]
            markets = {}
            if tickers:
                st, body = self.fetch("https://%s%s/markets?tickers=%s" % (KALSHI_HOST, KALSHI_API, ",".join(tickers)), {})
                markets = _json(body) if st == 200 else {}
            rows = bets_rows(out["positions"], out["settlements"], markets, self.quotes())
        except FetchProblem as e:
            self.failed("bets", str(e))
            return self.write("bets", {"rows": [], "error": "auth"}) if str(e) == "auth" else None  # else keep the last good snapshot
        finally:
            creds = None
        self.fails["bets"] = 0
        return self.write("bets", {"rows": rows, "error": None})

    def quotes(self):
        """1.23: today's game-winner prices from Kalshi's public market list, one call per series (no key or cookie
        sent). A failure here only leaves the prices out; it never touches the positions."""
        codes, rows = game_date_codes(self.clock()), []
        for series in QUOTE_SERIES:
            try:
                st, body = self.fetch("https://%s%s/markets?series_ticker=%s&status=open&limit=200" % (KALSHI_HOST, KALSHI_API, series), {})
                if st != 200:
                    raise FetchProblem("status_%d" % st)
                rows += quote_rows(_json(body), codes, BETS_ROWS - len(rows))
            except FetchProblem as e:
                _log("quotes: %s %s" % (series, e))
        return rows

    def fantasy_once(self):
        try:
            cfg = valid_fantasy(json.loads(_read_small(os.path.join(self.config_dir, "espn.json"))))
        except KeyProblem as e:
            if str(e) == "key_not_found":
                return None
            cfg = None
        except ValueError:
            cfg = None
        if cfg is None:
            self.failed("fantasy", "settings")
            return self.write("fantasy", {"rows": [], "error": "auth"})
        # forTeamId: only the configured team's roster (about 400 KB). The whole league's mRoster is over 4 MB, past the
        # 1 MB cap (measured live 2026-11-29); mTeam added nothing the snapshot keeps.
        url = "https://%s/apis/v3/games/ffl/seasons/%d/segments/0/leagues/%d?forTeamId=%d&view=mRoster" % (
            FANTASY_HOST, cfg["season"], cfg["league_id"], cfg["team_id"])
        cookie = {"Cookie": "espn_s2=%s; SWID=%s" % (cfg["espn_s2"], cfg["swid"])}
        try:
            st, body = self.fetch(url, cookie)
            if st in (401, 403):
                raise FetchProblem("auth")
            if st != 200:
                raise FetchProblem("status_%d" % st)
            obj = _json(body)
            rows = fantasy_rows(obj, cfg["team_id"])
        except FetchProblem as e:
            cookie = cfg = None
            self.failed("fantasy", str(e))
            if str(e) in ("auth", "team_not_found"):
                self.write("matchup", {"matchup": None, "error": "auth"})
                return self.write("fantasy", {"rows": [], "error": "auth"})
            return None
        self.fails["fantasy"] = 0
        try:
            opp_id = self.matchup_once(cfg, cookie, obj)
            if opp_id is not None and opp_id != cfg["team_id"]:
                rows = rows + self.opponent_once(cfg, cookie, opp_id)
        except Exception:  # review A 9: our own roster is always written, whatever the extra calls do
            _log("matchup: error")
        finally:
            cookie = cfg = None
        return self.write("fantasy", {"rows": rows, "error": None})

    def opponent_once(self, cfg, cookie, opp_id):
        """1.23: this week's opponent's starters (their roster, the same call as ours with their team id, which comes from
        ESPN's own schedule answer). A failure only leaves them out."""
        url = "https://%s/apis/v3/games/ffl/seasons/%d/segments/0/leagues/%d?forTeamId=%d&view=mRoster" % (
            FANTASY_HOST, cfg["season"], cfg["league_id"], opp_id)
        try:
            st, body = self.fetch(url, cookie)
            if st != 200:
                raise FetchProblem("status_%d" % st)
            return opp_rows(_json(body), opp_id)
        except FetchProblem as e:
            _log("opponent: %s" % e)
            return []

    def matchup_once(self, cfg, cookie, roster):
        """The team's matchup score in its own file (matchup.json), so a hub that predates it still accepts
        fantasy.json. One call: this scoring period's scores plus team names, the schedule cut by ESPN to the current
        matchup period (about 300 KB). The period numbers come from ESPN's own roster answer, never from a TV.
        Returns the opponent's team id (1.23), or None."""
        week = roster.get("scoringPeriodId")
        period = (roster.get("status") or {}).get("currentMatchupPeriod") if isinstance(roster.get("status"), dict) else None
        if not (isinstance(week, int) and 0 < week < 100):
            return None
        if not (isinstance(period, int) and 0 < period < 100):
            period = week
        url = "https://%s/apis/v3/games/ffl/seasons/%d/segments/0/leagues/%d?scoringPeriodId=%d&view=mMatchupScore&view=mTeam" % (
            FANTASY_HOST, cfg["season"], cfg["league_id"], week)
        hdr = dict(cookie, **{"x-fantasy-filter": json.dumps({"schedule": {"filterMatchupPeriodIds": {"value": [period]}}}, separators=(",", ":"))})
        try:
            st, body = self.fetch(url, hdr)
            if st in (401, 403):
                raise FetchProblem("auth")
            if st != 200:
                raise FetchProblem("status_%d" % st)
            mo = matchup_and_opp(_json(body), cfg["team_id"], period)
        except FetchProblem as e:
            _log("matchup: %s" % e)  # the roster snapshot stands; keep the last good matchup
            if str(e) == "auth":
                self.write("matchup", {"matchup": None, "error": "auth"})
            return None
        self.write("matchup", {"matchup": mo[0] if mo else None, "error": None})
        return mo[1] if mo else None

    def tick(self):
        """One pass: nothing at all unless a TV asked in the last 5 minutes."""
        if not self.wanted():
            return False
        now = self.clock()
        for name, job in (("bets", self.bets_once), ("fantasy", self.fantasy_once)):
            if now >= self.until[name]:
                try:
                    job()
                except Exception:
                    self.failed(name, "error")
                if self.until[name] <= now:
                    self.until[name] = now + PERIOD
        return True

    def run(self):
        _log("catseye-feeds running (no listening socket)")
        while True:
            self.tick()
            time.sleep(10)


# --------------------------------------------------------------------------- owner steps (run with sudo on the Pi)

def _private_copy(text, dest, owner):
    os.makedirs(os.path.dirname(dest), mode=0o700, exist_ok=True)
    if os.path.islink(dest):
        raise SystemExit("%s is a symlink; refusing." % dest)
    tmp = dest + ".%s.tmp" % secrets.token_hex(4)
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0), 0o600)
    with os.fdopen(fd, "w") as f:
        f.write(text)
    if owner:
        os.chown(tmp, owner[0], owner[1])
    os.replace(tmp, dest)


def _owner(name):
    try:
        u = pwd.getpwnam(name)
        return u.pw_uid, u.pw_gid
    except KeyError:
        return None


def install_kalshi(source, config_dir=None, owner_name="catseye-feeds"):
    """Copies the key id and the private key into <config>/kalshi (700, files 600). Prints nothing secret."""
    config_dir = config_dir or CONFIG_DIR
    creds = load_kalshi(source)  # validates; KeyProblem has a code only
    owner = _owner(owner_name)
    d = os.path.join(config_dir, "kalshi")
    _private_copy(json.dumps({"key_id": creds["key_id"], "private_key_file": "kalshi.pem"}), os.path.join(d, "kalshi.json"), owner)
    _private_copy(creds["pem"], os.path.join(d, "kalshi.pem"), owner)
    for p in (config_dir, d):
        os.chmod(p, 0o700)
        if owner:
            os.chown(p, owner[0], owner[1])
    return creds["key"]["type"]


def read_fantasy_file(path):
    """espn_s2 and SWID (and optionally league, team, season) from JSON or KEY=VALUE text. Never echoes a value."""
    path = os.path.expanduser(path)
    try:
        if os.stat(path).st_size > 64 * 1024:
            raise ValueError("too big")
        with open(path) as f:
            text = f.read()
    except (OSError, ValueError):
        raise KeyProblem("file_unreadable")
    vals = {}
    try:
        obj = json.loads(text)
        if isinstance(obj, dict):
            vals = {str(k).lower(): v for k, v in obj.items()}
            if isinstance(obj.get("cookies"), dict):
                vals.update({str(k).lower(): v for k, v in obj["cookies"].items()})
    except ValueError:
        for line in text.splitlines():
            line = line.strip()
            if "=" in line and not line.startswith("#"):
                k, v = line.split("=", 1)
                k = k.strip().lower()
                vals[k[7:] if k.startswith("export ") else k] = v.strip().strip('"').strip("'")
    pick = lambda *names: next((vals[n] for n in names if vals.get(n) not in (None, "")), None)
    s2, swid = pick("espn_s2", "s2"), pick("swid")
    if not isinstance(s2, str) or not isinstance(swid, str):
        raise KeyProblem("cookies_missing")
    swid = swid if swid.startswith("{") else "{" + swid + "}"

    def num(*names):
        v = pick(*names)
        return int(v) if isinstance(v, (int, str)) and str(v).isdigit() else None
    return {"espn_s2": s2, "swid": swid, "league_id": num("league_id", "leagueid", "league"),
            "team_id": num("team_id", "teamid", "team"), "season": num("season", "year")}


def install_fantasy(source, league=None, team=None, season=None, config_dir=None, owner_name="catseye-feeds"):
    config_dir = config_dir or CONFIG_DIR
    v = read_fantasy_file(source)
    for k, flag in (("league_id", league), ("team_id", team), ("season", season)):
        if flag is not None:
            v[k] = flag
    if v["season"] is None:
        t = time.localtime()
        v["season"] = t.tm_year if t.tm_mon >= 3 else t.tm_year - 1
    v = valid_fantasy(v)
    if v is None:
        raise KeyProblem("settings_invalid")
    owner = _owner(owner_name)
    _private_copy(json.dumps(v), os.path.join(config_dir, "espn.json"), owner)
    os.chmod(config_dir, 0o700)
    if owner:
        os.chown(config_dir, owner[0], owner[1])
    return v["league_id"], v["team_id"], v["season"]


HINTS = {
    "key_not_found": "No key there. Give the folder (kalshi.json or key_id, plus one .pem) or the .pem itself.",
    "key_unreadable": "Can't read that path. Run this with sudo on the Pi.",
    "key_too_open": "The key file can be read by other users. chmod 600 it first.",
    "crypto_missing": "The fetcher needs Python's cryptography package: sudo apt install python3-cryptography",
    "key_bad_format": "That isn't an unencrypted Ed25519 or RSA private key in PEM form.",
    "key_encrypted": "That key has a passphrase. The fetcher needs an unencrypted key file (mode 600).",
    "key_ambiguous": "That folder holds more than one .pem or .key file. Point at the one to use.",
    "key_id_missing": "No Kalshi key id found (kalshi.json with key_id, or a key_id file next to the key).",
    "file_unreadable": "Can't read that file. Run this with sudo on the Pi.",
    "cookies_missing": "No espn_s2 and SWID found in that file.",
    "settings_invalid": "Those settings didn't check out: espn_s2, SWID ({...}), --league, --team and --season.",
}


def status_lines(state_dir=None, config_dir=None, clock=time.time):
    state_dir, config_dir = state_dir or STATE_DIR, config_dir or CONFIG_DIR
    out = []
    for name, cfg in (("Bets (Kalshi)", os.path.join(config_dir, "kalshi")), ("Fantasy (ESPN)", os.path.join(config_dir, "espn.json"))):
        snap = os.path.join(state_dir, "out", ("bets" if "Bets" in name else "fantasy") + ".json")
        try:
            st = os.stat(snap)
            with open(snap) as f:
                d = json.loads(f.read(SNAPSHOT_CAP + 1))
            what = "%d rows, checked %ds ago%s" % (len(d.get("rows") or []), clock() - st.st_mtime, ", error " + d["error"] if d.get("error") else "")
        except (OSError, ValueError):
            what = "no snapshot yet"
        out.append("%s: %s; %s" % (name, "set up" if os.path.exists(cfg) else "not set up", what))
    return out


def main(argv=None):
    os.umask(0o027)
    ap = argparse.ArgumentParser(description="Cats Eye Bets and Fantasy fetcher (no listening socket)")
    ap.add_argument("command", choices=["run", "once", "status", "install-kalshi", "install-fantasy"])
    ap.add_argument("--from", dest="source", help="install-kalshi: the key folder, kalshi.json or .pem")
    ap.add_argument("--from-file", help="install-fantasy: the ESPN cookie file (JSON or KEY=VALUE)")
    ap.add_argument("--league", type=int); ap.add_argument("--team", type=int); ap.add_argument("--season", type=int)
    a = ap.parse_args(argv)
    try:
        if a.command == "install-kalshi":
            kind = install_kalshi(a.source or "~/.config/cats-eye-kalshi")
            print("Kalshi %s key installed in %s/kalshi (600). Delete the home-folder copy when you're ready." % (kind, CONFIG_DIR))
        elif a.command == "install-fantasy":
            lg, tm, ss = install_fantasy(a.from_file or "~/.config/cats-eye-espn/espn.json", a.league, a.team, a.season)
            print("ESPN fantasy installed for league %d, team %d, season %d in %s/espn.json (600)." % (lg, tm, ss, CONFIG_DIR))
        elif a.command == "status":
            print("\n".join(status_lines()))
        elif a.command == "once":
            Feeds().tick()
        else:
            Feeds().run()
    except KeyProblem as e:
        sys.exit("catseye-feeds: " + HINTS.get(str(e), str(e)))


if __name__ == "__main__":
    main()
