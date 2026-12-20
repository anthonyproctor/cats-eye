#!/usr/bin/env python3
"""
catseye-feeds: the Game Companion's Bets and Fantasy fetcher (1.9). A separate program and user from the hub, with no
listening socket. Design and rules: docs/design/threat-1.9.md.

    sudo python3 catseye_feeds.py install-kalshi --from ~/.config/cats-eye-kalshi      # owner step, once
    sudo python3 catseye_feeds.py install-fantasy --from-file ~/.config/cats-eye-espn/espn.json --league N --team N
    ssh hub 'sudo -n python3 /opt/catseye-feeds/catseye_feeds.py install-fantasy --from-file -' < espn.json   # 1.33
    python3 catseye_feeds.py run          # the service (catseye-feeds.service)
    python3 catseye_feeds.py status       # what's set up and when it last fetched (never the data)

- Secrets live only in /etc/catseye-feeds (700, files 600, owner catseye-feeds). The hub never holds them.
- It reads nothing a TV wrote except the mtimes of /var/lib/catseye-feeds/want/{bets,fantasy}.want (the hub touches
  one when a TV asks for that feed; 1.33 split them). It fetches a feed only while its file is under 5 minutes old.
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
import email.utils
import http.client
import json
import math
import os
import pwd
import random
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

_CONTROL = re.compile(r"[\x00-\x1f\x7f-\x9f\u061c\u200b-\u200f\u202a-\u202e\u2060-\u2069\ufeff]")


def clean(s, n=60):
    """Text from upstream for a snapshot: control, zero-width and bidi characters removed (1.33), then cut."""
    return _CONTROL.sub("", str(s if s is not None else ""))[:n]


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
    """A finite number or None. 1.33: NaN and Infinity (Python's json reads them) and true/false are refused."""
    if isinstance(v, bool):
        return None
    if isinstance(v, (int, float)):
        return v if math.isfinite(v) else None
    if isinstance(v, str) and re.fullmatch(r"-?\d{1,9}(\.\d{1,6})?", v):
        return float(v)
    return None


def _int(v, lo, hi):
    """An int in [lo, hi], never a bool (True is an int in Python) or a float. 1.33."""
    return v if type(v) is int and lo <= v <= hi else None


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
    if _int(league, 1, 10 ** 12 - 1) is None or _int(team, 1, 999) is None or _int(season, 2000, 2100) is None:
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

    return urllib.request.build_opener(urllib.request.ProxyHandler({}), _NoRedirect, Http, Https)  # never an env proxy

_LEAGUE = r"/apis/v3/games/ffl/seasons/\d{4}/segments/0/leagues/\d{1,12}"
ALLOWED = (
    (KALSHI_HOST, re.compile(r"/trade-api/v2/portfolio/(positions|settlements)\?[A-Za-z0-9_=&]{0,80}")),
    (KALSHI_HOST, re.compile(r"/trade-api/v2/markets\?tickers=[A-Z0-9.,_-]{1,1400}")),
    # 1.23: the public win price for today's games (no key, no cookie; docs/design/threat-1.23.md).
    (KALSHI_HOST, re.compile(r"/trade-api/v2/markets\?series_ticker=(KXNFLGAME|KXNBAGAME|KXNHLGAME|KXNCAAFGAME)&status=open&limit=200")),
    (FANTASY_HOST, re.compile(_LEAGUE + r"\?forTeamId=\d{1,3}&view=mRoster")),
    # 1.33 (docs/design/threat-1.33.md): the Fantasy page's calls. The old mMatchupScore&mTeam call is gone; one
    # boxscore filtered to this team gives both lineups and the matchup.
    (FANTASY_HOST, re.compile(_LEAGUE + r"\?view=mStatus")),
    (FANTASY_HOST, re.compile(_LEAGUE + r"\?scoringPeriodId=\d{1,2}&view=mBoxscore&view=mMatchupScore")),
    (FANTASY_HOST, re.compile(_LEAGUE + r"\?view=mTeam")),
    (FANTASY_HOST, re.compile(_LEAGUE + r"\?view=mSettings")),
    (FANTASY_HOST, re.compile(r"/apis/v3/games/ffl/seasons/\d{4}\?view=proTeamSchedules_wl")),  # public: never a cookie
)
_PUBLIC_ESPN = re.compile(r"/apis/v3/games/ffl/seasons/\d{4}\?view=proTeamSchedules_wl")
_BOXSCORE = re.compile(_LEAGUE + r"\?scoringPeriodId=\d{1,2}&view=mBoxscore&view=mMatchupScore")
# The only x-fantasy-filter values ever sent, built from ints (box_filter, matchup_filter).
_FILTERS = (re.compile(r'\{"schedule":\{"filterMatchupPeriodIds":\{"value":\[\d{1,2}\]\},"filterTeamIds":\{"value":\[\d{1,3}\]\}\}\}'),
            # 1.40: the whole league's matchups for one period (every lineup, about 360 KB for 12 teams), one call.
            re.compile(r'\{"schedule":\{"filterMatchupPeriodIds":\{"value":\[\d{1,2}\]\}\}\}'))
_COOKIE = re.compile(r"espn_s2=[A-Za-z0-9%+/=_.-]{20,2048}; SWID=\{[0-9A-Fa-f-]{36}\}")


def allowed(url):
    u = urllib.parse.urlsplit(url)
    if u.scheme != "https" or u.username or u.password or u.port not in (None, 443) or u.fragment:
        return False
    target = u.path + ("?" + u.query if u.query else "")
    return any(u.hostname == host and rx.fullmatch(target) for host, rx in ALLOWED)


def headers_ok(url, headers):
    """1.33: the headers a call may carry. A Cookie goes only to ESPN's league paths, never to the public schedule or
    to Kalshi; x-fantasy-filter only in its pinned, integers-only forms; the boxscore never goes out without its
    filter (it would fall back to the whole league's answer)."""
    u = urllib.parse.urlsplit(url)
    target = u.path + ("?" + u.query if u.query else "")
    low = {str(k).lower(): v for k, v in headers.items()}
    if "cookie" in low:
        if u.hostname != FANTASY_HOST or _PUBLIC_ESPN.fullmatch(target) or not _COOKIE.fullmatch(str(low["cookie"])):
            return False
    if "x-fantasy-filter" in low:
        if u.hostname != FANTASY_HOST or not any(rx.fullmatch(str(low["x-fantasy-filter"])) for rx in _FILTERS):
            return False
    if u.hostname == FANTASY_HOST and _BOXSCORE.fullmatch(target) and "x-fantasy-filter" not in low:
        return False
    return True


def box_filter(period, team):
    """The boxscore call's filter: one matchup period, one team (about 62 KB, not 338 KB). Integers only."""
    if _int(period, 1, 99) is None or _int(team, 1, 999) is None:
        raise FetchProblem("bad_filter")
    return '{"schedule":{"filterMatchupPeriodIds":{"value":[%d]},"filterTeamIds":{"value":[%d]}}}' % (period, team)


def league_filter(period):
    """1.40: the boxscore filter for every matchup in one period (Around the league). Integers only."""
    if _int(period, 1, 99) is None:
        raise FetchProblem("bad_filter")
    return '{"schedule":{"filterMatchupPeriodIds":{"value":[%d]}}}' % period


class Body(bytes):
    """An answer body; [retry_after] is the server's Retry-After in seconds (clamped), or None."""
    retry_after = None


RETRY_AFTER_MAX = 1800


def retry_after(value, now=None):
    """Retry-After as seconds (an integer or an HTTP date), clamped to 0..30 minutes; anything else is None."""
    if not isinstance(value, str):
        return None
    value = value.strip()
    if re.fullmatch(r"\d{1,9}", value):
        return min(int(value), RETRY_AFTER_MAX)
    try:
        when = email.utils.parsedate_to_datetime(value)
        if when is None or when.tzinfo is None:
            return None
        secs = when.timestamp() - (time.time() if now is None else now)
    except (TypeError, ValueError, OverflowError, IndexError):
        return None
    return int(max(0, min(secs, RETRY_AFTER_MAX)))


def https_get(url, headers, cap=BODY_CAP, deadline=DEADLINE):
    """The only network call in this program. Returns (status, bytes). Raises FetchProblem with a code only."""
    if not allowed(url) or not headers_ok(url, headers):
        raise FetchProblem("not_allowed")
    return _get(url, headers, cap, deadline)


def _get(url, headers, cap, deadline):
    """The fetch itself, for an already-allowed URL. [deadline] seconds covers connect, TLS, headers and body."""
    req = urllib.request.Request(url, method="GET")
    req.add_header("Accept", "application/json")
    req.add_header("User-Agent", "CatsEyeFeeds/1.33")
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
            body = Body(b"")
            if e.code in (429, 503):
                try:
                    body.retry_after = retry_after(e.headers.get("Retry-After"))
                except Exception:
                    body.retry_after = None
            try:
                e.close()
            except Exception:
                pass
            return e.code, body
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


# --------------------------------------------------------------------------- 1.33: league.json for the Fantasy page

LEAGUE_V = 1
LINEUP_MAX = 20     # a side: 9 starters, bench and IR fit with room
STANDINGS_MAX = 20
GAMES_MAX = 40
SLOT_ORDER = (0, 2, 4, 6, 23, 16, 17, 20, 21)  # QB, RB, WR, TE, FLEX, D/ST, K, then Bench and IR (ESPN's order)
DST_IDS = (-16999, -16000)                     # D/ST players: -16000 minus the pro team id
LEAGUE_KEYS = ("v", "as_of", "error", "season", "week", "matchup_period", "final_week", "regular_weeks", "week_kind",
               "round", "next_round", "me", "opp", "lineup", "opp_lineup", "standings", "games")


def _points(v, nd, lo=-50, hi=300):
    v = _num(v)
    return round(v, nd) if v is not None and lo <= v <= hi else None


def _side_points(side, live, final, nd):
    v = _points(side.get(live), nd, -100, 500)
    return v if v is not None else _points(side.get(final), nd, -100, 500)


def _season_ms(season):
    """Kickoffs must fall inside the season: Aug 1 of [season] to Mar 1 of the next year, in ms."""
    import calendar
    return calendar.timegm((season, 8, 1, 0, 0, 0)) * 1000, calendar.timegm((season + 1, 3, 1, 0, 0, 0)) * 1000


def parse_status(obj):
    """mStatus: {week, mp, final, active}, or None if it doesn't check out."""
    st = obj.get("status") if isinstance(obj.get("status"), dict) else {}
    week = _int(obj.get("scoringPeriodId"), 1, 30)
    mp = _int(st.get("currentMatchupPeriod"), 1, 30)
    if week is None:
        return None
    active = st.get("isActive")
    return {"week": week, "mp": mp if mp is not None else week, "final": _int(st.get("finalScoringPeriod"), 1, 30),
            "active": active if isinstance(active, bool) else True}


def parse_settings(obj):
    """mSettings: {regular: matchup periods in the regular season, playoffs: playoff team count}."""
    s = obj.get("settings") if isinstance(obj.get("settings"), dict) else {}
    sch = s.get("scheduleSettings") if isinstance(s.get("scheduleSettings"), dict) else {}
    return {"regular": _int(sch.get("matchupPeriodCount"), 1, 30), "playoffs": _int(sch.get("playoffTeamCount"), 2, 16)}


def parse_pro_games(obj, week, season):
    """proTeamSchedules_wl: {"DEN": {pro_team, event_id, kickoff, at_home, opp, final}} for [week]. Public data."""
    s = obj.get("settings") if isinstance(obj.get("settings"), dict) else {}
    teams = s.get("proTeams") if isinstance(s.get("proTeams"), list) else []
    lo, hi = _season_ms(season)
    out = {}
    for t in teams[:40]:
        if not isinstance(t, dict):
            continue
        tid = _int(t.get("id"), 1, 40)
        abbr = NFL_TEAMS.get(tid)
        by = t.get("proGamesByScoringPeriod") if isinstance(t.get("proGamesByScoringPeriod"), dict) else {}
        games = by.get(str(week)) if isinstance(by.get(str(week)), list) else []
        g = games[0] if games and isinstance(games[0], dict) else None
        if abbr is None or g is None:
            continue
        eid, kick = _int(g.get("id"), 1, 10 ** 15 - 1), _int(g.get("date"), lo, hi)
        home, away = _int(g.get("homeProTeamId"), 1, 40), _int(g.get("awayProTeamId"), 1, 40)
        if eid is None or kick is None or tid not in (home, away):
            continue
        out[abbr] = {"pro_team": abbr, "event_id": str(eid), "kickoff": kick, "at_home": home == tid,
                     "opp": NFL_TEAMS.get(away if home == tid else home, ""), "final": g.get("statsOfficial") is True}
    return out


def _team_name(t):
    nm = t.get("name") if isinstance(t.get("name"), str) else " ".join(
        str(t.get(k)) for k in ("location", "nickname") if isinstance(t.get(k), str)).strip()
    return clean(nm, 40)


def parse_teams(obj, week=None, sched=None):
    """mTeam (or the boxscore's teams): standings rows sorted by seed, plus {id: eliminated}. Never members, owners,
    logos or anything else on a team."""
    sched = sched or {}
    regular, pcount = sched.get("regular"), sched.get("playoffs")
    byes = ((1 << (pcount - 1).bit_length()) - pcount) if pcount else 0
    rows, out_of_it = [], {}
    for t in (obj.get("teams") if isinstance(obj.get("teams"), list) else [])[:40]:
        if not isinstance(t, dict) or _int(t.get("id"), 1, 999) is None:
            continue
        rec = t.get("record") if isinstance(t.get("record"), dict) else {}
        o = rec.get("overall") if isinstance(rec.get("overall"), dict) else {}
        seed = _int(t.get("playoffSeed"), 1, 20)
        kind, length = o.get("streakType"), _int(o.get("streakLength"), 1, 30)
        streak = ({"WIN": "W", "LOSS": "L", "TIE": "T"}.get(kind, "") + str(length)) if length and kind in ("WIN", "LOSS", "TIE") else ""
        clinch = ""
        if regular and week and week > regular and seed and pcount:  # seeds are final once the regular season is over
            clinch = "z" if seed <= byes else "x" if seed <= pcount else ""
        rows.append({"id": t["id"], "name": _team_name(t), "abbrev": clean(t.get("abbrev"), 6),
                     "wins": _int(o.get("wins"), 0, 30), "losses": _int(o.get("losses"), 0, 30), "ties": _int(o.get("ties"), 0, 30),
                     "pf": _points(o.get("pointsFor"), 2, 0, 20000), "pa": _points(o.get("pointsAgainst"), 2, 0, 20000),
                     "seed": seed, "streak": streak, "clinch": clinch})
        out_of_it[t["id"]] = t.get("eliminated") is True
    rows.sort(key=lambda r: (r["seed"] or 99, r["id"]))
    return rows[:STANDINGS_MAX], out_of_it


def lineup_row(e, week, injuries=None):
    """One lineup slot: {slot, player_id, name, position, pro_team, actual, projected, injury, event_id}, or None."""
    if not isinstance(e, dict) or not isinstance(e.get("playerPoolEntry"), dict):
        return None
    pl = e["playerPoolEntry"].get("player")
    if not isinstance(pl, dict):
        return None
    pid = _int(e.get("playerId"), -(10 ** 12 - 1), 10 ** 12 - 1)
    if pid is None:
        pid = _int(pl.get("id"), -(10 ** 12 - 1), 10 ** 12 - 1)
    if pid is None or pid == 0 or (pid < 0 and not DST_IDS[0] <= pid <= DST_IDS[1]):
        return None
    actual = projected = None
    for st in (pl.get("stats") if isinstance(pl.get("stats"), list) else [])[:200]:
        if not isinstance(st, dict) or _int(st.get("scoringPeriodId"), 1, 30) != week:
            continue
        if st.get("statSourceId") == 0 and type(st.get("statSourceId")) is int:
            actual = _points(st.get("appliedTotal"), 2)
        elif st.get("statSourceId") == 1 and type(st.get("statSourceId")) is int:
            projected = _points(st.get("appliedTotal"), 1)
    inj = injury(e, pl) or (injuries or {}).get(pid)
    slot_id = _int(e.get("lineupSlotId"), 0, 99)
    return {"slot": SLOTS.get(slot_id, "Starter"), "player_id": pid, "name": clean(pl.get("fullName"), 40),
            "position": POSITIONS.get(_int(pl.get("defaultPositionId"), 0, 99), ""),
            "pro_team": NFL_TEAMS.get(_int(pl.get("proTeamId"), 0, 99), ""), "actual": actual, "projected": projected,
            "injury": inj, "event_id": None, "_order": SLOT_ORDER.index(slot_id) if slot_id in SLOT_ORDER else 6.5}


def lineup(entries, week, injuries=None):
    rows = [r for r in (lineup_row(e, week, injuries) for e in (entries if isinstance(entries, list) else [])[:60]) if r]
    rows.sort(key=lambda r: r["_order"])  # stable: ESPN's order within a slot
    for r in rows:
        del r["_order"]
    return rows[:LINEUP_MAX]


def _side_entries(side):
    for k in ("rosterForCurrentScoringPeriod", "rosterForMatchupPeriod"):
        r = side.get(k)
        if isinstance(r, dict) and isinstance(r.get("entries"), list) and r["entries"]:
            return r["entries"]
    return []


def my_matchup(box, team_id, mp):
    """(my side, the opponent's side or None, playoff tier) from the boxscore, or None (no matchup this period)."""
    for m in (box.get("schedule") if isinstance(box.get("schedule"), list) else [])[:20]:
        if not isinstance(m, dict) or _int(m.get("matchupPeriodId"), 1, 30) != mp:
            continue
        home = m.get("home") if isinstance(m.get("home"), dict) else None
        away = m.get("away") if isinstance(m.get("away"), dict) else None
        tier = m.get("playoffTierType") if isinstance(m.get("playoffTierType"), str) else "NONE"
        if home and home.get("teamId") == team_id and type(home.get("teamId")) is int:
            return home, away, tier
        if away and away.get("teamId") == team_id and type(away.get("teamId")) is int:
            return away, home, tier
    return None


def round_label(mp, regular, pcount, tier="NONE"):
    """"Week 14", or for the playoffs "Quarterfinal", "Semifinal", "Final" ("Consolation" off the winners' bracket)."""
    if not regular or mp <= regular:
        return "Week %d" % mp
    if tier not in ("WINNERS_BRACKET", "NONE"):
        return "Consolation"
    if not pcount:
        return "Playoffs"
    left = (pcount - 1).bit_length() - (mp - regular)
    return {0: "Final", 1: "Semifinal", 2: "Quarterfinal"}.get(left, "Playoffs")


def empty_league(error, as_of=None):
    """The schema-valid shape for a league with no data: every field null but these three."""
    return dict({k: None for k in LEAGUE_KEYS}, v=LEAGUE_V, as_of=as_of, error=error)


def league_snapshot(team_id, season, status, sched, box, standings, out_of_it, games, injuries, roster_lineup, now_ms):
    """Everything the Fantasy page shows, trimmed to a fixed schema (docs/hub-protocol.md, league)."""
    sched = sched or {}
    week, mp, final = status["week"], status["mp"], status["final"]
    regular, pcount = sched.get("regular"), sched.get("playoffs")
    box = box if isinstance(box, dict) else {}
    names = {}
    for r in parse_teams(box)[0] + list(standings or []):
        names[r["id"]] = r
    seeds = {r["id"]: r["seed"] for r in standings or []}
    found = my_matchup(box, team_id, mp) if box else None
    me_side, opp_side, tier = found if found else (None, None, "NONE")
    opp_id = _int(opp_side.get("teamId"), 1, 999) if opp_side else None

    def team(tid, side):
        n = names.get(tid) or {}
        side = side or {}
        return {"id": tid, "name": n.get("name", ""), "abbrev": n.get("abbrev", ""), "wins": n.get("wins"),
                "losses": n.get("losses"), "ties": n.get("ties"), "seed": seeds.get(tid),
                "score": _side_points(side, "totalPointsLive", "totalPoints", 2) if side else None,
                "projected": _side_points(side, "totalProjectedPointsLive", "totalProjectedPoints", 1) if side else None,
                "win_prob": _win(side) if side else None}

    playoffs = bool(regular and mp > regular)
    if not status["active"] or (final and week > final):
        kind = "off"
    elif opp_id is not None:
        kind = "playoff" if playoffs else "regular"
    elif playoffs and not (out_of_it or {}).get(team_id):
        kind = "bye"
    else:
        kind = "none"
    mine = lineup(_side_entries(me_side), week, injuries) if me_side else []
    if not mine:  # a bye (no matchup, or ESPN's home-only entry): his lineup from the 15-minute roster
        mine = [dict(r) for r in (roster_lineup or [])][:LINEUP_MAX]
    theirs = lineup(_side_entries(opp_side), week) if opp_side else []
    games = games or {}
    for r in mine + theirs:
        r["event_id"] = (games.get(r["pro_team"]) or {}).get("event_id")
    used = sorted({r["pro_team"] for r in mine + theirs if r["pro_team"] in games}, key=lambda a: (games[a]["kickoff"], a))
    return {"v": LEAGUE_V, "as_of": now_ms, "error": None, "season": season, "week": week, "matchup_period": mp,
            "final_week": final, "regular_weeks": regular, "week_kind": kind,
            "round": "Off-season" if kind == "off" else round_label(mp, regular, pcount, tier),
            "next_round": round_label(mp + 1, regular, pcount) if kind == "bye" else None,
            "me": team(team_id, me_side), "opp": team(opp_id, opp_side) if opp_id is not None else None,
            "lineup": mine, "opp_lineup": theirs, "standings": list(standings or []),
            "games": [dict(games[a]) for a in used][:GAMES_MAX]}


def companion_rows(league):
    """fantasy.json's rows (the 1.9 schema the Game Companion reads) from league.json's lineups: his whole lineup,
    then the opponent's starters as "opp:<slot>" (1.23)."""
    rows = [{"player": r["name"], "pro_team": r["pro_team"], "position": r["position"], "slot": r["slot"],
             "projected": r["projected"], "actual": r["actual"], "game_id": r["injury"]} for r in league["lineup"]][:FANTASY_ROWS]
    for r in league["opp_lineup"]:
        if r["slot"] in ("Bench", "IR") or len(rows) >= FANTASY_ROWS + OPP_ROWS:
            continue
        rows.append({"player": r["name"], "pro_team": r["pro_team"], "position": r["position"], "slot": clean("opp:" + r["slot"], 10),
                     "projected": r["projected"], "actual": r["actual"], "game_id": None})
    return rows


def companion_matchup(league):
    """matchup.json's matchup (1.9/1.24 schema), or None on a bye or with no matchup."""
    me, opp = league["me"], league["opp"]
    if opp is None or me is None:
        return None
    return {"period": league["matchup_period"], "score": me["score"], "projected": me["projected"], "opp_name": opp["name"],
            "opp_score": opp["score"], "opp_projected": opp["projected"], "win_prob": me["win_prob"]}


def in_game_window(league, now):
    """A game with a player from either lineup is on: from 10 minutes before kickoff until ESPN marks it official,
    or 4.5 hours after kickoff at most (overtime runs past 4)."""
    t = now * 1000
    return any(not g["final"] and g["kickoff"] - 600_000 <= t <= g["kickoff"] + 16_200_000 for g in league.get("games") or [])


# --------------------------------------------------------------------------- 1.40: around the league and the season's end
# around.json rides beside league.json (its own file, so a hub or a TV from before 1.40 never sees it, and a problem
# here never costs his own matchup). docs/hub-protocol.md, around.

AROUND_V = 1
AROUND_KEYS = ("v", "as_of", "error", "season", "phase", "week", "matchup_period", "me_out", "champion", "my_place",
               "draft_ms", "next_season", "places", "matchups", "games")
AROUND_MAX = 10     # other matchups in a period (a 20-team league has 9)
AROUND_SIDE = 10    # starters a side (9 in his league; bench and IR stay off to keep the file small)
GAME_LONG = 16_200_000  # a game is over 4.5 hours after kickoff at the latest (overtime runs past 4)


def empty_around(error, as_of=None):
    return dict({k: None for k in AROUND_KEYS}, v=AROUND_V, as_of=as_of, error=error, places=[], matchups=[], games=[])


def final_ranks(obj):
    """mTeam after the championship: {team id: final place}. ESPN fills rankCalculatedFinal (or rankFinal) only then; 0
    before. Empty when no team has one."""
    out = {}
    for t in (obj.get("teams") if isinstance(obj.get("teams"), list) else [])[:40]:
        if not isinstance(t, dict) or _int(t.get("id"), 1, 999) is None:
            continue
        r = _int(t.get("rankCalculatedFinal"), 1, 40) or _int(t.get("rankFinal"), 1, 40)
        if r:
            out[t["id"]] = r
    return out


def parse_draft(obj, season):
    """mSettings of a season: its draft time in ms, or None (not set, or outside that season's spring to fall)."""
    import calendar
    s = obj.get("settings") if isinstance(obj.get("settings"), dict) else {}
    dr = s.get("draftSettings") if isinstance(s.get("draftSettings"), dict) else {}
    lo, hi = calendar.timegm((season, 3, 1, 0, 0, 0)) * 1000, calendar.timegm((season, 12, 1, 0, 0, 0)) * 1000
    return _int(dr.get("date"), lo, hi)


def season_phase(status, sched, ranks, n_teams, next_season):
    """"regular", "playoffs", "done" (the championship is decided: final card and standings, until ESPN rolls the league
    over) or "off" (next season's league exists: draft date or see you next season)."""
    if next_season:
        return "off"
    regular = (sched or {}).get("regular")
    ranked = bool(n_teams) and len(ranks or {}) >= n_teams
    if not status["active"] or (status["final"] and status["week"] > status["final"]) or ranked:
        return "done"
    if regular and status["mp"] > regular:
        return "playoffs"
    return "regular"


def matchup_state(m, starters, games, now_ms):
    """"final" once ESPN names a winner (or every starter's game is over), "live" while a starter's game is on, else "pre"."""
    if m.get("winner") in ("HOME", "AWAY", "TIE"):
        return "final"
    gs = [games[r["pro_team"]] for r in starters if r["pro_team"] in games]
    if any(not g["final"] and g["kickoff"] <= now_ms <= g["kickoff"] + GAME_LONG for g in gs):
        return "live"
    if gs and all(g["final"] or now_ms > g["kickoff"] + GAME_LONG for g in gs):
        return "final"
    return "pre"


def around_snapshot(team_id, season, status, sched, box, standings, out_of_it, games, ranks, next_season, draft_ms, now_ms):
    """Every other matchup in the period with both starting lineups, plus the season's phase and end. Raises on a shape
    nobody expected (the caller writes "unavailable" and his own matchup carries on)."""
    sched = sched or {}
    regular, pcount = sched.get("regular"), sched.get("playoffs")
    box = box if isinstance(box, dict) else {}
    games = games or {}
    names = {}
    for r in parse_teams(box)[0] + list(standings or []):
        names[r["id"]] = r
    seeds = {r["id"]: r["seed"] for r in standings or []}
    n_teams = len(standings or [])
    phase = season_phase(status, sched, ranks, n_teams, next_season)
    mp = status["mp"]

    def team(tid, side):
        n = names.get(tid) or {}
        return {"id": tid, "name": n.get("name", ""), "abbrev": n.get("abbrev", ""), "wins": n.get("wins"),
                "losses": n.get("losses"), "ties": n.get("ties"), "seed": seeds.get(tid),
                "score": _side_points(side, "totalPointsLive", "totalPoints", 2),
                "projected": _side_points(side, "totalProjectedPointsLive", "totalProjectedPoints", 1),
                "win_prob": _win(side)}

    out, used = [], set()
    for m in (box.get("schedule") if isinstance(box.get("schedule"), list) else [])[:20]:
        if not isinstance(m, dict) or _int(m.get("matchupPeriodId"), 1, 30) != mp:
            continue
        home = m.get("home") if isinstance(m.get("home"), dict) else None
        away = m.get("away") if isinstance(m.get("away"), dict) else None
        hid = _int(home.get("teamId"), 1, 999) if home else None
        aid = _int(away.get("teamId"), 1, 999) if away else None
        if hid is None or aid is None or team_id in (hid, aid):  # a bye, or his own (it has its own card)
            continue
        tier = m.get("playoffTierType") if isinstance(m.get("playoffTierType"), str) else "NONE"
        week = min(status["week"], status["final"]) if status["final"] else status["week"]
        hl = [r for r in lineup(_side_entries(home), week) if r["slot"] not in ("Bench", "IR")][:AROUND_SIDE]
        al = [r for r in lineup(_side_entries(away), week) if r["slot"] not in ("Bench", "IR")][:AROUND_SIDE]
        for r in hl + al:
            g = games.get(r["pro_team"])
            r["event_id"] = g["event_id"] if g else None
            if g:
                used.add(r["pro_team"])
        win = {"HOME": "home", "AWAY": "away", "TIE": "tie"}.get(m.get("winner"))
        out.append({"id": _int(m.get("id"), 1, 10 ** 6) or 0,
                    "round": round_label(mp, regular, pcount, tier),
                    "tier": "regular" if not (regular and mp > regular) else "playoff" if tier == "WINNERS_BRACKET" else "consolation",
                    "state": matchup_state(m, hl + al, games, now_ms), "winner": win,
                    "home": team(hid, home), "away": team(aid, away), "home_lineup": hl, "away_lineup": al})
        if len(out) >= AROUND_MAX:
            break
    champ = None
    if ranks:
        top = [tid for tid, r in ranks.items() if r == 1]
        if top:
            champ = {"id": top[0], "name": (names.get(top[0]) or {}).get("name", "")}
    if champ is None and phase == "done":  # ESPN hasn't filled ranks yet: the final's winner
        for m in (box.get("schedule") if isinstance(box.get("schedule"), list) else [])[:20]:
            if isinstance(m, dict) and m.get("playoffTierType") == "WINNERS_BRACKET" and m.get("winner") in ("HOME", "AWAY") \
                    and _int(m.get("matchupPeriodId"), 1, 30) == mp and isinstance(m.get(m["winner"].lower()), dict):
                tid = _int(m[m["winner"].lower()].get("teamId"), 1, 999)
                if tid:
                    champ = {"id": tid, "name": (names.get(tid) or {}).get("name", "")}
    return {"v": AROUND_V, "as_of": now_ms, "error": None, "season": season, "phase": phase, "week": status["week"],
            "matchup_period": mp, "me_out": bool(regular and mp > regular and (out_of_it or {}).get(team_id)),
            "champion": champ, "my_place": (ranks or {}).get(team_id), "draft_ms": draft_ms if phase == "off" else None,
            "next_season": next_season if phase == "off" else None, "matchups": out,
            "places": [{"id": tid, "place": r} for tid, r in sorted((ranks or {}).items(), key=lambda x: (x[1], x[0]))][:STANDINGS_MAX],
            "games": [dict(games[a]) for a in sorted(used, key=lambda a: (games[a]["kickoff"], a))][:GAMES_MAX]}


def around_live(around):
    return any(m["state"] == "live" for m in (around or {}).get("matchups") or [])


# --------------------------------------------------------------------------- the fetcher

def _log(msg):
    print(msg, flush=True)  # host and status codes only, never bodies, headers, URLs with ids, or error text


# Fantasy cadence (1.33, docs/design/threat-1.33.md). Every number is a floor between calls, and only while a TV asks.
FAST = 60               # the boxscore while a game with a player from either lineup is on (plus or minus JITTER)
JITTER = 10
SLOW = 300              # the boxscore otherwise; under the hub's 10-minute stale limit
OFF_SEASON = 6 * 3600
ROSTER_EVERY = 900      # own mRoster: injury tags, and the lineup on a bye week
TEAM_EVERY = 1800       # mTeam: standings and seeds (and once after the scoring period changes)
SETTINGS_EVERY = 86400  # mSettings: regular season length, playoff size
PRO_EVERY = 6 * 3600    # proTeamSchedules_wl: kickoffs and game ids (public, no cookie)
RETRY_SOON = 900        # a failed optional call is tried again after this, or its own period if shorter
AUTH_STOP_AFTER = 3     # auth failures in a row before it stops until the settings file changes
FALLBACK = {"around": lambda: empty_around("too_large"), "league": lambda: empty_league("too_large"), "matchup": lambda: {"matchup": None, "error": None}}


class Feeds:
    def __init__(self, config_dir=None, state_dir=None, fetch=https_get, clock=time.time, rand=random.uniform):
        self.config_dir = config_dir or CONFIG_DIR
        self.state_dir = state_dir or STATE_DIR
        self.out = os.path.join(self.state_dir, "out")
        self.want_dir = os.path.join(self.state_dir, "want")
        self.want = os.path.join(self.want_dir, "feeds.want")  # before 1.33 one file woke both feeds
        self.fetch, self.clock, self.rand = fetch, clock, rand
        self.fails = {"bets": 0, "fantasy": 0}
        self.until = {"bets": 0.0, "fantasy": 0.0}
        self.last = {}
        self.fx = {"week": None, "status": None, "sched": None, "standings": None, "out_of_it": {}, "games": None,
                   "injuries": {}, "roster_lineup": None, "at": {}, "auth_fails": 0, "stopped": None,
                   "ranks": {}, "final_box": None, "next": None}

    def wanted(self, name=None):
        """The only thing read from the hub's side: the mtime of a want file. 1.33: one per feed (bets.want,
        fantasy.want), so an open Fantasy page doesn't also poll Kalshi. A hub from before 1.33 touches feeds.want,
        which still wakes both while neither new file exists."""
        names = [name] if name else ["bets", "fantasy"]
        now = self.clock()
        for n in names:
            try:
                if now - os.stat(os.path.join(self.want_dir, n + ".want")).st_mtime < WANT_FOR:
                    return True
            except OSError:
                pass
        if any(os.path.exists(os.path.join(self.want_dir, n + ".want")) for n in ("bets", "fantasy")):
            return False
        try:
            return now - os.stat(self.want).st_mtime < WANT_FOR
        except OSError:
            return False

    def write(self, name, snap):
        """Rename into place, 640, only when the content changed (else just the mtime, so the hub can tell it's fresh).
        Never NaN or Infinity (not JSON); too big or unwritable as JSON gives that file's own empty, valid shape."""
        os.makedirs(self.out, mode=0o750, exist_ok=True)
        path = os.path.join(self.out, name + ".json")
        try:
            data = json.dumps(snap, separators=(",", ":"), sort_keys=True, allow_nan=False).encode()
        except (ValueError, TypeError):
            data = None
        if data is None or len(data) > SNAPSHOT_CAP:
            snap = FALLBACK.get(name, lambda: {"rows": [], "error": "too_large"})()
            data = json.dumps(snap, separators=(",", ":"), sort_keys=True, allow_nan=False).encode()
        self.last[name] = snap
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

    def previous(self, name):
        """The last snapshot this fetcher wrote (its own file, read back after a restart), or None."""
        if name not in self.last:
            try:
                with open(os.path.join(self.out, name + ".json"), "rb") as f:
                    v = json.loads(f.read(SNAPSHOT_CAP + 1))
                self.last[name] = v if isinstance(v, dict) else None
            except (OSError, ValueError, RecursionError):
                self.last[name] = None
        return self.last[name]

    def failed(self, name, code, wait=None):
        self.fails[name] += 1
        backoff = min(BACKOFF_MAX, 15 * 2 ** min(self.fails[name] - 1, 8))
        # Retry-After can lengthen the wait, never shorten it (review S1: "Retry-After: 1" meant 331 calls an hour).
        wait = backoff if wait is None else max(min(wait, RETRY_AFTER_MAX), backoff)
        self.until[name] = self.clock() + max(10, wait)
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

    # ---- fantasy (1.33)

    def _espn(self, url, headers):
        """One ESPN GET. FetchProblem("auth") on 401/403; on 429/503 the problem carries Retry-After."""
        st, body = self.fetch(url, headers)
        if st in (401, 403):
            raise FetchProblem("auth")
        if st != 200:
            p = FetchProblem("status_%d" % st)
            p.retry_after = getattr(body, "retry_after", None)
            raise p
        return _json(body)

    def _due(self, key, now):
        return now >= self.fx["at"].get(key, 0)

    def _optional(self, key, every, now, fn):
        """A call whose failure only keeps what was there (auth and rate limits still end the pass)."""
        try:
            fn()
            self.fx["at"][key] = now + every
        except FetchProblem as e:
            if str(e) == "auth" or getattr(e, "retry_after", None) is not None or str(e) in ("status_429", "status_503"):
                raise
            self.fx["at"][key] = now + min(every, RETRY_SOON)
            _log("fantasy %s: %s" % (key, e))
        except Exception:  # an answer in a shape nobody expected: it must not stop the boxscore (or retry every pass)
            self.fx["at"][key] = now + min(every, RETRY_SOON)
            _log("fantasy %s: bad_answer" % key)

    def config_mtime(self):
        """The settings file's identity: a new cookie (mtime), or a permission or owner fix (ctime, mode), or a replaced
        file (inode) each count as a change (Antigravity review 1.33)."""
        try:
            st = os.stat(os.path.join(self.config_dir, "espn.json"))
        except OSError:
            return None
        return (st.st_mtime_ns, st.st_ctime_ns, st.st_ino, st.st_mode & 0o7777)

    def auth_down(self, code, mtime):
        """ESPN said no (or the settings are bad). Keep the last data, marked "auth"; back off to 10 minutes; after
        three in a row, stop calling until the settings file changes (a fresh cookie)."""
        fx = self.fx
        fx["auth_fails"] += 1
        self.fails["fantasy"] += 1
        self.until["fantasy"] = self.clock() + BACKOFF_MAX
        if fx["auth_fails"] >= AUTH_STOP_AFTER:
            fx["stopped"] = mtime
            _log("fantasy: %s %d times in a row; stopped until the settings file changes" % (code, fx["auth_fails"]))
        else:
            _log("fantasy: %s (retry in %ds)" % (code, BACKOFF_MAX))
        fan, mu, lg = self.previous("fantasy"), self.previous("matchup"), self.previous("league")
        self.write("fantasy", {"rows": fan.get("rows") if isinstance(fan, dict) and isinstance(fan.get("rows"), list) else [], "error": "auth"})
        self.write("matchup", {"matchup": mu.get("matchup") if isinstance(mu, dict) else None, "error": "auth"})
        ar = self.previous("around")
        self.write("around", dict(ar, error="auth") if isinstance(ar, dict) and set(ar) == set(AROUND_KEYS) else empty_around("auth"))
        return self.write("league", dict(lg, error="auth") if isinstance(lg, dict) and set(lg) == set(LEAGUE_KEYS) else empty_league("auth"))

    def fantasy_once(self):
        fx, now = self.fx, self.clock()
        mtime = self.config_mtime()
        if mtime is None:
            return None  # not set up
        if fx["stopped"] is not None:
            if fx["stopped"] == mtime:
                self.until["fantasy"] = now + BACKOFF_MAX
                return None
            fx["stopped"], fx["auth_fails"] = None, 0
            _log("fantasy: settings changed; trying again")
        try:
            cfg = valid_fantasy(json.loads(_read_small(os.path.join(self.config_dir, "espn.json"))))
        except (KeyProblem, ValueError, RecursionError):
            cfg = None
        if cfg is None:
            return self.auth_down("settings", mtime)
        team, season = cfg["team_id"], cfg["season"]
        league_url = "https://%s/apis/v3/games/ffl/seasons/%d/segments/0/leagues/%d" % (FANTASY_HOST, season, cfg["league_id"])
        cookie = {"Cookie": "espn_s2=%s; SWID=%s" % (cfg["espn_s2"], cfg["swid"])}
        cfg = None
        box = None
        try:
            status = parse_status(self._espn(league_url + "?view=mStatus", cookie))
            if status is None:
                raise FetchProblem("bad_answer")
            changed = status["week"] != fx["week"]
            fx["week"], fx["status"] = status["week"], status
            off = not status["active"] or (status["final"] and status["week"] > status["final"])

            def settings():
                fx["sched"] = parse_settings(self._espn(league_url + "?view=mSettings", cookie))

            def pro():  # public: no cookie, ever (https_get refuses one here too)
                fx["games"] = parse_pro_games(self._espn("https://%s/apis/v3/games/ffl/seasons/%d?view=proTeamSchedules_wl" % (FANTASY_HOST, season), {}),
                                              status["week"], season)

            def teams():
                fx["standings"], fx["out_of_it"] = parse_teams(self._espn(league_url + "?view=mTeam", cookie), status["mp"], fx["sched"])

            def ranks():
                obj = self._espn(league_url + "?view=mTeam", cookie)
                fx["standings"], fx["out_of_it"] = parse_teams(obj, status["mp"], fx["sched"])
                fx["ranks"] = final_ranks(obj)

            def final_box():  # the season is over: the last period's games, once in a while (the final's result)
                last = min(status["week"], status["final"]) if status["final"] else status["week"]
                fx["final_box"] = self._espn(league_url + "?scoringPeriodId=%d&view=mBoxscore&view=mMatchupScore" % last,
                                             dict(cookie, **{"x-fantasy-filter": league_filter(status["mp"])}))

            def next_season():  # has ESPN rolled the league over? Anything but a 200 means not yet (never an auth stop)
                st, body = self.fetch(league_url.replace("/seasons/%d/" % season, "/seasons/%d/" % (season + 1)) + "?view=mSettings", cookie)
                fx["next"] = {"season": season + 1, "draft_ms": parse_draft(_json(body), season + 1)} if st == 200 else None

            def roster():
                obj = self._espn(league_url + "?forTeamId=%d&view=mRoster" % team, cookie)
                rows = fantasy_rows(obj, team)  # raises team_not_found
                tm = next(t for t in obj["teams"][:40] if isinstance(t, dict) and t.get("id") == team)
                entries = (tm.get("roster") or {}).get("entries") if isinstance(tm.get("roster"), dict) else []
                inj = {}
                for e in (entries if isinstance(entries, list) else [])[:60]:
                    r = lineup_row(e, status["week"])
                    if r and r["injury"]:
                        inj[r["player_id"]] = r["injury"]
                fx["injuries"], fx["roster_lineup"] = inj, lineup(entries, status["week"])
                fx["roster_rows"] = rows

            if self._due("settings", now) or fx["sched"] is None:
                self._optional("settings", SETTINGS_EVERY, now, settings)
            if not off:
                if changed or self._due("pro", now):
                    self._optional("pro", PRO_EVERY, now, pro)
                if changed or self._due("team", now):
                    self._optional("team", TEAM_EVERY, now, ranks)
                if changed or self._due("roster", now):
                    self._optional("roster", ROSTER_EVERY, now, roster)
                # 1.40: the whole period (every matchup's lineups) in the same one call: his matchup and Around the league.
                box = self._espn(league_url + "?scoringPeriodId=%d&view=mBoxscore&view=mMatchupScore" % status["week"],
                                 dict(cookie, **{"x-fantasy-filter": league_filter(status["mp"])}))
            else:
                if changed or self._due("team", now):
                    self._optional("team", TEAM_EVERY, now, ranks)
                if changed or self._due("final_box", now) or fx["final_box"] is None:
                    self._optional("final_box", OFF_SEASON, now, final_box)
                if changed or self._due("next", now):
                    self._optional("next", OFF_SEASON, now, next_season)
        except FetchProblem as e:
            cookie = None
            if str(e) == "auth":
                return self.auth_down("auth", mtime)
            self.failed("fantasy", str(e), getattr(e, "retry_after", None))
            return None  # keep the last good snapshots; the hub marks them stale by age
        finally:
            cookie = None
        lg = league_snapshot(team, season, status, fx["sched"], box, fx["standings"], fx["out_of_it"], fx["games"],
                             fx["injuries"], fx["roster_lineup"], int(now * 1000))
        try:
            nxt = fx["next"] if off else None
            ar = around_snapshot(team, season, status, fx["sched"], fx["final_box"] if off else box, fx["standings"], fx["out_of_it"],
                                 fx["games"], fx["ranks"], nxt and nxt["season"], nxt and nxt["draft_ms"], int(now * 1000))
        except Exception:  # ESPN changed shape: "League scores unavailable" on the TV, his own matchup unharmed
            _log("fantasy around: bad_answer")
            ar = empty_around("unavailable", int(now * 1000))
        if off:
            self.until["fantasy"] = now + OFF_SEASON
        elif (lg["week_kind"] in ("regular", "playoff") and in_game_window(lg, now)) or around_live(ar):  # a bye has no score to follow
            self.until["fantasy"] = now + FAST + self.rand(-JITTER, JITTER)
        else:
            self.until["fantasy"] = now + SLOW
        rows = companion_rows(lg)
        if not lg["lineup"] and fx.get("roster_rows"):
            rows = fx["roster_rows"]
        self.write("fantasy", {"rows": rows, "error": None})
        self.write("matchup", {"matchup": companion_matchup(lg), "error": None})
        wrote = self.write("league", lg)
        self.write("around", ar)
        fx["auth_fails"] = 0  # only now: the snapshot was built and written (review N1)
        self.fails["fantasy"] = 0
        return wrote

    def tick(self):
        """One pass: for each feed, nothing at all unless a TV asked for it in the last 5 minutes."""
        now, woke = self.clock(), False
        ident = self.config_mtime()
        if ident is not None and self.fx.get("cfg_seen") is not None and ident != self.fx["cfg_seen"]:
            self.until["fantasy"] = 0  # a fresh cookie (or a fixed file) ends any back-off, stopped or not (review N3)
            self.fails["fantasy"] = 0
        self.fx["cfg_seen"] = ident
        for name, job in (("bets", self.bets_once), ("fantasy", self.fantasy_once)):
            if not self.wanted(name):
                continue
            woke = True
            if now >= self.until[name]:
                try:
                    job()
                except Exception:
                    self.failed(name, "error")
                if self.until[name] <= now:
                    self.until[name] = now + PERIOD
        return woke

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
    _private_copy(json.dumps({"key_id": creds["key_id"], "private_key_file": "kalshi.pem"}, allow_nan=False), os.path.join(d, "kalshi.json"), owner)
    _private_copy(creds["pem"], os.path.join(d, "kalshi.pem"), owner)
    for p in (config_dir, d):
        os.chmod(p, 0o700)
        if owner:
            os.chown(p, owner[0], owner[1])
    return creds["key"]["type"]


STDIN_CAP = 64 * 1024


def read_fantasy_file(path):
    """espn_s2 and SWID (and optionally league, team, season) from JSON or KEY=VALUE text, or from stdin when [path] is
    "-". Never echoes a value."""
    try:
        if path == "-":
            # 1.33: from stdin (espn-push.sh pipes the Mac's file through ssh), so the cookie is never in argv, a temp
            # file or the hub box's home folder. Bounded read; strict UTF-8.
            data = sys.stdin.buffer.read(STDIN_CAP + 1)
            if len(data) > STDIN_CAP:
                raise ValueError("too big")
            text = data.decode("utf-8", errors="strict")
        else:
            path = os.path.expanduser(path)
            if os.stat(path).st_size > STDIN_CAP:
                raise ValueError("too big")
            with open(path, encoding="utf-8", errors="strict") as f:
                text = f.read(STDIN_CAP + 1)
    except (OSError, ValueError, AttributeError):  # UnicodeDecodeError is a ValueError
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
    _private_copy(json.dumps(v, allow_nan=False), os.path.join(config_dir, "espn.json"), owner)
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
    try:  # 1.33: the Fantasy page's file. Never names, scores or ids.
        snap = os.path.join(state_dir, "out", "league.json")
        st = os.stat(snap)
        with open(snap) as f:
            d = json.loads(f.read(SNAPSHOT_CAP + 1))
        what = "%s, checked %ds ago%s" % (d.get("week_kind") or "no data", clock() - st.st_mtime, ", error " + d["error"] if d.get("error") else "")
    except (OSError, ValueError, AttributeError):
        what = "no snapshot yet"
    out.append("Fantasy page: %s" % what)
    return out


def main(argv=None):
    os.umask(0o027)
    ap = argparse.ArgumentParser(description="Cats Eye Bets and Fantasy fetcher (no listening socket)")
    ap.add_argument("command", choices=["run", "once", "status", "install-kalshi", "install-fantasy"])
    ap.add_argument("--from", dest="source", help="install-kalshi: the key folder, kalshi.json or .pem")
    ap.add_argument("--from-file", help="install-fantasy: the ESPN cookie file (JSON or KEY=VALUE), or - for stdin")
    ap.add_argument("--league", type=int); ap.add_argument("--team", type=int); ap.add_argument("--season", type=int)
    a = ap.parse_args(argv)
    try:
        if a.command == "install-kalshi":
            kind = install_kalshi(a.source or "~/.config/cats-eye-kalshi")
            print("Kalshi %s key installed in %s/kalshi (600). Delete the home-folder copy when you're ready." % (kind, CONFIG_DIR))
        elif a.command == "install-fantasy":
            lg, tm, ss = install_fantasy(a.from_file or "~/.config/cats-eye-espn/espn.json", a.league, a.team, a.season)
            print("ESPN fantasy installed for team %d, season %d in %s/espn.json (600)." % (tm, ss, CONFIG_DIR))  # never the league id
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
