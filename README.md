# Project Cats Eye (an IPTV player for Android TV and the NVIDIA Shield)

**Install on an Android TV, NVIDIA Shield or Google TV:** open the Downloader app, type the code `4360311` (or go to `anthonyproctor.github.io/apps`), and choose Install. Or download `cats-eye.apk` from [the latest release](https://github.com/anthonyproctor/cats-eye/releases/latest).

Cats Eye is a player only. It has no channels, movies or shows of its own. You sign in with your own Xtream Codes service, with the on-screen keyboard or from your phone or laptop.

![Home](docs/screenshots/home.png)

**Want it your way?** You're not limited to our releases. See [Make Cats Eye yours](docs/MAKE-IT-YOURS.md): copy the code, ask Claude Code for changes (it reads [CLAUDE.md](CLAUDE.md) first), and build your own version.

"Project Cats Eye" is the label under the app on the TV home screen; inside the app it's "Cats Eye". A Doersam / Proctor Production.

A small Android TV app for an NVIDIA Shield. It signs in to an Xtream Codes service, lists the live channels by category, and plays a channel full screen with AndroidX Media3 ExoPlayer.

**No TV service yet?** Choose **Look around first** on the sign in screen (1.37). It opens a preview with made-up channels, shows, movies and a made-up game, in the release app too. The preview uses no network, keeps nothing after you leave it, and **Sign in** (in Settings or the profile menu) takes you back to the sign in screen. A TV that is itself the home hub doesn't show the button, because opening the preview restarts the app and would take the hub off the network for the whole house.

What changed in each version, and features that were cut, are in `CHANGELOG.md`. This page describes the app as it is now.

## What it does
Cats Eye is a TV first player for an Xtream Codes service: live channels with a guide, movies and shows, and a sports side that knows your teams. Everything works with the remote's D pad, OK and Back. The screenshots below come from the debug `demo-public` mode (made-up channels and titles); the sports screens show ESPN's public schedules, standings and stats from the day they were taken.

**Home** opens on what you were watching (Continue Watching, with Resume on the big title at the top), then new and recently updated movies and shows. Each person in the house gets a profile with their own lists and resume points. To reorder Favorite Channels, hold OK on a channel in that row and choose Move left, Move right or Move to front (1.40.1); the order is per profile, every TV gets it, and the guide's Favorites filter uses it.

**Live** has three views: On now (rows of channels), Guide (the TV guide) and Sports. On now starts with sports:
- **Coming Up** shows the next game for each of your teams in the next two weeks, with the day, time and the channel it's on. OK sets a reminder; when the game starts the app asks "Tune in?". A game that's on now shows LIVE (with the score where ESPN has it), and OK tunes it when one of your channels is showing it.
- **Leagues** has a tile for the NFL, NBA, MLB, NHL, Premier League, Formula 1 and college football. Leagues in season come first; the rest say when they start.
- **Sports on Now** lists the channels showing a game right now.
- **Fantasy** (1.34) comes first in Leagues when your hub has an ESPN fantasy feed set up (hub plus `catseye-feeds`, see `hub/README.md`). It shows your score against your opponent's; OK opens both lineups and the standings. Without that setup there's no tile, and Fantasy shows nowhere else. Around the league lists the other games this week: below your lineup (the line under the score says how many), or first on the page when you have a bye.

Coming Up only shows your own teams. To find any game tonight, go to Live > Leagues, pick the league, and open Schedule.

![The Live tab: Coming Up with the Broncos game live and the Leagues row under it](docs/screenshots/live.png)

**A league page** has three parts. Schedule shows your teams' games first, then this week or the next seven days, with the channel or network. On the NFL and college football pages (1.41) the week's games stay on the list after they start: a live game shows its score, quarter and clock, a finished one its final score with the winner in bold and "Final" (or "Final/OT"). OK on a live or finished game opens its page: the score, team stats side by side (total yards, passing, rushing, turnovers, 3rd down, time of possession, penalties), each team's passing, rushing and receiving leader, and the scoring by quarter; a live game also shows who has the ball, the down and distance and the last play. A finished game leads with one big highlight: ESPN's own recap when it has one, played right in Cats Eye, or else Full highlights on YouTube, which opens the NFL's full-game video search in the YouTube app. ESPN's short clips sit under it as More clips (OK pauses, Left and Right skip 10 seconds, Down is the next clip, Back returns to the game). A live game shows its in-progress clips. Watch on the channel is there while a live game is on one of yours, and Hold OK on a live game in the list still tunes straight to it. Standings shows the divisions or the table, with your teams marked. Leaders shows the top five in two to four headline stats, each with the player's photo (or the team logo, or initials, when ESPN has no photo).

![The NFL schedule: your teams first, then this week's games with LIVE tags](docs/screenshots/league-schedule.png)

![NFL standings for the AFC, with a button to show the NFC](docs/screenshots/league-standings.png)

![NFL leaders: passing, rushing and receiving yards and touchdowns, each player with a round photo](docs/screenshots/leaders.png)

**The player.** Up and Down change channel, Left opens the guide, Right goes back to the last channel, and holding OK opens Options (Game Companion, Favorites, picture and sound, channel tools, reminders, audio and captions). Movies and shows get a scrub bar, and the next episode starts on its own.

**Skip intro** shows up in two cases, both on the TV alone with no hub or setup:
- The file has a chapter named like an intro (most IPTV files don't).
- You skipped ahead near the start of an earlier episode of the same show. The TV learns that skip and offers Skip intro at the same spot in the next episodes. Rewinding right after a skip makes it forget. What it learns stays on that TV.

There's no hub intro finder any more. It was removed in 1.36 (see `CHANGELOG.md`).

**Two games side by side** (1.36): while a live channel plays, hold OK and choose **Watch side by side**, then a channel. Left and Right pick which game you hear, Play/Pause swaps the two, and opening the Game Companion puts the game you hear big with the other in a corner. It needs a home hub with a second login free for the same provider. Surround is off while two games play, and after 4 hours with no key press the TV asks "Still watching both games?".

![The live player with the channel bar and the remote hints](docs/screenshots/player.png)

**The Game Companion** sits beside a game you're watching: the score and the last play along the bottom, and Stats, Plays and Box in a side panel. Other games, in Options or the companion's top bar, jumps to another game on now. Its Bets tab shows your open bets on this game, then your open bets on other live games, then this game's lines. The lines come from ESPN with no setup; your own open positions need the hub's feed with a read-only Kalshi key (see `hub/README.md`). Betting is off on a new install; turn it on or off in the set-up guide or Settings > Sports and scores > Betting on this TV (1.46).

![The Game Companion on a demo game: score along the bottom, the play by play on the right](docs/screenshots/companion.png)

**Movies and shows** each have a detail page with Resume or Play, My List, and More like this. Shows open on the right season and episode.

![A movie's detail page with Resume and More like this](docs/screenshots/detail.png)

**Search** finds movies, shows and channels as you type, on the built in keyboard or by voice.

![Search for "night": one movie, one show and one channel](docs/screenshots/search.png)

**Settings** is grouped by what you want to change: profiles and account, appearance, playback, audio and subtitles (with missing subtitles fetched from OpenSubtitles), live TV and the guide, hidden and new, sports and scores, hub and sync, advanced, and about.

![Settings open on Profiles and account](docs/screenshots/settings.png)

## First run on a new TV (1.39)
A TV with nothing saved yet (no login, no hub, no profiles) opens a short set-up guide instead of the bare sign in screen. A line at the top says "Step 2 of 7" and so on, and most steps have **Skip this step**.

1. **Is this the only TV?** "Yes, just this one" goes straight to signing in. "No, there are more" sets up the home hub first. **Look around first** is here too.
   - If the TV finds a hub on your network in the first few seconds (on Android 17 it only looks once you say there are more TVs), it opens on "Found <hub name> on your network." with the hub's address and key fingerprint. If the fingerprint doesn't match what your hub printed, it isn't your hub: choose **That's not mine**. A match doesn't prove it's yours (anyone can show a number); the TV checks the hub itself when you type the code. **Join it** carries on. **That's not mine** puts that hub aside, and the guide never picks it for you. With more than one hub, "Join one of them" lists them all, and "None of these" puts them all aside.
2. **A name for this TV.** Other TVs and the hub show it. 1 to 32 characters: letters, numbers, spaces and ' - .
3. **The home hub.** "Yes, join it", "Not yet, show me how" (it points to `hub/README.md` and says to come back with the installer's setup code), or "Make this TV the hub". A TV hub can't pick a main TV and has no household PIN.
4. **Join.** Type the code your hub's installer showed (or a code from Add a TV on a TV that's already set up, or from `catseye_hub.py code`). The hub's name and fingerprint show here too, before you type.
5. **Household PIN**, only on the TV that joined with the setup code, while no PIN exists, within the hour.
6. **Add your TV service login**, only when the hub has none yet. Type the login, and the household PIN if the hub has one. The hub keeps it encrypted, and the guide tries the login once with your TV service and says whether it was accepted.
7. **Sign in**, when the TV isn't signing in through the hub.
8. **Who's watching?** Just me, pick someone, or add people.
9. **Is this the main TV?**, only on a Raspberry Pi or computer hub with a PIN and no main TV yet.
10. **Bring your favorites** (1.45), when this profile has none yet: see below. Skip it and it isn't asked again.
11. **A few extras:** your teams, Skip intro (it works by itself, nothing to set up) and, on a home hub, Fantasy. On a new install one more question follows: whether you want betting on this TV (1.46).
12. **You're set up.** A list of what you set and where each skipped step lives in Settings.

Open the guide again from Settings > Profiles and account > **Set-up guide**, or Settings > Hub and sync > **Set up more TVs**. Nothing you've set is cleared. A TV that has signed in once doesn't open the guide by itself again.

### Bring your favorites (1.45)
Coming from another TV app? Android doesn't let one app read another's list, so bring the names: channels, and since 1.46 movies and shows. In the set-up guide, or any time later with the **Bring your favorites** button in Settings > Profiles and account (also under Live TV and guide):
1. **Use my phone:** scan the code, type or paste your channels one on each line, your movies and shows in the second box if you like ("A Movie You Like (2024)"; the year helps), and press Find them. No phone handy? **Pick channels on this TV** and **Pick movies and shows on this TV** search and tick them one after another.
2. **Check your list**, on the phone or the TV. Ticked ones were found. If it isn't sure (which NBC? the movie or the show? a title cut short with "..."), it asks; it never adds a guess. Anything not found can be searched for or skipped.
3. **Add.** Channels go to Favorite Channels in the order you gave, after any you already have; movies and shows go to My Movies and My Shows, first one first. All for the person watching. **Undo** takes them all back out.

Up to 200 channels and 300 movies and shows at a time. The page works only on your home network and only while that screen is open, and the names never leave your home.

**Sign out on a TV joined to a hub sticks (1.39).** The TV doesn't sign back in with the household's login at the next start. It says "You signed this TV out." until you choose **Use my home hub** or sign in with a login of its own. A household login is never filled into the sign in form.

## Two TVs and more than one login
If your house has two or more TVs and your service gives you more than one login (or you have more than one service), a home hub shares the logins out so two TVs never fight over one. You can also mark one TV as the main TV, so it gets a stream even when every login is busy. These steps are what the app does today. **Update the hub with the TVs:** the setup code, Add a TV, making the PIN on a TV and the pairing limits need a 1.38 or newer hub. 1.39 didn't change the hub, so a 1.38 hub works with 1.39 TVs. A new install uses the v1.40.1 tag (see `hub/README.md`).

0. **Get the `catseye` tool on your computer.** It's `hub/catseye_cli.py` from this repo (Python plus the `cryptography` package, with `catseye_hub.py` next to it). Make the command with `alias catseye='python3 /path/to/hub/catseye_cli.py'` (more in `hub/README.md`).
1. **Set up a hub on a Raspberry Pi, a computer or a NAS.** Priority and the household PIN need one: a TV can act as the hub ("This TV is the hub" in Settings > Hub and sync), but that built-in hub doesn't do priority or preferred logins, and Settings says so. Install it with `hub/install.sh` from the newest release tag (see `hub/README.md`). A first install ends by printing a one-time **setup code**. Then pair the `catseye` tool on your computer: run `catseye_hub.py code --admin` on the hub and `catseye pair http://<hub address>:8765 <code>` on the computer.
2. **Set up the first TV with the setup code (1.38).** On a new TV the set-up guide does this: "No, there are more", then "Yes, join it". On the sign in screen it's **Use my home hub** (under "Have a hub already?"). Pick your hub if the TV found it, or type its address, then type the setup code. The TV joins the hub and signs in with the hub's logins. If the hub has no logins yet, the TV says so: sign in on the TV with your service, or add a login with `catseye logins add`.
3. **Make the household PIN on that TV.** For 60 minutes after it joins, and only while no PIN exists, Settings > Hub and sync > Streams on this TV shows **Make the household PIN** (4 to 8 digits, typed twice). The PIN is a household key, not a kids lock: anyone who knows it can add a TV, change the logins and make their TV the main TV. You can also make or change it from the computer with `catseye settings admin-pin`; `--off` removes it. Forgot it? Run `catseye_hub.py pin-reset` on the hub, then `catseye_hub.py code --setup` for a new setup code.
   - A TV's built-in hub has no household PIN, so any TV paired with it can add or change the household's logins. A household PIN needs a Raspberry Pi or computer hub.
4. **Join each other TV.** The easy way is from a TV that knows the PIN: Settings > Hub and sync > Streams on this TV, type the PIN, and choose **Add a TV**. It shows a code for one new TV, good for 10 minutes. On the new TV, choose Use my home hub and type that code. Other ways in:
   - `catseye_hub.py code` on the hub gives a code you type the same way, under Use my home hub.
   - `catseye invite --device-name "Living room"` on the computer. The next time Cats Eye opens on that TV it asks "Join your home hub?" and shows an approval code; run `catseye invite approve <code>` with the code the person at the TV reads out. The TV looks for an invite a few seconds after Cats Eye opens, while it isn't on a hub yet and isn't in the preview, and finds the hub on the home network (`--mdns`). On Android 17 it doesn't look by itself (1.50), because the system puts up a box asking to choose a device: join there with a code. "Not now" waits 7 days. The name has to match the TV's name.
   - A TV starts with the name set in Android's own settings (the device name). Change it in Streams on this TV ("This TV's name", then Save name) or on the TV's setup page. It's the name `catseye devices` and `devices priority` use. `catseye devices remove "Living room"` takes a TV off the hub.
   - Codes print with a space in the middle (like `0229 5344`). The TV and `catseye pair` ignore the space, so type it either way.
   - **Pairing limits.** Codes are 8 digits and work once, for 10 minutes. Twenty wrong guesses in an hour close pairing until you run `catseye_hub.py code` on the hub again (on a TV that is the hub, choose **New code** in Settings > Hub and sync). One address can have only 2 pairing tries going at a time, and a try that isn't finished within 2 minutes counts as a wrong guess.
5. **Add each login once.** On any TV go to Settings > Hub and sync > Streams on this TV, type the PIN, and use "Add a login" (name, server, username, password). The hub keeps it encrypted and every TV can use it; the password is never shown again. You can also do this from the computer with `catseye logins add`. The order of the list is the fallback order for a TV with no preference, and Move up changes it.
6. **Pick "This TV prefers" on each TV.** Same screen. Each TV tries its preferred login first, then the rest in household order. No PIN is needed for this.
7. **Turn on Priority TV for the main TV.** On the main TV, same screen: type the PIN and choose "Priority TV: On". From the computer it's `catseye devices priority "Living room" on`. A TV that joins a hub with no priority TV yet shows a tip once pointing here.

![Settings > Hub and sync > Streams on this TV, shown here with no hub: one login, no preference, and a note that there's nothing to give priority over](docs/screenshots/streams.png)

**When the hub is off, or a TV is away from home (1.50).** A TV that can't reach the hub plays on the login saved on it, if your TV service says that login is free. It says so once: "Can't reach your home hub. Playing with the login saved on this TV." If the login is in use you see "This login is being watched somewhere else" and **Try again**; the other screen isn't touched. If your service doesn't say how many are watching, the TV asks you first (**Play anyway**). A picture that's on when the hub goes stays on. Watching two games at once needs the hub.

**When every login is busy.** A TV that isn't priority can't start a stream until a login frees up, and says so ("Both streams are in use (Kitchen)."). When the priority TV starts something and every login is in use, the hub takes the stream most recently started on a TV that isn't priority. That TV stops and shows "Your stream moved to Living room." with "Both streams are in use." (or "All 3 streams are in use."). Its "Try again" button has focus: it asks the hub right away, then every 30 seconds while the screen is up, and picks up where it left off (the same channel, or the same spot in the movie). OK leaves the player. The priority TV starts as soon as the other TV lets go, usually within a few seconds, and never while the other TV may still be streaming. A priority TV never bumps another priority TV.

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
- The permissions, and what each one is for:
  - INTERNET: the TV service, the guide, artwork, scores and the home hub.
  - POST_NOTIFICATIONS: programme and game reminders when Cats Eye isn't on screen.
  - ACCESS_WIFI_STATE: the Playback doctor reads the Wi-Fi band and signal (no network names).
  - WAKE_LOCK, FOREGROUND_SERVICE and FOREGROUND_SERVICE_SPECIAL_USE: only for "This TV is the hub", so the hub stays reachable while the TV is off.
  - CHANGE_WIFI_MULTICAST_STATE: the setup page's short address (`catseye.local`) answers mDNS.
  - REQUEST_INSTALL_PACKAGES: in-app updates. Android still asks you to allow it once.
  - WRITE_EPG_DATA: the Play Next row on the TV's home screen. It writes only Cats Eye's own rows.
- Cleartext HTTP is allowed because many Xtream servers use plain http.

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

## Look around first (1.37, release and debug builds)
The made-up catalog (`app/src/main/.../preview/`), its art and logos (`app/src/main/assets/preview/`) and the two short clips (`app/src/main/res/raw/`) ship in the release app for the sign in screen's **Look around first** button. It's reachable only from that button: typing `demo` or `demo-public` as a server in a release build does nothing special. Preview runs in a process of its own, makes no network calls (every network path checks one gate, and the process refuses sockets), and its files and settings are wiped when you leave and at every start. A TV that is itself the home hub doesn't show the button: opening the preview restarts the app, which would take the hub off the network. `scripts/release.sh` checks the APK's assets against `docs/design/demo-art/preview-assets.sha256`, their metadata, and the code for debug-only names (`tools/preview_assets.py`).

## Demo and stress modes (debug builds only)
- Server `demo` loads an optional local catalog sample (not included in this repo) from the app's private storage: `files/demo/real-fixture.json`, copied there with `adb push` and `run-as`. The sample is never in this repo. Without it, a small made-up set loads instead.
- Server `demo-public` loads only made-up data (the preview catalog plus two debug test titles, `app/src/debug/.../PublicDemo.kt`), even when the catalog sample is on the device. Its poster and backdrop art is drawn by `docs/design/demo-art/make_demo_art.py`.
- Server `stress` builds large synthetic data: about 3,000 live channels, 8,000 movies, 2,500 series, and a 1,000-channel × 3-day XMLTV.
- No stream is ever contacted. Every title plays the bundled colour-bar clip.

## Preview in an Android TV emulator
- Image: `system-images;android-36;android-tv;arm64-v8a`. The AVD is `tv_1080p`.
- Make it once (Android Studio's command line tools):
  ```
  sdkmanager "system-images;android-36;android-tv;arm64-v8a"
  avdmanager create avd -n tv_1080p -k "system-images;android-36;android-tv;arm64-v8a" -d tv_1080p
  ```
- Start it with `emulator -avd tv_1080p -no-window -no-audio -port 5580`.
- Then run `adb -s emulator-5580 install -r app/build/outputs/apk/debug/app-debug.apk`. The debug build is the one with the `demo`, `demo-public` and `stress` servers. The release APK works in the emulator too, with Look around first.
- Always pass `-s emulator-5580` so adb can't touch any other device.

## Install on an Android TV device
- **Friends and family:** open the Downloader app on the TV, type the code `4360311` (or go to `anthonyproctor.github.io/apps`; the full address is https://anthonyproctor.github.io/apps), and choose Install. Allow Downloader to install unknown apps when Android asks. Or download `cats-eye.apk` from [the latest release](https://github.com/anthonyproctor/cats-eye/releases/latest).
- **From a computer:** turn on network debugging on the TV (Developer options), then run `adb connect <tv-ip>:5555`, accept the prompt on the TV, and run `adb install -r app-release.apk`.

Package name: `me.proctor.shieldplayer` (unchanged, so new builds install over old ones). The app shows on the Shield home screen as "Project Cats Eye", with the cat's-eye banner. The logo is an original vector drawn for this app (`docs/design/logo/make_logo.py` generates the icon, the banner and the PNG previews).

## Which devices work
As of December 2026:
- **Works:** Android TV and Google TV devices on Android 8 or later. It's tested on the NVIDIA Shield.
- **Should work:** Fire TV devices on Fire OS 7 or later (Fire OS 7 is Android 9). Fire OS 5 and 6 are too old: they're Android 5 and 7. Version 1.45.0 was installed on a real Fire TV Stick 4K (2nd gen, model AFTKM, Fire OS 8). The first Fire TV Stick 4K (model AFTMM) stays on Fire OS 6, so it can't run Cats Eye.
- **Doesn't work:** Fire TV sticks that run Amazon's Vega OS, because it doesn't run Android apps. The models reported to use it are Fire TV Stick 4K Select (2025), Fire TV Stick HD (2026) and Fire TV Stick 4K (2026). Roku, Apple TV, Samsung and LG TVs don't work either.

To check a Fire TV, open Settings > My Fire TV > About. It shows Fire OS or Vega, and the version.

## Use
Open Project Cats Eye. Move to the server field and press OK to type, then press the keyboard's Next key to go to Username and Password. Press Sign in. Or sign in from your phone or laptop: the screen shows a QR code and, beside it, a short address to type, like `http://<tv address>:<port>/s/` and 6 characters (1.38). Either one works once, for 5 minutes, from your home network only. Ten wrong tries close it. Capital or small letters both work, and O, I and L are read as 0, 1 and 1. Pick a channel from the rows and press OK. Up and Down change channel, and holding OK opens Options (Favorites is there). Back returns to the list.

## IMDb ratings
Cats Eye shows IMDb ratings from IMDb's non-commercial datasets ("Information courtesy of IMDb (https://www.imdb.com). Used with permission."). They are for personal, non-commercial use only. If you build or run your own copy, you must follow IMDb's non-commercial licence (https://developer.imdb.com/non-commercial-datasets/).
