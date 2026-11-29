# Release check: Cats Eye fix-1.13 (e5213a1, plus 686ddf8 M13 docs)

Independent checker: Claude, 2026-11-29. I didn't build any of this. Reviewed `integration..fix-1.13` against
`recheck-1.8.1.md`, `final-1.13.md`, CLAUDE.md, SECURITY.md, threat-1.9/1.11/1.12 and pairing-v3.md.
Emulator only: my own AVD `tv_release` on emulator-5566, debug build, server `demo-public`, a throwaway test hub on
127.0.0.1:18931 (10.0.2.2 from the emulator), setup page redirected on host port 18932. No real TV, no Pi, no real
logins or keys: every password below is a planted fake. Nothing was pushed or published.

Paths are relative to `app/src/main/java/me/proctor/shieldplayer/` unless they start with `hub/`, `tools/`,
`scripts/` or `docs/`. Probes live in my scratch folder (`probes/hub_probe.py`, `dupsid.py`, `codex_verify.py`,
`rogue_invite.py`) and are not committed.

## Verdicts

| Release | Verdict | Why |
|---|---|---|
| 1.9 scores (Game Companion) | SHIP-WITH-NOTES | Live ESPN data works; the panel no longer clips (64). Notes: the "Which game?" picker opens without focus, so Down zaps the channel until you press Right (59, 63); the spoiler delay still skips Plays/Stats/Odds (M7, open). "Puck line" is unit-tested only: no NHL game was on the board today. |
| 1.9 Bets and Fantasy | SHIP-WITH-NOTES | Inherited issues 1 to 4 are settled enough: no offline code search (probe and Codex agree), replay closed except a restart edge (P-M3), executor bounded, admin key writes sealed (probe). M13 recorded as approved in 686ddf8 (docs only; I verified the commit, not the approval itself). Fix P-M1 to P-M3 next. |
| 1.10 player polish and Easter eggs | SHIP | Next episode is one press away and crosses seasons (S2:E8 to S3:E1, 48). Skip Intro, next-episode card, cast on pause, cat walk, rain and credits roll all work. Episodes row no longer goes stale. |
| 1.11 Where to watch | SHIP-WITH-NOTES | H6 fixed on screen (25). M8 (uncapped TMDB reads) and M10 partial remain. Sections beyond "In Cats Eye" weren't seen (no TMDB key used). |
| 1.12 live TV | SHIP-WITH-NOTES | The runaway recorder (H5) is fixed: cache stayed under 1 MB. Pause, rewind and fast-forward respond. Keep pause and rewind labelled experimental: after a 2-minute pause, Play resumed 4 s behind live (position lost), then "Reconnecting"; once the player showed "Can't reach your TV service" behind the channel editor (66, 67). M1 (reminder behind the PIN picker), M3 (custom groups bypass the adult filter, probe) and M4 are still open. |
| 1.13 external EPG and logos | SHIP-WITH-NOTES | H3 and H4 fixed with tests. M2 (a truncated `<tv>` wipes the guide) and M6 (provider guide redirects into the LAN; CGNAT not private) still open, by probe. |

Pairing v3 overall: **sound core, ship with notes.** No offline guessing, subgroup checks right, transcript binds both
values and the hub keys. Three MEDIUMs found (one mine, two from Codex, all re-proved) and several LOWs, below.

## Checks

| Check | Result |
|---|---|
| `./gradlew --no-daemon testDebugUnitTest --rerun-tasks` | PASS. 308 tests, 0 failures, 0 errors, 0 skipped. |
| Hub tests in a venv with `cryptography` | PASS. 77 tests (`test_catseye_hub`, `test_catseye_cli`, `test_catseye_feeds`) on cryptography 38.0.4 (bookworm's version, Python 3.9) and on 50.0.2 (Python 3.12). `tools` tests: 14 OK after my tool fixes. |
| `scripts/release.sh` (venv `python3` first on PATH) | PASS, exit 0. Signer = release key `7acaedb6…0e53`; privacy guard clean on repo and APK. Gate PASS. It rewrote `hub/install.sh` checksums; I restored the file. Nothing published. |
| `hub/soak.py --minutes 10` | PASS. RSS 40.4 to 17.2 MB, 2 threads max, sync p50 6.3 ms / p99 20.7 ms, DB+WAL −354 KB, 0 5xx, 0 call failures. Abuse (300 idle sockets, negative length, 20×4 MB, 40×16 MB to export, request flood): peak 19.0 MB, worst hello 9.1 ms, alive. |
| `tools/soak_tv.py --minutes 20` | PASS, and valid this time (evidence below). |
| `tools/a11y_check.py` | 13 of 15 screens pass; 2 fail (table below). |
| Codex `exec --sandbox read-only` on `git archive e5213a1` + the diff | 1 HIGH, 5 MEDIUM, 2 LOW. Each re-checked; three re-proved by probe. Codex's HIGH is a MEDIUM in my rating. |

### Scan (build/release/scan-report.md)

| Tool | CRIT | HIGH | MED | LOW | Notes |
|---|---|---|---|---|---|
| semgrep | 0 | 0 | 4 | 1 | 1 scanner error (`demo_ts.ts` syntax) that did not fail the gate: that's M5 in action |
| bandit | 0 | 0 | 11 | 39 | |
| osv-scanner | 0 | 0 | 0 | 0 | |
| pip-audit | | | | | "skipped: standard library only". Stale: the hub now needs `cryptography` (apt), which no scanner covers |
| detekt | | | | | 4,809 quality findings |
| MobSF | 0 | 1 | 11 | 1 | The HIGH is the owner's accepted cleartext item, listed under Accepted; score 58/100 |

### TV soak (20 min, emulator-5566, hub-leased demo login)

| Metric | Value |
|---|---|
| Phases | VOD 10 min (hub killed and restarted at 154, 296, 408, 520 s), zap 6, Dream 4 |
| Playback checks | vod_start, vod_end, zap_start, zap_end: all `front = me.proctor.shieldplayer`, `playing = true` (its pid's AudioTrack `state:started` in `dumpsys audio`), no "Reconnecting" |
| Screens | `previews/release/soak/soak-1-vod.png` and `soak-2-live.png` both show the demo video full screen |
| Zapping | 8 zaps, 5 distinct (2,3,4,3,4,5,6,5 of 6) |
| Leases at phase end | VOD 1, zap 1 (the hub's own count, from the demo login it leased) |
| Crash / restart within a phase | none |
| Java heap growth in VOD | +4.5 MB (range 14.6 to 36.1 MB) |
| Threads first/last | 46 / 31, not climbing |
| PSS max / image cache | 140.0 MB / 0.0 MB |
| Planted strings in logcat | 0 of 3 |
| Jank | 20.4% of 113 frames (emulator, reported only) |

Test-tool fixes I made, committed separately (no product code touched):
- `beb0cf5` soak_tv: the admin client now gets the pinned `box_pub`. Without it every `add_login` failed sealing and
  the soak would fail "couldn't put the demo login in the test hub" (reproduced: `CliError … no hub key`).
- `3054fbb` soak_tv: VOD starts by checked focus. Back on Home now opens "Leave Cats Eye?", and the old blind
  Back-Back-Right-OK answered it, leaving the launcher in front (2-minute dry run). Zapping skips the one-card Recently
  Watched row ("1 of 1"). Both have tests.

### a11y

| Screen | Result |
|---|---|
| Cinema: Home, Live, Movies, Shows, Settings | PASS |
| Glass Home, Hub Home, Classic Home, Guide-as-Home grid, show detail, VOD player bar | PASS |
| Search, keyboard closed (no-match and results) | PASS |
| Search with the keyboard open | FAIL: `[944,284][1204,380]` and `[1220,284][1800,380]`, the keyboard's Voice and "Use system keyboard" buttons |
| Guide-as-Home menu open | FAIL: `[80,963][828,1059]`, the "Layout: Guide" item, cut off at the bottom of the menu |

Not run: Who's watching, the setup entry screen.

## Prior findings

### recheck-1.8.1 (HIGH and MEDIUM)

| ID | Status | Evidence |
|---|---|---|
| N-H1 one packet kills the hub | FIXED | Probe: `Content-Length: \xb2` and `١` both get 400; hello answers in 0.7 ms after. |
| N-H2 unbounded pre-auth memory and queue | FIXED | Probe: 40×16 MB unauthenticated uploads to `/v1/admin/export` plus 600 complete requests: RSS 40.3 to 40.7 MB, worst hello 5.1 ms. TV side (N-M6): `ServerLimitsTest`. |
| N-H3 offline brute force, cloneable fingerprint | FIXED, with a residual | SPEKE: recorder and rogue get nothing to search offline (tests, my reading, Codex). Fingerprint is over the P-256 keys. Residual: a rogue hub gets many online guesses per TV invite run (P-M1). |
| N-H4 Guide layout trap | FIXED | Back opens a Home menu; Search and Settings reachable; Back returns to the grid; Back again asks to leave (30 to 35). |
| N-M1 TV rewrites the pool | FIXED | Probe: TV `logins/remove` → 403 `admin_role_needed`; a TV share stays invisible to another TV. |
| N-M2 replay after 1,024 or restart | PARTIAL | Probe: replay refused immediately, after 1,100 requests and after a restart. A request stamped up to 10 min ahead replays after a restart (P-M3). |
| N-M3 secrets in plain bodies | FIXED | Relay probe: planted login password, OpenSubtitles key and password, approve code: none on the wire. A plain password gets 400 `seal_required`. |
| N-M4 lease renewal dies on HubMoved | OPEN, real severity LOW | `sync/SyncManager.kt:656` still catches only IOException. Needs a hub move mid-playback; then a second TV can lease the same login. |
| N-M5 in-app hub full-store scans | OPEN (not in this branch), MEDIUM on a 1 GB stick acting as hub | `sync/HubCore.kt` unchanged in that area. |
| N-M6 MiniHttp pre-allocation | FIXED | 3d8bed6, `ServerLimitsTest`. |
| N-M7 `file://` art | FIXED | 12c77dc, `ArtSourceTest`. |
| N-M8 Share deletes unshared logins | OPEN, real severity LOW | `sync/SyncManager.kt:392` still clears the whole local pool when any upload succeeds. Data loss of a typed login, no security impact. |
| N-M9 can't move off an in-app hub | OPEN, real severity LOW | No caller of `newCode("move")`; `sync/HubCore.kt:143`. Functional gap only, and the owner's hub isn't paired yet. |
| H1, H6, H8 (from 1.8) | FIXED | Via N-M1, N-H3 and the wrong-guess budget (persisted on the Pi hub). |

### final-1.13

| ID | Status | Evidence |
|---|---|---|
| H1 Bets/Fantasy past their gate | FIXED as far as the gate goes | Issues 1 to 4 addressed (above); M13 recorded in 686ddf8. Residuals P-M1 to P-M3. |
| H2 fetcher drip | FIXED | My own probe: 1 byte every 0.5 s in headers and in body, `deadline=3.0`: `FetchProblem deadline` at 3.0 s both times. |
| H3 XmlPull bare attributes | FIXED | 7d5316a, `GuideSafetyTest.m1BareAttributesCountTowardTheCap`. |
| H4 blur upscales narrow images | FIXED | 20a2b76, test in the unit suite. |
| H5 timeshift recorder spins | FIXED (spin); feature still flaky | Emulator: cache 488 to 836 KB, never near 512 MB; pause/rewind/FF respond. See 1.12 notes. |
| H6 Search hides results after no-match | FIXED | "zzqx" then "night": counts and the Channels row on screen, Down reaches Midnight Matinee (24, 25). |
| M1 reminder behind the PIN picker | OPEN | `ui/LiveExtras.kt:166-203`: the prompt loop and its auto-`onWatch` still use `signedIn` (includes Profiles); `AppState.kt:1176` has no profile check. Code read only. |
| M2 truncated guide wipes the good one | OPEN | Scratch JVM probe: `<tv …><programme start="2026112` parses with no error and `sawRoot=true`, which `guide/GuideRepository.kt:142` commits. |
| M3 custom groups bypass the adult filter | OPEN | Scratch probe: an adult channel in "Favourites" survives the `AppState.kt:707` filter. |
| M4 reminder can't switch an open player | OPEN | `ui/PlayerScreen.kt:90-92` unchanged (unkeyed `remember`). Code read only. |
| M5 scan.py passes an incomplete scan | OPEN (known), MEDIUM | This run: semgrep reported a scanner error and the gate still passed. |
| M6 provider guide redirects into the LAN | OPEN | Probe: `redirectAllowed(public → 192.168.1.1, noPublicToPrivate=false)` = true; `isPrivate(100.64.1.1)` = false. Correction: `::ffff:192.168.1.1` is already handled (Java returns an Inet4Address). |
| M7 spoiler delay skips Plays/Stats/Odds | OPEN | `ui/GameCompanionUi.kt:173` still feeds `GameData.summary(g)` straight to the panel. |
| M8 uncapped TMDB reads | OPEN | `Artwork.kt:66, 266` still `readBytes()`. |
| M9 Next episode across seasons | FIXED | Emulator (48); `EpisodeQueueTest`. |
| M10 release process | PARTIAL | `hub/install.sh` checksums still stale at HEAD (release.sh rewrote both `SUM_catseye_hub_*`). |
| M11 demo login via hub never plays | OPEN in product, worked around in the tool | `hub/catseye_cli.py` and debug `DemoMode` unchanged; soak_tv stores the bare name. Debug only. |

## Pairing v3 review

**Generator and subgroup checks: correct.** `g = (5×SHA-512 mod p)^2`, so g is in the order-q subgroup; 0 and 1
refused, and p−1 can't occur (−1 is a non-residue mod this p). Received values must satisfy `1 < Y < p−1` and
`Y^q = 1` on both sides (`hub/catseye_hub.py:200-212`, `sync/PairingV3.kt:59-68`). Direct check: 0, 1, p−1, p, p+1 and
a non-residue refused, 2 (a residue) accepted. No rejection-sampling loop, so no Dragonblood-style timing on g.

**Offline guessing: none found.** The device confirms first; the hub sends nothing code-dependent before a correct
confirm; a recorded A, B, signature and confirm all depend on exponents the recorder doesn't hold. A rogue TV gets
one guess per hub run, counted against 20 an hour.

**Rogue hub, online guesses: more than one per run (P-M1).** Proved on the emulator: `rogue_invite.py` answered the
TV's invite, and on each `/v1/invite/finish` it tested one code guess against the TV's confirm and dropped the
connection. The TV treats that as an IOException, polls again with the same ticket, takes a fresh B and sends another
confirm. Result: 25 guesses in 64 s from one run (about 240 in the 10-minute window). When I fed it the right code
(read off the emulator screen, standing in for a lucky guess) the TV joined the rogue and started syncing to it.
Odds per invite are still about 2.4×10⁻⁶, but the design's "one online guess per run" is false.

**Reflection and replay across runs.** Labels `dev-confirm`/`hub-confirm` and ordered A, B stop reflection
(reflecting B as A gives a fresh run). Old finishes get 410. But a duplicate `sid` overwrites a live run: probe, a
replayed start made the legitimate finish fail `403 wrong_code` and count against the budget (P-L1).

**Binding.** T binds kind, sid, A, B, hub_id, sign_pub, box_pub; the done MAC adds device_id, hub_id, role and
secret_enc. Not bound: the requested device name and id, and the hub's display name (P-L2).

**KDF.** HMAC-SHA256 keyed by the 256-byte z (HMAC hashes it to SHA-256(z) first), with distinct labels and T. No
break found, but it's custom; HKDF would be standard. The secret is sealed with `hsc1` (HMAC-CTR plus HMAC tag,
encrypt-then-MAC, separate keys): sound composition, but it contradicts the design's "no hand-rolled primitives"
when AES-GCM is on both sides (P-L3).

**Timing.** Non-constant-time `pow`/`modPow` doesn't matter much here: exponents are 320-bit and per run. P-M1 does
let a rogue time up to ~240 chosen-base operations against one TV exponent, which is far from enough over Wi-Fi, but
recovering x would give g and then an offline search, so fixing P-M1 also closes this.

**Attempt limiting.** Pi hub: 5 starts and 10 finishes a minute per address, 20 wrong an hour then closed, persisted.
In-app hub: same counters but in memory, so an app restart resets them (with a new code) (P-L4). TV: no limit on
confirms per run (P-M1). Code rotation doesn't revoke a started run (P-M2). Invite finish ignores closure and run age
(P-M4).

**Pinning and mismatch.** The TV pins sign_pub and box_pub only after the MAC checks. The invite prompt's fingerprint
comes from unauthenticated `/v1/invites` and is never compared with the signed run: my rogue showed the real hub's
"770E A544 663F 8B87" and the TV joined it with other keys (P-L5). After pairing, the pin only matters for sealing;
answers are authenticated by the device HMAC key. Same-hub_id key change: `prove()` ignores it, sealed writes then
fail closed. `repointFromDiscovery()` (`sync/SyncManager.kt:755-764`) drops the new keys learned by `prove()`, so after a
discovery-based move sealed writes go to the old key and fail (P-L6).

**Library use.** ECDSA DER and SHA-256 match on both sides (live pairing and invite between the Python hub and the
emulator worked). Python validates EC points; HKDF parity is tested against RFC 5869; GCM IVs are random with
per-message ephemeral keys. Kotlin `loadPublic` checks only a 256-bit field, not P-256 exactly (nit). Android's
on-curve check for `open()` is asserted in a comment, not tested on a device.

**A standard PAKE instead?** It wouldn't remove hand-written code on the TV. Debian has `python3-spake2` (0.8-2 in
bookworm, 0.9-1 in trixie; checked on packages.debian.org), but Android has no SPAKE2, so the TV side would need its own
Ed25519-group code. Bouncy Castle (pure Java) has J-PAKE and SRP-6a with no native deps, but the hub is Python. I'd
keep SPEKE and fix the items below.

### Pairing findings

| ID | Sev | Finding | Proof |
|---|---|---|---|
| P-M1 | MEDIUM | TV re-sends a confirm for the same invite run after any IOException; a rogue hub tests a new guess each time. `sync/SyncClient.kt:156-163`, `sync/SyncManager.kt:342-356`, `AppState.kt:964-967`. Fix: mark the ticket spent before the first confirm; never accept a second B. | Emulator probe, 25 guesses in 64 s; TV joined the rogue on the right code (10 to 12). Codex #2 agrees. |
| P-M2 | MEDIUM (Codex: HIGH) | `catseye_hub.py code` runs in another process, so the server's `pair_runs` survive rotation; `pair_finish` checks only that some code of that purpose is live. A run started on an old admin code still gets admin, and burns the new code. `hub/catseye_hub.py:571-583, 941-955`. Needs the old code and a run started within 2 minutes. | `codex_verify.py`: 200, role admin. |
| P-M3 | MEDIUM | Timestamps up to 10 min ahead pass, and after a restart only `ts < started` is checked: a future-dated request replays. `hub/catseye_hub.py:691-702`, `sync/HubCore.kt:244-250`. Reads gain nothing (answers are sealed per nonce); writes could repeat. | `codex_verify.py`: 200, 401, then 200 after restart. |
| P-M4 | LOW-MEDIUM | `invite_finish` checks neither closure nor run age: staged runs stay guessable after pairing closes, and a run finishes an hour later. `hub/catseye_hub.py:1061-1076`; same in HubCore. | `codex_verify.py`: 200 an hour later with pairing closed. |
| P-L1 | LOW | Duplicate sid/rid overwrites a live run (DoS, burns budget). | `dupsid.py`. |
| P-L2 | LOW | Device name and requested id aren't bound; a MITM can rename the TV or retarget an invite to another invited name. | Reading; Codex #4. |
| P-L3 | LOW | Custom KDF and `hsc1` for the sealed secret, against design requirement 4. | Reading. |
| P-L4 | LOW | In-app hub wrong-guess budget and closure are memory-only. `sync/HubCore.kt:104-106, 654-687`. | Reading; Codex #5. |
| P-L5 | LOW | Invite prompt fingerprint is unauthenticated and never compared. Fix: abort if the signed run's fingerprint differs from the prompt's. | Emulator (10, 11). |
| P-L6 | LOW | Pin handling on moves: `repointFromDiscovery` loses the new keys; same-id key change ignored. | Reading; Codex #8. |
| P-L7 | LOW | Non-ASCII `confirm` makes `hmac.compare_digest` raise: 500, and the guess isn't counted (run is consumed, nothing leaks). | `hub_probe.py`. |

## New findings (non-pairing)

- **MEDIUM. Game Companion picker opens without focus** (1.9). With "Which game?" up, Down zapped from Summit Sports 1
  to Court Vision; Right is needed to reach the list (59, 63). Breaks "game panel first" key priority until then.
- **LOW. Timeshift playback is unreliable on the demo source** (1.12, experimental, off by default): position lost after
  a 2-minute pause; "Reconnecting"; once "Can't reach your TV service" (66, 67). The timeshift badge and the
  "Reconnecting…" panel overlap at the top (58).
- **LOW. Docs drift.** threat-1.9.md says `catseye_hub.py` never imports `cryptography`; it does now. scan.py still calls
  the hub "standard library only" and skips pip-audit, so the hub's one dependency is unscanned.
- **LOW. a11y** (table above): keyboard Voice and "Use system keyboard" buttons; the Guide menu's last item is clipped.
- **NIT.** After the bar times out, Next episode keeps its primary fill, so it reads as focused while OK pauses (50).
  Konami code moves focus when started on Featured (51). Reminder dialog's Close still clips. Focus after toggles and
  after the credits roll still jumps (Update guide, Reload channels).

## QA (emulator-5566, screenshots in previews/release/, git-ignored)

| Item | Result | Shots |
|---|---|---|
| Pairing v3, CLI admin: wrong code, then right | PASS: "That code didn't match", then paired, fingerprint 770E A544 663F 8B87 | (CLI) |
| Pairing v3, TV via setup page: wrong code, then right | PASS: "That code didn't match. Check the code on the hub.", then "Paired"; TV shows the same fingerprint | 03, 04 |
| Invite and approve: wrong approve, then right | PASS: CLI "didn't match"; TV dialog closes; rejoin with a new code; "Approved… joined" | 05 to 09 |
| Rogue hub vs invite | Rogue got 25 guesses in a minute; TV joined it on the right code (P-M1) | 10 to 12 |
| Guide-as-Home to Settings and Search | PASS (N-H4 fixed) | 30 to 35 |
| Next episode mid-episode | PASS: one press away (Down), labelled | 45 |
| Next episode on a season's last episode | PASS: S2:E8 offers S3:E1; series end S3:E9 shows none | 46, 48 |
| Episodes row after timeout | PASS: bar hides, focus returns to the video, OK pauses; no stale tray | 49, 50 |
| Cinema Back | PASS: Featured → rail Home → "Leave Cats Eye?" (Stay focused) | 15 |
| Search no-match, then Down | PASS: Down lands on "Search by voice"; then "night" shows rows | 22 to 25 |
| Where to watch | PARTIAL: "In Cats Eye" plus the TMDB-key hint (no key used) | 26 |
| Skip Intro and next-episode card | PASS: Skip intro jumped to 0:43; card "S3:E8 Playing in 3 s" with Play now / Cancel | 42 to 44 |
| Cast on pause | PASS: Demo Actor 1 to 6 | 50 |
| Easter eggs | PASS: cat walk (51), rain (53_rain_1), credits roll (54) | |
| Game panel layout, "Puck line" | Layout PASS (tabs wrap, nothing clipped, 64). "Puck line": no NHL game today, unit test only | 64 |
| Live key priority | Panel open: Play/Pause pauses, Back closes the panel and stays on the channel; picker without focus lets Down zap (MEDIUM above). Pause and rewind on: pause/rewind/FF work. Channel editor: Back closes it, next Back leaves the player | 59 to 66 |
| Reminders | PARTIAL: Remind me sets it, button becomes "Cancel reminder"; fire time not reached | 68, 69 |
| Every layout's Home and Back | PASS: Glass, Cinema, Hub (Home → Stay), Classic (Back asks to leave, N-L2 fixed), Guide | 20, 36 to 40 |
| PiP | NOT TESTABLE (no PiP on this image) | |
