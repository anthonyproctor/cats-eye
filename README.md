# Project Cats Eye (an IPTV player for Android TV and the NVIDIA Shield)

**Install on an Android TV, NVIDIA Shield or Google TV:** open the Downloader app, go to `anthonyproctor.github.io/apps`, and choose Install. Or download `cats-eye.apk` from [the latest release](https://github.com/anthonyproctor/cats-eye/releases/latest).

Cats Eye is a player only. It has no channels, movies or shows of its own. You sign in with your own Xtream Codes service, with the on-screen keyboard or from your phone or laptop.

![Home](docs/screenshots/home.png)

**Want it your way?** You're not limited to our releases. See [Make Cats Eye yours](docs/MAKE-IT-YOURS.md): copy the code, ask Claude Code for changes (it reads [CLAUDE.md](CLAUDE.md) first), and build your own version.

"Project Cats Eye" is the label under the app on the TV home screen; inside the app it's "Cats Eye". A Doersam / Proctor Production.

A small Android TV app for an NVIDIA Shield. It signs in to an Xtream Codes service, lists the live channels by category, and plays a channel full screen with AndroidX Media3 ExoPlayer.

The release app has no preview mode yet, so you need your own Xtream Codes login to use it. The made-up `demo-public` catalog in the screenshots is only in debug builds (see "Demo and stress modes").

What changed in each version, and features that were cut, are in `CHANGELOG.md`. This page describes the app as it is now.

## What it does (1.34)
Cats Eye is a TV first player for an Xtream Codes service: live channels with a guide, movies and shows, and a sports side that knows your teams. Everything works with the remote's D pad, OK and Back. The screenshots below come from the debug `demo-public` mode (made-up channels and titles); the sports screens show ESPN's public schedules, standings and stats from the day they were taken.

**Home** opens on what you were watching (Continue Watching, with Resume on the big title at the top), then new and recently updated movies and shows. Each person in the house gets a profile with their own lists and resume points.

**Live** has three views: On now (rows of channels), Guide (the TV guide) and Sports. On now starts with sports:
- **Coming Up** shows the next game for each of your teams in the next two weeks, with the day, time and the channel it's on. OK sets a reminder; when the game starts the app asks "Tune in?". A game that's on now shows LIVE (with the score where ESPN has it), and OK tunes it when one of your channels is showing it.
- **Leagues** has a tile for the NFL, NBA, MLB, NHL, Premier League, Formula 1 and college football. Leagues in season come first; the rest say when they start.
- **Sports on Now** lists the channels showing a game right now.
- **Fantasy** (1.34) comes first in Leagues when your hub has an ESPN fantasy feed set up (hub plus `catseye-feeds`, see `hub/README.md`). It shows your score against your opponent's; OK opens both lineups and the standings. Without that setup there's no tile, and Fantasy shows nowhere else.

![The Live tab: Coming Up with the Broncos game live and the Leagues row under it](docs/screenshots/live.png)

**A league page** has three parts. Schedule shows your teams' games first, then this week or the next seven days, with the channel or network. Standings shows the divisions or the table, with your teams marked. Leaders shows the top five in two to four headline stats, each with the player's photo (or the team logo, or initials, when ESPN has no photo).

![The NFL schedule: your teams first, then this week's games with LIVE tags](docs/screenshots/league-schedule.png)

![NFL standings for the AFC, with a button to show the NFC](docs/screenshots/league-standings.png)

![NFL leaders: passing, rushing and receiving yards and touchdowns, each player with a round photo](docs/screenshots/leaders.png)

**The player.** Up and Down change channel, Left opens the guide, Right goes back to the last channel, and holding OK opens Options (Game Companion, Favorites, picture and sound, channel tools, reminders, audio and captions). Movies and shows get a scrub bar, Skip intro, and the next episode starts on its own.

![The live player with the channel bar and the remote hints](docs/screenshots/player.png)

**The Game Companion** sits beside a game you're watching: the score and the last play along the bottom, and Stats, Plays and Box in a side panel. Other games, in Options or the companion's top bar, jumps to another game on now. Its Bets tab shows your open bets on this game, then your open bets on other live games, then this game's lines. The lines come from ESPN with no setup; your own open positions need the hub's feed with a read-only Kalshi key (see `hub/README.md`).

![The Game Companion on a demo game: score along the bottom, the play by play on the right](docs/screenshots/companion.png)

**Movies and shows** each have a detail page with Resume or Play, My List, and More like this. Shows open on the right season and episode.

![A movie's detail page with Resume and More like this](docs/screenshots/detail.png)

**Search** finds movies, shows and channels as you type, on the built in keyboard or by voice.

![Search for "night": one movie, one show and one channel](docs/screenshots/search.png)

**Settings** is grouped by what you want to change: profiles and account, appearance, playback, audio and subtitles (with missing subtitles fetched from OpenSubtitles), live TV and the guide, hidden and new, sports and scores, hub and sync, advanced, and about.

![Settings open on Profiles and account](docs/screenshots/settings.png)

## Two TVs and more than one login
If your house has two or more TVs and your service gives you more than one login (or you have more than one service), a home hub shares the logins out so two TVs never fight over one. You can also mark one TV as the main TV, so it gets a stream even when every login is busy. These steps are what the app does today.

0. **Get the `catseye` tool on your computer.** It's `hub/catseye_cli.py` from this repo (Python plus the `cryptography` package, with `catseye_hub.py` next to it). Make the command with `alias catseye='python3 /path/to/hub/catseye_cli.py'` (more in `hub/README.md`).
1. **Set up a hub on a Raspberry Pi, a computer or a NAS.** Priority needs one: a TV can act as the hub ("This TV is the hub" in Settings > Hub and sync), but that built-in hub doesn't do priority or preferred logins, and Settings says so. Install it with `hub/install.sh` from the newest release tag (see `hub/README.md`); priority needs a 1.17 or newer hub. Then pair the `catseye` tool on your computer: run `catseye_hub.py code --admin` on the hub and `catseye pair http://<hub address>:8765 <code>` on the computer.
2. **Join each TV to the hub.** On the computer run `catseye invite --device-name "Living room"`. The next time Cats Eye opens on that TV it asks "Join your home hub?" and shows an approval code; run `catseye invite approve <code>` with the code the person at the TV reads out. (Or run `catseye_hub.py code` on the hub and type the hub's address and the 8 digit code on the TV's setup page.)
3. **Set the household admin PIN, from the computer.** Run `catseye settings admin-pin` (it asks for 4 to 8 digits). Only the admin tool can create or change this PIN. A TV can only type it in, and until one is set the TV can't add logins or turn on priority. `catseye settings admin-pin --off` removes it.
4. **Add each login once.** On any TV go to Settings > Hub and sync > Streams on this TV, type the PIN, and use "Add a login" (name, server, username, password). The hub keeps it encrypted and every TV can use it; the password is never shown again. You can also do this from the computer with `catseye logins add`. The order of the list is the fallback order for a TV with no preference, and Move up changes it.
5. **Pick "This TV prefers" on each TV.** Same screen. Each TV tries its preferred login first, then the rest in household order. No PIN is needed for this.
6. **Turn on Priority TV for the main TV.** On the main TV, same screen: type the PIN and choose "Priority TV: On". From the computer it's `catseye devices priority "Living room" on`. A TV that joins a hub with no priority TV yet shows a tip once pointing here.

![Settings > Hub and sync > Streams on this TV, shown here with no hub: one login, no preference, and a note that there's nothing to give priority over](docs/screenshots/streams.png)

**When every login is busy.** A TV that isn't priority can't start a stream until a login frees up, and says so ("Both streams are in use (Kitchen)."). When the priority TV starts something and every login is in use, the hub takes the stream most recently started on a TV that isn't priority. That TV stops and shows "Your stream moved to Living room." with "Both streams are in use." (or "All 3 streams are in use."). Its "Try again" button has focus: it asks the hub right away, then every 30 seconds while the screen is up, and picks up where it left off (the same channel, or the same spot in the movie). OK leaves the player. The priority TV starts as soon as the other TV lets go, usually within a few seconds, and never while the other TV may still be streaming. A priority TV never bumps another priority TV.

## Skip intro
Movies and shows get a Skip intro button. Finding where a show's intro starts and ends is a job on the hub, and it's off by default. To turn it on, the hub runs `catseye_hub.py serve --intro-job` and needs ffmpeg and fpcalc installed (on Debian, `ffmpeg` and `libchromaprint-tools`). It reads the first 10 minutes of up to 3 episodes of a season, and only runs when no TV has streamed for 15 minutes. The design and its limits are in `docs/design/threat-1.30-intro-job.md`.

## Screenshots
`docs/screenshots/` holds a public set taken on the Android TV emulator from the debug `demo-public` mode: made-up channels, invented titles and locally drawn art, with no provider data. The sports screens (Live, the league pages and Leaders) also show ESPN's public schedules, standings, team logos and player photos as they were on 2026-12-13. The 1.32 set: home, live, league-schedule, league-standings, leaders, player, companion, detail, search, settings and streams.

## Themes
All colors, sizes, radii, focus scale and fonts live in one place: `app/src/main/java/me/proctor/shieldplayer/ui/Theme.kt`. A new theme is one more `AppTheme(...)` value plus an enum entry. 

## Previews
Working preview screenshots stay local in `previews/` and aren't committed. Public screenshots are in `docs/screenshots/`.

## Privacy
- No server, username or password is in the code.
- The server, username and password are never logged. Playback errors log only the error code.
- `Xtream.redact()` strips everything after the host if a URL ever has to be logged.
- No analytics and no ads. The only libraries are AndroidX (Media3, Compose, Compose for TV, Activity) and Kotlin. Media3 itself pulls in Guava, and Compose pulls in kotlinx-coroutines. Since 1.29 the app also carries Media3's FFmpeg audio decoder (`ffmpeg-decoder/`: FFmpeg 6.0, LGPL 2.1+, audio decoders only), so DTS, AC3, EAC3 and TrueHD still have sound when the TV or receiver can't take them as passthrough. Passthrough stays first whenever it works. Channel logos use a small built-in loader rather than an image library. JUnit is used for tests only.
- Channel logo files are cached in the app's cache folder for 7 days.
- The permissions are INTERNET, POST_NOTIFICATIONS (programme reminders) and ACCESS_WIFI_STATE (the Playback doctor reads the Wi-Fi band and signal; no network names). Cleartext HTTP is allowed because many Xtream servers use plain http.

## Versions
- AGP 9.5.3 with built-in Kotlin, pinned to Kotlin 2.4.21, plus the Kotlin Compose compiler plugin 2.4.21
- Gradle 9.9.3 (wrapper)
- Media3 1.11.1
- FFmpeg 6.0.2 (release/6.0) in `ffmpeg-decoder/`, built with NDK r28c by `scripts/build_ffmpeg_decoder.sh` (DTS, AC3, EAC3, TrueHD decoders only)
- minSdk 26 (java.time for guide math)
- Compose BOM 2026.09.00 (Compose UI and Foundation 1.12.1). The newer BOM 2026.11.01 (Compose 1.13) needs compileSdk 37.1, and only the 37.0 platform is installed.
- Compose for TV: androidx.tv:tv-material 1.1.0
- activity-compose 1.13.0
- compileSdk and targetSdk 37
- Font: Inter (SIL Open Font License, `licenses/Inter-OFL.txt`), bundled as static weights

## Build
```
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew testDebugUnitTest      # parser tests on fake fixture JSON
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
```
`local.properties` (not committed) needs `sdk.dir=/Users/<you>/Library/Android/sdk`.

## Demo and stress modes (debug builds only)
- Server `demo` loads an optional local catalog sample (not included in this repo) from the app's private storage: `files/demo/real-fixture.json`, copied there with `adb push` and `run-as`. The sample is never in this repo. Without it, a small made-up set loads instead.
- Server `demo-public` loads only made-up data (`app/src/debug/.../PublicDemo.kt`), even when the catalog sample is on the device. Its poster and backdrop art is drawn by `docs/design/demo-art/make_demo_art.py`.
- Server `stress` builds large synthetic data: about 3,000 live channels, 8,000 movies, 2,500 series, and a 1,000-channel × 3-day XMLTV.
- No stream is ever contacted. Every title plays the bundled colour-bar clip.

## Preview in an Android TV emulator
- Image: `system-images;android-36;android-tv;arm64-v8a`. The AVD is `tv_1080p`.
- Start it with `emulator -avd tv_1080p -no-window -no-audio -port 5580`.
- Then run `adb -s emulator-5580 install -r app/build/outputs/apk/debug/app-debug.apk`.
- Always pass `-s emulator-5580` so adb can't touch any other device.

## Install on an Android TV device
- **Friends and family:** open the Downloader app on the TV, enter the install page address from the project's GitHub page, and choose Install. Allow Downloader to install unknown apps when Android asks.
- **From a computer:** turn on network debugging on the TV (Developer options), then run `adb connect <tv-ip>:5555`, accept the prompt on the TV, and run `adb install -r app-release.apk`.

Package name: `me.proctor.shieldplayer` (unchanged, so new builds install over old ones). The app shows on the Shield home screen as "Project Cats Eye", with the cat's-eye banner. The logo is an original vector drawn for this app (`docs/design/logo/make_logo.py` generates the icon, the banner and the PNG previews).

## Use
Open Project Cats Eye. Move to the server field and press OK to type, then press the keyboard's Next key to go to Username and Password. Press Sign in. Pick a channel from the rows and press OK. Up and Down change channel, and holding OK opens Options (Favorites is there). Back returns to the list.

## IMDb ratings
Cats Eye shows IMDb ratings from IMDb's non-commercial datasets ("Information courtesy of IMDb (https://www.imdb.com). Used with permission."). They are for personal, non-commercial use only. If you build or run your own copy, you must follow IMDb's non-commercial licence (https://developer.imdb.com/non-commercial-datasets/).
