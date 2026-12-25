# Threat check: 1.9 Game Companion

Review: drafted by Claude 2026-11-29, then a Codex second opinion (`codex exec --sandbox read-only` on a clean `git archive HEAD` export). Every Codex finding below was checked against the code before it went in.

Design: the approved Game Companion design (2026-11-28): score chip, side panel, Score / Stats / Plays / Odds
tabs from ESPN's public JSON, plus Bets (Kalshi) and Fantasy (ESPN league) when set up. This pass covers what the
feature trusts, who can reach it, and what the builder must prove. Protocol v2 (`docs/hub-protocol.md`) is reused;
no new trust path is added.

## What was checked on the Pi (2026-11-29, paths and modes only, no contents read)

| Path | Mode | Owner |
|---|---|---|
| `/home/<user>/.config/cats-eye-kalshi/` | 700 | (the login user) |
| `.../cats-eye-kalshi/kalshi_ed25519.pem` | 600 | (the login user) |
| `.../cats-eye-kalshi/kalshi_ed25519.pub` | 644 | (the login user) |
| `.../cats-eye-kalshi/kalshi.json` | 600 | (the login user) |
| `/home/<user>/.config/cats-eye-espn/` | 700 | (the login user) |
| `.../cats-eye-espn/espn.json` | 600 | (the login user) |

The modes are right. The location doesn't work as designed:

- The hub service runs as user `catseye` with `ProtectHome=true` (`hub/catseye-hub.service`), so it can't see
  `/home/<user>` at all. A relay in the hub process can't read these files without loosening the unit.
- The Pi (Raspberry Pi 3, Python 3.11.2) has no `cryptography` module, and the hub is standard library only. (True when written; since 1.13 the hub needs apt's
  `python3-cryptography`, see below.)
  Python's standard library can't make an Ed25519 signature. OpenSSL 3.0 is installed and can.
- The hub process is a poor home for them anyway: it's the LAN-facing parser, its whole request path runs under
  one lock (`Hub.handle`), its `MemoryMax` is 96M, and `GET /v1/admin/export` plus `move-from` copy everything in
  the hub's secret store to the next hub, which can be a TV's built-in hub.

## Design change (recommended before building)

**A separate fetcher, `catseye-feeds`, not a relay inside the hub.**

- Its own systemd unit and user (`catseye-feeds`), no listening socket, outbound https only, `ProtectHome=true`,
  `MemoryMax=48M`. It reads the Kalshi key and ESPN cookies from `/etc/catseye-feeds/` (700, owned by
  `catseye-feeds`; files 600), installed once from the home folder by `install.sh` or a local `feeds-install`
  command run with sudo on the Pi. The home-folder copies can then be deleted.
- It signs Kalshi requests with `openssl pkeyutl` (or Debian's `python3-cryptography` package, not pip), so the
  hub stays standard library only.
  As built (1.13): `catseye_feeds.py` signs with Debian's `python3-cryptography` (apt, 38 or newer): Ed25519, or
  RSA-PSS with SHA-256, MGF1(SHA-256) and a 32-byte salt. It's imported only when the fetcher loads a key, and
  The earlier hand-written Ed25519, RSA-PSS and DER code is gone.
  Update (1.13.1): since pairing v3 (1.13), `catseye_hub.py` needs `python3-cryptography` from apt too (P-256 keys,
  ECDSA, ECDH, AES-GCM and HKDF; `docs/design/pairing-v3.md`), and `hub/install.sh` installs it. Neither the hub nor
  the fetcher is standard library only any more; neither uses pip.
- It needs no input from TVs. Kalshi: the account's own positions and settlements. Fantasy: the fixed league and
  team in its config file. TVs filter to the game on screen. Nothing a TV sends can change a URL, a header or a
  host, so there's no request-forgery path through it.
- It writes small, already-trimmed JSON snapshots to `/var/lib/catseye-feeds/out/` (750, group `catseye`, files
  640). The hub only reads those files. The hub never holds the key or the cookies, so a hub bug, an export or a
  hub move can't leak them.
- Demand-driven: the hub touches `/var/lib/catseye-feeds/want/feeds.want` (mtime only) when a TV asks; the
  fetcher polls only while that is under 5 minutes old. Not inside `/var/lib/catseye-hub`: `secure_data_dir`
  forces that folder to 700, so the fetcher user can't reach it (Codex caught this). The `want` folder is 3770,
  owner `catseye-feeds`, group `catseye`, and the hub unit gets it in `ReadWritePaths`; the fetcher must not be
  able to read anything under `/var/lib/catseye-hub` or `/etc/catseye-hub`.

The design note's "Kalshi from the TV itself while it's on" option is dropped: the TV never holds the key.
Fantasy auth moves to the Pi only, never the TV.

**Ship it as two releases** (CLAUDE.md, "How a release gets built", rule 1): 1.9 is the screen work plus public
ESPN scores, which needs no hub change; Bets and Fantasy (the fetcher and the two hub endpoints) ship on their own
after the scores build is done. Score chip and panel must not wait on the security review of the fetcher.

## Assets

| Asset | Where it lives | Worst case if lost |
|---|---|---|
| Kalshi private key (read-only API key) | Pi, fetcher only | Someone reads positions and balance; if the key isn't really read-only, trades |
| ESPN `espn_s2` and `SWID` cookies | Pi, fetcher only | A full ESPN/Disney session: lineup changes, trades, account details. They are **not** read-only; the fetcher's allowlist is what makes them read-only |
| Kalshi positions, fills, P&L | Fetcher snapshot, hub, TVs that may see Bets | Household money data on a shared TV and on the LAN |
| Fantasy roster and league | Same | Low, but personal |
| Followed teams, what's being watched | Already synced (`cfg/teams`, status) | Low, unchanged |

## Trust boundaries

1. TV to ESPN public API (https, already allowed egress). ESPN's JSON is untrusted input.
2. TV to hub (protocol v2, signed both ways). Unchanged.
3. Hub to fetcher (a file in a shared folder; the fetcher's output is trusted only as data, sizes checked).
4. Fetcher to Kalshi and ESPN fantasy (https, pinned hosts, no redirects). Their JSON is untrusted input.

## Attackers

**LAN attacker (on the Wi-Fi, not paired).** Can't call the new endpoints (signed, role checked). Can sniff hub
traffic (a stated limit), so Bets and Fantasy answers must be encrypted for the device like `/v1/keys`, not sent
as plain JSON. Can't reach the fetcher (no socket). Can spoof mDNS or a "moved" note; v2's prove-first already
covers that. Can flood the hub; the endpoints are file reads, never an upstream call, so they can't be used to
make the Pi hammer Kalshi or ESPN.

**A paired TV that's misbehaving or compromised.** Can read Bets and Fantasy if it's allowed (see the per-device
allowlist below). Can't change what the fetcher fetches. Can write any synced record (records have no per-key
owner today), so no setting that matters for security may live in a synced record.

**Malicious or changed ESPN or Kalshi response.** Huge bodies (`Artwork.get` reads whole bodies), deep nesting
(`MiniJson` is recursive with no depth limit; `Json.parseObj` wraps it in `runCatching`, so a stack overflow is
caught, but recovering from stack exhaustion is not a limit), long strings, odd numbers, logo URLs to
other hosts, a redirect. urllib re-sends added headers, `Cookie` included, on a redirect, so a redirect could
hand the ESPN cookies to another host unless redirects are off.

**Malicious provider.** Controls channel names and guide titles used for game matching. They are display text
and regex input only. Long or odd names could slow a badly written matcher.

**Another app on the TV.** Can send `ACTION_SEARCH` to the exported `MainActivity` (already true). Nothing in
1.9 adds an exported component; the panel opens only from the remote.

## Hub endpoints (Pi hub only)

| Endpoint | Auth and role | Answer |
|---|---|---|
| `GET /v1/feeds/bets` | v2 signed; role `device` or `admin`; device must be on the admin's Bets list | `{"as_of", "stale", "data_enc"}`; `data_enc` is hsc1 under `payload_key(K, nonce)`. `404 not_configured`, `403 not_allowed_here` |
| `GET /v1/feeds/fantasy` | Same, Fantasy list | Same |
| `POST /v1/admin/keys {"name": "feeds", "value": {"bets": [device ids], "fantasy": [device ids]}}` | Admin, existing endpoint, one new name | Which devices may see Bets and Fantasy. Default: none |

- No query parameters, no request body, no path passthrough. The hub never calls the internet for these.
- `GET /v1/keys` keeps returning only `opensubtitles` and `tmdb`; `feeds` must not leak into it.
- Hub move: `import_from` (and `HubCore`'s import) rebuild only logins, TMDB and OpenSubtitles, so `feeds` is
  dropped on a move. That's the right failure (closed: nobody sees Bets until an admin allows them again), but
  make it deliberate and tested, and after a move the device ids on the new hub are the same, so the admin can
  re-run `feeds allow`.
- The app's built-in hub (`sync/HubCore.kt`) doesn't implement them: they answer `404 not_configured`. After a
  move to a TV hub, Bets and Fantasy go dark with "Set up on your Pi hub" text, never a fallback to the TV.
- `catseye_cli.py` gets `feeds allow --bets DEVICE` and `feeds status` (counts and `as_of` only, never data).

## Input limits

- ESPN scoreboard and summary on the TV: 2 MB body cap (read with a counting stream, not `readText`), JSON depth
  cap 64, strings over 4 KB cut, at most 200 events. Team logos only from `*.espncdn.com` over https, through
  `Images` (existing 6 MB and decode bounds).
- Fetcher: 1 MB cap per upstream response, 15 s total deadline per call, `json` parse inside a size check, then
  trimmed to a fixed schema: Bets `{ticker, title, side, count, avg_price, last_price, status, result}` at most 100
  rows; Fantasy `{player, pro_team, position, slot, projected, actual, game_id}` for team 16 only, at most 30 rows;
  Matchup (its own file, `matchup.json`) `{"matchup": {period, score, projected, opp_name, opp_score, opp_projected}
  or null, "error"}` for team 16's matchup in the current matchup period, opponent name cut to 40 characters. The
  hub validates it on its own schema and adds it to the Fantasy answer as `matchup` (null when missing, stale or off
  schema); `fantasy.json` keeps its schema, so a hub that predates the matchup still accepts it.
  ESPN calls as built (checked live 2026-11-29): `?forTeamId=16&view=mRoster` (about 400 KB; the whole league's
  `mRoster` is over 4 MB, past the cap) and `?scoringPeriodId=N&view=mMatchupScore&view=mTeam` with an
  `x-fantasy-filter` header cutting the schedule to the current matchup period (about 320 KB). Both period numbers
  come from ESPN's own roster answer, never from a TV. Both fit the 1 MB cap, which is unchanged.
  No account ids, member ids, emails, order ids or balance unless the owner asks for balance.
- Hub reads a snapshot only if it is at most 64 KB and parses as the schema; otherwise `stale: true`.
- Game matching: names cut to 200 chars before matching; plain `contains` on a team alias table, no
  user-supplied regex.

## Secrets handling

- The key and cookies never cross the network from the Pi, never go into the hub's secret store, an export, a
  backup, `/v1/admin/secrets`, a report, a log or CLI output.
- Fetcher sends cookies and the Kalshi signature only to the pinned hosts: Kalshi's API host and ESPN's fantasy
  read host (pin the exact names at build time from the providers' current docs). Redirects off; a 3xx is an error.
- Fetcher calls only an allowlist of GET paths (Kalshi portfolio positions and settlements, market lookups;
  ESPN league read for the fixed league id). No POST, PUT or DELETE code exists in it.
- Confirm on Kalshi's site that the key is read-only. The allowlist holds even if it isn't.
- Error text from upstream is never logged; log status codes and the host only.
- Expired cookies or a revoked key: the snapshot says `"error": "auth"` and the panel says "Fantasy needs a fresh
  login on the Pi". There is no endpoint that accepts new cookies or keys over the network.

## Caching and periodic work (CLAUDE.md "Periodic work")

- TV: ESPN polling 15 to 30 s only while the chip or panel is on screen and a game is live; 5 minutes for
  pregame; stopped when the app is in the background or the panel closes. Single-flight, backoff to 10 minutes.
- TV keeps the last answer per game in memory only (at most 20 games, 2 MB in total).
- Fetcher: 60 s while wanted and a game is live, 15 minutes otherwise, stopped after 5 minutes unwanted; backoff
  to 10 minutes; writes only when the snapshot changed (no SD wear).
- Hub: in-memory copy of each snapshot keyed by mtime; reads the file outside the main lock.

## MUST (each one testable)1. **M1 TV never holds Kalshi or ESPN fantasy credentials.** Test: grep the APK and `app/` for the key file
   names, `espn_s2`, `SWID` and the Kalshi host; none. `HubCore` returns 404 for `/v1/feeds/*` (unit test).
2. **M2 No credential in the hub's process or store.** Test: export from a hub with feeds set up; the export and
   `/v1/admin/secrets` contain no key or cookie bytes (plant marker values, grep).
3. **M3 Endpoints are signed, role-checked and allowlisted.** Tests: unsigned 401; role `hub` 403; a device not on
   the Bets list 403; listed device 200 with `data_enc` that decrypts only with that request's nonce.
4. **M4 No TV input reaches upstream.** Test: the fetcher has no code path that reads anything a TV wrote except
   the `feeds.want` mtime; endpoints with a body or query string get 400.
5. **M5 Upstream calls are pinned, GET-only, no redirects.** Tests: a fake upstream that answers 302 to another
   host gets no second request and no cookie; any non-allowlisted path or method raises before a socket opens.
6. **M6 Bounded parsing.** Tests: 5 MB body, depth-10,000 JSON, 1 MB string, 10,000 rows, each from a fake ESPN
   and fake Kalshi: no crash, no OOM, the panel shows the last good data or "Scores unavailable".
7. **M7 Privacy guard covers feeds.** Plant marker values in the key, cookies and a position title; the existing
   privacy guard finds none in logs, reports, CLI output, logcat or exception text.
8. **M8 Periodic rules.** Tests: no ESPN call while backgrounded; one in flight at most; backoff reaches 10
   minutes; fetcher idle after 5 minutes unwanted; the 2-minute soak shows no thread or memory growth.
9. **M9 Display only.** Test: the fetcher's allowlist has no order, cancel or transfer path; the TV has no Bets
   button that leads anywhere but the panel.
10. **M10 Snapshot files.** Test: fetcher output dir 750, files 640, written by rename; the hub ignores a snapshot
    over 64 KB or off-schema and reports `stale`.
11. **M11 Fetcher can't read hub secrets.** Test: as the `catseye-feeds` user, reading `/etc/catseye-hub/hub.key`
    and `/var/lib/catseye-hub/hub.db` fails; as `catseye`, reading `/etc/catseye-feeds/*` fails; both can use
    `want/`.
12. **M12 Move drops feeds closed.** Test: move a hub with a Bets allowlist; the new hub answers 403 for Bets until
    `feeds allow` runs again.
13. **M13 Egress list updated.** SECURITY.md lists the hub's new hosts (Kalshi API, ESPN fantasy) as hub-only,
    https only. APPROVED by the owner 2026-11-29 ("I approve").

## Inherited issues this check found (not new in 1.9, but 1.9 leans on them)

These are in today's protocol v2 code. They need their own fix or an explicit accept from the owner; Bets and
Fantasy should not ship until 1 and 2 are settled, because "encrypted for the device" and "signed" are the only
things protecting money data on the LAN.

1. **Pairing transcripts can be brute-forced offline.** `POST /v1/pair` carries `nonce` and
   `tag = PBKDF2(code, "catseye-pair|" + nonce, 100,000)[0:32]` (`kdf`, `catseye_hub.py:150`). Someone who records
   it on the Wi-Fi can try all 10^8 eight-digit codes offline; the same key opens `secret_enc`, so they get the
   device's permanent secret and can act as that TV. Online attempt limits don't help. The invite flow has the
   same shape. Fix options: a longer code from the hub, or a key exchange (the stdlib has no X25519, so this
   needs thought). Codex raised it; I checked the code path.
2. **Replay window has a hole.** Each device's nonce cache keeps 1,024 entries (`verify`, `catseye_hub.py:418`;
   same in `HubCore`), but timestamps are accepted for 10 minutes. After 1,024 newer requests from that device, a
   captured request replays (Codex reproduced 200, 401 replay, then 200). A restart clears the cache too. Fix:
   refuse anything older than the oldest remembered nonce, or keep the cache per window, not per count.
3. **Request queue isn't bounded.** Finished requests leave the selector's 512-connection cap and go to a
   `ThreadPoolExecutor` with an unbounded queue (`_read`, `catseye_hub.py:1022 to 1026`), each up to 256 KB. A LAN
   flood can push the 96M hub over. Fix: a bounded queue that answers 503 when full.
4. **Secrets are written in plain JSON.** `POST /v1/admin/keys` and `POST /v1/logins/add` carry the TMDB key and
   provider passwords unencrypted (signed, not sealed). SECURITY.md says logins on the LAN are encrypted for one
   device; that's true for reads, not writes.

## Stated limits

- A paired TV allowed to see Bets shows them to whoever is in the room.
- Kalshi and ESPN's unofficial APIs can change; the panel degrades to scores only.
- Someone with root on the Pi gets the key. That's out of scope (SECURITY.md).
