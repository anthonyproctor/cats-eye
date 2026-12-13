# Project Cats Eye (an IPTV player for Android TV and the NVIDIA Shield)

**Install on an Android TV, NVIDIA Shield or Google TV:** open the Downloader app, go to `anthonyproctor.github.io/apps`, and choose Install. Or download `cats-eye.apk` from [the latest release](https://github.com/anthonyproctor/cats-eye/releases/latest).

Cats Eye is a player only. It has no channels, movies or shows of its own. You sign in with your own Xtream Codes service, with the on-screen keyboard or from your phone or laptop.

![Home](docs/screenshots/home.png)

**Want it your way?** You're not limited to our releases. See [Make Cats Eye yours](docs/MAKE-IT-YOURS.md): copy the code, ask Claude Code for changes (it reads [CLAUDE.md](CLAUDE.md) first), and build your own version.

"Project Cats Eye" is the label under the app on the TV home screen; inside the app it's "Cats Eye". A Doersam / Proctor Production.

A small Android TV app for an NVIDIA Shield. It signs in to an Xtream Codes service, lists the live channels by category, and plays a channel full screen with AndroidX Media3 ExoPlayer.

## What it does (1.32)
Cats Eye is a TV first player for an Xtream Codes service: live channels with a guide, movies and shows, and a sports side that knows your teams. Everything works with the remote's D pad, OK and Back. The screenshots below come from the debug `demo-public` mode (made-up channels and titles); the sports screens show ESPN's public schedules, standings and stats from the day they were taken.

**Home** opens on what you were watching (Continue Watching, with Resume on the big title at the top), then new and recently updated movies and shows. Each person in the house gets a profile with their own lists and resume points.


**Live** has three views: On now (rows of channels), Guide (the TV guide) and Sports. On now starts with sports:
- **Coming Up** shows the next game for each of your teams in the next two weeks, with the day, time and the channel it's on. OK sets a reminder; when the game starts the app asks "Tune in?". A game that's on now shows LIVE (with the score where ESPN has it), and OK tunes it when one of your channels is showing it.
- **Leagues** has a tile for the NFL, NBA, MLB, NHL, Premier League, Formula 1 and college football. Leagues in season come first; the rest say when they start.
- **Sports on Now** lists the channels showing a game right now.

![The Live tab: Coming Up with the Broncos game live and the Leagues row under it](docs/screenshots/live.png)

**A league page** has three parts. Schedule shows your teams' games first, then this week or the next seven days, with the channel or network. Standings shows the divisions or the table, with your teams marked. Leaders shows the top five in two to four headline stats, each with the player's photo (or the team logo, or initials, when ESPN has no photo).

![The NFL schedule: your teams first, then this week's games with LIVE tags](docs/screenshots/league-schedule.png)

![NFL standings for the AFC, with a button to show the NFC](docs/screenshots/league-standings.png)

![NFL leaders: passing, rushing and receiving yards and touchdowns, each player with a round photo](docs/screenshots/leaders.png)

**The player.** Up and Down change channel, Left opens the guide, Right goes back to the last channel, and holding OK opens Options (Game Companion, Favorites, picture and sound, channel tools, reminders, audio and captions). Movies and shows get a scrub bar, Skip intro, and the next episode starts on its own.

![The live player with the channel bar and the remote hints](docs/screenshots/player.png)

**The Game Companion** sits beside a game you're watching: the score and the last play along the bottom, and Stats, Plays and Box in a side panel. Other games, in Options or the companion's top bar, jumps to another game on now.

![The Game Companion on a demo game: score along the bottom, the play by play on the right](docs/screenshots/companion.png)

**Movies and shows** each have a detail page with Resume or Play, My List, and More like this. Shows open on the right season and episode.

![A movie's detail page with Resume and More like this](docs/screenshots/detail.png)

**Search** finds movies, shows and channels as you type, on the built in keyboard or by voice.

![Search for "night": one movie, one show and one channel](docs/screenshots/search.png)

**Settings** is grouped by what you want to change: profiles and account, appearance, playback, audio and subtitles (with missing subtitles fetched from OpenSubtitles), live TV and the guide, hidden and new, sports and scores, hub and sync, advanced, and about.

![Settings open on Profiles and account](docs/screenshots/settings.png)

## Two TVs and more than one login
If your house has two or more TVs and your service gives you more than one login (or you have more than one service), a home hub shares the logins out so two TVs never fight over one. You can also mark one TV as the main TV, so it gets a stream even when every login is busy. These steps are what the app does today.

1. **Set up a hub on a Raspberry Pi, a computer or a NAS.** Priority needs one: a TV can act as the hub ("This TV is the hub" in Settings > Hub and sync), but that built-in hub doesn't do priority or preferred logins, and Settings says so. Install it with `hub/install.sh` (see `hub/README.md`). Then pair the `catseye` tool on your computer: run `catseye_hub.py code --admin` on the hub and `catseye pair http://<hub address>:8765 <code>` on the computer.
2. **Join each TV to the hub.** On the computer run `catseye invite --device-name "Living room"`. The next time Cats Eye opens on that TV it asks "Join your home hub?" and shows an approval code; run `catseye invite approve <code>` with the code the person at the TV reads out. (Or run `catseye_hub.py code` on the hub and type the hub's address and the 8 digit code on the TV's setup page.)
3. **Set the household admin PIN, from the computer.** Run `catseye settings admin-pin` (it asks for 4 to 8 digits). Only the admin tool can create or change this PIN. A TV can only type it in, and until one is set the TV can't add logins or turn on priority. `catseye settings admin-pin --off` removes it.
4. **Add each login once.** On any TV go to Settings > Hub and sync > Streams on this TV, type the PIN, and use "Add a login" (name, server, username, password). The hub keeps it encrypted and every TV can use it; the password is never shown again. You can also do this from the computer with `catseye logins add`. The order of the list is the fallback order for a TV with no preference, and Move up changes it.
5. **Pick "This TV prefers" on each TV.** Same screen. Each TV tries its preferred login first, then the rest in household order. No PIN is needed for this.
6. **Turn on Priority TV for the main TV.** On the main TV, same screen: type the PIN and choose "Priority TV: On". From the computer it's `catseye devices priority "Living room" on`. A TV that joins a hub with no priority TV yet shows a tip once pointing here.

![Settings > Hub and sync > Streams on this TV, shown here with no hub: one login, no preference, and a note that there's nothing to give priority over](docs/screenshots/streams.png)

**When every login is busy.** A TV that isn't priority can't start a stream until a login frees up, and says so ("Both streams are in use (Kitchen)."). When the priority TV starts something and every login is in use, the hub takes the stream most recently started on a TV that isn't priority. That TV stops and shows "Your stream moved to Living room." with "Both streams are in use." (or "All 3 streams are in use."). Its "Try again" button has focus: it asks the hub right away, then every 30 seconds while the screen is up, and picks up where it left off (the same channel, or the same spot in the movie). OK leaves the player. The priority TV starts as soon as the other TV lets go, usually within a few seconds, and never while the other TV may still be streaming. A priority TV never bumps another priority TV.

## 1.17: what was cut and moved
- **Cut:** pause and rewind live TV, Multiview, search's "Elsewhere" and "Get the app", Bets, the classic layouts
  (Glass, Cinema, Hub, Classic; anyone on one moves to Cinematic), and the A to Z strip beside the Rows list.
- **Moved to Settings > Advanced:** stream info, picture in picture, per-channel buffer and decoder, Test feeds, the
  extra guide and logo source, and each streaming service's library coverage and "Not in your library" list.
- Notes below for older rounds describe those features as they were.

## Round 7 (1.7): sync, profiles and the home hub
- **Profiles.** "Who's watching?" on open (when more than one person uses the TV), with an optional PIN each. Favorite Channels, My Movies, My Shows, history and resume points belong to a person, not a login. The first time 1.7 runs, everything the TV had moves into the first profile.
- **Provider-neutral ids.** Saved items are kept by TMDB id, else IMDb id, else normalized title and year (episodes: show plus season and episode; channels: normalized name plus EPG id), so lists survive a change of provider. Anything the new provider lacks shows as "Not on this service".
- **Home hub.** One protocol (`docs/hub-protocol.md`), two runtimes: "This TV is the hub" inside the app, or `hub/catseye_hub.py` (Python and SQLite plus Debian's `python3-cryptography` from apt; a systemd unit and a Dockerfile) on a Raspberry Pi, computer or NAS. Last writer wins per item, deletes are kept as tombstones, devices work offline and catch up. Pairing uses an 8-digit code that never crosses the network; after that every request and answer is signed, so a TV only talks to the hub it paired with (protocol v3, see `SECURITY.md`). Home network and Tailscale addresses only. Sync only works while your hub device is on; if it's off, every TV keeps working and catches up later.
- **Login pool.** The household's provider logins live on the hub (encrypted at rest, key file kept apart) and are handed only to paired TVs. Each stream leases a free login. When none is free: "Both streams are in use (Living room)." Without a hub, a TV uses its own sign-in.
- **Setup page.** The TV shows an address and QR for a laptop page: logins (add, test, remove), profiles, OpenSubtitles, Your Teams, the hub (with a "Choose your hub" guide), backups, and Kalshi / ESPN fantasy placeholders.
- **Upgrading and moving your hub.** One TV to two to a Pi without losing anything: turning on a hub seeds it; a second TV's data merges in (lists are unions, history and resume keep the latest, profiles match by name and ask when unsure); "Move hub here" copies everything (logins re-encrypted) and TVs follow; backups export one file and import by merging. Details in `docs/hub-protocol.md` and on the setup page.
- **Fire TV and Light mode.** Fire TV remote keys (Menu, play/pause, rewind and fast-forward). Light mode is picked automatically on low-RAM devices (simpler motion, smaller images) and can be overridden in Settings; About shows "Performance: Light (automatic)".
- **Faster search, and voice.** Search uses an index built once after the catalog loads and runs off the main thread after a short pause, so key presses echo right away. A Voice button uses the system speech recognizer (no microphone permission in Cats Eye). Searches handed over by the system (SEARCH intent) open Search with the words filled in.
- **New episodes.** Shows in My Shows are checked about every 6 hours (spread out; one TV's check covers the house). New ones show as "2 new" on the show's card, a New Episodes row on Home, a banner when you open the app, and NEW marks on the show page, where Play starts at the first new one.

## Round 6 (1.6): subtitles
- **Missing subtitles from OpenSubtitles.** When a movie or episode has no subtitle track in the wanted language, Cats Eye searches OpenSubtitles (TMDB or IMDb id from the provider's info, else title and year; episodes by show id, season and episode; plus a file-hash match when the server allows range requests), ranks results (hash match, trusted uploader, downloads), downloads the best SRT, caches it per title and language, and sideloads it into Media3. It never downloads the same file twice. The picker's "Online subtitles" lists the top 5 to switch between.
- **Settings > Subtitles:** API key, optional OpenSubtitles username and password (typed, or sent from a phone through the same one-time LAN page as sign-in), languages, auto-fetch, and when subtitles turn on (never, always, only foreign audio). Downloads are counted per UTC day against the 100-a-day limit, with a clear message when they run out.
- **Live closed captions:** CEA-608 (CC1) and CEA-708 are declared for live MPEG-TS, and the live picker has a Captions section.
- **Style:** size (4 steps), color, background box and opacity, edge, and position, with a live preview drawn by the real subtitle view.
- **Sync nudge:** plus or minus 0.5 s from the picker for online subtitles, remembered per movie or show.
- **Smart defaults:** per-show memory wins; otherwise the household choice. "Off" still shows forced tracks (signs and foreign lines) in the audio's language.
- Never in the repo or the app: the API key, login or token. They're typed on the TV and stay in the app's private storage.

## Round 5 (1.5)
- **On-screen keyboard.** Sign-in and Search use Cats Eye's own D-pad keyboard instead of the system one: letters, digits, a symbols page, shift and caps, backspace, clear, space, Next or Done, and shortcut keys for `http://`, `.com`, `.net` and `:8080`. Passwords show as dots with a Show key. "Use system keyboard" (and Settings > Keyboard) switches back.
- **Sign in with your phone.** The sign-in screen shows a QR code and a URL. While that screen is open, the TV runs a tiny web server on its Wi-Fi or Ethernet address only, at `/s/<128-bit one-time token>`. The phone page posts server, username and password; the TV signs in and the phone shows the result. The code works once, for 5 minutes, only from private (home network) addresses, with rate limits; the server stops on sign-in, on expiry, or when you leave the screen or the app. Nothing is logged. The QR code comes from a small built-in encoder (`QrCode.kt`), no library.

## Round 4
- **Catch-up TV** on channels with an archive: replay past programmes from the guide (marked ↺), or Start over on the current one.
- **Channel numbers** from remote digits or an on-screen pad, and **Last channel** on Right.
- **My List** for movies and shows, separate from Favorite Channels.

## Screenshots
`docs/screenshots/` holds a public set taken on the Android TV emulator from the debug `demo-public` mode: made-up channels, invented titles and locally drawn art, with no provider data. The sports screens (Live, the league pages and Leaders) also show ESPN's public schedules, standings, team logos and player photos as they were on 2026-12-13. The 1.32 set: home, live, league-schedule, league-standings, leaders, player, companion, detail, search, settings and streams.

## Round 3 (launch readiness)
- **Instant start.** The catalog (live, movies, series and categories) is saved to the app's private storage. Cats Eye opens straight from it, then refreshes in the background, and a quiet "Updated" appears in the top bar. The first run shows a progress screen.
- **Movie and episode player.** A scrub bar with elapsed and remaining time. Left and Right skip 10 s, and holding speeds up to 30 s, then 60 s. OK plays and pauses. A Next episode card with a 10 s countdown you can cancel.
- **Audio and subtitles.** Hold OK, Down or Menu opens the track picker. English audio and subtitles off by default, and the last pick is remembered by language.
- **Clear errors** for a wrong login, an inactive account, a stream in use on another device, and a service that can't be reached. Each has a retry. The key map and error table are in `docs/design/spec.md`.
- **Back on Home** asks before leaving.
- **Debug rehearsal.** With server `demo`, the usernames `wrongpass`, `expired` and `offline` rehearse the sign-in errors. The Live tab's "Demo Tests" category rehearses the stream-in-use and unreachable errors.

## What it does (round 2)
Design notes and the sources behind them are in `docs/design/spec.md` (browse, details, tokens) and `docs/design/guide-spec.md` (the TV guide).

- **Sports first.** Home opens on live rows by league: NFL, NBA, NHL, MLB, UFC, PPV, ESPN+, then More Sports. After those come Continue Watching (movies and episodes with progress), favorite and recent channels, New Movies, and Recently Updated Shows.
- **Top tab bar.** Home, Live, Movies, Shows, Guide, Search, Settings, plus the clock. Back from any row jumps to the tab bar, Back on the bar goes Home, and Back on Home exits.
- **Billboard.** The top of each browse screen shows whatever is focused:
  - for a channel, its logo with now/next;
  - for a movie, the poster over a blurred poster wash, with year and rating;
  - for a show, its backdrop, plot and "Continue S2:E3".
- **Movies and Shows.** Poster rows: Continue Watching, New Releases or Recently Updated, every category, and genre rows for shows.
- **Detail pages.**
  - Movies have a full-bleed backdrop (or a large poster when the provider sends none), year, rating, plot from `get_vod_info`, Play or Resume plus Start over, and More like this.
  - Series get seasons and episodes from `get_series_info` and resume the right episode.
- **Playback.**
  - Live channels: `/live/{u}/{p}/{id}.ts`, with an `.m3u8` fallback.
  - Movies: `/movie/{u}/{p}/{id}.{ext}`.
  - Episodes: `/series/{u}/{p}/{id}.{ext}`.
  - Resume positions are saved every 10 s and on exit. Left and Right seek (10 s, then 30 s and 60 s while held), and OK pauses. When an episode ends, the next one starts.
- **Guide.**
  - Data comes from XMLTV (`xmltv.php`), parsed as a stream and matched on `epg_channel_id`. It's cached on disk and refreshed after 12 h, or from Settings > Update guide. Channels without XMLTV fall back to `get_short_epg`.
  - Rows without data show a quiet "No guide information" bar. This provider's guide is sparse, so the guide never carries the app.
  - Left in the player opens the guide.
- **Hold OK on anything** opens an options menu: Watch, Add to/Remove from Favorites, Show in Guide, Play from the beginning, Remove from Continue Watching.
- **Adult categories** are hidden everywhere until they're turned on in Settings behind a 4-digit PIN. Only a salted hash of the PIN is stored.
- **One connection.** The account allows one connection at a time, so there are no live previews. A preview would block the real stream.

## Themes
All colors, sizes, radii, focus scale and fonts live in one place: `app/src/main/java/me/proctor/shieldplayer/ui/Theme.kt`. A new theme is one more `AppTheme(...)` value plus an enum entry. Real background blur needs Android 12, and the Shield runs Android 11, so Glass imitates frosted glass with translucent panels over color glows.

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

### Round 1 demo notes
To get made-up channels, logos and guide data with no network, type `demo` as the server and press Sign in. The username and password can be left empty.
- Every demo channel plays a 6 second color-bar clip with a tone, made locally with ffmpeg and stored in `app/src/debug/res/raw/demo_ts.ts` as MPEG-TS.
- "Demo Broken Channel" fails on purpose to show the error screen.
- The demo logos are made-up PNGs in `app/src/debug/assets/demo_logos/`. Demo mode lives in `app/src/debug/`. Release builds compile the stub in `app/src/release/`, so they contain neither the demo channels nor the clip.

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
Open Project Cats Eye. Move to the server field and press OK to type, then press the keyboard's Next key to go to Username and Password. Press Sign in. Pick a channel from the rows and press OK. Up and Down change channel. OK shows the info overlay. Hold OK to add a favorite. Back returns to the list.

## IMDb ratings
Cats Eye shows IMDb ratings from IMDb's non-commercial datasets ("Information courtesy of IMDb (https://www.imdb.com). Used with permission."). They are for personal, non-commercial use only. If you build or run your own copy, you must follow IMDb's non-commercial licence (https://developer.imdb.com/non-commercial-datasets/).
