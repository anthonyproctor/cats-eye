# Cats Eye home hub

One small Python file (`catseye_hub.py`) that keeps profiles, lists, history and resume points in step across
the TVs in the house, holds the shared provider logins (encrypted), and hands out stream leases so two TVs never
fight over one login. Python 3 and SQLite plus Debian's `python3-cryptography` (apt, 38 or newer; `install.sh`
installs it, never pip). It idles at a few MB of RAM,
which suits a Raspberry Pi 3.

Sync only works while the hub is on. If it's off, every TV keeps working on its own and catches up later.

**Playing without the hub (1.50 TVs).** With the hub off, or a TV taken away from home, a TV plays on the login saved on
it, once your TV service says nobody else is using that login. If somebody is, it says so and doesn't start; it never stops
the other screen. A stream that's already playing when the hub goes keeps playing. When the hub is back, the stream gets its
lease with no break in the picture. TVs that have the same login saved can't both play while the hub is off, and side by
side waits for the hub. A TV you removed (`catseye devices remove`) stays shut out once it has heard so from the hub.
Older TVs play nothing on a household login until the hub answers. This needs no new hub: 1.40.1 works.

**Update the hub and the TVs together (1.17).** Stream priority needs both: a 1.17 hub tells a bumped TV through
its heartbeat, which a 1.17 TV sends every 2 s while playing. A 1.16 TV still stops when bumped, but only after its
15 s beat, so for those seconds the provider could see two connections on one login.

**Update the hub with the TVs for 1.38.** The setup code, making the household PIN on a TV, Add a TV, a TV naming
itself, the hub's "Cats Eye hub" default name and the pairing limits are all in the 1.38 hub. Rerun `install.sh` (below).
Your data, devices and logins stay. The hub code didn't change in 1.39 (only the installer's pinned tag moved), so a
1.38 hub works with 1.39 TVs. A TV that finds a hub older than 1.38 says "Your hub needs an update first."

## Raspberry Pi (Raspberry Pi OS or Debian)

The installer pins one release and checks every file's checksum before installing it. The command below is for
v1.40.1, the release this README ships with. For a newer release, use its tag from the project's releases page, so the
hub matches your TVs. Priority TV and preferred logins need a 1.17 or newer hub.

```sh
curl -fsSLO https://raw.githubusercontent.com/anthonyproctor/cats-eye/v1.40.1/hub/install.sh
less install.sh && sudo bash install.sh
```

The hub is called "Cats Eye hub" unless you name it: `sudo bash install.sh --name "Basement hub"`. A first install
ends by printing a one-time **setup code**. On your first TV, choose **Use my home hub** on the sign in screen and
type it. For 60 minutes after it joins, and only while no household PIN exists, that TV can make the PIN (Settings >
Hub and sync > Streams on this TV).

Or by hand: copy `catseye_hub.py` to `/opt/catseye-hub/`, `catseye-hub.service` to `/etc/systemd/system/`,
create the `catseye` user and `sudo -u catseye python3 /opt/catseye-hub/catseye_hub.py key-init --key-file /etc/catseye-hub/hub.key`,
then `systemctl enable --now catseye-hub`. The data folder is kept at mode 700 and the database at 600; the
service never prints a pairing code to the journal.

**Codes** (8 digits, 10 minutes, one use each). The code decides what joins, never the device:

```sh
H="sudo -u catseye python3 /opt/catseye-hub/catseye_hub.py --db /var/lib/catseye-hub/hub.db --key-file /etc/catseye-hub/hub.key"
$H code            # pair a TV (Use my home hub on the sign in screen, or the TV's setup page)
$H code --setup    # a TV that may make the household PIN once (60 minutes, only while none exists)
$H code --admin    # pair the catseye tool on your computer
$H code --move     # let a new hub take over (see below)
$H pin-reset       # forgot the household PIN: removes it; then `code --setup` or `catseye settings admin-pin`
```

A TV that knows the PIN can also add a TV: Settings > Hub and sync > Streams on this TV, type the PIN, then **Add a
TV**. It shows a one-time code for one new TV (10 minutes), which joins as a TV, never as an admin.

Codes print with a space in the middle (like `0229 5344`). `catseye pair` and the TV ignore the space.

**Pairing limits.** Twenty wrong guesses in an hour (codes and invite approvals) close pairing until you run `code`
again. On a TV that is the hub, **New code** in Settings > Hub and sync reopens it. One address can have only 2 pairing
tries going at a time, and a try that isn't finished within 2 minutes counts as a wrong guess. Ten wrong household
PINs in an hour lock PIN changes for the rest of that hour.

**A TV's built-in hub has no household PIN,** so any TV paired with it can add or change the household's logins. A
household PIN needs a Raspberry Pi or computer hub. The output also shows the hub's
fingerprint (like `AB12 CD34`); TVs show the same fingerprint, so you can tell it's your hub.

**Back up `/etc/catseye-hub/hub.key` separately from the database.** It encrypts the stored logins, each
device's key and the codes; without it the logins can't be read (lists and history don't need it).

**How TVs trust the hub.** Pairing proves both sides know the code without sending it. Every request after that
is signed with a key only that TV and the hub have, and every answer is signed back, so a TV sends nothing to a
machine that can't prove it's the hub. mDNS (`--mdns`) only suggests addresses; an address is used only after it
proves itself. Only home-network and Tailscale (100.64.0.0/10) addresses are accepted. Hub traffic is plain HTTP
on the LAN: the logins inside it are encrypted for one device at a time, but someone on your Wi-Fi could see
lists and titles. That's a stated limit (see SECURITY.md).

## Moving the hub here (from a TV, or from another hub)

On the old hub, get a move code: `catseye_hub.py code --move`. If the old hub is a TV, use the "Pairing code for
other TVs" it shows in Settings > Hub and sync. (To move the hub onto a TV instead, open that TV's setup page and use
"Move hub to this TV" under Hub and sync.) Then on this machine:

```sh
$H move-from http://<old hub>:8765 --code 12345678 --self-url http://<this machine>:8765
```

Everything is copied (profiles, lists, history, resume, teams, device keys and the login pool, re-encrypted
with this hub's key). The old hub keeps a signed forwarding note; each TV follows it only to a home-network
address and only after the new hub proves it holds that TV's key. A TV that was the old hub carries on as a
normal TV. Check with `status`: the record count and content fingerprint should match the old hub's.

## Running the household from a computer: `catseye`

`hub/catseye_cli.py` (Python plus `python3-cryptography`, with `catseye_hub.py` next to it) is a paired **admin** client
of the hub. Everything the setup page can do, it can do, without touching a TV:

```sh
alias catseye='python3 /path/to/hub/catseye_cli.py'
catseye pair http://192.168.1.20:8765 12345678     # the code from `code --admin`; saved to ~/.config/cats-eye/admin.json (mode 600)
catseye status                                      # hub, devices, what each TV shows, who holds a stream
catseye devices ; catseye now-playing
catseye logins list                                 # labels and hosts only
catseye logins add --label "Login 2" --server http://host:port --username NAME   # password from stdin or a prompt, never an argument
catseye logins test "Login 2" ; catseye logins remove "Login 2"
catseye logins rename "Login 2" "Second" ; catseye logins order "Main,Second"   # household order: the fallback
catseye devices priority "Living room" on           # a priority TV takes a stream when every login is in use
catseye devices rename "Living room" "Den" ; catseye devices remove "Den"   # remove takes a TV off the hub
catseye devices home-login "Living room" "Main"     # this TV tries Main first (none: no preference)
catseye settings admin-pin                          # the household admin PIN (stdin or a prompt); --off removes it
catseye profiles list | add NAME | rename P NAME | avatar P cat.gray|initial | color P '#E0457B' | pin P 1234|off
catseye teams set nfl.den,nba.den,nhl.col
catseye lineup hide P "FR | Cinema" ; catseye lineup show P "FR | Cinema"
catseye home pin P my_shows 2 ; catseye home reset P [--unpin]
catseye tmdb set-key --from-file ~/.config/cats-eye/tmdb.json
catseye subtitles set-key --from-file ~/.config/cats-eye/opensubtitles.json
catseye settings get KEY ; catseye settings set KEY '{"json": true}'
catseye export backup.json [--with-logins] ; catseye import backup.json
catseye reports [ID]
catseye invite --device-name "Living room" ; catseye invites ; catseye invite approve 12345678
```

- It never prints a password, key, token or provider address (hosts only). Exports are written to a new mode-600
  file and renamed into place; a symlink target is refused.
- TVs report their screen and title to the hub (no stream addresses, no logins), which is what `devices` and
  `now-playing` show.
- **Invites:** `catseye invite --device-name NAME` (a name is required) makes a one-time invite for 72 hours. The
  next time Cats Eye opens on an unpaired TV with that name, it asks once whether to join, showing the hub's
  fingerprint. If you choose Join, the TV shows a code; run `catseye invite approve <code>` and the TV joins and
  merges its data. Its own logins stay on it unless you choose to share them (a separate question). Nobody else
  on the network can claim the invite: without the code on that TV's screen it's useless.
- **A TV with no hub:** `catseye --tv catseye.local:8770 --code 12345678 status` (the code on the TV's setup
  screen) uses that TV's setup page for logins, profiles, teams, lineup and keys.
- **Stream priority (1.17):** each TV may have a home login (tried first) and the admin may make a TV a priority
  TV. When every login is in use, a priority TV takes the stream of the TV that started most recently and isn't
  priority; that TV stops at once and says where its stream went. Priority never bumps another priority TV.
  Defaults: no TV is priority and none has a home login. `status` and `now-playing` show who holds which login,
  each TV's home login and priority, and any move in the last hour. A TV can set its own home login in Settings >
  Streams on this TV; changing its priority or the household's logins there needs the household admin PIN.
- Roles: TVs can sync, lease one login at a time, see login labels and add or remove a login. Reading the whole
  pool, setting keys, invites and reports need the admin role, which only `code --admin` grants.

## Bets and Fantasy for Game Companion (1.9, optional, owner steps)

**Bets is in the app today.** It was cut in 1.17 and came back in 1.23. It's the Game Companion's Bets tab: your open
bets on this game, then on other live games, then this game's lines. The lines come from ESPN with no setup. Your own
open positions come from this fetcher with a read-only Kalshi key, as below. Skip the Kalshi steps if you only want the
lines.

Scores need none of this: the TV gets them from ESPN by itself. Bets (Kalshi, read-only) and Fantasy (your ESPN
league) come from a separate fetcher, `catseye-feeds`, so the hub never holds the Kalshi key or the ESPN cookies
(design: `docs/design/threat-1.9.md`). It has no listening port. These steps are for the owner to run on the Pi;
nothing here is run by an agent.

1. Check on Kalshi's site that the API key is read-only.
2. Install the fetcher and its folders (as root on the Pi, from this folder). The fetcher signs Kalshi requests with
   Python's `cryptography` package from apt (38 or newer; not pip). The hub needs the same package since protocol 3:
   ```
   sudo apt install python3-cryptography
   sudo useradd --system --home /var/lib/catseye-feeds --shell /usr/sbin/nologin catseye-feeds
   sudo install -d -m 755 /opt/catseye-feeds
   sudo install -m 644 catseye_feeds.py /opt/catseye-feeds/
   sudo install -m 644 catseye_feeds.py /opt/catseye-hub/          # lets `catseye kalshi|fantasy` run on the Pi
   sudo install -d -m 700 -o catseye-feeds -g catseye-feeds /etc/catseye-feeds
   sudo install -d -m 755 -o catseye-feeds -g catseye-feeds /var/lib/catseye-feeds
   sudo install -d -m 2750 -o catseye-feeds -g catseye /var/lib/catseye-feeds/out   # setgid: files land in group catseye
   sudo install -d -m 3770 -o catseye-feeds -g catseye /var/lib/catseye-feeds/want
   sudo install -m 644 catseye-feeds.service /etc/systemd/system/
   sudo install -m 644 catseye-hub.service /etc/systemd/system/    # 1.9 adds the feeds paths
   ```
3. Copy the secrets in (they're read from your home folder, written 600 for `catseye-feeds`, never printed):
   ```
   sudo CATSEYE_FEEDS_CONFIG=/etc/catseye-feeds python3 /opt/catseye-feeds/catseye_feeds.py install-kalshi --from ~/.config/cats-eye-kalshi
   sudo CATSEYE_FEEDS_CONFIG=/etc/catseye-feeds python3 /opt/catseye-feeds/catseye_feeds.py install-fantasy \
        --from-file ~/.config/cats-eye-espn/espn.json --league LEAGUE_ID --team TEAM_ID
   ```
   The same steps from the household CLI on the Pi: `sudo catseye kalshi set-key-path ~/.config/cats-eye-kalshi` and
   `sudo catseye fantasy set --from-file ~/.config/cats-eye-espn/espn.json --league LEAGUE_ID --team TEAM_ID`.
   When it works, delete the home-folder copies if you like.
4. Start it and let a TV see it (nobody can until you allow them):
   ```
   sudo systemctl daemon-reload && sudo systemctl enable --now catseye-feeds && sudo systemctl restart catseye-hub
   catseye feeds allow --bets "Living room TV" --fantasy "Living room TV"
   catseye feeds status
   ```
5. Check the separation: `sudo -u catseye-feeds cat /etc/catseye-hub/hub.key` and `sudo -u catseye cat
   /etc/catseye-feeds/espn.json` must both fail.

The fetcher only runs a feed while a TV asked for it in the last 5 minutes, GET only, to Kalshi's API host and
ESPN's fantasy read host, with no redirects. Bets: once a minute. Fantasy (1.33): every minute while a game with a
player from either lineup is on, every 5 minutes otherwise, every 6 hours off-season. After a hub move, run
`catseye feeds allow` again (the allow list doesn't move).

When the ESPN cookies change (a password change, "sign out everywhere", or they expire), Fantasy keeps the last data,
says it needs a fresh ESPN login, and the fetcher stops calling ESPN after three refusals in a row. Sign in to espn.com
again, update the cookie file on your Mac, then copy it over with `espn-push.sh` (1.33):
```
CATSEYE_HUB_SSH=you@hub-box bash espn-push.sh
```
It sends the file on ssh's stdin to `install-fantasy --from-file -` under `sudo -n`, so the cookie never sits in a
command line, a temp file or the hub box's home folder. The fetcher notices the new file by itself; no restart.
A revoked Kalshi key shows as "needs a fresh login"; rerun the install-kalshi line in step 3.

### Upgrading to 1.33: the fetcher first

1.33 splits the fetcher's wake-up file (`feeds.want`) into `bets.want` and `fantasy.want`. Install
`catseye_feeds.py` (both copies, `/opt/catseye-feeds` and `/opt/catseye-hub`) and restart `catseye-feeds` before
you install the new `catseye_hub.py` and restart `catseye-hub`. The 1.33 hub still touches `feeds.want` as well, so a
hub installed on its own doesn't stop Bets and Fantasy, but only a 1.33 fetcher keeps an open Fantasy page from also
polling Kalshi.

## Other places to run it

- A computer that's usually on: `python3 catseye_hub.py serve --db ~/catseye/hub.db --key-file ~/.catseye-hub.key --mdns`
- A NAS or home server: `Dockerfile` (host networking, two volumes: data and key).

## Tests and soak

`cd hub && python3 -m unittest test_catseye_hub test_catseye_cli` (the CLI tests run against a real test hub on
localhost and a mock provider, with a privacy guard that plants a login and greps every output for it).

`python3 soak.py --minutes 10` runs the hub soak: four simulated TVs, one playing, the CLI polling, then an abuse
phase (300 idle sockets, a negative Content-Length, 20 concurrent 4 MB bodies). It fails on memory growth,
thread growth, slow syncs, any 5xx or a slow `/v1/hello` under abuse.

Protocol: `../docs/hub-protocol.md`.
