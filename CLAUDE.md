# Cats Eye: guide for Claude (and anyone changing the app)

Cats Eye is an Android TV player for Xtream Codes IPTV services. It runs on NVIDIA Shield, Fire TV and Google TV devices. It ships with no channels or content; each person signs in with their own service.

If you are helping someone change this app, read this file first, then `docs/design/spec.md`.

## Stack
- Kotlin, Jetpack Compose for TV (`androidx.tv:tv-material`), AndroidX Media3 (ExoPlayer) for playback.
- minSdk 26, compileSdk and targetSdk 37. Gradle wrapper (`./gradlew`). Build with the JDK bundled in Android Studio.
- No third-party SDKs beyond AndroidX, Media3 and the Kotlin standard library. One exception: the `ffmpeg-decoder/` module is Media3's FFmpeg audio extension built from source with only the ac3, eac3, dca (DTS) and truehd decoders (FFmpeg 6.0.2, LGPL 2.1+, notices in `licenses/`), so DTS plays when the TV can't pass it through; rebuild with `scripts/build_ffmpeg_decoder.sh` (approved by the owner on 2026-12-11). No analytics, no ads. The only real permissions are INTERNET, POST_NOTIFICATIONS (programme reminders; approved by the owner on 2026-11-29) and ACCESS_WIFI_STATE (the Playback doctor reads the Wi-Fi band and signal; approved by the owner on 2026-11-30). Keep it that way unless the person asks otherwise and understands why.

## Build, test, run
- Unit tests: `./gradlew testDebugUnitTest`. They must pass before any change is called done.
- Debug build: `./gradlew assembleDebug` (includes demo mode).
- Release build: `./gradlew assembleRelease` (no demo code, only the made-up preview behind Look around first; signed with the key described in "Your own copy" below).
- Emulator: create an Android TV AVD (1080p, D-pad), install the debug APK, sign in with the server `demo-public` to get made-up channels, movies and shows with no network.
- If a build fails with "defined multiple times", run `./gradlew clean` (cloud folder sync can duplicate build files).

## Where things live (`app/src/main/java/me/proctor/shieldplayer/`)
- `MainActivity.kt`, `AppState.kt`: app start, navigation and shared state.
- `Xtream.kt`, `XtreamClient.kt`, `Vod.kt`, `Library.kt`, `CatalogCache.kt`: the Xtream API, the catalog model and the on-device cache.
- `Epg.kt`, `guide/`: the TV guide (XMLTV parsing, grid math). `Catchup.kt`: catch-up URLs.
- `subs/`: subtitles (OpenSubtitles search and download, SRT parsing, styling and sync settings).
- `PhoneLink.kt`, `PhoneSignInServer.kt`, `QrCode.kt`: sign in from another device on the home network.
- `ui/`: every screen. `Browse.kt` (home and rows), `PlayerScreen.kt` and `VodPlayerScreen.kt` (live and movie players), `GuideScreen.kt`, `DetailScreens.kt`, `SearchScreen.kt`, `SettingsScreen.kt`, `LoginScreen.kt`, `TvKeyboard.kt` (built-in keyboard), `Theme.kt` (colors, type, spacing for each theme), `Components.kt` (shared cards and buttons).
- `app/src/debug/`: demo mode (`demo`, `stress`, `demo-large`) and its test titles. Never put demo code in `main`. One exception, for 1.37 "Look around first" (the made-up catalog in release builds; owner-approved 2026-12-13, widened 2026-12-18, their words: "you can do it"): these may live in `main`: `app/src/main/.../preview/`, `assets/preview/`, `res/raw/demo_ts.ts` and `res/raw/demo_vod.mkv` (the two made-up clips), `ui/PreviewUi.kt`, and small preview gates in other `main` files that only check whether preview is on and then skip or block (network, hub, alarms, permissions, services, watch history). Nothing else from demo mode goes in `main`. `scripts/release.sh` checks the preview files with `tools/preview_assets.py`.
- `docs/design/spec.md`: the design rules and the full remote key map. Update it when you change controls.

## Rules that keep the app safe and usable
- Never hardcode a server, username, password or API key. Logins are typed in by the user and stored in app-private storage only.
- Never log logins, tokens or stream URLs (they contain the username and password). Redact anything after the host in any log line.
- Never commit real provider data, channel lists, screenshots of a real service, signing keys or `keystore.properties`.
- Everything must work with a TV remote: D-pad, OK, Back. Focus must always be visible and never lost. Text should read from 10 feet away (20sp minimum for body text).
- Test on slower devices in mind (Fire TV sticks): keep scrolling smooth and images lazy-loaded.
- The phone or laptop sign-in server listens on the home network only, uses a one-time token and stops when done. Don't widen it.

## Your own copy
To build a version that is yours:
1. Change `applicationId` in `app/build.gradle.kts` (for example `com.yourname.catseye`) so your build installs beside the official one instead of replacing it.
2. Make your own signing key (the README shows the `keytool` command) and keep it outside the repo. Every update must be signed with the same key, so back it up.
3. Change the app name in `app/src/main/res/values/strings.xml` if you like.
4. Build the release APK and install it with `adb install -r`, or host it on your own GitHub release and Downloader page.

## Asking Claude for changes
Good requests name the screen and the behavior, for example:
- "On the home screen, show my Avalanche and Nuggets channels first and hide the News row."
- "Add a Kids profile that only shows the KIDS categories."
- "Make the guide default to 2 hours wide instead of 3."
Claude should read the relevant files above, make the change, keep the rules in this file, run the tests, and build.


## How Claude operates a household: use catseye_cli, never drive the TV screen

- To read or change a household (logins, profiles, teams, lineup, Home pins, keys, settings, invites), use
  `hub/catseye_cli.py` against the household hub (or `--tv ADDRESS --code 12345678` for a TV with no hub).
- To see what a TV is doing, use `catseye devices` / `catseye now-playing`. Never take screenshots of a household
  TV, never send it adb key presses, and never open apps on it; someone may be watching.
- To connect a new TV, `catseye invite --device-name NAME`; the TV asks once on its next open and shows a code
  that the person at the TV reads out for `catseye invite approve <code>`. Never approve a code you didn't get
  from the person in front of that TV.
- Passwords go to `catseye logins add` on stdin, never as arguments. Never print keys, tokens or passwords.
- Emulator-only QA (previews, screenshots) is fine; that is not a household TV.
- Exception (owner-approved 2026-11-29, their words: "I approve the exception"): a TV listed in the owner's private
  file `~/.config/cats-eye/test-devices.txt` (one adb serial per line, kept outside the repo) is a TEST DEVICE.
  Claude may send it remote key presses, take screenshots, open apps on it, and test with the household's real
  logins there. Every adb command names its serial with `-s`. Any TV not in that file, including the living room
  TV, stays under the rules above: never driven.

## Periodic work (rules from the 1.8 review; each has a test or a soak check)

1. Nothing periodic scans or serializes the whole store. Work only on dirty keys or `seq > cursor`; saves are
   journal deltas, written off the main thread.
2. Every job runs single-flight. A trigger during a run marks "again" instead of starting a second copy.
3. No exception escapes a long-lived scope: every one has a `CoroutineExceptionHandler`, and loops catch per
   iteration.
4. Sync slows to 15 minutes when the app is idle and stops in NONE mode.
5. Back off exponentially when the far side is down, up to 10 minutes.
6. No flash writes on a timer unless the value changed.
7. Every cache has byte and count bounds with eviction, and a test proves it.
8. Every server has a thread cap, a per-request deadline, a body cap and a Host check, each with a test.
9. Tests use a temp HOME and `CATSEYE_ADMIN`. A privacy guard plants a login and greps reports, CLI output and
   logcat for it (`hub/test_catseye_cli.py`, `PrivacyGuardTest.kt`, `tools/soak_tv.py`).

## Checks before a release

- `node tools/test_setup_page.mjs` (the setup page's own script, its buttons pressed).
- `cd hub && python3 -m unittest test_catseye_hub test_catseye_cli` and `python3 soak.py --minutes 10`.
- `tools/soak_tv.py --serial emulator-NNNN --minutes 20` (emulators only; it refuses anything else).
- `tools/a11y_check.py --serial emulator-NNNN` on each main screen.
- `scripts/release.sh` builds, tests, checks the signer and refuses private strings or secrets. Publishing is a
  separate, human step.
- The scan step (`scripts/release.sh` runs `scripts/scan.py --apk <apk>`): semgrep (p/kotlin, p/python, p/secrets,
  p/owasp-top-ten, `--metrics=off`), bandit on hub/, osv-scanner on the release dependencies and any hub requirements
  (offline databases), pip-audit when the hub has dependencies, detekt on the Kotlin sources, and MobSF static
  analysis of the APK on a local server with outbound calls blocked. All run on this Mac. It fails on HIGH or
  CRITICAL findings or a scanner that didn't finish; the rest goes to `build/release/scan-report.md`. No ignore,
  baseline, suppression or nosec files or comments: a high-severity false positive goes to the owner instead.
- Each release also gets Claude Code's `/security-review` and a Codex second opinion.


## How a release gets built (process rules from the 1.8 overrun, 2026-11-29)

1. One feature per release. Anything that touches the network, logins, pairing or keys ships on its own, never
   bundled with screen work, so UI can ship while security work is still in review.
2. Threat check before building. Any network-facing piece gets a short design review first (what it trusts, who
   can reach it, what a LAN attacker does), with a Codex second opinion on the design, before code is written.
3. Check as you go. After each part: unit tests plus a 2-minute smoke soak (`--minutes 2`). The 20-minute soaks at
   the end confirm; they are never the first run. Test tools get their own tests and a dry run before a long run.
4. A fresh builder per version. No single build session runs past one version.
5. QA overlaps the build. Finished parts go to an independent QA reviewer while the builder moves on.
6. Time box. If a fix round passes about 3 hours, ship what is ready and hold the rest, and say so.
7. Estimates are a range plus what could push them later, never one optimistic number.
8. The builder never grades its own work: an independent reviewer (who did not build it) gives PASS or FAIL.
9. Size and look targets first (owner, 1.17). Every UI change gets written size and look targets in the spec before
   it is built (sizes on the 960 x 540 dp canvas, overlay limits, minimum text, timing), and the checker measures
   the build against them; screenshot tests assert them where practical.
10. A design pass, separate from the bug check: new screens are compared with the owner's references (the Prime Video
    TV pattern, the mockups they approved) by someone looking only at design.
11. Checks run on the large synthetic catalog (`demo-large`: about 3,500 channels, 8,000 movies and 3,000 shows) for
    speed and layout, as well as on `demo-public`. A unit test keeps Home's row computation on it under a time budget.
12. The lead reviews the screenshots of anything new before calling it ready.

