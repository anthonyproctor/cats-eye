#!/usr/bin/env python3
"""
catseye: run a Cats Eye household from a Mac (or any computer), without touching a TV screen.

It pairs with the household hub as an ADMIN device (run `catseye_hub.py code --admin` on the hub for the code)
and signs every request with protocol v2 (docs/hub-protocol.md); every answer must carry the hub's signature.
For a TV with no hub, --tv <address> --code <digits> talks to that TV's own setup page instead.

  catseye pair http://raspberrypi.local:8765 12345678
  catseye status | devices | now-playing
  catseye devices home-login DEVICE LOGIN|none | devices priority DEVICE on|off      (stream priority, 1.17)
  catseye logins list | add --label L --server S --username U (password from stdin) | test L | remove L
  catseye logins rename L NAME | order L1,L2,...      (the household order: the fallback when a TV has no home login)
  catseye profiles list | add NAME | rename P NAME | avatar P ID | color P '#RRGGBB' | pin P 1234|off
  catseye teams list | set nfl.den,nhl.col | set --clear | clean
  catseye lineup hide|show P CATEGORY
  catseye home pin P ROW POSITION | reset P [--unpin]
  catseye subtitles set-key --from-file [~/.config/cats-eye/opensubtitles.json]
  catseye tmdb set-key --from-file [~/.config/cats-eye/tmdb.json]
  catseye devices rename <name|id> <new name>                               (hub, admin)
  catseye feeds allow|deny [--bets DEVICE] [--fantasy DEVICE] | status       (Game Companion Bets and Fantasy)
  sudo catseye kalshi set-key-path [~/.config/cats-eye-kalshi]                 (on the Pi: installs into /etc/catseye-feeds)
  sudo catseye fantasy set --from-file [~/.config/cats-eye-espn/espn.json | -] [--league N --team N --season YYYY]  (- is stdin)
  catseye settings get KEY | set KEY JSON | admin-pin [--off]    (the household admin PIN, from stdin or a prompt)
  catseye export FILE [--with-logins] | import FILE
  catseye reports [ID] | invite --device-name NAME | invites | invite approve CODE

Never prints a password, a key, a token or a provider address (hosts only). Passwords are read from stdin or
a prompt, never from arguments. Standard library only, plus catseye_hub.py from the same folder.
"""
import argparse
import getpass
import hashlib
import http.cookiejar
import json
import os
import re
import secrets
import stat
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import catseye_hub as hubproto  # noqa: E402  (signing and the cipher, shared with the hub)

CONFIG = os.path.expanduser(os.environ.get("CATSEYE_ADMIN", "~/.config/cats-eye/admin.json"))


class CliError(Exception):
    pass


# --------------------------------------------------------------------------- transport

def http_json(method, url, obj=None, token=None, opener=None, timeout=15):
    data = json.dumps(obj).encode() if obj is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with (opener or urllib.request.build_opener()).open(req, timeout=timeout) as r:
            body = r.read().decode() or "{}"
            return r.status, json.loads(body)
    except urllib.error.HTTPError as e:
        try:
            return e.code, json.loads(e.read().decode() or "{}")
        except ValueError:
            return e.code, {"error": "http_%d" % e.code}
    except (urllib.error.URLError, OSError) as e:
        raise CliError("Can't reach %s (%s)" % (host_of(url), type(getattr(e, "reason", e)).__name__))


def host_of(url):
    """Only the host ever reaches the screen: provider URLs can carry a username and password."""
    try:
        return urllib.parse.urlparse(url if "://" in url else "http://" + url).hostname or "that address"
    except ValueError:
        return "that address"


def write_private(path, text):
    """A new 0600 file beside the target, then an atomic rename. Refuses symlinks (M14)."""
    path = os.path.abspath(os.path.expanduser(path))
    if os.path.islink(path):
        raise CliError("%s is a symlink. Refusing to write secrets through it." % path)
    d = os.path.dirname(path)
    os.makedirs(d, exist_ok=True)
    tmp = os.path.join(d, ".%s.%s.tmp" % (os.path.basename(path), secrets.token_hex(4)))
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0), 0o600)
    try:
        with os.fdopen(fd, "w") as f:
            f.write(text)
            f.flush()
            os.fsync(f.fileno())
        os.chmod(tmp, stat.S_IRUSR | stat.S_IWUSR)
        os.replace(tmp, path)
    except BaseException:
        try:
            os.remove(tmp)
        except OSError:
            pass
        raise


def save_config(cfg, path=None):
    write_private(path or CONFIG, json.dumps(cfg))


def load_config(path=None):
    path = path or CONFIG
    if not os.path.isfile(path):
        raise CliError("Not paired yet. Run: catseye pair <hub-url> <code>")
    with open(path) as f:
        return json.load(f)


class Hub:
    """The household hub, as a paired admin device. Every request is signed; every answer must be signed back."""

    def __init__(self, url, secret, device_id, box_pub=None):
        self.url, self.key, self.device_id = url.rstrip("/"), hubproto.device_key(secret), device_id
        self.box_pub = box_pub  # the hub key pinned at pairing; secrets are sealed to it, never sent in plain text
        self.nonce = None

    def sealed(self, path, field, inner):
        """A body whose secret part only the pinned hub can open, bound to this one request's nonce."""
        if not self.box_pub:
            raise CliError("This pairing has no hub key. Run `catseye_hub.py code --admin` on the hub and pair again.")
        data = json.dumps(inner, separators=(",", ":")).encode()
        return lambda n: {field: hubproto.seal_to(self.box_pub, data, hubproto.seal_aad(path, n))}

    def call(self, method, path, obj=None):
        try:
            st, body, self.nonce = hubproto.signed_call(self.url, self.device_id, self.key, method, path, obj)
        except hubproto.Untrusted as e:
            raise CliError("%s Nothing was sent. If you moved the hub, pair again." % e)
        except (urllib.error.URLError, OSError) as e:
            raise CliError("Can't reach the hub at %s (%s)" % (host_of(self.url), type(getattr(e, "reason", e)).__name__))
        if st == 401:
            raise CliError("The hub doesn't know this computer any more. Pair again.")
        if st == 403 and body.get("error") == "admin_role_needed":
            raise CliError("This computer is paired as a TV, not an admin. Run `catseye_hub.py code --admin` and pair again.")
        if st == 409 and body.get("error") == "moved":
            raise CliError("The hub moved to %s. Pair with it there." % host_of(body.get("moved_to") or ""))
        if st >= 400:
            raise CliError("The hub said no: %s" % body.get("error", st))
        return body

    def decrypt(self, token):
        plain = hubproto.hsc1_decrypt(hubproto.payload_key(self.key, self.nonce), token)
        if plain is None:
            raise CliError("The hub's answer didn't decrypt.")
        return json.loads(plain)

    # records (same sync protocol as the TVs)
    def records(self):
        body = self.call("POST", "/v1/sync", {"now": int(time.time() * 1000), "cursor": 0, "changes": []})
        return {r["k"]: r for r in body.get("changes") or []}

    def live(self, prefix=""):
        return {k: json.loads(r["v"]) for k, r in self.records().items() if r.get("v") is not None and k.startswith(prefix)}

    def put(self, changes):
        """changes: {key: dict or None (delete)}"""
        now = int(time.time() * 1000)
        recs = [{"k": k, "v": None if v is None else json.dumps(v, separators=(",", ":")), "t": now, "o": self.device_id}
                for k, v in changes.items()]
        self.call("POST", "/v1/sync", {"now": now, "cursor": 0, "changes": recs})

    def secrets(self):
        return self.decrypt(self.call("GET", "/v1/admin/secrets")["secrets_enc"])

    def add_login(self, login):
        return self.call("POST", "/v1/logins/add", self.sealed("/v1/logins/add", "login_enc", login))

    def remove_login(self, lid):
        return self.call("POST", "/v1/logins/remove", {"id": lid})

    def set_key(self, name, value):
        return self.call("POST", "/v1/admin/keys", self.sealed("/v1/admin/keys", "value_enc", {"name": name, "value": value}))


class Tv:
    """A TV with no hub: its own setup page, unlocked with the 6-digit code shown on the TV."""

    def __init__(self, url, code):
        self.url = url.rstrip("/")
        if "://" not in self.url:
            self.url = "http://" + self.url
        self.jar = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar))
        data = urllib.parse.urlencode({"code": "".join(ch for ch in code if ch.isdigit())}).encode()
        try:
            self.opener.open(urllib.request.Request(self.url + "/login", data=data, method="POST"), timeout=10)
        except urllib.error.HTTPError as e:
            raise CliError("The TV didn't accept that code (%d). Check the code on the TV." % e.code)
        except (urllib.error.URLError, OSError) as e:
            raise CliError("Can't reach the TV at %s (%s)" % (host_of(self.url), type(getattr(e, "reason", e)).__name__))
        if not any(c.name == "ce_setup" for c in self.jar):
            raise CliError("The TV didn't accept that code. Check the code on the TV.")

    def api(self, path, obj=None):
        st, body = http_json("GET" if obj is None else "POST", self.url + path, obj, opener=self.opener)
        if st >= 400 or body.get("ok") is False:
            raise CliError(body.get("message") or body.get("error") or "The TV said no (%d)" % st)
        return body

    def state(self):
        return self.api("/api/state")["state"]


# --------------------------------------------------------------------------- helpers

def find_profile(profiles, ref):
    """profiles: {id: {...}}; ref: id or name (case-insensitive)."""
    if ref in profiles:
        return ref
    hits = [pid for pid, p in profiles.items() if str(p.get("name", "")).lower() == ref.lower()]
    if not hits:
        raise CliError("No profile called %r. Profiles: %s" % (ref, ", ".join(p.get("name", "?") for p in profiles.values())))
    return hits[0]


def pin_hash(pin, profile_id):
    return hashlib.sha256(("%s:%s" % (profile_id, pin)).encode()).hexdigest()


def read_password(stdin=None):
    stdin = stdin or sys.stdin
    if stdin.isatty():
        return getpass.getpass("Password (not shown): ")
    return stdin.readline().rstrip("\n")


def normalize_server(s):
    s = s.strip().rstrip("/")
    if "://" not in s:
        s = "http://" + s
    return s


def read_json_file(path):
    path = os.path.expanduser(path)
    with open(path) as f:
        return json.load(f)


def provider_check(server, username, password, opener=None):
    """Tests a login against the provider (only when you ask: catseye logins test)."""
    q = urllib.parse.urlencode({"username": username, "password": password})
    try:
        st, body = http_json("GET", normalize_server(server) + "/player_api.php?" + q, opener=opener)
    except CliError:
        return False, "Can't reach %s." % host_of(server)
    info = (body or {}).get("user_info") or {}
    if st != 200 or str(info.get("auth")) != "1":
        return False, "The provider refused that login."
    return True, "Works: %s, %s of %s streams in use." % (info.get("status", "Active"), info.get("active_cons", "?"), info.get("max_connections", "?"))


def ago(ms):
    s = max(0, int(time.time() - ms / 1000))
    return "%ds ago" % s if s < 90 else "%dm ago" % (s // 60) if s < 5400 else "%dh ago" % (s // 3600)


# --------------------------------------------------------------------------- commands

def cmd_pair(a, out):
    url = a.url.rstrip("/")
    if not a.code:  # keeps the code out of shell history and the process list
        a.code = getpass.getpass("Code from `catseye_hub.py code --admin` (not shown): ") if sys.stdin.isatty() else sys.stdin.readline().strip()
    if not hubproto.private_url(url):
        raise CliError("Pair only with a hub on your home network (an http:// address on the LAN or Tailscale).")
    try:
        st, body, secret = hubproto.pair_with_code(url, a.code, a.name, "admin-" + secrets.token_hex(6))
    except hubproto.Untrusted as e:
        raise CliError(str(e))
    except (urllib.error.URLError, OSError) as e:
        raise CliError("Can't reach %s (%s)" % (host_of(url), type(getattr(e, "reason", e)).__name__))
    if st != 200:
        raise CliError({"wrong_code": "That code didn't match. Run `catseye_hub.py code --admin` on the hub for a fresh one.",
                        "too_many_attempts": "Too many tries. Wait a minute.",
                        "pairing_closed": "Too many wrong codes, so the hub closed pairing. Run `catseye_hub.py code --admin` on it to reopen."
                        }.get(body.get("error"), "The hub said no (%s)." % st))
    if body.get("role") != "admin":
        raise CliError("That was a TV code. Run `catseye_hub.py code --admin` on the hub and pair with that one.")
    save_config({"hub_url": url, "secret": secret, "device_id": body["device_id"], "hub_id": body["hub_id"],
                 "hub_name": body.get("name"), "sign_pub": body["sign_pub"], "box_pub": body["box_pub"]}, a.config)
    out("Paired with hub %s (fingerprint %s) as an admin. Saved to %s (only you can read it)." % (
        body.get("name"), body["fingerprint"], a.config or CONFIG))


def backend(a):
    if a.tv:
        if not a.code:
            raise CliError("--tv needs --code (the code on the TV's setup screen)")
        return Tv(a.tv, a.code)
    cfg = load_config(a.config)
    if not cfg.get("secret"):
        raise CliError("This pairing is from before protocol 2. Run `catseye_hub.py code --admin` on the hub and pair again.")
    if not cfg.get("box_pub"):
        raise CliError("This pairing is from before protocol 3. Run `catseye_hub.py code --admin` on the hub and pair again.")
    return Hub(cfg["hub_url"], cfg["secret"], cfg["device_id"], cfg["box_pub"])


def cmd_status(b, a, out):
    if isinstance(b, Tv):
        s = b.state()
        out("TV %s: %d logins, %d profiles, hub: %s" % (s.get("device"), len(s.get("logins", [])), len(s.get("profiles", [])), s.get("hub", {}).get("status")))
        return
    st = b.call("GET", "/v1/admin/status")
    out("Hub %s (version %s, fingerprint %s): %d logins%s" % (st["hub"]["name"], st["hub"]["version"], st["hub"].get("fingerprint"),
        st.get("logins", 0), ", pairing closed (run code on the hub)" if st.get("pairing_closed") else ""))
    for d in st["devices"]:
        now = d.get("now")
        out("  %-22s %-16s %-6s seen %-8s %s" % (d["name"], d.get("id") or "-", d["role"], ago(d["last_seen"] or 0),
                                         ("%s%s%s" % (now.get("screen"), (": " + now["title"]) if now.get("title") else "", (" (v%s)" % now["version"]) if now.get("version") else "")) if now else ""))
    stream_lines(st, out)


def stream_lines(st, out):
    """Which TV holds which login, each TV's home login and priority, and preemptions in the last hour. Labels only."""
    if st.get("login_order"):
        out("  Household order: %s" % ", ".join(st["login_order"]))
    for d in st["devices"]:
        if d.get("role") == "hub":
            continue
        if d.get("priority") or d.get("home_login"):
            out("  %s: %s%s" % (d["name"], "priority TV" if d.get("priority") else "not priority",
                                ", home login " + d["home_login"] if d.get("home_login") else ", no home login"))
    for l in st["leases"]:
        out("  stream: %s is using %s (%s%s)" % (l["device"], l["login"], l["purpose"], ", starting" if l.get("pending") else ""))
    if not st["leases"]:
        out("  No streams in use.")
    for e in st.get("preemptions") or []:
        out("  moved %s ago: %s took %s from %s" % (ago_s(e["ago_s"]), e["by"], e["login"], e["from"]))


def ago_s(sec):
    return "%d s" % sec if sec < 60 else "%d min" % (sec // 60)


def find_login(b, ref):
    logins = [l for l in b.secrets().get("logins") or [] if isinstance(l, dict)]
    hits = [l for l in logins if ref in (l.get("id"), l.get("label"))] or [l for l in logins if str(l.get("label", "")).lower() == ref.lower()]
    if len(hits) != 1:
        raise CliError("No single login called %r. Logins: %s" % (ref, ", ".join(str(l.get("label")) for l in logins)))
    return hits[0]


def cmd_device_prefs(b, a, out):
    if not (a.device and a.value):
        raise CliError("devices %s needs a device and %s" % (a.action, "a login (or none)" if a.action == "home-login" else "on or off"))
    if a.action == "priority":
        if a.value not in ("on", "off"):
            raise CliError("priority is on or off")
        r = b.call("POST", "/v1/admin/devices/prefs", {"device": a.device, "priority": a.value == "on"})
        out("%s is %s." % (r["device"], "the priority TV: it takes a stream when both are in use" if r["priority"] else "not a priority TV"))
        return
    if a.value.lower() == "none":
        r = b.call("POST", "/v1/admin/devices/prefs", {"device": a.device, "home_login": None})
        out("%s has no home login (it takes the first free one in household order)." % r["device"])
        return
    l = find_login(b, a.value)
    r = b.call("POST", "/v1/admin/devices/prefs", {"device": a.device, "home_login": l["id"]})
    out("%s prefers %s." % (r["device"], l.get("label")))


def cmd_devices(b, a, out, playing_only=False):
    if isinstance(b, Tv):
        raise CliError("devices needs a hub")
    if getattr(a, "action", None) == "rename":
        if len(a.args) != 2:
            raise CliError("devices rename needs the device (its name or id) and the new name")
        try:
            r = b.call("POST", "/v1/admin/devices/rename", {"device": a.args[0], "name": a.args[1]})
        except CliError as e:
            msg = str(e)
            if "ambiguous" in msg:
                raise CliError("More than one device is called %s. Use its id (catseye status lists them)." % a.args[0])
            if "name_taken" in msg:
                raise CliError("Another device is already called %s." % a.args[1])
            if "no_device" in msg:
                raise CliError("No device called %s." % a.args[0])
            raise
        out("Renamed %s to %s." % (r.get("id"), r.get("name")))
        return
    if getattr(a, "action", None) == "remove":
        if len(a.args) != 1:
            raise CliError("devices remove needs the device (its name or id)")
        try:
            r = b.call("POST", "/v1/admin/devices/remove", {"device": a.args[0]})
        except CliError as e:
            msg = str(e)
            if "ambiguous" in msg:
                raise CliError("More than one device is called %s. Use its id (catseye status lists them)." % a.args[0])
            if "no_device" in msg:
                raise CliError("No device called %s." % a.args[0])
            if "cannot_remove" in msg:
                raise CliError("That's this catseye tool's own pairing; it can't remove itself.")
            raise
        out("Removed %s (%s). It has to pair again to come back." % (r.get("name"), r.get("id")))
        return
    if getattr(a, "action", None) in ("home-login", "priority"):
        a.device = a.args[0] if len(a.args) > 0 else None
        a.value = a.args[1] if len(a.args) > 1 else None
        if len(a.args) > 2:
            raise CliError("devices %s takes a device and one value" % a.action)
        return cmd_device_prefs(b, a, out)
    st = b.call("GET", "/v1/admin/status")
    shown = 0
    for d in st["devices"]:
        now = d.get("now") or {}
        if playing_only and not (now.get("screen") in ("Live TV", "Player") and now.get("title")):
            continue
        shown += 1
        out("%s: %s%s%s" % (d["name"], now.get("screen") or "not reporting", (" — " + now["title"]) if now.get("title") else "",
                            (" (profile %s)" % now["profile"]) if now.get("profile") else ""))
    if playing_only and not shown:
        out("Nothing is playing.")
    stream_lines(st, out)


def cmd_logins(b, a, out):
    if isinstance(b, Tv):
        if a.action in ("rename", "order"):
            raise CliError("logins %s needs a hub (on a TV with no hub, use Settings > Streams on this TV)" % a.action)
        logins = b.state().get("logins", [])
        if a.action == "list":
            for l in logins:
                out("%s  %s  on %s" % (l["id"], l["label"], host_of(l.get("host") or l.get("server") or "")))
        elif a.action == "add":
            out(b.api("/api/logins/add", {"label": a.label or "", "server": a.server, "username": a.username, "password": read_password()})["message"])
        else:
            lid = next((l["id"] for l in logins if a.ref in (l["id"], l["label"])), None) or a.ref
            out(b.api("/api/logins/" + ("test" if a.action == "test" else "remove"), {"id": lid})["message"])
        return
    if a.action == "add":
        if not (a.server and a.username):
            raise CliError("add needs --server and --username (the password is read from stdin or a prompt)")
        label = a.label or ""
        r = b.add_login({"label": label, "server": normalize_server(a.server), "username": a.username, "password": read_password()})
        out("Login %s added. Every TV can lease it now." % (label or r.get("id")))
        return
    logins = [l for l in b.secrets().get("logins") or [] if isinstance(l, dict)]
    if a.action == "list":
        if not logins:
            out("No logins yet.")
        for l in logins:
            out("%s  %s  on %s" % (l.get("id"), l.get("label"), host_of(l.get("server") or "")))
        return
    if a.action == "order":
        ids = [find_login(b, r.strip())["id"] for r in a.ref.split(",") if r.strip()]
        r = b.call("POST", "/v1/admin/logins/order", {"ids": ids})
        labels = {l.get("id"): l.get("label") for l in logins}
        out("Household order: %s." % ", ".join(str(labels.get(i)) for i in r["order"]))
        return
    match = [l for l in logins if a.ref in (l.get("id"), l.get("label"))]
    if not match:
        raise CliError("No login %r." % a.ref)
    if a.action == "remove":
        b.remove_login(match[0]["id"])
        out("Removed %s." % match[0].get("label"))
    elif a.action == "rename":
        if not a.new_name:
            raise CliError("rename needs the new name")
        b.call("POST", "/v1/admin/logins/rename", {"id": match[0]["id"], "label": a.new_name})
        out("Renamed %s to %s." % (match[0].get("label"), a.new_name))
    elif a.action == "test":
        ok, msg = provider_check(match[0]["server"], match[0]["username"], match[0].get("password", ""))
        out(msg)


def cmd_profiles(b, a, out):
    if isinstance(b, Tv):
        profs = {p["id"]: p for p in b.state().get("profiles", [])}
        if a.action == "list":
            for pid, p in profs.items():
                out("%s  %s%s  %s  %s" % (pid, p["name"], " (PIN)" if p.get("pin") else "", p.get("color"), p.get("avatar") or "initial"))
            return
        if a.action == "add":
            out(b.api("/api/profiles/add", {"name": a.args[0]})["message"]); return
        pid = find_profile(profs, a.args[0])
        if a.action == "rename":
            out(b.api("/api/profiles/rename", {"id": pid, "name": a.args[1]})["message"])
        elif a.action == "pin":
            out(b.api("/api/profiles/pin", {"id": pid, "pin": "" if a.args[1] == "off" else a.args[1]})["message"])
        elif a.action == "avatar":
            out(b.api("/api/profiles/look", {"id": pid, "avatar": None if a.args[1] == "initial" else a.args[1]})["message"])
        elif a.action == "color":
            out(b.api("/api/profiles/look", {"id": pid, "color": a.args[1]})["message"])
        return
    profs = {k[len("profile/"):]: v for k, v in b.live("profile/").items()}
    if a.action == "list":
        for pid, p in sorted(profs.items(), key=lambda kv: kv[1].get("order", 0)):
            col = p.get("color")
            out("%s  %s%s  %s  %s" % (pid, p.get("name"), " (PIN)" if p.get("pin") else "", "#%06X" % (col & 0xFFFFFF) if isinstance(col, int) else "default color",
                                       p.get("avatar") or "initial"))
        return
    if a.action == "add":
        pid = secrets.token_hex(6)
        b.put({"profile/" + pid: {"name": a.args[0][:24], "pin": "", "order": int(time.time() * 1000)}})
        out("Added profile %s." % a.args[0]); return
    pid = find_profile(profs, a.args[0])
    p = dict(profs[pid])
    if a.action == "rename":
        p["name"] = a.args[1][:24]
    elif a.action == "pin":
        if a.args[1] != "off" and not (len(a.args[1]) == 4 and a.args[1].isdigit()):
            raise CliError("A PIN is 4 digits, or 'off'.")
        p["pin"] = "" if a.args[1] == "off" else pin_hash(a.args[1], pid)
        # 1.51: when the PIN was last changed. Later than all that's known, so no TV takes the old PIN for the newer one.
        p["pinAt"] = max(int(time.time() * 1000), (p.get("pinAt") or 0) + 1, b.records()["profile/" + pid]["t"] + 1)
    elif a.action == "avatar":
        p["avatar"] = None if a.args[1] == "initial" else a.args[1]
    elif a.action == "color":
        h = a.args[1].lstrip("#")
        if len(h) != 6:
            raise CliError("A color looks like #FFB020.")
        p["color"] = int(h, 16) | 0xFF000000  # ARGB, as the app stores it
    b.put({"profile/" + pid: p})
    out("Saved %s." % p.get("name"))


TEAM_KEY = re.compile(r"^(nfl|nba|nhl|mlb|ncaa)\.[a-z]{1,5}$")


def cmd_teams(b, a, out):
    if a.action in ("list", "clean"):
        if isinstance(b, Tv):
            st = b.state()
            cur, odd = st.get("teams") or [], st.get("unreadableTeams") or []
        else:
            stored = (b.live("cfg/teams").get("cfg/teams") or {}).get("teams") or []
            cur, odd = [k for k in stored if TEAM_KEY.match(k)], [k for k in stored if not TEAM_KEY.match(k)]
        if a.action == "list":
            out(", ".join(cur) if cur else "Default teams")
            # Review 1.18-b LOW C: entries that name no team are shown, so they can be dropped (teams clean).
            if odd:
                out("Kept, can't tell which team: %s (catseye teams clean drops them)" % ", ".join(k[:40] for k in odd))
            return
        if not odd:
            out("Nothing to drop.")
        elif isinstance(b, Tv):
            out(b.api("/api/teams/drop-unreadable", {})["message"])
        else:
            b.put({"cfg/teams": {"teams": cur}})
            out("Dropped %d entr%s that named no team." % (len(odd), "y" if len(odd) == 1 else "ies"))
        return
    keys = [k.strip() for k in (a.teams or "").split(",") if k.strip()]
    # 1.18: keys only ("nfl.den"). On 2026-11-30 a list of display names reached cfg/teams; the TV couldn't read it and
    # a later save emptied it. Names are refused here so that can't recur (the TV maps old names on read).
    bad = [k for k in keys if not TEAM_KEY.match(k)]
    if bad:
        raise CliError("Not team keys: %s. Use keys like nfl.den, nba.den, nhl.col, mlb.mil, ncaa.wis." % ", ".join(k[:40] for k in bad[:5]))
    # Review 1.18-b MED B: an empty list (no argument, or ",") would empty the household's teams. Only with --clear.
    if not keys and not getattr(a, "clear", False):
        raise CliError("No teams given. That would remove every team; add --clear to do that on purpose.")
    if isinstance(b, Tv):
        out(b.api("/api/teams", {"teams": keys, "clear": not keys})["message"])
    else:
        b.put({"cfg/teams": {"teams": keys}})
        out("Teams saved: %s" % (", ".join(keys) if keys else "none"))


def cmd_lineup(b, a, out):
    if isinstance(b, Tv):
        lu = b.state()["lineup"]
        hidden = set(c["name"] for c in lu["categories"] if c["hidden"])
        hidden = hidden | {a.category} if a.action == "hide" else hidden - {a.category}
        out(b.api("/api/lineup", {"hidden": sorted(hidden), "only": lu.get("only") or ""})["message"]); return
    profs = {k[len("profile/"):]: v for k, v in b.live("profile/").items()}
    pid = find_profile(profs, a.profile)
    key = "p/%s/lineup/rules" % pid
    rules = b.live(key).get(key) or {"cats": [], "langs": [], "only": None}
    cats = set(rules.get("cats") or [])
    c = a.category.strip().lower()
    cats = cats | {c} if a.action == "hide" else cats - {c}
    rules["cats"] = sorted(cats)
    changes = {key: rules}
    if a.action == "show":
        # 1.14 TVs keep a section hidden on the TV in its own record (p/<profile>/lineup/hide "secs", keys like
        # "l:fr | cinema"); showing it here clears it there too (review L5).
        hkey = "p/%s/lineup/hide" % pid
        hide = b.live(hkey).get(hkey)
        if isinstance(hide, dict) and isinstance(hide.get("secs"), list):
            secs = [x for x in hide["secs"] if not (isinstance(x, str) and x.split(":", 1)[-1] == c)]
            if len(secs) != len(hide["secs"]):
                hide = dict(hide); hide["secs"] = secs
                changes[hkey] = hide
    b.put(changes)
    out("%s %s for %s." % ("Hidden" if a.action == "hide" else "Showing", a.category, profs[pid].get("name")))


def cmd_home(b, a, out):
    if isinstance(b, Tv):
        raise CliError("home pin/reset needs a hub (or use the TV)")
    profs = {k[len("profile/"):]: v for k, v in b.live("profile/").items()}
    pid = find_profile(profs, a.profile)
    pins_key = "p/%s/home/pins" % pid
    if a.action == "pin":
        pins = (b.live(pins_key).get(pins_key) or {}).get("pins") or {}
        pins[a.row] = int(a.position)
        b.put({pins_key: {"pins": pins}})
        out("Pinned %s at position %s for %s." % (a.row, a.position, profs[pid].get("name")))
    else:
        changes = {"p/%s/home/learned" % pid: None}
        if a.unpin:
            changes[pins_key] = None
        b.put(changes)
        out("Home reset for %s%s." % (profs[pid].get("name"), " (pins cleared)" if a.unpin else " (pins kept)"))


def cmd_keys(b, a, out, which):
    path = a.from_file or ("~/.config/cats-eye/opensubtitles.json" if which == "subtitles" else "~/.config/cats-eye/tmdb.json")
    data = read_json_file(path)
    if which == "subtitles":
        val = {"key": data.get("api_key") or data.get("key") or "", "username": data.get("username") or "", "password": data.get("password") or ""}
        if not val["key"]:
            raise CliError("No api_key in %s" % path)
        if isinstance(b, Tv):
            out(b.api("/api/opensubtitles", val)["message"]); return
        b.set_key("opensubtitles", val)
        out("OpenSubtitles key saved on the hub. TVs pick it up on their next sync.")
    else:
        key = data.get("api_key_v3") or data.get("read_access_token") or data.get("key")
        if not key:
            raise CliError("No api_key_v3 or read_access_token in %s" % path)
        if isinstance(b, Tv):
            out(b.api("/api/tmdb", {"key": key})["message"]); return
        b.set_key("tmdb", {"key": key})
        out("TMDB key saved on the hub. TVs pick it up on their next sync.")


def cmd_feeds(b, a, out):
    """Which devices may see Bets and Fantasy. Counts and times only; never the data itself."""
    if isinstance(b, Tv):
        raise CliError("Bets and Fantasy need a Pi hub.")
    if a.action == "status":
        st = b.call("GET", "/v1/admin/feeds")
        for name in ("bets", "fantasy"):
            f = st.get(name) or {}
            what = "no snapshot from catseye-feeds yet" if not f.get("snapshot") else "%s rows, updated %s%s" % (
                f.get("rows") if f.get("rows") is not None else "?", ago(f["as_of"]) if f.get("as_of") else "?", ", error " + f["error"] if f.get("error") else "")
            out("%s: %d device(s) allowed; %s" % (name.title(), f.get("allowed_devices", 0), what))
        return
    if not (a.bets or a.fantasy):
        raise CliError("Name a device: --bets DEVICE and/or --fantasy DEVICE")
    devices = b.call("GET", "/v1/admin/devices").get("devices") or []

    def find(ref):
        hits = [d for d in devices if d.get("id") == ref or str(d.get("name", "")).lower() == ref.lower()]
        if len(hits) != 1:
            raise CliError("No single device called %r. Devices: %s" % (ref, ", ".join(str(d.get("name")) for d in devices)))
        if hits[0].get("role") not in ("device", "admin"):
            raise CliError("%s isn't a TV." % hits[0].get("name"))
        return hits[0]
    cur = {k: list(v) for k, v in ((b.secrets().get("feeds") or {}).items()) if k in ("bets", "fantasy")}
    changed = []
    for name, ref in (("bets", a.bets), ("fantasy", a.fantasy)):
        if not ref:
            continue
        d = find(ref)
        ids = [x for x in cur.get(name, []) if x != d["id"]]
        if a.action == "allow":
            ids.append(d["id"])
        cur[name] = ids
        changed.append("%s %s %s" % (d.get("name"), "may now see" if a.action == "allow" else "no longer sees", name.title()))
    b.set_key("feeds", cur)
    for line in changed:
        out(line + ".")


def _feeds_module():
    try:
        import catseye_feeds
        return catseye_feeds
    except ImportError:
        raise CliError("catseye_feeds.py isn't next to this CLI. Run this on the Pi where catseye-feeds is installed.")


def cmd_kalshi_local(a, out):
    """On the Pi, with sudo: copy the Kalshi key into /etc/catseye-feeds. Nothing goes over the network; nothing secret is printed."""
    f = _feeds_module()
    try:
        kind = f.install_kalshi(a.path or "~/.config/cats-eye-kalshi", config_dir=a.feeds_config)
    except f.KeyProblem as e:
        raise CliError(f.HINTS.get(str(e), str(e)))
    except PermissionError:
        raise CliError("Needs sudo on the Pi (it writes /etc/catseye-feeds).")
    out("Kalshi %s key installed for catseye-feeds (mode 600). The hub never sees it. Delete the home-folder copy when you're ready." % kind)


def cmd_fantasy_local(a, out):
    f = _feeds_module()
    try:
        lg, tm, ss = f.install_fantasy(a.from_file or "~/.config/cats-eye-espn/espn.json", a.league, a.team, a.season, config_dir=a.feeds_config)
    except f.KeyProblem as e:
        raise CliError(f.HINTS.get(str(e), str(e)))
    except PermissionError:
        raise CliError("Needs sudo on the Pi (it writes /etc/catseye-feeds).")
    out("ESPN fantasy installed for team %d, season %d (mode 600). The cookies stay with catseye-feeds." % (tm, ss))


def cmd_settings(b, a, out):
    if isinstance(b, Tv):
        raise CliError("settings needs a hub")
    if a.action == "admin-pin":
        # The household admin PIN: TVs need it to change priority or the household's logins. Never in argv.
        if a.off:
            b.call("POST", "/v1/admin/pin", b.sealed("/v1/admin/pin", "pin_enc", {"pin": None}))
            out("Household admin PIN removed. Only this CLI changes priority and logins now.")
            return
        stdin = sys.stdin
        pin = getpass.getpass("Household admin PIN (4 to 8 digits, not shown): ") if stdin.isatty() else stdin.readline().strip()
        if not hubproto.PIN_RE.fullmatch(pin or ""):
            raise CliError("The PIN is 4 to 8 digits.")
        b.call("POST", "/v1/admin/pin", b.sealed("/v1/admin/pin", "pin_enc", {"pin": pin}))
        out("Household admin PIN set. A TV asks for it to change priority or the household's logins.")
        return
    if not a.key:
        raise CliError("settings %s needs a key" % a.action)
    if a.action == "get":
        v = b.live(a.key).get(a.key)
        out(json.dumps(v, indent=1) if v is not None else "(not set)")
    else:
        try:
            v = json.loads(a.value)
        except ValueError:
            raise CliError("The value must be JSON, for example '{\"layout\":\"CINEMA\"}'")
        b.put({a.key: v})
        out("Saved %s." % a.key)


def cmd_export(b, a, out):
    if isinstance(b, Tv):
        raise CliError("export needs a hub (the TV setup page has its own backup)")
    data = {"format": "catseye-export", "version": 1, "records": {k: json.loads(r["v"]) for k, r in b.records().items() if r.get("v") is not None}}
    if a.with_logins:
        data["secrets"] = b.secrets()
    write_private(a.file, json.dumps(data, indent=1))
    out("Exported %d records%s to %s (only you can read it)." % (len(data["records"]), " and the logins" if a.with_logins else "", a.file))


def plain_list(k, v):
    """An episode list without its episodes' times (1.51, Google Drive): restored as made now, not as old as the export."""
    if isinstance(v, dict) and re.match(r"p/[^/]+/(watched|seen)/", k):
        return {x: y for x, y in v.items() if x not in ("marks", "all")}
    return v


def cmd_import(b, a, out):
    if isinstance(b, Tv):
        raise CliError("import needs a hub")
    data = read_json_file(a.file)
    if data.get("format") != "catseye-export":
        raise CliError("That isn't a catseye export file.")
    b.put({k: plain_list(k, v) for k, v in (data.get("records") or {}).items()})
    if data.get("secrets"):
        sec = b.secrets()
        known = {l.get("id") for l in sec.get("logins") or []}
        for l in data["secrets"].get("logins") or []:
            if isinstance(l, dict) and l.get("id") not in known:
                b.add_login({k: l.get(k) for k in ("id", "label", "server", "username", "password")})
        for k in ("opensubtitles", "tmdb"):
            if data["secrets"].get(k) and not sec.get(k):
                b.set_key(k, data["secrets"][k])
    out("Imported %d records%s." % (len(data.get("records") or {}), " and logins" if data.get("secrets") else ""))


def cmd_reports(b, a, out):
    if isinstance(b, Tv):
        raise CliError("reports needs a hub")
    if a.id:
        reps = b.call("GET", "/v1/admin/reports?id=" + urllib.parse.quote(a.id))["reports"]
        if not reps:
            raise CliError("No report %r." % a.id)
        out(json.dumps(reps[0].get("report"), indent=1))
        return
    reps = b.call("GET", "/v1/admin/reports")["reports"]
    if not reps:
        out("No problem reports yet.")
    for r in reps:
        out("%s  %s  %s %s  %s" % (r.get("id"), r.get("device"), r.get("app"), r.get("version"), (r.get("summary") or "")[:70]))


def cmd_invite(b, a, out):
    if isinstance(b, Tv):
        raise CliError("invites need a hub")
    if a.action == "approve":
        if not a.code_arg:
            raise CliError("invite approve needs the code shown on the TV")
        before = {x["device_name"]: x["result"] for x in b.call("GET", "/v1/admin/invites").get("results") or []}
        r = b.call("POST", "/v1/admin/invite/approve", b.sealed("/v1/admin/invite/approve", "code_enc", {"code": a.code_arg}))
        # The TV proves it showed that code by finishing the exchange; only then is it in.
        for _ in range(int(a.wait * 2)):
            now = {x["device_name"]: x["result"] for x in b.call("GET", "/v1/admin/invites").get("results") or []}
            done = {n: v for n, v in now.items() if before.get(n) != v}
            if done:
                name, result = next(iter(done.items()))
                if result == "joined":
                    out("Approved. %s joined the hub." % name)
                else:
                    out("That code didn't match the one on %s. Check the TV and run approve again." % name)
                return dict(r, device_name=name, result=result)
            time.sleep(0.5)
        out("Sent. The TV hasn't finished joining yet; run `catseye invites` in a moment to check.")
        return r
    if not a.device_name:
        raise CliError("invite needs --device-name (the name the TV shows under Settings, Household)")
    inv = b.call("POST", "/v1/admin/invite", {"device_name": a.device_name})
    out("Invite ready for %s. Next time Cats Eye opens there it shows this hub's fingerprint %s and a code; "
        "check the fingerprint, then run: catseye invite approve <that code>. Expires in 72 hours." % (a.device_name, inv.get("fingerprint")))
    return inv


def cmd_invites(b, a, out):
    if isinstance(b, Tv):
        raise CliError("invites need a hub")
    body = b.call("GET", "/v1/admin/invites")
    for i in body["invites"]:
        out("invite for %s, expires in %dh" % (i["device_name"], max(0, (i["expires"] / 1000 - time.time()) // 3600)))
    for p in body.get("pending") or []:
        out("waiting for approval: %s (%ds ago). Run: catseye invite approve <code on that TV>" % (p["device_name"], p["age_s"]))
    for u in body.get("unpaired_seen") or []:
        out("unpaired TV seen: %s (%s). Invite it: catseye invite --device-name %r" % (u["name"], ago(u["at"]), u["name"]))
    if not body["invites"] and not body.get("unpaired_seen") and not body.get("pending"):
        out("No invites and no unpaired TVs seen.")


# --------------------------------------------------------------------------- main

def parser():
    ap = argparse.ArgumentParser(prog="catseye", description="Run a Cats Eye household from a computer. Never drives a TV screen.")
    ap.add_argument("--config", default=None, help=argparse.SUPPRESS)
    ap.add_argument("--tv", help="a TV with no hub: its setup address, like catseye.local:8770")
    ap.add_argument("--code", help="the code shown on that TV")
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("pair"); p.add_argument("url"); p.add_argument("code", nargs="?", help="or leave it out to type it at a prompt"); p.add_argument("--name", default="Admin (catseye CLI)")
    sub.add_parser("status"); sub.add_parser("now-playing")
    p = sub.add_parser("devices"); p.add_argument("action", nargs="?", choices=["rename", "remove", "home-login", "priority"]); p.add_argument("args", nargs="*")
    p = sub.add_parser("logins"); p.add_argument("action", choices=["list", "add", "test", "remove", "rename", "order"]); p.add_argument("ref", nargs="?")
    p.add_argument("new_name", nargs="?")
    p.add_argument("--label"); p.add_argument("--server"); p.add_argument("--username")
    p = sub.add_parser("profiles"); p.add_argument("action", choices=["list", "add", "rename", "avatar", "color", "pin"]); p.add_argument("args", nargs="*")
    p = sub.add_parser("teams"); p.add_argument("action", choices=["list", "set", "clean"]); p.add_argument("teams", nargs="?")
    p.add_argument("--clear", action="store_true", help="with set and no teams: remove every team on purpose")
    p = sub.add_parser("lineup"); p.add_argument("action", choices=["hide", "show"]); p.add_argument("profile"); p.add_argument("category")
    p = sub.add_parser("home"); p.add_argument("action", choices=["pin", "reset"]); p.add_argument("profile"); p.add_argument("row", nargs="?")
    p.add_argument("position", nargs="?", default="2"); p.add_argument("--unpin", action="store_true")
    for name in ("subtitles", "tmdb"):
        p = sub.add_parser(name); p.add_argument("action", choices=["set-key"]); p.add_argument("--from-file", nargs="?", const="", default="")
    p = sub.add_parser("feeds", help="which TVs may see Bets (open Kalshi positions) and Fantasy"); p.add_argument("action", choices=["allow", "deny", "status"])
    p.add_argument("--bets", help="the TV (name or id) that may see your open Kalshi positions in the companion's Bets tab")
    p.add_argument("--fantasy", help="the TV (name or id) that may see Fantasy")
    p = sub.add_parser("kalshi", help="on the Pi: install the read-only Kalshi key the Bets feed uses")
    p.add_argument("action", choices=["set-key-path"]); p.add_argument("path", nargs="?")
    p.add_argument("--feeds-config", default=None, help=argparse.SUPPRESS)
    p = sub.add_parser("fantasy"); p.add_argument("action", choices=["set"]); p.add_argument("--from-file", nargs="?", const="", default="")
    p.add_argument("--league", type=int); p.add_argument("--team", type=int); p.add_argument("--season", type=int)
    p.add_argument("--feeds-config", default=None, help=argparse.SUPPRESS)
    p = sub.add_parser("settings"); p.add_argument("action", choices=["get", "set", "admin-pin"]); p.add_argument("key", nargs="?"); p.add_argument("value", nargs="?")
    p.add_argument("--off", action="store_true", help="admin-pin: remove the PIN")
    p = sub.add_parser("export"); p.add_argument("file"); p.add_argument("--with-logins", action="store_true")
    p = sub.add_parser("import"); p.add_argument("file")
    p = sub.add_parser("reports"); p.add_argument("id", nargs="?")
    p = sub.add_parser("invite"); p.add_argument("action", nargs="?", choices=["create", "approve"], default="create")
    p.add_argument("code_arg", nargs="?", metavar="CODE"); p.add_argument("--device-name")
    p.add_argument("--wait", type=float, default=30, help="approve: seconds to wait for the TV to finish joining")
    sub.add_parser("invites")
    return ap


def main(argv=None, out=print):
    a = parser().parse_args(argv)
    try:
        if a.cmd == "pair":
            return cmd_pair(a, out)
        if a.cmd == "kalshi":  # local to the Pi: the key never crosses the network
            return cmd_kalshi_local(a, out) or 0
        if a.cmd == "fantasy":
            return cmd_fantasy_local(a, out) or 0
        b = backend(a)
        if a.cmd == "status":
            cmd_status(b, a, out)
        elif a.cmd == "devices":
            cmd_devices(b, a, out)
        elif a.cmd == "now-playing":
            cmd_devices(b, a, out, playing_only=True)
        elif a.cmd == "logins":
            if a.action in ("test", "remove", "rename", "order") and not a.ref:
                raise CliError("Which login? Give its label or id.")
            cmd_logins(b, a, out)
        elif a.cmd == "profiles":
            need = {"list": 0, "add": 1, "rename": 2, "avatar": 2, "color": 2, "pin": 2}[a.action]
            if len(a.args) < need:
                raise CliError("profiles %s needs %d argument(s)" % (a.action, need))
            cmd_profiles(b, a, out)
        elif a.cmd == "teams":
            cmd_teams(b, a, out)
        elif a.cmd == "lineup":
            cmd_lineup(b, a, out)
        elif a.cmd == "home":
            if a.action == "pin" and not a.row:
                raise CliError("home pin needs a row id, like my_shows")
            cmd_home(b, a, out)
        elif a.cmd in ("subtitles", "tmdb"):
            cmd_keys(b, a, out, a.cmd)
        elif a.cmd == "feeds":
            cmd_feeds(b, a, out)
        elif a.cmd == "settings":
            cmd_settings(b, a, out)
        elif a.cmd == "export":
            cmd_export(b, a, out)
        elif a.cmd == "import":
            cmd_import(b, a, out)
        elif a.cmd == "reports":
            cmd_reports(b, a, out)
        elif a.cmd == "invite":
            cmd_invite(b, a, out)
        elif a.cmd == "invites":
            cmd_invites(b, a, out)
        return 0
    except CliError as e:
        out("catseye: %s" % e)
        return 2


if __name__ == "__main__":
    sys.exit(main() or 0)
