# Cats Eye 1.8: Claude security and correctness review (static, plus live attacks on a temp hub, 2026-11-29)

The reviewer's attack scripts: /private/tmp/claude-501/-Users-anthonyproctor-Code-agentic-workspace-main/9eb45887-a875-40dd-86f0-40c41548c31d/scratchpad/live/attack.py and dos.py

## CRITICAL
- **C1. Devices never authenticate the hub.** SyncManager.kt:515-521 (repointFromDiscovery), :150-152 (follows HubMoved to any URL, public ones included), :496-505 (any mDNS advertiser is accepted). hub_id is public through /v1/hello (catseye_hub.py:259-262) and /v1/invites.
  - Scenario: a rogue host advertises with replaces=<hub_id>. TVs repoint and send their bearer tokens, and the rogue replays them at /v1/secrets.
  - Fix:
    - Issue a per-device hub secret at pairing. The hub proves itself with HMAC(secret, nonce) before the device sends anything.
    - Better: sign requests with HMAC(token, method|path|ts|sha256(body)) instead of sending bearer tokens.
    - Repoint, or follow "moved", only to a hub that passes the proof or holds a move statement signed by the old hub.
    - Reject a non-private moved_to.
- **C2. An invite can be claimed with no code.** catseye_hub.py:272-277, 403-440. GET /v1/invites?name= with no auth returns ids; POST accept with only the id returns a token; the token reads /v1/secrets. Names are guessable. The `catseye invites` output encourages inviting an attacker's chosen name. No Host checks, so DNS rebinding works.
  - Fix:
    - The claim needs TV-side confirmation: the TV shows a 6-digit code, and the admin runs `catseye invite approve <code>`.
    - GET /v1/invites never returns ids.
    - Add a Host allowlist on all servers.

## HIGH
- **H1.** Every paired device can GET and PUT /v1/secrets, and the client picks its own role (catseye_hub.py:287-291, :348; HubCore.kt:112-113, :139). A role=hub device can set /v1/admin/moved and every TV gets 409 moved_to the attacker. Fix: roles come only from hub-side actions; TVs receive only their leased login (from /v1/lease); PUT secrets becomes admin-only.
- **H2. Device id takeover.** Pair and accept overwrite an existing row (catseye_hub.py:350-357, 425-433; HubCore.kt:140-142), and ids are listed by /v1/devices (:316). Fix: mint a new id on a clash unless the old token is proven.
- **H3. Stored XSS in setup.html:245, 246, 248, 262, 275.** esc() output sits inside JS strings in onclick attributes, so the browser decodes the entities first. CSP allows unsafe-inline. The sources are hub login ids, profile ids, unfiltered team keys (SetupServer.kt:28-29) and provider category names (cleartext, so open to MITM).
  - Fix: build the DOM with textContent, data-* and addEventListener; add a nonce CSP; validate ids as [a-z0-9]{1,32} TV-side.
- **H4. A heartbeat failure crashes the app.** SyncManager.kt:430 calls SyncClient.kt:107, which only catches HubRefused. IOException or HubMoved escapes a scope with no CoroutineExceptionHandler (SyncManager.kt:65). Fix: catch Exception per iteration and retry within the TTL; add a handler on every long-lived scope.
- **H5. The cursor isn't reset when the hub changes** (SyncManager.kt:150-152, 515-521; Records.kt:132-136), so records are permanently missed. Fix: return hub_id in every sync response, keep the cursor per hub_id, and on a change reset to 0 and markAllDirty.
- **H6. Hub code brute force across many IPs** (catseye_hub.py:332-347; HubCore.kt:125-138). Rotating the code resets the count. Fix: a total wrong-guess budget like SetupAuth.kt:47 (for example 20 an hour, then closed until `code` runs on the hub), and 8 digits.
- **H7. The CLI prints the provider password.** catseye_cli.py:63-64 uses url.split("/v1")[0] and prints the whole player_api URL with its password. Fix: print only urlsplit(url).hostname; add a test that the password never appears in output.
- **H8. An unpaired TV accepts an invite from any advertiser and pushes its logins** (SyncManager.kt:201-229, 254). The prompt shows a rogue-chosen name. Fix: hub authentication as in C1, plus a fingerprint and confirmation code.
- **H9. Hub OOM through a negative Content-Length** (catseye_hub.py:574-577: rfile.read(-1)). Live: RSS went from 34 MB to 531 MB. No socket timeout: 300 half requests made 302 threads. Fix: return 400 on a negative or non-integer length; Handler.timeout=10; BoundedSemaphore(16); a 256 KB body cap, larger for import only.

## MEDIUM
- **M1. No Host or Origin checks** (hub Handler, MiniHttp.kt:50-77, PhoneSignInServer.kt:64). Allow the bound IP literal, catseye*.local and <hostname>.local; answer others with 421. Require application/json.
- **M2. TV servers have uncapped threads**, and the per-byte soTimeout allows slowloris (MiniHttp.kt:35-39, PhoneSignInServer.kt:49-53). The setup server allows 8 MB bodies (SetupServer.kt:57). Fix: a pool of 4, a 10 s header deadline, a 256 KB body cap.
- **M3. Skew correction applies to records the device didn't write** (catseye_hub.py:129-132, 364; Records.kt:31-35). Correct only where o == device_id.
- **M4. Tombstones and history are never removed.** Records and RecordStore grow without limit; hist/ only has a read filter (HomeLearning.kt:153-162). Fix: GC tombstones once every cursor has passed them, and delete old hist.
- **M5. The whole store is serialized on every write, on the main thread** (Records.kt:155). VOD saves every 10 s (VodPlayerScreen.kt:384-388), which triggers a full sync 2 s later (SyncManager.kt:123-127) and a full state write on the hub TV (HubCore.kt:158). Other TVs rebuild the library on main (AppState.kt:472). pushed() calls changed() even with no change. Fix: serialize on IO in the debounce, and save deltas.
- **M6. syncNow is not single-flight** (SyncManager.kt:109, 125-126, 139), so coroutines pile up. Fix: Mutex.tryLock or a conflated trigger.
- **M7. Reports up to 4 MB, 50 kept; the admin list loads 20** (catseye_hub.py:442-461); HubCore.kt:117 holds them in RAM. Cap at 64 KB and list summaries.
- **M8. unpaired_seen (catseye_hub.py:406-407) and attempts (:334-339) are unbounded.** Device names reach the CLI raw, so escape codes get through. Fix: an LRU cap of 20, and strip control characters on input and output.
- **M9. The in-app hub binds every interface** (SyncManager.kt:307, 322), and HubNet trusts all of 10/8 and 100.64/10 (VPN and CGNAT). Fix: bind the LAN address, accept only that subnet, and make Tailscale an opt-in.
- **M10. Cleartext is allowed globally** (AndroidManifest.xml:32), and the OpenSubtitles base_url accepts http (OpenSubtitles.kt:136). Fix: a network security config with cleartext off for the TMDB, OpenSubtitles, ESPN and GitHub domains.
- **M11. Images:**
  - the disk cache is never trimmed (Images.kt:66-70);
  - sizeOf is wrong for ARGB_8888 (:41-44, 114);
  - the failed set is permanent (:45, 59);
  - sampling uses width only (:111);
  - the Dream decodes the whole cache at full size on main (CatsEyeDream.kt:52-63).
- **M12. hub.db is 0644 in a 0755 directory** and holds the pairing code and invite ids in plaintext (catseye_hub.py:193); the code is printed to journald (:764-767). Fix: chmod 700, umask 077, store a hash of the code.
- **M13. Trailer WebView.** Trailers.pick returns the raw key (Artwork.kt:159-172), which is pasted into JS (DetailArt.kt:221). Return youtubeId(key). Bridge callbacks change Compose state off main (DetailArt.kt:226-231). Set allowFileAccess=false and block navigation in a WebViewClient.
- **M14. Live recovery loops forever:** recoverTries resets on every READY (PlayerScreen.kt:171-173). Reset only after 60 s healthy.

## LOW
- install.sh: curl|sudo bash from main with no tag or checksum.
- mDNS label limit, lan_ip may pick a tailscale or docker interface, and the mDNS thread reads the DB without the lock (catseye_hub.py:652-662).
- last_seen is written on every request (:245-246), wearing the SD card. sync scans the whole table (:368-369); use WHERE seq > ?.
- Lease release has no owner check (:296-298; HubCore.kt:116), and purpose has no length cap.
- The pairing code goes in argv. `catseye invites` prints the bearer invite ids.
- Clamp PBKDF2 iterations to 100k-1M (Crypto.kt:81).
- The profile PIN is SHA-256(id:pin) and syncs everywhere (Library.kt:120-122). It's a kids lock only.
- ZoneId.of without SHORT_IDS (Catchup.kt:18-19).
- The ESPN cache path comes from a synced team key (Artwork.kt:199); validate it against Teams.ALL.
- No dataExtractionRules for Android 12+ device transfer.
- Updates: apkContentsSigners breaks with v3 rotation (use signing history); compare versionCode first; delete the APK after install; cap the download size.
- HubService has no WifiLock (HubService.kt:33-35).
- The SEARCH intent is harmless. The Dream is protected by BIND_DREAM_SERVICE. HubService and UpdateReceiver aren't exported.
- Set Media3 logging once at app start.

## Holds
- Phone sign-in: LAN-only bind, 128-bit token, close after 10 wrong, 4 KB bodies, strict CSP, escaped output.
- The setup code and cookie.
- IPv4-mapped address handling.
- X-Forwarded-For is ignored.
- Tokens are 256-bit, stored as SHA-256, compared with compare_digest.
- The hsc1 cipher is sound; the key file is created 0600 with O_EXCL.
- No path traversal, no SQL injection.
- Updates: https, package and signer checked, APK in private cache, downgrades blocked.
- Logging is redacted.
- allowBackup=false; the hub key is in noBackupFilesDir.
- CLI passwords come from stdin or getpass, and files are 0600.
- Stated limit: hub traffic is plain HTTP on the LAN.

## Proposed SECURITY.md "What counts as a hole"
These are holes:
- **Setup and phone sign-in:**
  - access without the link or code, or from a web page on the same LAN;
  - a code that works twice or after it expires;
  - script running from a name, id or category;
  - answering a Host the TV didn't issue.
- **Pairing:**
  - joining any other way, or claiming an invite without the TV's code;
  - taking another device's id or token;
  - a device choosing its own role;
  - code guessing with no hard total limit.
- **Hub identity:** a TV sending its token, lists or logins to any hub other than the one it paired with and that proved itself; following an mDNS name, "moved" or "replaces" to another machine.
- **Logins:**
  - a non-admin device reading or rewriting the whole pool;
  - a login, stream URL or key in a log, report, crash message, CLI output or exception.
- **Hub uptime:** running it out of memory or threads, or blocking it.
- **Updates:** a different key, an older version, another package, or a non-https download.
- **Egress:** any host beyond provider, TMDB, OpenSubtitles, ESPN, GitHub and the YouTube embed, or any of those over http.

Not holes: sniffing plain-HTTP hub traffic with the Wi-Fi password (a stated limit), provider http streams, and the kids-lock PIN.

## Periodic-work rules
1. Nothing periodic scans or serializes the whole store. Work only on dirty keys or seq > cursor; on the hub, use the index.
2. Every job runs single-flight. A trigger during a run marks "again".
3. No exception escapes a long-lived scope. Use handlers, and catch per iteration.
4. Tie loops to the lifecycle: repeatOnLifecycle(STARTED). Idle sync slows to 15 minutes, and stops in NONE mode.
5. Back off exponentially when the far side is down, up to 10 minutes.
6. No flash writes on a timer unless the value changed.
7. Every cache has byte and count bounds with eviction, and a test proves it.
8. Every server has a thread cap, a per-request deadline, a body cap and a Host check, each with a test.
9. Tests use a temp HOME and CATSEYE_ADMIN. A privacy-guard test plants secrets and greps reports, CLI output and logcat for them.

## Soak plan
- **Hub soak:** hub/soak.py, temp dir. 10 minutes in CI, 2 hours on a Pi 3 before a release.
  - Load: 4 TVs syncing every 60 s; 1 playing (resume every 10 s, heartbeat every 15 s); status every 2 minutes; `catseye status` every minute; a report every 30 minutes.
  - Fail if:
    - RSS grows more than 5 MB after warm-up;
    - threads exceed 12;
    - p99 sync on a Pi 3 exceeds 200 ms;
    - the DB plus WAL grows with updates only;
    - any 5xx.
  - Abuse phase: 300 idle sockets, a negative Content-Length, 20 concurrent 4 MB bodies. The hub must stay under 96 MB and /v1/hello must answer within 1 s.
- **TV soak:** emulator.
  - Load: 2 hours of VOD with the hub killed every 10 minutes; 1 hour of zapping every 30 s; 30 minutes of Dream.
  - Fail if:
    - the app crashes;
    - the heap grows more than 10 MB after warm-up;
    - the thread count climbs;
    - gfxinfo shows jank spikes;
    - image loads stall;
    - cache/img is unbounded;
    - the fingerprints differ after a hub move.
