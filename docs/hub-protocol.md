# Cats Eye hub protocol, version 1

JSON over HTTP. Two runtimes speak it: the app's built-in hub ("This device is the hub", `sync/HubCore.kt`) and
the standalone hub (`hub/catseye_hub.py`). Both are tested against the same rules and the same cipher vector.

## Ground rules

- **Who may connect:** home-network and Tailscale addresses only (10/8, 172.16/12, 192.168/16, 169.254/16,
  127/8, fc00::/7, fe80::/10, ::1, 100.64.0.0/10, fd7a:115c:a1e0::/48). Anything else gets `403 not_allowed`.
- **Auth:** `Authorization: Bearer <token>` on every call except `hello` and `pair`. Hubs store only SHA-256 of
  tokens.
- **Privacy:** hubs never log request bodies, tokens, logins or list contents.
- **Errors:** `{"error": "<code>", ...}` with a matching HTTP status.

## Data model

Everything synced is a record:

```json
{"k": "p/<profile>/movies/m.tmdb.603", "v": "{\"title\":\"The Matrix\",\"year\":1999,\"tmdb\":\"603\"}", "t": 1764370000000, "o": "<device id>"}
```

- `v` is a JSON object as text, or `null` for a delete (a tombstone: kept so the delete reaches every device).
- **Merge:** last writer wins per record: larger `t`, and on a tie the larger `o`. Lists merge as unions because
  each list entry is its own record.
- **Clock skew:** on every sync the device sends its `now`. If it differs from the hub's clock by more than 2 s,
  the hub shifts that device's timestamps by the difference, and never accepts a time in its own future.

Keys:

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

## Endpoints

### `GET /v1/hello`
`{"service": "catseye-hub", "version": 1, "hub_id", "name", "devices", "moved_to", "replaces"}`

### `POST /v1/pair`
Body `{"code": "123456", "device_name": "Living room", "device_id": "<8-64 chars>", "role": "device" | "hub"}`.
Returns `{"token", "device_id", "hub_id", "name"}`. The 6-digit code is shown on the hub, lasts 10 minutes and
changes after every pairing. Limits: 5 attempts per minute per address (`429 too_many_attempts`); after 10
wrong codes in total the code changes. Wrong code: `403 wrong_code`.

### `POST /v1/sync`
Body `{"device_id", "now", "cursor", "changes": [record...]}`. The hub merges the changes and returns
`{"now", "cursor", "changes": [...]}`: every record changed since `cursor`, plus the hub's copy of each record
just sent (its timestamp is authoritative). Devices push changes made offline when they next reach the hub.

### Login pool: `GET /v1/secrets`, `PUT /v1/secrets`
`{"logins": [{"id", "label", "server", "username", "password"}], "opensubtitles": {"key", "username", "password"}}`.
Paired devices only. Stored encrypted with "hsc1" (below) under a key that lives apart from the database (Pi:
`/etc/catseye-hub/hub.key`; app: a separate private file).

### Leases: `POST /v1/lease`, `/v1/lease/heartbeat`, `/v1/lease/release`
- `lease {"purpose", "exclude": [login ids]}` -> `200 {"lease_id", "login_id", "ttl": 45}`.
- `409 {"error": "busy", "holders": [{"device", "login_id", "purpose"}]}` when every login is held; the TV says
  "Both streams are in use (Living room)."
- `404 no_logins` when the pool is empty: devices fall back to their own login.
- Heartbeat every 15 s; a lease with no heartbeat for 45 s expires. `410 lease_gone` after that.
- Devices cross-check the provider's `active_cons` / `max_connections` before playing and `exclude` a login that
  is busy outside Cats Eye.

### `GET /v1/devices`
`{"devices": [{"id", "name", "role", "last_seen"}]}`

### Moving the hub: `GET /v1/admin/export`, `POST /v1/admin/moved` (role `hub` only)
1. The new hub pairs with the old one using the old hub's code and `"role": "hub"`.
2. `export` returns every record (tombstones too), each device's token hash (so devices keep their tokens), and
   the secrets encrypted with hsc1 under `HMAC-SHA256(key = token, "catseye-move-v1")`.
3. The new hub merges it (last writer wins), re-encrypts the logins with its own key, records
   `replaces = <old hub id>`, and mints a device token for the old hub.
4. `moved {"moved_to", "hub_id", "device_token"}` tells the old hub where the hub went. From then on the old hub
   answers every call with `409 {"error": "moved", "moved_to", "hub_id"}`; devices follow it, and the old hub
   (if it's a TV) carries on as a normal device using `device_token`.

## Discovery
mDNS service `_catseye._tcp`, TXT `v=1`, `hub_id=<id>`, and `replaces=<old hub id>` after a move. Devices
looking for their hub accept a service whose `hub_id` or `replaces` matches the hub they knew. Manual address
entry always works.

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
   Everything comes along, including the logins (re-encrypted). TVs repoint by themselves (mDNS, or the
   forwarding note on the old hub), and the old hub becomes a normal TV again.
4. **Backups:** Settings or the setup page exports one file; import merges it back with the same rules.
