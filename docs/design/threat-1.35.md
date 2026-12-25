# Threat check 1.35: multiview leases (hub and TV lease plumbing; no screen yet)

What changed: a TV may hold a second hub lease for a second game (purpose `multiview`), a priority TV's second game may
bump a non-priority TV as a main stream already could, the hub caps any device at 2 leases, and the TV keeps its lease
ids on flash so a crash doesn't leave both logins "in use". No new endpoint, listener, host, secret or trust path.
The design and its second opinion are the owner's private notes (2026-12-13); this is the public summary. The
screens are 1.36.

## What it trusts

- A lease, revoke or handover comes only from a signed hub answer, as in 1.17: an unsigned 410 or 401 never stops a
  stream, and an unsigned 409 can only ever mean "no second game" (Busy or DeviceLimit), never a stop.
- Tile B plays only on a hub lease. It refuses without a hub client (no hub, or this TV is the hub), when tile A has no
  hub lease, when the hub is down, when the pool has no second login, and when the hub hands back tile A's login (by
  id or by provider account). It never falls back to this TV's own or saved logins, so it can't use a login outside the
  household pool (someone else's login on a TV is not in it; confirm with `catseye logins list` before a real-device pass).
- The hub enforces the same for `multiview` (review S1): a second tile leases only approved household logins, never
  a login the asking TV shared itself (`shared_by`, which could be someone else's account), even when named.
- Any hub failure while tile B is asked for (unreachable, a signed refusal, a moved or untrusted hub) ends as "hub
  down" and gives back whatever was held; nothing on that path can crash the app (review S2).
- A second hardware decoder is probed on the TV (a real start on an off-screen surface, then released) before tile B
  asks the hub for anything, so another TV is never bumped for a second game this TV can't decode. Tile B never
  retries on its own.

## Who can reach it

- Only paired devices with a signing key can lease, heartbeat, claim or release, and only their own leases. A LAN
  attacker without a key gets nothing new: no request names another device's lease, and nothing lists logins.
- The tile role on the heartbeat (`purpose`: `live` or `multiview`) changes only the sender's own lease, and only
  between those two values. A TV could mark its own second game `live` to look less like a victim; the cost is to
  itself (its main game might be taken instead), and a priority TV still gets a login.

## What a paired device can do (updated, second opinion 13)

- **Any paired device that knows the household admin PIN can make itself priority** (`POST /v1/streams/household`,
  `op: priority`, this TV only). A priority TV in multiview can then bump another TV and hold both logins for as long
  as it streams. That was already true for two `live` requests in 1.17; the new 2-lease cap bounds it to the two
  logins one TV can use, and a multiview preempt never bumps the same device twice within 5 minutes (kept in the
  hub database, so a hub restart doesn't reset it). Every preemption
  is logged on the hub with device names only and shown in `catseye status` for an hour. Keep the PIN set and private;
  `catseye devices priority DEVICE off` undoes it.
- **Busy answers reveal holders and their purposes** to any paired device: `409 busy` lists `{device, purpose}` for
  each lease (now including `multiview`). Device names and purposes only, never a login, label or address. A paired
  TV can learn that "Living room" is watching two games; that is the same class of information `GET /v1/streams`
  already gives it.
- **Denial of service on the household, by design:** a priority TV in multiview keeps the other TV off both logins
  for the whole game. Swaps and zaps never touch leases, so there's no churn that re-bumps anyone.
- `409 device_limit` is checked before any grant, handover wait or revoke: a buggy or stolen TV can't use repeated
  asks to bump more TVs. Pending leases and revoked-but-holding leases count toward the cap.

## Secrets in logs and on flash

- Lease ids are kept in app-private SharedPreferences (`leases`, written with commit()) and released at the next start
  before any new lease, then forgotten. They are never logged, and work only with this device's signing key. At most
  8 are kept.
- Tile logs name the tile, the lease state, seconds and channel names, never a URL, login or lease id. Stream URLs carry
  the login, so the existing redaction rule applies to both players. The decoder probe logs only a decoder name.
- The hub's preemption line names devices only. The privacy guards plant a login and grep for it: the hub
  `PrivacyGuardTest` (CLI status and now-playing while a multiview lease is held), the app `PrivacyGuardTest`
  (every multiview message and the error log), and the soak.

## The debug two-tile player

- `MultiviewLeasePassActivity` exists in debug builds only (`app/src/debug`), has no launcher or menu entry, and is
  exported only so the adb shell can start it. It is guarded by `android.permission.DUMP`, a
  signature|privileged|development permission: the adb shell holds it, and an ordinary app from a store can't get it
  by asking. It is not absolute: the platform's own and privileged system apps hold it, and someone with adb can
  `pm grant` it (a development permission) to an app. Anyone with adb on the TV already controls it, so that adds
  nothing. Release builds don't contain the activity.

## Not changed

- The provider connection itself, StreamGate, the 1.17 revoke order (stop the stream, then release), the signing and
  sealing of lease answers, and the hub's lease TTL and silent-holder margin.
- The TV's built-in hub (a TV acting as hub) has no priority or preemption and no device cap; a TV that is the hub
  can't open a second tile (it isn't a hub client).

## For the 1.36 builder (open items, no change in 1.35)

- **Guide preview in multiview (review N7):** a guide preview takes its own `guide-preview` lease. With two tiles
  held, the hub's 2-lease cap answers `device_limit`, so the preview can't play while multiview is on. The screens
  should either not offer the preview in multiview or say why; never release a tile to make room for it.
- `MultiviewSession` is the lease API the screens drive: `adoptA`, `openB`, `closeB` (Back), `onStop` (ON_STOP),
  `onGone` (collapse on a revoke or lost lease). `SyncManager.acquireMultiview` needs tile A's video format for the
  decoder probe, read on the player's thread before it's called.
