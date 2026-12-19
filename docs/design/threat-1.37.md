# 1.37 Look around first: threat note

Preview ships made-up data in the public release APK and must touch no network and keep nothing. Design: ideas desk
`first-run-design-2026-12-13.md` A4. Second opinion (Antigravity, 2026-12-13, items 5, 9 and 10) folded in below.

## What could go wrong, and what stops it

| Risk | Control | Proof |
|---|---|---|
| Real catalog data or debug code in the release APK | Only `preview/`, `assets/preview/` and two clips moved to `main`; `demo`, `stress`, `demo-large`, the public-domain film, the TMDB check title (`pub-tz`), the nosubs clip and the lease pass stay in `src/debug`. R8 is off, so nothing is dropped by rules: the check reads the APK itself. | `tools/preview_assets.py --apk` in release.sh: allowlist with hashes over every `assets/` and raw file (raw matched by hash, release shortens resource paths), dex and `resources.arsc` grep for debug-only names. It fails on the debug APK with 24 hits. |
| Image or clip metadata (paths, user names) | Art drawn by `make_demo_art.py` (Pillow writes no EXIF) | preview_assets.py: no EXIF, XMP, IPTC, comments or PNG text chunks; clip tags only encoder, language, title, duration, plus ffmpeg's default TS service names |
| Household names in the made-up catalog | Invented names; real players swapped for invented ones | release.sh's privacy guard over the preview sources and the APK; `PreviewNamesTest` (real people, titles, networks) |
| Preview reached by typing a server | `Preview.SERVER` only counts while `Preview.active`, which only the button's one-time marker sets in a new process | `PreviewStoreTest.onlyTheButtonsMarkerStartsAPreview`; the release stub honours nothing else |
| Network from preview, including mDNS through the system's mdnsd | `NetGate.check` inside every transport (Xtream, ESPN, hub HTTP and server, NSD discover and register, setup mDNS name, phone sign-in, images, TMDB, IMDb, Top 10, Where to watch, subtitles, extra guide, updates, the player's http sources), before any DNS. Callers short-circuit too: update check, Coming Up, episode watcher, invites, report server. The preview process also refuses every Java socket. | `PreviewNetTest` (every transport refused, sockets locked, a walk touches no socket); `soak_tv.py --preview --pcap` on the emulator's full capture: no bytes on the app's UID or mdnsd's (UID 1020), no UDP 5353 packet, no DNS lookup of an app host |
| Preview data reaching the real store or the system | Preview runs in its own process on a `PreviewContext` (files, cache, no-backup, settings under preview names); the activity is wrapped too. Play Next (`WatchNext.sync`), reminder alarms and notifications refuse in preview, so the system's shared rows and alarms are never written or cleared. Every ordinary start wipes the preview folders and settings. | `PreviewStoreTest`: a session that plays, favorites and resumes changes no file outside the preview folders, saves no real Prefs or catalog, makes no Play Next insert or delete; the next start leaves nothing |
| A keystore key outliving preview | Second opinion #1: "This TV is the hub" made the vault create its AndroidKeyStore alias in preview. The vault now keeps a memory-only key while previewing, and the hub can't be started there at all | `PreviewSystemStateTest.theVaultKeepsItsKeyInMemoryInPreview`, `becomingTheHubIsRefusedInPreview` |
| The hub (a sticky foreground service, notification, wake and Wi-Fi locks) outliving preview | Second opinion #1: no hub button or setup page in preview; `becomeHub`, `startSelfHub`, `leaveHub`, `moveHubHere` refuse; `HubService` stops itself with `START_NOT_STICKY` before any notification or lock if it lands in a preview process | `PreviewSystemStateTest`, `PreviewHubSettingsTest` |
| A system prompt outliving preview | Second opinion #2: setting a reminder asks for no notification permission in preview | `PreviewSystemStateTest.aReminderInPreviewAsksNoPermissionAndSetsNoAlarm` |
| A reminder alarm crashing a preview (review M1) | The Application's base context stays the system's ContextImpl (handleReceiver casts it); `CatsEyeApp` sends its files, cache and settings to the preview folders method by method | `PreviewSystemStateTest.theAppKeepsTheSystemsBaseContextInPreview` |
| An old real notification tapped during preview (review L1) | `ReminderActivity` reads no key and tunes nothing while previewing | `PreviewSystemStateTest.anOldRealNotificationTappedInPreviewTunesNothing` |
| Entering preview on the hub TV (review L2) | Look around first isn't offered on a TV that is the built-in hub (the restart would take the household's hub offline); `HubService` stops itself in a preview process | `PreviewSystemStateTest` |
| The next such call | `PreviewGateGuardTest` lists every startService, startForegroundService, bindService, requestPermissions, alarm, notification-channel, notify, startForeground and WebView load in `app/src/main` and fails on one whose function doesn't check preview first (an exemption needs a reason in the test) | the test itself, with a planted ungated call it must catch |

## Accepted limits
- League pages and Coming Up show nothing in preview (they need live ESPN data); the made-up games appear in Sports Now,
  Your Teams and the Game Companion.
- The screen saver after preview runs in the real (non-preview) process with the real art cache.
- Reminders set in preview live in the preview store only and fire only while the app is open (no system alarm).
