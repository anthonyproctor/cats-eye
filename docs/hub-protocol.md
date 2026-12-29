# Cats Eye hub protocol, version 3

> Version 3 replaces the pairing and invite sections below, seals secret request fields and tightens replay and
> body caps: see `docs/design/pairing-v3.md`, which wins where the two differ. Signing, payload encryption of
> answers and the rest of v2 are unchanged.

JSON over HTTP on the home network. Two hubs speak it: the standalone hub (`hub/catseye_hub.py`) and the app's
built-in hub ("This device is the hub", `sync/HubCore.kt`). Two clients speak it: the app (`sync/SyncClient.kt`)
and the admin CLI (`hub/catseye_cli.py`). Version 1 (bearer tokens) is gone: 1.7 TVs must update and pair again.

Hub traffic is plain HTTP on the LAN: someone who already has the Wi-Fi password can watch it (a stated limit).
What v2 guarantees: a device never hands a usable credential or its data to a machine that isn't the hub it
paired with, nothing captured can be replayed into a login, and no device chooses its own role.

## Ground rules

- **Who may connect:** home-network and Tailscale addresses only (10/8, 172.16/12, 192.168/16, 169.254/16,
  127/8, fc00::/7, fe80::/10, ::1, 100.64.0.0/10, fd7a:115c:a1e0::/48), checked right after accept, before
  anything is read. The app's built-in hub listens on its LAN address and accepts only its own subnet, plus
  Tailscale when that's turned on in Settings.
- **Host check:** `Host` must be an IP literal, `localhost`, `catseye*.local` or `<hostname>.local`; otherwise
  `421` (DNS rebinding).
- **Bodies:** `POST`/`PUT` need `Content-Type: application/json` (`415`). `Content-Length` must be a
  non-negative integer (`400`) and at most 256 KB (`413`; 64 KB for reports, 16 MB for a hub-to-hub export).
- **Deadlines:** a request must arrive completely within 10 s; up to 512 connections wait cheaply in one selector thread and
  10 complete requests are worked on at once; idle sockets cost no threads.
- **Privacy:** hubs never log request bodies, codes, keys, logins or list contents. Codes aren't printed by the
  service; `catseye_hub.py code` shows them.
- **Errors:** `{"error": "<code>", ...}` with a matching HTTP status. Control characters are stripped from names.

## Device credentials and signing

Pairing gives a device an id and a 256-bit **secret** that never travels again. Both sides use the signing key
`K = hex(SHA-256(secret))` as ASCII bytes. Hubs store `K` encrypted with the hub key.

Every request after pairing is signed:

```
X-CE-Device: <device id>
X-CE-Ts:     <ms since epoch>
X-CE-Nonce:  <16 random bytes, hex>
X-CE-Sig:    hex(HMAC-SHA256(K, "catseye-v2\n" + METHOD + "\n" + PATH_WITH_QUERY + "\n" + ts + "\n" + nonce + "\n" + hex(SHA-256(body))))
```

A timestamp more than 10 minutes off gets `401 bad_time` with the hub's `now` (the device keeps a clock offset);
a nonce seen in that window gets `401 replay`.

Every response to a signed request is signed:

```
X-CE-Sig: hex(HMAC-SHA256(K, "catseye-v2-resp\n" + nonce + "\n" + status + "\n" + hex(SHA-256(body))))
```

Clients drop any response whose signature is missing or wrong and treat that address as not their hub.

**Prove first.** Before a client sends anything else to an address for the first time (after pairing, after an
mDNS repoint, after following a move) it calls `GET /v1/prove`; only the hub holding `K` can sign the answer.
mDNS is address discovery only: a name, `hub_id` or `replaces` attribute never decides where data goes.

**Payloads** with logins or keys are encrypted for the requesting device with hsc1 under
`HMAC-SHA256(K, "payload" || nonce)`, so a captured request replayed later yields nothing readable.

## Pairing with a code shown by the hub

`catseye_hub.py code` prints an 8-digit code (10 minutes, single use). The purpose is chosen on the hub:
`code` pairs a TV (role `device`), `code --admin` the admin CLI, `code --move` a new hub taking over (role
`hub`). In the app's built-in hub, Settings shows the TV code and the setup page the admin and move codes.

The code never travels. The device sends a tag; the hub answers with the secret encrypted under a key only a
holder of the code can derive, plus a MAC proving the hub knew the code:

```
dk  = PBKDF2-HMAC-SHA256(code, "catseye-pair|" + nonce, 100000 iterations, 64 bytes)
POST /v1/pair {"device_name", "device_id", "nonce", "tag": hex(dk[0:32])}
200 {"device_id", "hub_id", "name", "role", "secret_enc": hsc1(dk[32:64], secret),
     "mac": hex(HMAC(dk[32:64], "catseye-pair-ok|" + device_id + "|" + hub_id + "|" + secret_enc))}
```

- 5 attempts a minute per address (`429`), and **20 wrong guesses an hour in total**; then pairing is closed
  (`423 pairing_closed`) until someone runs `code` on the hub.
- A requested `device_id` that's already paired is never taken over: the hub mints a new id.
- The hub keeps its codes encrypted with the hub key, never in plain text in its database.

## Invites (no code typed on the TV)

1. Admin: `catseye invite --device-name "Living room"` (one time, 72 hours; a name is required).
2. An unpaired TV asks `GET /v1/invites?name=Living%20room` -> `{"hub_name", "fingerprint", "invite": true}`.
   No invite id is ever returned.
3. The TV asks once: "Your home hub (name, fingerprint, address) wants to connect. OK / Not now". Not now asks
   again after 7 days.
4. On OK the TV makes an 8-digit code `C` and a request id `rid`, shows "On your computer: catseye invite approve
   C", and posts `POST /v1/invite/request {"rid", "device_name", "device_id", "tag": hex(dk[0:32])}` with
   `dk = PBKDF2(C, "catseye-invite|" + rid, 100000, 64)`. `C` never travels.
5. Admin: `catseye invite approve C` (signed). The hub finds the request whose tag matches, mints the device,
   and keeps `{"device_id", "hub_id", "name", "secret_enc": hsc1(dk[32:], secret), "mac"}` for one pickup.
6. The TV polls `POST /v1/invite/pickup {"rid"}`, checks the MAC (only a hub the admin gave `C` to can make it)
   and decrypts its secret. The CLI prints the hub fingerprint so it can be compared with the TV's.

Wrong approve codes count toward the hub's wrong-guess budget. At most 10 pending requests (10 minutes each)
and 20 remembered unpaired names.

After joining (by code or invite) the TV asks separately whether to share its own logins with the hub.

## Moving the hub

`catseye_hub.py move-from http://OLD:PORT --code <move code> --self-url http://NEW:PORT` (or "Move hub here" in
the app) pairs with the old hub as role `hub`, takes a signed, encrypted export (records, devices with their
keys, logins and keys), imports it, and tells the old hub where it went (`moved`). Devices then get a **signed**
`409 moved` from the old hub; an unsigned or wrongly signed "moved" is ignored. They follow it only to a private
address and prove the new hub there with the same credentials. Devices keep their sync cursor per `hub_id`: a new
`hub_id` means cursor 0 and a full merge.

## Endpoints

Public (no signature): `GET /v1/hello` (`service`, `version`, `hub_id`, `name`, `now`, `fingerprint`),
`POST /v1/pair`, `GET /v1/invites`, `POST /v1/invite/request`, `POST /v1/invite/pickup`.

Any paired device (signed):
- `GET /v1/prove` -> `{"ok", "hub_id", "now"}`
- `POST /v1/sync {"now", "cursor", "changes"}` -> `{"hub_id", "now", "cursor", "changes"}`
- `POST /v1/lease {"purpose", "exclude", "login_id"?}` -> `{"lease_id", "login_id", "ttl", "login_enc"}` (only
  the leased login, encrypted); `409 busy` with holder names; `404 no_logins`
- `POST /v1/lease {"purpose", "exclude", "login_id"?, "host"?}` may also answer `202 {"lease_id", "login_id",
  "pending": true, "retry_ms"}` (a priority TV waiting for a handover, below)
- `POST /v1/lease` also takes `"ask_id"?` (1.39.1, 8 to 64 characters): the same id from the same device gets back
  the lease that id was already granted (its answer was lost to a timeout), checked before the device limit. Other
  devices can't use it; a hub before 1.39.1 ignores it.
- `POST /v1/lease/heartbeat`, `POST /v1/lease/claim`, `POST /v1/lease/release` (the device's own leases only)
- `GET /v1/streams`, `POST /v1/streams/home {"login_id"|null}` (this TV's own home login),
  `POST /v1/streams/household {"edit_enc"}` (sealed, needs the household admin PIN; see "Leases")
- `GET /v1/logins` (ids, labels and hosts, never passwords), `POST /v1/logins/add`, `POST /v1/logins/remove`
  (one item each, so concurrent edits never lose each other)
- `GET /v1/keys` -> `{"keys_enc"}` (the OpenSubtitles and TMDB keys, encrypted)
- `POST /v1/status`, `POST /v1/reports` (64 KB)

Admin (role `admin`): `GET /v1/admin/status`, `GET /v1/admin/devices` (with each device's `home_login` and
`priority`), `POST /v1/admin/devices/prefs {"device", "home_login"?, "priority"?}`, `POST /v1/admin/pin {"pin_enc"}`
(sealed `{"pin": "4 to 8 digits" | null}`), `POST /v1/admin/logins/order {"ids"}`, `POST /v1/admin/logins/rename {"id", "label"}`, `GET /v1/admin/secrets` (`secrets_enc`),
`POST /v1/admin/keys {"name", "value"}`, `POST /v1/admin/invite`, `GET /v1/admin/invites`,
`POST /v1/admin/invite/approve {"code"}`, `GET /v1/admin/reports` (summaries; `?id=` for one).

Hub (role `hub`): `GET /v1/admin/export`, `POST /v1/admin/moved`.

No endpoint returns the whole login pool to a TV, and none replaces it wholesale.

Game Companion Bets and Fantasy (1.9; Pi hub with `catseye-feeds` only, see `docs/design/threat-1.9.md`). Bets is the
companion's Bets tab (back since 1.23): the TV shows ESPN's lines with no hub; these feeds add the open positions:
- `GET /v1/feeds/bets`, `GET /v1/feeds/fantasy`: role `device` or `admin`, and the device must be on the admin's
  list (`POST /v1/admin/keys {"name": "feeds", "value": {"bets": [ids], "fantasy": [ids]}}`; default none). No
  query string and no body (400). Answer `{"as_of", "stale", "data_enc"}`, the snapshot sealed under
  `payload_key(K, nonce)`; `403 not_allowed_here`; `404 not_configured` when the fetcher hasn't written one. The hub
  reads the fetcher's file (64 KB cap, fixed schema, else `stale` with no rows) and touches that feed's want file
  (1.33: `bets.want` or `fantasy.want`, so an open Fantasy page doesn't wake Kalshi); it never
  calls the internet for these and never holds the key or cookies. A TV's built-in hub answers 404.
- 1.23 rows, inside the same fixed schemas (the running hub needs no change): fantasy rows after their own carry the
  opponent's starters with `slot` "opp:<slot>" and `pro_team` "" (a TV before 1.23 filters by pro team, so it never
  shows them); `game_id` carries ESPN's injury status ("OUT", "QUESTIONABLE", ...) or null. Bets rows after the open
  positions carry today's game-winner prices: `status` "quote", `count` 0, `side` "", `last_price` the yes price in
  cents, `title` Kalshi's short yes title; settled rows come last.
- 1.40 `around` (Around the league and the season's end): a second key beside `league`, from the fetcher's own
  `around.json` (so an older hub or fetcher simply gives `null`, and a problem there never touches `league`). `null`
  when missing or off schema; otherwise `{v: 1, as_of, error: null|"auth"|"too_large"|"unavailable", stale (hub: older
  than 10 minutes, or error set; never for age once the phase is done or off), season, phase: "regular"|"playoffs"|
  "done"|"off" (null only with an error), week, matchup_period, me_out (eliminated, playoffs only), champion ({id,
  name} or null), my_place, draft_ms (next season's draft, off only), next_season (off only), places ([{id, place}],
  20 at most, once ESPN has final places), matchups (10 at most), games (as in `league`, for the teams in those
  lineups)}`. A matchup: `{id, round, tier: "regular"|"playoff"|"consolation", state: "pre"|"live"|"final", winner:
  "home"|"away"|"tie"|null, home, away (as `me`), home_lineup, away_lineup (starters only, 10 at most, as `lineup`)}`.
  Their own matchup and byes are never in `matchups`. The fetcher gets all of it from the same one boxscore call,
  filtered to the period (`{"schedule":{"filterMatchupPeriodIds":{"value":[N]}}}`). Once the season is over it reads
  the last period's games and next season's `mSettings` every 6 hours; any answer but 200 there means "not yet".
- 1.33 `league` (the Fantasy page; `docs/design/threat-1.33.md`): the fantasy answer's sealed data carries a
  `league` key next to `rows` and `matchup`, from the fetcher's `league.json`. No new endpoint, same allowlist, signing
  and sealing; older TVs ignore it. It is `null` when the file is missing or off its fixed schema; otherwise:
  `{v: 1, as_of: ms of the last good fetch or null, error: null|"auth"|"too_large", stale: bool (hub: older than 10
  minutes, or error set), season, week, matchup_period, final_week, regular_weeks, week_kind: "regular"|"playoff"|"bye"|
  "none"|"off", round: "Week 14"|"Quarterfinal"|"Semifinal"|"Final"|"Consolation"|"Playoffs"|"Off-season",
  next_round (on a bye), me, opp (null on a bye), lineup, opp_lineup, standings, games}`.
  - `me`/`opp`: `{id, name (40), abbrev (6), wins, losses, ties, seed, score, projected, win_prob (0-100)}`.
  - `lineup`/`opp_lineup` (20 a side at most, ESPN's slot order, then Bench and IR): `{slot, player_id (1 to 10^12,
    or -16999 to -16000 for a D/ST), name (40), position, pro_team (an NFL abbreviation or ""), actual, projected
    (points -50 to 300 or null, never 0 for missing), injury (ESPN's status or null; their side only), event_id (the
    ESPN scoreboard id, 1 to 15 digits, or null)}`.
  - `standings` (20 at most, by seed): `{id, name, abbrev, wins, losses, ties, pf, pa, seed, streak ("W3"), clinch
    ("x" playoffs, "z" first-round bye, once the regular season is over; else "")}`.
  - `games` (one per NFL team in either lineup, by kickoff): `{pro_team, event_id, kickoff (ms), at_home, opp, final}`.
  - The empty shape (`error` set, every data field null) means "no data yet" or "too large".
  - Numbers are finite and in bounds, `true`/`false` is never a number, text has no control or bidi characters:
    the fetcher writes it that way and the hub checks it again. No member names, ids, SWID, logos or URLs ever.
- `GET /v1/admin/feeds`: per feed, how many devices are allowed, whether a snapshot exists, its time, row count
  and error code. Never the rows.
- The allow list is not carried by a hub move (closed: allow again on the new hub).

## Data model

Everything synced is a record:

```json
{"k": "p/<profile>/movies/m.tmdb.603", "v": "{\"title\":\"The Matrix\",\"year\":1999,\"tmdb\":\"603\"}", "t": 1764370000000, "o": "<device id>"}
```

- `v` is a JSON object as text, or `null` for a delete (a tombstone, kept so the delete reaches every device).
- **Merge:** last writer wins per record: larger `t`, on a tie the larger `o`.
- **Clock skew:** the device sends its `now`; for the records it wrote itself (`o` is its id) the hub shifts
  timestamps by the difference when that's over 2 s, and never accepts a time in its own future.
- **Garbage collection:** tombstones older than 30 days that every device has synced past are dropped.

| Key | Value |
|---|---|
| `profile/<id>` | `{"name", "pin" (salted hash or ""), "order"}` |
| `p/<id>/fav/<channel key>` | Favorite Channels: `{"name", "epg"}` |
| `p/<id>/movies/<title key>` | My Movies: `{"title", "year", "tmdb"}` |
| `p/<id>/shows/<title key>` | My Shows: same |
| `p/<id>/recent/<channel key>` | Recently watched channels (timestamp = when watched) |
| `p/<id>/resume/<title or episode key>` | `{"kind": "m"/"e", "pos", "dur", "label", "lid", "prov", "title", "year", "tmdb"}` |
| `cfg/teams` | `{"teams": ["nfl.den", ...]}` |
| `intro/<episode key>` | Removed in 1.36. 1.30 to 1.35 hubs wrote it from the intro job (origin `hub`): `{"start", "end", "src": "match"}` in ms. A 1.36 hub writes none and leaves old ones as ordinary records; 1.36 TVs ignore them |

Provider-neutral keys:

- Movies and shows: `m.tmdb.<id>`, else `m.imdb.<digits>`, else `m.t.<normalized title>.<year>` (`s.` for shows).
  Normalized title: accents folded, years and bracket tags like `(FR)` removed, `&` to "and", leading "the"/"a"
  dropped, letters and digits only.
- Episodes: `<show key>.s02e05`.
- Live: `c.<normalized name>.<epg id>`. Normalized name: country prefixes (`US:`, `USA |`, `[UK]`) and quality
  tags (HD, FHD, 4K, HEVC, 1080p...) removed; East/West feed words kept: `US: ESPN 2 HD (East)` -> `espn2east`.
- Values keep every identifier they had, so a provider with fewer ids still matches (TMDB, then IMDb, then
  title and year). Items with no match show as "Not on this service".

## Leases

A stream needs a login. `POST /v1/lease` picks a free one for 45 s; the device renews it every `beat` seconds (2 s
from a 1.17 Pi hub, 15 s when a hub sends no `beat`) and retries a failed renewal until the deadline, then tells the
player it lost the lease. From 1.18 the TV times its deadline from when it SENT the request that granted or renewed
the lease, never from when the answer arrived, so a slow answer can't carry its stop past the hub's deadline. An
unsigned refusal (401, 429) to a renewal counts as "couldn't tell", not as a lost lease: only a signed answer from
the hub can stop a stream early. Devices cross-check the provider's `active_cons` / `max_connections` and `exclude` a login
that's busy outside Cats Eye.

### Which login (1.17, Pi hub)

- **Provider.** The TV sends `host`, the host of the login its catalog came from. The hub leases only logins on that
  host, so a TV never plays one provider's stream ids on another's login. If no login has that host, any login, as
  before. Nothing assumes two logins or one provider: the pool is any number of logins on any number of hosts.
- **Order.** The TV's `home_login` first, then the household order (the order of the pool, set with
  `catseye logins order` or from a TV with the PIN). `login_id` asks for one login only.
- **Defaults.** Every device starts with no home login and not priority. A device's home login that's removed from
  the pool is cleared.

### Priority TVs and revocation

- `priority` is per device and set by the admin (`catseye devices priority DEVICE on|off`), or by that TV for itself
  with the household admin PIN. Revocation is only ever done by the hub's own lease logic: no request names another
  device's lease to revoke, and a device can heartbeat, claim or release only its own leases.
- When a priority device asks for a lease (purpose `live`, `vod`, `play` or, from 1.35, `multiview`; no `login_id`)
  and none is free, the hub takes a lease held by a **non-priority** device on a login this TV may use: a multiview
  tile first (that TV goes back to one game), then the most recently started. It never takes a priority device's
  lease, and a non-priority device never preempts anyone. Tests and guide previews never preempt.
- **Multiview (1.35).** A device holds at most 2 leases at once (`DEVICE_LEASE_CAP`); pending leases and revoked
  leases it hasn't let go of yet count. A third ask answers `409 {"error": "device_limit", "limit": 2}`, checked
  before anything is granted, waited on or revoked, so it never bumps anyone. A `multiview` preempt never takes a
  lease from a device that a `multiview` preempt already bumped in the last 5 minutes (`MV_REPEAT_MS`): the ask
  answers `409 busy` instead. A main-stream preempt (`live`, `vod`, `play`) is not limited by that rule. The rule's
  record is kept in the hub database, so it survives a hub restart. A `multiview` lease is only ever an approved
  household login: never a login the asking TV shared itself (`shared_by`), named or not.
- **Tile role on the heartbeat (1.35).** `POST /v1/lease/heartbeat {"lease_id", "purpose"?}`: a lease whose purpose is
  `live` or `multiview` may switch between the two (the TV's second tile says `multiview`; a tile that became the
  only game says `live`). Any other value, or a lease with another purpose, is ignored. Older TVs send no purpose.
- The revoked lease leaves the lease table but **still holds its login** until its holder releases it or its lease
  deadline passes (below): no other TV can lease that login in between, even if the priority TV gives up its pending
  lease (Back, the app leaving the screen, the TV's own give-up). It is remembered for 60 s. Its holder's next
  heartbeat gets a signed `410 {"error": "revoked", "revoked": {"by": "<device name>"}}`. The TV stops playback first
  (its StreamGate slot is released, so no connection reads or opens on it), then releases the lease. A TV takes a
  revoke only from a signed `410`; an unsigned refusal saying `revoked` is not one. An old (1.16) TV gets the same 410,
  fails to re-take the login and stops, but never releases: the priority TV then waits for that TV's lease deadline.
  Update the hub and the TVs together.
- The priority device gets `202 pending` with a lease id that reserves the login. It calls
  `POST /v1/lease/claim {"lease_id"}` every `retry_ms`; the answer is `202 {"pending": true, "retry_ms", "wait_s"}`
  until the handover is safe, then the same `200` as a lease (with `login_enc`). `wait_s` is the longest it can still
  take. **Safe means one of two things, and nothing else (no double use of a login at any instant, owner 1.17):**
  the holder released the revoked lease, or the holder's lease deadline (its last renewal plus 45 s) plus
  `SILENT_MARGIN` (5 s) has passed. There is no fixed grace. A 1.17 holder on its 2 s beat hears within about 2 s and
  releases within about 2 to 4 s; a 1.16 holder (15 s beat, never releases) or one the hub can't reach is waited out
  to its deadline, at most about 50 s after the revoke.
- **Settle after a handover (1.35).** The `200` that completes a handover (the claim of a pending lease) carries
  `settle_ms` (8000): the bumped TV's provider connection may still be counted for
  a moment, so a 1.30+ TV rechecks the login for up to that long instead of giving it back as "busy outside".
- A priority TV that gives up and asks again (or another priority TV) waits on the same handover; the hub doesn't
  revoke a second stream for it.
- **The offline edge.** A holder the hub can't reach can't be told and can't release. It stops on its own: a 1.17 TV
  that can't renew stops 5 s before its lease deadline (a timer, not the next failed beat), a 1.16 TV within about 5 s
  after it, which is why the hub holds the login `SILENT_MARGIN` past the deadline. The cost is that the main TV
  waits up to about 50 s whenever the TV it bumped was switched off or is a 1.16 TV. The TV's own give-up on a
  pending lease is 60 s (the lease TTL plus 15 s), so it outlasts that wait. One case stays open for a 1.16 holder:
  a heartbeat whose connection hangs (connected, then no answer) can hold that TV past the margin until its 15 s read
  timeout; a 1.17 TV's timer doesn't wait for the call.
- **A 1.50 TV and a silent hub.** With no answer by 5 s before the deadline, a 1.50 TV searches for the hub and, finding
  none, plays on without a lease, instead of stopping (the hub may be dead). The hub still gives the login out after the
  deadline and margin, as above. What keeps that from being a second stream is the check every TV has always made with a new lease: the
  provider counts the first TV's stream, so the login reads busy, and the lease goes back. So a TV cut off from a hub that's
  still running keeps its login, and a priority TV gets another one or "Both streams are in use". When the hub answers
  again the TV sends the old lease's heartbeat first (a `410 revoked` stops it, as ever), then asks for a lease with that
  `login_id`, which never bumps anyone. A provider that gives no count has no such check: there, two TVs could meet.
- **A 1.50 TV with no hub to ask** starts a stream only on the login saved on it, and only if the provider counts it free
  (design: `docs/design/spec.md`, "1.50"). An unsigned `401 unauthorized` (this TV isn't paired) is remembered, and no hub
  after that isn't a yes.
- Every preemption is logged on the hub with device names only (never a login, label or address) and listed in
  `GET /v1/admin/status` `preemptions` for an hour (`catseye status`, `catseye now-playing`).

### Household admin PIN

- Optional, 4 to 8 digits, stored on the hub as a salted PBKDF2 hash inside the encrypted secrets. Set or removed from
  the CLI (`catseye settings admin-pin [--off]`, sealed to the hub key) and nowhere else. A TV can only enter it to
  unlock the gated actions, never create, change or remove it, even when none is set yet: `op: set_pin` (or any
  edit carrying `new_pin`) answers `403 pin_admin_only` (release lead, 1.17).
- `POST /v1/streams/household` carries `edit_enc`, sealed like `/v1/logins/add`, holding `{"pin", "op", ...}`: `op`
  is `priority {on}` (this TV only), `add {label, server, username, password}` (a household login, no `shared_by`),
  `rename {id, label}`, `remove {id}` or `order {ids}`. The hub checks the PIN; the UI's check is a convenience.
  Without a PIN set, a TV gets `403 no_pin_set` and only the CLI changes priority. Ten wrong PINs in an hour lock
  PIN edits (`423 pin_locked`) for the rest of the hour; the CLI setting a PIN clears the count.
- `GET /v1/streams` (any paired TV) shows labels and hosts only: `home_login`, `priority`, `priority_tv_exists`,
  `pin_set`, `logins: [{id, label, host}]` (the logins this TV may lease), and `streams: [{device, login, this_tv}]`.
- The built-in hub (a TV) doesn't do priority or home logins yet: these routes answer 404 there, and Settings says so.

### Household setup (1.38)

- **Setup code.** `catseye_hub.py code --setup` (the installer runs it at the end of a first install and prints it to
  the terminal only) makes the one live 8-digit code with purpose `setup`. It mints role `device`. If no PIN exists
  when the run *finishes*, the new device record gets `setup_until = now + 60 min`, kept in the `devices` table in
  SQLite (never in memory, never in an export or an import). `code --setup` is refused once a PIN exists. Every PIN
  change clears every `setup_until`: `create_pin`, `POST /v1/admin/pin` (set and off), `pin-reset`, and a new
  `code --setup`. The setup code shares the one 20-an-hour wrong-guess budget with every other code and invite.
- **`op: create_pin {new_pin}`** (sealed in `edit_enc`) is checked before `no_pin_set`: no setup right answers
  `403 pin_admin_only`, a lapsed one `403 setup_expired`, a PIN already set `409 pin_exists`, a bad PIN `400 bad_pin`.
  On success the PIN is set, the wrong-PIN count starts fresh and every setup right is cleared. Change and removal
  stay CLI-only. Every other op still answers `403 pin_admin_only` if it carries `new_pin`.
- **`op: tv_code {pin}`** (needs the PIN; wrong ones count toward `423 pin_locked`) makes a one-time TV code, role
  `device` only, 10 minutes, the one live code. The answer is `{"code_enc"}`: `{"code", "expires", "fingerprint"}`
  encrypted to the asking TV with `payload_key(key, nonce)`, like `/v1/lease`. It answers `409 code_busy` while an
  admin or move code is live, and never burns one. It never resets the 20-an-hour wrong-guess budget or reopens
  closed pairing (`423 pairing_closed`); only `catseye_hub.py code` on the hub's shell does.
- `POST /v1/sync` with `changes` that isn't a list, and `POST /v1/logins/remove` with an `id` that isn't a string,
  answer `400 bad_request` (they raised before 1.38).
- **`GET /v1/streams`** also carries `setup_until` for the asking TV: its deadline while no PIN exists and it's
  unexpired, else `null`.
- **`POST /v1/device/name {"name"}`**: a TV renames itself (role `device`, this device only, cleaned, unique:
  `409 name_taken`).
- **`POST /v1/admin/devices/remove {"device"}`** (admin, id or unambiguous name; `catseye devices remove`): deletes the
  record, its nonces and leases; it has to pair again. Never the hub role or the caller itself.
- **`catseye_hub.py pin-reset`** on the hub's shell removes the PIN, its wrong count and every setup right.
- **The built-in hub (a TV), 1.38.** No PIN is offered on screen yet (review M2: nothing there checks one, so 1.39
  decides). The hub keeps the storage for it: `HubCore.createPinHere` and `resetPinHere`, for the hub TV only. Both are direct calls into the hub on that TV, never a
  request: no network path reaches them. The PIN is kept as PBKDF2-SHA256 (100,000 rounds, 16-byte salt), encrypted
  with the hub's secrets key, in the hub state (not the secrets, so a Settings save or a hub move's merge can't drop
  it; a move to another hub doesn't carry it). `POST /v1/streams/household` is sealed (`edit_enc`) there too, and any
  `create_pin`, `set_pin`, `change_pin`, `remove_pin` or `new_pin` answers `403 pin_admin_only` from every paired
  device, the admin role and the hub TV's own device included; every other op, and `GET /v1/streams`, answer 404
  (priority stays a Pi hub feature). A built-in hub has no setup code and no `setup_until`.
- **Secrets only inside the seal (review L1).** On every sealed route a `pin` or `new_pin` (like `password`, `value`
  and `code`) beside the sealed field answers `400 seal_required`; it is never merged in from the clear.
- **Pairing runs.** `POST /v1/pair/start` answers `429 too_many_attempts` when the asking address already holds 2 open
  runs, or when 10 are open in all; it never evicts one. A run that isn't finished within 2 minutes counts as a wrong
  guess toward the shared 20-an-hour budget (review M1): one or two hosts that start runs and never finish them can't
  jam pairing for a real TV, and a wider flood closes pairing where the TV says so, until `catseye_hub.py code`
  reopens it. The built-in hub does the same; there the hub TV's Settings > Hub and sync shows "Pairing is closed" and
  a New code button (`HubCore.newCode()`, the built-in hub's `code`), and a joining TV is told both ways (re-check R1).
- **Roles.** `route()` is an allowlist per role: `device`, `admin` and `hub` as before; `helper` (1.40, not mintable
  yet) gets only `GET /v1/prove`, `GET /v1/admin/status`, `GET /v1/admin/devices`, `GET /v1/admin/invites`,
  `POST /v1/admin/invite`, `POST /v1/admin/devices/rename` and `POST /v1/status`; everything else, including
  `invite/approve`, leases, `/v1/keys`, `/v1/sync` and every secret, answers `403 helper_not_allowed`. Any other role
  gets only `/v1/prove`.
- `GET /v1/hello` and `GET /v1/admin/status` carry `hub_version` (`"1.38.0"`); `version` stays the protocol (3).
- The hub's default name is "Cats Eye hub" (was the hostname); `install.sh --name` sets it.

## Discovery

mDNS service `_catseye._tcp`, TXT `v=2`, `hub_id`, and `replaces` after a move. Only an address hint: see
"Prove first".

A Pi or Debian install has two ads for the same hub: the hub's own (`serve --mdns`, host `catseye-<id>.local`) and
avahi's from `/etc/avahi/services/catseye-hub.service` (named "Cats Eye hub on <hostname>", host `<hostname>.local`).
From 1.40.1 the avahi ad carries the same `hub_id`: `install.sh` checks the shipped template against its checksum,
then adds `hub_id=<id>` from `catseye_hub.py hub-id` (read only from the database; a first install makes it). It has
no `replaces`; rerun `install.sh` after replacing the database so the id matches again. avahi's ad stays because avahi
answers the host's address lookups and the hub's own responder only answers questions about the service.

## hsc1 cipher
Python's standard library has no AES, so both runtimes use encrypt-then-MAC with HMAC-SHA256 as the PRF:
`encKey = HMAC(key, "enc")`, `macKey = HMAC(key, "mac")`, keystream block *i* = `HMAC(encKey, nonce || i as
8-byte big-endian)`, `tag = HMAC(macKey, "hsc1" || nonce || ciphertext)`, output
`"hsc1." + base64url(nonce(16) || ciphertext || tag(32))`. Test vector (both test suites):
key = bytes 0..31, nonce = bytes 100..115, plaintext "Cats Eye" ->
`hsc1.ZGVmZ2hpamtsbW5vcHFyczPse0uYkuQvg0a_k87gK-EpwAoMs6_ANGm8dTsUszrhHNXqlI2zf5o`.

## Backups (app only)
`{"format": "catseye-backup", "version": 1, "exported_at", "records": [...], "logins"?: {...}}`. Records are
profiles, lists, history, resume and teams. Logins are left out unless asked for; then they're encrypted with a
passphrase (PBKDF2-HMAC-SHA256, 210,000 rounds, AES-256-GCM). Import merges with the same rules as joining a hub.

## Upgrading and moving your hub
1. **One TV, no hub:** everything is saved on the TV, per profile.
2. **Turning on a hub** (this TV, or a Pi/computer/NAS): the TV's data seeds the hub. When another TV pairs and
   already has data, the two merge: lists become unions, history and resume keep the latest, and profiles are
   matched by name (asked when it's ambiguous). Nothing is dropped.
3. **Moving the hub** (say from the Shield to a Pi): run "Move hub here" on the new hub with the old hub's code.
   Everything comes along, including the logins (re-encrypted). TVs follow the old hub's signed
   forwarding note and prove the new hub before syncing, and the old hub becomes a normal TV again.
4. **Backups:** Settings or the setup page exports one file; import merges it back with the same rules.
