#!/usr/bin/env python3
"""
catseye_intro_job: the hub's intro finder (1.30). Off unless the hub runs with `serve --intro-job`.

What it does, one show season at a time:
  1. Scope: episodes in someone's Continue Watching (`p/<profile>/resume/<show key>.sNNeMM` records), newest first,
     skipping an episode that has an intro record or had one a viewer undid (never matched again), an episode or a
     season tried in the last week, and any season whose resume record came from a login that isn't in the hub's
     pool (its provider's numbering can't be trusted here).
  2. Borrows that login from the hub at the LOWEST priority: only while no TV holds, waits on or is handing over a
     stream, and no TV has streamed for QUIET_MS (counted from the hub's start too). Any TV lease request kills the
     job's download and takes the login back before the TV is answered (Hub.yield_job); that answer carries settle_ms
     so the TV rechecks the provider for a few seconds while the killed connection drains.
  3. Asks the provider about the login first (player_api user_info) and stops when its connection limit can't be read,
     when it allows one connection and allow_single is off, or when someone is already streaming on it outside Cats Eye.
  4. Finds the show (Xtream get_series, matched as it streams by: only rows with the show's TMDB id or title are
     kept; TMDB id first, else title and year), lists the season (get_series_info), and takes the first SCAN_SECONDS of audio of up to
     EPISODES episodes with ffmpeg.
  5. Matches them with catseye_intros (Chromaprint) and writes `intro/<episode key>` records
     ({"start", "end", "src": "match"} in ms) that sync to every TV. TVs prefer chapter markers, then these, then
     what they learned from the viewer's own skips.

Memory: it refuses to start under a cgroup limit below MIN_MEMORY (the hub service ships with MemoryMax=256M), and its
ffmpeg runs with oom_score_adj 1000 so the kernel picks it, never the hub, if memory runs out (the service sets
OOMPolicy=continue so that kill doesn't stop the hub). Failures back off exponentially; a season that fails
MAX_FAILURES times is set aside for a week; downloads and provider API calls each have a daily cap, and every API call
has a wall-clock deadline (API_DEADLINE_S).

Never logs a login, password, stream URL or title. The stream URL (it holds the password) reaches ffmpeg in a
mode-600 file in a private temp folder, never on its command line. See docs/design/threat-1.30-intro-job.md.
Needs ffmpeg and fpcalc (Debian: ffmpeg, libchromaprint-tools).
"""
import codecs
import hashlib
import json
import os
import re
import shutil
import subprocess
import tempfile
import threading
import time
import unicodedata
import urllib.parse
import urllib.request

import catseye_intros

QUIET_MS = 15 * 60_000          # no TV stream for this long before the job may start
TICK_S = 60                     # how often it looks for work
MAX_BACKOFF_S = 3600            # failures double the wait up to this
PAUSE_AFTER_S = 10 * 60         # rest between two seasons
EPISODES = 3                    # episodes fingerprinted per season
DAILY_FETCHES = 24              # downloads a day at most (each is the first 10 minutes of one episode)
DAILY_API_CALLS = 30            # provider API calls a day at most (user_info, get_series, get_series_info)
RETRY_AFTER_MS = 7 * 86_400_000 # a season that found nothing (or failed MAX_FAILURES times) waits a week
MAX_FAILURES = 3
SERIES_ROW_CAP = 50             # get_series rows kept for one match (only rows with the show's TMDB id or title)
SERIES_FAILED_MS = 3_600_000    # a failed series list isn't asked for again for an hour
RESUME_MAX_AGE_MS = 30 * 86_400_000
API_TIMEOUT_S = 20             # connect, and the longest wait for any one read
API_DEADLINE_S = 45             # wall clock for one whole player_api call, however the provider trickles its answer
SERIES_STREAM_CAP = 64 * 1024 * 1024  # bytes read of get_series (streamed: never held at once)
OBJ_CAP = 256 * 1024            # one series row in that stream
INFO_CAP = 4 * 1024 * 1024      # get_series_info (one show), parsed whole
USER_INFO_CAP = 64 * 1024
MIN_MEMORY = 256 * 1024 * 1024  # the job needs this cgroup limit (or none) to start
FFMPEG_EXTRA_S = 240            # wall clock allowance over SCAN_SECONDS for one download
EP_KEY = re.compile(r"^(?P<show>s\.[^/]+)\.s(?P<s>\d{2,})e(?P<e>\d{2,})$")


class Stopped(Exception):
    """A TV wanted a stream: the job let go."""


class CapReached(Exception):
    """The daily API cap: nothing more today."""


class SeriesUnavailable(Exception):
    """The provider's series list failed recently; not asked again yet."""


# ------------------------------------------------------------------------------------------ pure parts (tested)

def norm_title(raw):
    """Python twin of the app's NeutralId.title: "The Matrix (1999) (FR)" -> "matrix"."""
    s = unicodedata.normalize("NFD", raw or "")
    s = "".join(c for c in s if unicodedata.category(c) != "Mn").lower()
    if any(c in s for c in "([{"):
        s = re.sub(r"[(\[]\s*(19|20)\d{2}\s*[)\]]", " ", s)
        s = re.sub(r"[(\[{][^)\]}]*[)\]}]", " ", s)
    s = s.replace("&", " and ")
    s = re.sub(r"[^a-z0-9]+", " ", s).strip()
    for p in ("the ", "a "):
        if s.startswith(p):
            s = s[len(p):]
    return s.strip().replace(" ", "")


def account_key(server, username):
    """Python twin of the app's LibraryStore.accountKey: which login wrote a resume record."""
    return hashlib.sha256(("%s|%s" % (server, username)).encode()).digest()[:8].hex()


def scope(resume_rows, intro_keys, tried, now):
    """Episodes worth matching, newest first. [resume_rows] are (key, value json, t) of `p/*/resume/*` records;
    [intro_keys] the episode keys that have an `intro/` record or had one a viewer undid (never matched again);
    [tried] {"<show>|<season>": when} for seasons that found nothing and {"<show>|<season>|<episode>": when} for
    episodes a scan left unmatched. Matched state is per episode, so episode 4 of a season whose first three matched
    is still looked at. One target per show season: {"show", "season", "episode", "lid", "prov", "title", "year",
    "tmdb"}."""
    have = set(intro_keys)
    seen, out = set(), []
    for k, v, t in sorted(resume_rows, key=lambda r: -r[2]):
        if now - t > RESUME_MAX_AGE_MS:
            continue
        ep = k.split("/resume/", 1)[-1]
        m = EP_KEY.match(ep)
        if not m:
            continue
        try:
            val = json.loads(v)
        except (TypeError, ValueError):
            continue
        if not isinstance(val, dict) or val.get("kind") != "e":
            continue
        show, season, episode = m["show"], int(m["s"]), int(m["e"])
        if (show, season) in seen or episode_key(show, season, episode) in have:
            continue
        if now - _num(tried.get("%s|%d" % (show, season))) < RETRY_AFTER_MS:
            continue
        if now - _num(tried.get("%s|%d|%d" % (show, season, episode))) < RETRY_AFTER_MS:
            continue
        seen.add((show, season))
        out.append({"show": show, "season": season, "episode": int(m["e"]), "lid": str(val.get("lid") or ""),
                    "prov": str(val.get("prov") or ""), "title": str(val.get("title") or ""), "year": val.get("year"),
                    "tmdb": str(val.get("tmdb") or "")})
    return out


def _num(v):
    return v if isinstance(v, (int, float)) else 0


def compact_series(row):
    """(series_id, normalized name, tmdb id, year) from one get_series row, or None without a usable series id.
    Only these four are kept, so a provider's whole list stays small."""
    if not isinstance(row, dict):
        return None
    try:
        sid = str(int(row.get("series_id")))
    except (TypeError, ValueError):
        return None
    m = re.search(r"(19|20)\d{2}", str(row.get("releaseDate") or row.get("release_date") or row.get("year") or ""))
    return (sid, norm_title(str(row.get("name") or ""))[:120], str(row.get("tmdb") or "").strip().lstrip("0")[:12],
            int(m.group(0)) if m else None)


def wanted(target):
    """(TMDB id, normalized title) a get_series row must carry to be [target]'s show."""
    tm = target.get("tmdb") or (target["show"][len("s.tmdb."):] if target["show"].startswith("s.tmdb.") else "")
    return tm.lstrip("0"), norm_title(target.get("title") or "")


def match_series(series, target):
    """The provider's series id for [target] from compact rows: TMDB id first, else normalized title with the year
    within one, else an unambiguous title. None when unsure."""
    tm, want = wanted(target)
    if tm:
        for sid, _, stm, _ in series:
            if stm and stm == tm:
                return sid
    if not want:
        return None
    named = [r for r in series if r[1] == want]
    year = target.get("year")
    if isinstance(year, int):
        close = [r for r in named if r[3] is not None and abs(r[3] - year) <= 1]
        if len(close) == 1:
            return close[0][0]
    return named[0][0] if len(named) == 1 else None


def pick_episodes(info, season, episode, n=EPISODES):
    """Up to [n] episodes of [season] from a get_series_info answer: the one being watched and its neighbours.
    [(episode number, stream id, container)]."""
    eps = (info or {}).get("episodes") or {}
    if isinstance(eps, list):  # some panels send a list of seasons, each a list of episodes
        rows = next((r for r in eps if isinstance(r, list) and r and isinstance(r[0], dict)
                     and str(r[0].get("season")) == str(season)), [])
    elif isinstance(eps, dict):
        rows = eps.get(str(season)) or eps.get(season) or []
    else:
        rows = []
    got = []
    for r in rows if isinstance(rows, list) else []:
        try:
            num, sid = int(r.get("episode_num")), str(int(r.get("id")))
        except (TypeError, ValueError, AttributeError):
            continue
        ext = re.sub(r"[^a-z0-9]", "", str(r.get("container_extension") or "mkv").lower())[:5] or "mkv"
        got.append((num, sid, ext))
    got.sort(key=lambda x: (abs(x[0] - episode), x[0]))
    return sorted(got[:n])


def episode_key(show, season, episode):
    return "%s.s%02de%02d" % (show, season, episode)


def iter_json_array(read, total_cap=SERIES_STREAM_CAP, obj_cap=OBJ_CAP, chunk=65536):
    """Yields the elements of a JSON array read in chunks from [read], holding at most about one element plus one
    chunk at a time. ValueError on anything that isn't an array, an element over [obj_cap] or more than [total_cap]
    bytes in all."""
    dec, utf8 = json.JSONDecoder(), codecs.getincrementaldecoder("utf-8")("replace")
    buf, total, eof, started = "", 0, False, False

    def fill():
        nonlocal buf, total, eof
        data = read(chunk)
        total += len(data or b"")
        if total > total_cap:
            raise ValueError("answer too large")
        eof = not data
        buf += utf8.decode(data or b"", final=eof)

    while True:
        i = 0
        while i < len(buf) and buf[i] in " \t\r\n":
            i += 1
        buf = buf[i:]
        if not buf:
            if eof:
                raise ValueError("unexpected end")
            fill()
            continue
        if not started:
            if buf[0] != "[":
                raise ValueError("not a list")
            started, buf = True, buf[1:]
            continue
        if buf[0] == "]":
            return
        if buf[0] == ",":
            buf = buf[1:]
            continue
        try:
            obj, end = dec.raw_decode(buf)
        except ValueError:
            if eof:
                raise
            if len(buf) > obj_cap:
                raise ValueError("element too large")
            fill()
            continue
        if end >= len(buf) and not eof and not isinstance(obj, (dict, list, str)):
            fill()  # a number at the very end of the buffer may continue in the next chunk
            continue
        buf = buf[end:]
        yield obj


def cgroup_memory_max(proc_cgroup="/proc/self/cgroup", root="/sys/fs/cgroup"):
    """This process's cgroup v2 memory limit in bytes, or None when there is none (or it can't be read)."""
    try:
        with open(proc_cgroup) as f:
            path = next((ln.strip().split("::", 1)[1] for ln in f if ln.startswith("0::")), None)
        if path is None:
            return None
        with open(os.path.join(root, path.lstrip("/"), "memory.max")) as f:
            v = f.read().strip()
        return None if v == "max" else int(v)
    except (OSError, ValueError):
        return None


def connections(user_info_answer):
    """(max_connections, active_cons) from a player_api user_info answer; (0, 0) when it can't be read."""
    ui = (user_info_answer or {}).get("user_info") if isinstance(user_info_answer, dict) else None
    if not isinstance(ui, dict):
        return 0, 0
    try:
        return int(ui.get("max_connections") or 0), int(ui.get("active_cons") or 0)
    except (TypeError, ValueError):
        return 0, 0


def next_sleep(failures):
    """Seconds to wait before the next look for work: TICK_S, doubled per failure in a row, at most MAX_BACKOFF_S."""
    return min(TICK_S * (2 ** min(failures, 12)), MAX_BACKOFF_S)


# ------------------------------------------------------------------------------------------ provider + ffmpeg

CA_BUNDLES = ("/etc/ssl/certs/ca-certificates.crt", "/etc/ssl/cert.pem")  # Debian, then macOS


def ca_bundle():
    """The system's CA bundle for ffmpeg's certificate check, or None (ffmpeg then uses its TLS library's default)."""
    return next((p for p in CA_BUNDLES if os.path.isfile(p)), None)


def _base(login):
    """The login's server, which must be http or https: anything else (file:, ftp:) would let a login point the job at
    local files. ValueError otherwise."""
    base = (login.get("server") or "").rstrip("/")
    if urllib.parse.urlsplit(base).scheme.lower() not in ("http", "https"):
        raise ValueError("server must be http or https")
    return base


def _opener():
    """Only http(s), redirects and errors: no file:, ftp: or data: handlers, and no proxy from the environment."""
    op = urllib.request.OpenerDirector()
    for h in (urllib.request.HTTPHandler, urllib.request.HTTPSHandler, urllib.request.HTTPRedirectHandler,
              urllib.request.HTTPDefaultErrorHandler, urllib.request.HTTPErrorProcessor):
        op.add_handler(h())
    return op


def _open(login, params, timeout=API_TIMEOUT_S):
    q = dict(params, username=login.get("username") or "", password=login.get("password") or "")
    url = _base(login) + "/player_api.php?" + urllib.parse.urlencode(q)
    return _opener().open(urllib.request.Request(url, headers={"User-Agent": "CatsEyeHub"}), timeout=timeout)


def deadline_reader(resp, deadline, now=time.monotonic):
    """read(n) for [resp] that raises TimeoutError once the wall clock passes [deadline]: before each read its socket
    timeout is cut to the time left, so a provider sending a byte every few seconds can't stretch one call."""
    sock = getattr(getattr(getattr(resp, "fp", None), "raw", None), "_sock", None)
    one = getattr(resp, "read1", resp.read)  # at most one socket read per call (read() would loop on a trickle)

    def read(n):
        left = deadline - now()
        if left <= 0:
            raise TimeoutError("provider answer took too long")
        if sock is not None:
            sock.settimeout(min(API_TIMEOUT_S, left))
        return one(n)
    return read


def api(login, params, deadline_s=None):
    """One player_api.php call, at most [deadline_s] (API_DEADLINE_S) of wall clock in all. Never logs the URL (it
    holds the password). get_series comes back as an iterator over the array (streamed); everything else is parsed
    whole under a small cap."""
    deadline = time.monotonic() + (API_DEADLINE_S if deadline_s is None else deadline_s)
    first = lambda: max(0.1, min(API_TIMEOUT_S, deadline - time.monotonic()))
    if params.get("action") == "get_series":
        def rows():
            with _open(login, params, first()) as r:
                yield from iter_json_array(deadline_reader(r, deadline))
        return rows()
    cap = INFO_CAP if params.get("action") else USER_INFO_CAP
    with _open(login, params, first()) as r:
        read, body = deadline_reader(r, deadline), b""
        while len(body) <= cap:
            part = read(min(65536, cap + 1 - len(body)))
            if not part:
                break
            body += part
    if len(body) > cap:
        raise ValueError("answer too large")
    return json.loads(body.decode("utf-8", "replace"))


def episode_url(login, stream_id, ext):
    u = urllib.parse.quote
    return "%s/series/%s/%s/%s.%s" % (_base(login), u(login.get("username") or "", safe=""), u(login.get("password") or "", safe=""),
                                      stream_id, ext)


def ffmpeg_cmd(ffmpeg, listfile, seconds, out_wav, oom_first=None):
    """The URL is read from [listfile] (concat demuxer), so it never appears on a command line. On Linux the process
    first raises its own oom_score_adj to 1000, so an out-of-memory kill takes ffmpeg, never the hub."""
    cmd = [ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error", "-y", "-threads", "1",
           "-protocol_whitelist", "file,http,https,tcp,tls,crypto", "-f", "concat", "-safe", "0",
           "-t", str(int(seconds)), "-i", listfile,
           "-t", str(int(seconds)), "-vn", "-sn", "-dn", "-ac", "1", "-ar", "11025", "-f", "wav", out_wav]
    if oom_first is None:
        oom_first = os.path.exists("/proc/self/oom_score_adj")
    if oom_first:
        cmd = ["/bin/sh", "-c", 'echo 1000 > /proc/self/oom_score_adj 2>/dev/null; exec "$@"', "ffmpeg"] + cmd
    return cmd


# ------------------------------------------------------------------------------------------ the job

class IntroJob(threading.Thread):
    """Runs inside the hub process (it needs the hub's login pool and its live lease table)."""

    def __init__(self, hub, clock=None, ffmpeg=None, fpcalc=None, fetch_api=None, quiet_ms=QUIET_MS,
                 seconds=catseye_intros.SCAN_SECONDS, sleep=time.sleep, memory_max=cgroup_memory_max, allow_single=True,
                 ca_file=None):
        super().__init__(daemon=True, name="intro-job")
        self.hub = hub
        self.clock = clock or hub.clock
        self.ffmpeg = ffmpeg or shutil.which("ffmpeg")
        self.fpcalc = fpcalc or shutil.which("fpcalc")
        self.ca_file = ca_file or ca_bundle()  # ffmpeg checks the provider's certificate against this
        self.fetch_api = fetch_api or api
        self.quiet_ms, self.seconds, self.sleep = quiet_ms, seconds, sleep
        self.memory_max = memory_max
        self.allow_single = allow_single   # on since the 2026-12-12 drain test (active_cons 0 in 0.2 s, new stream in 0.5 s); off skips 1-connection logins
        self.plock = threading.Lock()      # guards proc, the stop flag and the cap lists; never held while calling the hub
        self.proc = None
        self.stuck_proc = None             # a killed download that hadn't exited when a TV asked (see Hub.job_held)
        self.stopped = threading.Event()
        self.fetches = []                  # times of recent downloads (daily cap)
        self.calls = []                    # times of recent provider API calls (daily cap)
        self.failures = {}                 # "<show>|<season>" -> failures in a row
        self.last = {"result": None, "at": 0}
        self.series_failed = {}            # login id -> when its series list last failed (asked again an hour later)
        self.why = None                    # why the last season ended without a match, when it wasn't the audio
        hub.job = self

    # called by the hub, under its lock ------------------------------------------------
    def allow(self):
        self.stopped.clear()

    def stop_now(self, timeout=3):
        """Kill the download (if any) and wait for it to exit (SIGKILL: milliseconds). Never waits on this thread.
        True when nothing is left running."""
        with self.plock:
            self.stopped.set()
            p = self.proc
        if p is None or p.poll() is not None:
            return True
        p.kill()
        try:
            p.wait(timeout=timeout)
            return True
        except subprocess.TimeoutExpired:
            self.stuck_proc = p  # the hub counts its login as busy until this exits
            return False

    def state(self):
        return {"on": True, "busy": self.hub.job_login is not None, "fetches_24h": len(self._recent(self.fetches)),
                "api_calls_24h": len(self._recent(self.calls)), "last": self.last.get("result"),
                "last_ago_s": (self.clock() - self.last["at"]) // 1000 if self.last["at"] else None}

    # the loop ---------------------------------------------------------------------------
    def run(self):
        fails = 0
        while True:
            self.sleep(next_sleep(fails))
            try:
                if self.once():
                    self.sleep(PAUSE_AFTER_S)
                fails = 0
            except Exception as e:  # never takes the hub down; no details that could hold a URL
                fails += 1
                self.last = {"result": "error " + type(e).__name__, "at": self.clock()}

    def _recent(self, times):
        """The last day's entries of [times] (fetches or calls), a copy. Under plock: admin status reads these from an
        HTTP thread while the job appends."""
        now = self.clock()
        with self.plock:
            times[:] = [t for t in times if now - t < 86_400_000]
            return list(times)

    def call_api(self, login, params):
        with self.plock:
            now = self.clock()
            if sum(1 for t in self.calls if now - t < 86_400_000) >= DAILY_API_CALLS:
                raise CapReached()
            self.calls.append(now)
        return self.fetch_api(login, params)

    def tried(self):
        with self.hub.lock:
            raw = self.hub.meta("intro_tried")
        try:
            d = json.loads(raw or "{}")
        except ValueError:
            return {}
        return d if isinstance(d, dict) else {}

    def mark_tried(self, target, episode=None):
        """A season that found nothing, or (with [episode]) one episode a scan didn't match: a week off."""
        with self.hub.lock:
            t = self.tried()
            k = "%s|%d" % (target["show"], target["season"])
            t[k if episode is None else "%s|%d" % (k, episode)] = self.clock()
            if len(t) > 500:
                t = dict(sorted(t.items(), key=lambda kv: _num(kv[1]))[-500:])
            self.hub.set_meta("intro_tried", json.dumps(t, separators=(",", ":")))

    def next_target(self):
        """(target, login id) for the newest season whose resume record came from a login in the pool, or None."""
        pool = {account_key(l.get("server") or "", l.get("username") or ""): l["id"] for l in self.hub.job_logins()}
        rows = [(k, v, t) for k, v, t in self.hub.job_records("p/") if "/resume/" in k]
        for target in scope(rows, self.hub.job_intro_keys(), self.tried(), self.clock()):
            if target["prov"] in pool:
                return target, pool[target["prov"]]
        return None

    def once(self):
        """One season, if there's work and the hub lends a login. True when it did something."""
        if not (self.ffmpeg and self.fpcalc):
            self.last = {"result": "needs ffmpeg and fpcalc", "at": self.clock()}
            return False
        mem = self.memory_max() if self.memory_max else None
        if mem is not None and mem < MIN_MEMORY:
            self.last = {"result": "memory limit too low (needs MemoryMax=256M)", "at": self.clock()}
            return False
        if len(self._recent(self.fetches)) + EPISODES > DAILY_FETCHES or len(self._recent(self.calls)) + 3 > DAILY_API_CALLS:
            return False
        if not self.hub.job_quiet(self.quiet_ms):
            return False  # don't even read the records while a TV streams or just did
        picked = self.next_target()
        if picked is None:
            return False
        target, login_id = picked
        if self.series_down(login_id):  # not a failure: no backoff, nothing counted against the season
            self.last = {"result": "series list unavailable", "at": self.clock()}
            return False
        login = self.hub.job_begin(self.quiet_ms, prefer=login_id)
        if login is None:
            return False
        if login["id"] != login_id:  # never the wrong provider's numbering
            self.hub.job_end()
            return False
        key = "%s|%d" % (target["show"], target["season"])
        self.why = None
        try:
            found = self.season(login, target)
        except Stopped:
            self.last = {"result": "gave way to a TV", "at": self.clock()}
            return True  # not marked tried: it runs again when the TVs are quiet
        except CapReached:
            self.last = {"result": "daily API cap reached", "at": self.clock()}
            return True
        except SeriesUnavailable:
            self.last = {"result": "series list unavailable", "at": self.clock()}
            return False
        except Exception:
            self.failures[key] = self.failures.get(key, 0) + 1
            if self.failures[key] >= MAX_FAILURES:
                self.failures.pop(key, None)
                self.mark_tried(target)
            raise
        finally:
            self.hub.job_end()
        self.failures.pop(key, None)
        if found is None:  # the login can't be used now (see season); nothing marked
            return True
        if found:
            self.hub.job_put_intros(found)  # never over a record that exists or that a viewer undid
        if not found:
            self.mark_tried(target)
        elif episode_key(target["show"], target["season"], target["episode"]) not in found:
            self.mark_tried(target, target["episode"])
        self.last = {"result": "matched %d" % len(found) if found else (self.why or "no match"), "at": self.clock()}
        return True

    def check(self):
        if self.stopped.is_set():
            raise Stopped()

    def series_down(self, login_id):
        when = self.series_failed.get(login_id)
        return when is not None and self.clock() - when < SERIES_FAILED_MS

    def series_id(self, login, target):
        """The provider's series id for [target], matched while get_series streams by: only rows carrying the show's
        TMDB id or title are kept (at most SERIES_ROW_CAP), never the provider's whole list."""
        if self.series_down(login["id"]):
            raise SeriesUnavailable()
        tm, want = wanted(target)
        by_tmdb, named = None, []
        try:
            for r in self.call_api(login, {"action": "get_series"}) or []:
                c = compact_series(r)
                if c and tm and c[2] == tm:
                    by_tmdb = c
                    break  # a TMDB match settles it: stop reading the list
                if c and want and c[1] == want and len(named) < SERIES_ROW_CAP:
                    named.append(c)
                self.check()
        except (Stopped, CapReached):
            raise
        except Exception:
            self.series_failed[login["id"]] = self.clock()
            raise
        self.series_failed.pop(login["id"], None)
        return by_tmdb[0] if by_tmdb else match_series(named, target)

    def season(self, login, target):
        """{episode key: (start_ms, end_ms)} for the target's season, using [login]; None when the login can't be used
        now. Raises Stopped when a TV asks."""
        mine = login
        self.check()
        maxc, active = connections(self.call_api(mine, {}))
        if maxc < 1 or (maxc == 1 and not self.allow_single):
            self.why = "skipped a one-connection login" if maxc == 1 else "skipped a login with an unreadable limit"
            return {}  # marked tried: a week before it's looked at again
        if active > 0:
            self.last = {"result": "login in use outside Cats Eye", "at": self.clock()}
            return None
        self.check()
        sid = self.series_id(mine, target)
        self.check()
        if not sid:
            return {}
        info = self.call_api(mine, {"action": "get_series_info", "series_id": sid})
        self.check()
        eps = pick_episodes(info if isinstance(info, dict) else {}, target["season"], target["episode"])
        del info
        if len(eps) < 2:
            return {}
        fps = {}
        work = tempfile.mkdtemp(prefix="catseye-intro-")  # one folder per season; each episode's files go at once
        try:
            os.chmod(work, 0o700)
            for num, stream_id, ext in eps:
                self.check()
                fps[num] = self.fingerprint(mine, stream_id, ext, work)
        finally:
            shutil.rmtree(work, ignore_errors=True)
        got = catseye_intros.intros_for({n: f for n, f in fps.items() if f})
        return {episode_key(target["show"], target["season"], n): (int(a * 1000), int(b * 1000)) for n, (a, b) in got.items()}

    def fingerprint(self, login, stream_id, ext, work):
        lst, wav = os.path.join(work, "in.txt"), os.path.join(work, "a.wav")
        url = episode_url(login, stream_id, ext)  # ValueError for a server that isn't http(s), before any file exists
        fd = os.open(lst, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "w") as f:
            q = lambda v: "'%s'" % v.replace("'", "'\\''")
            # Certificate checks for the episode URL (it holds the password): ffmpeg before 8.0 doesn't verify by
            # default, and the concat demuxer doesn't pass command-line protocol options to the file it opens, so
            # they go in the list as per-file options (proved by test_an_https_episode_is_refused_without_a_trusted_
            # certificate). Harmless for http, and they still apply if an http URL redirects to https.
            f.write("file %s\noption tls_verify 1\n" % q(url))
            if self.ca_file:
                f.write("option ca_file %s\n" % q(self.ca_file))
        try:
            with self.plock:
                if self.stopped.is_set():
                    raise Stopped()
                proc = self.proc = subprocess.Popen(ffmpeg_cmd(self.ffmpeg, lst, self.seconds, wav), stdin=subprocess.DEVNULL,
                                                    stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                self.fetches.append(self.clock())
            try:
                proc.wait(timeout=self.seconds + FFMPEG_EXTRA_S)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait()
            rc = proc.returncode
            with self.plock:
                self.proc = None
            self.check()
            if rc != 0 or not os.path.exists(wav):
                return []
            try:
                return catseye_intros.fingerprint(wav, self.seconds, fpcalc=self.fpcalc)
            except (subprocess.SubprocessError, ValueError, OSError):
                return []
        finally:  # both files go on every path: a stop, a failed download, a failed fingerprint
            with self.plock:
                self.proc = None
            for f in (lst, wav):
                try:
                    os.unlink(f)
                except FileNotFoundError:
                    pass
