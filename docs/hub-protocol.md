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
- `POST /v1/lease/heartbeat`, `POST /v1/lease/release` (the device's own leases only)
- `GET /v1/logins` (ids, labels and hosts, never passwords), `POST /v1/logins/add`, `POST /v1/logins/remove`
  (one item each, so concurrent edits never lose each other)
- `GET /v1/keys` -> `{"keys_enc"}` (the OpenSubtitles and TMDB keys, encrypted)
- `POST /v1/status`, `POST /v1/reports` (64 KB)

Admin (role `admin`): `GET /v1/admin/status`, `GET /v1/admin/devices`, `GET /v1/admin/secrets` (`secrets_enc`),
`POST /v1/admin/keys {"name", "value"}`, `POST /v1/admin/invite`, `GET /v1/admin/invites`,
`POST /v1/admin/invite/approve {"code"}`, `GET /v1/admin/reports` (summaries; `?id=` for one).

Hub (role `hub`): `GET /v1/admin/export`, `POST /v1/admin/moved`.

No endpoint returns the whole login pool to a TV, and none replaces it wholesale.

Game Companion Bets and Fantasy (1.9; Pi hub with `catseye-feeds` only, see `docs/design/threat-1.9.md`):
- `GET /v1/feeds/bets`, `GET /v1/feeds/fantasy`: role `device` or `admin`, and the device must be on the admin's
  list (`POST /v1/admin/keys {"name": "feeds", "value": {"bets": [ids], "fantasy": [ids]}}`; default none). No
  query string and no body (400). Answer `{"as_of", "stale", "data_enc"}`, the snapshot sealed under
  `payload_key(K, nonce)`; `403 not_allowed_here`; `404 not_configured` when the fetcher hasn't written one. The hub
  reads the fetcher's file (64 KB cap, fixed schema, else `stale` with no rows) and touches its want file; it never
  calls the internet for these and never holds the key or cookies. A TV's built-in hub answers 404.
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

A stream needs a login. `POST /v1/lease` picks a free one for 45 s; the device renews it every 15 s and retries a
failed renewal until the deadline, then tells the player it lost the lease. Devices cross-check the provider's
`active_cons` / `max_connections` and `exclude` a login that's busy outside Cats Eye.

## Discovery

mDNS service `_catseye._tcp`, TXT `v=2`, `hub_id`, and `replaces` after a move. Only an address hint: see
"Prove first".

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
