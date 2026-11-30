# Pairing v3: SPEKE under the one-time code, a pinned hub key, sealed secrets

Status: built on branch fix-1.13 (2026-11-29). Closes N-H3, N-M2 and N-M3 from `docs/reviews/recheck-1.8.1.md`.
This design needs an independent review and a Codex second opinion before it ships (CLAUDE.md, release rule 2).
The builder did not grade it.

## What was wrong (v2)

- The device sent `tag = PBKDF2(code, nonce)[0:32]`, and the hub sealed the secret under the other half.
  Anyone who recorded it could try all 10^8 codes offline: about 20 minutes on one GPU. A rogue hub that
  received the TV's invite request could do the same while the TV waited.
- The fingerprint was `sha256("catseye-hub:" + hub_id)`. `hub_id` is public, so a rogue could copy it.
- Provider passwords, the OpenSubtitles key and the invite approve code went to the hub in plain bodies.
- The replay cache held 1,024 nonces and was cleared by a restart.

## Requirements

1. A recorded exchange, a rogue hub, or a rogue TV gets at most one online guess per run, and nothing to test
   code guesses against offline.
2. The fingerprint is bound to a private key the hub holds, which a rogue can't present.
3. The device pins that key.
4. No hand-rolled primitives. The hub uses Python's `cryptography` (Debian apt `python3-cryptography`, 38 or
   newer). The app uses platform JCA only (API 26+): SHA-2, HMAC, EC P-256, ECDSA, ECDH and AES-GCM. No new
   app dependency.

## Pieces

### Hub identity

- Each hub (the Pi hub and the app's built-in hub) makes two P-256 keys on first run:
  - `sign`: ECDSA-SHA256 over pairing transcripts;
  - `box`: ECDH, for secrets sealed to the hub.
- The private keys are stored encrypted with the hub key: in `meta.identity` (hsc1) on the Pi, and in the
  `identity` field of the state JSON in the app. They travel nowhere, and they're not part of a hub-move export.
- The public keys are SubjectPublicKeyInfo DER, base64. `/v1/hello`, `/v1/prove`, every pairing answer and
  `admin/status` carry `sign_pub`, `box_pub` and `fingerprint`.
- **Fingerprint:** `SHA-256("catseye-hub-v3|" + sign_pub + "|" + box_pub)`, first 16 hex digits, upper case, in
  four groups ("2BC2 1702 8494 4D96"). That's 64 bits; v2 had 32. It identifies the keys. A rogue can't present
  them, because every pairing answer is signed with `sign`.

### SPEKE (ISO/IEC 11770-4) over RFC 3526 group 14

- p is the 2048-bit MODP safe prime, and q = (p-1)/2.
- `g = H(kind, sid, code)^2 mod p`, where H is five SHA-512 blocks of
  `"catseye-pake-v3|" + i + "|" + kind + "|" + sid + "|" + code` (i = 0..4), reduced mod p. Squaring puts g in
  the order-q subgroup. `kind` is `pair` or `invite`. `sid` is the run id (a fresh 16 random bytes), so nothing
  can be precomputed across runs.
- Each side picks a fresh 320-bit exponent x (at least 2x the 112-bit strength) and sends `X = g^x mod p` as
  512 hex digits. A received value must satisfy `1 < Y < p-1` and `Y^q = 1 (mod p)`, or it's refused.
- `z = Y^x mod p` (256 bytes). Transcript:
  `T = SHA-256("catseye-v3|" + kind + "|" + sid + "|" + A + "|" + B + "|" + hub_id + "|" + sign_pub + "|" + box_pub)`.
- Keys: `dev_confirm = HMAC(z, "dev-confirm" || T)`, `hub_key = HMAC(z, "hub-confirm" || T)`,
  `seal = HMAC(z, "seal" || T)`.
- The exchange binds identities and both public values, as Hao and Shahandashti's fixes to SPEKE require.

Why SPEKE and not CPace or SPAKE2 over a curve:
- The platform has no X25519 below API 33, and JCA has no point addition or hash-to-curve. Either would mean
  hand-written curve math.
- SPEKE needs only modular exponentiation, plus a hash for the generator. Modexp is `pow` in Python and
  `BigInteger.modPow` in Kotlin, because `cryptography`'s FFDH can't take a code-derived generator (and FFDH is
  deprecated there).
- These aren't constant-time. The exponents are fresh per run and used once, so one network timing sample per
  exponent doesn't recover it. The reviewer should weigh this.

### Message flow: code pairing (the hub shows the code; a TV or the CLI types it)

1. `POST /v1/pair/start {sid, a, device_name, device_id}` returns
   `200 {sid, b, sig, hub_id, name, sign_pub, box_pub, fingerprint}`, where `sig = ECDSA(sign, T)`.
   - The hub sends no confirm value at this point.
   - Every start counts against the per-address limit (5 a minute).
   - One code is live at a time. `code` replaces any other.
2. The device checks `sig` against `sign_pub`. If it doesn't verify, the device stops: a rogue can't sign for
   copied keys. It then sends `POST /v1/pair/finish {sid, confirm: dev_confirm}`.
3. If the confirm is wrong, the hub returns `403 wrong_code`, the attempt counts toward the 20-an-hour total,
   and the run is dropped. If it's right, the code is burned and the device minted, and the hub returns
   `200 {device_id, hub_id, name, role, secret_enc: hsc1(seal, secret), mac}`, where
   `mac = HMAC(hub_key, T || "|" + device_id + "|" + hub_id + "|" + role + "|" + secret_enc)`.
4. The device checks `mac`, opens the secret, and pins `sign_pub` and `box_pub` with its credentials.

`POST /v1/pair` (v2) now answers `410 upgrade_needed`.

### Message flow: invites (the TV shows the code; the admin approves with the CLI)

1. `POST /v1/invite/request {rid, a, device_name, device_id}` returns 202. The request carries only the run's
   public value. Nothing in it depends on the code alone.
2. `catseye invite approve` sends `{code_enc}`, sealed to the pinned box key. For each live request, the hub
   computes its half of a run under that code and returns `202 {staged}`.
3. The TV polls `POST /v1/invite/pickup {rid}`. It gets 202 while waiting, then the same answer as pair/start.
   It verifies `sig`, then sends `POST /v1/invite/finish {rid, confirm}`.
4. The hub checks the confirm.
   - Wrong: `403`, a wrong guess is counted, and the result is "wrong_code".
   - Right: the device is minted, the invite is used, other requests for the name are dropped, the result is
     "joined", and the hub returns the same done message as pairing.
5. The CLI polls `/v1/admin/invites` `results` for up to 30 s and prints whether the TV joined or the code
   didn't match.

Each attacker case:
- **Passive recorder.** It sees A, B, the signature, the confirm and the sealed secret. Each depends on an
  exponent it doesn't have, so a guessed code can't be checked (tests:
  `test_a_recorded_exchange_gives_nothing_to_test_codes_against` and
  `PairingV3Test.aRecordedPairingGivesNothingToTestCodesAgainst`).
- **Rogue hub.** It holds the TV's A and answers with B under one guess. The TV's confirm lets it check that
  one guess and nothing else. After that, the TV fails and stops (tests:
  `test_a_rogue_hub_gets_one_online_guess_not_an_offline_search`, invite and pair variants). A rogue that copies
  the real hub's keys fails the signature check (`test_the_tv_pins_a_key_the_rogue_cannot_present`).
- **Rogue TV that files its own request for the name.** Its run is answered under the admin's code. Its
  confirm is one online guess, it counts toward the budget, and it's refused
  (`test_an_attacker_request_is_useless_without_the_tv_code`).

### Sealed request fields ("ecs1")

- Format: `"ecs1." + base64url(eph_pub(65, uncompressed) || iv(12) || AES-256-GCM ciphertext and tag)`.
- The ephemeral P-256 key does ECDH with the pinned `box_pub`, and
  `key = HKDF-SHA256(salt = eph_pub, ikm = shared, info = "catseye-ecs1|" + aad)`.
- `aad = path + "|" + request nonce`, so a sealed field opens only inside the signed request that carries it.
- These routes require sealing, and a plain `password`, `value` or `code` field gets
  `400 seal_required`:
  - `/v1/logins/add` (`login_enc`)
  - `/v1/admin/keys` (`value_enc`)
  - `/v1/admin/invite/approve` (`code_enc`)
- Answers that carry secrets keep v2's `payload_key(K, nonce)` encryption (lease, keys, secrets, export).

### Replay

- Each nonce is remembered until `max(ts, now) + 10 min`.
- At 4096 live nonces for one device, the hub refuses with `429` and never evicts a live entry.
- A request stamped before the hub process started is refused with `401 bad_time`. The client's existing
  bad-time retry re-signs with the hub's clock, so a restart can't reopen a replay window.
- Clients treat an unsigned 429 like an unsigned 401: as a refusal, not as an untrusted hub.
- 1.13.1 (P-M3): a request may be stamped at most 60 s ahead of the hub's clock (10 min behind, as before). A nonce
  from a request stamped ahead of the hub's clock is also saved (the Pi's `nonces` table, the in-app hub's state) until
  it expires, because `started` doesn't cover it yet after a restart.

### Runs after 1.13.1 (P-M1, P-M2, P-M4)

- The TV sends one confirm per invite code. The ticket is spent before the confirm leaves, so a dropped or refused
  confirm can't be retried with a fresh B: the TV shows "That code was used up" and needs a new invite and code.
- A pairing run is tied to the exact code it started on. A new code (`code`, `code --admin`, `code --move`, even from
  another process) or a used or expired one ends the run with `410 run_gone`, and the new code isn't burned.
- An approved invite run lives `PAIR_TTL` (2 minutes), like a pairing run, and dies with `423` if pairing closes
  before the TV confirms (its confirm isn't checked).

### Household logins (H1)

- Only an admin removes logins, or (1.17) a TV whose request carries the household admin PIN, sealed and checked
  by the hub (`docs/hub-protocol.md`, "Household admin PIN"). The same PIN gates a TV renaming, ordering or adding
  household logins and setting its own priority.
- A TV may add (Share them), but its login is tagged `shared_by` and stays its own: other TVs never see or
  lease it, and it can't take an existing id. `POST /v1/admin/logins/approve {id}` releases it to the household.

## Migration from already-paired devices

- **Pi hub.** The identity keys are made on the first v3 start, and devices keep their device keys. Every
  device still has to pair again for its pin: a v2 TV's stored credentials have no `sign_pub` or `box_pub`. On
  upgrade, the app clears them and shows "Your hub was upgraded. Pair this TV again" (the `repair_needed` path,
  as in the v1 to v2 bump).
- **Admin CLI.** A `~/.catseye` config without `box_pub` gets "This pairing is from before protocol 3. Run
  `catseye_hub.py code --admin` and pair again."
- **In-app hub.** It makes its identity on first load and saves it. Its own device credentials are re-pinned
  from the core at start (no re-pair for the hub TV itself). Other TVs pair again.
- **Hub moves.** The new hub has its own identity. Devices follow the signed moved note, and `prove()` on the new
  hub (HMAC-signed with the device key both hubs hold) carries the new keys, which become the pin.
- The owner's hub isn't paired yet, so the clean protocol bump costs nothing there.

## Open for the reviewer

- SPEKE modexp isn't constant-time (see above).
- The fingerprint shown in the TV's invite prompt comes from the unauthenticated `/v1/invites`. It's display
  only. The pin comes from the signed run.
- `catseye invite approve CODE` still takes the code in argv (N-L7). It's single-use and now sealed on the wire.
