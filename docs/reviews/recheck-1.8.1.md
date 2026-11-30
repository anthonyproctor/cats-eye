# Cats Eye 1.8.1: independent QA and security re-check

Commits checked: 6546d86..60b8cd5 on top of 22a9a14. Date: 2026-11-29. The reviewer did not build this release.
Emulator only (AVD tv_1080p, emulator-5580, debug build, server demo-public). No real TV, no Pi hub, no real logins or
keys: every login, password and key below is a planted fake.

## Verdict: FAIL

Four HIGH items are open, so 1.8.1 can't ship:

- **N-H1.** One packet kills the hub.
- **N-H2.** Unauthenticated uploads can push hub memory past 1 GB, and the work queue has no limit.
- **N-H3.** A recorded or rogue-received pairing exchange can be brute-forced offline. Because the hub fingerprint is cloneable, this reopens the rogue-hub path for unpaired TVs (C1 and H8).
- **N-H4.** Choosing the Guide layout traps the viewer on the guide. It's a regression from the Guide Back fix.

Most of the 1.8 findings are really fixed and were verified with probes:

- the invite claim, the XSS, the CLI password leak, export modes, device id takeover, Host checks, slow-loris, negative lengths, keyboard focus and Cinema focus;
- leases and cursors (from the code);
- and more in the table below.

Hub unit tests (38), Android unit tests (181), the a11y tool tests, the 10-minute hub soak and the 20-minute TV soak (after fixing the tool) all pass. The soaks are green, but the open HIGH items make this a FAIL.

## Checks run

| Check | Result |
|---|---|
| `./gradlew testDebugUnitTest --rerun-tasks` | PASS. 181 tests, 0 failures, 0 skipped. |
| `cd hub && python3 -m unittest test_catseye_hub test_catseye_cli` | PASS. 38 tests in 35 s. |
| `python3 soak.py --minutes 10` | PASS. RSS 13.9 to 11.8 MB, max 2 threads, sync p50 6.0 ms and p99 15.9 ms, DB plus WAL −334 KB, 0 5xx, abuse peak 12.5 MB, worst hello 9.5 ms. |
| `tools/test_a11y_check.py` (run from `tools/`) | PASS. 5 tests. From the repo root it fails to import `a11y_check`, a path quirk only. |
| `tools/soak_tv.py --minutes 20` (fixed tool, see below) | PASS on run 2 (fixed tool). Run 1 failed on tool problems. |
| Codex `exec --sandbox read-only` on a clean `git archive 60b8cd5` | 4 HIGH, 10 MEDIUM. Each one was verified and is folded in below. |
| Re-check probes (scratch: `probes/hub_probe.py`, `threat_probe.py`, `xss_harness.py`) | Results are cited inline. |

## Prior findings: status

Paths are relative to `app/src/main/java/me/proctor/shieldplayer/` unless they start with `hub/`.

### Claude security review 1.8

| ID | Status | Evidence |
|---|---|---|
| C1 rogue hub (mDNS, moved, replaces) | FIXED for paired TVs | <ul><li>Every answer must carry `X-CE-Sig` (SyncClient.kt:55).</li><li>"moved" must be signed and private (SyncClient.kt:56-60).</li><li>A new address must pass `prove()` before use (SyncManager.kt:223, 734-744).</li></ul>For unpaired TVs, see N-H3. |
| C2 invite claim with no code, DNS rebinding | FIXED | <ul><li>Probe: the attacker's pickup gave 202, then 410 after the real approval. The TV's pickup gave 200 (catseye_hub.py:614-672).</li><li>`/v1/invites` returns no id.</li><li>Host `evil.example.com` gets 421 (catseye_hub.py:189-204, 1007). The TV setup server also returned 421 live.</li></ul>A boolean name oracle remains (L-1). |
| H1 every device reads and writes secrets; client picks its role | PARTIAL | <ul><li>Roles now come from the code's purpose (catseye_hub.py:62, 553-563).</li><li>The pool read and key writes are admin-only (:504-531). Probe: a TV gets 403 on `/v1/admin/keys`.</li><li>**Still open:** any TV can remove every login and add its own (:485-492, HubCore.kt:263-269). See N-M1.</li></ul> |
| H2 device id takeover | FIXED | `mint` never reuses a taken id (catseye_hub.py:345-354, HubCore.kt:324-330). Covered by a test. |
| H3 stored XSS on the setup page | FIXED | <ul><li>DOM built with textContent and addEventListener (setup.html:244-257).</li><li>Nonce CSP with no unsafe-inline (SetupServer.kt:76-77).</li><li>Headless-Chrome harness with 6 payloads in every field and every control fired: 0 payload hits.</li></ul> |
| H4 heartbeat exception crashes the app | FIXED | <ul><li>A `crashGuard` handler is on the scope (SyncManager.kt:73-74).</li><li>The loop catches per iteration (:139-146).</li><li>Heartbeat catches IOException (:635).</li></ul>HubMoved still ends renewal silently (N-M4). |
| H5 cursor not reset on hub change | FIXED | <ul><li>Cursors are kept per hub (Records.kt:114).</li><li>A changed hub_id triggers `markAllDirty(hub)` and a full sync (SyncClient.kt:89-94).</li></ul> |
| H6 code brute force across IPs | PARTIAL | <ul><li>Online: 8 digits, 5 a minute per IP, and a global budget of 20 an hour that closes pairing (catseye_hub.py:313-334). Covered by a test.</li><li>Offline brute force is open (N-H3).</li><li>The in-app hub reopens on its own (N-L5).</li></ul> |
| H7 CLI prints the provider password | FIXED | <ul><li>Only `host_of` is printed (catseye_cli.py:70-75, 237-247).</li><li>`testLogin` returns fixed strings (SyncManager.kt:538-552).</li><li>Covered by the CLI privacy test.</li></ul> |
| H8 unpaired TV accepts any advertiser and pushes logins | PARTIAL | <ul><li>Logins are now a separate choice (SyncManager.kt:364-374).</li><li>The prompt shows a fingerprint that is `sha256("catseye-hub:"+hub_id)`. That's a public value, so a rogue can clone it (Crypto.kt:121, catseye_hub.py:154-156).</li><li>The only real proof is the 8-digit code, which can be brute-forced offline (N-H3).</li></ul> |
| H9 negative Content-Length OOM, no socket timeout | PARTIAL | <ul><li>Probes: a negative length gets 400. 300 slow sockets: hello still answers in 0.00 s.</li><li>But a `\xb2` length kills the server (N-H1).</li><li>Pre-auth buffering and the queue are unbounded (N-H2).</li></ul> |
| M1 Host and Origin | FIXED | Host rule on the hub and every MiniHttp server (MiniHttp.kt:104; PhoneSignInServer uses `readHead` plus its own checks). JSON-only (415). |
| M2 TV thread caps and slow-loris | PARTIAL | <ul><li>Fixed: a pool of 4 with a 16-deep queue, a deadline from accept, and caps per route (MiniHttp.kt:48, 93-118).</li><li>Still open: the body `ByteArray(len)` is allocated before auth, up to 16 MB on the in-app hub's `/v1/admin/export` (SyncManager.kt:443, MiniHttp.kt:112). See N-M6.</li></ul> |
| M3 skew applied to others' records | FIXED | catseye_hub.py:214-220. Covered by a test. |
| M4 tombstones never collected | FIXED | Hub: :390-397. HubCore.kt:465-472. Records.kt:182-187. A device that never returns holds back GC (N-L8). |
| M5 full-store serialization on main | PARTIAL | <ul><li>Fixed on the TV: journal deltas off main (Records.kt:193-202, 248-272; SyncManager.kt:165-168).</li><li>Not fixed in the in-app hub (N-M5): every sync copies and scans the whole store (HubCore.kt:452-457), and every change serializes the whole state (:587, 555-561).</li></ul> |
| M6 syncNow not single-flight | FIXED | SyncManager.kt:207-215. |
| M7 report size | FIXED | 64 KB cap at the reader (catseye_hub.py:1014), summaries only (:721-737). |
| M8 unbounded unpaired_seen and attempts; control characters | FIXED | <ul><li>Probe: 3000 names from 3000 IPs left `unpaired_seen` at 20 and `attempts` at 1000.</li><li>`clean()` strips control characters.</li></ul> |
| M9 in-app hub binds every interface | FIXED | Binds the LAN address, same subnet only, Tailscale opt-in (SyncManager.kt:446-458). |
| M10 cleartext everywhere | FIXED | `network_security_config.xml` is https-only for TMDB, OpenSubtitles, ESPN, GitHub and YouTube domains. Cleartext stays allowed for providers and LAN, by design. |
| M11 images | PARTIAL | <ul><li>Fixed: the sizeOf allocation, a 10-minute failed TTL, sampling on the larger side, and the Dream decoding off main.</li><li>Disk trim runs only every 5 minutes (N-L6).</li><li>A `file://` URL reads any local file (N-M7, which was missed in 1.8).</li></ul> |
| M12 hub.db 0644; code in plain text | FIXED | <ul><li>umask 077, folder 700, files 600 (catseye_hub.py:1192-1206).</li><li>The code is encrypted with the hub key (:293-307).</li><li>v1 plaintext code is wiped (:260).</li></ul> |
| M13 trailer WebView | FIXED | <ul><li>youtubeId is validated (Artwork.kt:159-172, DetailArt.kt:214).</li><li>Callbacks hop to main (:228-234).</li><li>File and content access are off, and main-frame navigation is blocked (:249-256).</li></ul> |
| M14 live recovery loops forever | FIXED | `RecoveryBudget` (PlayerScreen.kt:124, 157, 197). VOD has recovery too (VodPlayerScreen.kt:349). |
| LOW: install.sh curl from main | FIXED | Pinned tag plus checksums (install.sh:3, 13-17). |
| LOW: mDNS lock, lan_ip interface, last_seen writes, full-table sync | FIXED | <ul><li>mDNS reads under the lock (:1122).</li><li>`lan_ip` skips Tailscale and docker.</li><li>`last_seen` written once a minute (:419).</li><li>Sync uses `WHERE seq > ?` (:696).</li></ul> |
| LOW: lease release owner check, purpose length | FIXED | catseye_hub.py:477-481, 759. |
| LOW: code in argv; `catseye invites` prints ids | PARTIAL | <ul><li>`pair` prompts for the code (catseye_cli.py:259).</li><li>`invite approve CODE` is still argv. It's a one-time TV code (N-L7).</li><li>Ids are no longer printed.</li></ul> |
| LOW: PBKDF2 clamp; ZoneId SHORT_IDS; ESPN key; dataExtractionRules; WifiLock | FIXED | Crypto.kt:79; Catchup.kt:19; Artwork.kt:199; manifest :42; HubService.kt:41. |
| LOW: updater signer history | FIXED (safe) | Compares the current signer from history (PlayerTools.kt:145-156). A rotated-key update is refused, which fails safe. |
| LOW: Media3 logging, profile PIN | not re-verified | Stated limit. |

### Codex second opinion 1.8 (and codex-findings.txt, the same 14)

| # | Status | Evidence |
|---|---|---|
| 1 HIGH rogue discovery steals token and logins | FIXED (paired) | As C1. Bearer tokens are gone: requests are HMAC-signed and answers signed back. |
| 2 HIGH invite authenticates a name | FIXED | As C2, by probe. |
| 3 HIGH stored XSS | FIXED | As H3, by harness. |
| 4 HIGH unauthenticated resource exhaustion | PARTIAL | <ul><li>Peer checked at accept, selector reads, deadlines: fixed.</li><li>Still open: the `\xb2` crash (N-H1), the pre-auth 16 MB buffering and unbounded queue (N-H2), and MiniHttp pre-allocating (N-M6).</li></ul> |
| 5 MED fake invite uploads credentials | PARTIAL | Upload is now a separate choice. The rogue-hub join is still reachable through N-H3. |
| 6 MED sync ack and concurrent edits | FIXED | `applySync` is atomic under the store lock and acknowledges corrected times (Records.kt:140-162). |
| 7 MED cursors after a move | FIXED | Cursor per hub (as H5). |
| 8 MED cancel during acquire leaks a lease | FIXED (code) | <ul><li>`acquire` releases on CancellationException (SyncManager.kt:594-602).</li><li>`withContext` re-throws cancellation after the blocking block finishes, so a lease taken late is released.</li><li>A residual re-lease race is listed under N-M4.</li></ul> |
| 9 MED heartbeat failure frees a playing login | PARTIAL | <ul><li>Fixed: IOException retried within the TTL, refusal re-leases, and `leaseLost` stops the players (PlayerScreen.kt:210, VodPlayerScreen.kt:368).</li><li>Still open: `HubMoved` and other exceptions end the job without `lost()` (N-M4).</li></ul> |
| 10 MED concurrent secrets updates | FIXED on the hub | <ul><li>Per-item add and remove (catseye_hub.py:675-687). Probe: 2 admins × 25 concurrent adds gave 50/50.</li><li>A small residual race in `setOpenSubtitles` (N-L4).</li></ul> |
| 11 MED plaintext pool in shared prefs | FIXED | <ul><li>`LocalVault` uses AES-GCM under a Keystore key (LocalVault.kt).</li><li>The pool and hub creds are migrated (SyncManager.kt:91-94, 152-163).</li><li>Backend-switch caveat: N-L3.</li></ul> |
| 12 MED invite polling grows memory | FIXED | As M8, by probe. |
| 13 MED artwork disk budget | PARTIAL | A 160/60 MB LRU budget (Images.kt:52-95). It's enforced only every 5 minutes (N-L6). In the TV soak the image cache stayed small (see the soak table). |
| 14 MED CLI export into a 0644 file | FIXED | Probe: a 0644 file ended up 0600. A symlink was refused (catseye_cli.py:78-101). |

### Functional QA 1.8

| Item | Status | Evidence (screens in `previews/recheck-1.8.1/`) |
|---|---|---|
| BLOCKER open invite, BLOCKER stored XSS | FIXED | Probes above. |
| CLI password; TV "Test failed: message" | FIXED | See H7. |
| export --with-logins file mode | FIXED | Probe. |
| Keyboard: Next from Username lands on Show | FIXED | 09-10: Next lands on Done, the password stays masked. |
| Hardware Enter types the focused key | PARTIAL | 04, 05, 07: Enter now advances, but it also typed the focused key into the field just left. Server became `demo-publicq` (N-L1). |
| Guide layout: Back cycles forever | FIXED, but it created a regression | 32: Back reaches "Leave Cats Eye?". There's now no way out of the guide (N-H4). |
| Cinema Rows panel loses focus | FIXED | Down past the last row keeps focus on "NATURE AND SCIENCE" (41). |
| a11y labels on theme cards | FIXED | Focus label is "Theme: Glass, selected. Soft and translucent". |
| Live recovery cap; VOD recovery | FIXED | See M14. |
| Trailer button hidden (queries) | FIXED (manifest) | YouTube packages and VIEW https/vnd.youtube are in `<queries>`. The trailer wasn't playable on the emulator. |
| Learned Home guards | FIXED (tests) | HomeLearningTest added. Not re-checked at runtime. |
| Rogue-hub invite prompt | PARTIAL | N-H3. |
| Classic and Guide have no Home rows | PARTIAL | Classic now shows Continue Watching (38). Guide shows the grid only. |
| NIT: View panel see-through | FIXED | 30. |
| NIT: Cinema shows only the initial | OPEN | 40. |
| NIT: a11y_check without --serial can hit a real device | FIXED | `--serial` is required, and the `emulator-` prefix is checked before any adb call (a11y_check.py:58-64). |
| Other 1.8 NITs (row-jump clipping, overscan, "Rows Rows", progress overlap, "141719 ms", TMDB credit) | not re-verified | No time left in this pass. |

## The threat-1.9 items (coordinator request)

Each was verified with `probes/threat_probe.py` against 60b8cd5.

1. **A recorded pairing exchange can be brute-forced offline. CONFIRMED, HIGH (as N-H3).**
   - The probe recorded `nonce`, `tag` and `secret_enc`, searched codes offline, recovered the code, and decrypted the device secret. The hub then accepted signed requests made with it.
   - Cost: 23.6 ms per guess on one Mac CPU core. That's 27 core-days for all 10^8 codes, about 2 days on a 12-core Mac.
   - On a GPU, it takes minutes. Estimate: PBKDF2-SHA256 at about 9×10^9 iterations a second on one high-end GPU, and only the first 32-byte block is needed to test a guess. The full space then takes about 19 minutes, and half of it about 10 minutes.
   - The same works on an invite exchange.
2. **Replay protection fails after 1,024 requests. CONFIRMED, MEDIUM.**
   - Probe: a signed request was accepted (200), the immediate replay was refused (401), and the same request was accepted again (200) after 1,025 later requests, inside the 10-minute window.
   - The nonce cache is also memory-only, so a hub restart empties it. N-H1 lets an attacker force that restart remotely.
   - The attack needs a captured request, which takes sniffing (a stated limit), so this isn't HIGH.
   - Location: catseye_hub.py:411-418, HubCore.kt:206-210.
3. **The request queue has no limit. CONFIRMED, HIGH (as N-H2).**
   - Probe: while the hub lock was held (standing in for slow PBKDF2 work on a Pi), 1500 complete requests went into the `ThreadPoolExecutor` queue. 1490 were queued, against MAX_OPEN=512, with 0 tracked connections.
   - Each queued item holds an fd and up to a 256 KB body (catseye_hub.py:920, 1022-1026).
4. **Secrets sent without payload encryption. CONFIRMED, MEDIUM.**
   - A TCP relay between the real CLI and the hub saw all of these in clear: the provider password (`logins add`), the OpenSubtitles key and password (`set_key`, `/v1/admin/keys`), and the invite code (`invite approve`).
   - With the code plus the recorded invite request and pickup, a sniffer derives the TV's permanent secret.
   - TVs' `shareLocalLogins` / `addLogin` send passwords the same way (SyncClient.kt:180).
   - Sniffing is a stated limit. But SECURITY.md says "logins inside it are encrypted for one device", and that's only true for hub-to-device answers (lease, keys, export), not for device-to-hub requests. Fix the code or the claim.
   - Location: catseye_cli.py:162-169, catseye_hub.py:485, 525, 539.

## New findings

### HIGH

**N-H1. One unauthenticated packet kills the Python hub.**
- Location: `hub/catseye_hub.py:1009-1012`.
- Cause: headers are decoded as ISO-8859-1. `Content-Length: \xb2` (²) passes `str.isdigit()`, but `int()` raises ValueError. `_read` runs on the selector thread with no try, so the exception leaves `serve_forever` and the process exits.
- Probe: the reply timed out, the serve thread was dead, and the next `/v1/hello` timed out. Codex found the same thing independently.
- Effect with `Restart=on-failure` and `RestartSec=5`: one packet every 5 s keeps the hub down. Leases drop, and it also empties the nonce cache (threat item 2).
- Fix: accept only `re.fullmatch(rb"[0-9]{1,10}")` on the raw bytes. Wrap header parsing per connection in try/except so a bad request returns 400 and drops only that connection. Add a test with `\xb2` and `١`.

**N-H2. Hub memory and work aren't bounded before authentication.**
- Location: `hub/catseye_hub.py:1014-1026, 920`.
- Cause:
  - `EXPORT_CAP` (16 MB) applies to the *request* body on `/v1/admin/export`, which is a GET with no body. It's chosen before auth.
  - Up to `MAX_OPEN=512` connections each buffer that much, through `st["buf"] += chunk`, which is quadratic copying.
  - Requests that finish reading leave `conns` and go into an unbounded `ThreadPoolExecutor` queue (threat item 3).
- Probe: 40 unauthenticated 16 MB uploads pushed the probe process (hub in-process) to **1277 MB RSS**.
- Effect: on a Pi 3, `MemoryMax=96M` gets the hub OOM-killed. Even 512 × the 256 KB body cap is 128 MB.
- The soak's abuse phase didn't catch it, because its 4 MB bodies go to `/v1/sync` and get 413.
- Fix:
  - Cap pre-auth request bodies at 256 KB everywhere. Only `/v1/reports` gets 64 KB, and no path needs 16 MB inbound.
  - Keep a global byte budget for buffered requests.
  - Use a bounded queue (for example 2×workers) and answer 503 when it's full.
  - Count queued sockets against MAX_OPEN, and accumulate with a bytearray.
  - Add soak abuse cases: 40 × 16 MB to `/v1/admin/export`, and a flood of complete requests while the lock is busy.

**N-H3. Pairing and invite codes can be brute-forced offline, and the fingerprint is cloneable, so unpaired TVs can still join a rogue hub.**
- Location: `sync/SyncClient.kt:110-153`, `sync/SyncManager.kt:305-336`, `hub/catseye_hub.py:154-156, 546-565, 614-672`, `sync/Crypto.kt:117-128`.
- Cause, the scenario, and the fix:

**Cause**
- The TV sends `tag = PBKDF2(code, rid)[:32]` to whatever address it found. The code is 8 digits, with 100k iterations.
- An attacker who holds the tag can test guesses offline. That attacker is either a rogue mDNS advertiser or a passive sniffer.
- The hub fingerprint is `sha256("catseye-hub:"+hub_id)`, and `hub_id` is public in `/v1/hello`. So the "check the fingerprint" step in the prompt and in `catseye invite` proves nothing.

**Scenario**
1. A rogue on the LAN answers `/v1/invites` with `invite:true`, the real hub's name and the cloned fingerprint.
2. The unpaired TV prompts. The viewer presses Join.
3. The TV posts its tag. The rogue keeps returning 202 while it brute-forces: about 10 minutes on one GPU, and the TV polls for 10 minutes (AppState.kt:955).
4. The rogue then answers pickup with a correctly sealed secret. The TV joins it and uploads its profiles, lists and history.
5. From then on the TV leases attacker-chosen "provider" logins, and the attacker controls its content.
6. If the viewer later taps "Share them", the attacker also gets the TV's own logins.

**Fix**
- Use a PAKE (SPAKE2 or CPace) bound to the role and transcript, or raise the code entropy for invites (at least 12 random base-32 characters).
- Make the fingerprint the hash of a hub public key (or of a per-hub secret that's proven in the exchange), not of `hub_id`.

**N-H4. The Guide layout has no way out.**
- Location: `ui/Browse.kt:627-633`, `ui/GuideScreen.kt:84-85, 227-240`.
- Cause: the Back fix sends Back on the guide to the exit prompt. Before, Back went to Live, which has the tab bar. Guide-as-Home draws no tab bar or side menu, Left is consumed by the grid, and Menu is handled only in the non-Guide branch.
- Effect: Movies, Shows, Search, Settings and the layout picker can't be reached. Reproduced: screens 32, 33, 34 and 37 (Categories offers categories only). Escaping needed `pm clear` or the phone setup page's custom JSON.
- Severity: HIGH as a functional regression, not a security issue.
- Fix: in the Guide layout, Back at "now" opens a small menu (Home tabs, Settings, Exit), or Left from the channel column opens the side menu. Add a UI test that every layout can reach Settings.

### MEDIUM

**N-M1. Any paired TV can delete or replace the household pool.**
- Location: `hub/catseye_hub.py:485-492`, `sync/HubCore.kt:263-269`.
- Probe: a device-role TV removed the planted login and added `http://attacker.example`.
- Effect: a compromised or stolen TV can steer every TV's leases to an attacker's "provider", which serves crafted category names, art URLs (see N-M7) and streams. That's against SECURITY.md ("rewriting the whole pool").
- Fix: make `logins/remove` admin-only. Allow TV `logins/add` only when the viewer chose "Share", and mark those logins as TV-added for admin review.

**N-M2. Replay after 1,024 requests, or after a restart.** This is threat item 2.
- Fix: keep nonces until `ts + SIG_WINDOW`. Above the cap, reject rather than evict. Persist a restart epoch, or reject timestamps older than the process start.

**N-M3. Secrets travel to the hub in plain HTTP bodies.** This is threat item 4.
- Fix: seal `password`, the keys and the approve `code` under `payload_key(device key, nonce)`, as the answers already are. Or change SECURITY.md's claim.

**N-M4. Lease renewal still dies silently on HubMoved or any non-IO exception.**
- Location: `sync/SyncManager.kt:628-647`.
- Cause: only IOException is caught, and HubRefused becomes `false`. `HubMoved` and runtime errors such as the `!!` at SyncClient.kt:200 end the job through `crashGuard` with no `lost()`.
- Effect: the stream keeps playing while the hub frees the login 45 s later.
- Also: a re-lease (:640) racing `release()` can create a lease nobody owns.
- Codex #11 is the same issue, verified by reading the code.
- Fix: `catch (e: Exception)`, then call `lost(handle)` and return. Check `isActive` after the re-lease and release if cancelled.

**N-M5. The in-app hub still scans and serializes the whole store.**
- Location: `sync/HubCore.kt:452-461, 587, 555-561`.
- Cause: every sync copies all records into a HashMap and filters every record. Any change (every 10 s resume point) re-serializes the whole state, devices and secrets.
- Rule 1 of CLAUDE.md is met on the TV side only.
- Fix: index records by seq (a TreeMap), merge in place, and persist a delta journal like the TV store.

**N-M6. MiniHttp pre-allocates the declared body before auth.**
- Location: `sync/MiniHttp.kt:112`, cap at `SyncManager.kt:443`.
- Effect: 4 workers × 16 MB for `/v1/admin/export`, plus the `String` copy and `toByteArray` in HubCore. That's about 128 MB of heap from 4 unauthenticated sockets on a 1 GB stick. The setup server allows 4 MB.
- Fix: no inbound export body (cap it at 256 KB), and read into a growing buffer.

**N-M7. Provider art URLs can be `file://` paths.**
- Location: `Images.kt:74`. This existed in 1.8 and was missed by both reviews.
- Cause: any `file://` URL from provider data (`stream_icon`, cover) or a hijacked pool's provider is read with `File.readBytes()` with no size cap.
- Effect: `file:///dev/zero` grows until OutOfMemory. It's caught as Throwable in this thread, but it starves the rest of the app. App-private files are also read and decoded (no exfiltration).
- Not tried on the emulator: static reading only.
- Fix: accept only http/https from remote data, and allow `file://` only for app-generated paths.

**N-M8. "Share them" can delete logins that weren't shared.**
- Location: `sync/SyncManager.kt:368-373`.
- Cause: if any upload succeeds, the whole local pool is cleared, including logins whose upload failed. Codex #12, confirmed by reading.
- Fix: remove only the ids the hub acknowledged.

**N-M9. You can't move off an in-app hub.**
- Location: `sync/HubCore.kt:153`, `sync/SyncManager.kt:487`, `SyncClient.kt:223`, `catseye_hub.py:882`.
- Cause: the TV only ever makes "device" codes, and every move client requires role "hub". So the docs' Shield-to-Pi migration fails with "not_a_move_code". Codex #14, confirmed by grep: no caller of `newCode("move")`.
- Fix: add "Move the hub away: show a move code" to the TV's settings and setup page.

### LOW

| ID | Item | Location |
|---|---|---|
| N-L1 | Hardware Enter: on a field change, the focused keyboard key is typed into the previous field (`demo-publicq`). | TvKeyboard.kt; screens 05 and 07 |
| N-L2 | Back on the Classic home does nothing (no exit prompt), because the exit prompt is tied to the tab bar. | Browse.kt:625; screen 39 |
| N-L3 | LocalVault backend switch strands values: a key from `vault.key` after a Keystore hiccup can't be read once the Keystore works again, and both use `kv1`. Codex #8. | LocalVault.kt:23-57 |
| N-L4 | `setOpenSubtitles` read-modify-write outside the HubCore lock. The local pool has the same pattern. Codex #10. | SyncManager.kt:525-556 |
| N-L5 | In-app hub: `currentCode()` (called by the Settings and setup polling) mints a new code and clears `pairingClosed` and the wrong-guess history, so the "hard total limit" isn't hard. Codex #7. | HubCore.kt:145-166 |
| N-L6 | The image disk budget is enforced at most every 5 minutes, so it can overshoot. Codex #13. | Images.kt:89-95 |
| N-L7 | The invite approve code goes in argv. `catseye invites` still gives a boolean name oracle (`/v1/invites?name=` returns `invite: true`), rate-limited to 12 a minute per IP. | catseye_cli.py:544-552; catseye_hub.py:603-612 |
| N-L8 | "Stop syncing" leaves the device row and key live on the hub. The probe saw two `sdk_google_atv64_arm64` devices. A device that never syncs again also holds tombstone GC back forever. | SyncManager.kt:480-485; catseye_hub.py:390-397 |
| N-L9 | The journal writes a cursor line, with fsync, on every sync even when nothing changed. That's 1,440 fsyncs a day while idle-active, against rule 6. Also, `drain()` and `toJson()` clear pending state before the write succeeds (Codex #9). | Records.kt:158-160, 193-202, 259-272 |
| N-L10 | MiniHttp writes have no deadline (Codex #5). Only large responses are at risk, and those mostly need auth. | MiniHttp.kt:124-131 |
| N-L12 | `catseye now-playing` and `devices` go stale after a zap. Status is reported only when `screen` changes, not when the channel changes. Reproduced: the TV was on "3 of 6, Fairway Golf" while the hub said "Summit Sports 1". | AppState.kt:986-991, PlayerScreen.kt:330 |
| N-L11 | NITs: "1 shows" (19); the search keyboard says "no matches" while 1 show matches (18); layout names cut off in the View panel (31); a stray dark circle after a toast (27); Resume S4:E3 opened S4:E4 at 0:05 (13), probably the 3-minute demo clip being shorter than the resume point; Down in the VOD player didn't open the Episodes tray (15); the HubService docstring says "16 workers" while the code uses 10 (catseye_hub.py:904-908). | screens as noted |

### The three things the builder did differently on purpose

- **Pairing codes encrypted with the hub key, not hashed: sound.** The hub must compute PBKDF2(code, nonce) for every attempt, so it needs the plaintext. A hash of an 8-digit code would be trivially reversible anyway. The key file is separate (0600) and the DB is 0600 in a 0700 folder. The weakness is offline guessing of the *exchange* (N-H3), not storage.
- **10 workers instead of 16: sound on its own.** `Hub.handle` holds one global lock, so more workers buy nothing. What's wrong is the unbounded queue in front of them (N-H2). The class docstring still says 16.
- **TVs can't set household API keys: sound.** `/v1/admin/keys` is admin-only, and that's verified (403 for a TV). TVs still *read* the OpenSubtitles username and password through `/v1/keys`, which the TV needs. But TVs *can* rewrite the login pool, which is the bigger gap (N-M1).

### Downgrade path

No downgrade was found:
- Paired TVs drop v1 bearer tokens on upgrade (`hub_token` is removed and `repair_needed` is set; SyncManager.kt:153-158).
- An unsigned 200 from a v1 hub or a rogue gives `HubUntrusted`, and nothing is sent onward.
- The only unsigned input taken is the `bad_time` clock hint, once per request (SyncClient.kt:50-53). A MITM could shift signing timestamps, but that only causes refusals.
- A v1 hub's invites list reads as `invite: false`.

The unpaired path is still open through N-H3.

## TV soak

Tool fix, committed locally as `tools/soak_tv.py`. `--hub-admin` now:
- puts a `demo-public` login in the test hub (so playback really leases from the hub);
- waits out the 45 s lease TTL after force-stopping the app between phases;
- keeps exactly one demo-server login in the pool (leases take the first free login);
- starts live by checked focus on a category row;
- reads the TV overlay's "N of M" after every zap, and fails if the channel never changes.

Command:
`tools/soak_tv.py --serial emulator-5580 --minutes 20 --hub-db … --hub-key … --hub-port 8798 --hub-admin admin.json --plant PlantedPw7 --plant PlantedHubPw5`

Before the run, the emulator was paired with a local test hub (127.0.0.1:8798, seen by the emulator as 10.0.2.2) through a wrong invite code and then the right one. During VOD, the hub showed `stream: sdk_google_atv64_arm64 is using Demo (vod)`.

### Run 1 (tool as first patched): FAIL, from tool problems, not the app

- Zapping started on the Rows panel or the one-card Recently Watched row (screen `soak-2-live.png`).
- My `catseye logins add --server demo-public` had been stored as `http://demo-public`. That isn't the demo server, so leased playback showed "Reconnecting…".
- The hub's now-playing never changes on a zap anyway (N-L12).
- No crash. Heap growth during VOD was +0.3 MB.

### Run 2 (committed tool, df67c77): PASS

| Metric | Value |
|---|---|
| Duration | 20 min: VOD 10, zap 6, Dream 4 |
| Hub killed and restarted during VOD | 4 times (147, 290, 401 and 513 s) |
| Crash or restart within a phase | none |
| Java heap growth during VOD | −4.0 MB |
| Java heap range after warm-up | 14.2 to 24.4 MB |
| Threads, first to last | 43 to 30, not climbing |
| PSS max | 115.0 MB |
| Image cache max | 0.0 MB (demo art is bundled, so the image budget wasn't exercised) |
| Zapping | 8 zaps, 5 distinct channels (2, 3, 4, 3, 4, 5, 6, 5 of 6), on a leased demo login (`stream … using Demo (live)`) |
| Leases at phase end | VOD 0, zap 1 |
| Screen saver | running |
| Planted strings in logcat | 0 of 3 |
| gfxinfo jank | 29.2% of 72 frames (emulator; reported, not judged) |

The VOD lease count was 0 at the end of the VOD phase, after the fourth hub restart, while video was still on screen. That's either the 3-minute demo clip ending, or the renewal gap in N-M4. It wasn't isolated.

## Functional QA (emulator)

Screenshots are in `previews/recheck-1.8.1/` (git-ignored).

| Area | Result |
|---|---|
| Sign-in (demo-public) | PASS (01-11). Hardware-Enter defect N-L1. |
| Keyboard | PASS for D-pad Next/Done and masking (09-10). Hardware Enter: N-L1. |
| Code pairing, through the TV's setup page from the host | PASS. <ul><li>Wrong setup code gives 401, the right one 303.</li><li>Wrong hub code: "That code didn't match".</li><li>Right code: "Paired… Synced 0 s ago with Recheck Test Hub", fingerprint A056 C164.</li><li>The setup server answers Host `evil.example.com` with 421.</li></ul> |
| Invite and approve | PASS. <ul><li>The prompt shows the hub name and fingerprint (44).</li><li>The code is on screen (45).</li><li>`invite approve 11112222` gives wrong_code, then the right code: "Approved… joins within a few seconds", and the TV joined (46).</li><li>The dialog's text didn't appear in a uiautomator dump taken right after (worth an a11y look).</li></ul> |
| Layouts | <ul><li>Glass: exit prompt works (29).</li><li>Guide-as-Home: Back reaches the exit prompt (32), but the viewer is trapped (N-H4).</li><li>Classic: dashboard plus Continue Watching (38). Back does nothing (N-L2).</li><li>Cinema: Rows-panel focus holds (41). Profile shows the initial only (40).</li></ul> |
| Settings | Theme cards are labeled. Layout pills, Home rows, Updates, Subtitles, Guide and About all render. `Open setup page on a laptop` works (43). |
| Player controls | VOD controls and the next and previous episode buttons (14). Live playback and channel up from the guide (35-36). |
| Search | PASS (19). Hint NIT N-L11. |
| Favorites by type | PASS: <ul><li>show to My Shows (22, toggles to "Remove");</li><li>channel to Favorite Channels with a star (25);</li><li>movie to My Movies (27).</li></ul> |
| Profile switching | Only reached the profile entry points ("Switch profile" in Settings, and the profile chip). No second profile was created. NOT FULLY TESTED. |
