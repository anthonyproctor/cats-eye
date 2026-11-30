# Design spec, round 2 (sports, movies, shows, guide)

Anthony's ask: "i mostly wathc sports - tv shows and movies", and "we can do better on the ux ui". The guide has its own spec, `guide-spec.md`.

## Sources I read, and what I took from each
1. **Apple HIG, Designing for tvOS.** [Page](https://developer.apple.com/design/human-interface-guidelines/designing-for-tvos), read through the JSON behind it, `developer.apple.com/tutorials/data/design/human-interface-guidelines/designing-for-tvos.json`.
   - Viewers sit "8 feet or more" away.
   - The page asks for "edge-to-edge artwork, subtle and fluid animations".
   - I took full-bleed backdrops on detail pages and a big artwork area above the browse rows.
2. **Apple HIG, Focus and selection.** [Page](https://developer.apple.com/design/human-interface-guidelines/focus-and-selection), via the same JSON route.
   - The focused item stands out "through elevation to the foreground, illumination, and animation".
   - "Unfocused items appear less prominent."
   - The page says to make sure a scaled-up item "doesn't crowd the surrounding interface", and to "Avoid changing focus without people's interaction". The one exception is when the focused item disappears, in which case focus moves to a nearby item.
   - I took a scale plus shadow plus brighter fill on focus, and dimmer unfocused text. Focus never jumps on its own except when its card disappears, for example after removing a favorite.
3. **Apple HIG, Typography.** [Page](https://developer.apple.com/design/human-interface-guidelines/typography), JSON route.
   - The tvOS text styles on the 1920 pt canvas: Title 1 76/96, Title 2 57/66, Title 3 48/56, Headline 38/46, Callout 31/38, Body 29/36, Caption 1 25/32, Caption 2 23/30.
   - Default size 29 pt, minimum 23 pt.
   - Our canvas is 960 dp, which is half of Apple's points. So Apple's Body is about 14.5 sp and Title 1 about 38 sp.
4. **Apple HIG, Layout.** [Page](https://developer.apple.com/design/human-interface-guidelines/layout), JSON route.
   - "Inset primary content 60 points from the top and bottom of the screen, and 80 points from the sides." That's 30 and 40 dp for us.
   - The grid table: 4 columns at 410 pt and 6 columns at 260 pt, with 40 pt horizontal gaps and at least 100 pt vertical.
   - "Include additional vertical spacing for titled rows."
   - "Keep partially hidden offscreen content the same width on each side."
5. **Netflix, new TV homepage (May 2025).**
   - Sources: the [Tudum announcement](https://www.netflix.com/tudum/articles/netflix-new-tv-layout) and [Engadget's write-up](https://www.engadget.com/entertainment/streaming/netflix-overhauls-its-tv-app-with-a-fresh-ui-and-responsive-recommendations-121511958.html).
   - Navigation is at the top and "always visible".
   - Tiles are "much larger".
   - "each tile includes more at-a-glance contextual details".
   - The synopsis, runtime and cast are visible before you press play.
   - I took a top tab bar (Home, Live, Movies, Shows, Guide), poster rows with no text under the art, a details area that follows focus, and small context badges (NEW, LIVE, S2:E4, progress).
6. **Plex's redesigned TV app.**
   - Sources: [PCWorld's review of the new Apple TV app](https://www.pcworld.com/article/2585755/im-a-plex-media-server-user-heres-what-i-think-of-plexs-new-apple-tv-app.html), plus [MacRumors](https://www.macrumors.com/2025/01/22/plex-previews-redesigned-apple-tv-app) and [TechCrunch](https://techcrunch.com/2024/11/22/plex-redesigns-its-app-to-look-more-like-a-streaming-service/) on the redesign.
   - Plex has a dedicated Live TV tab in the top bar, and title pages "use studio-provided artwork".
   - The reviewer disliked "iffy performance" and having to "scroll all the way back up" to switch libraries.
   - I took a Live tab and artwork-first detail pages, and three rules: keep performance first, keep the tab bar one Up press away (Back jumps to the tabs), and never trap the viewer deep in a list.
   - The plex.tv blog itself returned 403, so I didn't use it.

## Tokens (dp/sp on the 960 x 540 canvas)
- **Safe area:** 40 at the sides and 30 at the top and bottom, from the HIG's 80/60 pt. Backdrops still run edge to edge.
- **Grids** (HIG table at half scale):
  - Posters: 6 columns, 130 x 195 (2:3), 20 gaps.
  - Live cards: 4 columns, 205 x 115 (16:9), 20 gaps.
  - Episode cards: 3 columns, 280 x 158.
  - Rows are at least 50 apart, more for titled rows.
- **Type:** Title 1 38, Title 2 28, Title 3 24, Headline 20. Body is 20, never smaller. That's about 1.4 times Apple's 29 pt Body. It's a deliberate choice for a 1080p TV across a living room, and it costs some density. Debug-only text is 16.
- **Focus:**
  - Posters and cards scale 1.08 (Glass), 1.10 (Cinema) or 1.06 (Amber), with a soft shadow and a brighter fill.
  - Guide cells grow a fixed 8 dp on a spring.
  - Unfocused labels are muted.

## Screens
- **Top tab bar** on every browse screen: Home, Live, Movies, Shows, Guide, Search, Settings, clock. Back from any tab goes to Home, and Back on Home exits.
- **Billboard:** the top 40% of each browse screen shows the focused item. For a show that's the backdrop, title, meta and plot. For a movie it's a blurred, darkened poster wash with the poster and meta. For a channel it's the logo with the number, league, and now/next when the guide has it. The rows sit below.
- **Home, sports first:**
  - League rows NFL, NBA, NHL, MLB, UFC, PPV, ESPN+, then More Sports.
  - Then Continue Watching, which mixes movies and episodes with progress, then Favorites, New Releases and current shows.
  - Empty rows are hidden.
- **Movies and Shows:** Continue Watching, New Releases (newest added), then each category.
- **Detail pages:**
  - A full-bleed backdrop with a left scrim. The title, meta (year, rating, genre, runtime) and plot sit on the left.
  - The buttons are Play or Resume, plus Start over.
  - Series get season pills and an episode row with progress. Movies get a "More like this" row.
- **Hold OK** on any tile opens an options menu, and the billboard always shows the "Hold OK  Options" keycap. That's how favorites are discovered.
- **Adult categories** are hidden everywhere (Live, Guide, Search) until they're turned on in Settings behind a 4-digit PIN.
- **Connection limit:** the account allows one connection, so there are no muted live previews. A preview would block the real stream. Artwork stands in for them.
- **Missing guide data:** the guide never carries the app. Channels without data show a quiet "No guide information" bar, and the guide stays usable.

## Remote key map (round 4)
Live TV and movies/series use different players, so the D-pad never means two things in one place.

| Key | Live TV player | Movie / episode player |
|---|---|---|
| Up | Next channel (Channel Up too) | Show the bar. Paused with a cast row: into "In this episode" |
| Down | Previous channel (Channel Down too) | Movies: Audio & subtitles. Episodes: from the scrub bar, down to Previous episode / Next episode / Episodes, landing on Next episode when there is one (1.13); Down again slides up the Episodes tray |
| Left | Open the guide on this channel | Skip back 10 s. Held, the step grows to 30 s, then 60 s. The thumb moves first, and the seek happens when you let go. |
| Right | Last channel: flips back to the channel watched before (a Last or Previous key does the same) | Skip ahead, same steps as Left |
| Info | Show the info overlay | (none) |
| 0 to 9 | Type a channel number. It shows top right and tunes after a short pause (sooner at 4 digits). A missing number shows "No channel 123". | (none) |
| OK | Show or hide the overlay, or try again after an error | Play or pause, or try again after an error. While "Skip intro" is up: skip the intro |
| Hold OK | Options: Start over (archive channels), Last channel, Channel number (on-screen pad, since the Shield remote has no digits), Multiview, Favorite, Feeds (channels the provider carries more than once), Audio, Subtitles | Audio & subtitles |
| Menu / Captions | Options | Audio & subtitles |
| Back | Back to the list or guide | Back to the details page (position saved) |
| Play/Pause | Shows the overlay. With pause and rewind on (1.12): pauses and resumes live TV | Play or pause |
| Next / Previous track keys, Channel Up / Down | Next / previous channel (Channel keys) | Episodes (1.13): next or previous episode, from anywhere in the player, across seasons. A toast says when there's no next or previous one |
| Rewind / Fast-forward | Previous / next channel. With pause and rewind on (1.12): back / ahead 10 s instead | Skip back / ahead |
| Home | Live TV stops and the login lease is released (1.12); coming back retunes. With "Home key: small window" on, live TV goes into picture-in-picture instead | Leaves the app |

- Menus and the track picker open on the OK key-up, never under the finger, and they hold focus until Back.
- **Next episode:** a card appears near the end, focused on "Play now" with a 10 s countdown. When: at the file's Credits chapter if it has one, else at the point this show has taught (1.10), else 25 s before the end. Cancel lets the episode finish and stop.
- **Episode controls (round 8):** while an episode plays, the bar has a row under the scrub bar: Previous episode (hidden on the first), Next episode (hidden on the last) with a hint "Next: S1:E4 “Title”", and Episodes. Movies don't show it. Up goes back to the scrub bar.
- **Next episode (1.13 QA):** the queue is the whole show in order (seasons ascending; specials, season 0, play on their own), so a season's last episode has a Next, and the end card and autoplay carry on into the next season. Next episode is filled with the accent color, Down lands on it, and the bar's hint reads "▼ Next episode". While you're in the row the controls don't time out; when they do time out, focus goes back to the player, so no button looks focused while OK means Play or pause.
- **Episodes tray (round 8):** Down from that row (or the Episodes button) slides a tray up from the bottom while the video keeps playing above it, smaller and dimmed. Season selector on top, the season's episodes as cards (stills, numbers, titles, progress, a checkmark when watched, "Now playing"), then More like this. Left and Right move along a row, Up and Down between rows, OK plays the episode, Back (or Up from the top row) closes it.
- **Tracks:** English audio and subtitles off by default. The last pick is remembered by language, not by track number, and applied to the next title.
- **Back on Home:** Back on Home's tab bar asks "Leave Cats Eye?". Stay is focused.
- **Back and Menu per layout (1.13, recheck-1.8.1 N-H4 and N-L2; logic in `HomeNav.kt`, tested in `HomeNavTest`):**
  - Glass: Back from the rows jumps to the tab bar; Back on the bar goes Home, then asks to leave. Menu opens View.
  - Cinema and Hub: the same with the side menu in place of the tab bar.
  - Classic: the dashboard tiles are the menu, so Back on Classic's Home asks to leave.
  - Guide as Home: the grid has no tab bar. Back first returns the grid to "now". Back at "now", or Menu anywhere on the guide, opens the Home menu on the left: Guide (closes it), Live, Movies, Shows, Search, Settings, Layout (the layout list opens under it), Exit. Focus starts on Guide and stays in the menu. Back on the menu asks "Leave Cats Eye?"; Stay goes back to the grid.
- **Why Right for Last channel:** Up/Down zap, Left opens the guide, OK toggles the overlay, so Right was the one free D-pad direction. The overlay moved to Info and OK, which already showed it.

## Round 4: catch-up, number entry, last channel, multiview, My List
- **Catch-up.** Channels with `tv_archive=1` keep `tv_archive_duration` days. In the guide, past programmes inside that window carry a small accent ↺ and say "Replay available · OK to watch from the start". OK plays them in the movie player (scrub, skip and pause work the same). In the live player, Hold OK > Start over replays the current programme from its start.
- **Timeshift URLs.** Path form first: `{server}/timeshift/{user}/{pass}/{minutes}/{YYYY-MM-DD:HH-MM}/{stream_id}.ts`. If that fails, the query form once: `{server}/streaming/timeshift.php?username=&password=&stream=&start=&duration=`. The start is wall clock in the server's zone (`server_info.timezone`, saved at sign-in; UTC if missing). Known limit: in the repeated hour when clocks fall back, the label can't say which 1:30 it means.
- **Multiview.** 2 or 4 tiles, each its own player. OK picks which tile you hear. Hold OK opens the tile menu: Change channel, Full screen (and back), Sound from this tile. Before anything plays, the account limit is read (fresh `max_connections` and `active_cons`); if it's below the tile count, a note says "Your account allows 1 stream, so extra tiles may not play. Upgrade your plan for multiview." with Try anyway focused.
- **My List** holds movies and shows, kept apart from Favorite Channels, saved per account. Add or remove from the detail page button or from Hold OK on a poster. It appears as a row on Home, Movies and Shows.

## Errors (round 3)
| Signal | Message | Retry |
|---|---|---|
| `user_info.auth` is 0, or HTTP 401/403 from player_api | Wrong username or password | Edit sign-in |
| `user_info.status` is not Active | Your account isn't active (says expired, disabled...) | Try again |
| Playback 4xx while a fresh account check shows active connections at the limit (or a one-stream plan, or the check failed) | This account may be in use on another device | Try again |
| Connection refused, DNS, timeout or TLS failure | Can't reach your TV service | Try again |

The mapping lives in `Errors.kt` and is unit tested in `ErrorsTest`.

## Name and logo (round 3)
- **Names:** "Project Cats Eye" is the launcher label, and "Cats Eye" is used inside the app (sign-in, About, "Leave Cats Eye?"). The first tab is "Home" in every layout (1.13.1): in the top bar the cat's-eye logo sits beside "Home"; Classic's dashboard title and the Guide-as-Home menu title read "Home" too. Hub's sidebar keeps the brand (logo and "Cats Eye") as its title, so "Home" shows once there, as the first item.
- **Logo:** an original cat's eye. It's an almond eye with an amber iris, a vertical slit pupil, a soft gemstone-style band of light, and a blue-violet glow taken from the Glass palette. It's drawn as one vector (`docs/design/logo/make_logo.py`) and used for the adaptive launcher icon, the 320x180 TV banner (next to "Cats Eye"), the top bar and Settings > About.
- **Credit:** "A Doersam / Proctor Production" appears in Settings > About and quietly at the bottom of the sign-in screen, nowhere else.


## Round 5: typing on the TV
- **Keyboard.** A full-width panel at the bottom with a dim scrim. Header: field name, the text in large type with a caret (dots for passwords), and "Use system keyboard". Rows: shortcuts (`http://`, `.com`, `.net`, `:8080`, `:`, `/`), digits, three letter rows with `@ . -`, then `#+=`, `_`, space, backspace, Clear, Show (passwords) and Next/Done/Search. Keys are 46dp tall, 22sp. Shift once is one capital; twice is caps lock. Focus is trapped until Next, Done or Back, and reopening lands on the last key used. Hardware keys and remote digits type directly. Search shows the live match count in the header because the panel covers the results.
- **Phone sign-in.** QR plus the full URL under the form. Security: binds to the LAN IPv4 address only; random 128-bit token compared in constant time; single use; 5-minute expiry; private source addresses only (RFC 1918, link-local, ULA, loopback); 20 requests a minute per address; the session closes after 10 wrong tokens; bodies over 4 KB refused; no logging; stops when the sign-in screen goes away or the app goes to the background. A failed phone sign-in shows a fresh code. Responses send `Cache-Control: no-store`, `Referrer-Policy: no-referrer` and a strict CSP.


## Round 6: subtitles
- **Order of choice when a title starts:** remembered choice for this movie or show, else the household setting (Never / Always / Only foreign audio, default foreign). If on: an embedded track in the language, else a cached download for this title and language, else (auto-fetch on) search and download, else a note in the picker.
- **Ranking:** machine or AI translations last, "foreign parts only" files after full ones (first when forced subtitles are wanted), then file-hash match, trusted uploader, download count, and file id for a stable order. Results whose feature id points at another title are dropped.
- **Cache:** `files/subtitles/<m|e>_<item>_<lang>_<fileId>.srt`, plus a pointer per item and language; a sync-shifted copy is written to the cache folder and rebuilt from the original.
- **Quota:** counted per UTC day; the server's `remaining` wins when sent; HTTP 406 marks the day spent. Message: "Today's 100 subtitle downloads are used up. More after <local reset time>."
- **Login:** POST /login only when a username and password are set; the token is kept 23 hours and the returned base URL is used for later calls. A 401 on download asks for the login in Settings.
- **Sync:** online subtitles only; the file is re-timed and reloaded 0.7 s after the last press, so several presses cause one reload.
- **Live captions:** CEA-608 CC1 and CEA-708 service 1 declared on the TS extractor; off by default.

## 1.9: Game Companion (scores)
- **Data:** ESPN's public scoreboard and summary JSON, straight from the TV (no hub needed): `site.api.espn.com` only, https, no redirects, 2 MB body cap read through a counting stream, JSON depth 64, at most 120 events, strings cut per field, logos only from `*.espncdn.com`. Polled only while the chip, the panel or a Your Teams card is on screen and the app is in the foreground: 15 s with the panel open on a live game, 30 s otherwise, 5 minutes before kickoff, one request in flight per feed, backoff to 10 minutes. It's unofficial, so every field is optional and the panel says "Scores unavailable right now" rather than failing.
- **Matching:** a team in the channel name ("NFL DETROIT LIONS"), then the guide title ("Denver Broncos at Pittsburgh Steelers" or "DEN @ PIT"), else "Which game?". A league in the channel, list or title narrows the search. RedZone shows every NFL game. Names are cut to 200 characters and matched as whole words, never as a pattern built from data.
- **Chip:** on tune, top right under the clock (never on it), "DEN 7 · PIT 3 · 4:12 - 3rd" and "Hold OK → Game Companion", gone after 6 s.
- **Panel:** Hold OK > Game Companion. The video drops to 75% at top left and the panel takes the right quarter. Header: logos (not in Light mode), score, clock, down and distance with possession. Tabs (wrapping onto a second line rather than clipping): Score (last play, records, network, FINAL), Stats (side by side), Plays (newest first, scoring plays in the accent), Odds (ESPN's line, called "Puck line" for NHL and "Spread" otherwise, over/under, moneyline; information only). While the panel is open, the player's info bar, clock, error card, badges and notices keep to the left three quarters, out from under it. Right moves into the panel, Left at its edge goes back to the video, Back closes the panel and never leaves the game. Up and Down still zap while the video has focus.
- **Spoiler delay:** the panel shows what ESPN said N seconds ago (30 s by default, 0 to 120), set per channel with "Ahead? Slower" and "Behind? Faster" under the line "Panel delay N s. Panel ahead of the game, or behind it?" (10 s steps), remembered on this TV. Until a snapshot is that old it says so instead of showing anything ahead of the stream.
- **Settings > Game Companion:** Off / Score chip only (default) / Always for my teams / Always for any sports. Hold OK on a game also remembers that game's choice.
- **End of game:** FINAL stays up three minutes, then the panel closes itself. Home's Your Teams card shows the live score and clock, and the next game once one is final.
- **Bets and Fantasy** (Pi hub with `catseye-feeds` only, `docs/design/threat-1.9.md`): extra tabs appear only for a TV the admin allowed (`catseye feeds allow`). Bets lists his positions on this game (side, contracts, average and current price, the result once settled); Fantasy lists his players on these two teams with points and projection. Display only: nothing on them leads anywhere. Expired logins say "needs a fresh login on the Pi". A TV hub or no hub: the tabs stay hidden.

## Round 10 (1.10): player polish and Easter eggs
- **Skip Intro.** Only from chapter markers in the file (Matroska chapters). A chapter titled like an intro (Intro, Opening, Opening Credits, Title Sequence, Main Titles, Theme Song, or OP in capitals), 5 s to 4 min long, in the first half. "Skip intro" shows at the bottom right from its start until 1.5 s before its end; it doesn't take focus, OK presses it. No audio or picture detection, no learning.
- **Next-episode card timing.** Credits chapter first (Credits, End Credits, Ending, Outro, or ED in capitals, in the second half). Else learned per show: each time the viewer chooses Next episode or Play now within 6 min of the end, the time left is kept (last 5 per show, 200 shows); the median shows once there are two. Else 25 s. Always between 8 s and 6 min before the end. The countdown and the end-of-episode autoplay never teach.
- **Next episode button and Episodes tray** are the round 8 ones (1.8), unchanged.
- **In this episode.** Paused for a moment (1.2 s), the bar shows the cast from TMDB with headshots ("In this movie" for films): the episode's regulars and guest stars. Up from the player goes into the row; Left and Right move; Down or Back leaves. OK on a person opens a side panel with their titles that are in your library (TMDB id first, else the title with the year within one); OK on one opens its page. No TMDB key, no row (the demo has made-up generic people). Fetched once per title through the TMDB JSON cache (now bounded at 8 MB and 600 files); headshots use the shared image cache.
- **No scrub thumbnails or scene preview.**
- **Easter eggs**, all off in Light mode; none takes focus from anything or eats a key:
  - Hold OK on the credit line in Settings > About: end credits roll, made from the profile names and the optional Pets setting (About, kept on this TV). The demo and a household with no profiles show generic names. OK or Back ends it. The line itself still reads "A Doersam / Proctor Production".
  - Up Up Down Down Left Right Left Right on Home (within 1.5 s per press): one minute of cat mode. A paw bats the focused poster and a cat strolls along the bottom.
  - Searching "tears in rain": a 3 s amber and teal rain wash.
## 1.11: Where to watch
- Search has three sections: **In Cats Eye** (the usual rows), **On your apps** (titles on streaming apps installed on this TV; OK opens the app, or a chooser when several have it) and a dimmed **Elsewhere** (OK offers "Get the app"). Back closes the chooser.
- Movie and show pages have an **Also on** line under the buttons: installed apps as buttons, the rest by name, dimmed.
- Services come only from installed apps. Never in My List, no trending row. Region and "Open other apps" (per profile; off by default for a profile with a PIN) in Settings > Where to watch.
- Details, bounds and the deep-link table: `where-to-watch.md`.

## Round 12 (1.12): borrowed features, local part
- **Pause and rewind live TV** (Settings > Live TV, off by default, labelled experimental until pause and rewind are re-verified on a device). The recorder reconnects after any drop, a clean end of stream included, with waits of 1, 2, 4, 8, 16 then 30 s, at most 6 in a row without a healthy minute and 30 per tune; past that it gives up and the channel plays directly (1.13 QA, H5). One connection records the channel into a local buffer (256 MB to 2 GB, never more than a quarter of free space, files deleted oldest first past the cap, all deleted on channel change or exit). Keys while it's on: Play/Pause pauses, Rewind and Fast-forward move 10 s (they no longer zap). Hold OK adds Pause or Resume, Back 30 s, Ahead 30 s and Back to live. A badge at the top says "Paused" or how far behind live. A pause longer than the buffer restarts from the oldest moment kept.
- **Per channel** (Hold OK): Buffer (Normal, Fast start, Steady) and Decoder (Hardware, Software first). Both apply on the next tune.
- **Stream info** (Hold OK): resolution, codecs, bitrate, decoder, buffer, behind live. Never the address.
- **Picture-in-picture** (Hold OK, and optionally on Home during live TV). Not for a PIN-locked profile. When the app leaves the screen (Home, or the small window closes) the stream stops and the login lease is released; coming back retunes.
- **Reminders:** Remind me in the guide's programme dialog (future programmes) and Hold OK > Remind me (next programme). A prompt appears a minute before, focused on Watch now; at the start it switches unless "Not this time". When Cats Eye isn't on screen, a notification two minutes before opens it on that channel (tap only; see threat-1.12). At most 50.
- **Edit channels** (Settings > Live TV, or Hold OK > Edit this channel): hide, rename, move up or down, custom groups (shown first). On this device, per profile since 1.14 (1.12's per-account edits were copied into every profile on that account once); Reset all brings back the provider's list.
- **When Cats Eye opens:** Home or the last channel watched (Settings > Live TV).
- **Extra guide (network part, ships separately):** Settings > Guide > Add extra guide. An XMLTV address (http or https; Settings warns about http) that fills channels the provider's guide leaves empty, matched by guide id or by name, and gives logos to channels without one. The address is kept like a password (vault, never synced or logged) and shown as its host only. Downloads are capped (100 MB sent, 400 MB unzipped, 5 minutes, 3 checked redirects). Guide art and filled logos load only from public https names, checked on every redirect. A failed or empty download keeps the last good guide, for the provider's guide too.

## 1.14: Sports Now, Hide and show, What's new, guide filter
- **Sports Now** (its own entry in the top bar, side menu, Classic tiles and Guide-as-Home's menu; not on Home unless a profile turns on Settings > Hidden and new > "Sports Now on Home", off by default). One screen of every sports programme airing now across the visible lineup: a channel in a sports section (the provider's category name), or any channel whose guide files the programme under sports or whose title is a game ("NFL Football: Broncos at Chiefs" on a local station). A news channel's "Sports Tonight" stays out. Order: games with a followed team (Settings > Your Teams) first, then games in progress by start time, then other sports programming. ESPN's scoreboard (1.9, cached and backed off) adds a score and clock where a game matches. Chips by sport (All, NFL, NBA, NHL, MLB, College, Soccer, UFC & Boxing, Motorsport, Golf, Tennis, More sports), only for sports present. A second row, Starting soon, lists games in the next 60 minutes. OK tunes (Up and Down then zap through the row); Hold OK has Hide this section and Hide this channel. Worked out from the loaded guide on a 60 s tick only while the screen is open and the app is in front: candidate channels are found once per lineup and guide load, so a tick is one binary search per candidate. Works with no hub. Detection: `SportsNow.kt`, tested in `SportsNowTest`.
- **Guide categories.** The guide keeps each programme's first XMLTV `<category>` (an index into the title pool; cache format SPG3, so an older cache is fetched again once).
- **Hide and show** (per profile; synced when there's a hub, local otherwise). The old lineup fields stay in `p/<profile>/lineup/rules`, unchanged in shape; hidden sections, prefixes and one-off Shows live in their own record, `p/<profile>/lineup/hide`, which TVs on 1.13 or older never write, so an older TV saving its lineup can't wipe them (tested in `HidingTest`). Hold OK on a tile in a section's row (Hide this section), or on a section in the Rows list, the guide's Categories list or Classic's Live list, asks "Hide this section?" with Hide focused. Settings > Hidden and new > Hidden: hide whole countries or languages at once by the prefixes this lineup uses ("US|", "UK |", "AR -", "FR:"; two or more sections; a hidden prefix also hides sections added later), a checkbox list of every section with Hide selected and Show selected (for providers whose names have no prefix, like "FRENCH" or "GREEK"), and everything hidden with Show. Hidden sections and channels leave Home, the guide, lists, Favorites and Recently Watched rows, search, Sports Now, Your Teams and channel up/down. Search has "Show hidden results", off each time Search opens from Home. Adult sections stay behind the PIN either way. Rules: `Features.kt` (Lineup) and `Hiding.kt`, tested in `HidingTest`.
- **What's new.** Each profile remembers the sections (Live, Movies, Shows) and live channels it has seen, on this TV: 64-bit hashes, at most 5,000 sections and 60,000 channels, diffed once per catalog load (never on a timer). The first load after install only records. New ones get a NEW tag on the row title (and in the Rows list) or channel card for 7 days or until opened (playing a channel opens it and its section). A channel that arrives with a new section is listed under the section. Settings > Hidden and new > Recently added lists the last 7 days with dates (at most 400): OK opens, Hold OK hides; ones hidden (a new section under a hidden prefix, for example) are dimmed, never badged, with Show. Logic: `WhatsNew.kt`, tested in `WhatsNewTest`.
- **Guide filter.** All channels, Sports only (Sports Now's detection: a sports section, or a sports programme now or next) or Favorites, remembered per profile. A chip at the guide's top left (Up from the first channel to Now, then Left; Down returns to the grid) steps through them; Menu on the guide opens the same choice (on Guide-as-Home, Menu opens the Home menu, which has "Guide: <filter>"). Hidden sections and channels stay hidden in every filter. An empty filter says so, with Show all channels focused.

| Key (1.14) | Sports Now | Guide |
|---|---|---|
| OK | Tune the card's channel | Watch or programme details (unchanged); on the filter chip, the next filter |
| Hold OK | Options: Watch, Favorite, Hide this section, Hide this channel | On Categories' list: Hide this section |
| Menu | (none) | Filter: All channels, Sports only, Favorites (Guide-as-Home: the Home menu, with the filter in it) |
| Back | Home | As before (Back closes the filter menu first) |


## 1.15: picture quality
- **Match frame rate** (Settings > Picture: On by default, Off, or Movies and shows only). Once per stream, after it starts, the TV switches to the video's rate at the resolution it already runs: 23.976 or 24 for films, 25 or 50 for European feeds, 29.97, 30, 59.94 or 60 for US TV. The declared rate is used when the stream has one; otherwise a second of rendered frames is measured. Live 1080 or SD lines at 25 or 29.97 frames are treated as interlaced and shown at the field rate (50 or 59.94). Only modes the display lists are asked for, never a near miss (24 on a 23.976 mode). A channel change at the same rate never re-switches. The TV goes back to its own mode 2.5 s after the player closes (so a trip to the guide doesn't flap it) and at once when the app leaves the screen. The first switch in a run shows "Matching 23.976 Hz". Media3 also votes through `Surface.setFrameRate` (only where the switch is seamless).
- **Best feed.** Duplicates of one channel inside one section ("X FHD", "X HD", "X 4K", "X RAW", "X (Backup 2)") show as one entry, named without the tags. Grouping is conservative: numbers that are part of a name stay ("X 2" is its own channel), and so do numbered events: "#1", "(1)", "[01]", "FEED 1" and "LINK 1" name different games ("NHL #1" and "NHL #2" never merge; 1.16.2); only "BACKUP 2", "BKP 2", "ALT 2" or a number in a bracket beside a quality tag ("[FHD 2]") mark an alternate. Named brackets stay ("(East)"), and different countries never merge. Settings > Picture can show every feed again. **Hide this channel on a grouped entry hides the whole group** (every feed of it; 1.16.2), and Settings > Hidden lists it once, under the shared name, and shows every feed again together. When every feed is shown (grouping off) it hides just that feed. A favorite or a recent saved on any feed of a group counts for the group's entry (moved there once on upgrade).
- **Feeds (N)** in Hold OK on a channel tile and in the player's options: Automatic (the best known feed), each feed with its badge (4K, FHD, HD, SD) and what it showed (lines, rate, codec, bitrate, stalls), and Test feeds. A pick is remembered per channel and always wins.
- **Ranking:** measured feeds that never stalled, by lines, then bitrate; then feeds not measured yet in the provider's order; then feeds that stalled, fewest stalls per hour first. Quality is learned only while watching. Records are per account, at most 400 feeds and 200 picks, least recently seen evicted.
- **Test feeds** plays each feed for about 5 s, one at a time, on the login the player already holds: the previous feed is stopped and given a second to close before the next opens, so there is never a second connection. No background probing and no lineup scans. Back stops it and goes back to the best (or picked) feed; keys don't zap mid-test. Leaving the app (Home) stops it and plays nothing until the app is back in front (1.16.2). Every provider connection (live, timeshift recorder, feed test, movies and shows, multiview tiles, the guide preview) opens only through one stream slot taken with the login and given back with it (`StreamGate.kt`): once given back nothing can open on it, and the recorder never opens beside a feed read directly; a reconnect never starts during a test.

## 1.16: Expanded card (Prime-style)
The owner's ask: "i like how the show or movie in prime that i hover over expands the section a little and give more info and plays a little of what looks like a trailer".
- **When:** focus resting on a movie or show poster for 1.5 s (Home, Movies, Shows, My List rows; never channels or the Featured card). Every focus change restarts the wait, and nothing expands while a D-pad key is held or for 0.35 s after the last key, so skimming a row stays smooth on the 2017 Shield. Logic: `ExpandGate` in `CardExpand.kt`, tested in `CardExpandTest`.
- **What:** a 400 dp card floats over its neighbours and the row below (the row never reflows), kept inside the safe area. Top: a muted trailer; until it plays (or when there is none, it fails, previews are off, Fire TV or Light mode) the backdrop pans slowly (still in Light mode). Below: the title logo or title; ▶ Play, Resume S3 E1 or Resume 42 min; + My List / ✓ My List; Episodes (shows); the sound toggle once the trailer plays; badges (★ rating, year, seasons, New episode, content rating); a two-line summary.
- **Trailers:** TMDB's YouTube trailer through the YouTube embed, in the app's ONE WebView (`TrailerHost`), reused from card to card and shared with the detail page's preview. Collapsing stops it; pause, background, player start or leaving the screen destroys it. The 1.10 crash rule stays: if the app dies while a trailer starts, previews switch off on the next launch. Settings > "Trailer previews" controls both the detail page and the card (off by default, never on Fire TV or in Light mode). The provider's stream is never used for a preview.

| Key | Expanded card | Its buttons |
|---|---|---|
| Down | Into the buttons (Play focused) | Close, then down to the next row |
| Up | Close, move up as usual | Back to the card |
| Left / Right | Close, move to the neighbour | Along the buttons (they hold focus at the ends) |
| OK | Open the detail page (as before) | Press the button |
| Back | Close it | Back to the card |
| Hold OK | Options (as before) | (none) |

## 1.16: Streaming services (Made by, On it now, coverage, Top 10)
The owner chose "made by" (originals), then added "on it now" and coverage: "at some point id love to cut netflix if this goes well... lets make ours better".
- **Chips** at the top of Movies and Shows: All, then Netflix, Prime Video, Disney+, Max, Hulu, Apple TV+, Peacock, Paramount+, only the ones with matches on that tab. A title can be in several. Picking one shows the library's titles from that service: the category rows keep only matching titles (empty rows drop). Under the chips: **Originals** or **Everything on it** (remembered per profile), and **Top 10** under Netflix; the coverage line ("Your library has 1,240 of 3,100 Netflix titles (40%)", or "of the 2,000 most popular" when only the top part was checked); **Not in your library** (titles only, nothing plays; OK on one shows the 1.11 "Also on" line, Back closes); and the TMDB / JustWatch credit.
- **Data** (`Services.kt`, `ServiceSync.kt`, tested in `ServicesTest`): TMDB discover, popularity order. Originals: TV by network (Netflix 213, Prime Video 1024, Disney+ 2739, Max 49/3186/6783, Hulu 453, Apple TV+ 2552, Peacock 3353, Paramount+ 4330), 500 titles per list; movies by production company where TMDB has one (Netflix, Amazon, Max, Apple; accuracy notes in `Services.kt`: Apple good, Amazon includes theatrical, Netflix misses most films). Movies also come from Wikipedia's "List of ... original films" pages (owner's choice (b), `WikiOriginals.kt`, tested in `WikiOriginalsTest`), unioned with TMDB: every "List of Netflix original films (...)" year page (found weekly by prefix search), and the Amazon Prime Video, Disney+, HBO Max, Hulu, Apple TV, Peacock and Paramount+ pages. Title and year per table row (rowspans, footnotes, sort and sortname templates handled); the pages read are kept beside each list. On it now: `with_watch_providers` in the Where-to-watch region, flatrate, 2,000 per service and kind (TMDB's total kept for the coverage line). Matched locally by normalized title plus year within one; no year: only an unambiguous name. Never a lookup per library title.
- **Refresh:** weekly per list, on the TV (the hub has no TMDB records), single-flight, at most 120 requests a run a quarter second apart, back off 30 s to 10 min, unchanged lists only get their date touched, folder capped at 120 files and 4 MB.
- **Top 10 on Netflix this week** (`NetflixTop10.kt`, tested in `NetflixTop10Test`): Netflix's weekly country file from `www.netflix.com/tudum/top10/data/all-weeks-countries.tsv` (same-host redirects only), newest US week, TV seasons mapped to the show ("Season 2", "Limited Series" stripped). Only library titles, big rank numerals beside the cards, hidden under 3 matches. A Home row after Continue Watching (Settings > Streaming services, on by default) and a Top 10 view under the Netflix chip. Weekly, single-flight, only while idle (a browse screen, nothing playing; a player starting stops the download), streamed with a 60 MB cap and a 5-minute total limit; never stored whole. Each TV fetches its own (the hub has no record type for it).

## 1.16: IMDb ratings
- "IMDb 8.4" with IMDb's yellow tag on movie and show pages, the expanded card, and the 1.10 cast panel's "In your library" list. Not on poster cards (no room without crowding the art). Attribution in Settings > About and under the cast panel's list: "Information courtesy of IMDb (https://www.imdb.com). Used with permission."
- **Ids:** the IMDb id comes with the TMDB details call the app already makes (movies' imdb_id; shows get external_ids appended to the same request) or the provider's own imdb id, and is kept per library title (at most 5,000, oldest dropped).
- **Ratings:** `title.ratings.tsv.gz` from datasets.imdbws.com, weekly (a day after the last run when 25 or more new titles have ids), single-flight, only while idle, streamed and decompressed on the fly, keeping only known ids; the file is never stored. Each TV fetches its own (the hub has no record type for it). `Imdb.kt`, tested in `ImdbTest`.
- Personal, non-commercial use only, under IMDb's non-commercial licence (README, SECURITY.md).
