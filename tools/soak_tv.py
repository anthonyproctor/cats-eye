#!/usr/bin/env python3
"""
TV soak on an EMULATOR (it refuses anything else): watch a movie with the hub going away and coming back, zap
live channels, then run the screen saver, while sampling the app's health. Read-only toward the household: it
only ever talks to an emulator serial and, optionally, a local test hub it starts and stops itself.

    python3 tools/soak_tv.py --serial emulator-5580 --minutes 20 [--hub-db D --hub-key K --hub-port 8798] [--plant TEXT ...]

Before running: the debug build is installed on the emulator and signed in to a demo catalog; for the hub phase,
the emulator is paired with a test hub on this machine (10.0.2.2:PORT from the emulator) whose files are given.
It relaunches the app at the start of each phase (key paths: the Cinema layout or a 1.17 Look). Phases (share of --minutes): VOD 50% (the hub is killed every 1/5 of the phase and restarted 20 s later), live
zapping 30% (a channel change every 30 s), screen saver 20%.
With --hub-admin (an admin.json for that test hub), the tool makes sure the hub's pool holds a demo-server login
(--demo-server, default demo-public) so playback really leases from the hub, waits out the 45 s lease TTL between
phases (a force-stopped app can't release). The zap phase starts on a category row (checked by focus) and reads the
channel overlay's "N of M" after each zap: a zap phase where the channel never changes fails.
At the start and end of the VOD and zap phases it checks that Cats Eye is the resumed activity and is playing (its
player started in `dumpsys audio`, no "Reconnecting" on screen); a phase that isn't fails. --demo-server must be a
name the debug build plays offline (demo, stress, demo-public) and is stored bare, exactly as DemoMode matches it.
Fails on: an app crash, Java heap growth over 10 MB after warm-up, a thread count that keeps climbing, the image
cache over its 160 MB budget, or any --plant string (a planted password or username) in logcat.
Reports gfxinfo jank as a number (the emulator's own frame timing is noisy, so it's reported, not judged).
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time

ADB = os.path.expanduser("~/Library/Android/sdk/platform-tools/adb")
PKG = "me.proctor.shieldplayer"
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from a11y_check import emulator_only  # noqa: E402  (the same refusal: emulator serials only)

EMULATOR_SERIAL = re.compile(r"^emulator-(\d+)$", re.ASCII)
# The server names the debug build's DemoMode.isDemo() accepts (app/src/debug/.../DemoMode.kt: SERVER, STRESS,
# PUBLIC). It compares the bare, trimmed, lowercased name, so "http://demo-public" (what `catseye logins add` saves)
# isn't a demo login: a leased login has to carry exactly one of these.
DEMO_SERVERS = ("demo", "stress", "demo-public")


def demo_server(raw):
    """The exact server string to store for a demo login: scheme, slashes and case taken off, then it must be one of
    DEMO_SERVERS. Anything else is refused, because the TV would try it as a real host and sit on Reconnecting."""
    s = (raw or "").strip().lower()
    s = re.sub(r"^[a-z][a-z0-9+.-]*://", "", s).strip("/")
    if s not in DEMO_SERVERS:
        sys.exit("Refusing: --demo-server must be one the debug build plays offline (%s), not %r." % (", ".join(DEMO_SERVERS), raw))
    return s


_RESUMED = re.compile(r"(?:mResumedActivity|topResumedActivity|ResumedActivity)[:=]\s*ActivityRecord\{\S+ \S+ ([\w.]+)/")


def resumed_package(dumpsys_activities):
    """The package of the resumed (front) activity in `dumpsys activity activities`, or None."""
    m = _RESUMED.search(dumpsys_activities or "")
    return m.group(1) if m else None


def audio_started(dumpsys_audio, pid):
    """True when `dumpsys audio` lists a player owned by [pid] in state started (the app's player is producing sound).
    Cats Eye has no MediaSession, so this is the system's own record that it's playing."""
    if not pid:
        return False
    for line in (dumpsys_audio or "").splitlines():
        if "AudioPlaybackConfiguration" in line and re.search(r"u/pid:\d+/%s\b" % re.escape(str(pid)), line) and "state:started" in line:
            return True
    return False


def hero_has_episodes(ui_xml):
    """True when a uiautomator dump shows an Episodes button (a show in a Look's hero)."""
    return bool(re.search(r'(?:text|content-desc)="Episodes"', ui_xml or ""))


def one_channel_list(position):
    """True when the live overlay reads "N of 1" (a one-card row such as Recently Watched: zapping can't change it)."""
    m = re.fullmatch(r"\d+ of (\d+)", position or "")
    return bool(m) and m.group(1) == "1"


def next_card_up(ui_xml):
    """True when a uiautomator dump shows the VOD player's Next Episode card (its focused "Play now" countdown)."""
    return bool(re.search(r'(?:text|content-desc)="NEXT EPISODE"', ui_xml or "")) and "Play now" in (ui_xml or "")


def overlay_position(ui_xml):
    """The "N of M" from a uiautomator dump of the live overlay, or None. With more than one profile the line reads
    "2 of 6  ·  Profile: Me", so the position is matched at the start of the text, not as the whole text."""
    m = re.search(r'text="(\d+ of \d+)(?:"|\s)', ui_xml or "")
    return m.group(1) if m else None


def launcher_component(resolve_out):
    """The component from `cmd package resolve-activity --brief` (its last line, pkg/activity), or None."""
    lines = [l.strip() for l in (resolve_out or "").splitlines() if l.strip()]
    return lines[-1] if lines and re.fullmatch(r"[\w.]+/[\w.$]+", lines[-1]) else None


def emulator_serial(raw):
    """Returns a serial safe to hand to adb. The --serial value must match ^emulator-\\d+$ (the whole string, no
    trailing newline), and the serial returned is adb's own entry for that running emulator, so the command-line text
    itself never reaches an adb argv. Anything else is refused."""
    m = EMULATOR_SERIAL.match(raw or "")
    if not m or m.end() != len(raw):
        sys.exit("Refusing: --serial must name an emulator (emulator-NNNN). This tool never runs on a household TV.")
    listed = subprocess.run([ADB, "devices"], capture_output=True, text=True).stdout.splitlines()[1:]
    attached = [f[0] for f in (l.split() for l in listed) if len(f) == 2 and f[1] == "device" and EMULATOR_SERIAL.match(f[0])]
    for known in attached:
        if known == m.group(0):
            return known
    sys.exit("Refusing: adb doesn't list %s as a running emulator." % m.group(0))


class Tv:
    def __init__(self, serial):
        self.s = serial

    def sh(self, *args, timeout=30):
        return subprocess.run([ADB, "-s", self.s, "shell"] + list(args), capture_output=True, text=True, timeout=timeout).stdout

    def key(self, *codes, gap=0.6):
        for c in codes:
            self.sh("input", "keyevent", str(c))
            time.sleep(gap)

    def launch(self, tries=3, wait=6):
        """Starts Cats Eye and checks it's in front. On a freshly wiped emulator the TV launcher restarts after a
        force-stop and opens its own onboarding dialog ("Buy and rent movies") over the app a moment later, so a
        launch that didn't end in front is started again, up to [tries] times. Returns whether Cats Eye is in front."""
        comp = launcher_component(self.sh("cmd", "package", "resolve-activity", "--brief", "-c", "android.intent.category.LEANBACK_LAUNCHER", PKG))
        for _ in range(tries):
            if comp and comp.startswith(PKG + "/"):
                self.sh("am", "start", "-W", "-n", comp)
            else:
                self.sh("monkey", "-p", PKG, "-c", "android.intent.category.LEANBACK_LAUNCHER", "1")
            time.sleep(wait)
            if self.front() == PKG:
                return True
        return False

    def front(self):
        return resumed_package(self.sh("dumpsys", "activity", "activities"))

    def playback(self, tries=8, gap=2.0):
        """{"front": package, "playing": bool, "reconnecting": bool}: Cats Eye in front, its player started (dumpsys
        audio) and no "Reconnecting" on screen. Tries for a while, since a stream can take a few seconds to start."""
        st, pressed_next = {}, False
        for i in range(tries):
            front, pid = self.front(), self.pid()
            self.sh("uiautomator", "dump", "/sdcard/ui.xml")
            ui = self.sh("cat", "/sdcard/ui.xml")
            reconnecting = "Reconnecting" in ui
            st = {"front": front, "playing": front == PKG and audio_started(self.sh("dumpsys", "audio"), pid) and not reconnecting,
                  "reconnecting": reconnecting}
            if st["playing"]:
                break
            if front == PKG and not pressed_next and next_card_up(ui):
                # Between episodes the Next Episode card counts down with Play now focused: that's autoplay, not a
                # stop. Press Play now once and read again.
                self.key(23, gap=3)
                pressed_next = st["next_card"] = True
            if i < tries - 1:
                time.sleep(gap)
        return st

    def relaunch(self):
        self.sh("am", "force-stop", PKG)
        self.launch()
        time.sleep(4)

    def pid(self):
        return self.sh("pidof", PKG).strip()

    def sample(self):
        pid = self.pid()
        if not pid:
            return {"pid": None}
        mem = self.sh("dumpsys", "meminfo", PKG)
        java = re.search(r"Java Heap:\s+(\d+)", mem)
        total = re.search(r"TOTAL PSS:\s+(\d+)", mem) or re.search(r"TOTAL:\s+(\d+)", mem)
        th = re.search(r"Threads:\s+(\d+)", self.sh("cat", "/proc/%s/status" % pid))
        img = self.sh("run-as", PKG, "du", "-sk", "cache/img").split()
        return {"pid": pid, "java_kb": int(java.group(1)) if java else None, "pss_kb": int(total.group(1)) if total else None,
                "threads": int(th.group(1)) if th else None, "img_kb": int(img[0]) if img and img[0].isdigit() else 0}

    def focused(self):
        """The label of the focused node (uiautomator), or ""."""
        import xml.etree.ElementTree as ET
        self.sh("uiautomator", "dump", "/sdcard/ui.xml")
        try:
            root = ET.fromstring(self.sh("cat", "/sdcard/ui.xml"))
        except ET.ParseError:
            return ""
        for n in root.iter("node"):
            if n.get("focused") == "true":
                return " | ".join(x for c in n.iter() for x in (c.get("content-desc"), c.get("text")) if x)
        return ""

    NAV = ("Home", "Live", "Movies", "Shows", "Sports", "Guide")

    def to_nav(self):
        """Into the nav: Up to the top tabs (Glass, Cinematic, Clean pills), else Left for a side menu or rail
        (Cinema, Hub, Library rail). Up goes first: Left at the start of a row opens the row jump list in the top-tab
        layouts. Returns the key that moves along the nav (Right or Down), or None. Checked by focus."""
        for keys, along in (((19, 19, 19), 22), ((21,), 20)):
            self.key(*keys, gap=0.8)
            if self.focused().startswith(self.NAV):
                return along
        return None

    # Review 1.32: since 1.31 Live opens on the Leagues row, with Your Teams, Coming Up, Sports on Now and Recently
    # Watched around it, so Channel 1's row can be 5 or more rows down. Bounded, and every step is checked by focus.
    ROWS_TO_CHANNEL = 12
    NAV_STEPS = 8

    def to_live_tab(self, along):
        """From the nav, along it to Live, then back the other way if Live wasn't ahead (1.22.2's top tabs run Home,
        Movies, Shows, Live; a side menu may list Live before or after). True when focus is on Live. Checked by focus."""
        back = 19 if along == 20 else 21
        for step in (along, back):
            for _ in range(self.NAV_STEPS):
                f = self.focused()
                if f.startswith("Live"):
                    return True
                if not f.startswith(self.NAV):
                    break  # walked off the nav: try the other way
                self.key(step, gap=0.6)
            if self.focused().startswith("Live"):
                return True
        return False

    def start_live(self):
        """Nav Live, then OK on the first channel card (side menu, rail or top tabs). Checked by focus, not assumed."""
        self.relaunch()
        for _ in range(3):
            along = self.to_nav()
            if along is None or not self.to_live_tab(along):
                continue
            self.key(23, gap=3)
            # Down past the card rows (Leagues, Coming Up, Sports on Now) to a category row whose first card is
            # Channel 1, not the one-card Recently Watched row.
            for _ in range(self.ROWS_TO_CHANNEL):
                if self.focused().startswith("Channel 1:"):
                    self.key(23, gap=2)
                    if not one_channel_list(self.channel_position()):
                        time.sleep(2)
                        return True
                    self.key(4, gap=2)  # that was Recently Watched (a list of one): back to the rows, next row down
                self.key(20, gap=1)
            return False
        return False

    def start_vod(self):
        """Cinema layout: a fresh launch focuses Featured; OK opens the show, OK on Play/Resume starts it. 1.17 Looks:
        a fresh launch focuses the hero's Play/Resume (Cinematic, Library rail) or the first Continue Watching card
        (Clean pills), and OK there plays straight away. Checked by focus, not assumed: Back on Home now opens
        "Leave Cats Eye?", so blind Back presses can exit the app."""
        self.relaunch()
        for _ in range(3):
            f = self.focused()
            if f.startswith("Featured"):
                self.key(23, gap=3)
                if self.focused().startswith(("Play", "Resume")):
                    self.key(23, gap=4)
                    return True
                return False
            if f.startswith(("Play", "Resume")) or "% watched" in f:  # a Look's hero, or a Continue Watching card
                # 1.32 (1.34 and 1.35 soaks): never resume from here. The hero can be a 3-minute movie (1.22 pinned it)
                # and Continue Watching can resume a show a few short demo episodes from its end, which runs out
                # inside the phase. A show from its first episode always outlasts it.
                return self.start_show_from_tab()
            if f.startswith(("Stay", "Leave")):
                self.key(4, gap=1)  # close the exit prompt, never answer it
            else:
                self.key(22, gap=1)  # from the side menu, Right lands on the first row
        return False

    ROWS_TO_SHOW = 4
    SEASON_STEPS = 6

    def start_show_from_tab(self):
        """Nav Shows, a show card (Down past Continue Watching, never resuming it), OK, then Season 1, Episode 1 from
        the show page's episode list, OK. A demo show has at least six 3-minute episodes, and they play on one after
        another, so playback outlasts the VOD phase. Checked by focus at each step; never presses OK elsewhere."""
        along = self.to_nav()
        if along is None:
            return False
        for _ in range(self.NAV_STEPS):
            f = self.focused()
            if f.startswith("Shows"):
                break
            if not f.startswith(self.NAV):
                return False
            self.key(along, gap=0.6)
        else:
            return False
        self.key(23, gap=3)
        for _ in range(self.ROWS_TO_SHOW):  # Shows opens on Continue Watching once a show was played: go below it
            if self.focused().startswith("Show:"):
                break
            self.key(20, gap=1.2)
        else:
            return False
        self.key(23, gap=4)
        if not self.focused().startswith(("Play", "Resume")):
            return False
        self.key(20, gap=1.2)  # the season pills
        for _ in range(self.SEASON_STEPS):
            f = self.focused()
            if f.startswith("Season 1,") or f == "Season 1" or f.startswith("Season 1 "):
                break
            if not f.startswith("Season"):
                return False
            self.key(21, gap=1.0)
        else:
            return False
        self.key(23, gap=1.5)  # choose Season 1 (focus may already have chosen it)
        self.key(20, gap=1.5)  # its episodes, starting at Episode 1
        if not self.focused().startswith("Episode 1:"):
            return False
        self.key(23, gap=4)
        return True

    def hero_is_show(self):
        """The Look's hero shows a show (it has an Episodes button), not a movie. The demo movies are 3-minute clips,
        so a VOD phase started on a movie stops playing long before the phase ends; a show plays on episode after
        episode."""
        self.sh("uiautomator", "dump", "/sdcard/ui.xml")
        return hero_has_episodes(self.sh("cat", "/sdcard/ui.xml"))

    def wait_for_show_hero(self, tries=14, gap=5):
        """The hero rotates after 10 s of rest: wait (no key presses) until it shows a show, at most tries x gap s."""
        for _ in range(tries):
            if self.hero_is_show():
                return True
            time.sleep(gap)
        return False

    def channel_position(self):
        """The live overlay's "N of M" (shown for a few seconds after a zap), or None."""
        self.sh("uiautomator", "dump", "/sdcard/ui.xml")
        return overlay_position(self.sh("cat", "/sdcard/ui.xml"))

    def jank(self):
        g = self.sh("dumpsys", "gfxinfo", PKG)
        frames = re.search(r"Total frames rendered:\s+(\d+)", g)
        janky = re.search(r"Janky frames:\s+(\d+)\s+\(([\d.]+)%\)", g)
        return {"frames": int(frames.group(1)) if frames else 0, "janky_pct": float(janky.group(2)) if janky else None}


LEASE_TTL_S = 45


class Hub:
    """The local test hub the emulator is paired with (optional)."""

    def __init__(self, db, key, port, admin=None):
        self.admin = None
        if admin:
            sys.path.insert(0, os.path.join(HERE, "..", "hub"))
            import catseye_cli  # noqa: E402
            with open(admin) as fh:
                cfg = json.load(fh)
            if not cfg.get("box_pub"):
                # Protocol 3 seals login writes to the hub key pinned at pairing; without it add_login always fails.
                sys.exit("Refusing: %s has no hub key (box_pub). Pair the admin CLI again with `catseye_hub.py code --admin`." % admin)
            self.admin = catseye_cli.Hub("http://127.0.0.1:%d" % port, cfg["secret"], cfg["device_id"], cfg["box_pub"])
        self.args = [sys.executable, os.path.join(HERE, "..", "hub", "catseye_hub.py"), "serve", "--db", db, "--key-file", key,
                     "--port", str(port), "--bind", "127.0.0.1"] if db else None
        self.p = None

    def up(self):
        if self.args and (self.p is None or self.p.poll() is not None):
            # Stop whatever already serves that port (a hub started by hand), then serve it from here.
            subprocess.run(["pkill", "-f", "catseye_hub.py serve --db %s" % self.args[4]], capture_output=True)
            time.sleep(1)
            self.p = subprocess.Popen(self.args, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    def ensure_demo_login(self, server, password):
        """A demo-server login in the pool, so the TV leases it and playback runs (planted password, never real).
        Stored through the hub API exactly as demo_server() gives it (bare, e.g. "demo-public"), not through
        `catseye logins add`, which would save "http://demo-public" and the TV wouldn't treat it as a demo."""
        if not self.admin:
            return False
        server = demo_server(server)
        for _ in range(20):
            try:
                logins = [l for l in self.admin.secrets().get("logins") or [] if isinstance(l, dict)]
                # Leases take the first free login: anything else in the test pool would be leased instead.
                for l in logins:
                    if l.get("server") != server:
                        self.admin.remove_login(l["id"])
                if not any(l.get("server") == server for l in logins):
                    self.admin.add_login({"label": "Demo", "server": server, "username": "demo", "password": password})
                stored = [l.get("server") for l in self.admin.secrets().get("logins") or [] if isinstance(l, dict)]
                return stored == [server]  # read back: the only login, and exactly the demo name
            except Exception:
                time.sleep(1)
        return False

    def now_playing(self):
        """Titles the hub's devices report (screen and title), or None without an admin."""
        if not self.admin:
            return None
        try:
            st = self.admin.call("GET", "/v1/admin/status")
            return sorted("%s|%s" % ((d.get("now") or {}).get("screen"), (d.get("now") or {}).get("title")) for d in st["devices"] if d.get("now"))
        except Exception:
            return None

    def leases(self):
        if not self.admin:
            return None
        try:
            return len(self.admin.call("GET", "/v1/admin/status")["leases"])
        except Exception:
            return None

    def down(self):
        if self.p and self.p.poll() is None:
            self.p.terminate()
            self.p.wait(timeout=10)


def playback_fails(checks):
    """One failure line per check where Cats Eye wasn't in front or wasn't playing."""
    out = []
    for name, st in checks.items():
        if st.get("front") != PKG:
            out.append("%s: Cats Eye wasn't in front (%s was)" % (name, st.get("front") or "nothing"))
        elif not st.get("playing"):
            out.append("%s: Cats Eye was in front but not playing%s" % (name, " (Reconnecting)" if st.get("reconnecting") else ""))
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--serial", required=True)
    ap.add_argument("--minutes", type=float, default=20)
    ap.add_argument("--hub-db"); ap.add_argument("--hub-key"); ap.add_argument("--hub-port", type=int, default=8798)
    ap.add_argument("--hub-admin", help="admin.json for the test hub (adds the demo login, checks leases and zaps)")
    ap.add_argument("--demo-server", default="demo-public")
    ap.add_argument("--shots", help="a folder for one screenshot per phase (emulator screens only)")
    ap.add_argument("--plant", action="append", default=[], help="a string that must never reach logcat (for example a planted password)")
    a = ap.parse_args()
    a.demo_server = demo_server(a.demo_server)
    serial = emulator_serial(a.serial)
    emulator_only(serial)
    soak(serial, a)


def soak(serial, a):
    """Runs the soak on a serial that emulator_serial() and emulator_only() have already checked."""
    tv, hub = Tv(serial), Hub(a.hub_db, a.hub_key, a.hub_port, a.hub_admin)
    demo_pw = "SoakPlanted-" + os.urandom(4).hex()
    a.plant.append(demo_pw)
    subprocess.run([ADB, "-s", serial, "logcat", "-c"], capture_output=True)
    subprocess.run([ADB, "-s", serial, "logcat", "-b", "crash", "-c"], capture_output=True)
    hub.up()
    demo_ok = hub.ensure_demo_login(a.demo_server, demo_pw) if hub.admin else None
    tv.launch()
    start_pid = tv.pid()
    total = a.minutes * 60
    samples, events = [], []
    t0 = time.time()

    def shot(name):
        if a.shots:
            os.makedirs(a.shots, exist_ok=True)
            with open(os.path.join(a.shots, name), "wb") as f:
                f.write(subprocess.run([ADB, "-s", serial, "exec-out", "screencap", "-p"], capture_output=True).stdout)

    def tick(phase):
        s = tv.sample(); s.update(t=int(time.time() - t0), phase=phase)
        samples.append(s)
        print(json.dumps(s), flush=True)

    # ---- VOD with the hub going away (Home: OK on Featured opens it, OK on Play starts it)
    vod_end = t0 + total * 0.5
    vod_ok = tv.start_vod()
    time.sleep(6); shot("soak-1-vod.png")
    checks = {"vod_start": tv.playback()}
    events.append("vod started" if checks["vod_start"]["playing"] else "vod: not playing (%s in front)" % checks["vod_start"]["front"])
    kill_every = max(60, total * 0.5 / 5)
    next_kill = time.time() + kill_every
    while time.time() < vod_end:
        time.sleep(30)
        tick("vod")
        if hub.args and time.time() >= next_kill:
            hub.down(); events.append("hub killed at %ds" % (time.time() - t0))
            time.sleep(20)
            hub.up(); events.append("hub back at %ds" % (time.time() - t0))
            next_kill += kill_every
    checks["vod_end"] = tv.playback()
    lease_samples = []
    lease_samples.append(("vod", hub.leases()))
    # ---- live zapping. A force-stopped app can't release its lease: wait out the TTL so the live phase can lease.
    tv.sh("am", "force-stop", PKG)
    if hub.admin:
        time.sleep(LEASE_TTL_S + 5)
    live_ok = tv.start_live()
    time.sleep(4); shot("soak-2-live.png")
    checks["zap_start"] = tv.playback()
    events.append("zapping started" if live_ok else "zapping: couldn't reach a live channel")
    zap_end = t0 + total * 0.8
    n = 0
    titles = []
    while time.time() < zap_end:
        time.sleep(30)
        tv.key(166 if n % 4 != 3 else 167, gap=0.2)  # channel up, now and then down
        pos = tv.channel_position()  # read from the TV's own overlay: the hub's now-playing isn't updated on zaps
        n += 1
        tick("zap")
        if pos:
            titles.append(pos)
    checks["zap_end"] = tv.playback()
    lease_samples.append(("zap", hub.leases()))
    tv.sh("am", "force-stop", PKG)
    if hub.admin:
        time.sleep(LEASE_TTL_S + 5)
        tv.launch()
    # ---- screen saver
    tv.key(4, 4, gap=1)
    tv.sh("settings", "put", "secure", "screensaver_components", "%s/.CatsEyeDream" % PKG)
    tv.sh("settings", "put", "secure", "screensaver_enabled", "1")
    tv.sh("service", "call", "dreams", "1")  # IDreamManager.dream(): start the chosen screen saver now
    time.sleep(3)
    dreaming = "CatsEyeDream" in next((l for l in tv.sh("dumpsys", "dreams").splitlines() if "mCurrentDream=" in l), "")
    shot("soak-3-dream.png")
    events.append("screen saver %s" % ("running" if dreaming else "did not start on this emulator"))
    while time.time() < t0 + total:
        time.sleep(30)
        tick("dream")
        if not dreaming:
            continue
        if "CatsEyeDream" not in next((l for l in tv.sh("dumpsys", "dreams").splitlines() if "mCurrentDream=" in l), ""):
            tv.sh("service", "call", "dreams", "1")  # the emulator ends dreams on its own sometimes; start it again
    tv.key(4, gap=1)
    hub.down()
    jank = tv.jank()
    crashes = subprocess.run([ADB, "-s", serial, "logcat", "-b", "crash", "-d"], capture_output=True, text=True).stdout
    log = subprocess.run([ADB, "-s", serial, "logcat", "-d"], capture_output=True, text=True).stdout
    leaks = [p for p in a.plant if p and p in log]
    pids = {s["pid"] for s in samples if s.get("pid")}
    warm = [s for s in samples if s["t"] >= 120 and s.get("java_kb")]
    vod = [s for s in warm if s["phase"] == "vod"]
    growth = ((vod[-1]["java_kb"] - vod[0]["java_kb"]) / 1024) if len(vod) >= 2 else 0.0
    ths = [s["threads"] for s in warm if s.get("threads")]
    climbing = len(ths) >= 6 and all(ths[i] < ths[i + 1] for i in range(len(ths) - 4, len(ths) - 1)) and ths[-1] - ths[0] > 15
    img_max = max((s.get("img_kb") or 0) for s in samples) if samples else 0
    result = {
        "minutes": a.minutes, "events": events, "samples": len(samples),
        # The tool relaunches the app per phase on purpose; a second pid within one phase is a crash.
        "crashed": bool(PKG in crashes) or any(len({x["pid"] for x in samples if x.get("pid") and x["phase"] == ph}) > 1 for ph in ("vod", "zap", "dream")),
        "java_heap_growth_mb_vod": round(growth, 1), "java_heap_mb_range": [round(min(s["java_kb"] for s in warm) / 1024, 1), round(max(s["java_kb"] for s in warm) / 1024, 1)] if warm else None,
        "threads_first_last": [ths[0], ths[-1]] if ths else None, "threads_climbing": climbing,
        "pss_mb_max": round(max((s.get("pss_kb") or 0) for s in samples) / 1024, 1) if samples else None,
        "img_cache_mb_max": round(img_max / 1024, 1), "jank": jank,
        "planted_strings_in_logcat": len(leaks), "planted_checked": len(a.plant),
        "hub_demo_login": demo_ok, "hub_leases_at_phase_end": lease_samples,
        "zap_distinct_channels": len(set(titles)), "zap_positions": titles, "playback_checks": checks,
    }
    fails = []
    if result["crashed"]: fails.append("the app crashed or restarted")
    if growth > 10: fails.append("Java heap grew %.1f MB during VOD" % growth)
    if climbing: fails.append("thread count keeps climbing")
    if img_max > 160 * 1024: fails.append("image cache over budget")
    if leaks: fails.append("%d planted string(s) in logcat" % len(leaks))
    if hub.admin and demo_ok is False: fails.append("couldn't put the demo login in the test hub")
    if not vod_ok: fails.append("couldn't start the VOD phase from Featured")
    if not live_ok: fails.append("couldn't start live playback for the zap phase")
    if len(set(titles)) < 2: fails.append("live zapping never changed the channel")
    fails += playback_fails(checks)
    result["result"] = "FAIL: " + "; ".join(fails) if fails else "PASS"
    print(json.dumps(result, indent=1))
    sys.exit(1 if fails else 0)


if __name__ == "__main__":
    main()
