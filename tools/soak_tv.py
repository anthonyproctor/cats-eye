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

1.36 --multiview: instead of the three phases, two games side by side for the whole run (debug build, demo-public, the
debug stand-in lease file `files/mv_demo_lease`, since an emulator here has no paired hub). Plan (multiview_plan):
warm-up past the 30 s spoiler delay, 20 swaps (Play/Pause) at 1 s with the tiles, 20 at 5 s with the companion open,
20 at 30 s (10 open, 10 closed), then the companion toggled each minute. Read from the app's CatsEyeMv log lines
(timings and counts only): swap-to-drawn per swap, holds after a swap, ESPN calls, slots held. Fails on: a crash, a
swap not drawn, swap p95 over 500 ms, any "Holding" after a swap on a warm tile, an ESPN burst during the 1 s swaps,
two games collapsing on their own, PSS climbing more than 1 MB a minute after the first 2 minutes, slots left held
after leaving the player, or a planted string in logcat. --dry-run prints the plan and exits without touching the TV.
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


def zap_positions(start, zapped):
    """Every "N of M" the zap phase saw: where it started (read as start_live tuned Channel 1) and then each zap's.
    Without the start, a run needed two zaps that both caught the overlay on different channels, and with one zap
    every 30 s and the overlay up only a few seconds that took about 7 minutes; now one zap that lands is enough."""
    return ([start] if start else []) + [p for p in zapped if p]


def zap_changed(positions):
    """True when the zap phase saw at least two different channels (the starting one counts)."""
    return len(set(positions)) >= 2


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


# ---- 1.37 --preview: the release build's "Look around first", with the network watched from outside the app.
MDNS_UID = 1020  # AID_MDNSR: Android's mdnsd, which sends NSD's multicast for any app (a UID capture of the app misses it)


def uid_bytes(netstats_detail, uid):
    """Total rx+tx bytes for [uid] in `dumpsys netstats detail`'s "UID stats" section (every set, tag 0)."""
    return sum(uid_rx_tx(netstats_detail, uid))


def uid_rx_tx(netstats_detail, uid):
    """(rx, tx) bytes for [uid], as [uid_bytes] reads them. Second re-check S2: judged apart, against the capture's
    ingress and egress on the old process's sockets."""
    rx, tx, mine, section = 0, 0, False, False
    for line in netstats_detail.splitlines():
        t = line.strip()
        if t.startswith("UID stats:"):
            section = True
            continue
        if section and t.startswith(("UID tag stats:", "Xt stats:", "Dev stats:")):
            break
        if not section:
            continue
        if t.startswith("ident="):
            m = re.search(r"\buid=(-?\d+) set=\S+ tag=(\S+)", t)
            mine = bool(m) and int(m.group(1)) == uid and m.group(2) == "0x0"
        elif mine and t.startswith("st="):
            rb = re.search(r"\brb=(\d+)", t); tb = re.search(r"\btb=(\d+)", t)
            rx += int(rb.group(1)) if rb else 0
            tx += int(tb.group(1)) if tb else 0
    return rx, tx


def pcap_packets(data, since=0.0, until=float("inf")):
    """(time, proto, src port, dst port, payload) for each IPv4 or IPv6 UDP/TCP packet in a classic pcap (the
    emulator's -tcpdump file: Ethernet frames), between [since] and [until] (epoch seconds)."""
    import struct
    out = []
    if len(data) < 24:
        return out
    magic = data[:4]
    endian = "<" if magic in (b"\xd4\xc3\xb2\xa1", b"\x4d\x3c\xb2\xa1") else ">"
    nano = magic in (b"\x4d\x3c\xb2\xa1", b"\xa1\xb2\x3c\x4d")
    i = 24
    while i + 16 <= len(data):
        ts, frac, incl, _ = struct.unpack(endian + "IIII", data[i:i + 16])
        pkt = data[i + 16:i + 16 + incl]
        i += 16 + incl
        t = ts + frac / (1e9 if nano else 1e6)
        if t < since or t > until or len(pkt) < 14:
            continue
        etype = struct.unpack(">H", pkt[12:14])[0]
        if etype == 0x0800 and len(pkt) >= 34:
            ihl = (pkt[14] & 0x0F) * 4
            proto, l4 = pkt[23], pkt[14 + ihl:]
        elif etype == 0x86DD and len(pkt) >= 54:
            proto, l4 = pkt[20], pkt[54:]
        else:
            continue
        if proto in (6, 17) and len(l4) >= 8:
            sp, dp = struct.unpack(">HH", l4[:4])
            out.append((t, "udp" if proto == 17 else "tcp", sp, dp, l4[8:] if proto == 17 else b""))
    return out


def pcap_clock_offset(data, mtime):
    """Seconds to subtract from the emulator capture's timestamps to get host epoch time. The emulator stamps packets
    with local time as if it were UTC (7 hours ahead in Denver), so the offset is read from the last packet against
    the file's modification time, rounded to the nearest half hour."""
    import struct
    if len(data) < 40:
        return 0
    endian = "<" if data[:4] in (b"\xd4\xc3\xb2\xa1", b"\x4d\x3c\xb2\xa1") else ">"
    i, last = 24, None
    while i + 16 <= len(data):
        ts, _, incl, _ = struct.unpack(endian + "IIII", data[i:i + 16])
        last = ts
        i += 16 + incl
    return 0 if last is None else round((last - mtime) / 1800) * 1800


# The capture's clock ran about 5 s behind the host's in the 1.37 soak. Second opinion #3: the start of a preview
# window is never trimmed (its first seconds are the preview process starting up, the likeliest time for a leak): a
# window opens before OK is pressed on "Look around first" and reaches back PCAP_EDGE_S more, so a lagging capture
# can't push the start-up packets out of it. That can only count more (the sign-in screen's last seconds), never less.
# The end isn't trimmed either (re-check follow-up: a trim as long as a short window cut its start-up out entirely).
# Instead the soak waits PCAP_EDGE_S after each force-stop that ends a window before it starts the app again
# (Tv.end_preview), so the next ordinary start's packets are stamped after the window even with a lagging capture.
PCAP_EDGE_S = 10


def pcap_in_windows(path, windows, head=PCAP_EDGE_S, tail=0):
    """Packets from the capture at [path] inside any (start, end) host-time window, from [head] seconds before its
    start to [tail] seconds before its end."""
    with open(path, "rb") as f:
        data = f.read()
    off = pcap_clock_offset(data, os.path.getmtime(path))
    out = []
    for a, b in windows:
        if b - tail > a - head:
            out += pcap_packets(data, a - head + off, b - tail + off)
    return out


def mdns_names(packets):
    """The first name in each mDNS packet (query or answer). The whole capture is read, port 5353 both ways; the TV's
    own system services (Cast, adb, its reverse name) announce here too, so the verdict looks for Cats Eye's names."""
    names = []
    for _, proto, sp, dp, body in packets:
        if proto != "udp" or 5353 not in (sp, dp) or len(body) < 13:
            continue
        i, parts = 12, []
        while i < len(body) and 0 < body[i] < 64 and len(parts) < 20:
            n = body[i]; parts.append(body[i + 1:i + 1 + n].decode("ascii", "replace")); i += 1 + n
        if parts:
            names.append(".".join(parts))
    return names


def dns_names(packets):
    """Query names in UDP port 53 requests."""
    names = set()
    for _, proto, sp, dp, body in packets:
        if proto != "udp" or dp != 53 or len(body) < 13:
            continue
        i, parts = 12, []
        while i < len(body) and body[i] and len(parts) < 20:
            n = body[i]; parts.append(body[i + 1:i + 1 + n].decode("ascii", "replace")); i += 1 + n
        if parts:
            names.add(".".join(parts).lower())
    return names


# Hosts Cats Eye talks to when signed in (Xtream is the provider's own; these are the fixed ones). A DNS lookup for
# any of them during a preview soak means the app asked the network.
APP_HOSTS = ("espn.com", "themoviedb.org", "tmdb.org", "opensubtitles", "imdb", "netflix", "wikipedia", "wikimedia",
             "github", "flixpatrol", "justwatch", "catseye")


# ---- 1.37 re-check R3: the capture as a full backstop, and the old process's sockets told apart.
# The emulator's own addresses on its virtual network. Second re-check S5: read from the emulator at the start
# ([emu_addresses]); 10.0.2.15 is only the default before that (wifi images use 10.0.2.16, and IPv6 has its own).
EMU_IPS = {"10.0.2.15"}


def emu_addresses(ip_addr_text):
    """Every global IPv4 and IPv6 address in `ip addr` output (loopback and link-local left out)."""
    out = set()
    for m in re.finditer(r"\binet6?\s+([0-9a-fA-F.:]+)/\d+[^\n]*", ip_addr_text):
        a, line = m.group(1), m.group(0)
        if a.startswith(("127.", "::1")) or a.lower().startswith("fe80") or "scope host" in line or "scope link" in line:
            continue
        out.add(a.lower())
    return out


def read_emu_addresses(tv):
    """Second re-check S5, review 1.39 M2: [EMU_IPS] from the emulator itself, in every soak. Returns them."""
    found = emu_addresses(tv.sh("ip", "addr"))
    if found:
        EMU_IPS.clear(); EMU_IPS.update(found)
    return set(EMU_IPS)


def proc_net_ok(text):
    """Second re-check S5: a /proc/net read that failed (permission, a missing file) has no header line. The caller
    stops: an empty read would silently turn off the socket sampler and the FIN anchor."""
    return "local_address" in text
# Peers the TV's own system talks to (Google services, connectivity checks, Cast). Matched by the names the capture's
# own DNS answers gave each address. Anything else the emulator talks to in a preview window fails the soak.
# Second re-check S1: youtube.com, googlevideo.com, ytimg.com and googleusercontent.com are out (trailers and
# user-hosted content are where an app's own traffic could hide behind another UID).
SYSTEM_NAMES = ("google.com", "googleapis.com", "gstatic.com", "gvt1.com", "gvt2.com", "gvt3.com",
                "1e100.net", "app-measurement.com", "android.com", "doubleclick.net",
                "google-analytics.com", "googlesyndication.com", "googleadservices.com", "ggpht.com",
                "crashlytics.com", "firebaseio.com", "android.clients.google.com", "googletagmanager.com")


def pcap_flows(data, since=0.0, until=float("inf")):
    """(time, proto, src ip, dst ip, src port, dst port, ip length, udp payload, tcp flags) for each IPv4 or IPv6
    TCP/UDP packet (second re-check S5: IPv6 too; an IPv6 packet with extension headers is read as its next header)."""
    import socket
    import struct
    out = []
    if len(data) < 24:
        return out
    endian = "<" if data[:4] in (b"\xd4\xc3\xb2\xa1", b"\x4d\x3c\xb2\xa1") else ">"
    nano = data[:4] in (b"\x4d\x3c\xb2\xa1", b"\xa1\xb2\x3c\x4d")
    i = 24
    while i + 16 <= len(data):
        ts, frac, incl, _ = struct.unpack(endian + "IIII", data[i:i + 16])
        pkt = data[i + 16:i + 16 + incl]
        i += 16 + incl
        t = ts + frac / (1e9 if nano else 1e6)
        if t < since or t > until or len(pkt) < 34:
            continue
        et = struct.unpack(">H", pkt[12:14])[0]
        if et == 0x0800:
            ihl = (pkt[14] & 0x0F) * 4
            proto, l4 = pkt[23], pkt[14 + ihl:]
            src, dst = socket.inet_ntoa(pkt[26:30]), socket.inet_ntoa(pkt[30:34])
        elif et == 0x86DD and len(pkt) >= 54:
            proto, l4 = pkt[20], pkt[54:]
            k = 0
            while proto in (0, 43, 60) and len(l4) >= 8 and k < 4:  # hop-by-hop, routing, destination options
                proto, l4 = l4[0], l4[(l4[1] + 1) * 8:]; k += 1
            src, dst = socket.inet_ntop(socket.AF_INET6, pkt[22:38]), socket.inet_ntop(socket.AF_INET6, pkt[38:54])
        else:
            continue
        if proto not in (6, 17) or len(l4) < 8:
            continue
        sp, dp = struct.unpack(">HH", l4[:4])
        out.append((t, "udp" if proto == 17 else "tcp", src, dst, sp, dp,
                    len(pkt) - 14, l4[8:] if proto == 17 else b"", l4[13] if proto == 6 and len(l4) > 13 else 0))
    return out


def dns_answers(flows):
    """{ip: set of names} from the A and AAAA records in every DNS answer of the capture (CNAME chains named by the query)."""
    import socket
    import struct
    out = {}
    for f in flows:
        body = f[7]
        if f[1] != "udp" or f[4] != 53 or len(body) < 12:
            continue
        try:
            qd, an = struct.unpack(">HH", body[4:8])

            def skip(k):
                while k < len(body):
                    n = body[k]
                    if n == 0:
                        return k + 1
                    if n >= 0xC0:
                        return k + 2
                    k += 1 + n
                return k

            def name(k):
                parts, hops = [], 0
                while k < len(body) and hops < 20:
                    n = body[k]
                    if n == 0:
                        break
                    if n >= 0xC0:
                        k = ((n & 0x3F) << 8) | body[k + 1]; hops += 1
                        continue
                    parts.append(body[k + 1:k + 1 + n].decode("ascii", "replace")); k += 1 + n
                return ".".join(parts).lower()

            k, q = 12, ""
            for _ in range(qd):
                q = name(k); k = skip(k) + 4
            for _ in range(an):
                k = skip(k)
                typ, _, _, ln = struct.unpack(">HHIH", body[k:k + 10]); k += 10
                if typ == 1 and ln == 4:
                    out.setdefault(socket.inet_ntoa(body[k:k + 4]), set()).add(q)
                elif typ == 28 and ln == 16:  # AAAA (second re-check S5)
                    out.setdefault(socket.inet_ntop(socket.AF_INET6, body[k:k + 16]), set()).add(q)
                k += ln
        except (struct.error, IndexError):
            continue
    return out


def local_peer(ip):
    low = ip.lower()
    return ip.startswith(("10.0.2.", "127.", "224.", "239.", "255.", "0.")) or ip == "0.0.0.0" or \
        low in ("::", "::1") or low.startswith(("fe80", "ff0", "fec0"))


def proc_ip(h):
    """An address as /proc/net writes it: 8 hex digits for IPv4, 32 for IPv6 (four little-endian words). An
    IPv4-mapped IPv6 address comes back as its IPv4 form, so it matches the capture's IPv4 packets."""
    import socket
    import struct
    try:
        if len(h) == 8:
            return socket.inet_ntoa(struct.pack("<I", int(h, 16)))
        if len(h) == 32:
            raw = b"".join(struct.pack("<I", int(h[i:i + 8], 16)) for i in range(0, 32, 8))
            if raw[:12] == b"\0" * 10 + b"\xff\xff":
                return socket.inet_ntoa(raw[12:])
            return socket.inet_ntop(socket.AF_INET6, raw)
    except (ValueError, struct.error, OSError):
        return None
    return None


def app_sockets(proc_net, uid):
    """(remote ip, remote port, local port, state) of every socket [uid] holds in /proc/net/{tcp,udp}{,6} text."""
    import socket
    import struct
    out = set()
    for line in proc_net.splitlines():
        f = line.split()
        if len(f) < 8 or ":" not in f[1] or not f[7].isdigit() or int(f[7]) != uid:
            continue
        (_, lp), (rh, rp) = f[1].split(":"), f[2].split(":")
        ip = proc_ip(rh)
        if ip is None:
            continue
        out.add((ip, int(rp, 16), int(lp, 16), f[3]))
    return out


def app_socket_flows(proc_net_tcp, uid):
    """(remote ip, remote port, local port) of every TCP socket [uid] holds, from /proc/net/tcp and tcp6."""
    import socket
    import struct
    out = set()
    for line in proc_net_tcp.splitlines()[0:]:
        f = line.split()
        if len(f) < 8 or ":" not in f[1] or not f[7].isdigit() or int(f[7]) != uid:
            continue
        (lh, lp), (rh, rp) = f[1].split(":"), f[2].split(":")
        ip = proc_ip(rh)
        if ip is None:
            continue
        out.add((ip, int(rp, 16), int(lp, 16)))
    return out


class Traffic:
    """What [window_traffic] found. [old_tx], [old_rx]: bytes the emulator sent and got on the old process's sockets
    (second re-check S2: judged apart against the UID's tx and rx, never as one total, so the peer's packets after the
    socket is gone are no slack for the app's own sends). [unknown]: {(peer, port, proto): bytes} for peers that aren't
    local or an old socket. [packets]: how many emulator packets the windows held (S5: zero means it saw nothing)."""
    def __init__(self):
        self.old_tx, self.old_rx, self.unknown, self.packets = 0, 0, {}, 0

    @property
    def teardown(self):
        return self.old_tx + self.old_rx


def window_traffic(flows, old, old_since=None):
    """Splits the emulator's packets in the windows (see [Traffic]). [old_since]: (start, end) capture-time spans
    from which old-socket bytes count (second re-check S3: from OK, like the UID counters, not from the anchor)."""
    tr = Traffic()
    for t, proto, src, dst, sp, dp, ln, *_ in flows:
        if src not in EMU_IPS and dst not in EMU_IPS:
            continue
        tr.packets += 1
        mine_out = src in EMU_IPS
        peer, pport, lport = (dst, dp, sp) if mine_out else (src, sp, dp)
        if proto == "tcp" and (peer, pport, lport) in old:
            if old_since is None or any(a <= t <= b for a, b in old_since):
                if mine_out:
                    tr.old_tx += ln
                else:
                    tr.old_rx += ln
            continue
        if local_peer(peer) or (proto == "udp" and 5353 in (sp, dp)):
            continue
        tr.unknown.setdefault((peer, pport, proto), 0)
        tr.unknown[(peer, pport, proto)] += ln
    return tr


# Google's own ranges (its published goog.json, the blocks the emulator's Google system services reach): the capture
# rarely holds the DNS answer for them (the system resolves over Private DNS), so they are matched by address too.
# Second re-check S1: Google Cloud's customer ranges (34.64.0.0/10, 35.184.0.0/13) are out: anyone hosted on GCP is
# there. And the ranges apply only to an address the capture has no DNS name for: a known name decides.
GOOGLE_NETS = ("8.8.4.0/24", "8.8.8.0/24", "64.233.160.0/19", "66.102.0.0/20",
               "66.249.64.0/19", "72.14.192.0/18", "74.125.0.0/16", "108.177.0.0/17", "142.250.0.0/15", "172.217.0.0/16",
               "172.253.0.0/16", "173.194.0.0/16", "209.85.128.0/17", "216.58.192.0/19", "216.239.32.0/19")


def anchored_windows(data, off, windows, old, head=PCAP_EDGE_S):
    """Each window's start in the capture's own clock: the old process's first FIN or RST (its death, which the
    preview process can only follow) when it held sockets, else [head] seconds before OK. Host-time (start, end, anchored)."""
    out = []
    for a, b in windows:
        fins = [f[0] - off for f in pcap_flows(data, a - head + off, a + 20 + off)
                if f[1] == "tcp" and f[2] in EMU_IPS and (f[3], f[5], f[4]) in old and f[8] & 0x05]
        out.append((min(fins), b, True) if fins else (a - head, b, False))
    return out


def system_peer(ip, names):
    import ipaddress
    known = names.get(ip, ())
    if known:
        return any(n == s_ or n.endswith("." + s_) for n in known for s_ in SYSTEM_NAMES)
    try:
        a = ipaddress.ip_address(ip)
    except ValueError:
        return False
    return any(a in ipaddress.ip_network(n) for n in GOOGLE_NETS)


def preview_network_verdict(app_bytes, nsd_client_seen, packets, names, teardown_bytes=None, foreign=None, sockets=None,
                            app_rx_tx=None, old_rx_tx=None, window_packets=None):
    """Fail reasons from the outside view of a preview soak: the app's own traffic, the app as a client of the system's
    NSD service, any Cats Eye name on the wire (the whole capture, UDP 5353 either way), and any DNS lookup of a host
    the app uses. mdnsd's own bytes are reported, not judged: it also carries the TV's Cast service."""
    fails = []
    # Re-check R3: the counters start before OK, so they include the old (signed-out) process's sockets torn down
    # when it exits. Those bytes are in the capture, matched by the sockets the app UID held just before OK; anything
    # past them is preview's.
    if app_rx_tx is not None and old_rx_tx is not None:
        # Second re-check S2: sends and receipts judged apart, each against the old sockets' own direction.
        (arx, atx), (orx, otx) = app_rx_tx, old_rx_tx
        if atx > otx:
            fails.append("the app's UID sent %d bytes; the old process's sockets account for %d" % (atx, otx))
        if arx > orx:
            fails.append("the app's UID received %d bytes; the old process's sockets account for %d" % (arx, orx))
    elif app_bytes and app_bytes > (teardown_bytes or 0):
        fails.append("the app's UID sent or received %d bytes (%d of them the old process's sockets closing)" % (app_bytes, teardown_bytes or 0))
    if window_packets == 0:
        fails.append("the capture holds no packet from the emulator in any preview window (wrong emulator address?)")
    if sockets:
        fails.append("the app's UID held %d socket(s) in a preview window: %s" % (len(sockets), ", ".join(
            "%s:%d (local %d, state %s)" % x for x in sorted(sockets))))
    if foreign:
        fails.append("traffic in a preview window to peers that aren't the TV's system services: %s" %
                     ", ".join("%s:%d/%s %dB" % (ip, port, pr, b) for (ip, port, pr), b in sorted(foreign.items())))
    if nsd_client_seen:
        fails.append("the app was a client of the system's NSD service in %d preview window(s)" % nsd_client_seen)
    mdns = [p for p in packets if p[1] == "udp" and 5353 in (p[2], p[3])]
    ours = [n for n in mdns_names(mdns) if "catseye" in n.lower() or "cats eye" in n.lower() or "cats-eye" in n.lower()]
    if ours:
        fails.append("%d Cats Eye mDNS name(s) on UDP 5353: %s" % (len(ours), ", ".join(sorted(set(ours)))))
    hits = sorted(n for n in names if any(h in n for h in APP_HOSTS))
    if hits:
        fails.append("DNS lookups of app hosts: %s" % ", ".join(hits))
    return fails


class Tv:
    def __init__(self, serial, preview=False):
        self.s = serial
        self.preview = preview
        # 1.37 --preview: traffic is counted only while a preview process runs (each relaunch passes through the
        # ordinary sign-in screen, whose own network use isn't preview's). A window opens just before OK is pressed on
        # "Look around first" (second opinion #3), so the preview process's start-up is inside it.
        self.app_uid = None
        self.windows, self.app_bytes, self.mdns_bytes, self.nsd_client_seen = [], 0, 0, 0
        self.app_rx, self.app_tx = 0, 0
        self.old_flows = set()
        self.sockets_seen = set()
        self._w = None
        self.start_position = None  # "N of M" where start_live tuned (the zap check counts it)

    def _counters(self):
        self.sh("dumpsys", "netstats", "--poll")
        n = self.sh("dumpsys", "netstats", "detail")
        return uid_rx_tx(n, self.app_uid if self.app_uid is not None else -2), uid_bytes(n, MDNS_UID)

    def check_sockets(self):
        """Re-check R3 backstop: any socket the app's UID holds in a preview window (TCP or UDP, IPv4 or IPv6, whatever
        made it: java.net, NIO, WebView, native) that isn't one the old process held is noted."""
        if self.app_uid is None or not self._w:
            return
        now = app_sockets(self.proc_net("tcp", "tcp6", "udp", "udp6"), self.app_uid)
        self.sockets_seen |= {x for x in now if x[:3] not in self.old_flows}

    def note_old_sockets(self):
        if self.app_uid is not None:
            self.old_flows |= app_socket_flows(self.proc_net("tcp", "tcp6"), self.app_uid)

    def proc_net(self, *names):
        """/proc/net files read one at a time; a read with no header line stops the soak (second re-check S5)."""
        out = []
        for n in names:
            t = self.sh("cat", "/proc/net/" + n)
            if not proc_net_ok(t):
                raise SystemExit("couldn't read /proc/net/%s on %s: the socket sampler and the FIN anchor would be off" % (n, self.s))
            out.append(t)
        return "\n".join(out)

    def open_window(self, start=None):
        """Starts counting: the UID byte counters from now, the capture window from [start] (default now)."""
        a, m = self._counters()
        self._w = (start or time.time(), a, m)
        self._nsd_seen_now = False

    def nsd_check(self):
        """Direct attribution for mDNS: is the app a client of the system's NSD service right now? Counted once per
        window (sampled just after preview starts and again at the window's end)."""
        if self._w and not getattr(self, "_nsd_seen_now", False) and self.app_uid is not None and \
                re.search(r"mUid %d\b" % self.app_uid, self.sh("dumpsys", "servicediscovery")):
            self.nsd_client_seen += 1
            self._nsd_seen_now = True

    def close_window(self):
        if not self._w:
            return
        t0, a0, m0 = self._w
        self.nsd_check()
        self.check_sockets()
        a, m = self._counters()
        drx, dtx = max(0, a[0] - a0[0]), max(0, a[1] - a0[1])
        self.app_rx += drx; self.app_tx += dtx
        self.app_bytes += drx + dtx; self.mdns_bytes += max(0, m - m0)
        self.windows.append((t0, time.time()))
        self._w = None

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

    def end_preview(self):
        """Closes the window, stops the app, and (in preview) waits out the capture's lag before anything starts it again."""
        self.close_window()
        self.sh("am", "force-stop", PKG)
        if self.preview:
            time.sleep(PCAP_EDGE_S)

    def relaunch(self):
        self.end_preview()
        self.launch()
        time.sleep(4)
        if self.preview:
            self.enter_preview()

    PREVIEW_PILL = "Preview: made up"  # the pill's text since review N3

    def ui(self):
        self.sh("uiautomator", "dump", "/sdcard/ui.xml")
        return self.sh("cat", "/sdcard/ui.xml")

    def enter_preview(self, steps=8):
        """1.37: from the sign-in screen, Left to "Look around first" (the left column) and OK (the app restarts into
        preview). Checked by focus and by the preview pill on the next screen. A fresh preview each time: leaving or a
        force-stop ends it."""
        if self.PREVIEW_PILL in self.ui():
            if not self._w:
                self.open_window()  # already previewing (not expected after a force-stop): count from now at least
            return True
        for _ in range(steps):
            if self.focused().startswith("Look around first"):
                # The capture window and the UID byte counters both start before OK, so nothing of preview's can be
                # missed. The old (signed-out) process's kept-alive sockets, like the sign-in screen's update check,
                # are torn down by the kernel when it exits, and those bytes are charged to the app's UID (the 12/18
                # soak's 80 bytes: a GitHub socket opened 15 s earlier). Re-check R3: those sockets are noted from
                # /proc/net/tcp here, and the verdict matches their teardown in the capture instead of guessing.
                old, t_ok = self.pid(), time.time()
                self.note_old_sockets()
                self.open_window(start=t_ok)
                self.key(23, gap=0)
                end = time.time() + 15
                while time.time() < end:
                    p = self.pid()
                    if p and p != old:
                        break
                    time.sleep(0.1)
                time.sleep(4)
                ok = False
                for _ in range(8):
                    if self.PREVIEW_PILL in self.ui():
                        ok = True
                        break
                    time.sleep(2)
                if ok:
                    self.nsd_check()  # just after start-up, when a stray NSD call would be (and again at the end)
                else:
                    self._w = None  # not a preview: the sign-in screen's traffic isn't judged
                return ok
            self.key(21 if _ % 2 == 0 else 20, gap=0.8)  # Left into the column; Down if Left found nothing new
        return False

    def pid(self):
        return self.sh("pidof", PKG).strip()

    def sample(self):
        if self.preview:
            self.check_sockets()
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
                    pos = self.channel_position()
                    if not one_channel_list(pos):
                        self.start_position = pos  # the zap check counts where zapping starts (see zap_positions)
                        time.sleep(2)
                        return True
                    self.key(4, gap=2)  # that was Recently Watched (a list of one): back to the rows, next row down
                self.key(20, gap=1)
            return False
        return False

    def start_vod(self):
        if self.preview:
            return self.start_vod_preview()
        return self.start_vod_rows()

    def start_vod_preview(self):
        """1.37 preview: a fresh preview opens Home on its hero (a made-up show's Resume, seeded in the preview store).
        OK plays it; the 3-minute episodes play on one after another (the Next Episode card is pressed if it waits).
        Checked by focus."""
        self.relaunch()
        for _ in range(3):
            f = self.focused()
            if f.startswith(("Play", "Resume")):
                self.key(23, gap=4)
                return True
            if f.startswith(("Stay", "Leave")):
                self.key(4, gap=1)
            else:
                time.sleep(2)
        return False

    def start_vod_rows(self):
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


# ---------------------------------------------------------------- 1.36 multiview soak (pure helpers are unit tested)
SWAP_LINE = re.compile(r"CatsEyeMv: swap_drawn ms=(\d+) held=(true|false) fresh=(true|false) tile=(\w) open=(true|false) espn_calls=(\d+)"
                       r"(?: matched=(true|false) summary=(true|false))?")
STATE_LINE = re.compile(r"CatsEyeMv: state=(\w+) slots=(\d+)")
SWAP_P95_MS = 500
# Calls the 1 s swap burst (about 20 s) may cause at most: two engines' summaries and the warmer's boards for two
# leagues, at a 15 s pace, twice, plus slack. A swap itself causes none.
BURST_CALL_BUDGET = 12


def multiview_plan(total_s):
    """The run as steps: ("warm", seconds), ("swaps", interval_s, count, companion_open), ("toggle", seconds).
    A full run is 20 swaps each at 1 s, 5 s and 30 s; a short run (a smoke soak) scales the counts down, at least 3."""
    warm = 45
    full = warm + 20 * 1 + 20 * 5 + 20 * 30
    k = min(1.0, max(0.0, (total_s - warm) / float(full - warm)))
    n = lambda c: max(3, int(round(c * k)))
    steps = [("warm", warm), ("swaps", 1, n(20), False), ("swaps", 5, n(20), True)]
    n30 = n(20)
    steps += [("swaps", 30, n30 - n30 // 2, True), ("swaps", 30, n30 // 2, False)]
    used = warm + n(20) * 1 + n(20) * 5 + n30 * 30
    if total_s - used > 0:
        steps.append(("toggle", int(total_s - used)))
    return steps


def parse_swaps(log):
    """Every swap_drawn line: {"ms", "held", "fresh", "tile", "open", "calls"} in order."""
    return [{"ms": int(m.group(1)), "held": m.group(2) == "true", "fresh": m.group(3) == "true", "tile": m.group(4),
             "open": m.group(5) == "true", "calls": int(m.group(6)),
             # QA N1: an older app without these fields counts as matched (it can't say otherwise).
             "matched": m.group(7) != "false", "summary": m.group(8) != "false"} for m in SWAP_LINE.finditer(log or "")]


def parse_states(log):
    return [(m.group(1), int(m.group(2))) for m in STATE_LINE.finditer(log or "")]


def p95(xs):
    if not xs:
        return None
    s = sorted(xs)
    return s[min(len(s) - 1, int(round(0.95 * (len(s) - 1))))]


def pss_slope_mb_per_min(samples, after_s=120):
    """Least-squares slope of PSS (MB a minute) over samples taken after [after_s]."""
    pts = [(s["t"] / 60.0, s["pss_kb"] / 1024.0) for s in samples if s.get("pss_kb") and s["t"] >= after_s]
    if len(pts) < 3:
        return 0.0
    n = len(pts); mx = sum(p[0] for p in pts) / n; my = sum(p[1] for p in pts) / n
    den = sum((p[0] - mx) ** 2 for p in pts)
    return 0.0 if den == 0 else sum((p[0] - mx) * (p[1] - my) for p in pts) / den


def multiview_verdict(pressed, swaps, burst_calls, states, samples, leaks, crashed, end_slots):
    """Failure lines for a multiview soak (empty: PASS)."""
    fails = []
    if crashed:
        fails.append("the app crashed")
    if len(swaps) < pressed:
        fails.append("%d swaps pressed, %d drawn" % (pressed, len(swaps)))
    q = p95([w["ms"] for w in swaps])
    if q is not None and q > SWAP_P95_MS:
        fails.append("swap-to-drawn p95 %d ms (target %d)" % (q, SWAP_P95_MS))
    held = [w for w in swaps if w["held"] and not w["fresh"]]
    if held:
        fails.append("%d swaps showed Holding on a warm tile" % len(held))
    # QA N1: "Which game is this?", "Looking for the game…" and "Loading scores…" (held above) are holds too, and so
    # is a panel with no plays to show. Both soak tiles are matched games, so none of these may appear after warm-up.
    unmatched = [w for w in swaps if not w.get("matched", True) and not w["fresh"]]
    if unmatched:
        fails.append("%d swaps found an unmatched game (Which game is this? / Looking for the game)" % len(unmatched))
    nosum = [w for w in swaps if not w.get("summary", True) and not w["fresh"]]
    if nosum:
        fails.append("%d swaps had no plays or stats to show" % len(nosum))
    if burst_calls is not None and burst_calls > BURST_CALL_BUDGET:
        fails.append("%d ESPN calls during the 1 s swaps (budget %d)" % (burst_calls, BURST_CALL_BUDGET))
    names = [st for st, _ in states]
    if "two" in names and "one" in names[names.index("two"):-1]:
        fails.append("two games collapsed to one on their own")
    slope = pss_slope_mb_per_min(samples)
    if slope > 1.0:
        fails.append("PSS climbing %.2f MB a minute" % slope)
    if end_slots:
        fails.append("%d stream slots still held after leaving the player" % end_slots)
    if leaks:
        fails.append("planted string in logcat")
    return fails


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--serial", required=True)
    ap.add_argument("--minutes", type=float, default=20)
    ap.add_argument("--hub-db"); ap.add_argument("--hub-key"); ap.add_argument("--hub-port", type=int, default=8798)
    ap.add_argument("--hub-admin", help="admin.json for the test hub (adds the demo login, checks leases and zaps)")
    ap.add_argument("--demo-server", default="demo-public")
    ap.add_argument("--shots", help="a folder for one screenshot per phase (emulator screens only)")
    ap.add_argument("--plant", action="append", default=[], help="a string that must never reach logcat (for example a planted password)")
    ap.add_argument("--multiview", action="store_true", help="1.36: two games side by side for the whole run (see above)")
    ap.add_argument("--dry-run", action="store_true", help="print the multiview plan and exit (touches nothing)")
    ap.add_argument("--preview", action="store_true", help="1.37: the release build in Look around first (no login, no hub); "
                    "also fails on any traffic from the app's UID or mdnsd, any mDNS packet, or a DNS lookup of an app host")
    ap.add_argument("--pcap", help="with --preview: the emulator's -tcpdump file (all its traffic, port 5353 included)")
    a = ap.parse_args()
    a.demo_server = demo_server(a.demo_server)
    if a.dry_run:
        if not EMULATOR_SERIAL.match(a.serial or ""):
            sys.exit("Refusing: %r is not an emulator serial." % a.serial)
        print(json.dumps({"serial": a.serial, "minutes": a.minutes, "plan": multiview_plan(a.minutes * 60)}))
        return
    serial = emulator_serial(a.serial)
    emulator_only(serial)
    if a.multiview:
        sys.exit(0 if soak_multiview(serial, a) else 1)
    soak(serial, a)


def start_multiview(tv, logread):
    """Live tab, Campus Sports (the demo NBA game), Hold OK > Watch side by side > the first live game. Every step is
    checked by focus or by the app's own state line; True when two games are up."""
    tv.relaunch()
    along = tv.to_nav()
    if along is None or not tv.to_live_tab(along):
        return False
    tv.key(23, gap=3)
    for _ in range(Tv.ROWS_TO_CHANNEL):
        if tv.focused().startswith("Channel 27:"):
            break
        tv.key(20, gap=1)
    else:
        return False
    tv.key(23, gap=6)
    tv.sh("input", "keyevent", "--longpress", "23"); time.sleep(2)
    for _ in range(4):
        if tv.focused().startswith("Watch side by side"):
            break
        tv.key(20, gap=0.8)
    else:
        return False
    tv.key(23, gap=5)
    if not tv.focused().startswith("Play"):
        return False
    tv.key(23, gap=6)
    return any(st == "two" for st, _ in parse_states(logread()))


def soak_multiview(serial, a):
    """1.36: two games side by side for the whole run (module docstring). True on PASS."""
    tv = Tv(serial)
    read_emu_addresses(tv)
    subprocess.run([ADB, "-s", serial, "logcat", "-c"], capture_output=True)
    subprocess.run([ADB, "-s", serial, "logcat", "-b", "crash", "-c"], capture_output=True)
    logread = lambda: subprocess.run([ADB, "-s", serial, "logcat", "-d", "-s", "CatsEyeMv"], capture_output=True, text=True).stdout
    tv.sh("run-as", PKG, "touch", "files/mv_demo_lease")
    total = a.minutes * 60
    samples, events = [], []
    t0 = time.time()

    def shot(name):
        if a.shots:
            os.makedirs(a.shots, exist_ok=True)
            with open(os.path.join(a.shots, name), "wb") as f:
                f.write(subprocess.run([ADB, "-s", serial, "exec-out", "screencap", "-p"], capture_output=True).stdout)

    last_tick = [0.0]

    def tick(phase, force=False):
        if not force and time.time() - last_tick[0] < 60:
            return
        last_tick[0] = time.time()
        s = tv.sample(); s.update(t=int(time.time() - t0), phase=phase)
        samples.append(s)
        print(json.dumps(s), flush=True)

    if not start_multiview(tv, logread):
        shot("mv-start-failed.png")
        print(json.dumps({"verdict": "FAIL", "why": "two games never came up"}))
        return False
    events.append("two games up at %ds" % (time.time() - t0))
    shot("mv-1-tiles.png")
    tick("warm", force=True)
    companion = False
    pressed = 0
    burst_calls = None

    def set_companion(on):
        nonlocal companion
        if on == companion:
            return
        if on:
            tv.sh("input", "keyevent", "--longpress", "23"); time.sleep(1.5)
            tv.key(23, gap=1.5)  # the tile menu's first item: Game Companion
        else:
            tv.key(4, gap=1.5)  # Back: the panel closes, the two tiles return
        companion = on

    for step in multiview_plan(total):
        if step[0] == "warm":
            end = time.time() + step[1]
            while time.time() < end:
                time.sleep(5); tick("warm")
        elif step[0] == "swaps":
            _, interval, count, open_ = step
            set_companion(open_)
            shot("mv-%s-%ds.png" % ("l" if open_ else "tiles", interval))
            before = parse_swaps(logread())
            for _ in range(count):
                tv.sh("input", "keyevent", "85"); pressed += 1  # Play/Pause: swap
                time.sleep(interval)
                tick("swaps")
            after = parse_swaps(logread())
            burst = after[len(before):]
            if interval == 1 and len(burst) >= 2:
                burst_calls = burst[-1]["calls"] - burst[0]["calls"]
            events.append("%d swaps at %ds (companion %s)" % (count, interval, "open" if open_ else "closed"))
        elif step[0] == "toggle":
            end = time.time() + step[1]
            while time.time() < end:
                set_companion(not companion)
                time.sleep(min(60, max(1, end - time.time())))
                tick("toggle")
    shot("mv-end.png")
    tick("end", force=True)
    set_companion(False)
    tv.key(4, gap=3)  # Back: one game
    tv.key(4, gap=4)  # Back: leave the player
    log = subprocess.run([ADB, "-s", serial, "logcat", "-d"], capture_output=True, text=True).stdout
    crashes = subprocess.run([ADB, "-s", serial, "logcat", "-b", "crash", "-d"], capture_output=True, text=True).stdout
    swaps, states = parse_swaps(log), parse_states(log)
    pids = {s["pid"] for s in samples if s.get("pid")}
    end_slots = None
    one = [st for st in states if st[0] == "one"]
    # After Back to one game tile A still holds its slot (1); leaving the player releases it (the soak can only see the
    # last state line, so a slot count above 1 at "one" is the failure).
    if one:
        end_slots = max(0, one[-1][1] - 1)
    leaks = [p for p in a.plant if p and p in log]
    fails = multiview_verdict(pressed, swaps, burst_calls, states, samples, leaks, bool(PKG in crashes) or len(pids) > 1, end_slots)
    ms = [w["ms"] for w in swaps]
    result = {"minutes": a.minutes, "events": events, "swaps_pressed": pressed, "swaps_drawn": len(swaps),
              "swap_ms_p50": sorted(ms)[len(ms) // 2] if ms else None,
              "swap_ms_p95": p95(ms), "swap_ms_max": max(ms) if ms else None,
              "held_after_swap": len([w for w in swaps if w["held"] and not w["fresh"]]),
              "unmatched_after_swap": len([w for w in swaps if not w["matched"] and not w["fresh"]]),
              "no_summary_after_swap": len([w for w in swaps if not w["summary"] and not w["fresh"]]),
              "burst_espn_calls": burst_calls, "pss_mb_per_min": round(pss_slope_mb_per_min(samples), 3),
              "pss_mb_range": [round(min(s["pss_kb"] for s in samples if s.get("pss_kb")) / 1024, 1), round(max(s["pss_kb"] for s in samples if s.get("pss_kb")) / 1024, 1)] if any(s.get("pss_kb") for s in samples) else None,
              "states": states[-6:], "fails": fails, "verdict": "PASS" if not fails else "FAIL"}
    print(json.dumps(result), flush=True)
    return not fails


def soak(serial, a):
    """Runs the soak on a serial that emulator_serial() and emulator_only() have already checked."""
    tv, hub = Tv(serial, preview=getattr(a, "preview", False)), Hub(a.hub_db, a.hub_key, a.hub_port, a.hub_admin)
    read_emu_addresses(tv)  # review 1.39 M2: the preview soak is the one that judges the capture
    if tv.preview:
        m = re.search(r"uid:(\d+)", tv.sh("cmd", "package", "list", "packages", "-U", PKG))
        tv.app_uid = int(m.group(1)) if m else None
    demo_pw = "SoakPlanted-" + os.urandom(4).hex()
    a.plant.append(demo_pw)
    subprocess.run([ADB, "-s", serial, "logcat", "-c"], capture_output=True)
    subprocess.run([ADB, "-s", serial, "logcat", "-b", "crash", "-c"], capture_output=True)
    hub.up()
    demo_ok = hub.ensure_demo_login(a.demo_server, demo_pw) if hub.admin else None
    tv.launch()
    preview_ok = tv.enter_preview() if tv.preview else None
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
    tv.end_preview()
    if hub.admin:
        time.sleep(LEASE_TTL_S + 5)
    tv.start_position = None
    live_ok = tv.start_live()
    zap_start_pos = tv.start_position if live_ok else None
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
    titles = zap_positions(zap_start_pos, titles)
    checks["zap_end"] = tv.playback()
    lease_samples.append(("zap", hub.leases()))
    tv.end_preview()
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
    if tv.preview:
        tv.close_window()
        app_uid, app_d, mdns_d = tv.app_uid, tv.app_bytes, tv.mdns_bytes
        pk, anchors = None, None
        if a.pcap and os.path.exists(a.pcap):
            data = open(a.pcap, "rb").read()
            off = pcap_clock_offset(data, os.path.getmtime(a.pcap))
            # The capture's clock drifts from the host's by up to a few seconds, so each window starts where the
            # capture itself shows the old process dying (its sockets' FIN or RST), when there is one: the sign-in
            # screen's own traffic just before OK (its invite lookup's mDNS query, say) isn't preview's.
            anchors = anchored_windows(data, off, tv.windows, tv.old_flows)
            pk = pcap_in_windows(a.pcap, [(x, y) for x, y, _ in anchors], head=0)
            # Second re-check S3: mDNS names are judged from OK on (a fallback window reaches 10 s before OK, where
            # the sign-in screen's own invite query lives); the reach-back stays for every other peer.
            pk_mdns = pcap_in_windows(a.pcap, [(max(x, w[0]), y) for (x, y, _), w in zip(anchors, tv.windows)], head=0)
        names = dns_names(pk or [])
        teardown, foreign, tr, system_bytes = None, None, None, None
        if pk is not None:
            answers = dns_answers(pcap_flows(data))  # the whole capture: names for every address the TV looked up
            fl = [f for x, y, _ in anchors for f in pcap_flows(data, x + off, y + off)]
            # S3: old-socket bytes count from OK, the same span as the UID counters.
            tr = window_traffic(fl, tv.old_flows, old_since=[(w[0] + off, w[1] + off) for w in tv.windows])
            teardown = tr.teardown
            foreign = {k: v for k, v in tr.unknown.items() if not system_peer(k[0], answers)}
            # S1: what the system's own peers got in the windows is reported, never hidden.
            system_bytes = {"%s:%d/%s" % k: v for k, v in tr.unknown.items() if k not in foreign}
        result["preview"] = {"entered": preview_ok, "app_uid": app_uid, "app_bytes": app_d, "mdnsd_bytes": mdns_d,
                             "windows": len(tv.windows), "window_seconds": int(sum(b - a_ for a_, b in tv.windows)),
                             "window_times": [[int(a_), int(b)] for a_, b in tv.windows],
                             "udp_5353_names": sorted(set(mdns_names(pk or []))),
                             "pcap_packets": None if pk is None else len(pk), "udp_5353_packets": None if pk is None else sum(1 for p in pk if p[1] == "udp" and 5353 in (p[2], p[3])),
                             "dns_names": sorted(names)}
        if not preview_ok: fails.append("couldn't enter preview from the sign-in screen")
        if sum(b - a_ for a_, b in tv.windows) < total * 0.5: fails.append("preview ran for less than half the soak")
        if app_uid is None: fails.append("couldn't read the app's UID")
        if pk is None: fails.append("no --pcap capture to check (start the emulator with -tcpdump FILE)")
        result["preview"]["nsd_client_windows"] = tv.nsd_client_seen
        result["preview"].update(old_process_sockets=len(tv.old_flows), old_process_teardown_bytes=teardown,
                                 window_starts=None if anchors is None else [
                                     "%+.1f s from OK (%s)" % (x - w[0], "old process's exit" if an else "fallback")
                                     for (x, _, an), w in zip(anchors, tv.windows)],
                                 foreign_peers=None if foreign is None else {"%s:%d/%s" % k: v for k, v in foreign.items()})
        result["preview"]["app_sockets_in_windows"] = sorted("%s:%d/%d/%s" % x for x in tv.sockets_seen)
        result["preview"].update(app_rx_tx=[tv.app_rx, tv.app_tx], old_process_rx_tx=None if tr is None else [tr.old_rx, tr.old_tx],
                                 window_emulator_packets=None if tr is None else tr.packets, system_peer_bytes=system_bytes,
                                 emulator_addresses=sorted(EMU_IPS))
        fails += preview_network_verdict(app_d, tv.nsd_client_seen, pk_mdns if pk is not None else [], names, teardown, foreign,
                                         tv.sockets_seen, app_rx_tx=(tv.app_rx, tv.app_tx) if tr is not None else None,
                                         old_rx_tx=None if tr is None else (tr.old_rx, tr.old_tx),
                                         window_packets=None if tr is None else tr.packets)
    if result["crashed"]: fails.append("the app crashed or restarted")
    if growth > 10: fails.append("Java heap grew %.1f MB during VOD" % growth)
    if climbing: fails.append("thread count keeps climbing")
    if img_max > 160 * 1024: fails.append("image cache over budget")
    if leaks: fails.append("%d planted string(s) in logcat" % len(leaks))
    if hub.admin and demo_ok is False: fails.append("couldn't put the demo login in the test hub")
    if not vod_ok: fails.append("couldn't start the VOD phase from Featured")
    if not live_ok: fails.append("couldn't start live playback for the zap phase")
    if not zap_changed(titles): fails.append("live zapping never changed the channel")
    fails += playback_fails(checks)
    result["result"] = "FAIL: " + "; ".join(fails) if fails else "PASS"
    print(json.dumps(result, indent=1))
    sys.exit(1 if fails else 0)


if __name__ == "__main__":
    main()
