# Cats Eye: guide for Claude (and anyone changing the app)

Cats Eye is an Android TV player for Xtream Codes IPTV services. It runs on NVIDIA Shield, Fire TV and Google TV devices. It ships with no channels or content; each person signs in with their own service.

If you are helping someone change this app, read this file first, then `docs/design/spec.md`.

## Stack
- Kotlin, Jetpack Compose for TV (`androidx.tv:tv-material`), AndroidX Media3 (ExoPlayer) for playback.
- minSdk 26, compileSdk and targetSdk 37. Gradle wrapper (`./gradlew`). Build with the JDK bundled in Android Studio.
- No third-party SDKs beyond AndroidX, Media3 and the Kotlin standard library. No analytics, no ads. The only real permission is INTERNET. Keep it that way unless the person asks otherwise and understands why.

## Build, test, run
- Unit tests: `./gradlew testDebugUnitTest`. They must pass before any change is called done.
- Debug build: `./gradlew assembleDebug` (includes demo mode).
- Release build: `./gradlew assembleRelease` (no demo code; signed with the key described in "Your own copy" below).
- Emulator: create an Android TV AVD (1080p, D-pad), install the debug APK, sign in with the server `demo-public` to get made-up channels, movies and shows with no network.
- If a build fails with "defined multiple times", run `./gradlew clean` (cloud folder sync can duplicate build files).

## Where things live (`app/src/main/java/me/proctor/shieldplayer/`)
- `MainActivity.kt`, `AppState.kt`: app start, navigation and shared state.
- `Xtream.kt`, `XtreamClient.kt`, `Vod.kt`, `Library.kt`, `CatalogCache.kt`: the Xtream API, the catalog model and the on-device cache.
- `Epg.kt`, `guide/`: the TV guide (XMLTV parsing, grid math). `Catchup.kt`: catch-up and timeshift URLs.
- `subs/`: subtitles (OpenSubtitles search and download, SRT parsing, styling and sync settings).
- `PhoneLink.kt`, `PhoneSignInServer.kt`, `QrCode.kt`: sign in from another device on the home network.
- `ui/`: every screen. `Browse.kt` (home and rows), `PlayerScreen.kt` and `VodPlayerScreen.kt` (live and movie players), `GuideScreen.kt`, `DetailScreens.kt`, `MultiviewScreen.kt`, `SearchScreen.kt`, `SettingsScreen.kt`, `LoginScreen.kt`, `TvKeyboard.kt` (built-in keyboard), `Theme.kt` (colors, type, spacing for each theme), `Components.kt` (shared cards and buttons).
- `app/src/debug/`: demo mode and demo art. Never put demo code in `main`.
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
