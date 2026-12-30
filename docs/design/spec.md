# Design spec, round 2 (sports, movies, shows, guide)

The owner's ask: "i mostly wathc sports - tv shows and movies", and "we can do better on the ux ui". The guide has its own spec, `guide-spec.md`.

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
- **Top tab bar** on every browse screen (1.22.2): Home, Movies, Shows, Live, then Search and the profile chip (Settings is in its menu); no clock. Guide and Sports Now are views inside Live. Back from the rows goes to the tab bar, Back on the bar goes Home, and Back on Home asks to leave.
- **Billboard:** the top 40% of each browse screen shows the focused item. For a show that's the backdrop, title, meta and plot. For a movie it's a blurred, darkened poster wash with the poster and meta. For a channel it's the logo with the number, league, and now/next when the guide has it. The rows sit below.
- **Home, sports first:**
  - League rows NFL, NBA, NHL, MLB, UFC, PPV, ESPN+, then More Sports.
  - Then Continue Watching, which mixes movies and episodes with progress, then Favorites, New Releases and current shows.
  - Empty rows are hidden.
- **Movies and Shows:** Continue Watching, Recently Added (Movies; Recently Updated on Shows; newest added), then each category. No two rows in one list share a name (gc-fix): an app row whose name equals a provider category gets " (all sections)", and provider rows with the same name are numbered (`RowNames`, tested in `RowNamesTest`).
- **Detail pages:**
  - A full-bleed backdrop with a left scrim. The title, meta (year, rating, genre, runtime) and plot sit on the left.
  - The buttons are Play or Resume, plus Start over.
  - Series get season pills and an episode row with progress. Movies get a "More like this" row.
- **Hold OK** on any tile opens an options menu. The billboard shows the "Hold OK  Options" keycap for the first three app starts (1.17: key hints then hide; Settings > Advanced > Remote key hints keeps them on or off). That's how favorites are discovered.
- **Adult categories** are hidden everywhere (Live, Guide, Search) until they're turned on in Settings behind a 4-digit PIN.
- **Connection limit:** the account allows one connection, so there are no muted live previews. A preview would block the real stream. Artwork stands in for them.
- **Missing guide data:** the guide never carries the app. Channels without data show a quiet "No guide information" bar, and the guide stays usable.

## Remote key map (round 4)
Live TV and movies/series use different players, so the D-pad never means two things in one place.

| Key | Live TV player | Movie / episode player |
|---|---|---|
| Up | Next channel (Channel Up too), within the list you tuned from; a one-channel list (Favorites with one favorite) surfs "All channels" by number instead (living room review #7). The banner names the list: "Favorites", "3 of 12" | Show the bar. Paused with a cast row: into "In this episode" |
| Down | Previous channel (Channel Down too) | Movies: Audio & subtitles. Episodes: from the scrub bar, down to Previous episode / Next episode / Episodes, landing on Next episode when there is one (1.13); Down again slides up the Episodes tray |
| Left | Open the guide on this channel | Skip back 10 s. Held, the step grows to 30 s, then 60 s. The thumb moves first, and the seek happens when you let go. |
| Right | Last channel: flips back to the channel watched before (a Last or Previous key does the same) | Skip ahead, same steps as Left |
| Info | Show the info overlay | (none) |
| 0 to 9 | Type a channel number. It shows top right and tunes 2.5 s after the last digit (0.5 s at 4 digits; OK tunes at once; living room review #6, 1.17). A missing number shows "No channel 123". | (none) |
| OK | Show or hide the overlay, or try again after an error | Play or pause, or try again after an error. While "Skip intro" is up: skip the intro |
| Hold OK | Options (1.17, a stable order so the same presses always do the same thing; living room review #10): Game Companion, Favorite, "Picture & sound…" and "Channel tools…", then only where they apply Start over (archive channels), Last channel and Remind me (a programme not yet started); then (channel volume, picture, audio delay, sleep timer) "Picture & sound…" holds channel volume, picture, audio delay and sleep timer; "Channel tools…" the channel number pad, Feeds, edit and report. 1.17 cuts: no Multiview or pause and rewind; stream info, picture in picture, buffer, decoder and Test feeds are in Settings > Advanced, then Audio and Captions. Values sit on a second line | Audio & subtitles |
| Menu / Captions | Options | Audio & subtitles |
| Back | Back to the list or guide | Back to the details page (position saved) |
| Play/Pause | Shows the overlay (live can't pause: pause and rewind was cut in 1.17) | Play or pause |
| Next / Previous track keys, Channel Up / Down | Next / previous channel (Channel keys) | Episodes (1.13): next or previous episode, from anywhere in the player, across seasons. A toast says when there's no next or previous one |
| Rewind / Fast-forward | Previous / next channel | Skip back / ahead |
| Home | Live TV stops and the login lease is released (1.12); coming back retunes. With Settings > Advanced > Picture in picture on, live TV goes into picture-in-picture instead | Leaves the app |

- Menus and the track picker open on the OK key-up, never under the finger, and they hold focus until Back.
- **Next episode:** a card appears near the end, focused on "Play now" with a 10 s countdown. When: at the file's Credits chapter if it has one, else at the point this show has taught (1.10), else 25 s before the end. Cancel lets the episode finish and stop.
- **Episode controls (round 8):** while an episode plays, the bar has a row under the scrub bar: Previous episode (hidden on the first), Next episode (hidden on the last) with a hint "Next: S1:E4 “Title”", and Episodes. Movies don't show it. Up goes back to the scrub bar.
- **Next episode (1.13 QA):** the queue is the whole show in order (seasons ascending; specials, season 0, play on their own), so a season's last episode has a Next, and the end card and autoplay carry on into the next season. Next episode is filled with the accent color, Down lands on it, and the bar's hint reads "▼ Next episode". While you're in the row the controls don't time out; when they do time out, focus goes back to the player, so no button looks focused while OK means Play or pause.
- **Episodes tray (round 8):** Down from that row (or the Episodes button) slides a tray up from the bottom while the video keeps playing above it, smaller and dimmed. Season selector on top, the season's episodes as cards (stills, numbers, titles, progress, a checkmark when watched, "Now playing"), then More like this. Left and Right move along a row, Up and Down between rows, OK plays the episode, Back (or Up from the top row) closes it.
- **Tracks:** English audio and subtitles off by default. The last pick is remembered by language, not by track number, and applied to the next title.
- **Back on Home:** Back on Home's tab bar asks "Leave Cats Eye?". Stay is focused.
- **Back and Menu per layout (1.13, recheck-1.8.1 N-H4 and N-L2; logic in `HomeNav.kt`, tested in `HomeNavTest`):**
  - A Look: Back from the rows jumps to the nav (tabs, pills or the rail); Back on it goes Home, then asks to leave. Menu opens View. (1.17 cut Glass, Cinema, Hub and Classic.)
  - Guide as Home: the grid has no tab bar. Back first returns the grid to "now". Back at "now", or Menu anywhere on the guide, opens the Home menu on the left: Guide (closes it), Live, Movies, Shows, Search, Settings, Layout (the layout list opens under it), Exit. Focus starts on Guide and stays in the menu. Back on the menu asks "Leave Cats Eye?"; Stay goes back to the grid.
- **Why Right for Last channel:** Up/Down zap, Left opens the guide, OK toggles the overlay, so Right was the one free D-pad direction. The overlay moved to Info and OK, which already showed it.

## Round 4: catch-up, number entry, last channel, multiview, My List
- **Catch-up.** Channels with `tv_archive=1` keep `tv_archive_duration` days. In the guide, past programmes inside that window carry a small accent ↺ and say "Replay available · OK to watch from the start". OK plays them in the movie player (scrub, skip and pause work the same). In the live player, Hold OK > Start over replays the current programme from its start.
- **Timeshift URLs.** Path form first: `{server}/timeshift/{user}/{pass}/{minutes}/{YYYY-MM-DD:HH-MM}/{stream_id}.ts`. If that fails, the query form once: `{server}/streaming/timeshift.php?username=&password=&stream=&start=&duration=`. The start is wall clock in the server's zone (`server_info.timezone`, saved at sign-in; UTC if missing). Known limit: in the repeated hour when clocks fall back, the label can't say which 1:30 it means.
- **Multiview** (cut in 1.17, owner: "cut all that you see fit"; the notes below are history). 2 or 4 tiles, each its own player. OK picks which tile you hear. Hold OK opens the tile menu: Change channel, Full screen (and back), Sound from this tile. Before anything plays, the account limit is read (fresh `max_connections` and `active_cons`); if it's below the tile count, a note says "Your account allows 1 stream, so extra tiles may not play. Upgrade your plan for multiview." with Try anyway focused.
- **My List** holds movies and shows, kept apart from Favorite Channels, saved per account. Add or remove from the detail page button or from Hold OK on a poster. It appears as a row on Home, Movies and Shows.

## Errors (round 3)
| Signal | Message | Retry |
|---|---|---|
| `user_info.auth` is 0, or HTTP 401/403 from player_api | Wrong username or password | Edit sign-in |
| `user_info.status` is not Active | Your account isn't active (says expired, disabled...) | Try again |
| Playback 4xx while a fresh account check shows active connections at the limit (or a one-stream plan, or the check failed) | This account may be in use on another device | Try again |
| Connection refused, DNS, timeout or TLS failure | Can't reach your TV service | Try again |
| Movie or episode: HTTP 416, after the quiet tries (1.49.1) | This isn't playing right now | Try again |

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
- **Login:** POST /login only when a username and password are set; the token is kept 23 hours and the returned base URL is used for later calls. A 401 on download asks for the login in Settings. Without a login it's asked for once more after 2.5 s first (1.47): a real Fire TV Stick's first download got a 401 and the same request worked seconds later. Never for a 403, a 406 or a used-up quota; only a file that arrived counts as a download.
- **Sync:** online subtitles only; the file is re-timed and reloaded 0.7 s after the last press, so several presses cause one reload.
- **Live captions:** CEA-608 CC1 and CEA-708 service 1 declared on the TS extractor; off by default.

## 1.9: Game Companion (scores)
- **Data:** ESPN's public scoreboard and summary JSON, straight from the TV (no hub needed): `site.api.espn.com` only, https, no redirects, 2 MB body cap read through a counting stream, JSON depth 64, at most 120 events, strings cut per field, logos only from `*.espncdn.com`. Polled only while the chip, the panel or a Your Teams card is on screen and the app is in the foreground: 15 s with the panel open on a live game, 30 s otherwise, 5 minutes before kickoff, one request in flight per feed, backoff to 10 minutes. It's unofficial, so every field is optional and the panel says "Scores unavailable right now" rather than failing.
- **Matching:** a team in the channel name ("NFL DETROIT LIONS"), then the guide title ("Denver Broncos at Pittsburgh Steelers" or "DEN @ PIT"), else "Which game?". A league in the channel, list or title narrows the search. RedZone shows every NFL game. Names are cut to 200 characters and matched as whole words, never as a pattern built from data.
- **Chip:** on tune, top right under the clock (never on it), "DEN 7 · PIT 3 · 4:12 - 3rd" and "Hold OK → Game Companion", gone after 6 s.
- **Panel:** Hold OK > Game Companion. The video drops to 75% at top left and the panel takes the right quarter. Header: logos (not in Light mode), score, clock, down and distance with possession. Tabs (wrapping onto a second line rather than clipping): Score (last play, records, network, FINAL), Stats (side by side), Plays (newest first, scoring plays in the accent), Odds (ESPN's line, called "Puck line" for NHL and "Spread" otherwise, over/under, moneyline; information only). While the panel is open, the player's info bar, clock, error card, badges and notices keep to the left three quarters, out from under it. Right moves into the panel, Left at its edge goes back to the video, Back closes the panel and never leaves the game. Up and Down still zap while the video has focus.
- **Spoiler delay:** the panel shows what ESPN said N seconds ago (30 s by default, 0 to 120), set per channel with "Ahead? Slower" and "Behind? Faster" under the line "Panel delay N s. Panel ahead of the game, or behind it?" (10 s steps), remembered on this TV. Until a snapshot is that old it says so instead of showing anything ahead of the stream.
- **Settings > Game Companion:** Off / Score chip only (default) / Always for my teams / Always for any sports. Hold OK on a game also remembers that game's choice.
- **End of game:** FINAL stays up three minutes, then the panel closes itself. Home's Your Teams card shows the live score and clock, and the next game once one is final (1.49.2: as that channel's picture has them, see "1.49.2").
- **Bets and Fantasy** (Pi hub with `catseye-feeds` only, `docs/design/threat-1.9.md`; Bets cut from the TV in gc-fix, the hub feed is left unused): extra tabs appear only for a TV the admin allowed (`catseye feeds allow`). Bets lists their positions on this game (side, contracts, average and current price, the result once settled); Fantasy lists their players on these two teams with points and projection. Display only: nothing on them leads anywhere. Expired logins say "needs a fresh login on the Pi". A TV hub or no hub: the tabs stay hidden.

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
- Search has three sections: **In Cats Eye** (the usual rows), **On your apps** (titles on streaming apps installed on this TV; OK opens the app, or a chooser when several have it) (1.17 cuts: the dimmed **Elsewhere** section and "Get the app" are gone; nothing opens an app store). Back closes the chooser.
- Movie and show pages have an **Also on** line under the buttons: installed apps as buttons, the rest by name, dimmed.
- Services come only from installed apps. Never in My List, no trending row. Region and "Open other apps" (per profile; off by default for a profile with a PIN) in Settings > Where to watch.
- Details, bounds and the deep-link table: `where-to-watch.md`.

## Round 12 (1.12): borrowed features, local part
- **Pause and rewind live TV** (cut in 1.17 with its code, settings and tests; the old "timeshift" keys are ignored. History: Settings > Live TV, off by default, labelled experimental until pause and rewind are re-verified on a device). The recorder reconnects after any drop, a clean end of stream included, with waits of 1, 2, 4, 8, 16 then 30 s, at most 6 in a row without a healthy minute and 30 per tune; past that it gives up and the channel plays directly (1.13 QA, H5). One connection records the channel into a local buffer (256 MB to 2 GB, never more than a quarter of free space, files deleted oldest first past the cap, all deleted on channel change or exit). Keys while it's on: Play/Pause pauses, Rewind and Fast-forward move 10 s (they no longer zap). Hold OK adds Pause or Resume, Back 30 s, Ahead 30 s and Back to live. A badge at the top says "Paused" or how far behind live. A pause longer than the buffer restarts from the oldest moment kept.
- **Per channel** (Settings > Advanced > Player tools, for the last channel watched, 1.17; was Hold OK): Buffer (Normal, Fast start, Steady) and Decoder (Hardware, Software first). Both apply on the next tune.
- **Stream info** (Settings > Advanced > Player tools: on or off for live TV, 1.17; was Hold OK): resolution, codecs, bitrate, decoder, buffer. Never the address.
- **Picture-in-picture** (Settings > Advanced > Player tools: the Home key during live TV keeps a small window, 1.17; the Hold OK entry is gone). Not for a PIN-locked profile. When the app leaves the screen (Home, or the small window closes) the stream stops and the login lease is released; coming back retunes.
- **Reminders:** Remind me in the guide's programme dialog (future programmes) and Hold OK > Remind me (next programme). A prompt appears a minute before, focused on Watch now; at the start it switches unless "Not this time". When Cats Eye isn't on screen, a notification two minutes before opens it on that channel (tap only; see threat-1.12). At most 50.
- **Edit channels** (Settings > Live TV, or Hold OK > Edit this channel): hide, rename, move up or down, custom groups (shown first). On this device, per profile since 1.14 (1.12's per-account edits were copied into every profile on that account once); Reset all brings back the provider's list.
- **When Cats Eye opens:** Home or the last channel watched (Settings > Live TV).
- **Extra guide (network part, ships separately):** Settings > Guide > Add extra guide. An XMLTV address (http or https; Settings warns about http) that fills channels the provider's guide leaves empty, matched by guide id or by name, and gives logos to channels without one. The address is kept like a password (vault, never synced or logged) and shown as its host only. Downloads are capped (100 MB sent, 400 MB unzipped, 5 minutes, 3 checked redirects). Guide art and filled logos load only from public https names, checked on every redirect. A failed or empty download keeps the last good guide, for the provider's guide too.

## 1.14: Sports Now, Hide and show, What's new, guide filter
- **Sports Now** (1.22.2: a view of Live, through its Sports switch and the "All sports now" card that ends each sports row, and Guide-as-Home's menu; Back returns where it was opened from; not on Home unless a profile turns on Settings > Hidden and new > "Sports Now on Home", off by default). One screen of every sports programme airing now across the visible lineup: a channel in a sports section (the provider's category name), or any channel whose guide files the programme under sports or whose title is a game ("NFL Football: Broncos at Chiefs" on a local station). A news channel's "Sports Tonight" stays out. Order: games with a followed team (Settings > Your Teams) first, then games in progress by start time, then other sports programming. ESPN's scoreboard (1.9, cached and backed off) adds a score and clock where a game matches. Chips by sport (All, NFL, NBA, NHL, MLB, College, Soccer, UFC & Boxing, Motorsport, Golf, Tennis, More sports), only for sports present. A second row, Starting soon, lists games in the next 60 minutes. OK tunes (Up and Down then zap through the row); Hold OK has Hide this section and Hide this channel. Worked out from the loaded guide on a 60 s tick only while the screen is open and the app is in front: candidate channels are found once per lineup and guide load, so a tick is one binary search per candidate. Works with no hub. Detection: `SportsNow.kt`, tested in `SportsNowTest`.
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
- **Match frame rate** (Settings > Picture: Off by default since 1.22.1, On, or Movies and shows only). Once per stream, after it starts, the TV switches to the video's rate at the resolution it already runs: 23.976 or 24 for films, 25 or 50 for European feeds, 29.97, 30, 59.94 or 60 for US TV. The declared rate is used when the stream has one; otherwise a second of rendered frames is measured. Live 1080 or SD lines at 25 or 29.97 frames are treated as interlaced and shown at the field rate (50 or 59.94). Only modes the display lists are asked for, never a near miss (24 on a 23.976 mode). A channel change at the same rate never re-switches. The TV goes back to its own mode 2.5 s after the player closes (so a trip to the guide doesn't flap it) and at once when the app leaves the screen. The first switch in a run shows "Matching 23.976 Hz". Media3 also votes through `Surface.setFrameRate` (only where the switch is seamless).
- **Best feed.** Duplicates of one channel inside one section ("X FHD", "X HD", "X 4K", "X RAW", "X (Backup 2)") show as one entry, named without the tags. Grouping is conservative: numbers that are part of a name stay ("X 2" is its own channel), and so do numbered events: "#1", "(1)", "[01]", "FEED 1" and "LINK 1" name different games ("NHL #1" and "NHL #2" never merge; 1.16.2); only "BACKUP 2", "BKP 2", "ALT 2" or a number in a bracket beside a quality tag ("[FHD 2]") mark an alternate. Named brackets stay ("(East)"), and different countries never merge. Settings > Picture can show every feed again. **Hide this channel on a grouped entry hides the whole group** (every feed of it; 1.16.2), and Settings > Hidden lists it once, under the shared name, and shows every feed again together. When every feed is shown (grouping off) it hides just that feed. A favorite or a recent saved on any feed of a group counts for the group's entry (moved there once on upgrade).
- **Feeds (N)** in Hold OK on a channel tile and in the player's options: Automatic (the best known feed), each feed with its badge (4K, FHD, HD, SD) and what it showed (lines, rate, codec, bitrate, stalls). Test feeds moved to Settings > Advanced > Player tools (1.17), for the last channel watched; it opens the player and runs there. A pick is remembered per channel and always wins.
- **Ranking:** measured feeds that never stalled, by lines, then bitrate; then feeds not measured yet in the provider's order; then feeds that stalled, fewest stalls per hour first. Quality is learned only while watching. Records are per account, at most 400 feeds and 200 picks, least recently seen evicted.
- **Test feeds** plays each feed for about 5 s, one at a time, on the login the player already holds: the previous feed is stopped and given a second to close before the next opens, so there is never a second connection. No background probing and no lineup scans. Back stops it and goes back to the best (or picked) feed; keys don't zap mid-test. Leaving the app (Home) stops it and plays nothing until the app is back in front (1.16.2). Every provider connection (live, feed test, movies and shows, the guide preview) opens only through one stream slot taken with the login and given back with it (`StreamGate.kt`): once given back nothing can open on it, and a second user never opens beside the first; a reconnect never starts during a test.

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
- **Chips** at the top of Movies and Shows: All, then Netflix, Prime Video, Disney+, Max, Hulu, Apple TV+, Peacock, Paramount+, only the ones with matches on that tab. A title can be in several. Picking one shows the library's titles from that service: the category rows keep only matching titles (empty rows drop). Under the chips: **Originals** or **Everything on it** (remembered per profile), and **Top 10** under Netflix; 1.17 cuts: the coverage line ("Your library has 1,240 of 3,100 Netflix titles (40%)", or "of the 2,000 most popular" when only the top part was checked) and **Not in your library** (titles only, nothing plays; OK on one shows the 1.11 "Also on" line, Back closes) moved to Settings > Advanced > Library coverage.
- **Data** (`Services.kt`, `ServiceSync.kt`, tested in `ServicesTest`): TMDB discover, popularity order. Originals: TV by network (Netflix 213, Prime Video 1024, Disney+ 2739, Max 49/3186/6783, Hulu 453, Apple TV+ 2552, Peacock 3353, Paramount+ 4330), 500 titles per list; movies by production company where TMDB has one (Netflix, Amazon, Max, Apple; accuracy notes in `Services.kt`: Apple good, Amazon includes theatrical, Netflix misses most films). Movies also come from Wikipedia's "List of ... original films" pages (owner's choice (b), `WikiOriginals.kt`, tested in `WikiOriginalsTest`), unioned with TMDB: every "List of Netflix original films (...)" year page (found weekly by prefix search), and the Amazon Prime Video, Disney+, HBO Max, Hulu, Apple TV, Peacock and Paramount+ pages. Title and year per table row (rowspans, footnotes, sort and sortname templates handled); the pages read are kept beside each list. On it now: `with_watch_providers` in the Where-to-watch region, flatrate, 2,000 per service and kind (TMDB's total kept for the coverage line). Matched locally by normalized title plus year within one; no year: only an unambiguous name. Never a lookup per library title.
- **Refresh:** weekly per list, on the TV (the hub has no TMDB records), single-flight, at most 120 requests a run a quarter second apart, back off 30 s to 10 min, unchanged lists only get their date touched, folder capped at 120 files and 4 MB.
- **Top 10 on Netflix this week** (`NetflixTop10.kt`, tested in `NetflixTop10Test`): Netflix's weekly country file from `www.netflix.com/tudum/top10/data/all-weeks-countries.tsv` (same-host redirects only), newest US week, TV seasons mapped to the show ("Season 2", "Limited Series" stripped). Only library titles, big rank numerals beside the cards, hidden under 3 matches. A Home row after Continue Watching (Settings > Streaming services, on by default) and a Top 10 view under the Netflix chip. Weekly, single-flight, only while idle (a browse screen, nothing playing; a player starting stops the download), streamed with a 60 MB cap and a 5-minute total limit; never stored whole. Each TV fetches its own (the hub has no record type for it).

## 1.16: IMDb ratings
- "IMDb 8.4" with IMDb's yellow tag on movie and show pages, the expanded card, and the 1.10 cast panel's "In your library" list. Not on poster cards (no room without crowding the art). Attribution in Settings > About and under the cast panel's list: "Information courtesy of IMDb (https://www.imdb.com). Used with permission."
- **Ids:** the IMDb id comes with the TMDB details call the app already makes (movies' imdb_id; shows get external_ids appended to the same request) or the provider's own imdb id, and is kept per library title (at most 5,000, oldest dropped).
- **Ratings:** `title.ratings.tsv.gz` from datasets.imdbws.com, weekly (a day after the last run when 25 or more new titles have ids), single-flight, only while idle, streamed and decompressed on the fly, keeping only known ids; the file is never stored. Each TV fetches its own (the hub has no record type for it). `Imdb.kt`, tested in `ImdbTest`.
- Personal, non-commercial use only, under IMDb's non-commercial licence (README, SECURITY.md).

## 1.17: Looks
Three visual designs over one app, chosen per profile in **Settings > Appearance** with an accent: **Cinematic**
(default for new installs, amber), **Clean pills** (teal) and **Library rail** (purple), plus Rose. Each is a thin
shell (nav, Home hero, show page); everything else is shared. Details, the rule for new features and the migration:
`looks.md`.
- **Home:** Guide as Home is a Home choice in every Look. The classic layouts (Glass, Cinema, Hub, Classic) are cut
  (1.17): anyone on one (a stored Cinema, Hub or Classic, a Glass chosen in 1.17, or the old Glass default kept by a
  Cinema or Amber theme) moves to Cinematic with its default accent, once; Guide is kept; anything else is the Look.
- **Browse keys (all layouts):** OK on Continue Watching, Featured, the Home hero and New Episodes plays straight away
  (a movie or the show's last episode from where it stopped, or the first new episode); Hold OK > Details opens the
  page. Elsewhere OK opens the page as before. Menu opens View options, with "Jump to a row" first (the floating Rows
  and View buttons, row counts and the pin emoji are gone; a pinned row shows a small pin). Left at the start of a row
  goes into the rail in Library rail; elsewhere it stays put (1.22.2: it no longer opens the row jump list).
- **Hero:** Up from the first row reaches the hero's Play button; Down from it goes to the rows, and the hero scrolls
  away. It rotates every 12 s through up to five featured items, only after the remote has been idle for 10 s, never in
  Light mode, and never while one of its buttons has focus (so OK always acts on the title on screen).
- **Show page:** the primary pill (Resume with time left when an episode is partly watched, else Play new, else Play), Trailer, My List, and "⋯" for Mark season
  or whole show watched. Menu on an episode still marks it watched or unwatched. The focused episode's synopsis shows
  in two lines.
- **Player:** the bar always shows "38 min left · Ends 10:42 PM" with room reserved, the progress bar is thin with a
  small gap at each chapter the file carries, the title and clock sit as plain text over the scrim, and the next
  episode card shows the next episode's still with a countdown that fills Play now. The controls hide 5 s after the
  last press; any key brings them back.
- **Type:** nothing is smaller than 16 sp (card meta 18).
- **Search:** the keyboard's top row has URL keys only for addresses, usernames and passwords (Search and names get
  everyday punctuation), counts say "1 channel", and Search no longer asks for a TMDB key.

## 1.17: size and look targets (written before building; the checker measures against them)
Owner: the 1.16 expanded card was "way too big" (400 to 480 dp wide, 421 dp tall on a 960 x 540 dp screen) and a
web pattern. 1.17 removes it everywhere and uses TV patterns, one per Look. Targets, on the 960 x 540 dp canvas:
- **Home hero:** at most 55% of the screen height (297 dp, the nav included). Tiles never change size in Cinematic
  and Library rail.
- **Clean pills widened card:** the focused poster widens to at most 2.1 times the poster width (here 2.0: 260 dp for
  a 130 dp poster), the same height as the row. The row moves over to make room; nothing overlaps or floats.
- **Overlays on browse screens:** nothing floating over a browse screen (cards, previews, badges, panels that don't
  take over the screen) covers more than 35% of it. Modal menus and dialogs, which dim the screen and own the
  remote until closed, are not browse overlays.
- **Text:** nothing smaller than 16 sp (card meta 18).
- **Focus-follow timing:** the hero changes to the focused title after the remote rests about 300 ms, never while a
  D-pad key is held; a muted trailer may start in the hero after about 1.5 s of rest (Settings > Appearance > Play
  trailers when browsing; never on Fire TV or in Light mode), cross-fading from the backdrop. Focus leaving stops it.
- **Patterns:** Cinematic is Prime Video's TV pattern (the hero follows focus, tiles stay put). Clean pills is
  Netflix's TV pattern (the focused poster widens into a landscape card with the title, S:E chip and one line).
  Library rail keeps a plain focus outline while its inset hero card follows focus.
- Everything the old card offered stays reachable: Resume or Play, My List and Episodes or Details from the hero,
  IMDb in the hero's meta, cast on the detail page.

## 1.17: Stream priority (Settings > Hub and sync > Streams on this TV, and "Stream moved")
Owner: "which one does it prioritize... Kels is watching on the main floor tv". Protocol and edge cases:
`docs/hub-protocol.md` "Leases". Defaults: no TV is priority, and every TV has no preferred login.
- **Stream moved screen** (size and look targets, written before building; `StreamShotsTest` measures them):
  - Full screen and opaque (the theme's solid background): playback has stopped, so nothing shows behind it.
  - One column, at most 720 dp wide, centred on the 960 x 540 dp canvas.
  - Title "Your stream moved to <TV name>." at 28 sp (Title 2); the line under it "Both streams are in use." (or "The
    stream is in use." / "All N streams are in use.", so no pool size is assumed) at 20 sp. Nothing under 16 sp.
  - Two buttons, "Try again" (primary, accent filled) and "OK". **"Try again" has focus** when the screen appears, with
    the standard focus scale (1.06) and contrast. Back is OK.
  - "Try again" asks the hub at once, then every 30 s while the screen is up ("Waiting..."), and resumes where it
    left off (the channel, or the movie position). OK leaves the player.
  - Timing: the screen appears within about 2 s of the priority TV asking (the 2 s playing heartbeat), and the
    priority TV starts once this TV has released the login (about 2 to 4 s after it asked, plus a claim retry of
    0.5 s). If the bumped TV is a 1.16 TV or can't be reached, the priority TV waits for that TV's lease deadline
    (at most about 50 s) and gives up after 60 s; it never starts while the other TV may still be streaming.
- **Streams on this TV** (under Hub and sync, after the hub items): "This TV prefers:" pills, one per login by label and host only
  (never a password or address), plus "No preference"; "Now:" who's on which login ("Garage Shield is using KTV
  viewer2"); "Priority TV: on/off" behind the household admin PIN (the hub checks it); the household's
  logins in order with Move up, Rename and Remove, and Add (name, server, username, password; the password is never
  shown again). Only the admin creates or changes the PIN (`catseye settings admin-pin`); a TV only enters it, and without one set the TV says so and priority is set from the CLI (release lead, 1.17). With no hub:
  this TV's own logins and the preferred one, no priority. With the built-in hub: a line saying priority needs a Pi hub.
- **Tip:** once, after a TV joins a hub where no TV is priority yet, a toast: "Is this the main TV? Settings > Hub and sync >
  Streams on this TV."

## 1.17: Volume leveling (Settings > Audio)
Owner: Netflix at the same TV volume is much louder than IPTV. **Volume leveling** (on by default) runs Android's
DynamicsProcessing on the player's audio session (API 28+; the Shield is 30): a gentle compressor (2:1 above
-24 dBFS) with makeup gain, then a brick-wall limiter at -1 dBFS so nothing clips. **Boost:** Off (+0 dB), Normal
(+6, the default) or Loud (+9). Without DynamicsProcessing, LoudnessEnhancer raises and the player's volume lowers.
- **Volume for this channel** (live player, Hold OK > Picture & sound): -6 to +6 dB in 3 dB steps, per profile and
  per channel group (a grouped channel's feeds share it), stacked on leveling. Movies and episodes get leveling only.
- **Passthrough:** when audio goes to a receiver as a bitstream (AC3, E-AC3, DTS, TrueHD) the app can't change its
  level; the effect stands aside and Settings says "Not available while sending surround to your receiver".
- **Lifecycle:** one effect per player, rebuilt when the audio session changes (a new channel, track or reconnect),
  released on ON_STOP and with the player, never leaked. AudioLevelTest covers the gain math, the settings and the
  passthrough rule; LookShotsTest renders the Settings row.


## gc-fix (1.17): Game Companion squeeze-back, Sports Now by game, guide categories (targets written before building)
Owner, Sunday Night Football on 1.16.3: the pill tabs were "so big", a black band ran under the shrunken video, navigation
was "clunky and glitchy", Back to Sports went black and reloaded, Sports showed "a handful of the raiders browns game",
and in the guide he "can't even seem to be able to navigate to categories" and had to press Back, not Right, to leave
the side list.

**Game Companion layout (L-shaped squeeze-back, like ESPN and NFL broadcasts).** Logic: `CompanionLayout.squeeze` in
`game/Scores.kt`, tested in `CompanionLayoutTest` on 1920 x 1080 and 3840 x 2160.
- The video keeps 16:9, anchored top left, and fills the height minus a bottom strip. The right column takes exactly
  the width left over and runs the full height; the bottom strip runs under the video across the video's width. The
  two meet at the column, so nothing is left black.
- **Targets, revised after the design read (the first build's 144 dp column showed two tabs and scrolled sideways):**
  video 76 to 78% of the width, keeping 16:9 (here 77%: 1478 x 831 px of 1920 x 1080, 739 x 416 dp); the right
  column fills the rest (here 221 dp); every tab visible at once, no sideways scroll; no black gap (here 0); no text
  under 16 sp; tab rows at most 36 dp (here two rows of 34 dp).
- **Strip height:** the earlier "strip at most 15%" can't hold beside a 77% 16:9 video on a 16:9 screen: the video's
  height share equals its width share, so the 23% under it is either strip or black. No black gap wins, so the strip
  takes that 23% (124 dp) and uses it: a bigger score bug and two lines of the latest play.
- **Bottom strip:** the score bug (logos, or abbreviations in Light mode, the score, the clock and quarter, the team
  with the ball, down and distance), then the latest play in up to two lines, cut with an ellipsis.
- **Right column:** tabs in two compact rows, all visible: Stats, Plays, Odds / Fantasy (when the hub provides it), (1.23: Odds became Bets.)
  Box, and a small "⋯" for Options. Left and Right step through them in that order. Under them, the selected tab's
  content: Stats as label left and the two values right on one line (a label over 13 characters gets its own line),
  Plays newest first, Odds, Fantasy (with the matchup line), Box (records, network, FINAL, last play). Options holds
  the spoiler delay ("Panel delay 30 s": Panel ahead of the game? Slower / behind it? Faster), Score chip only and
  Turn off, so the delay is no longer permanent text.
- **Bets cut** (owner, 2026-11-29): the TV no longer asks the hub for bets and has no Bets tab. The hub's bets feed
  and `FeedParse.bets` stay in place, unused, until the owner decides.
- **Chip only** (Settings > Game Companion) and the off switch are unchanged.

**Game Companion focus model** (`CompanionFocus`, tested in `CompanionFocusTest`):
- Right from the video enters the panel on the selected tab. Left and Right move between tabs (Left on the first tab
  goes back to the video). Down enters the tab's content, which scrolls a row at a time with Up and Down; Up from its
  first row goes back to the tab row. Back from the panel returns focus to the video with the panel still open; a
  second Back closes it. Back never leaves the game.
- Refreshes (every 15 s while live) never move focus or scroll: the selected tab, the content's scroll position and
  the focused row survive every data tick, and the list keys rows by content so a new play doesn't shift focus.
- While the panel has focus, Channel Up/Down, the media keys and number keys still go to the player (StreamGate and
  the player's key priority unchanged); only the D-pad, OK and Back belong to the panel.

**Sports Now: one card per game** (`GameGroups` in `SportsNow.kt`, tested in `GameGroupsTest`):
- Best feed (1.15/1.16.2) still keeps numbered event channels apart in channel lists. Sports Now groups by the game
  being shown: each channel's now-playing title (and its name, for event channels) is matched to a game on ESPN's
  scoreboard by both teams (full name, nickname, "LV @ CLE" abbreviations, and a city when only one team in that
  league has it). Titles are normalised first: Unicode superscripts and modifier letters ("ᴸᶦᵛᵉ") and spacing before
  colons are cleaned.
- A team channel with no guide ("NFL CLEVELAND BROWNS") joins the game when that team's game is live now.
- Different days never merge: the programme must overlap the game's start window (2 h before kickoff to 6 h after).
- One card per game with "Feeds (N)". OK plays the best feed (FeedRanking: no stalls, then lines, then bitrate, else
  the provider's order). Hold OK has "Feeds (N)" to pick one (and the usual options). Programmes that match no game
  (studio shows, RedZone) stay as their own cards after the games.

**Back to a screen from the player:** Sports Now's lists, chip, focused card and scroll live in `AppState`
(`SportsUi`), so coming back shows the same list at once, then refreshes in the background without blanking. Home,
Live, Guide and Search already keep theirs in `AppState` (`BrowseUi`, `searchUi`, `guideFocusStreamId`).
- **Timing target:** back from the player to a filled Sports Now in under 300 ms on the emulator, with focus on the
  card that was played.

**Guide categories and side lists** (`GuideNav`, tested in `GuideNavTest`):
- A slim edge tab sits at the guide's left edge at all times: "‹" and the focused channel's category (for example
  "‹ NFL"), clearly focusable. The header row has the filter chip and a "Categories" chip.
- Left from the grid's first visible column (the cell at the left edge while the guide shows now) opens the
  Categories rail on the left, focused on the current category. The rail's first entry, "‹ Earlier", pages the grid
  back two hours for catch-up (the Rewind key still does too). Scrolled into the future or the past, Left moves back a
  cell as before, until the view is at now (or at the earliest programme), where it opens the rail.
- Right (or Back) on the rail closes it and puts focus back on the grid at the same channel and time cell. OK on a
  category jumps there.
- The first time the guide opens on a TV it shows "Press Left for categories" for 5 s.
- The same rule for every side list that opens with Left: Right closes it and returns focus where it was, and the
  list shows a visible edge before it opens. Every Look, and Guide as Home.

**Measured (gc-fix build, JVM screenshots in previews/gc, `CompanionLayoutTest`, `GcShotsTest`):** video 1478 x 831 px
of 1920 x 1080 (77%; 2957 x 1663 on 3840 x 2160), column 442 px (221 dp), strip 249 px (124 dp, 23%), black 0%, tabs two
rows of 34 dp with all five tabs and ⋯ visible, smallest text 16 sp. Sports Now: the demo game on three guide channels
plus its team channel is one card, Feeds (4); the owner's capture from SNF makes 1 game card with 8 feeds (6 guide
channels and both team channels).
Back from the player to a filled Sports Now: about 60 ms on the JVM after the key settles (emulator still to measure).

| Key (gc-fix) | Game Companion | Guide |
|---|---|---|
| Right | From the video: into the panel. In the tab row: next tab | In the Categories rail: close it, back to the same cell |
| Left | Previous tab; on the first tab, back to the video | At the grid's first visible column: open the Categories rail |
| Down / Up | Into the content / scroll; Up at its top: back to the tabs | Unchanged |
| Back | Panel to video, then close the panel | Rail open: close it (same cell). Else as before |
| Channel Up/Down, media, digits | Still the player's, panel open or not | Unchanged |

## 1.17: Settings as a two-pane menu (targets written before building)
Owner: "Maybe give the settings some menu instead of one big mess" (and UX review #18).
- **Layout:** Android TV and Apple TV style. A menu of sections on the left (icon and label), the chosen section's
  options on the right. No single long page: each section fits, or scrolls inside the right pane only.
- **Sizes (960 x 540 dp):** the menu pane is 30% of the width (288 dp; target 28 to 32%); text at least 16 sp; no
  option row taller than 64 dp except preview cards (the Look previews); nothing overflows the right pane (option
  rows wrap onto a second line instead).
- **Sections:** Profiles and account; Appearance; Playback; Audio and subtitles; Live TV and guide; Hidden and new;
  Sports and scores (the Game Companion); Hub and sync (with Streams on this TV); Advanced; About. Every older setting lives in exactly one of them
  (`SettingsMenu`, tested in `SettingsMenuTest`).
- **Keys:** Up and Down move within a pane; focusing a menu item shows its section. Right (or OK) moves into the
  options; Left from the options' left edge goes back to the menu. Back from the options returns to the menu (on the
  section's item); Back on the menu leaves Settings. The selected section stays highlighted in the accent while
  focus is in the options; focus is always visible. It uses the current Look's accent and type. Right (or OK) lands
  on the section's first option (Appearance: the current Look's card).

## 1.17: Joining the home hub signs a fresh TV in
Found on the spare Shield: a fresh install joined the hub (2 logins in its pool) and then sat on the empty sign-in
form. Now, when a TV with no login of its own joins, it leases a free login from the pool (only to read it; the lease
goes straight back, and playback leases its own as before), says "Signed in through your home hub (raspberrypi)", loads
the catalog and opens "Who's watching?". The form stays as "Use a different login". An empty pool, every login in use,
or an unreachable hub is said plainly on the sign-in screen.
- **Device names:** a TV's default hub name is the name set in the TV's own settings, else its model plus the last 4
  of its hub device id ("SHIELD Android TV 7f3a"), so two Shields no longer share a name. An invite made for the bare
  model name (before 1.17) still matches. `catseye status` lists device ids; `catseye devices rename <name|id> <new>`
  (admin only, on the Pi hub and a TV hub) renames one; names stay unique, and a name shared by two devices needs the id.


## 1.17 cuts (owner: "cut all that you see fit")
- **Removed:** pause and rewind live TV (Timeshift.kt, its recorder, settings and tests; catch-up's `/timeshift/`
  URLs are a different thing and stay), Multiview, search's "Elsewhere" section and "Get the app" (no app-store
  launches, the two store packages left the manifest's queries), Bets anywhere on the TV (the hub's bets feed stays,
  unused), the classic layouts (Glass, Cinema, Hub, Classic; migrated to Cinematic, see Looks), and the A to Z letter
  strip beside the Rows list (the list stays).
- **Moved to Settings > Advanced:** Player tools (stream info on live TV, picture in picture on the Home key, and the
  last channel watched's buffer, decoder and Test feeds), the extra guide and logo source, and Library coverage (each
  service's coverage line and its "Not in your library" list).
- **Stored data:** old keys (`timeshift`, `timeshift_mb`, a stored classic layout, a setup file's `"layout":"cinema"`)
  are ignored or migrated, never a crash. A setup file naming a cut layout imports as the Look with a note.
- **Attribution (owner's choice, 2026-11-29: "I'm the only one using this app so it's fine"):** this is a household
  app, so the JustWatch credit is no longer on movie and show pages, search, the service chips or the coverage
  screens. The full credit ("Streaming data from JustWatch via TMDB.", the TMDB notice and logo, and the IMDb notice)
  is in Settings > About only.

## 1.17 integration: owner bugs (targets and keys)
- **Continue Watching removal** (owner): Hold OK on a Continue Watching card (every Look's wide or poster cards) and
  on the Home hero's Play when it shows one offers "Remove from Continue Watching". A show goes entirely (a synced
  per-profile marker, `p/<profile>/cwhide/<title>`, so an older episode's resume point can't bring it back); resume
  points stay. Playing that movie or show again clears the marker. The first Continue Watching focus on a TV shows
  "Hold OK for more options" once. `ContinueWatchingTest`.
- **Trailers in the app** (owner: "brings me to YouTube and then nothing"): Trailer plays full screen with sound in
  the one TrailerHost WebView (YouTube embed). Keys: OK play or pause, Left and Right 10 s back or ahead (Rewind and
  Fast-forward too), Back closes and focus returns to Trailer. It's released on Back and when the app leaves the
  screen. An embed error (101 or 150: embedding off) says "This trailer can't play here" with "Open in YouTube" (the
  watch link pinned to `com.google.android.youtube.tv`, NEW_TASK and CLEAR_TOP; unverified on the Shield) and
  Close. Fire TV and Light mode keep the external app. Hero previews unchanged. `TrailerFullTest`.
- **Find online subtitles** (owner: "why the kick out of the menu"): the Audio & subtitles menu stays open. OK on
  Find online subtitles shows "Searching OpenSubtitles…" with a spinner in place, then up to five results (language,
  release, "best match" for the hash match) with focus on the first. None: "No English subtitles found online." and
  "Search in Spanish" (the next wanted language, then common ones), focused. OK on a result loads it, closes the
  menu and says "Subtitles: English (OpenSubtitles)". Back cancels a search. `OnlineSubsMenuTest`.
- **Cast on pause** (owner: "can't click down"): the "In this movie" row sits under the controls (and the episodes
  row) with a "Cast ↓" hint. Movies: Down from the controls goes into it. Episodes: controls, Down to the episodes
  row, Down again to the cast row (the Episodes tray when there's no cast row). Up or Back leaves it. Each face shows
  the name and role; OK opens "<Actor> in your library" (OK opens a title; Back returns to the paused movie at the
  same spot; no other titles says so). `PauseCastNavTest`.
- **Cold start** (living room review #23): opening from the saved catalog says "Opening your saved catalog…"; "Only
  the first time" shows only during a real first download. `LivingRoomFixesTest`.

## 1.17 living room fixes, round 2 (targets written before building; docs/reviews/livingroom-1.16.3-resolution.md)
- **Profile switch (#12, #24):** the new person's Home appears in the same frame as the choice: their name and
  avatar, the nav, and a light "Loading Alex's Home…" line (20 sp, a 28 dp spinner) where rows go; nothing of the
  last person's hero, header or rows. Channel edits, feed grouping and hidden sections are rebuilt off the main
  thread. Targets on the large synthetic catalog (JVM): the switch's main-thread part under 150 ms, its finish
  under 250 ms (`ProfileSwitchTest`). Focus sits on the nav while loading, then on the hero's Play.
- **Search (#14), Netflix and Prime Video TV pattern:** a compact search pad on the left with live results beside it,
  both visible at once. Targets on the 960 x 540 dp canvas (`SearchShotsTest` measures them):
  - Pad: at most 300 dp wide (31%), from the left safe edge (40 dp), never over the results. Keys are 48 x 48 dp with
    2 dp gaps (1.18: 48 dp is the minimum focus target, so a key's focus box and its label are one box), 6 columns: a to z, then 1 to 9 and 0, then a last row of Space, ⌫ (backspace) and Clear. Labels 20 sp.
    No URL keys (http://, .com, .net, :8080) and no punctuation. Above the keys: the query in 24 sp with a caret (or
    "Search" in muted text) and a Voice key when the TV has a speech recognizer.
  - Results: start right of the pad, never under it, and fill the rest (about 600 dp: four posters); the first row's
    first card is fully on screen while typing. Order: Movies, Shows, then Channels; channels with a logo before ones with only a lettered
    placeholder, and one entry per channel name. The count line ("3 movies · 1 show · 2 channels") matches the rows.
  - Keys: D-pad moves on the grid; Right from the pad's right column moves into the results; Left from a row's first
    card comes back to the pad. Back in the results returns to the pad; Back on the pad goes Home. Remote digits and
    a hardware keyboard type straight in. Opening Search lands on "a"; coming back from a title restores the result.
  - Typing "alien" from "a" takes at most 22 presses, OK included (it took 27 on the login keyboard), counted by `SearchPad.presses`.
- **Hidden checklist (#17):** the action bar stays at the top (Hide selected, Show selected, Done) and is one press
  away: Right from any ticked row, or Menu anywhere, lands on Hide selected (Show selected when only hidden ones are
  ticked; each is offered only when it applies). After it, a toast names what changed ("Hidden: French. Show brings
  it back.") and focus returns to the row. Order: Hidden now (with Show), Hide by country or language, Choose
  sections (hidden ones first, marked "Hidden" in the accent, never a second check mark). Language and country words
  anywhere in a name ("ENGLISH (UK)", "Movies Spanish") count as a group, so the intro never says there are none
  above sections named after languages. `HiddenChecklistTest`, `HiddenChecklistWordsTest`.
- **Sports Now classification (#11):** a programme's league comes from the guide (its title and category), then the
  two teams it names (both in one league: "Nuggets at Raptors" is the NBA; "Kings" alone is ambiguous), then the
  channel's section, then the ESPN match (a matched game takes its league), and only then generic sports words.
  Podcasts, newscasts and talk ("News at 10PM", "... Podcast", "Sports Talk") never count, even on a sports channel,
  unless the guide makes them a game; a time after "at" is not a team. Programmes that match no game but share a
  title, a start and a channel group are one card with Feeds (N). Chips come from the cards, and the header's counts
  follow the chip. `SportsClassifyTest` (made-up names; the owner's local capture is read only when present).

## stadium (1.17): Game Companion "Full" (targets written before building)
Owner, with three phone photos of a mock broadcast dashboard: "what I thought the game companion would look like - more
from what to display less on the design but I do like it". The photos are reference only (copyrighted, not in the repo).
What they show, and what Full shows: a U around the video. The two side columns run the full height; a top bar sits
between them above the video; a thin strip sits under the video so nothing is black.

**Companion style** (Settings > Game Companion, "Companion style: Full / Compact / Chip only"; this TV only):
- Full: the U below. Compact: the gc-fix L (unchanged). Chip only: the panel never opens by itself (Hold OK still opens
  Compact). Default Full when the TV's display has a 3840-wide mode, else Compact (`CompanionStyle.defaultFor`).
- Menu while the panel has focus toggles Full and Compact; Full's top bar has "Compact view", Compact's ⋯ tab has (1.23: "Compact")
  "Full view". The toggle is remembered as the style.
- Fantasy (Pi hub) stays a Compact tab: Full never shows it. Full needs no hub. (1.23: Full shows it in its right column via Show, and the strip's Matchup page.)

**Layout targets** (`FullLayout.compute` in `game/FullCompanion.kt`, tested in `FullCompanionTest` at 1920 x 1080 and
3840 x 2160; dp on the 960 x 540 canvas):
- Video 16:9, centered horizontally, 64% of the width (at least 60%): 614 x 346 dp (1228 x 691 px at 1080p,
  2456 x 1382 at 4K), its top at the top bar's bottom.
- Side columns equal width, full height: 173 dp each (346 px / 692 px). The width left is split evenly (even px).
- Top bar between the columns, above the video: at most 20% of the height (here exactly 20%: 108 dp).
- Strip under the video, between the columns: the height left (about 86 dp). Black: 0.
- Text: nothing under 16 sp. Where a list doesn't fit at 16 sp it shows fewer items (`FullLayout.fit`): fewer leaders
  (5, else 4, else 3), the same count on both sides; then fewer dominance rows; scoring plays show whole items only.
- Charts are Compose Canvas, drawn from precomputed points (`FullCharts`), redrawn only when the data changes. No
  animation, nothing per frame.

**What each part shows** (every block hides itself when the summary lacks that section):
- Top bar, row 1 (26 dp): status chips (RED ZONE for football inside the 20, the clock and period, FINAL, "30 s behind
  live"), and the line on the right: "Spread KC -3.5 · O/U 44.5 · ML DEN +155 KC -180" (Puck line for NHL).
- Top bar, row 2 (66 dp): game flow (the score margin as a step line across regulation, a dot per scoring play in the
  scoring team's color; NFL adds a drive ribbon under it), the line score (periods and total, 3 rows), and win
  probability (both teams' % and a sparkline; NHL has none, so it hides).
- Left column (away), right column (home): logo, abbreviation, record and score (52 dp); "Key leaders" with a headshot
  (32 dp circle, initials when it hasn't loaded or in Light mode), short name and position, and the stat line
  ("141 YDS"; the "11/19, 1 TD" detail was cut in the design pass, it only fit with an ellipsis), 44 dp a row. NFL: passing, rushing, receiving yards, sacks, tackles. NBA: points,
  rebounds, assists. NHL: goals, assists, points, and the goalie's saves.
- Left column, below: "Scoring plays", newest first, period and clock, team, two lines of text (68 dp each).
- Right column, below: "Team dominance": the label centered, then the away value, a paired bar (away share left in the
  away color, home right) and the home value, 40 dp a row (one line didn't fit "17:02 Possession 20:17" at 16 sp).
  NFL: total yards, passing, rushing, 3rd down, turnovers, possession. NBA: FG %, 3PT %, rebounds, assists, turnovers,
  paint points. NHL: shots, saves, hits, faceoffs won, power play, blocked shots.
- Strip: down and distance and the team with the ball (football), then the latest play in up to two lines. (1.23: replaced; see "1.23: the sports round". Down and distance moved to the top bar.)

**Data:** the same ESPN summary call the panel already makes (`site.api.espn.com/.../summary?event=<id>`, https, GET,
no redirects, 2 MB counted cap, depth 64, every field optional, strings cut), parsed once into `FullSummary`. Headshots
from `a.espncdn.com` only, through ESPN's resizer (`/combiner/i?img=/i/headshots/...&w=96&h=70`, about 8 KB each
instead of about 250 KB), only for paths that look like `/i/headshots/<sport>/players/full/<digits>.png`, cached by the
app's image loader (memory LRU and the disk budget). Refresh while the panel is open and the app in the foreground
(`FullRules.refreshMs`): 15 s while the clock runs, 60 s at a break (halftime, end of a period, delay), 5 min before
the start, 10 min after FINAL. Single-flight and backoff to 10 minutes as before. Spoiler delay: everything in Full
comes from the delayed snapshot; until one is old enough it says "Holding 30 s behind live".

**Focus** (`FullFocus`, tested): the panel is glanceable; the video keeps focus. Left or Right from the video enters
that column (Up and Down scroll its list, the other side's arrow or Back returns to the video); Up enters the top bar
(Left and Right pick Compact view, Slower, Faster, Pick game; OK does it; Down or Back returns). Down from the video (1.23: Compact, Slower, Faster, Pick game, Other games, Show; Down from the video now focuses the strip.)
enters the scoring plays (it never zaps with the panel open). Back from the video closes the panel. Channel Up/Down, media keys and digits stay the player's everywhere.

**Design pass (stadium, own screenshots in previews/stadium against the owner's three photos):** first build cut the
leader stat lines, the scoring-play scores, "Passing yards" and "Possession" with ellipses, used two near-identical
team colors (Broncos orange and Chiefs gold; Nuggets and Lakers both gold), showed moneylines without a plus sign and
crowded the NBA flow chart with 100 dots. Fixed: stat only under each leader; scoring rows put the period and clock left
and the away-home score right (the dot carries the team); dominance on two lines; team colors only when they differ
(else blue and red), dark ones lifted toward white; "+155"; dots only up to 24 scores; section labels in sentence case
so "Scoring plays +2" fits. Against the photos: every block they show is there (flow and drives, quarter line score, win
probability with its line, spread/over-under/moneyline, RED ZONE and clock chips, team and score, key leaders with
headshots, scoring plays, team dominance with the same six football rows). Not copied: their timeline headshot pins
(score dots instead) and the "sync locked" chip (our delay chip says how far behind live the panel is).

**Measured (stadium build, `FullShotsTest`, `FullCompanionTest`):** video 1228 x 691 px of 1920 x 1080 (64.0%, 16:9),
centered, columns 346 / 346 px (173 dp), top bar 216 px (20.0%), strip 173 px, black 0; at 3840 x 2160: video 2456 x
1382, columns 692 / 692, top bar 432 (20.0%), strip 346. Fit at 540 dp with six dominance rows: 4 leaders a side (5
when there are five rows or fewer), 6 dominance rows, 3 scoring plays (+N for the rest). Smallest text 16 sp (a source
check in `FullShotsTest`). Headshots are not in the JVM shots (no network there; initials show), so their look is still
to check on the emulator or the TV.

**Living-room fixes (1.16.3 test on the owner's Shield, docs/reviews/livingroom-1.16.3.md items 4 and 5; both styles;
`LivingRoomRegressionTest`, `GcShotsTest`):**
- **The panel owns the D-pad while it's open.** It takes focus as it opens, so the first press acts. On the video with
  the panel open, every arrow goes into the panel (Compact: the tabs; Full: Left/Right the columns, Up the top bar,
  Down the scoring plays): Down no longer zaps and Left no longer opens the guide. Only Channel Up/Down, the media
  keys, digits and OK reach the player; closing the panel (Back twice) gives the arrows back.
- **The right game.** After midnight US Eastern, ESPN's default scoreboard is already the next day, so a late game
  (49ers at Cowboys) was missing and only tomorrow's CAR at TB was offered. Until 6 AM Eastern the TV also fetches
  yesterday's board (`?dates=yyyyMMdd`) and merges it. Matching: channel name, then the guide title by both teams in the
  game's time window with Sports Now's matcher (`GameGroups.gameFor`, titles normalised), then abbreviations, then one
  team. "Which game?" offers only games near now (6 h before to 3 h after, live first), in the TV's local time ("Mon
  6:05 PM"). The pick is remembered per channel. "Pick game" is in Compact's ⋯ tab, under an empty Stats tab and in
  Full's top bar.
- **Honest states, never a stale wait.** The spoiler history kept 20 games, so a big board (a college Saturday, or every
  league at once) pushed the watched game out and its delay restarted ("Waiting 30 s" for 70 s and more). It keeps 64
  games at 20 snapshots each. While nothing is old enough: "Showing in N s (30 s behind live)", counting down each
  second; "No data from ESPN right now" when calls fail; "Loading scores…" otherwise. Stats: "No stats before the
  start", "Loading stats…", else "Couldn't find stats for this game" with Pick game.

## 1.17.0 living room fixes, round 3 (docs/reviews/livingroom-1.17.md; targets written with the fixes)

Size and look targets (960 x 540 dp canvas, measured by the named tests):
- **Pill labels (blocker #1).** Every pill (PillButton, PrimaryPill, GhostPill, the Pills nav) draws its label through
  `PillLabel`: one line, never wrapped (a wrapped "✓ Medium" dropped "Medium"), ellipsized only if the pill really is
  narrower than its words. A pill is never shorter than its label at the TV's font scale (`pillFloor`: 1.2 x the font
  size plus its padding). The hero's text sits over its buttons in `HeroStack`: the buttons are measured first and
  always get their full height; the synopsis gives way. Subtitle style choices (Size, Color, Box, Edge, Position) put
  the label above the pills, so the pills have the column's whole width. `PillLabelTest` at density 320 (xhdpi), font
  scale 1.0 and 1.15: every label on Home (Cinematic, Library rail) and Settings > Audio and subtitles sits whole inside
  its pill, the hero within 55% of the screen.
- **Home opens on Continue Watching (#2).** Hero, then Continue Watching directly under it, focus on the hero's primary
  button; Down goes into Continue Watching. When the first row changes while focus isn't in the rows (resume points
  arrive after the catalog), the list goes back to the top. `HomeOpensOnContinueTest`.
- **Cast rows (#3).** The movie page's cast faces are focusable (96 dp wide, 64 dp headshot, focus ring), under the
  action row in Down order. Show pages get the same row ("Cast") in every Look: Cinematic under the episode synopsis
  (the page scrolls with focus), Library rail under the episode grid, Clean pills beside the episodes. OK on a face:
  their titles in your library (the player's PersonPanel).
- **Episode options without a Menu key (#4).** Menu or Hold OK on an episode opens its menu (watched or unwatched,
  watched up to here). "⋯" on the show page also lists "Mark S1:E2 watched/unwatched" and "Mark watched up to S1:E2"
  for the focused episode, else the one you're on.
- **Trailers (#5).** On the Shield the in-app embed played sound over a black picture: a WebView's video inside
  Compose (AndroidView) isn't composited there. The full-screen trailer now puts the one TrailerHost WebView in its own
  full-screen Dialog window, where the picture draws (seen on the test Shield); OK pauses, Left/Right seek 10 s, Back
  closes and focus returns to Trailer. If the embed refuses, "Open in YouTube" sends the https watch link to the
  YouTube TV app's ShellActivity with no standalone-player extras (those sent it to a player that sat black). "Play
  trailers when browsing" (the hero's small trailer, still inside Compose) stays off by default, with a note saying
  why.
- **Audio that can't play (#6).** The sink reads the TV's HDMI capabilities, so AC3, EAC3 and DTS pass through when the
  TV or receiver takes them; otherwise a decoder on the device decodes. When neither can, the toast and the Options
  menu say "Audio format not supported (EAC3)" instead of playing silent. `AudioFormatsTest`.
- **Streams on this TV (#7)** says why there's no view, in words that agree with the sync line ("This hub doesn't do
  stream priority yet", never "not reachable" right after "Synced 0 s ago"). `StreamsTextTest`.
- **Subtitles in Options (#8).** "Find online subtitles" is first under Subtitles; tracks are named by language
  ("Track 5 (xx)" when the TV can't name it), and tracks that read the same collapse to one row ("Unnamed track (36
  in this file)"). `SubtitleListTest`.
- **One nav (#9).** Sports and Search draw the current Look's nav (Library rail: the side rail). The guide's filter is
  a chip row, All · Sports · Favorites (16 sp, 6 dp apart, the chosen one in the accent); Sports skips channels with
  no guide data unless none has any.
- **Channel counts (#18).** Settings > Live TV and guide shows "N channels in your lineup after hiding" (what the
  player's "57 of N" counts) above "Guide data for M channels".
- **Frame rate (#25).** The stream's declared frame rate decides the mode as soon as its tracks are known, before the
  first frame; only a stream that declares none is measured from its picture. One switch per stream.
- **Sports badges (11).** A game ESPN reports final, or a title marked as a replay, shows REPLAY (grey), never LIVE;
  "IN 0 MIN" reads STARTING NOW.
- **Show page (21).** Down into the episodes lands on the episode you're on.

## 1.18: Playback doctor, Clear cache, "Guide off by an hour?" (owner-approved spec; targets written with the build)

- **When the doctor speaks.** Live TV only. Three rebuffers or freezes on one channel within 2 minutes, not counting
  the first 5 s after a tune (`StallCounter`, 3 in 120 s). One pause at a tune or after a blip is normal and the
  reconnect logic handles drops; three in two minutes is a pause every 40 s or so, which the viewer has noticed and
  which won't fix itself. Once per tune.
- **What it looks at.** The link (`NetLinkReader`: Ethernet first, else Wi-Fi band and signal from WifiManager, which
  needs the install-time ACCESS_WIFI_STATE permission; without it the link is named with no details and nothing
  breaks) and the speed during playback (`RateWindow`): what arrives per real second against what the stream
  uses per second of picture (30 s window). Arriving under 80% of needed is falling behind (90% called a stream that
  never paused short on the garage Shield: 5.1 against 5.7 Mbps); 80 to 95% reads "about even".
- **One line, one button** (`Doctor.advise`): falling behind and the channel has a lighter feed: "Use a lighter feed"
  (the existing best-feed pick, so it sticks like a pick from Feeds); otherwise "Use a bigger buffer" (Steady); with
  a big buffer already, the lighter feed, else "Reconnect". Weak or 2.4 GHz Wi-Fi is named as the cause. No dashes;
  every line at most 90 characters.
- **Card targets (960 x 540 dp):** top centre, 30 dp from the top, inside the overlay area (never over the channel
  panel or the Game Companion), at most 640 dp wide, the line at 20 sp (two lines at most), the button focused. Back
  closes it; it closes itself after 20 s. Not shown with an error, a feed test, a menu or in picture in picture; with the Game Companion open it waits until
  the panel closes (the panel owns the D-pad).
- **Counting** (review MED 2, `PauseCycle`): one pause is one trip from playing to buffering and back; a freeze the
  player never reports counts once; the buffering the app's own reconnect or HLS fallback starts never counts again.
- **A buffer set by hand** (Advanced > Player tools) wins (review MED 3): the doctor then never offers or records the
  buffer fix for that channel, and picking a buffer there clears the doctor's entry for it. Player tools says
  "Buffer: Steady (set by the Playback doctor)" when the doctor's buffer is the one playing.
- **Keys with the card up** (review LOW 6): channel, number and media keys reach the player and close the card.
- **Buffer memory** (`BufferMemory`, `DoctorStore`, this TV only): a channel that crosses the threshold on two
  viewings within a week, or whose "Use a bigger buffer" was pressed, plays with Steady from then on. At most 100
  channels, the least recently paused dropped first; forgotten after 30 days with no pauses; "Reset buffers" on the
  doctor page clears it. A buffer the viewer set by hand (Advanced > Player tools) always wins.
- **Settings > Playback > Playback doctor** (first block of Playback; the menu has no room for an eleventh section):
  buttons first (focus lands on them with the rows in view under them), then three rows. "Run the check" reads the link again; each a mark (✓, ! or ?), "Label: value" and a plain
  verdict at 18 sp: Connection, Speed (the last live stream: arriving against needed, saved when the stream ends,
  never on a timer) and Buffer. Buttons: Run the check, Reset buffers (N) when any are raised, Guide off by an hour?
- **Settings > Advanced > Storage, Clear cache** (`CacheCleaner`): "Caches use X of the Y Cats Eye stores on this TV",
  then one button. Deletes the app's cache folder (images, guide downloads, TMDB, ESPN and where to watch details,
  update downloads) and the catalog copy, IMDb ratings and service lists. Keeps shared preferences (logins, settings,
  profiles' local data), the sync records (profiles, watch history), the no-backup folder (hub keys and pairing),
  subtitles, What's new and anything inside a kept place even through a link (`CacheCleanerTest` and
  `CacheCleanerAppTest`, both classes in `CacheCleanerTest.kt`; the second signs in to the demo on Robolectric).
  The guide is fetched again at once.
- **"Guide off by an hour?"** There was no guide time setting before 1.18, so this adds one: Settings > Live TV and
  guide > Guide, "Earlier by 1 hour", "Later by 1 hour" and "As sent" (-12 to +12 hours, this TV). It moves every
  guide time where lookups pass (`GuideRepository.programs`), so the grid, now and next, Sports Now and replays agree.
  The guide keeps 18 h of past programmes (6 h plus the largest shift; review MED 1), so a shift up to +12 h still
  finds what's on now; the alternative, limiting the shift to 5 h, can't fix a provider that stamps Mountain time as
  UTC (7 h). A guide saved without enough history is fetched again when the shift changes. Reminders move with the
  shift (review LOW 4).
  Shortcuts: the Guide's Menu (Show in the guide) and the doctor page; both land focused on "Earlier by 1 hour", and
  Back from there returns to the Guide.

## 1.18 living room round (owner on 1.17; targets written with the fixes)

- **Rows rest where they opened** (photo: the row under the chips cut off). When focus goes back above the rows
  (the hero, the service chips or the nav), the rows return to their first-load position, every time, in every
  Look. A focused card is never cut off at the bottom: under Cinematic's fixed hero and the chips the rows area is
  shorter than a poster row at the 50 dp anchor, so the list scrolls just enough to show the card whole with 6 dp
  to spare, and the row's title gives way above (`rememberFitPivotSpec`, `RowFit`). With the service chips the rows area
  (about 195 dp) is shorter than a focused poster at full size, so there the cards shrink just enough to fit whole
  (`RowFit.cardScale`, about 0.75 on the garage Shield; never above the viewer's card size). `RestingScrollTest`.
- **No black between screens** (measured on the garage Shield with screenrecord, mean brightness per frame).
  Before: leaving live TV dipped to near black for one or two frames (the cross-fade fades both screens over the
  window); starting a channel showed 1.15 s of near black (the channel panel over black) until the stream's first
  picture; resuming a movie showed 2 s of black with a spinner. After: into and out of a player is a straight cut
  (the previous picture stays until the next screen has drawn, about 290 ms of Browse composition on the 2017
  Shield, so nothing dark shows); every other screen change fades the new screen in over the old one, which stays
  drawn underneath (`ScreenSwap`). Until a title's or channel's first picture, its art stays up under the spinner:
  the episode still or the show's backdrop, else a blurred wash of the poster; for a channel, the Look's colours
  with the logo washed across them. `StartArtShotsTest`.
- **Your Teams on the TV** (Settings > Sports and scores, first block). League pills NFL, NBA, NHL, MLB, College (the
  count of picked teams in each), then that league's teams as checkable pills (48 dp targets, the Look's accent on
  the picked ones). Same list and the same `cfg/teams` record as the setup page and the CLI, so it syncs through the
  hub. `YourTeamsTest`. Legacy records (2026-11-30: the hub's `cfg/teams` held display names, the TV read them as no
  teams and an on-then-off toggle saved an empty list over them): names, names with the league ("Brewers (MLB)") and
  last words ("Badgers") are read as keys (`Teams.keyFor`; a name two leagues share needs its league); a save maps
  names first and keeps any entry it can't read, so it never empties a selection; the setup page refuses a list
  with an entry that isn't one team, and `catseye teams set` refuses anything but keys. `TeamsLegacyTest`, hub
  `test_catseye_cli`.

## 1.19: woven hero and density (targets written before building)

The owner on 1.18 (2026-11-30, a photo of Shows in Cinematic on the living room TV): the hero is "bigger than needed
and the actual content im trying to read and see i cant", and it should "bleed into the rows ... like its weaved
togehter". In the photo the hero takes more than half the screen and one poster row fits. Measured on the garage
Shield (1.18.0, QA profile, Cinematic): the hero's buttons end at 287 dp of 540 (53%) on Home, Movies and Shows, and
one row is visible (Movies and Shows: the chips, then one row at 0.75 card scale).

**Woven hero (Cinematic).** The hero's art is a full-bleed backdrop behind the top of the page, about 58% of the
screen tall, fading to the page colour from 45% of its height down; the first row sits on that faded bottom. Title
(the TMDB logo or text) with the meta beside it, one line of description, then the buttons, low on the left. When
focus goes down into the rows the hero text and buttons slide up under the nav, and the art dims to 35% (a scrim over
it, never layer alpha: a trailer WebView in an offscreen layer shows no video on the Shield; no trailer plays while away)
and moves up a quarter of its height, over 400 ms (ease out); the rows take the room. Focus back on the hero, the
chips or the nav brings it back the same way. No Ken Burns. Reduced motion (Light mode, or the TV's animator
duration scale at 0): no slide, the change is instant. Library rail keeps its inset hero card and Clean pills its
tinted wash (looks.md: a Look's identity), but both get the same density and Library rail's card slides away the
same way. Every Look's hero text sits on a scrim.

**Scrim contrast.** Under the hero's text the scrim is at least 82% of the page colour, so over pure white art the
text and the muted meta both keep a contrast of at least 4.5:1 (WCAG AA). `HeroScrimTest` computes it for each
Look's colours.

**Size: Compact (new default) or Comfortable (1.18's sizes).** Settings > Appearance > Size, per profile, synced with
the Look (`cfg/look` gains `"size"`; a record without it is Compact). Built once in the shared parts (`UiSizes`,
`LocalUiSize`): the Looks only place things. Sizes on the 960 x 540 dp canvas, at font scale 1.0:

| | Comfortable (1.18) | Compact |
|---|---|---|
| Cinematic nav (top bar; the profile chip holds it at 48 dp plus padding) | 74 | at most 60 |
| Hero zone (screen top to the bottom of the hero's buttons), Cinematic and Library rail | about 290 (54%) | at most 180 (33%); at font scale 1.15 at most 198 |
| Clean pills header (the first item of its list, scrolls away) | 200 tall | 118 tall, at most 190 from the top |
| Hero text | kicker, title, meta, 2-line synopsis | title with the meta beside it, 1-line description (no kicker) |
| Hero pills (Play / Resume, Episodes / Details, ✓ / +) | 48 | 36 (label 20 sp, 6 dp above and below; the pill's focus box is the pill, not a 48 dp wrapper) |
| Service chips (All, Netflix, Prime Video ...) | 44 | 34 (label 20 sp, 5 dp above and below) |
| Season chips | 38 | 30 |
| Row title | 24 sp, 6 dp above | 22 sp, 0 above |
| Cards' padding in a row (top / bottom), gap after a row | 14 / 12, 8 | 8 / 8, 0 |
| Card size (times the View option's S / M / L) | 1.0 | 0.8 (posters 104 x 156, wide cards 192 x 108) |

- **Rows visible** (a row counts when its title and at least half its cards' height are on screen), Compact:
  at rest (focus on the hero) at least 2 on Home, Movies and Shows in Cinematic and Library rail, and at least 2 on
  Clean pills' Home; with focus in the rows (the hero away) at least 2, and the next row's title shows. Comfortable,
  focus in the rows: at least 1 whole row, never a cut-off focused card.
- **Text never shrinks below 1.18:** body and pill labels stay 20 sp, meta 18 sp, nothing under `TvType.floor` (16
  sp); only the row title steps down (24 to 22 sp). Pills never measure shorter than their label (`pillFloor`).
- **The 0.75 card scale under the chips (1.18, `RowFit.cardScale`) goes:** with the hero sliding away the rows area
  under focus is at least 400 dp, taller than a focused full-size poster row, so cards keep the viewer's size.
- **Kept from 1.18:** the rows rest where they opened when focus goes back above them (`RestingScrollTest`); a
  focused card is never cut off at the bottom (`rememberFitPivotSpec`); art under every start (`StartArtShotsTest`).
- **Settling after the slide:** if the row focus went to was cut off while the rows area grew, it scrolls to the top
  of the rows once the hero is away (a whole row is left where the pivot put it).
- **Movies and Shows open on the first row** (as in 1.18): the hero stays up at rest and leaves when focus moves down a
  row or comes into the rows from the hero or the chips.
- **Review 1.19 fixes (docs/reviews/review-1.19.md):**
  - At rest the row running off the bottom ends in a fade into the page (up to 64 dp, never above that row's top), not
    sliced posters (a whole second poster row needs about 60 dp more than a third-of-the-screen hero leaves). Only when
    the last row is cut and isn't the only row (review B N3). The fade leaves with the hero.
  - Once the list has scrolled past the first row, what's left of the row above the focused one fades out under the
    nav (up to 18 dp, only above the focused row's title). It's a mask on the rows, so it blends into the Cinematic art
    or the page behind, never a dark strip (review B N1, N2).
  - The compact hero's description line is always there: TMDB's description, or the provider's category until it
    arrives or when there's none. No empty band (D2), and the hero's height never changes, so rows never move under
    focus (review B N4).
  - Comfortable: focus in the rows always sends the hero away (Movies and Shows open in the rows), so a focused
    poster is never cut off under the hero and chips. Compact has room and keeps the hero up at open.
  - Clean pills: 12 dp between a row title and its cards (its focus scale and widened card); Movies and Shows give
    the next row more than half its cards (peek 0.8) and leave the chips' height out of the fit; Comfortable's
    header is 160 dp (was 200) with one line of synopsis at font scales above 1.05, so a whole row shows at 1.15.
  - Cinematic's top bar: the clock showed only when it fit beside the profile chip (1.22.2: the clock is gone).
  - Settings: Left in a pane moves one step (it moved twice); leaving the pane to the left lands on that section's
    menu item.
  - The storage floor is also checked after each guide save and subtitle save; sync-nudged subtitle copies are
    deleted at start.
- **Focus at open at font scale 1.15 (review B N7, settled 2026-11-30):** `DensityTargetTest` requires a focused card
  when Movies and Shows open at font scale 1.0. At 1.15 the JVM harness reports focus inside the rows with no card
  reporting it, so those cases are written as OPEN lines in `density_x115.txt` instead of failing. Device evidence:
  on the garage Shield at font scale 1.15 (QA profile; Cinematic, Library rail and Clean pills Compact, Clean pills
  Comfortable; Movies and Shows) every screen opened with the first card's focus ring showing, and Down and Right
  moved focus visibly. The same check run against 1.18 in the harness gives the same result (no focused card
  reported), so it's a harness artifact, not new in 1.19.
- **The compact hero grows with the font scale** (found in the same garage pass: at 1.15 its description line was
  clipped): 120 dp per 1.0 of scale above 1.0, 18 dp at 1.15, inside the 198 dp limit. `DensityTargetTest` fails if a
  compact hero's text needs more room than it has, at either scale.
- **Tests:** `DensityTargetTest` measures the hero zone, pill and chip heights and rows visible in all three Looks on
  Home, Movies and Shows, Compact and Comfortable, at font scale 1.0 and 1.15 (Shield density, xhdpi), and writes the
  shots to `previews/1.19/`. `HeroScrimTest` checks the scrim contrast; `LooksTest` the stored size. The demo catalog has no streaming services,
  so the service chips' 34 dp is measured on the garage Shield.

## 1.19: storage on small devices, and downloaded subtitles (caps written before building)

The owner (2026-11-30): Fire TV Sticks and similar boxes have about 5 GB usable. Every file Cats Eye keeps has a hard
cap, the caps shrink on a small or full device, and the oldest entries go first when free space runs low.

**Audit (1.18, what is on disk and what bounded it).** Images `cache/img` 160 MB (60 in Light mode), 7-day LRU.
TMDB answers `cache/tmdb` 8 MB / 600 files. Where to watch `cache/watch` 1 MB / 500 files. Service lists
`files/services` 4 MB / 120 files. IMDb `files/imdb` two TSVs read at most 512 KB each, 5,000 ids. ESPN team cards
`cache/espn`: one small JSON per known team (the team list bounds it, about 150). Guide `cache/guide/<account>`: index
up to 400,000 programmes plus up to 64 MB of descriptions, the same again for an extra guide, and one folder per
account ever signed in (never removed). Catalog copy `files/catalog/<account>.bin`: one per account ever signed in
(never removed). Downloaded subtitles `files/subtitles`: no cap. Sync-nudged copies `cache/subtitle-sync`: no cap.
Update downloads `cache/update`: deleted after handing to the installer, but a download interrupted by a crash or a
power cut stayed until the next update. Media3: no disk cache (streams aren't cached). The sync records, profiles,
hub keys and preferences are the viewer's own data and are not caches.

**Size classes** (`StoragePlan.tier`, from StatFs on the app's data partition, read at start and at most every 5
minutes after): **Normal** (total at least 16 GB and free at least 1 GB), **Small** (total under 16 GB, or free under
1 GB) and **Low** (free under 300 MB, the floor). Hard caps per class:

| Store | Normal | Small | Low |
|---|---|---|---|
| Images (`cache/img`) | 160 MB (Light 60) | 40 MB | 10 MB |
| TMDB answers | 8 MB / 600 files | 4 MB / 300 | 2 MB / 150 |
| Where to watch | 1 MB / 500 | 1 MB / 250 | 0.5 MB / 120 |
| Service lists | 4 MB / 120 | 4 MB / 120 | 2 MB / 60 |
| Guide descriptions / programmes (each guide) | 64 MB / 400,000 | 16 MB / 150,000 | 8 MB / 100,000 |
| Guide folders | this account only | this account only | this account only |
| Catalog copies | this account and the last other one | this account only | this account only |
| Downloaded subtitles | 200 files, 40 MB, 90 days | 200 files, 20 MB, 90 days | 100 files, 10 MB, 90 days |
| Sync-nudged subtitle copies | 20 files, deleted at start | 20 files | 5 files |
| Update APK | deleted at start (after any install), at most one | same | same |

- **Subtitles:** at most 200 files and nothing unused for 90 days. "Used" is the file's modified time: saving sets
  it and reusing a cached subtitle touches it, so the age is from last use, not download. Pruned at app start and
  after each save, oldest use first. Clear cache still keeps them. Settings > Advanced > Storage shows
  "Subtitles: N files, X MB".
- **The floor:** when free space drops under 300 MB the class becomes Low and every cache is trimmed to the Low caps
  at once, oldest first (checked at start, after each image trim, after a guide save and after a subtitle save).
- **Settings > Advanced > Storage** also names the class when it isn't Normal ("This TV is short on space, so
  caches are kept smaller.").
- **Worst case** (every cache at its cap, two guides, the largest catalog seen on the garage Shield): reported in
  the 1.19 release notes for an 8 GB device (Small) and the Shield (Normal). `StoragePlanTest` checks the classes, the
  caps, the subtitle prune (count, age by last use, bytes) and the sums.

## 1.19.1 hotfix (living room bugs, the owner on 1.19, 2026-11-30; fixes only, no design changes)

- **Match frame rate default is "Movies and shows only".** Every display mode switch is an HDMI re-sync: the TV goes
  dark for a second and the HDMI audio device drops and comes back. Live TV no longer switches unless the viewer picks
  On. Only the default changed; a saved choice is kept. Leaving a movie or show puts the TV back at once, as part of
  the Back, not 2.5 s later while browsing; live keeps the 2.5 s grace (guide and back). `FrameRateMatchTest`.
- **No sound on EAC3 after a switch.** During the re-sync the sink reports no AC3 or EAC3 passthrough, and Media3's
  track selector, with its default `allowInvalidateSelectionsOnRendererCapabilitiesChange = false`, never looked
  again, so the EAC3 track stayed unselected. Both players use a selector with it on (`catsEyeTrackSelector`): when the
  capabilities come back, audio is re-selected. As a second line, 2.5 s after a switch the players re-select audio once
  if it still can't play (`reselectAudio`). "Audio format not supported" waits 4 s and is cancelled by a re-selection
  that can play. `AudioReselectTest`.
- **Hold OK** in both players: any key repeat, the system's long-press flag, or the key held 450 ms counts (it was
  only a key-down with repeatCount exactly 1). `OkHold`, `OkHoldTest`.
- **Options over the Game Companion.** The companion was drawn after the player's menus and covered them; it is drawn
  before them now. Back steps out one level at a time: the panel's top menu (Compact's tab row, Full's top bar), then
  its content, then the video, then the panel closes; right after the panel opens, one Back closes it (1.19 took two:
  the first only moved focus to the video). Back never leaves the game. `CompanionBackTest`, `GcShotsTest`.
- Review 1.19.1 fixes: in the companion panel OK acts on the key-up of a tap, so a hold opens Options without running
  the focused row; from the panel's top menu Back goes back to where focus came from (the video or the content), and
  an arrow from the video into the panel counts as a move; the guide's preview uses the same track selector as the
  players; both players ignore an OK key-up whose key-down they never saw; the audio warning's 4 s wait restarts only
  when the problem itself changes.

## 1.20: Movies and Shows without the jump, service rows (targets written with the build)

The owner on 1.19 (2026-11-30): "when i go to movie or tvshows it kind of pushes the hero up/down and puts the continue
watching row at the top of the screen and also all those filter bubbles ie netflix hulu etc are not great looking -
remove them - not sure id really use the filter that much or find a better way to present those minimally". And:
"i prefer minimal presentations so cut what you think is not needed - but sometimes being minimal means condensing
things too not get rid of".

- **No jump.** Movies and Shows open with focus on the first row's first card and the hero up, in both Sizes and every
  Look. The hero stays while focus is anywhere in the first row. It slides away (the 1.19 400 ms slide) only when focus
  goes to the second row or deeper, and comes back, with the rows back where they opened, when focus returns to the
  first row, the hero or the nav. Home is as in 1.19.
- **Comfortable's short hero on Movies and Shows.** 1.19 opened these tabs in Comfortable with the hero already away
  (review C3: a focused poster didn't fit under the hero and chips). Now the hero there takes the Compact form (title
  with its meta, one line, the buttons) at Comfortable's 48 dp pills: Compact's block plus 14 dp. Measured
  (`DensityTargetTest`, Cinematic, font scale 1.0): hero zone 206 dp (was about 290), Library rail 196; at 1.15, 224
  and 214. The focused first-row poster is whole at open and after Up from the second row.
- **Service chips are gone.** The chip bar (All, Netflix, Prime Video ...) and its Originals / Everything / Top 10
  views are removed from Movies and Shows. In their place, one row per service that has titles in this tab: "On
  Netflix", "On Hulu" ... (its originals and everything it streams now, each title once, in the order the rows list
  them, at most 40), most matches first, placed after the first three rows. Same data (`ServiceSync`, TMDB lists
  matched to the library). No new chrome; a service with no titles has no row. Home's "Top 10 on Netflix this week"
  row is unchanged. `NetflixTop10Test.serviceRowsOnlyForServicesWithTitles`.
- **Tests:** `DensityTargetTest` no longer draws fake chips. It now requires the hero up at open on Movies and Shows
  (every Look but Clean pills, which has no hero there), a whole focused card at open, the hero away after Down, and
  the hero back with a whole focused card after Up to the first row (`*_row1` shots). Shots in `previews/1.20/`.

### 1.20 minimal pass (condense before delete; the owner approved all eight items)

| # | Where | Before | After | Why |
|---|---|---|---|---|
| 1 | Cinematic top bar | Search, Settings gear, clock at 18 sp, profile chip | Search, a smaller quieter clock (16 sp, 75%), profile chip; Settings is in the profile menu (OK on the avatar: profiles, Manage profiles, Settings). The gear stays only when there is no profile. | One icon fewer; Settings is one step from the avatar |
| 2 | Hero buttons | Play, a "Details" / "Episodes" pill, + | Play, a round icon that shows "Details" or "Episodes" beside it only while focused, + | The label is there when it matters |
| 3 | Hero meta | year · genre · S1:E3 and a yellow IMDb tag | one quiet line: year · genre · S1:E3 · IMDb 8.3 (details pages keep the tag) | No separate badge |
| 4 | Top 10 row | 112 sp outline numbers beside each poster | a small "#3" badge on the poster's top right corner | The row fits as many posters as any other row |
| 5 | Row titles (Compact) | 22 sp, title weight | 20 sp semibold, slightly muted (Comfortable keeps 24 sp) | The posters lead |
| 6 | Continue Watching (wide cards) | "25 min left" under every card | the progress bar on every card; the time left only on the focused card, in a chip on the art | The row is a line shorter |
| 7 | Game Companion tabs (Compact) | filled pills | plain text tabs, an accent underline on the selected one; the focused tab keeps a solid highlight | Like the top nav; focus stays visible |
| 8 | Live player info bar | channel art 176 x 99, name, then a Now line, a progress bar and a Next line | one line (number, name, what's on, its times, quality, feeds, favorite) and the progress line; art 96 x 54 | Next is in the guide (Left) and in Hold OK (Remind me) |
| | Movies, Shows | Service chip bar under the hero | "On Netflix" ... rows after the first three rows | Same use, no chrome; the owner asked |
| | Details (Cinematic) | Accent kicker line "MOVIE · HORROR" over the title, then "1968 · 1h 36m" | One meta line "1968 · 1h 36m · Horror" | The page already says what it is |
| | Live player, Hold OK | Feeds inside Channel tools (two steps) | "Feeds (N)…" in Options itself; the info bar says "3 feeds · Hold OK" | Condensed path to a feature people use |
| | Game Companion | Found "by accident" (owner) | for 4 s after focus enters the panel one quiet line: Compact "▲ Tabs at the top · Back steps out", Full "Menu: Back, then ▲" | Discoverable, no new chrome |

Item 1's thin bar (added after review 1.20): with focus in the rows (the hero away) Cinematic's top bar slides up with
the hero and fades to a 12 dp band with a faint 2 dp line across its bottom (the cue that the menu is up there), and comes back with the hero (Up to the first row, the hero
or the nav). `DensityTargetTest` checks it shrinks in the rows and comes back. Not done from the list: item 3's
runtime and season count (the hero has no runtime or season count without a details request per title; the details
page shows both); item 7's one-line score header is already one line in Compact (the strip under the video); Full
view's top bar was left as designed (stadium). Close calls left out, as the owner said: removing the clock, hiding row
titles. Suggestions: an opaque Options panel over the Game Companion (its column text shows faintly through the
translucent panel); the compact hero's category fallback line ("STAFF PICKS") in capitals could be quieter.

## 1.20: VOD player key map (owner on 1.19: "pausing and clicking around on a show seems clunky and glitchy, like I'm on episodes at the bottom but it might be fast forwarding")

Found on the garage Shield (1.19.1, QA profile, a real multi-episode show): with the controls hidden, Down faded them
in and tried to focus the episode row once, 30 ms later, before the row was there; it gave up at 230 ms and the row
stayed unfocused, so the next Right scrubbed and OK paused. In the row, Right past the last button seeked (+35 s over
three presses). From the code: a held Left or Right grew its step by the count of key repeats (a two-second hold at
the system's 50 ms repeat jumped over half an hour), the seek fired 650 ms after the last repeat even while the key
was still held, and an OK key-up whose key-down went to a button or a menu paused or played.

| State (where focus is) | Key | Does |
|---|---|---|
| Video (controls up or hidden) | OK | Play or pause (an error: try again; Skip intro up: skip) |
| Video | Hold OK | Options (audio, subtitles, picture, sleep) |
| Video | Left / Right, tap | Thumb back or ahead 10 s; the seek happens 650 ms after the last tap |
| Video | Left / Right, held | Thumb moves every 150 ms: 10 s steps for the first 2 s held, 30 s up to 4 s, then 60 s; the seek happens only after the key is let go |
| Video | Down | Episodes: the episode row (focus on Next episode, or Episodes); a paused movie with a cast: the cast row; else Options |
| Video | Up, Info | Show the controls |
| Video | Back | Leave the player (the position is saved) |
| Video | Play/Pause, Rewind, Fast-forward, Next/Previous | Play or pause; scrub; next or previous episode |
| Episode row | Left / Right | Move between Previous, Next episode and Episodes; at either end stay put (never a seek) |
| Episode row | OK | That button (play the previous or next episode, open the Episodes tray) |
| Episode row | Up, Back | Back to the video's controls |
| Episode row | Down | The Episodes tray (or the cast row when paused with a cast) |
| Episodes tray | Left / Right, Up / Down | Move in the tray; Up from the top row or Back closes it |
| Any | An OK key-up whose key-down went elsewhere | Nothing (1.19 paused or played) |

- The controls don't hide while focus is in the episode row (by its real focus, not only the flag).
- Down from hidden controls waits for the row to be there and focuses it (every frame, up to 1 s); keys pressed in
  between go to the row, never to the video.
- `VodKeysTest` (OK key-up, Left/Right in the row and on the video, the hold's step and throttle). `ScrubRules`,
  `VodKeys`.
- The Episodes tray closes on one Back (found in the garage pass: Back only moved focus out of the tray, a focus
  "exit", and the tray stayed over the video; it is trapped like the other panels now).
- Garage pass: `docs/reviews/vod-pass-1.20.md`. Real key holds can't be injected from the shell on this Shield (the
  remote's input device refuses `sendevent`); `input keyevent --longpress` gives a key-down, one repeat with the
  long-press flag and a key-up. Longer holds rest on `VodKeysTest`.

### Review 1.20 fixes (docs/reviews/review-1.20.md)

- V1: a held Left/Right ends on its key-up wherever focus is (a Next card or a menu that opened meanwhile), and if no
  Left/Right event comes for 1 s the hold counts as let go and the seek happens. A new title starts with no scrub left
  over; a card or menu taking focus ends a hold.
- V2 and T1: the player routes Left/Right through `VodKeys.leftRight` by where focus really is (video, episode row,
  cast row, other). In the episode row it moves between the row's own buttons by hand (`VodKeys.rowMove`), never by
  the 2D focus search, so paused with the cast row below, Right at the row's end stays put; Left/Right in the cast
  row are the cast row's, never a seek.
- V3: one hold moves the thumb at most 10 minutes (`ScrubRules.MAX_PER_HOLD_MS`).
- S1: the profile menu scrolls with focus, so Settings is reachable and on screen with five profiles at font 1.15
  (`ProfileMenuTest`).
- R2: the service rows are built off the main thread (only rows built from the current list are shown).
- R3: the dead "Not in your library" panel call on Browse is gone.
- D2: a focused Continue Watching card's time left and its S4:E3 chip share one top line (the time left ellipsizes),
  so they never overlap.
- The compact hero's stand-in line names the category in sentence case ("Staff picks"), muted (`HeroCategoryTest`).
- L1: in the live player's Hold OK, Feeds comes after Start over and Last channel, so those keep their places.

### Review 1.20 B fixes (docs/reviews/review-1.20-b.md)

- B1: picking an episode in the Episodes tray puts focus back on the player once the tray has gone (the trapped tray
  refused the request made from inside it), so the next OK pauses; closing the tray with Back puts it back on the row.
  Previous episode from episode 2, or Next episode onto the last one, removes the clicked button: focus moves to Next
  episode, else Episodes.
- B2: the "On Netflix" ... rows don't blink out when the rows rebuild (a sync, a guide refresh, My List): the last
  build stays spliced in, keeping only titles still in the rows, until the new one is ready; it is kept per tab, so
  coming back from a title opened in a service row finds that row and focus returns to it (`lastServiceRowsStaySplicedIn`).
- B3: Play/Pause, Play, Pause, Rewind and Fast-forward work wherever focus is in the movie and episode player (the
  episode row, the cast row, the tray), not only on the video.
- B6: the profile menu's scrolled content is clipped inside the panel's padding.
- B7 and H1: the hero's Details / Episodes button keeps the width it has with its label shown, so the + beside it
  never moves; Episodes has a list icon.

## 1.21: runs well on cheap boxes (1 to 2 GB Fire TV Stick, cheap Google TV)

No breaking changes: the hub protocol, saved data and the oldest Android version are as in 1.20.

- **Decoded art in memory** (`MemoryPlan`, `Images`): Full mode (the Shield) keeps 1.20's 64 MB cache and 1.20's decode
  sizes. Light mode or a low-RAM device: the cache is a twelfth of the app's memory class, between 12 and 64 MB, and
  pictures decode at the (Light, two-thirds) target size (the decoder scales after power-of-two sampling; 1.20 kept up
  to 2x the target). On the system's memory warnings: UI hidden keeps half, running low or critical keeps a quarter and
  decodes as in Light mode for 5 minutes, background or complete drops it all (it reloads from the disk cache).
  Switching Performance in Settings resizes the cache at once. Settings > Advanced shows "Pictures in memory: N of M
  MB". Light mode turns on by itself on a low-RAM
  device, under 1.6 GB of RAM or a memory class of 128 MB or less (as since 1.13). `MemoryPlanTest`.
- **Fewer rows held** (Light mode only): when the rows column composes the next row ahead of time, it composes only
  that row's first card (Compose's default is two), so less art is decoded for a row that isn't on screen yet.
- **Codec check** (`VideoSupport`): when a stream offers several video variants, Media3's selector already picks one
  this TV can decode. When this TV has no decoder at all for any of them, the player stops at once and shows "This TV
  can't play this video: It's HEVC 4K, and this TV has no decoder for it. Try another feed or channel, or a lower
  quality version." (a movie or episode: "Try another version of this title if there is one.") instead of a black
  screen. A track that only exceeds what the decoder declares (level, size, frame rate) still plays, as in 1.20; TV
  decoders often under-declare. If such a track then fails with a decoder error, the same message shows instead of a
  retry loop, and live doesn't reload it as m3u8 first. A live feed test counts a feed with no decoder as a failed
  feed; a feed the TV plays is never failed by this check. The log names only the codec and size, and the Playback
  doctor's error log gets a line. `VideoSupportTest` (exceeds is not a message before playing).
- **Storage:** the 1.19 size classes are unchanged and still apply (images 40 MB on a small device, 10 MB under the
  floor).
- **Cold start budget:** first usable screen (the frame after the saved catalog opens with Home's rows, or the sign-in
  screen), reported by the app as "Fully drawn", at most 4 s median on the low-end emulator profile (`tv_firestick`:
  1280 MB RAM, 1080p at 320 dpi; Android TV 16) with the large demo catalog. `tools/cold_start.py --serial
  emulator-NNNN` measures it (emulators only) and fails over the budget; its tests run in `scripts/release.sh`.
- **Measured** (debug builds, `tv_firestick`, Light mode on by itself, large demo catalog; open, browse Home, Movies and
  Shows six cards across five rows each, force a GC, then `dumpsys meminfo`; five runs, medians):

  | | 1.20.0 | 1.21.0 |
  |---|---|---|
  | Total PSS (median, range) | 204 MB (171 to 213) | 205 MB (175 to 213) |
  | Java heap | 25.8 MB | 25.9 MB |
  | Native heap (median, range) | 82.9 MB (46.7 to 85.6) | 84.6 MB (50.5 to 85.8) |
  | Decoded bitmaps | 52, 13.0 MB | 52, 12.7 MB |
  | Startup, catalog open (app's own log, 7 runs) | 1.67 s | 1.61 s |
  | First usable screen ("Fully drawn", 7 runs) | not reported | 2.45 s (`cold_start.py`), 2.57 s |

  No measurable change on the emulator: the demo catalog draws most of its art in code and holds only about 13 MB of
  decoded bitmaps, under even the smaller cache, and its pictures are already near the display size. The fixed cost
  (code about 90 MB, native heap that isn't bitmaps) dominates. On the garage Shield with a real catalog (release
  builds, QA profile, not Light mode, three runs each, no forced GC: a release build can't be told to collect):
  total PSS 463 MB (427 to 497) on 1.20.0 and 451 MB (406 to 465) on 1.21.0, inside the run to run spread. What the
  display-size decode saves per picture (computed from `Images.sampleFor` and `MemoryPlan.scaleTo`, RGB_565):

  | Picture | Normal: 1.20 to 1.21 | Light: 1.20 to 1.21 |
  |---|---|---|
  | Poster 342 x 513 | 342 KB to 117 KB | 85 KB to 52 KB |
  | Poster 500 x 750 | 183 KB to 117 KB | 183 KB to 51 KB |
  | Backdrop 1280 x 720 | 1800 KB to 1012 KB | 450 KB (no change) |
  | Logo 512 x 512 (ARGB) | 1024 KB to 400 KB | 256 KB to 177 KB |

### Basic remote audit (D-pad, OK, Back, Home, Play/Pause only)

A Fire TV Stick's basic remote has no Menu, Info, Guide, channel, number, Captions or Last keys. Every action that one
of those keys does, by screen, and the basic-remote path to it (read from the 1.20 code, the thin nav included):

| Screen | Key | Basic-remote path | Result |
|---|---|---|---|
| Browse (Home, Live, Movies, Shows, every Look) | Menu: View options (Jump to a row, sort, card size, grid) | Hold OK on a card: "Jump to a row, view…" | Fixed in 1.21 (was Menu only) |
| Browse rows | (Left on a row's first card opened the row jump list) | Hold OK on a card: "Jump to a row, view…" > "Jump to a row" (or Menu). Left there now stays put | Changed in 1.22.2 (owner: the pop-out didn't belong) |
| Browse, the hero | (Episodes / Details and + My List buttons beside Play) | Hold OK on the hero's Play or Resume: Details, Add to My Shows / My Movies, Remove from Continue Watching | Changed in 1.22.2 (one-button hero) |
| Live | (Guide and Sports were tabs) | Up from Live's first row to the view switch: On now, Guide, Sports, then OK. Hold OK on a channel: "Show in Guide" | Changed in 1.22.2 (four tabs) |
| Sports Now, Search | (no View options; Search's old "Jump to a row" did nothing there) | Not offered | Fixed in 1.21 (review S2) |
| Browse | Settings, profiles | Up to the top bar (the thin bar comes back), Right past Search to the avatar, OK: profiles, Manage profiles, Settings | OK |
| Guide | Menu: filter menu | The All / Sports / Favorites chips (Up from the first channel); the Categories button | OK |
| Guide as Home | Menu: Home menu | Back at "now" opens the Home menu | OK |
| Guide | CH+ / CH-: page | Hold Up or Down (from the third repeat it moves 5 rows) | OK |
| Live player | Menu, Captions: Options | Hold OK | OK |
| Live player | CH+ / CH-, Rewind / Fast-forward | Up / Down | OK |
| Live player | Guide | Left | OK |
| Live player | Last channel, Previous | Right (or Hold OK > Last channel) | OK |
| Live player | Info | OK, or Play/Pause | OK |
| Live player | 0 to 9: channel number | Hold OK > Channel tools > Channel number | OK |
| Live player | Feeds | Hold OK > Feeds (N) | OK |
| Movie / episode player | Menu, Captions: audio, subtitles, picture, sleep | Hold OK (or Down on a movie with no cast row) | OK |
| Movie / episode player | Info | Up | OK |
| Movie / episode player | Next / Previous: episodes | Down to the episode row: Previous, Next episode, Episodes | OK |
| Movie / episode player | Rewind / Fast-forward | Left / Right (tap or hold) | OK |
| Details, episode card (Looks) | Menu: watched menu | Hold OK, or "⋯" | OK |
| Details, episode card (classic layouts) | Menu: watched menu | Hold OK | Fixed in 1.21 (was Menu only) |
| Settings > Hidden | Menu: jump to the action bar | Right from a ticked row | OK |
| Game Companion | Menu: Full view | Options tab: "Full view" | OK |
| Everywhere | Back | Back (one level at a time) | OK |
| Everywhere | Home | The system's Home (the position is saved) | OK |

`BasicRemoteAuditTest` checks the two fixed paths, the key-up rule for the classic episode, and that a pending ask is
dropped on any screen change; from 1.22.2 also that Left on a first card stays put with Jump to a row still in Hold OK,
that the hero's Details and My List are in its Hold OK menu, and that Guide and Sports Now are one OK from Live.

### Media3 FFmpeg audio extension (AC3 / EAC3 in software): evaluated, not added

What it would do: Media3's `decoder_ffmpeg` module adds an FFmpeg audio renderer, so AC3 and EAC3 decode in software to
PCM on a box that has no Dolby decoder and nothing to pass the bitstream to. The two 1.19.1 no-sound cases were route
changes (fixed by re-selecting audio on a capability change), not a missing decoder, and the player already says so
when none of the audio can play here. Evaluated on 2026-12-01 for the owner's decision; nothing was added.

- **Build effort:** Google's instructions build it locally from source (the module's README: FFmpeg checkout, the
  Android NDK, a build script per ABI). No official Google Maven artifact was found. This Mac has no NDK installed.
  Work: pin an FFmpeg release, script a decoders-only build (ac3, eac3, maybe truehd and dca) for arm64-v8a and
  armeabi-v7a (x86_64 for the emulator), wire it into Gradle and `scripts/release.sh`, and expect the scanners
  (MobSF) to report the new native library. About a day, plus a rebuild for each FFmpeg security release.
- **APK size:** not measured (no NDK here). Estimate for a decoders-only build: about 1 to 2 MB per ABI, so 2 to 4 MB
  on today's 12.4 MB release APK, mostly in the two ARM ABIs.
- **Licensing:** FFmpeg built without `--enable-gpl` or `--enable-nonfree` is LGPL 2.1 or later; Media3 is Apache 2.0.
  Shipping it means its license text and notices in the app, the exact FFmpeg source on offer, and a separate shared
  library people could replace (the module's `.so` does that). Third-party prebuilt artifacts exist (Jellyfin's
  `media3-ffmpeg-decoder` lists GPL v3; NextLib) and are not suitable. Dolby patent status for EAC3 was not checked.
- **Project rules:** CLAUDE.md allows only AndroidX, Media3 and Kotlin. The module is Media3's, but it bundles FFmpeg's
  native code, so this is the owner's call, not a build choice.
- **Recommendation:** not in 1.21. Revisit if a real box shows its no-audio notice on AC3 or EAC3,
  which would name the gap the extension fills.

### Review 1.21 fixes (docs/reviews/review-1.21.md, review-1.21-b.md)

- B1: the codec check counts "exceeds capabilities" as playable before playing (`isTrackSupported(i, true)`); only a
  real decoder error makes the strict check decide. It no longer fails the feed itself; a feed test fails a feed only
  when the TV has no decoder for its video.
- B2: Hold OK on a classic details episode opens its menu on the OK key-up (`runAfterOkUp`), like every other Hold OK,
  so the held key can't press "Mark watched".
- S3/S1-b: Full mode keeps 1.20's decode sizes; the display-size decode is Light and low-memory only.
- S4/S2-b: Full mode keeps the 64 MB cache; the memory-class share is Light and low-RAM only. Settings > Advanced shows
  the cache's use and size.
- S2/S3-b: "Jump to a row, view…" is offered only on rows screens (not Sports Now or Search), and any screen change drops
  a pending ask.
- NITs taken: the movie wording; `cold_start.py` fails when more than one run in five misses "Fully drawn"; the m3u8
  reload skipped for an undecodable video; Playback doctor log lines for the codec check; a 1440p label; the shadowed
  `small` renamed; a background trim no longer makes later decodes small; switching Performance resizes the cache and
  the lists now; Search gets Light's prefetch; the row lists' no-op prefetch setting removed. Not taken: a size suffix
  in the cache key (after a running-low window, small pictures stay until evicted; rare, and they reload sharp after
  eviction); a Compose test for the classic Hold OK (checked on the garage Shield instead).

## 1.22: the pinned hero (targets written with the build)

The owner on 1.21 (2026-12-01, a photo of Home on the living room TV and a video of Prime Video's TV app): "i like how
it mostly keeps the hero stuff on the top / we loose that in ours as we navigate down". Then: "its hard to tell what
some of these show are movies are - just from album art alone - i know i can click into them but thats an extra step".
In 1.21, once focus went down a row, the hero slid away and the screen was only rows (posters with no names).

**Pattern (Prime Video's TV app).** The top of Home, Movies and Shows stays a hero band the whole time. With focus in
the rows it shows the focused title: its backdrop, the title (the TMDB logo when cached, else the title as text, never
the poster alone), one meta line that says what it is, two lines of description and a small note line. The rows scroll
under it, the focused row at the top of the rows area (the 1.17 pivot), and the tab bar thins to 1.20's 12 dp band.
- **Meta line** (`HeroMeta`, `HeroMetaTest` in `Release122Test`): Movie · up to two genres · year · runtime · content
  rating · IMDb; Series · genre · year · N seasons (or the S1:E2 being watched); Live · league or category · what's on
  now · its times. TMDB's details the app already fetches for the hero (genres, runtime, seasons, rating, cast).
- **Description:** TMDB's overview (or the provider's plot); none: the genre and the first two cast names ("Drama.
  With Harrison Ford and Ryan Gosling."); none of that: the category, quietly. Channels: what's on next.
- **Note line** (Prime's "Included with Prime"): the one most useful fact: Resume · 38 min left, N new episodes,
  #3 in the Top 10 on Netflix this week, ✓ Watched, ✓ In My List; a favorite channel. Empty otherwise (its height kept).
- **Timing:** the text follows focus at once (the catalog's own fields, plus TMDB details this run already looked up,
  `Tmdb.peek`; never the previous title's). The backdrop and new TMDB lookups wait until the remote rests 300 ms and no
  D-pad key is held (`HeroState.artFollowed`), then cross-fade (700 ms);
  Light mode (and low-memory boxes, which turn it on) swap at once with one backdrop decoded, never two.
- **Nothing under the cards.** The hero names the focused title; cards stay as they are (condense, don't clutter).
- **No movement:** the hero's place is the same height at rest and with focus in the rows (the nav gives its room to the
  hero's text), so the rows never move between the two. Movies and Shows still open with focus on the first row and
  the hero up (1.20, no jump). Up from Home's first row goes to the hero's Play.
- **Kept:** service rows, Top 10 badges, Continue Watching progress, Hold OK menus, the 1.21 basic-remote paths, the
  1.19 bottom fade under a cut last row (always on now that the hero stays), the last row reachable (the rows list keeps
  240 dp of room under its last row, so the last row pivots to the top like any other).

| On the 960 x 540 dp canvas, font scale 1.0 | Compact | Comfortable |
|---|---|---|
| Hero place (screen top to the rows), at rest and in the rows | 1.21's compact hero zone, about 180 (33%); at most 198 at font scale 1.15 | the short hero (1.20's Movies and Shows form) on Home too: about 206 (38%) |
| Hero text in the rows | title 40, meta 24, description 2 lines of 20 sp, note 24 | the same |
| Rows under it, focus in the rows | at least 2, the same rows area as at rest (the next one fades in under the last) | at least 1 whole row, never a cut-off focused card |
| Art band (Cinematic) | 58% of the screen, full strength in the rows (no 1.19 dim and lift) | 62% |

Why not Prime's 55% band: Prime's rows are 16:9 cards (about 100 dp tall); ours are mostly posters (156 dp in Compact).
A 55% band would leave one poster row and no peek, which is what the owner disliked in 1.18. The art still runs 58% of the
screen behind the rows, so the band reads as Prime's.

**Hero setting.** Settings > Appearance > "Hero while browsing rows": Stays at the top (default) or Slides away (1.19 to
1.21's slide-away hero, unchanged, Comfortable's tall Home hero included). Stored per profile with the Look
(`cfg/look` gains `"hero"`; a record without it is Stays at the top). Clean pills (no hero over the rows) and the
classic layouts are as before.

## 1.22: problem log, frame rate before the sound, hub down, service rows switch, guide order

**Problem log** (`ProblemLog`, a capped ring file `files/problems/problems.log`: at most 500 entries or 1 MB, trimmed to
90% when either is passed). Crashes (the class and our first stack frame, never the message), live stalls, rebuffers,
audio output and decoder errors (AudioTrack error numbers), "Audio format not supported", HDMI audio caps dropping and
coming back, video decoder errors, player errors, display mode switches and restores with the reason, and each start's
time to first audio. Each entry: time, kind, what, the screen, the title or channel name, the formats ("HEVC
3840x2160 23.976 fps, EAC3"), the display mode and the app version. Nothing leaves the TV and nothing else is kept
(details pass `ErrorLog.redact`: no addresses, logins or tokens). Read it with `tools/problem_log.py --serial <serial>`
(one read-only `dumpsys activity provider` against the non-exported `ProblemLogProvider`; it never opens the app),
logcat tag `CatsEyeProblem`, or Settings > Advanced > Playback problems (newest 12, Clear).

**Frame rate before the sound** (living room on 1.21, EAC3: the sound started, the TV switched to 23.976 and the
sound cut out for a moment). A movie or show now starts the way Netflix and Prime Video do: the title's art and no
sound while the rate is decided and the TV switches, then it plays.
1. A rate remembered for this title (`RateMemory`: by episode or movie, the series as a fallback, 400 titles, least
   recently used dropped) switches the TV before anything is prepared.
2. Else the stream's declared rate, as soon as its tracks are known (prepared but paused, audio off).
3. Else the picture plays silently under the art and the rate is measured, for at most 3 s; not known by then, it
   starts without switching, as before.
4. After a switch it waits for the HDMI audio to drop and come back (`HdmiSettle`: back plus 300 ms; no drop within
   1.5 s, it carries on; never more than 6 s from the switch request, for sound systems slower than the garage TV).
   1.22.1: no drop within 3 s, and the audio device leaving counts as a drop (see the 1.22.1 hotfix below).
5. Back to the resume point (exact; nothing was heard), audio on, play. Live channels are as before (Movies and shows
   only by default).

**Holding the mode** (living room: a long black screen leaving a video, and the blip again going back in). The matched
mode stays while the viewer is on that title's page and when they go back in at the same rate (no switch at all). It
goes back at the next navigation away (browse rows, Home, Live, Guide, Search, Settings: `DisplayHold`), when the app
leaves the screen, when a title at another rate plays, or after 10 minutes with nothing playing; never as the video
closes. Leaving a player stops it at once and releases it after the next screen's first frame (`releaseAfterFrame`;
the release blocked the main thread). Replaces 1.19.1's "put the TV back at once when a movie closes".

**Hub down** (`HubWords`): one wording everywhere, "Can't reach your home hub", followed by what still works. Browse
screens with rows: one quiet line top right, "Can't reach your home hub · showing rows saved on this TV". With no rows:
that line and a Try again button instead of "No movies on this account". (Playing with the hub down: "1.50".)

**Service rows switch:** Settings > Appearance > Streaming services: "Service rows on Movies and Shows" (on by default).

**Guide order:** the All view leads with "Your channels": the profile's favorites, then its recently watched channels,
at most 20 (`GuideOrder`); they leave their usual sections, so every channel is listed once and the full list follows.

### Review 1.22 fixes (independent review, PASS with two MEDIUM)

- A gate is numbered per start; an older start's gate never turns on the sound of a newer one (an episode picked from
  the tray, Retry, a lease coming back). While gated, play, pause and seek keys wait (Back still leaves), the resume
  point saved is the start's, never the silent measuring's.
- Only a movie or show's mode is held to the next navigation; live TV keeps its 2.5 s grace (`forTitle`).
- Remembered rates carry a short hash of the provider's host; the stream's declared rate overrides a remembered one,
  and only a declared or measured rate is ever written.
- Any switch or restore in the last 3.5 s counts for the HDMI wait (a restore at Home just before a play).
- A player's release also runs after 1 s when no frame comes (display off), exactly once.
- The slide-away hero follows after the rest as in 1.21; a feed switch isn't logged as a rebuffer; Try again on the
  hub-down screen leaves focus on the tabs; one failed sync right after the TV wakes isn't "down" (two in a row are).

### Garage pass (1.22.0 release build, garage Shield, QA profile)

- The garage TV's own mode is 1080p at 23.976, so a 24 fps title (Whalefall (FR), HEVC, EAC3) was used. First play:
  measured 24 fps in 1.6 s under the art, one switch asked for before the sound, first audio 5.6 s after the gate
  started (no HDMI audio drop reported: this TV has no AC3 or EAC3 sink, so the 2 s no-drop wait applied). Back, then
  play again: remembered rate, no switch, first audio 1.2 s. Back to Home: one restore, at the navigation. Two mode
  requests in all (one up, one down); 1.21 asked for one at every play and put it back at every exit.
- Exit: the next screen's first frame 139 to 170 ms after Back; the release (after that frame) took 9 to 16 ms here.
- This Shield's display kept reporting its active mode as 1080p 23.976 through the 24 Hz request, so a physical HDMI
  re-sync couldn't be seen or counted on it; the living room TV is where the re-sync shows.

### Review 1.22 A and B fixes (docs/reviews/review-1.22.md, review-1.22-b.md)

- A-B1: the first-tracks subtitle decision waits for the start gate to turn the audio back on (`SubtitleStart`), so a
  French title in the default mode (subtitles when the audio isn't your language) gets them again.
- B-B1: the hero's TMDB details belong to the focused title: what this run already looked up shows at once
  (`Tmdb.peek`, 200 titles in memory), anything else shows nothing until the remote rests. Never the previous title's
  logo, overview, runtime, rating or IMDb (`HeroSkimTest`). B-B2: only a rested title's IMDb id is learned (no disk
  writes while skimming).
- A-S1: the gate waits for the tracks, not a video track; a title with no video starts at once. A-S2: a rate known only
  from the series is checked against the playing picture and the episode gets its own (corrected) entry; an episode's
  own rate is trusted. A-S3: the HDMI wait (see item 4 above). A-S4: losing the lease while measuring keeps the start's
  resume point. A-S5: the provider prints the log only for `dumpsys activity provider ... catseye-problems`
  (tools/problem_log.py passes it); a bug report's provider dump gets one line and no entries.
- B-S1 to S3, hub down: one quick second try 5 s after a first miss (until then an empty screen says "Checking your
  home hub…", never "No movies on this account"), then at most 2 minutes between tries while it's down, and a screen
  change asks again (once a minute). Any answer from the hub (a sync, a lease) clears it; coming back reloads the
  catalog. The badge shows only beside rows, with Try again; an empty screen says it once. Try again runs on the app's
  scope and waits for a sync already running.
- B-S4: Compact's rest hero keeps S1:E3 (kind, genre, then the episode or the year). B-S5: Slides away shows 1.21's
  words (year · genre · S1:E3); `HeroModesTest` checks it slides away and that, pinned, the last row is reachable and
  whole with its title at the top of the rows. Meta parts that don't fit are left off whole (never "IMDb" without a
  number).
- B-S6: "Your channels" is worked out when the guide is opened from elsewhere and kept while the viewer goes to a
  channel and back, so tuning never moves their place.
- B-S7: pictures retry. Network failures (no connection, timeouts, 408, 429, 5xx) back off 15 s, 30 s ... 5 minutes
  per URL; refused, missing or undecodable pictures wait 10 minutes. The first good download after network failures,
  and the app coming back on screen, bump `Images.epoch`: on-screen cards ask again at once. Loads of one picture are
  shared (`FailPolicy`).
- B-S8: no trailer while focus is in the rows; the pinned band shows backdrop stills. Trailers play in the hero at
  rest, as before.
- Sparse hero (NIT): a title TMDB can't match shows the provider's category as its genre and its star rating, over the
  poster's blurred wash.
- NITs taken: A-N1 (a live mode reused by a title is the title's), A-N2, A-N5, A-N6 (redaction of user:pass@host,
  host:port/path, IPv6), A-N7 (a repeat within 5 s is written once), A-N8 (a switch entry names the mode asked for),
  A-N10, B-N1, B-N2 (a channel keeps the last backdrop), B-N3 ("this TV" on the two device switches), B-N4, B-N9 (a key
  pressed during the gate is dropped whole). Not taken: A-N3 (re-gating after a network blip), A-N4 (LRU order by
  counter), A-N9 (low confidence; watch a living room log), B-N5, B-N6 (a channel listed in two provider sections stays
  in both, as before), B-N7, B-N8.
- Garage pass 2: right after the gate the audio is selected again, so the subtitle decision also waits for an audio
  track to be selected (or for none of the audio to be playable here), and an online search it starts runs on the
  player's own scope (a later track change cancelled it: "Searching OpenSubtitles…" stuck). A picture that fails says
  why in logcat in a few words, never its address, at most 5 lines a minute.
- Garage pass 2 results (1.22.0, QA profile): skimming a row with five quick Rights showed the focused title's own words
  at every step (no earlier title's logo or overview), its backdrop following on rest. François.e (FR), French audio:
  subtitles were turned on and searched online (none exist for it in English). The hub badge was checked in the JVM
  (`HeroModesTest`, set inside the app, never the Pi). Posters didn't fail during this pass, so recovery without a restart
  is covered by `FailPolicy`'s tests and wasn't seen on the TV.

## 1.22.1 hotfix (living room on 1.22.0, 2026-12-01; fixes and one default, no design changes)

Living room log: Match frame rate on "Movies and shows only", Blade Runner 2099 S1:E1 (HEVC, EAC3 over HDMI to a sound
system). Measured 23.976 in 1.6 s, switched before playback; the gate gave up 1.58 s after the switch ("no HDMI audio
drop seen"); AudioPolicy disconnected the HDMI output 1.66 s after the switch, about 75 ms later; the device and its
AC3/EAC3 caps were back by 1.89 s; then "Audio format not supported (EAC3)" and no sound for the rest of the movie.

- **Match frame rate is Off by default** (owner: the black screen every switch brings, at the start and again at the
  stop). A TV that saved a choice keeps it (the living room is set to Off by hand); one that never changed it now stays
  at the TV's own rate. The option stays; its help text says plainly that On means a brief black screen when a movie
  starts and when it stops. `FrameRateMatchTest`, `Release1221Test`.
- **Settling** (`HdmiSettle`): the gate waits at least 3 s for the HDMI audio to drop (was 1.5 s). A drop is the caps
  broadcast saying none or, new, the HDMI output device leaving (`AudioDeviceCallback`, which carries AudioPolicy's
  disconnect). After a drop it waits for the caps to come back (or the device, plus 700 ms when no broadcast follows)
  and then 300 ms with no further drop. Never more than 6 s from the switch request.
- **Re-select when the caps come back.** Any time the HDMI audio comes back while a movie or show is playing (or
  loaded and paused), after 300 ms of quiet its audio is selected again if none is selected or a track is still marked
  unplayable, so EAC3 or AC3 passthrough is picked again. This covers a drop after the first sound. While the gate holds
  the sound, the gate's own turn-on selects afresh. Live TV keeps 1.19.1's re-check 2.5 s after a switch.
- **Watchdog** (`AudioWatchdog`). For 10 s after a display mode switch, "Audio format not supported" or an audio sink
  error, once the HDMI audio is quiet, gets the audio re-selected up to twice, 1 s apart. Still nothing playable while
  the TV's sink reports it takes the format (as in the living room), the TV goes back to its own mode at once, the
  audio is re-selected once that re-sync has settled, and the title is remembered on this TV (`NoMatchStore`, 200
  titles): its next play doesn't switch. When the sink never took the format (the garage TV and EAC3), the switch
  isn't blamed: the usual message stands and matching is kept. The "not supported" message waits while the watchdog
  works. Each step goes to the problem log. Whether the sink takes the format comes from the HDMI plug broadcast, or,
  when the TV sent none (the garage Shield), from asking the system which passthrough encodings it takes now.
- **Why 1.19.1's second line didn't save it:** the one-time re-select 2.5 s after a switch lives in the live branch of
  `rememberRateMatch`; since 1.22 a movie or show returns after the gate and never reaches it. The movie relied only
  on Media3 invalidating its selection when the audio capabilities changed, and it was left with EAC3 marked
  unsupported after the caps came back.

## 1.22.2: breathing room, fewer tabs, a quicker top menu (targets written with the build)

The owner on 1.22.0 (2026-12-01): Home and the sections look "congested"; Prime Video's TV app is the model. Then, approved
in their words ("yeah go ahead and do that", "all five it is", "remove the clock too"): the top menu felt slow; fewer
tabs, fewer Home rows, no hero trailers, a simpler hero, less text on cards, no clock; and the row list that popped out
on Left "doesnt match our astetic".

**Measured on Prime Video's TV app** (their 1600 x 900 capture): content starts about 120 px in (7.5%), only a slim icon
rail outside it; hero lines about 40 px apart (logo or title, badges, meta, two lines of description, a small
"Included" line); about 80 px of nothing between the hero and the first row title; landscape cards about 4.3 across
with even 20 px gaps, the row title 15 px above them; only the focused row whole, the next one peeking in with its
title dimmed.

| On the 960 x 540 dp canvas, font scale 1.0 | 1.22.0 | 1.22.2 Compact | 1.22.2 Comfortable |
|---|---|---|---|
| Side gutter (top-nav Looks: nav, hero, rows, pop-outs) | 40 (4.2%) | 68 (7.1%) | 68 |
| Side gutter after Library rail's rail | 40 | 40 | 40 |
| Movie and show cards (Cinematic, Library rail) | posters 104 x 156 (Compact), 20 gaps, about 7 across | landscape 200 x 112, 14 gaps, 4.2 across | landscape 228 x 128, 16 gaps, 3.7 across |
| Hero place (screen top to the rows), at rest and pinned | about 180 | about 180 plus a 28 dp empty band (rows start near 214) | 206 plus 24 |
| Pinned hero lines (title, meta, 2-line description, note) | 4 dp apart, description 26 sp lines | 8 dp apart, 27 sp lines | the same |
| Row title to its cards / cards to the next row's title | 8 / 8 | 10 / 20 | 12 / 20 |
| Next row while focus is in the rows | whole posters or a cut row | peeks in under the focused row, at least 15% of its cards (measured), its title at 50% | the same |
| Hero buttons | Play, Episodes or Details, + My List, dots | Play or Resume only | the same |
| Top bar | 6 tabs, Search, clock, avatar | Home, Movies, Shows, Live, Search, avatar | the same |

- **Cards.** Every movie and show row in Cinematic and Library rail uses the 16:9 card (1.17's Continue Watching card).
  Its art never costs a request while skimming: the provider's backdrop (most shows), else a TMDB backdrop already looked
  up by this run or an earlier one (memory, then the disk cache, read off the main thread; `Tmdb.offline`). The hero's
  rested lookup teaches the focused card its backdrop (`Tmdb.learned`). A title with no landscape art yet shows its
  poster at full card height on the poster's own blurred wash with the title beside it. **Why not a poster card in a
  taller row:** at the row's height a 2:3 poster is 75 dp wide, so mixed rows would have two card widths and uneven
  gaps; the poster-on-wash card keeps one shape and the even gaps, shows the same poster art, and costs one small extra
  decode (the 40 px wash). Cards decode at `ImgSpec.CARD` (440 px; Light mode asks TMDB for w300). Clean pills keeps
  its posters (its widening card is its identity).
- **Less text on cards:** the progress bar, the Top 10 rank badge, NEW and the watched check stay; the "38 min left"
  chip and the S1:E3 label are gone from cards (the hero says both for the focused card).
- **Kept:** no jump when Movies or Shows open (1.20), the last row reachable and whole (240 dp under it), Hold OK menus
  on key-up, the basic-remote paths (audit table), Slides away (the empty band slides away with the hero), Light mode
  (same card sizes; smaller decodes), Compact and Comfortable.
- **Fewer tabs.** Home, Movies, Shows, Live. Live has a quiet view switch above its rows: On now (Live's rows, led by
  Your Teams and "Sports on Now"), Guide (the full grid; Back returns to Live) and Sports (Sports Now, with the same
  switch; Back returns to Live). The Game Companion is reached as before from a game's channel and Sports Now. Home's
  sports rows (Your Teams, and Sports Now when Settings turns it on) are as before. Nothing saved names a tab, so there
  is nothing to migrate; Guide as Home is a layout and is unchanged.
- **Home, about six rows:** Continue Watching, My Shows, My Movies, Top 10 on Netflix, Recently Updated Shows, Recently
  Added Movies, and the sports rows when they're on. Genre rows, Because You Watched, Top Rated, New Episodes and
  Favorite Channels leave Home (genres stay on Movies and Shows, channels on Live) and aren't worked out at all. A row
  this profile pinned stays pinned; custom rows from the setup file still show. Service rows ("On Netflix") stay on
  Movies and Shows.
- **No trailers in any hero:** the browse hero, and the muted preview on a title's page, are stills only; the Trailer
  button still plays full screen. Settings lose "Play trailers when browsing" and "Trailer previews".
- **No clock** in any top bar (Cinematic, Clean pills, Library rail, classic, a screen's header). The clock stays in
  the guide's info panel beside Now and in the movie player's bar.
- **Pop-outs** (row jump list, Hold OK, View): no opaque panel. A soft gradient from the side over the page, a small
  muted heading, plain text items in the row-title style that highlight like a tab, at the browse gutter (`QuietPanel`,
  `QuietItem`). The jump list drops "N on this screen"; Pin is a small quiet word after the row's name.
- **Top menu speed.** Moving along the tabs never loads a tab (only OK switches; unchanged). Each tab's rows are kept
  with the key they were built from (`AppState.rowsCached`; every input by identity, so a kept list is never stale) and
  the other tabs are built ahead off the main thread once a screen is up (`prewarmRows`; not in Light mode, which keeps
  only the tab on screen). A **Navigation** entry in the problem log for every tab switch and screen open: the time from
  the key to the new screen's first drawn frame, and whether its rows were kept or built (at most 150 kept, newest
  first, so they never push real problems out; `ProblemLog.capNavigation`).
- **Tests:** `PrimeSpacingTest` (shots in `previews/1.22.2/v<version>` for 1.22.0 and 1.22.2; on 1.22.2 it measures the
  gutter, cards across, the focused card whole and the peek), `Release1222Test` (tabs, tokens, the Navigation cap, no
  trailers or clock), `BasicRemoteAuditTest`, `HomeNavTest`.

### Review 1.22.2 fixes (docs/reviews/review-1.22.2.md A, review-1.22.2-b.md B)

- **B-B1, A-S1, A-S7, B-S1: the sports rows have their own minute tick.** Your Teams, Sports Now and the Featured game
  are worked out once a minute off the main thread (single flight) into `AppState.sports` with its own `sportsVersion`,
  and put into Home's planned slots and at the top of Live as the screen shows (`withSports`). A sports change never
  bumps `rowsVersion`, so the kept tabs stay kept. `rows()` is pure (no badge map, no sports refresh), compares its key
  inputs by reference (A-N1), and a tab already being built in the background is waited for or shown from its last kept
  rows, never built twice. Building ahead stops while a player starts, and kept rows are dropped at sign-out (A-N2).
  When a sports row arrives just after Live opens, Live goes back to its top so the row shows. `RowsKeptTest`.
- **B-S2:** Home's Top 10 match is kept per Top 10 list and catalog (and built ahead), so Home's first frame has its
  final rows.
- **A-S2, B-S3:** Settings > Playback problems lists problems only. Navigation lines stay in the file for
  `tools/problem_log.py` (which knows the kind), read "Browse Movies in 112 ms (rows kept), from Browse Home", time from
  the key-up (N12), say nothing about rows for Sports Now (A-N4) and don't reset the repeat filter (A-N13).
- **B-S4:** the hero's place is about a third at both font scales: the empty band under the hero is 16 dp (Compact) and
  8 dp (Comfortable, whose nav top is 16 dp, was 22), and gives back what a larger font adds to the hero. With the hero
  pinned there is no bottom fade over the next row's peek. `PrimeSpacingTest` runs at 1.0 and 1.15, counts only the
  peek above any fade, and checks the hero's place stays at most 42% of the screen.
- **B-S5, A-S3, B-S11: one card design per row.** A row uses landscape cards only when each of its first ten movies
  and shows has landscape art (the show's own backdrop or a TMDB backdrop already known); otherwise the whole row is
  posters at the same gutter and gaps (`CardArt.rowLandscape`). Which titles have art is an in-memory index (`CardArt`)
  fed by every TMDB lookup and by a prefetch that runs only while the remote has been idle 4 s, never in Light mode, at
  most one request every 0.5 s, for the first ten titles of each row on screen; it's kept in a small file written off
  the main thread when it changed. The decision is taken when a screen opens, so a row upgrades between visits and a
  card never swaps design under the viewer. A card's art is chosen from the URL, not the loaded picture: the tile colour
  shows while it loads (no poster, then backdrop).
- **B-S6:** card titles break between words only: 20, 18 or 16 sp, whichever fits the longest word, two lines, then
  an ellipsis (`CardTitle`).
- **B-S7:** Live's switch is a small segmented control (18 sp, one soft capsule, the current view a lighter segment),
  not a second tab bar. Live's info panel, the grid and list views and Sports Now's header and chips are at the 68 dp
  gutter; Sports Now drops its big title under the switch.
- **B-S8, A-N9:** the sports rows (Home and Live) end in an "All sports now" card; Back from Sports Now returns where it
  was opened from.
- **B-S9:** in the row jump list Right from a row's name reaches its Pin; Right elsewhere still closes the list.
- **B-S10, A-S6:** the Hold OK heading (the title the actions act on) is 20 sp in the text colour, and the actions scroll.
- **A-S4:** the Top 10 rank sits top left on landscape cards; NEW and the watched check top right.
- **A-S5:** Clean pills (no hero naming the focused card) keeps the S1:E3 badge and the focused card's time left.
- **NITs taken:** dead code deleted (the hero dots and trailer, the muted preview and its settings, the icon-label
  button, `ShowIfFits`, `TRAILER_REST_MS`), the crash toast reworded ("A trailer stopped the app last time."), the stale
  spec lines and the stale clock check fixed, versions compared by number, Live's Your Teams gets its game badges
  (A-N3), Pin this row uses the kept rows (B-N4), a one-time "Hold OK for Details and My List" on the hero's Play
  (B-N11), the jump list lines up with Library rail's rows (B-N9). Not taken: A-N10 (same as B-S9, taken), A-N11
  (harmless), A-N12 (Back from the Guide lands on the last card: kept, as 1.22.0 did), B-N2 (2 dp spare is measured by
  `PrimeSpacingTest`'s shots, no extra probe), B-N4's sort and `showFullyWatched` costs, B-N7 (View options per screen).

### Measured on the garage Shield (release builds, QA profile, real catalog)

Frame times from `dumpsys gfxinfo framestats` after each key (the same script for every build); "app" is the
Navigation entry the app writes (key-up to the new screen's first drawn frame).

| | 1.22.0 | 1.22.2 first build (b1ca6f5) | 1.22.2 after the reviews |
|---|---|---|---|
| Moving along the tabs (per press, frame) | 21 to 36 ms | 17 to 23 ms | 17 to 20 ms |
| Switch to Movies (first frame / worst) | 286 ms | 113 ms | 109 / 192 ms (app 197 to 234 ms) |
| Switch to Shows | 269 ms worst, 905 ms busy | 113 ms | 113 ms (app 136 ms) |
| Switch to Live | 291 ms | 91 ms | 106 ms (app 138 ms) |
| Switch to Home (first frame; busy span after it) | 1,672 ms; 2,066 ms | 82 ms; 2,270 ms (the Top 10 row popped in) | 147 ms; 482 ms (app 210 ms) |
| Light mode, tab switch (app) | not measured | not measured | 105 to 179 ms, rows built on the main thread in 1 to 24 ms |

The rows are now kept and built ahead, and the clock-driven sports work and the cut Home rows are out of the build, so
a tab's own rows take 1 to 24 ms even when built on the main thread. What's left in a switch is composing the screen and
decoding its art. Cards on the first visit after install were posters; after the TV sat idle on Movies for about a
minute, Home's Top 10 and Movies' New Releases and service rows came back as landscape on the next visit.

### Recheck 1.22.2 fixes (docs/reviews/review-1.22.2-recheck.md, PASS)

- S1: a profile switch, an adult-filter change, a lineup edit or hiding a section or channel drops every kept tab (and
  the sports rows on a profile switch), so nothing of the last person's or of hidden content is served; the next build
  may run on the main thread (1 to 24 ms). `RowsKeptTest.profileSwitchNeverServesKeptRows`.
- S2: cancelling the build ahead (a player opening) stops its loop (cancellation is never swallowed), cancels the
  builds it started and never removes one it didn't; retries are registered too. `RowsKeptTest.cancelStopsBuildingAhead`.
- S3: the idle prefetch counts the remote idle only after 4 s with no key down and none held, checked again before each
  request. S4: Pin in the jump list uses the kept rows' index, as Hold OK does.
- NITs: N1 a background build that gives up re-arms on the next frame; N2 the empty sports slots don't use up Home's row
  cap; N3 the sports tick skips players and runs once more when a kick arrived during a pass; N4 the sports rows are
  cleared at sign-out; N5 the jump list tracks the focused row by index; N6 the Navigation line says "rows rebuilt in
  the background" when kept rows were out of date. N7 (CardTitle cost) and N8 (prefetch covers every row, rate limited
  and idle only) are left as they are.

## 1.23: the sports round (targets written with the build; the owner's spec of 2026-12-06 plus their two additions)

Watching the early NFL games on Full, the owner: "its the ones that are not in this game i want to know and how my
matchup is going"; "not sure i want my players to rotate through"; "if i dont have a live bet - i still want to know
what the bets are"; "an easy way to navigate between other games ... even in the normal wathcing view".

**Full strip (under the video), calm by default, never on a timer** (`StripText`, `StripQueue`, `StripPage`):
- Pages: **Matchup** (default), **Bets**, **Lines**. Matchup: "You 65.6 vs Their Team 48.4" (20 sp bold), then
  "Projected 138.8 to 109.5 · You're projected to win by 29.3" (18 sp). Bets: their open bet on this game and how many on
  other live games. Lines: spread, over/under and moneyline from ESPN, then Kalshi's live win price.
- Down from the video focuses the strip (white border, "◀ Matchup ▶"); Left and Right flip pages; the page sticks
  (CompanionPrefs `strip_page`). Up or Back returns to the video. Scoring plays are still Left from the video.
- Events interrupt about 30 s (22 sp, accent), then the page returns; they queue in order and each gets its whole
  turn (none skipped; bounded at 50). While the strip has focus they wait. Events: a fantasy scoring change on either
  side ("+6.0 J. Doe, yours"; a jump of 3 points or more between two snapshots, starters only), a score in a game he
  has an open Kalshi bet on ("Bet: Yes CIN now ahead, CIN 17 to CLE 10", spoiler-delayed), a bet settling ("Won: Yes
  CIN"). Kalshi game markets are winner markets, so a bet reads Yes/No and a team, not a spread.
- Breaks in plain words everywhere the strip and the top bar chip show the period: "Halftime", "End of the 1st",
  "End of the 3rd", "End of overtime" (`PeriodWords`), never ESPN's raw "END QUARTER 2".
- Down and distance with the ball moved to the top bar's first row (16 sp, right side) while a football game is on; the
  odds line shows there otherwise.
- No fantasy (not NFL, no hub, login needed, no matchup): the halftime-aware game line and a quiet 16 sp note why.

**Fantasy** (Compact tab, and Full's right column via Show): the matchup header, the latest scoring play while fresh,
then ALL their starters (never the bench, never the opponent's): Playing now (most points first), Yet to play (soonest
kickoff, local time), Done, On bye. Bye and out (ESPN OUT, injured reserve, suspended) are muted; players in this game
say "on screen". Where a team stands comes from ESPN's NFL board, which holds the whole week (bye = no game on it).

**Bets** (Compact tab in Odds' place; Full's right column), one list, display only, no order path or prompts:
1. their open Kalshi bets on this game; 2. their open bets on other games live now; 3. this game's lines (spread, O/U,
moneyline, Kalshi to win), always last and the only section with no bets. Bets on games not live are left out.
Honest states: "Kalshi needs your Pi hub", "a fresh key on the Pi", "prices a few minutes old", "No lines".

**Full top bar** actions: Compact, Slower, Faster, Pick game, Other games, Show: Team stats / Fantasy / Bets (the right
column under the home header; Up and Down scroll it; whole 16 sp lines only, `FullLayout.linesFor` / `sideFit`).

**Game switching** (`GameZap`; the owner: "do what you think is best"):
- Opened from Sports Now, Your Teams, Sports on Now or Other games, and on a live game's channel: Up and Down (and the
  channel keys) step game to game, one best feed per live game (Sports Now's grouping and Best feed's pick), wrapping,
  with a toast "MIA 7 at DEN 10 · Q2" (score from the spoiler-delayed snapshot only). Same direction as a zap;
  `zap_reversed` flips it. Any other channel zaps exactly as before. With the companion open the arrows stay its own.
- (1.49 changes the row, its order and what Up and Down stop at: see "1.49: Other games".)
- Order (owner, 2026-12-06): their teams; games they have an open bet on; games with their fantasy starters; the rest, the
  closest score first, then the latest in the game.
- Hold OK > "Other games" (second item, always there) and the companion's Other games (Full's top bar, Compact's ⋯
  tab): a row of live games along the bottom, 240 dp cards, 20 sp score and 16 sp period, channel; OK tunes, Back
  closes it and stays on the game. From the companion the panel stays open on the new game. Back stays layered and
  never exits a game.
- The ring is rebuilt once a minute only while switching is on or the row is open, foreground only.

**Hub feeds** (`catseye-feeds`, no change to the running hub; docs/hub-protocol.md, docs/design/threat-1.23.md):
fantasy rows add the opponent's starters (slot "opp:<slot>", no pro team, so a pre-1.23 TV never shows them) and ESPN's
injury status (in the row's `game_id` string); bets rows add today's game-winner prices (status "quote", count 0)
from Kalshi's public market list. Scoring changes are worked out on the TV, as the difference between two snapshots.

### Review 1.23 A and B fixes (two independent passes on the diff, both FAIL first; every real finding fixed)
- A1 (HIGH): "Won"/"Lost" only for a bet that was open in the last snapshot; the hub keeps the newest 20 settlements
  ahead of the prices, so a price row never pushes a settlement out (and an old one never slides in as new).
- A2, A3, B5: fresh baselines every time the panel opens or the game changes (no replay of an hour of points); the
  strip queue is cleared then, fed only while Full is on, and paused while the strip holds (nothing old enough) or has
  focus.
- A4, A5: Other games keeps Up and Down to itself and lands focus once, on the game playing now.
- B2 and the garage: the focused top bar's chips (Compact, Slower, 30 s, Faster, Pick game, Other games, Show: Stats)
  are wider than its 598 dp at 16 sp semibold (measured on the garage Shield: about 10.7 dp a character), so the row
  scrolls to keep the focused chip whole and in view; nothing is cut. Chip padding 8 dp.
- Garage: the strip's Lines page cut the moneyline; it is now "Spread SF -7 · O/U 47.5", then "ML ... · Kalshi ...".
- Garage: their teams first now also checks their followed teams against the game itself (a team channel with no guide
  entry never marked its card as theirs, so that game sat mid-ring).
- Garage: Back on the Other games row was used by the focus system to drop focus (the row stayed up with nothing
  focused); the row handles Back itself on the key-up, as the companion does since 1.19.1.
- B3, B4, B9: everything showing a score respects the panel delay: Bets section 2 and the bet events use the delayed
  snapshot; fantasy scoring plays wait the panel delay before they show; the game order uses the delayed score (a game
  with nothing old enough is ordered as level).
- B6: who's projected to win comes first ("You're projected to win by 29.3 · 138.8 to 109.5").
- B7: the right column's line estimate is generous (9.6 dp a character), so a word wrap never ends in an ellipsis.
- B8: the strip's Bets page says "Kalshi needs your Pi hub" instead of "No open bets" when it can't know.
- A8: bet games are looked up only in the leagues of their open bets. A9: the hub writes their roster even if the
  matchup or opponent calls misbehave. A11/B11: fixtures use made-up names (the old real one renamed).
- Known, accepted: for the first seconds after a tune from a game row (until the first ring is built) Up and Down zap
  the list as before; after a game step the channel list is the ring as it was, rebuilt once a minute.

### Prefer US channels for US sports (owner, 2026-12-06)
Sky Sports (1080p50) used to beat a US network (720p60) on height. On a 60 Hz TV with Match frame rate off a 50 fps
feed judders, and the 59.94 to 50 Hz switch caused the 11/30 black blip. Now, for US-league games (every ESPN league the
app matches: NFL, NBA, NHL, MLB, NCAAF) on Sports Now cards, Your Teams, game switching and Other games:
- Healthy US feeds lead, then healthy others, then any feed that stalled (a badly stalling US feed falls below a
  healthy TSN). Inside each group the quality and stall order stands (`FeedRanking.rank(..., usFirst)`).
- US (`UsFeeds.isUs`): a US/USA country tag; else not US for the other countries' sports channels that share US
  names (Sky, BT, TSN, Sportsnet, DAZN, beIN without a USA tag, Eurosport and the like); else a known US network (ESPN,
  ESPN2, ESPNU, ESPN+, ABC, CBS, FOX, FS1, NBC and NBC Sports, NFL Network, NFL RedZone, NBA TV, NHL and MLB Network,
  Peacock, Prime Video, TNT, TBS, truTV, the conference networks, the US regional sports networks); else a US section
  (a US country prefix, a US league's own section, ESPN+). Never guessed from a city name.
- Their own feed pick for a game still wins. Settings > Sports and scores > "Prefer US channels for US sports", On by
  default (Off gives the old order).

### Full top bar charts read the right way (owner, 2026-12-06)
The data was right but the charts read backwards: game flow drew the home margin with up = home and a "▲ home ▼ away"
legend, and win probability put both labels in a row above the chart, away on the left, so GB's name sat at the top
while the line dove to the bottom as GB won. Now both charts follow ESPN's way:
- The away team is the TOP edge and home the BOTTOM edge, the abbreviation in the team's colour on that edge, left of
  the chart (16 sp; win probability adds each side's % there). The legend and the label row are gone.
- The line moves toward the team that leads or is favoured (`FullCharts.flow` and `FullCharts.winProb`: up = away).
- The area between the line and the level line is tinted the leading side's colour at 28% alpha.
- Win probability's block is 176 dp wide (was 150) to hold "NYG 100%" beside the chart. Tested in `FullCompanionTest`
  (direction) and `FullShotsTest` (the labels sit on the chart's top and bottom edges, left of it, in the top bar).

## 1.29: sound for DTS, every audio track listed, and a way out (targets written with the build)
Wolf of Wall Street (2026-12-11) played with no sound and "Audio format not supported (DTS)": Media3 has no DTS decoder,
the Shield has none, and the TV doesn't take DTS passthrough.
- **Software decode** (`ffmpeg-decoder/`, README there). Media3's FFmpeg audio renderer for DTS, AC3, EAC3 and TrueHD,
  on with `EXTENSION_RENDERER_MODE_ON`: after the MediaCodec audio renderer, so passthrough wins whenever the sink
  takes the format (the living room's AC3 and EAC3 are unchanged). Its PCM goes through the same sink and the lip sync
  `DelayAudioProcessor`. `Release129Test` checks the renderer order, the shared sink and the selection rule.
- **Options > Audio lists every track**, named "Language, FORMAT channels" ("English, DTS 5.1", "Commentary, AAC
  stereo"; channels: mono, stereo, 5.1, 7.1, else "N ch"). A playable track is the usual pill (20 sp body text). A
  track nothing here plays is a plain, non-focusable row in the muted color at 60% alpha with "can't play here" under it
  (16 sp, `TvType.small`); the D-pad passes over it. "Only one audio track" is gone. The pick is still remembered by
  language. When none can play, "Open in another player" sits under the message and takes the first focus.
- **Audio problem card** (`AudioProblemCard`), replacing the toast: top centre under the safe area, panel at most
  660 dp wide (like the error card), padding 30 x 22 dp. The message at `TvType.rowTitle`, then a row with "Open in
  another player" (primary, first focus) and "Keep watching". Back or Keep watching closes it, the picture plays on and
  focus returns to the player. Shown once per format, after the same 4 s settle as before; a re-selection that finds
  playable audio takes it down. Local or demo streams get the message and Keep watching only.
- **Open in another player** (`ExternalPlayer`): the URL the player already has (`currentMediaItem`), ACTION_VIEW,
  type video/*, through the system chooser, title in `EXTRA_TITLE` and `title`. The player saves its place and closes
  first, so the account's one connection is free. No app can take it: "No other player on this TV can open this
  stream." as a toast, and the player stays. The manifest's queries gain one intent (VIEW, http and https, video/*);
  no permission.

## 1.31: Coming Up and league pages (targets written with the build; the owner's ask of 2026-12-12, design calls in the ideas desk's schedules spec)

Live tab only, nothing on Home, not a tab. Data is ESPN's public JSON on the Game Companion's pinned host
(`site.api.espn.com`, https, no redirects, 2 MB counted cap, depth-bounded parse; logos only from `*.espncdn.com`),
fetched only while the app is in front, single flight per URL, backoff to 10 minutes, one bounded cache (60 entries,
3 MB). Schedules are kept 1 hour, seasons, standings and leaders 6 hours. A failed refresh keeps the last good copy and
says "Couldn't update, last updated 11:42 PM"; nothing loaded says "Couldn't load ... right now". Scores show only on
LIVE and Final cards, never on upcoming ones. Code: `game/Schedules.kt` (parsers, ordering, time labels), `game/ScheduleData.kt` (fetch and cache),
`ui/SchedulesUi.kt`; tested in `SchedulesTest` on trimmed ESPN fixtures (`test/resources/schedules`).

**Live rows, in order:** Your Teams, **Coming Up**, **Leagues**, Sports on Now, then the rest.
- **Coming Up:** one card per game: the next game of each household team (the hub's Teams keys; a college key is
  football AND men's basketball) starting in the next 14 days, soonest first; a game two of their teams play is one card.
  A game that has started stays (LIVE, then Final) until ESPN marks it done or its usual length plus 2 hours has
  passed; then that team's next game shows. Card 250 x 115 dp (wider than a channel card so "Tomorrow
  11:00 AM" fits whole at 20 sp bold): both logos (46 dp) with "at", the day and time in local time ("Today 7:00 PM",
  "Tomorrow 11:00 AM", "Mon 7:00 PM", past 6 days "Sat Dec 19 1:00 PM"; no time yet: "Fri Feb 19 · time TBD", read
  in US Eastern). Under it, 20 sp: "Broncos at Jets", then "On <channel>" when the guide lists the game on a channel
  (a programme starting 45 min before to 15 min after kickoff naming their team; both teams named and US channels win),
  else ESPN's network (national TV, then their team's home or away market TV, then national streaming), else the league.
- **OK on a Coming Up card** sets a reminder (the programme-reminder list, 50 max, cleared in Settings > Live TV);
  OK again clears it. A reminded card shows an accent bell, top right. At the start: "Broncos at Jets is on ·
  <channel> · Tune in?" with Tune in (first focus) and Not now. It never switches by itself and leaves 15 minutes in.
  Tune in tunes the guide's channel, else the channel airing their team now, else opens Live with a toast. A
  notification tap (app in the background) is the Tune in.
- **Leagues:** 7 tiles (250 x 115 dp, league logo 52 dp and name 20 sp): NFL, NBA, MLB, NHL, Premier League,
  Formula 1, College Football; in-season first in that order, then off-season by start date, dimmed to 60% until
  focused, with a 20 sp line under: "Starts Mar 26", "Spring training Feb 19" (MLB preseason), "Preseason Aug 6",
  "Next race Mar 12" (F1). In season: a game live or within 10 days on ESPN's default board, or a calendar day within
  10 days either side; F1: the next race weekend under 3 weeks away.
- A focused Coming Up or League card fills Live's top panel: kicker, title and one line.

**Live games on schedule cards** (owner, 2026-12-12: live games in a schedule take them to the game). Coming Up cards
and every league page Schedule line, F1 sessions included, have three states, worked out on the sports rows' minute
tick (`AppState.liveKick`, while Live shows a game within 15 minutes or a league page is open) so a card flips in
place without the page being rebuilt: Upcoming (day and time; OK sets or clears the reminder), LIVE (the red LIVE tag
and ESPN's "DEN 7 · NYJ 3 · Q2" where the companion reads the league, else "Live now"; under it "On <channel>"; OK
tunes it) and Final ("Final · DEN 24 · NYJ 17", or "Final"/"Done"; OK does nothing). The state is ESPN's minute
scoreboard copy where there is one, else the schedule's, else the clock (start to start plus 3.5 h football and
baseball, 3 h hockey, 2.5 h basketball, 2 h soccer, 2.5 h an F1 race or sprint, 1.5 h other sessions). The channel is
Sports Now's own card for the game, best feed first (`AppState.liveSportsCards`, the same pass the player's game ring
uses; `LiveLink.cardFor`: by ESPN game id, or for the Premier League, college basketball and F1 by Sports Now's
unmatched card whose guide title names both teams or the Grand Prix). No card: "Not on your channels", and OK says so
in a toast; a dead stream is never opened. Tuning plays the live games' best feeds as the list (row id
`sports:schedule`), so Up and Down step game to game and the companion works as from Sports Now.

**League page** (`Screen.League`): logo and name (28 sp), three pills Schedule / Standings / Leaders, "Updated" at the
right. Schedule: their teams' games first under "Your teams" (accent tint, their team bold), then by day ("This week" for
NFL and college football, ESPN's current slate; the others the next 7 days, one ESPN day board each, since a month's board is past the 2 MB cap); "Live now" for a
game on; empty: "No games in the next 7 days." plus when it starts. F1: the next race weekend's sessions (Practice,
Sprint qualifying, Sprint, Qualifying, Race) with day, time and network. Standings: NFL/NBA/NHL/MLB by division for one
conference with a "Show NFC" pill (opens on the conference with their team), Premier League's table, F1 drivers or
constructors, college football's AP Top 25; their teams tinted. Leaders: 2 to 4 headline stats, top 5 each, in a
two-column grid that never scrolls (NFL passing, rushing, receiving yards and touchdowns; college the three yards; NBA
points, rebounds, assists per game; NHL goals and points; MLB average, home runs, ERA; Premier League goals and
assists; F1 driver and constructor points), their teams' players in the accent color.

**Keys (league page):** Left and Right on the pills move between sections (focus is the choice); Down enters the
section's list (each line focusable, so focus always shows); Left and Right inside a section switch section and put
focus on its pill; Up from the list returns to the current section's pill; OK on "Show NFC" flips the conference;
Back returns to Live with focus on the league's tile. Leaders has nothing to focus below the pills.

### Review 1.31 fixes (independent review, SHIP-WITH-FIXES)
- **S1** Two loads of one URL at once (the league page loads its sections in parallel): the second waits for the first
  (a lock per URL stripe) and reads what it fetched; a body is reused for a minute by another parse of the same URL.
- **S2** A game with no time yet sets a pending reminder ("Reminder set for when the time is posted"), never armed at
  ESPN's midnight placeholder. Coming Up's refresh retimes game reminders by game id (a flex move, a posted time) and
  re-arms. The guide's hour shift never moves a game reminder.
- **S3** A game with no time is Upcoming until ESPN says it's on or over, and stays on Coming Up through its Eastern day.
- **S4, N6** Team and league logos come through ESPN's resizer at 96 x 96 (`a.espncdn.com/combiner/i?img=<path>`, a
  checked plain path on that one host); the Jets' 4096 px logo had failed the 8 MP image rule. Your Teams and the
  companion use it too.
- **S5** The top panel's Coming Up or League text shows only while focus is in those rows.
- **S6** A game reminder is kept and offered 15 minutes past its start (a late notification tap still asks Tune in).
- **N1** Card and page times tick each minute, so Today and Tomorrow turn over at midnight. **N4** A league page
  section that failed tries again every 3 minutes while open. **N5** Leaders name the season only when it isn't the
  current one. **N7** Tune in from a reminder falls back to Sports Now's card for the game. **N8** Every league's team
  schedule asks for the postseason once the regular season is over.

## 1.32: faces on the Leaders page (targets written before building; one feature)

Each leader line on a league page's Leaders section gets the player's face in a circle, left of the name.
- **Sizes (960 x 540 dp canvas):** circle 28 dp, 10 dp gap to the name; every leader line is a fixed 30 dp tall
  whether a picture shows, is loading, fell back or failed, so nothing on the page moves when pictures arrive. Rank
  column stays 28 dp, name and value stay 20 sp, at least 8 dp between a long name's ellipsis and the value. The team code sits in its own text that never shrinks: only the name takes the ellipsis. The two-column grid still never scrolls: with four stats (NFL) the
  bottom of the lower panels sits at or above 525 dp (540 less a 15 dp margin).
- **Where a face comes from:** ESPN's `athlete.headshot.href` when the payload has one; otherwise built from the
  athlete id as `https://a.espncdn.com/i/headshots/<dir>/players/full/<id>.png`, dir `nfl`, `nba`, `mlb`, `nhl`,
  `college-football`, and `rpm` for F1 drivers (F1's id comes from the driver standings). The Premier League has no
  ESPN headshots (the soccer path is 404 for every player checked, 2026-12-13), so nothing is built for it. Every
  picture goes through ESPN's resizer like the 1.31 logos, square-cropped: `a.espncdn.com/combiner/i?img=<path>&w=96&h=96&scale=crop`
  (about 12 KB each, so 20 faces are about 250 KB).
- **Fallback, in order:** the face; the player's team logo (the leaders payload's team, the Premier League's
  `athlete.team`) drawn inside the same circle with 4 dp padding on a lighter disc (muted text color at 35%, so dark club logos read); the initials (up to two letters, 14 sp bold,
  muted, a decoration and not body text). F1 constructors have no ESPN logo, so they show initials. While a picture
  loads the circle is an empty disc (muted text color at 18%, visible in every theme); a broken image is never shown.
- **Speed:** the app's own image loader (memory LRU, 7 day disk cache, 6 downloads at once, decode failures parked 10
  minutes) with the logo decode spec (alpha kept), marked strict like the companion's headshots (https, same host
  on every hop). Light mode follows the Game Companion's headshot rule: initials only, no face or logo loaded (review 1.32). The team logo is asked for only after the face is gone for good,
  so a league with faces makes no extra logo calls. The leaders payload is unchanged; its cache weight per leader goes
  from 200 to 600 bytes for the two picture addresses.
- **Review 1.32 fixes (independent review, SHIP-WITH-FIXES, no S findings):** a face address must be a headshot's
  own path (`/i/headshots/[a-z-]{2,20}/players/full/[0-9]{1,12}.png`, the Game Companion's rule), and no logo or face
  path may hold `//`; each leader line is keyed by player so a refresh never flashes the previous player's face; the
  circle's branch order is a pure function with a test; Light mode, logo disc and team code as above. The emulator
  soak's live phase walks past the Coming Up and Leagues rows to Channel 1 (`tools/soak_tv.py start_live`).

## 1.34: the Fantasy page (targets written before building; one feature, UI only)

Design: the ideas desk's fantasy design of 2026-12-13, section (e), and the owner's calls the same day: Fantasy is the
**first tile in Live's Leagues row**, showing the live score, and OK opens the page; fixtures use made-up team and
player names (real NFL abbreviations). Data is the hub's 1.33 `league` key inside the sealed fantasy answer
(`docs/hub-protocol.md`); the TV never talks to ESPN's fantasy side and never holds a cookie. Code: `game/Fantasy.kt`
(parse, pairing, states, pure), `ui/FantasyUi.kt`; tested in `FantasyParseTest`, `FantasyStateTest` and
`FantasyShotsTest` on the hub's golden fixtures (`hub/fixtures/fantasy/league_golden.json`, `league_bye_golden.json`).

**When it shows:** only when this TV's hub answers the fantasy feed with a `league` (a TV on no hub, off the allow
list, a 403 or 404, or an older hub's answer without `league` shows no tile; no other TV learns it exists). The owner
(1.34, for people who don't play fantasy or haven't set it up): with no tile the Leagues row is exactly 1.31's, NFL
first, with no gap, empty tile, spinner or error, and nothing else opens the page. A failed poll keeps the last answer
for 15 minutes (dimmed, "Couldn't update"), then the tile goes. Off-season keeps the tile and says "Season over" (its page: "Season over", "See Standings"); a
week with no matchup says "No game this week"; the tile is never blank.

**Settings > Hub and sync** (only on a TV with a hub, built in or a Pi): one quiet 20 sp muted line, "Fantasy football:
not set up. It needs a Pi hub with catseye-feeds (see the hub README)." (the README section is "Bets and Fantasy"); when set
up "Fantasy football: on. It's the first tile in Live, Leagues."; on auth "Fantasy football: needs a fresh ESPN login
on the hub." No hub: no line. Opening the section looks at the hub's answer once.

**Polling:** the hub every 30 s, single flight, only while the Leagues row or the Fantasy page is on screen and the app
is in front. Nothing polls from the background, the player, or any other tab. The game states (LIVE, Final, clock)
come from 1.31's minute tick (`liveKick`, which the page asks for; NFL is added to its leagues while the page is open).

**The tile** (Leagues row, first; 1.31's 250 x 115 dp league tile, same focus ring, radius and scale):
- Line 1, 20 sp bold: their team name, one line, ellipsized.
- Line 2, 20 sp: with a starter's game on, "54.9 to 61.5" and the red LIVE tag; before any game, "Week 14 · vs Sample
  Three"; between and after games, "54.9 to 61.5"; all final, "Final · 54.9 to 61.5"; a bye, "Bye week · Semifinal
  next"; no matchup ("none"), "No game this week"; off-season, "Season over".
- Under the tile, 20 sp muted: "Fantasy" normally; "Not updating" when stale; "ESPN login needed" on auth.
- Focused, Live's top panel: kicker "FANTASY", title "<their team> vs <opponent>" (a bye: "<their team>, bye week"), one
  line "Projected 120.7 to 109.3 · 56% to win" (the parts ESPN sent), or the stale or auth sentence.
- Stale and auth: the tile's contents at 60% until focused (like an off-season league), and the sentence
  "Needs a fresh ESPN login on the hub" (auth) or "Couldn't update, last updated 4:12 PM" (stale) in the top panel.

**The page** (`Screen.Fantasy`; the League page frame: gutter 40 dp, top 30 dp, `Dims.safeTop`):
- Header row 44 dp: "Fantasy" 28 sp, pills **Matchup / Standings**, then at the right 20 sp muted "Updated 4:12 PM",
  or "Couldn't update, last updated 4:12 PM".
- Stale or auth: a 20 sp line under the header in the accent color, "Needs a fresh ESPN login on the hub. Showing
  the last scores." (auth) or "Not updating. Showing the last scores." (stale), and everything below at 60%.
- **Score band** 88 dp tall, 880 dp wide: their half on the left (name 22 sp bold in the accent color, "11-2 · Seed 1"
  18 sp muted under it, their score 40 sp bold at the half's inner edge with "proj 120.7" 18 sp under it), the opponent
  mirrored on the right, and a 120 dp center: "WEEK 14" (or the round) 16 sp caps kicker, then "56%" 20 sp over a 4 dp
  win bar (only when ESPN sent `win_prob`). The leader's score is full text color, the trailer's at 80%. A bye:
  "Bye this week" 22 sp centered, then "Next: Semifinal" 20 sp muted.
- **Lineup table** under the band: rows **56 dp**, one per starting slot in ESPN's order, then a "BENCH" divider
  (16 sp caps muted, 28 dp), then bench and IR rows. Each row: their player 400 dp, an 80 dp slot chip ("QB", "FLEX",
  "D/ST", "BN", "IR"; 16 sp bold caps on a muted pill), the opponent's player 400 dp, mirrored.
- **Player cell:** headshot circle **44 dp** at the outer edge (D/ST: the team logo; Light mode and a failed picture:
  initials; an empty disc while loading; 1.32's rules and order), 10 dp gap, name 20 sp one line ellipsized, under it
  18 sp muted "WR · DEN · <game state>" (while live just "Q2 7:12 · DEN 7-3": the score names the team and the chip the position, so it fits beside the LIVE tag); points 24 sp bold in a 76 dp column at the inner edge (next to the chip) with "proj 14.2"
  16 sp under it. A missing number shows "-", never 0. Injury: a 16 sp pill after the name ("Q", "D", "O", "IR");
  OUT and IR names at 60%.
- **Game state** text: upcoming "Sun 11:00 AM" (day and time, short, never "Tomorrow", so it fits); live, the LIVE tag then
  "Q2 7:12 · DEN 7-3" (their player's team first; "Live now" without ESPN's copy); final "Final · W 24-17" ("Final"
  without ESPN's copy); no game "Bye".
- 6 lineup rows show without scrolling (30 + 44 + 14 + 88 + 12 = 188 dp above the table, 6 x 56 = 336, total 524 dp,
  under 540). The table scrolls with focus and focus never leaves the screen.
- **Standings:** a table of the league's teams (12 here), rows **34 dp**, never scrolling for 12 (12 x 34 = 408 dp
  under a 26 dp column header: 30 + 44 + 14 + 26 + 408 = 522 dp). Columns: seed 40 dp, team name (flex, 20 sp), W-L-T
  90 dp, PF 90 dp, PA 90 dp, streak 60 dp, all 20 sp, numbers right-aligned. Their row accent-tinted and bold; a 1 dp
  divider after the last playoff seed (6); a clinch mark ("x", "z") 16 sp after the name. Every line focusable.

**Keys:** Left and Right on the pills switch sections; Down enters the section. In the lineup Up and Down move slot to
slot; Left and Right move between their player and the opponent's in the same row; Left from their column goes to the
pills; Right from the opponent's does nothing. Up from the first row goes to the pills. In Standings, Left and Right
go back to the pills and switch. OK on a player follows 1.31's `LiveLink.action`: LIVE and on their channels tunes it
(row id `sports:fantasy`, the list being the distinct live games of every starter on both sides, best feed first, so
Up and Down step game to game and the companion works); LIVE and not on their channels: "Not on your channels";
upcoming: sets or clears that game's reminder (the same list); final or no game: nothing. Back returns to Live with
focus on the Fantasy tile.

**Sizes measured by FantasyShotsTest (UiProbe, 960 x 540 dp):** tile 250 x 115; band 88 tall and 880 wide; lineup row
56; headshot 44 x 44; slot chip 80 wide; standings row 34; the 12th standings row's bottom at or above 525 dp; the 6th
lineup row's bottom at or above 540 dp; no text under 16 sp and names at 20 sp.

### Review 1.34 fixes (independent review SHIP-WITH-FIXES, and the design pass)
- **S1** The app's own resume and pause set `GameData.foreground` (`AppForeground`, MainActivity), so no Fantasy poll,
  schedule tick or live tick runs with the app behind the TV; before, only the Game Companion and Sports Now kept it.
- **S2** Back from a league page lands on that league's tile. AppState keeps when the Fantasy tile last appeared (no
  tile to a tile); only within 1.5 s of that (`justAppeared`) does the Leagues row hand focus from the old first card
  (NFL) to the tile, or scroll back to its start. Focus that came from the tile itself (Right) is never moved. The time
  lives in AppState, not the row, because the row is drawn again when Coming Up arrives above it.
- **S3** Duplicate team or player ids keep the first (a keyed list never sees two). TV side only.
- **N1** The hub saying no (a signed 403 or 404, or no hub) drops the tile at once; an unsigned answer (a 429
  too_many_requests, a 401 replay) or a 5xx counts as the hub not answering; only the hub not answering keeps the last answer
  dimmed for 15 minutes. **N2** While the hub doesn't answer, polls back off 30 s doubling to 10 minutes.
- **N3** A slot name the TV doesn't know ("Starter") keeps its player, as a starter, its name on the chip.
- **N4** Back from the player lands on the player cell OK was pressed on, with the lineup where it was.
- **N7** Settings says "Fantasy football: can't reach the hub right now." during an outage, not "not set up".
- **N8** A game reminder from the page uses their team's key when it is one of their teams, as the league page does.
- **D1** The lineup fades over its last 40 dp, so a row cut by the screen edge reads as more below.
- **D2** Stale or auth: no LIVE tag anywhere (tile or page) and the tile's second line muted. Re-review N7: the clock
  and score beside a player stay as they are (they come from ESPN's live board, not the stale fantasy data); the band's
  center says "Scores from" (16 sp muted) over "2:58 PM" instead of the round and win chance.
- **D3** One accent sentence under the header (auth: "Needs a fresh ESPN login on the hub. Showing the last scores.");
  the header's time stays muted ("Last updated 12:16 PM"); the gaps shrink so six lineup rows still fit.
- **D4** Their score is always full strength; only a trailing opponent's dims to 80%.
- **D5** Beside a LIVE tag: the clock and score, or just their team ("LIVE TB"); never "Live now" or the position again.
- **D6** Season over: the page opens on Standings, and the band says "Regular season 1st · 11-2" (the standings order
  the hub sends, by seed; the schema has no playoff finish, so it never claims one).
- **D7** A bye shows no points column. **D9** The band's chance reads "56% win". **D10** Before a player's game: "-".
- **D8** The tile gets a small accent "FANTASY" kicker (16 sp) where a league tile has its logo, and no caption under it.
- **Re-review:** with no tile the 5-minute floor holds whether the hub said no or is down (N5); the foreground flag is
  set before anything resumed can tick, and one fantasy read goes at once on resume when Live or the page shows (N6).
- **D11** Live's top panel: a long title gives way with an ellipsis, never the line; the auth line is in the accent color.

## 1.36: two games side by side and the warm Game Companion (targets written before building)

Design: ideas desk `multiview-design-2026-12-13.md` sections 3 and 4, with its adopted second opinion (9 to 15)
overriding them. Leases are 1.35's (`MultiviewSession`); this release is the screens and the companion engine only.
All sizes in dp on the 960 x 540 canvas; checked at 1920 x 1080 (JVM shots) and on the emulator.

### Entry
- Live player, Hold OK > "Watch side by side" (third item, after Game Companion and Other games, which keep their
  places: living room review #10's stable order). It opens a channel picker for
  tile B: live games first (Sports Now's cards, one best feed each), then Favorites, then the current list. Rows
  20 sp, focus visible, Back closes it with nothing started.
- Tile B shows "Starting…" (and the hub's countdown "waiting for <TV> to stop (N s)" when it says) in its own tile.
  A refusal (no hub, busy, decoder, device_limit) closes tile B and says why in one toast; they stay on one game.
- The guide preview is not offered while two games are on (it would hit the hub's 2-lease cap): Left/Guide in
  multiview says "The guide preview needs one game on screen." and nothing is released to make room.

### Two equal tiles (companion closed)
- Two 16:9 tiles inside the 40 dp side safe area (design pass): **430 x 242 each, a 20 dp gap**, x = 40 and 490,
  **y = 149**.
- Under each tile (8 dp below, starting at the tile's x, so from x = 40): the channel name, then a one-line score bug
  from that tile's engine ("DEN 7 · KC 3 · 4:12 2nd"), both white at 20 sp; while nothing is old enough, "Score in N s".
- Heard tile: a **3 dp accent outline** plus a single-colour accent speaker and "Sound" (20 sp) by its label. The other
  tile: a 1 dp outline at 20% white, not dimmed. Nothing is drawn over the video itself.
- The clock top right in the safe area, as on one game.
- Key hint (first three multiview sessions, 1.17 rule), white key caps, 16 sp, 30 dp from the bottom:
  "⏯ or ◀ ▶ Switch sound   Hold OK Options   Back One game".
- Menus over two games (Hold OK, the picker) dim them to 70%; a toast waits until the menu closes. The picker has
  section headers (Live games, Favorites, this list) and live rows carry the period ("DEN 22 · KC 31 · 4th").

### Companion open (the L with an inset)
- Heard game: **739 x 416 at (0, 0)** (gc-fix's 77%).
- Right column: **221 x 416 at (739, 0)**, two tab rows (2 x 34) and 348 dp of content; every tab visible.
- Bottom strip: **739 x 124 at (0, 416)**.
- Inset (the other game): **221 x 124 at (739, 416)**, 16:9, overlapping nothing, a clean picture with a 1 dp 20%
  outline (design pass D1). Black share 0.
- The other game's score sits at the right end of the strip, 27 dp above the bottom: "Other game  DEN 22 · KC 38 ·
  6:48 4th   ⏯ Swap" (18 sp score), so the swap hint is always visible in the L (D2).
- Full (the U) isn't offered: the panel's "Full view" says "Full view needs one game on screen."

### Swap
- Play/Pause swaps in both layouts; Left/Right hear the left/right tile when the companion is closed.
- Tiles: the tiles stay put; sound and the companion's target move. L: the two players' outputs are **retargeted**
  between the two fixed views (big and inset, created once, never re-laid out by a swap); re-layout happens only on
  tiles <-> L. Volumes flip {1, 0} in the same main-thread step.
- **Swap to a fully drawn companion: p95 <= 500 ms** (key down to the frame with the other game's panel drawn),
  measured over 60 swaps (20 each at 1 s, 5 s and 30 s) on the emulator. A `UiProbe`/logcat stamp
  (`mv_swap_drawn ms=`) records each one.
- **Never "Holding" or a spinner after a swap**, except the honest countdown right after a fresh tune of that tile
  within its own delay. No ESPN request is caused by a swap (the engines are already warm).

### Back and exits
- Companion open: CompanionBack's steps, then the panel closes and the two tiles return.
- Tiles: Back = back to one game (the heard one), tile B's login released at once. A second Back leaves the player.
- Hold OK menu (heard tile): Game Companion, Swap games, Next channel for this game, Close the
  other game. ("Change channel" is the next channel in the heard tile's list for now; the guide can't open with two
  games up.) Back to one game keeping tile B's game retunes tile A's player and login to it, so the picture reloads
  once (about a second); tile B's login is released at once.
- Home / ON_STOP: both stop, both logins released, never picture in picture.

### Companion engine (item 12 to 14)
- One engine per tile (match, per-channel delay, poll loop, score bug), started when the tile tunes, not when the
  panel opens; the panel binds to the heard tile's engine. Polls at FullRules/CompanionRules pace (15 s live).
- One multiview-level event engine for fantasy and bets: events tagged by game id, each released at its own tile's
  delay; a swap never clears it. Spoiler invariant: nothing about game X shows before X's delay.
- While multiview or its picker is up, each live league's board is polled every 15 s so a fresh tune rarely holds.
- Bounds: at most two pollers; single-flight per URL; the summary history is capped at **1 MB** as well as 4 games;
  both tile games are pinned (never evicted). Idle guard: after **4 hours** with no key, "Still watching both?"
  (OK keeps both, Back or 60 s with no answer closes the other game and releases its login). The card is answered
  first, whatever has focus (the companion panel included); any other key keeps both and still does its job.
- Fantasy, Bets and Fantasy's week board show the snapshot at least the panel's delay old, in multiview (the heard
  tile's delay) and on one game, like the score.

### Audio
- Both decode; the unheard player at volume 0. Passthrough is off for both players while two tiles play (a PCM-only
  forwarding sink; AC3/E-AC3 decoded by the FFmpeg extension) and comes back on one game. Settings > Audio says so.

## 1.37: Look around first (preview in release builds; targets written before building, one feature)

Design: ideas desk `first-run-design-2026-12-13.md` A4 (picks D3 offline sports, D4 real team names labelled
"Made-up game"). Closes fresh-user finding F1.

### What ships and what doesn't
- Ships in `app/src/main`: `preview/` (the made-up catalog, the made-up scoreboard, the runtime switch, the network
  gate), `assets/preview/art/` (the drawn posters and backdrops), `assets/preview/logos/` (the made-up logos),
  `res/raw/demo_ts.ts` (6 s colour bars) and `res/raw/demo_vod.mkv` (3 min clip). Size budget: at most 2.7 MB more
  APK than 1.36.0.
- Stays in `app/src/debug`: `DemoMode` (`demo`, `stress`, the local catalog sample loader), `LargeDemo`
  (`demo-large`), `demo_vod_nosubs.mkv`, the public-domain film and its art, the TMDB check title, simulated errors and
  stalls, `seedLearning`, the multiview lease pass. Typing `demo` or `demo-public` as a server in a release build does
  nothing special: preview is reachable only from the button.
- The made-up game's players are invented; team and league names stay real (D4), and the game is labelled
  "Made-up game".

### Sign-in screen (960 x 540 dp canvas)
- In the left column, under the help line: "No TV service yet?" (20 sp, title weight), then one button, "Look around
  first", 48 dp tall (the standard pill), at least 200 dp wide, then one line at 20 sp muted (TvType.small): "Made-up
  shows and games. No login needed." (First tried under the form panel: it pushed the phone sign-in address off the
  bottom of the screen, seen on the emulator.)
- Left from any form field reaches it; Right returns to the form. It never takes first focus (the server field or
  Sign in keeps it, as today). Nothing on the right side moves.

### In preview
- A pill at the top right of every screen except the two players: "Preview: made up", text 18 sp, accent outline
  2 dp, 32 dp tall, at most 200 dp wide (design A4), 12 dp from the top and 170 dp from the right edge, so it sits in the
  top bar's row left of Search and the profile button and never covers a card or a button. Not focusable, so it never
  takes or hides focus. (History: first built top right at 320 dp with the full sentence, where it cut its text and
  covered Search and the profile button; then bottom right at 400 dp, where it covered the lowest row's cards; review
  N3 put it back to A4's size. The full sentence, "Preview: made-up shows and games", is in Settings and on the sign-in
  screen.)
- With a sign-in error showing, the sign-in screen's left column shows only the button (no heading or caption), so it
  never reaches the credit line (review N2).
- Settings > the first section's Account block says "Preview: made-up shows and games. Nothing you do here is kept."
  and shows "Sign in" (primary) instead of "Reload channels" and "Sign out". Sign in leaves preview and opens the
  sign-in screen. The profile menu (the avatar at the top right) also gets "Sign in", under Settings.
- The made-up game's broadcast line reads "Made-up game".
- Leaving takes at most 3 s on the emulator (the app restarts itself in a clean process).

### Rules it keeps (each with a test or a release.sh check)
1. Zero network: no socket, no DNS, no mDNS, no hub, no ESPN, no TMDB, no update check. Every network entry point
   checks `NetGate` and refuses in preview; the preview process also refuses every java.net socket, TCP and UDP.
   Trailers (WebView) refuse at `NetGate` before loading; no java.nio socket exists in the app (a test checks).
2. Nothing outlives it: preview runs in its own process with its own folders and settings
   (`files/preview`, `cache/preview`, `preview__*` settings, `.xml.bak` included), wiped when leaving and at every app
   start. No reminder alarms, notifications, notification permission prompt or Play Next entries. No hub: Settings >
   Hub and sync shows "Hub and sync are off in preview. Sign in to set them up." with no "This TV is the hub" and no
   setup page; the hub calls and `HubService` refuse too (a sticky restart into a preview process stops at once), and
   the vault keeps its key in memory (no Android Keystore alias). `PreviewGateGuardTest` lists every service, alarm,
   permission, notification and page-load call in the app and fails on one that isn't preview-gated.
   If the button can't write its marker, it says so and doesn't restart.
3. Asset allowlist: `docs/design/demo-art/preview-assets.sha256` lists every preview asset and clip; release.sh fails
   on anything unlisted or changed in the APK.
4. No metadata: no EXIF, XMP, IPTC or text chunks in any preview image, and no clip tags beyond encoder, language,
   title, duration and the stream statistics ffmpeg writes.
5. The private-strings scan covers the preview catalog and assets (release.sh's APK guard).
6. The release dex and resources hold none of the debug-only names (`real-fixture`, `demo-large`, `LargeDemo`,
   `simulatedLoginError`, `PublicDemo`, `MultiviewLeasePass`, `demo_vod_nosubs`, the public-domain film).
7. Real names: a test lists the real people and networks that must never appear in the preview catalog or scoreboard.

## 1.38: household setup security (pairing and PIN, shipped alone)
Design: the ideas desk's first-run design A5 (2026-12-13) and the adopted second opinion. Hub routes in
`docs/hub-protocol.md`, "Household setup (1.38)".
- **Sign-in screen:** "Have a hub already?" with a "Use my home hub" pill in the left column, above "No TV service
  yet?" (beside Sign in it was cut to "Use m..." on 960 x 540 dp). It opens, under the form: hubs found on the network
  (pills), the hub address field and the 8-digit code field (spaces are fine) side by side, and Join under them; focus
  goes to the address (or the code when a hub was found). The right column scrolls, so focus brings each control into
  view. Joining signs the TV in from the household's logins (the 1.17 hub sign-in).
- **Phone sign-in (D9):** the QR carries the 128-bit link; the text beside it is the short form
  `http://<ip>:<port>/s/<6 characters>` (Crockford base 32; case and O, I, L forgiven), one session, one use, 5 minutes.
- **Settings > Hub and sync > Streams on this TV:** "Make the household PIN (N min left)" with two PIN fields (200 dp
  each, Make PIN beside them), shown only to the TV that paired with the setup code while no PIN exists; the line above
  says this TV can make one. After Make PIN, focus steps to This TV's name and then to the PIN entry, never to the
  Settings menu. "Add a TV" behind the PIN field, which shows the one-time code and the hub fingerprint; "This TV's
  name" with Save name.
- **The built-in hub's own TV:** no PIN controls (review M2: a PIN there would guard nothing yet). One line says "This
  TV's built-in hub has no household PIN, so any TV paired with it can add or change the household's logins. A
  household PIN needs a Raspberry Pi or computer hub. There, the PIN is needed to change the logins, add a TV, or pick
  the main TV." When a flood of wrong codes closes pairing, the code line reads "Pairing is closed after too many wrong
  codes. New code opens it again." with a New code button, which stays after a press so focus stays on it (re-check
  R1). Other TVs on a built-in hub see no PIN controls; priority stays a Pi hub feature. (1.39 kept that: no PIN and no Add a TV on a built-in hub.)
- **Joining a hub:** "Which household profile is NAME?" with one pill per household profile and "Keep it as a new
  profile". Back doesn't skip it; nothing syncs until every question is answered.
- Every new hub error has plain words (`LeasePolicy.pinMessage`); no raw code reaches the screen.

## 1.39: the first-run guide (screens only; targets written before building)
Design: the ideas desk's first-run design A1 to A3 and "Error copy" (2026-12-13). Closes F3 (naming step), F7 (extras
step and a Settings line), F11 (error copy), F12 (sign-in focus). Code: `FirstRun.kt` (flow and words, unit tested in
`FirstRunFlowTest`, `SetupCopyTest`), `ui/FirstRunUi.kt`; targets measured in `FirstRunShotsTest`.
- **When:** a TV with no login of its own, no hub (joined or built in), no profile, the guide never finished, not in
  preview. An update never sees it. Reopened from Settings > Profiles and account > Set-up guide (at Welcome, without
  Look around first) and Settings > Hub and sync > Set up more TVs (at the hub step). Reopening clears nothing; each
  step says what's set (name, "Hub: NAME, joined", signed in) with Next. Back on a reopened guide's first screen
  returns to Settings; on a fresh one it asks "Leave Cats Eye?" (Stay focused).
- **Layout (960 x 540 dp):** full screen, opaque. One centred column at most 720 dp, inside the 40/30 dp safe area.
  "Step N of M" at 18 sp muted (no line on Welcome, where the path isn't chosen yet, and none on Done; steps that
  don't apply aren't counted, so the count can drop when, say, the hub turns out to have logins). Title 28 sp, two
  lines at most; body 20 sp, three lines at most. Choices stacked, at least 200 dp wide, 48 dp tall, 16 dp apart, Skip
  last and never filled. The first filled choice has focus when a step appears, except on Join (below).
- **Paths:** only TV: Welcome, Sign in (the sign-in screen; Back returns to the guide), Who's watching, Extras, Done.
  More TVs: Welcome, Name, Home hub, Join, then only where they apply Make a PIN (setup-code TV, no PIN yet), Add logins
  (joined, empty pool), Sign in (not joined, or the pool is empty), Who's watching, Main TV (Pi hub, PIN set, no main
  TV yet), Extras, Done. Make this TV the hub: Welcome, Name, Home hub, Sign in, Who's watching, Extras, Done. A hub
  found on the network in 3 s leads Welcome ("Found NAME on your network.", Join it, That's not mine, Look around first).
- **Name:** pills (the TV's own Android name first, then Living room, Bedroom, Kitchen, Family room, Basement, Office)
  and Type a name; focus on the first pill. 1 to 32 letters, digits, spaces and ' - . The name goes out at pairing;
  on a joined TV it's a self-rename, and a taken name says "Another TV is already called NAME. Pick another name."
- **Join:** the title says where the code is, one line under it ("Lost it? On the hub run: catseye_hub.py code"), the
  hub address at the column's width, then eight code boxes (56 x 72 dp, 8 dp apart, 24 dp between the groups of four,
  digits at 38 sp; remote digit keys type straight in, OK opens the keyboard, spaces and dashes are ignored, the eighth
  digit joins). Focus starts on the boxes (on the address when no hub was found). Join, "Get a code from another TV"
  (swaps the line under the title for "On a TV that's already set up: Settings > Hub and sync > Add a TV."), Skip. An
  error takes the line's place, keeps the address and code, and focus goes to Join.
- **Make a PIN, Add logins, Main TV:** as design A3 steps 6, 7 and 9. The PIN fields clear only on a mismatch. The PIN
  typed for a login or the main TV lives in that screen only and is dropped when it's sent, skipped or left. "Use my
  phone" for adding a hub login isn't offered (no such phone page yet).
- **Extras:** Your teams (Set up opens Settings > Sports and scores > Your teams; Back returns to the guide), Skip intro
  ("Works by itself: from chapter markers in the video, and on shows where you've skipped the intro before. Nothing to
  set up." The hub's intro finder was removed in 1.36, so nothing mentions it), Fantasy (a line only; never cookies on
  the TV). Betting has a step of its own after this one (1.46). Next and Skip sit side by side here (stacked, the rows ran past 540 dp).
- **Done:** "You're set up.", what's set, and each skipped thing with where it lives. Start watching (focused), Set up
  another TV (one line on how).
- **Error copy:** the design's table, in `SetupCopy`. No raw code or status number ever reaches the screen; unknown codes
  get "Something went wrong." Sign-in errors say "this TV", never "the Shield".
- **Sign-in screen (F11, F12):** after an error the fields come back as typed and Try again retries them; Down from
  Password goes to Sign in; the keyboard's Done on Password signs in. The phone sign-in's short address sits on one
  line at 18 sp beside the QR.
- **A joined TV with no login of its own** tries the hub on every start. When it can't, the sign-in screen says why
  ("Your hub has no logins yet." / "Every login is in use right now." / "Lost touch with your hub."), with Try again
  focused and, for an empty pool, Add a login (the guide's Add logins step). The form stays as the other way in.
- **Settings > Hub and sync (1.38 leftovers):** after This TV is the hub, focus lands on Sync now; after Stop syncing,
  on This TV is the hub (it used to fall to the menu). Streams on this TV's household logins: each label on its own
  line with Move up, Rename to typed name and Remove under it; the add-a-login fields in two rows that share the pane.
- **Settings > Playback:** one line on Skip intro (F7).

### 1.39 second opinion fixes (docs/reviews/antigravity-second-opinion-1.39.md)
- **Household logins never reach the sign-in form.** A login leased from the hub is saved marked as the household's
  (`Prefs.save(..., fromHub = true)`) and the form never shows it (`Prefs.loadForForm`). What was typed is kept for Try
  again only when it was typed on this TV (or sent from the phone), and is dropped once a sign-in works or the TV signs
  out. The password field is never put in saved instance state.
- **Before pairing, the hub shows who it is.** Found your hub and Join show the hub's name and the fingerprint of the
  keys it presents (`/v1/hello`; display only, the pin still comes from the signed run): "NAME, fingerprint XXXX XXXX
  XXXX XXXX. If it doesn't match what your hub shows, pick another hub." in the line under Join's title (re-check R6:
  a fingerprint shown before pairing can prove a mismatch, never a match).
- **Hubs found on the network:** names keep only ASCII letters, digits, spaces and ' - . (32 at most), so a look-alike
  can't pass for the real hub. Up to 32 are kept, first seen first. Two or more: Welcome offers "Join one of them", and
  Join lists them all in one row that scrolls in place of the address field, ending with "Type the hub's address".
  A hub turned down with That's not mine or None of these is never picked later; one is picked only when exactly one
  answered.
- **Secrets in the guide:** the PIN and password fields clear when sent (whatever the answer), skipped, left, or when the
  app leaves the screen. The pairing code clears once used.
- **Leaving the guide** lets go of a sign-in or profile pick still in flight, so nothing pulls a set-up TV back into it.
- **When the guide shows (A1):** a TV that has signed in once is set up (`first_run_done`), so signing out later goes to
  the sign-in screen, not the guide.

### Review 1.39 fixes (docs/reviews/review-1.39-independent.md)
- **H1** is the same root cause as the second opinion's household-login finding (above); tests: a leased login that
  fails to load, and Sign out, both leave the form empty (`HubLoginFormTest`).
- **M1 Sign out sticks on a joined TV.** Sign out sets "signed out here"; at the next start the TV doesn't take the
  household login back by itself. The sign-in screen says "You signed this TV out. It stays signed out until you sign in
  again: through your home hub, or with a login of its own." with **Use my home hub** focused. That, Try again, a fresh
  join, or any sign-in clears it.
- **M3 Home hub's how-to:** the QR (160 dp) and its line sit beside the choices, not above them, so the column stays
  inside 480 dp (measured in `FirstRunShotsTest` with it open).
- **L3** Next moves once: a second press during the hub round trip is ignored. **L4** a typed sign-in and Sign out clear
  the hub's last answer. **L6** Add logins tries the new login once with the TV service and says how it went, in the
  sign-in error words. Hub errors `bad_login`, `id_taken` and `code_busy` have their own words.
- The sign-in screen's hub error offers Try again (focused) and, for an empty pool, Add a login.

### 1.39 re-check fixes (docs/reviews/review-1.39-recheck.md)
- **R1:** a login leased on 1.17 to 1.38 (saved before the household mark existed) is known by the TV's hub-login
  record: the form never shows it, and it's marked as the household's once at start.
- **R2:** when a household login fails to load (at start, after joining, or from the guide), the sign-in screen shows the
  hub block with the reason and Try again, which leases again through the hub. The form stays empty and this TV's own.
- **R4, R5:** discovery can start again after it stops; the hub list keeps the 32 most recently answering hubs, newest
  first, and drops a hub the network says is gone.
- **R6:** fingerprint words ask only for a mismatch.

### 1.39 hub address recovery (living room, 2026-12-18)
- Lease, hello and prove calls to the hub connect within 3.5 s and read within 4 s (`HttpTransport.timeoutsFor`); sync
  and other long transfers keep 5 s and 15 s.
- When a play's lease or the hub sign-in can't reach the saved address (an I/O error or a timeout), the TV runs
  discovery if it isn't running, waits up to 5 s for hubs on the network, and moves to the first one that proves, with
  a signed answer, that it holds this TV's key (`HubRecovery.find`; an unproven address is never used). It then asks
  once more there. A joined TV also checks its hub right at start, and searches the same way if the check fails.

## 1.39.1: hub address recovery fixes (docs/reviews/review-1.39-final.md)
- **F1:** the client that proved the new address hands its adopted keys to the TV's pairing, so a recovery onto a
  moved hub (new hub id) pins the new keys and fingerprint (`HubRecoveryManagerTest`).
- **F2:** the lease reads for up to 8 s (hello and prove keep 4 s). When no other hub proves itself, the saved address
  is proved again and, if it answers, the lease is asked once more (`SyncManager.reachHub`; `SlowHubLeaseTest`).
- **F3:** `HubRecovery.find` checks its deadline before each try and tries at most 4 addresses.
- **F4:** short timeouts on exactly `/v1/lease`, `/v1/hello` and `/v1/prove`.
- **F6:** a refusal (the hub answered) starts no search; the hub sign-in says "Your hub turned this TV away." with how
  to pair again.
- **1.39.1 review (docs/reviews/review-1.39.1.md):** N1 a signed forwarding note during hub sign-in or a play is
  followed (the new address proves itself first). N2 the lease carries an ask id; the hub (Pi and built-in) hands back
  a lease already granted to the same TV for the same id. N3 the saved address is proved again in parallel with the
  search. N4 `proveSaved()` keeps adopted keys (start check, `reachHub`). N5 a search's result is dropped if the TV left
  or re-paired meanwhile.

## 1.39.2: mDNS resolves one at a time (living room Shield, 2026-12-19)
- **What happened** (corrected after the 1.39.2 review, from AOSP android11-release `NsdService` and netd's
  `MDnsSdListener`): discovery found two ads for the same hub: avahi's "Cats Eye hub on homeserver" (host
  homeserver.local; it comes from the hub install's own `catseye-hub.avahi.service`, so every household has it) and the
  hub's own (host catseye-<id>.local, with `hub_id`). 1.39.1 started both resolves at once. Android 11 allows one
  resolve per app at a time, so the hub's own ad was refused FAILURE_ALREADY_ACTIVE, and 1.39.1's `onResolveFailed` did
  nothing: it was never retried. The avahi ad did resolve: netd sends one `SERVICE_GET_ADDR_SUCCESS` per address,
  NsdService takes the first and logs "no client mapping" for the second, which is harmless. But that ad has no
  `hub_id`, and 1.39.1 dropped it because `null == null` matched "our own hub" on a TV with no built-in hub. The list
  stayed empty and the play said "Can't reach your home hub". Both causes are fixed. A later hub release should put
  `hub_id` in `catseye-hub.avahi.service` so that ad sorts first too.
- **Resolves** (`ResolveQueue`, `sync/HubResolve.kt`): strictly one at a time. ALREADY_ACTIVE is retried after 300,
  600 and 900 ms (3 retries), holding the slot so nothing else starts. A resolve with no answer in 2 s is given up
  (stopped where the API allows) and the next runs; a late answer still counts. API 34 and up use
  `registerServiceInfoCallback` (kept for cancel only after the register succeeds); older TVs (the Shields, API 30) use
  `resolveService` with a new listener per call. NSD sits behind `NsdPort`. A service found again, even one already
  resolved, is resolved again (review M2: a hub back at a new IP under the same name is re-learned).
- **Host names:** an answer with no IP but a host name (API 36's `getHostname`) is looked up with
  `InetAddress.getAllByName` on its own worker threads (`HostLookup.io`, never the scheduler's thread, so give-up
  timers aren't held up; review L4), 1.5 s at most. Only IP literals that pass `HubNet.privateUrl` join the
  list (`HubDiscovery.found`).
- **Recovery** resolves every service seen again (`resolveAgain`, resolved ones too) and keeps its 5 s deadline.
- **Known addresses** (`KnownHubs`, pref `known_hub_urls`, at most 4, newest first): every address that proved itself
  (pairing, a sync, a move, a recovery) and every address our hub's signed forwarding note gave, plus `last_hub_url`.
  The hub's hello and prove answers carry no address list (hub_id, name, keys only), so nothing else is used. Review M1:
  `HubRecovery.find` picks one address per try and reads the mDNS list again before each, so a fresh mDNS answer always
  goes next. Known addresses are tried only when no mDNS answer is waiting, once a resolve has finished since the search
  began or after `KNOWN_AFTER_MS` (1.2 s), and at most `MAX_KNOWN_TRIES` (2) of the 4 tries. Each must prove itself like
  any other. The hub is unchanged.
- **Re-check fixes (docs/reviews/review-1.39.2.md, "Re-check"):** R1 on API 34+ the callback is in the map before the
  register call, whoever finishes first (answer, failure or give-up) is the only one that unregisters it, exactly once,
  and a register that throws leaves nothing behind. R2 `discovered` is changed with `MutableStateFlow.update` (answers
  are delivered in parallel). R3 known addresses wait for a resolve that answered (counted only after its answer is
  delivered) or 1.2 s, and a known try needs `KNOWN_MIN_LEFT_MS` (3.5 s, one connect timeout) left before the deadline,
  so a slow mDNS answer still gets its try. A late answer for a name queued again leaves it queued (no second copy).
- **Accepted, not changed (review L3, L6):** resolves are serial, so a rogue host's ads that never answer hold the slot
  2 s each ahead of the hub, and on API 30 an ad whose address never comes back holds the system's one resolve slot for
  the life of the process (no app-side queue can clear it below API 34). 1.39.1 was just as exposed; nothing unproven is
  used, and known addresses are the safety net. Our own hub's signed forwarding note puts its (still unproven) address
  first in `known_hub_urls`, which can push out the oldest proven one under the cap of 4; only our signed hub can do it.
- **Tests** (`HubResolveTest.kt`): a fake NSD layer that matches AOSP android11 (the slot frees only on a callback):
  two services, the second refused ALREADY_ACTIVE and resolved on a retry; retries capped; a host-name-only answer looked
  up; a public lookup result dropped; a resolve given up and the next one run; real timings found inside 5 s; a slot
  that never frees, recovered through a known address; a hub back at a new address re-learned (found again, and on
  recovery); dead known addresses never starve a live mDNS answer; known addresses capped at their share of tries;
  `AndroidNsdPort`'s API 30 path (a new listener per call, the answer mapping); `answered()` keeps an ad with no
  hub_id and drops our own; known addresses used without mDNS (end to end through `acquire`); an unproven known
  address never used or pinned.

## 1.40.1: Around the league up front on a bye, favorites order, avahi hub_id (2026-12-20)
- **Fantasy** (`FantasyView.aroundFirst`, `aroundHint`, `yourTeamHeader`; `FantasyUi.MatchupView`): with no opponent
  (bye or no game) the list leads: "AROUND THE LEAGUE", its games, then "YOUR TEAM (BYE WEEK)" (or "(NO GAME THIS
  WEEK)") over their rows. Down from the pills lands on the first game. With a matchup, a 24 dp focusable muted line
  replaces the 12 dp gap under the band: "Around the league: N live" when any are live and current, else "N games
  below"; none when the list is empty or unavailable. OK or Down on it scrolls the list to the header and focuses the
  first game. Entering it moving Down (from the pills) passes straight to their first player (spec 1.34 Keys keep), Up
  from their first row reaches it. Back from an opened game returns to that game's row, as in 1.40. Tests:
  `FantasyAroundTest` (bye, matchup lines), `FantasyShotsTest.aroundTheLeagueOpensAGame` (bye: list above their team,
  one Down) and `matchupLineLeadsToAroundTheLeague` (six rows still fit, keys).
- **Favorites order** (`FavoriteOrder`, `ProfileLibrary.favoriteOrder/setFavoriteOrder`, `AppState.moveFavorite`): one
  synced record `p/<profile>/favorder/list` = `{"keys": [channel keys]}`. `favorites()` sorts by it, then by when
  added. Saving keeps keys this lineup doesn't have (after the given ones). Hold OK on a tile in a row with id
  `favorites` adds Move left / Move right / Move to front where each changes something (front only from the third
  place on). Moves work on the row as shown; favorites that are hidden keep their slots. Grouped feeds move together.
  `GuideFilter.FAVORITES` is one "Favorites" section in that order. Tests: `FavoriteOrderTest`, `FavoriteReorderTest`,
  `SportsNowTest.guideFilterNarrowsAndDropsEmptySections`.
- **Hub** (`catseye_hub.py hub-id`, `install.sh avahi_with_id`): see `docs/hub-protocol.md` Discovery. Why keep the
  avahi ad rather than drop it: the hub's own responder (`Mdns`) answers only questions naming `_catseye._tcp`, IPv4
  only, from one address, with no probing or goodbyes; a host A lookup for `catseye-<id>.local` gets nothing. avahi
  answers the host lookups on every interface, and on 12/19 its ad was the one that resolved. Tests:
  `test_catseye_hub.AvahiAdTest`.

## 1.41: scores, game pages and highlights (owner 2026-12-20: "scores from games played ... stats ... highlights")
One feature, UI plus one new read: ESPN's clip streams (see SECURITY.md Egress). Hub unchanged.

**Targets (960 x 540 dp canvas), measured in `GamePageShotsTest`:**
- League page rows (NFL, college football): unchanged 30 dp logos and 20 sp text. Started games add each score
  (20 sp, 36 dp column) after the team name (150 dp, was 170 dp); the status column is 130 dp ("Final/OT", "Q3 4:12",
  "Halftime"), beside the LIVE tag while on. Winner's name and score bold, loser's score muted; a live score plain.
  Heads: "Your teams", "Live now", "This week", "Final" (latest first). Other leagues keep the 1.31 list (no finals).
- Game page (`Screen.Game`, `GameDetailUi.kt`): gutter 40 dp, top 30 dp. Header row: 56 dp team logos, short team
  name at 24 sp with the record (20 sp, muted) under it, scores at 38 sp (winner extra bold, loser muted), the middle
  200 dp column with LIVE, status and network. Actions under it at the pills' size (Watch on <channel> in the accent,
  and the one big highlight tile, 760 x 96 dp (600 cut "Full highlights on YouTube"'s second line on the Shield), first and focused: "Game highlights" with ESPN's recap headline and
  length, or "Full highlights on YouTube"; YouTube only for a finished game (owner 12/20: a live game keeps Watch as its action, clips under it);
  `HighlightPlan.plan`, recap = the longest clip whose headline says highlights, recap or full game). Header and actions never scroll; under them a list of focusable sections
  (12 dp radius panels, focus ring, no scale): Situation (live), "More clips (N)" or "In-progress clips (N)" (cards 250 x 96 dp, headline 2 lines at
  20 sp, "▶ 0:23"), Team stats and leaders (two halves), Scoring by quarter (line score, 44 dp cells), then one panel
  per quarter's scoring plays (team and clock 110 dp, text 2 lines, score after).
- Clip player: full screen video, black; top band with "Highlight 2 of 7" and the headline (24 sp, 2 lines); bottom
  band with a 6 dp progress bar in the accent, elapsed, a hint line and remaining. Bands show 4 s after any key and
  stay while paused, loading or failed. Captions off (ESPN's playlists auto-select theirs; the app's default is subtitles off).

**Keys (game page):** focus starts on the first action (else the first section). Up and Down move between the actions,
the sections and the clips row; Left and Right move along the clips row; OK on a clip plays it; Back returns to the
league page with focus on the game OK was pressed on (`AppState.leagueReturn`, the list's scroll is kept per league in
`AppState.leagueLists`). On the league list, OK on a live or final football game opens its page; Hold OK on a live one
tunes it (the 1.31 action); OK on an upcoming game still sets a reminder.

**Keys (clip player, `ClipKeys`):** OK and Play/Pause play or pause; Left / Rewind back 10 s; Right / Fast-forward
ahead 10 s; Down / Next the next clip; Up / Previous the clip before (on the first, back to its start); Back closes
it with focus on that clip's card. At a clip's end the next one plays; after the last the game page comes back.

**Data:** `ScheduleData.gameDetail` reads `site.api.espn.com/.../summary?event=<id>` (the Game Companion's call) with
the schedule fetch rules (single flight, backoff, bounded cache, foreground only); a live game is looked at again
every 30 s (the shared body copy holds a minute), a final one is kept an hour. `GameDetailParse` takes the header
(scores, line scores, records, status), the box score's team stats by name (`totalYards`, `netPassingYards`,
`rushingYards`, `turnovers`, `thirdDownEff`, `possessionTime`, `totalPenaltiesYards`), the leaders (`passingYards`,
`rushingYards`, `receivingYards`), `scoringPlays`, the current drive's last play, and `videos`. The minute's
scoreboard copy (the live board) wins for the score, status and situation when it has the game.

**Highlights, what ESPN offers (checked with curl on 2026-12-20, NFL week 15):** the summary's `videos` array listed
5 to 7 clips for most finished games (mostly scoring plays, 17 to 28 s each) and none for the games still on. Each clip
has `links.source.HLS.href` (an HLS master playlist on `cmp-espn.media.dssott.com`, 360p to 720p H.264/AAC with WebVTT
captions, relative segment paths on the same host) and `links.source.href` (a progressive MP4 on
`espnmedia-cdn.akamaized.net`); both answered 200 with no cookie, token or sign-in. The `watch.auth.api.espn.com` links
beside them are ESPN's authenticated path and are never used. Each clip also carries `timeRestrictions.expirationDate`
(about 48 hours after posting) and `deviceRestrictions` (a whitelist that included "settop"); Cats Eye drops a clip past
its expiry or not allowed on a set-top box. Terms: ESPN's site API and clips are unofficial and undocumented, used as
the rest of the sports features use them, for personal viewing in the home; the video is ESPN's, streamed as ESPN
serves it, never downloaded, stored or re-served. If ESPN changes the shape, the page simply shows no clips and offers
YouTube. **Full game on YouTube** (no ESPN recap, finished game): the search is "<Away nickname> vs <Home nickname> Game
Highlights Week <N> <year>" (season and week from the summary's header; no week in the postseason; "College Football"
for college), close to how the NFL's channel titles its 10 to 15 minute full-game videos. Until about 4 hours after
the game's end (start plus 3.5 h; `HighlightSearch.maybeNotPosted`) the tile's line reads "The NFL usually posts the
full video a few hours after the game." (on 12/20 the Packers search an hour after the game showed other games first). **How it opens:** `Intent.ACTION_SEARCH` to `com.google.android.youtube.tv` with the query
"<away> vs <home> highlights <Mon d yyyy>" (the game's US Eastern date), then a `youtube.com/results` link, then the
phone app; no API key (a video id would need YouTube's Data API, which needs one).

Tests: `GameDetailTest` (parse, clips, URL checks, status words, week list order, row scores, fetch cadence),
`GamePageShotsTest` (shots in previews/1.41, sizes, keys). Fixtures `test/resources/gamepage` are made up.

## 1.42: pregame choice
OK on an upcoming game within 6 hours of its start opens a centered 640 dp panel (solid background, 70 percent scrim):
the game, "Starts today 6:15 PM · channel", then two full-width pills, "Go to channel now" (focus) and "Set a reminder"
or "Remove the reminder". Back closes it. Focus returns to the game either way. Rules in `game/PregameChannel.kt`.

1.43: moving with the arrows while the channel is still being looked up drops the choice (no channel found still sets the
reminder), and OK on another game asks about that one. Leaving the page drops the press, reminder too. The due reminder's panel is solid too (`backgroundSolid`).
A league whose ESPN calendar has parts (football) is in season for the whole regular season and playoffs, even on days
with no games on the board.

## 1.45: Bring your favorites (targets written with the build)
The owner, 2026-12-24: "ideally i wish you could just read the old app and then take what they have over". Android keeps one
app from reading another's data, so people bring channel names. For someone who isn't technical, with a basic remote, one
TV, no hub and an older Fire Stick. Code: `BringNames.kt` (reading and matching, pure), `BringList.kt` (the list being
checked, and every word shown), `BringState.kt`, `BringPages.kt` (the phone), `ui/BringFavoritesUi.kt`.

- **Where:** a guide step after Who's watching (and Main TV), before Extras, for a profile with no favorites on a TV that
  hasn't been asked (`favorites_asked`; skipping counts). Settings > Live TV and guide > Bring your favorites, any time.
  Not in Look around first. Nothing is made until it opens, and it's dropped when it closes.
- **Start:** "Use my phone" (focused), "Pick them on this TV", then Skip this step or Not now. The guide's column and sizes.
- **Phone:** a 232 dp QR, three numbered steps at 20 sp, the short address on one line at 18 sp, "Pick them on this TV".
  Once a phone opens the page the TV says "Your phone is connected." The TV stays awake while the page is up.
- **Check your list:** in the order given, rows at least 56 dp. A tick: found (OK leaves it out). "?": OK asks. A dot: not
  found (OK offers search or skip). "Answer N questions" leads and walks through the questions; with none left, "Add N channels" does.
  A question shows at most three channels with their section, Search for it, and Skip this one.
- **Pick on this TV:** Search's pad (no Show hidden key), channels only, OK ticks, a running count, Done.
- **Saved:** "Added N channels to your favorites." Next or Done, and Undo, which returns to the list.
- **Reading the text:** lines, commas or semicolons; bullets, list numbers, blank lines, lines with no letters and repeats
  are dropped. 200 names of 60 characters, 12,000 characters in all. Control, zero-width and direction characters go.
- **Matching:** (1) the cleaned name: case, accents, punctuation, quality tags, "US:" style prefixes and brackets gone,
  "&" is "and", "+" is "plus", Pacific is West; (2) without The, Channel, Network or TV, with common short forms (FS1, Nat
  Geo, TCM); (3) the same after dropping a channel number in front, or one of 3 digits or more behind. Those are ticked.
  Asked, never ticked: a network's name, alone or with a number ("NBC", "FOX 5"), with stations about that have it anywhere
  in their name (the TV's time zone city leads); one name on entries that aren't provably one channel; East or West missing
  on one side; two different channels left; a match only in another country's list; and (4) names sharing their telling
  words or a letter or two off. One wrong silent pick is worse than one extra question. Entries are one channel only with
  the same guide id, as feeds the lists group together, or in one section with names that differ only by this TV's
  own country tag or quality words ("AMC", "AMC (USA)"), whatever their guide ids; the name as typed wins, then the plain
  one. Never a broadcast network's (NBC, CBS, ABC, FOX, CW, PBS), never across East, West or +1, never with another
  country or language. Otherwise it's the one that has played well, the one with the most
  feeds, then FHD, HD, unknown, SD, 4K (a small box may not play 4K). "ITV +1" is a channel of its own. The country comes
  from the name, else the section ("ENGLISH (UK)", "SPANISH"); GB is UK; none means the TV's own.
- **Hidden and locked channels** aren't in the set that's matched (the profile's visible channels), so they're "Not found"
  like any other name. Checked again when saving.
- **Saving:** one record per favorite and the one order record, as by hand, after the favorites already there, for the
  profile it was opened on (another profile now: nothing is saved). Undo removes only what was added.
  The order is written from the stored keys, so a favorite saved under an older guide id keeps its place. When several
  channels clean to one name, `ChannelIndex` takes the saved spelling and guide id together, then the guide id, then the
  spelling, then the first (all 1.44 did). Records and keys are 1.44's, so a TV on 1.44 with the same hub reads and removes
  them. Two stations with one cleaned name and no guide id share a key: the first picked is kept, and Saved says the other
  can't be. A key of its own would have left a favorite a 1.44 TV couldn't take out (`BringSavedTest`).
- **The phone page's safety:** the same server, code, checks and headers as phone sign-in (home network only, Host check,
  10 wrong codes close it, 20 requests a minute, no script, no-store). Different: the body cap is 64 KB on this page only
  (sign-in keeps 4 KB); a phone that opened it within the 5 minutes may stay 30 minutes, and no other can open it after
  that; the code is spent when the list is saved. The page holds channel and section names only: no ids, addresses or
  login. Someone on the home network with the code could read those names and add favorites, which Undo takes back.
  Nothing is logged. Leaving the screen, or the app going to the background, stops it at once (`BringStopTest`).
- **Speed budget:** 15,000 channels and 200 names, off the main thread. Measured (made-up names, first run): 0.5 s on the office
  Shield with all cores, 1.5 s held to one core; a Fire Stick itself hasn't been measured. A 30-name list came back to the
  phone in 0.13 s on a lineup of about 3,000 channels.
- **Focus that shows:** `FocusRequester.take` (the guide's choices use it too): a screen with one button had focus on a real
  TV but didn't draw it.

## 1.46: Betting on this TV
Each home decides: someone sharing the app shouldn't get another household's defaults. Code: `game/Betting.kt` (the choices and
what each one shows), `Prefs` (`betting`, `betting_ask`, `before_146`), `BettingTest`, `BettingShotsTest`.

- **Choices:** Off, Lines. Lines is what 1.45 showed, a hub's open bets included. Each `Betting` entry says whether it
  shows lines and whether it uses the household's bets, so "My own bets" can be added as one more entry. This TV only,
  never synced. A stored choice this version doesn't know reads as Off.
- **Settings > Sports and scores > Betting on this TV:** first in the section (under the team list it was a dozen presses
  down); one pill per choice.
- **Off hides:** the Bets tab (Compact, one game or two), Full's Bets column and "Show: Bets", the odds in Full's top bar,
  the strip's Bets and Lines pages, bet events in the strip, and the "games you have a bet on" place in the Other games
  order. Keys and hints skip them: with nothing else to show, Show leaves the top bar, and the strip has no page arrows.
  A kept Bets or Lines page comes back if it's turned on again. Without Bets the tabs sit in one row of four, or two and
  three with Fantasy.
- **Off fetches:** never `/v1/feeds/bets` (`SyncManager.feedAnswer`). ESPN puts its odds inside the scores answer the
  companion needs anyway, so those bytes still arrive and are never drawn.
- **No home hub:** fantasy, Kalshi and open bets come only from a hub, so without one nothing mentions them: no "Fantasy needs
  your Pi hub" in the strip or the column, no Bets page in the strip, no Fantasy in the guide's Extras. On a hub that has
  fantasy and lost its ESPN login, the strip still says it needs a fresh one.
- **Stays:** ESPN's win probability chart and fantasy's chance to win (forecasts, not prices), and channels, programmes and
  highlight titles from outside that happen to mention betting.
- **Old and new installs:** decided once, at the first start of 1.46 or later, before anything is saved
  (`Prefs.decideFreshStart`). A login, a finished guide, a hub or a profile means it was set up before: Lines, no question.
  None of them: Off, and the guide may ask.
- **Guide:** a step after Extras: "Do you want betting on this TV?", No (focused), Just the lines, Skip this step (stays Off).
  Asked once per install; a TV set up before 1.46 never sees it, also when the guide is opened again. Done says "Betting:
  just the lines", or where to find it when skipped.
- **Teams:** up to 1.45 a household that never picked any followed a built-in list, and nothing was saved until someone changed it.
  So "never picked" is told apart for certain: no `cfg/teams` record. At the first start of 1.46 such a TV follows none,
  unless it's on a home hub (joined, or the hub itself), where the list stays (`teams_before_146`) and is saved for the house
  once, after a sync that worked, when neither side has a record (`Teams.adopt`, dated 2001 so any pick wins). A saved record, even one
  that names exactly the built-in teams or none, is always kept. With no record and no built-in list, Coming Up on Live is one
  card, "Pick your teams / Their next games show up here.", and OK opens Settings > Sports and scores. Look around first follows the home sides of its made-up games.

### 1.46: movies and shows in Bring your favorites
Code: `BringTitles.kt` (reading and matching, pure; `BringTitlesTest`), the rest where 1.45 put it. Same screens, sizes, phone
page rules and limits as 1.45 unless said here.

- **Where:** the phone page has a second box, "Movies and shows (optional)", under the channels; on the TV, Start and the list offer
  "Pick movies and shows on this TV" and "Add movies and shows". Either kind alone is fine. One list to check, channels first, then
  a "Movies and shows" heading; one run of questions; one Add ("Add all 68" when there are both); one Undo.
- **Later:** a "Bring your favorites" button under Set-up guide in Settings > Profiles and account, the section Settings opens on.
  The one under Live TV and guide stays.
- **Reading:** one title a line, up to 300 of 120 characters, 16,000 characters in all (the body cap stays 64 KB). Titles have commas, so
  a line is split at them only when most of the pieces are titles here and the whole line isn't. "1944" is a title. A list
  number goes only when no title is written with it ("(400) Nights of Rain" stays).
- **Ticked** only when it can mean one title on this service: the same letters and digits (case, accents, punctuation, "&" or "and", a
  "US |" or "4K -" in front and "(FR)" or "[HD]" behind don't count), and the same year when one was given. One title listed several times
  (one TMDB id, or one kind and year) is one title.
- **Asked** (up to three, the nearest year first): both a movie and a show; more than one year and none given; a year that isn't here; a
  title listed without a year; "The" or "and" missing with no year to settle it; a title ending in "...", even with one match, unless
  its year agrees too (the other parts of a series may simply not be here); a country typed that the title doesn't name; only in
  another country's section; a letter or two off.
- **Saving:** one record each in the profile's movies or shows, as adding by hand writes it, the first one given shown first. What's in
  the list already is left alone; what the profile can't see (hidden or locked sections) is never matched or saved.
- **New episodes:** a show starts with everything there today counted as seen (`ProfileLibrary.follow`), by hand too. An episode watched
  before the show was added had been its only baseline, so the rest read as "116 new".
- **Speed budget:** 300 lines against 8,000 movies and 2,700 shows, off the main thread, built when a title is first asked for and dropped
  with the screen. Measured in the unit test on the build Mac, first run: 0.2 s, and the
  matcher holds 4 MB. Not measured on a Fire TV Stick yet.

### Fire TV Sticks (2026-12-25)
1.45.0 was installed on a real Fire TV Stick 4K 2nd gen (AFTKM, Fire OS 8.1, 1.7 GB). The first gen Fire TV Stick 4K (AFTMM, Fire OS 6) can't
run Cats Eye: Fire OS 6 is Android 7.1 and the app needs Android 8.

### 1.46: the strip without fantasy
Code: `game/GameStrip.kt` (pure; `GameStripTest`, `StripShotsTest`). For a TV with no hub, or a hub that sends no fantasy. Only what
the companion fetches anyway (the league's board and this game's summary, at their own pace); no request is added. Everything is
as old as the spoiler delay says; a game with nothing old enough is named without a score.

- **Full, first page ("Game"):** up to three items, 20 sp bold, 18 sp, 16 sp muted; a long play wraps to two lines and drops the third.
  - Before: each side's season leaders; else the teams with their records; then when (this TV's time) and where.
  - During: the last score, the last play, the leaders (passing, rushing, receiving; points, rebounds, assists; points, goals,
    assists, saves; hits, average, home runs, RBI, strikeouts), then Around the league. Basketball leads with the last play.
  - After: the final leaders, the last score, Around the league.
  - What the panel shows already is left out: leaders in the columns, scoring plays when they're listed on the left. If that leaves
    nothing, it's said again rather than showing an empty bar.
- **Second page ("League"):** "Around the league, on now" with the scores, else "later today" with start times; this league only, the
  viewer's teams first, whole games only, "+N" for the rest. Not there when there's neither. Then Lines, when betting is on and
  the game has some. With fantasy the pages are 1.23's, with League after them.
- **Nothing at all** (no summary, play, records, time or channel, and no other games): no strip. The video grows from 64% to 73% of the
  width, the columns narrow to 13.5%, and Down from the video does nothing.
- **Compact:** the strip keeps the score and the last play; under it the leaders (16 sp), and before the start or after the end what
  the first page says. With fantasy it's unchanged, and so is two games side by side.

## Screen saver
Code: `ui/ScreenAwake.kt` (`ScreenAwakeTest`). On a real Fire TV Stick 4K (AFTKM, 1.45.0) the screen saver started in the middle of a
live game after the TV's 5 minutes: nothing in the app told Android the screen was in use.

- **Held** while a player should be playing: live TV (whole, with the Game Companion, side by side, in a small window), movies, shows,
  catch-up, highlights, trailers and the guide's small picture; through tuning, buffering, reconnecting, a channel change and
  the gap to the next episode.
- **Let go** when it's paused, over, showing an error or "Your stream moved", closed, or the app leaves the front; and after
  10 minutes with no moving picture, so a dead stream doesn't keep a TV on all night. A new channel or title starts that wait again. A
  trailer doesn't report its end, so its hold always stops 10 minutes after the last press of Play.
- **How:** the window's FLAG_KEEP_SCREEN_ON, set in one place; each player, and the phone page of Bring your favorites, has its own hold,
  so one ending never drops or leaves on another's. No wake lock. A trailer holds from its own window, which covers the app's.

## Spare connections on the TV's small servers
Browsers open a connection ahead of need and stay silent on it. The phone pages answered such a one with a 400 after 10 s, which Chrome
read as the answer to its next request; and four silent connections took all four workers, on the setup page and the TV's own hub
too. Now a connection waits in `WaitingRoom` (`sync/MiniHttp.kt`) until its first byte: no worker, at most 32 (the oldest goes), closed
after 10 s with nothing written. Half a request still gets a 400 on the phone pages. The 10 s for a request run from its first byte.
The Pi hub never had this: it reads on one selector thread. `SpareConnectionTest` uses real sockets.

## 1.47: Grid and List
Code: `ui/GridUi.kt`, `ViewOptions.offers` in `Layouts.kt` (`GridLinesTest`, `GridViewTest` and one test per Look). Owner: hold OK on Shows, "Jump to a
row, view…", Show as: Grid did nothing. Every page with a hero drew rows whatever was picked.

- **Where:** Home, Movies, Shows and Live, in every Look. Grid and List take the page: the nav, one line about the focused title (Info panel)
  and the titles, with no hero. Rows are the default and look as before.
- **Grid:** the rows' own cards in lines that fill the width: 8, 7 or 6 posters at Card size S, M or L (Compact, top nav), 5, 4 or 3 wide ones.
  Coming Up and Leagues stay one line that scrolls sideways; a sports row still ends in All sports now. Clean pills' poster doesn't widen.
- **List:** a line per title, 54 dp (44 with Spacing: Compact), the name at the left and its details from the middle.
- **Focus:** the same title after a change of view, a title's page, the player or a menu. Up from the first line goes to the tabs (Left in Library
  rail), Back goes to the tabs, hold OK opens the rows' menu. Left on a line's first card and Right on its last stay put. In Library rail,
  Left on Coming Up's and Leagues' first card opens the rail too (rows as well; it was used up before).
- **Rows rebuilt behind the page** (Recently Watched after the player, Continue Watching, sports): focus follows its title to its new line, or goes
  to the title now in its place, and is never pulled from the tabs, a menu or a panel. Rows that arrive above a page at its top bring it back up,
  as far as the focused card allows (`GridFocusListTest`, `GridFocusGridTest`, `GridLateRowsTest`).
  Going to the tabs is final: Back pressed while a closed menu's focus is still on its way to a card (a few frames) used to be undone by it;
  now focus on the tabs, or a press in the page, calls that off (`GridLeaveTest`, every Look, one step of the main thread at a time).
  1.48: only a key press does. As a menu, a panel, a page or a prompt goes, Android gives focus to the first card or the tabs for a moment
  (seen on a Shield, never in the JVM tests); that changes neither the place kept nor the way back to it (`BrowseUi.hold`, `RemoteIdle.presses`,
  `GridTransientTest`, which moves focus there by hand at each step).
- **Featured** is an ordinary card on Home, there only when no other row has its title.
- **Smooth:** a line is one lazy item, so only what's on screen is built. A row's 60 cards used to be one item.
- **Offered only where it works:** Card size not in List; Art only in Grid, and not on Live; Spacing not in Rows; Info panel not in Rows under a hero;
  Newest and Rating not on Live. Card size now changes channel cards too, L is a real step up in Compact on pages without a hero, and
  Sort covers the service rows (not a Top 10).

## 1.47: Rename on "Who's watching?"
Code: `ProfilesScreen`, `AppState.renameProfile` (`ProfileRenameTest`). Rename sits beside Avatar under each person and opens the app's keyboard on the
name. 24 characters at most, never blank. A person with a PIN is asked for it first. It writes the record the setup page's rename
writes, so it syncs the same way. The people scroll sideways when they don't fit.

## 1.47: search order
Code: `SearchIndex` (`SearchRankTest`). Channels: the one that was typed, whatever its case, spaces, punctuation or HD, FHD, UHD or 4K at the end;
then the viewer's favorites that match; then the same channel with a tag in front ("US: CNN HD"); then names that start with the query
as whole words; then the rest in the old order (starts, a word starts, anywhere). A plus is part of a name: "espn 2" isn't ESPN+ 2.
Movies and shows: the title itself first, then the old order. Two things hid a plain CNN: the 40 kept were the first 40 found, before
ranking, and channels without a logo went after all the others. Now everything is ranked, then capped, and logos lead only
inside a group. Hidden channels aren't in the index, as before.

## 1.48: settings that do what they say
- **Search rows** (`SearchScreen`, `SearchTypedTest`): a new query puts every results row back at its first card, unless focus is in that row. A lazy
  row otherwise keeps its old first card, and a better match put before it is off the left edge.
- **Who's watching** (`AppState.settleProfile`, `askWho`, `SyncManager.followProfiles`; `Profiles148Test`). A match at a hub join moves the
  TV's choice of person, its channel edits and its channel volumes to the household id. A profile that's gone asks "Who's watching?"
  when no player, guide, sign-in or setup page is up. What this TV added under a profile after it was removed is asked about
  once somebody is picked (`Leftovers`, `LeftoversPrompt`, 720 dp, Leave them focused): Add moves it to them, Leave them (or Back) keeps it stored
  where it is and never asks again. Nothing added, no question. Nothing ever moves to a person without Add. Back works on that screen only when somebody opened it.
- **Home rows** (`HomePlan.OFF_HOME`, `settingsRows`, `moveUp`): the list shows only rows that can be on Home; the others keep their place in
  the saved order. A pinned row reads "(pinned)" with Unpin in place of Move up. Reset Home asks in a 620 dp panel, "Keep it as it is"
  focused.
- **Shown by hand** (`Lineup.Rules.shownForeign`, record `lineup/show`): a section shown under a language rule. Kept apart from 1.14's
  `show` set, which never beat English only, so an update shows nothing new.
- **Logins** (`SyncManager.takeLoginsHome`): vault first and read back, then out of the hub's file. A login another TV shared that nobody
  approved stays in the hub's file.
- **A new tune in an open player** (`PlayerScreen`, "a new tune request"; `ReminderRetuneTest`): the stream is keyed by the channel, never by its place
  in the list.
- **Held scores** (`BetsPlan.shownOdds`, `CompanionText.redZoneRow`, `redZoneOrder`, `heldPickerLabel`): what's drawn comes from the snapshot the panel delay
  ago, or it isn't drawn.
- **Can't decode the picture:** when an app can take the stream the error card says in words that OK opens it there, and Hold OK's Options
  start with Try again. With no such app OK tries again, as before.

## 1.49: Other games
Owner, 2026-12-27, watching NE at NYJ: other sports that are on, scores on every card, and RedZone and NFL Network in the row.
Code: `game/OtherGames.kt`, `GameZap`, `AppState.ringParts`, `OtherGamesRow` (`OtherGamesTest`, `OtherGamesRowTest`, `OtherGamesPartsTest`).
- **Cards:** 92 dp high, 12 dp apart. A game: 240 dp, the score at 20 sp, then period and league (NCAAM for the men's college game), then Watching, Yours and the channel at
  16 sp. An event with no score: 280 dp, its title on up to two lines at 20 sp, then the sport and channel.
- **Scores** (`GameZap.shownScore`): ESPN's snapshot from the card's own channel delay ago, never sooner. The row wakes when the next one is
  due (`DelayedWake.MARGIN_MS`) and looks at least every 5 s. Until then every card says "Score soon". A snapshot already 3 minutes old back then
  (`GameData.MAX_STALE_MS`) isn't shown: the buffer keeps one from the first tune, up to hours old. The order uses the same delay, and
  a game still waiting is ordered as level with no period, so overtime doesn't show in the order either.
- **RedZone and NFL Network** (`NflChannels`): by channel name, in the visible lineup only, one card each on its best feed, while an NFL game is
  live. RedZone goes by its guide; with no guide it needs two live games (1.49.1: and only when it airs). No NFL Network card when it's already the feed of a game's card.
- **Other sports** (`OtherEvents`): Sports Now's events that matched none of the five boards. Out: talk, news, replays, previews, highlights,
  a past year or season, a bare "College Basketball" the guide doesn't mark live, and a pro game ESPN doesn't have on now. At most 10, and 4 a sport; the
  channel on now always has its card.
- **Soccer and men's college basketball scores** (`ExtraScores`): two ESPN boards (all soccer in one), at most once a minute each, only while the
  row is open and a card could use them, or as the side by side picker opens (it waits 2 s at most). The games show first, these after. Kept off
  `League`, so the Game Companion, bets and fantasy don't change. A busy day's board is 3.4 MB (402 games, 2026-10-24), so it's read game by game
  (`EventReader`, 12 MB and 600 games at most) and a score is stamped once the whole answer is in. Both teams must be named, and the game must start
  from an hour before the programme to two hours into it; a women's or youth feed (title, channel or section) never takes a score from these.
- **A game that ends** keeps its card until the picture on that channel gets there (`GameData.stillOn`); the channel on now always keeps its own.
- **History** (`GameData.HISTORY_GAMES`): 128 games; past that, ones that aren't on go first, never one that's pinned.
- **Same title, no teams** ("College Basketball" on four channels): a card per channel.
- **Order:** their teams; RedZone; NFL Network; games with their bets; their fantasy starters' games; then the sport on now before the others,
  games with scores before titles, closest first. The row opens with the game on now right after RedZone and NFL Network, two cards before it in view (`GameZap.opened`; the order Up and Down step in
  is unchanged). While the row is open a refresh keeps every card's place (`GameZap.hold`). Focus lands on the
  channel on now; if the focused game ends, it goes to the card in its place.
- **Up and Down** (from a game row, the row closed) stop at the five leagues' games and RedZone. On NFL Network, soccer, college basketball or a
  title-only card they zap the channel list, as on any other channel (after a pick from this row, that list is the row as it was).
- **Watch side by side** lists the same stops in the same order, still 12 at most.

### 1.49.1: reruns (owner, 2026-12-27: day-old soccer and a 2023 fight shown as on now)
- **When in doubt, show it.** Hiding a live game costs more than letting a rerun through.
- **Rule** (`OtherEvents.rerun`): once its board has loaded, a two-team soccer or men's college basketball event with no game on that board now has no
  card. Kept: one that shares a team or a word of a team's name with a game that's on, or due to start during the programme (ESPN and the guide
  spell the rest differently; no score is claimed); one a guide marks live in a competition ESPN may not have; and always the channel on now. A game the
  board has as over is a rerun whatever the mark says, once that channel's delayed picture is past it (`stillOn`).
- **Names** (`fold`): no accents, dots or apostrophes, and a short list of teams with two names ("Connecticut" and UConn, "Mississippi" and Ole Miss, "Sheff Wed"), for
  scores too. "Duke (5)" and "Man City (ENG)" are who they say; "Miami (OH)" isn't Miami, "Duke (W)" isn't the men.
- **What is held to a board** (`home`): a title, channel or section with a word that is soccer's alone (soccer, Premier League, La Liga, Ligue 1, MLS, UEFA, FA Cup and
  so on), or college and basketball. "Bundesliga", "Serie A" and "Champions League" need one of those words or "football", because basketball and handball use them.
  Never held: a World Cup that isn't FIFA's, another "<word> Premier League", Premier League 2, women's and youth games ("Frauen", "Femminile", "(W)"), school and small college
  games, and leagues ESPN doesn't carry (`elsewhere`). An event whose sport isn't named is left alone too, except a soccer game the board has as over.
- **The live mark** doesn't count for the competitions ESPN has whole (`everyGame`: Premier League, La Liga, Ligue 1, MLS, UEFA Champions and Europa League).
- **A board that didn't load hides nothing:** an outage would empty the row of games that are on. The card has no score, as for a pro game.
- **Measured 2026-12-27:** all 230 games of the 51 competitions with games on 10/24, asked one by one, were on the "all" board. In a public UK guide (12/26 to 12/29, times
  corrected) 35 live soccer airings (15 games): 26 matched by both names, 9 by one, 0 by neither.
- **The day is asked for by name** (`dates=`, US Eastern), and yesterday's too until 6 AM. If either fails, the read failed: the last good board stands until it's 3 minutes old.
- **A board on its way** (`ExtraScores.waiting`: the first look, or back after a pause) holds its events back; one that just failed doesn't. The side by side picker
  reads both boards at once and leaves out what's still waiting after 2 s.
- **No board** (fights, tennis, rugby and so on): only the title can tell (`OtherEvents.old`): a UFC number already fought (`UFC_FOUGHT`, 335; raise it
  with a release), any numbered Bellator, a season gone by ("24/25:", not "Stage 20/21"), "Hlts". Anything else can't be told from a live one.
- **RedZone** also needs the clock: regular season Sundays, 1:00 to 8:30 PM Eastern (`NflChannels.redZoneTime`), guide or no guide. The RedZone channel
  they're on keeps its card after that, so Up and Down go on stepping games.
- **Two reads of a board:** the second waits for the first, 15 s at most (`ExtraScores.WAIT_MS`).
- **The Sports list** (owner, 2026-12-27: "fix the reruns in the sports list too"). One decision for both, `OtherEvents.isRerun`, kept steady by one `RerunJudge`
  (`AppState.reruns`): what was a rerun stays one when a board goes quiet, until a board has that very game on or about to start. In the list a rerun has the REPLAY badge and
  comes after everything that's on; it's still there to watch, and the count says "3 replays". Not known (no board for the sport, or not read): as before.
  - A game that's on with both teams in the title is that programme's, however long the block it's listed in ("Duke at Kansas" from 2 PM to 2 AM).
  - A pro game is missing only when the teams are plainly the US ones: not another competition (Big Bash, NBL, NRL, AFL, summer league, high school), nor a nickname after
    another town's name ("Sydney Kings", `SportsDetect.otherCity`). A pro game matched and not over takes back what was remembered; one that's over is remembered.
  - *Places hold.* The On now row is put in order by each visit's first answer, unless they've already moved. While it's open, and on Back from the player, a badge can change but no card moves
    (`SportsNowPlan.arrange`); a new one goes in beside its neighbour.
  - *Reads.* Only while the list is open, only a board some card could be settled by, at every other minute tick (`ExtraScores.LIST_AGE_MS`), with Other games' cache, single
    flight and backoff. The list waits 2 s for them at most; an answer later than that changes badges only.
  - *Home's Sports Now row and Live's Sports on Now* hold what's on, so known reruns and finished games are left out (`AppState.liveOnly`). They read nothing for it: they go by
    what's cached and by the title.
  - The Champions Classic and "World Baseball Classic: USA v Japan" are LIVE: "classic" alone is no replay. A pro game counts as missing only from a board that is whole and under 3 minutes old (`GameData.loaded`).
  - Coming Up, reminders, the guide and league pages don't use any of this.

## 1.49.1: a movie refused part way
Living room, 2026-12-27: a movie stopped with HTTP 416 ("that part isn't in the file"), the account fine and no stream in use, and played again by
hand four minutes later. Media3 never retries a 416, the quiet re-opens (1.34.2) left it out, and the player reconnected only after network errors.
Code: `QuietReopen.kt` (`RangeRefused`, `ShortRefusal`), `VodPlayerScreen.onPlayerError` (`RangeRefusedTest`, `MovieRetryTest`).
- **When we ask past the end:** by the length the first server gave, we don't; Media3 stops reading there. The panel sends every open to a server
  of its choosing, though, so a re-open (a dropped connection, a seek) can reach one with a shorter copy. With no length given, a
  connection that drops after the last byte is asked for again exactly at the end.
- **Quietly first:** a re-open refused with 416, or answered with a whole file that ends before our place, is asked again after 0.5 s and 1 s, the old
  connection closed first and never reused. What's in the buffer plays on meanwhile.
- **Then "Reconnecting…":** the player starts the same file again after 2 s, then 5 s, each with its own two quiet tries: nine asks for that spot in
  all. `prepare()` only, so the place, the sound, the subtitles with their timing, and play or pause stay as they were. A 5xx
  once the title was playing gets these two starts as well (Media3 has retried it three times by then). A minute of good playback gives them back; 12 a
  player at most. Back, another title or leaving the app cancels.
- **Then the error card**, OK trying again from the same spot. A 416 is never "in use on another device" or "isn't available". 401, 403, 404 and the
  other refusals are as before.
- **A shorter copy that answers normally** (a 206 that ends too early) is treated the same, or Media3 takes its end for the title's: the picture
  freezes, the clock runs on and the title is marked watched. An answer is too short when it ends before the longest length this player has seen for that
  address (`Lengths`: http only, 16 addresses, in memory, never logged). A fresh start is held to it too. If the provider really put a shorter
  file there while it played, the error card shows, and OK plays what's there now (1.49.2). Not for
  catch-up, whose files can differ from one ask to the next. A server that gives no length plays as before.
- **At the end:** a 416 exactly at the file's length, or with 2 s or less of the title left, is the end.
- **Problem log:** "asked for byte N of M, server has K" (K when the server says it), on each try, on the last refusal, and when a quiet try worked.
- Live TV doesn't use any of this. Catch-up plays in the movie player, so it does.

## 1.49.2: small fixes
Seen in the living room on 1.49.1, 2026-12-27, about 11:45 PM.
- **Your Teams holds what's on** (Home and Live; `AppState.teamRows`, `game/TeamCard.kt`; `YourTeamsLiveTest`, `TeamCardTest`). A finished game had a red LIVE
  under "Live now". It now leaves, by the same decision as Sports on Now (`liveOnly`), because the title says so and because a finished game's score has a place already: the
  Sports list, as a REPLAY. With nothing on, the row is "Starting soon", or gone. The Featured card goes by the same list.
  - *No spoilers.* The card's score is ESPN's from the channel's delay ago (30 s unless they set it), and the programme's title until there's one that old. A game that ends stays, with LIVE and the
    score as the picture has it, until the picture is there too. Then it goes with no word of the result. Before, the card had ESPN's score at once.
  - *The badge* is the Sports list's (`SportsBadge`): LIVE for a game, ON NOW for a show about the team, IN 24 MIN for one that hasn't started (it said LIVE).
  - *Each channel by its own delay.* Two channels with one game: the one set further behind keeps its card until its own picture is there.
  - *A replay listed later on the same channel* isn't a game to wait for, and is remembered as a rerun, so it doesn't come back when the board goes quiet. A second game that day is on the board as its own, and stays.
  - *Focus* (`sportsHandOff`, `SportsHandOffTest`): a card that leaves under the focus hands it to the card now in its place; a row that leaves, to the row that was under it. Not
    when focus is on the tabs, the hero or a menu, and not once a key has been pressed.
  - The minutes in "IN 24 MIN" count down while the card is on screen.
  - A final is never put on another programme: "Nuggets Postgame Live" and a game ESPN spells some other way show their title.
  - *Reads.* The boards of the leagues their teams are on in, by the minute tick, only while Home or Live is up, at most once a minute; they're the ones the cards read. If
    ESPN can't be reached nothing leaves the row. Once a game is known to be over it isn't asked about again.
- **Placeholders** (`SportsDetect.isFiller`): "No EVENT Today", "No games scheduled", "Next event: ...", "Off-air" aren't sport on now, so they're not in the list or the count. Only at the start of a
  title or after a channel's name ("F1 TV: No Event"), and "no game" only with a word like today or scheduled: "No Limit Wrestling" and "UFC 340: No Contest" stay. Your Teams goes by it too ("Next Game: Nuggets at Lakers").
- **Canadian Premier League** (left as it is): a rerun of it still says LIVE. ESPN doesn't carry the league: `can.1` is an unknown league to its scoreboard, it isn't one of the 220 soccer
  leagues it lists, and none of its clubs is on the "all" board on a day in the season (checked 2026-12-28). So a missing game says nothing, and `elsewhere` leaves it alone.
- **The Sports list's focus** (`SportsRow`; `SportsFilterFocusTest`): the card that had focus is forgotten once the viewer leaves it, so a filter keeps the focus when it's pressed. A card that's taken away under
  the focus still hands it to its neighbour. A card losing focus while it's still in the row was left; one no longer in it was taken away. Opening the player isn't leaving it.
- **Grid and List: a title's place** (`GridLines.moved`; `GridFocusTwiceTest`): when the rows change, the focused title's place is noted as it is in the new ones. It was noted only as focus came
  to a card, so a title that moved and kept the focus (along its line, or because focus was on its new card before it was put back there) sent it, once it went, to whatever was at its old place. In 1.49.1 too.
- **Reconnecting after a network error** (`VodPlayerScreen.again`): the same steps as after a refused part. Another episode picked meanwhile starts at its own place, and a paused title stays paused.
- **A shorter copy** (`QuietReopen.kt`): one that's short by 0.1% or less plays, and so does any length once OK is pressed on the error card (for that address, until the title is opened again).
  Neither can bring back the frozen end: where such a copy stops, the rest is asked for (three asks, from another server if there is one), and with none it's a
  refused part like any other. (A `.ts` file says how long it is by where it ends, so once OK has let a cut-short copy of one play, its
  end does count as the title's.) So: the end if 2 s or less of the title are left, else "Reconnecting…" and the card.
- **The guide keeps itself up to date** (`GuideRepository.check`, `GuideCache.isDue`; `GuideKeepsUpTest`, `GuideRefreshPlaceTest`). A family's TV, 2026-12-28: "No guide information" on every channel. The
  guide's age was looked at only as the app started, and TVs keep an app running for days, while it holds three days ahead at most.
  - *When:* on every return to the front, as a player closes, and every 30 minutes in front. It's due past 12 hours, or with less than 6 hours of listings left; by itself never within 2 hours of
    the last one (a provider that only sends a few hours is always "due"). Never in the background, in picture in picture or in preview. One at a time, with Update guide.
  - *Listings left* go by when half of the channels run out (`GuideData.runsOut`). `to` is only where the kept window ends, so a provider that sends one day looked good for three.
  - *Playback first:* never by itself during a movie, an episode or a replay; the player closing asks. During a live channel, only with less than 2 hours left, and only if the guide had more than that when it came (from
    a provider that never sends more it would run every two hours). 1.50: or once the last one is 6 hours old. The guide's own small preview doesn't count: the viewer is looking at the guide.
  - *An empty answer* is refused while the old guide has anything left. With nothing left it's taken, and asked for again after 2 hours, not 12.
  - *Failures* keep the old guide and wait 1, 2, 4, 8, then 10 minutes, and an hour from the sixth in a row (`GuideRetry`; a clock set back never makes it longer). Coming back to the front doesn't skip the wait; Update guide does. With less than 2 hours left it asks again as the wait ends, else
    at the next look.
  - *The provider's stream limit:* the guide is a plain download (`xmltv.php`), not a stream, and takes no slot in `StreamGate`. Panels count streams, not these; one that counted them couldn't be told from here.
  - *Channels with no guide of their own* show the provider's next four programmes, asked for once per app start; they're asked for again once those are over, at most every half hour.
  - *Nothing moves* on Home, Live or in the guide when it lands. Sports only can gain or lose channels then, so the grid stays on its channel, not its row.
  - *A grid left open* (Guide as Home, a TV that slept) stayed at the time it was opened, where a fresh guide has nothing, and "now" was off its end after three days. Two hours on, with no press for half an
    hour, or as the TV wakes, it goes back to now.
  - *Settings* works out "updated 3 h ago" as it's shown.
- **A page that's loading says so** (`AppState.stillLoading`, `EmptyWords` and `PageWords` in `Browse.kt`; `PickedNameTest`, `EmptyPageTest`). Owner, 2026-12-28: "i dont like when its loading and it say nothing here yet", after picking a
  name as the app starts.
  - *Why:* the loading line went by `profileLoading`, which ends when that person's lists are built. Home's rows come after that, built in the background, and until then the rows kept from *during* the
    loading were shown: none. In the log Home was drawn in 657 ms with "rows built in 0 ms", and its first pictures came 9 s later. A name picked before the catalog was ready changed nothing on screen at all.
  - *From the press to the first rows:* "Loading Sam's Home…" with the spinner. While the catalog behind the picker isn't ready the picker shows it (Back picks again), then Home.
    With one person in the house it's "Loading Home…".
  - *Each tab:* "Loading movies…", "Loading shows…", "Loading live TV…", 40 dp under the tabs. Live always has Leagues, so its line is under those, where the channels will be. It goes by what's
    really on its way: the person's lists, the catalog, the tab's rows, and the first sports or Coming Up look. After 15 s only work that's still running counts.
  - *No flicker:* the spinner stays half a second past the last thing it waited for; with nothing on its way the page is blank for a quarter second, then says it's empty; once it has, it doesn't go back to loading.
  - *Empty:* Home "Movies and shows you start, and your favorites, show up here."; Live "Pick a channel in the Guide. Your favorites show up here."; Movies and Shows as before. After a failed load, the error's own words.
  - Focus is on the tabs meanwhile. TalkBack reads the line once. The hub's lines are as they were.
  - Also: Search with no catalog yet says "Loading your library…"; the Guide, its cells and Live's panel say "Loading the guide…" while the very first guide is on its way.

## 1.50: playing without the hub
Owner, 2026-12-28: a Shield taken to Hawaii has to play, and so does the house if the hub's computer dies. Up to 1.49 a login from the hub played nothing until
the hub answered (1.17 H2), so two TVs could never share a one-stream login. Now the TV service's own count decides (`sync/AwayPlay.kt`, `SyncManager.playAway`, `watchAway`; `PlayAwayTest`).

- **When:** only after the lease, its retry and the search for the hub (1.39) have all failed. With the hub up nothing changes: the same calls, the same leases.
  The next play doesn't search again while the hub is still quiet (the sync loop looks every 2 minutes at most); before it says no, it does.
- **Which login:** the one saved on this TV, only. Never another of the household's, whatever is free.
- **What it says and does**

  | The TV service says | The TV |
  |---|---|
  | Free | Plays. Once, until the hub has been back: "Can't reach your home hub. Playing with the login saved on this TV." |
  | In use | "This login is being watched somewhere else", Try again. The other screen is never touched. |
  | No count | "Is another TV watching?", **Play anyway**. Only the person can know, so they're asked. One yes lasts until the hub is back, 4 hours after the last stream without it, or the TV being left alone for an hour with nothing playing (`AnywayYes`). Up and Down to another channel isn't a yes. |
  | No answer | "Can't reach your home hub or your TV service", Try again. A stream from the same server wouldn't start either. |
  | Login refused, account not active | Says that. |

- **This TV's own last stream.** The service can count a stream for over a minute after it ends (`LimitGrace`). For 15 s after one of its own the TV doesn't ask at all, so channel after channel
  and guide previews start at once; up to 90 s after, "in use" may still be that stream, so the player says "Checking your login…" and looks again every 4 s until it can't be (`awayChecking`), or the hub is back and can be asked. Inside a player nothing asks: channels and the next episode are on the login it holds.
- **A picture that's on when the hub goes** stays on. At the lease's deadline (40 s without an answer) the TV looks for the hub, then plays on without it, on the login it's already on.
- **Two TVs in the same second** (`Looks`; `LooksTest`, 500 made-up evenings with a service that counts an ended stream for 90 s more). Each looks at the count again 10 to 25 s after starting. More streams than the plan allows, three looks
  in a row: somebody else is on.
  - *Its own streams never count against it.* A connection of its own that closed in the last 90 s (a preview, a channel change, a seek) may still be counted, so it doesn't look until that can't be, and starts the three looks over.
  - *One stops, not both.* The one that stops is still counted for a while, so they may not decide close together. There are 8 turns by the clock, 135 s apart, and a TV's comes from its device id; it stops only in its own turn. That can take
    up to 18 minutes, on a service that lets both play meanwhile. Two TVs with the same turn (1 pair in 8) can still both stop; Try again then sorts it out.
  - One quiet look ends it. No answer isn't a quiet look: asked again after 20 to 40 s, then twice as long each time, up to 10 minutes.
  - *HLS* opens a connection for every piece, so such a stream is never looked at.
- **A stream that lost its lease** looks 15 to 25 s after the search for the hub: a hub that's still running gives the login out 50 s after this TV's last word. No turn is waited for, since the other TV has a lease and isn't looking.
- **The hub comes back** under a picture: the old lease is renewed if it's still good (or the TV stops if a main TV was given the login meanwhile); otherwise it leases the login that's playing, by its
  id, which never bumps another TV. The picture isn't touched. If another TV has that login it plays on, asks again every 30 s (after three quiet looks less and less often, up to 10 minutes), and the count is looked at again. The login's id is kept unless the hub no longer lists it.
- **No stays no.** A signed refusal, or the hub's own "unauthorized", isn't "can't be reached": "This TV isn't paired with your home hub any more". It's remembered, so a removed TV doesn't start playing when
  the hub then goes away. One removed while it was off can't know. A 401 with none of the hub's words in it (a hotel's sign-in page at that address) is nobody's no. Another household's hub answers in the same words, so `/v1/hello` is read first: only a hub with our hub's id is
  believed. Any other counts as our hub not being there.
- **Side by side** needs the hub: "Can't reach your home hub, so a second game can't start." Two games already on both carry on.
- **The hub proves itself first** (`HubContact`; `HubProvesFirstTest`). Sync, status and lease requests are signed but readable, and some other device can be at the hub's old address on another network.
  After the app starts, a failed contact, a new address of this TV's own, or 20 minutes without an answer, `GET /v1/prove` (which carries nothing) goes first, and nothing else unless the answer is signed
  with this TV's key. At home that's one small request at the start, none after. Heartbeats, claims and releases carry only a lease id and don't wait. No new permission: the network is told by the
  TV's own address on it, so another network with the same address, with no failed contact between, isn't noticed until 20 minutes have passed.

**Also in 1.50**
- **No search for a hub before anybody asked** (`SyncManager.lookAtStart`; `HubSearchTest`). On Android 17 a search opens the system's "Choose a device to connect". The Welcome screen starts none, and from Android 17 on a
  TV with no hub looks only after "No, there are more", "Use my home hub" or Settings > Hub and sync. Older versions have no box, and still look as the app opens, for an invite.
- **The guide beside a channel left on all night** (`GuideCache.LIVE_GAP_MS`): fetched again once the last one is 6 hours old and it's running out.
- **Who's watching:** after Back while "Loading Sam's Home…" shows, a name has the highlight again.
- **The person already in use, picked on opening,** isn't built a second time (`AppState.listsReadyFor`), unless anything kept on this TV has changed since, a sync that just landed included (`RecordStore.edits`).
- **Long lists** (`SyncClient.sync`, `SLICE_BYTES`; `LongListsTest`, against the TV's own hub and `catseye_hub.py`): at most 128 KB of changes in one request, and as many requests as it takes. Both hubs refuse a body over 256 KB, and
  that refusal (413) isn't signed, so the TV took the hub for a stranger and sent the same request for good. A sync that's cut off after a part that brought changes still shows those. With less than that waiting the request is byte for byte the one 1.49.2 sent. A 413 now says "Your hub wouldn't take that much at once."
- **Joining keeps each item's own time** (`RecordStore.rekey`; `JoinKeepsTimesTest`). Matching a person here to one in the household moved their items stamped with now, so a resume point from three months ago beat yesterday's. The later one wins, deletes too.
- **1.51: a renaming leaves nothing behind that can travel** (`RecordStore.rename`, `ProfileMerge.dropRenameMarks`; `ThereAndBackTest`, on both hubs). With the times kept, 1.50.0's joins still left a delete mark dated now under every old key. Back at the first hub those beat the lists there, and the person was gone on every TV. Now the old keys just go, in one step with the person, so nothing about them reaches the other hub. For what 1.50 already left, here or on that hub: before a join, marks under a person the hub has and this TV hasn't are dropped, unless the person was taken off on this TV, or the mark is this TV's own from before the renaming. When in doubt a mark goes: something taken off comes back, and nothing is lost. A TV going back to an id it had before (`moved_profiles`) brings along what was deleted on this TV meanwhile; what another TV of that home took off stays there. The marks and the person's own go in one step, and an old id is remembered until the join is over, so an app closed at any moment finds its way. The two "Drive off" gates hold a join with a rename against 1.50.0's record with those marks put back: they're the only difference.

## 1.51: Google Drive beside the hub (only in a build with the app ID)
A household without a hub, or a TV away from home, shares lists through files in somebody's own Google Drive, which they can see there. The engine (`cloud/CloudRun`, `CloudIndex`, `CloudMerge`, `CloudFiles`, `TrustedClock`) is joined
to the app here, switched off. **Two rules come before everything else.**
1. **With Drive off, home is as it was.** `RecordStore.onChanged`, `SyncClient.cloud` and `SyncManager.cloud` are null, and nobody teaches the clock, which is then the TV's own exactly. `DriveOffGateTest` holds 733 requests recorded with 1.50.0's own code (a start,
   a change, 300 changes, 3,000, a join with a rename and with a question, `bad_time`, a quiet week) against today's, byte for byte: plain, as the app is put together, and after Drive was on and turned off. `DriveOffManagerGateTest` does the same for `SyncManager`.
   Never record those files again to make them pass.
2. **Nothing at home waits for Google.** The store and the hub sync ask this TV's own memory. Google's calls run on a thread of their own (`CloudSync.Line`); a hub join takes the turn at once and leaves a call under way behind.

- **When** (`CloudPace`): first 5 s after Home is drawn. Then every 15 minutes in use, when somebody is picked or the TV wakes (if the last was over 2 minutes ago), and 30 s after a change. While something plays: only the small file, at most every 10 minutes, or 30 s after a pause. Nothing in the
  background or after 30 idle minutes. After a failure 1, 2, 4, 8, then 10 minutes and up to a fifth more, or as long as Google asks for.
- **States** (`CloudState`, build spec section 8). One failed check says nothing; two in a row say "Can't reach Google right now". Full storage: reading goes on, writing waits an hour. Signed out, deleted, another home and a newer format stop everything until somebody acts. Off waits at most 15 s for Google.
- **Another home.** A TV that joins a hub other than the one it had when Drive was turned on (or its first one) sends and reads nothing until somebody says it's one household, also after it has left that hub again. A hub that moved, or this TV becoming the hub, is the same home.
- **Read from flash** only when needed: at the first check, or before that when the hub has something new. What's written here until then is kept with both clocks as they were.
- **An episode list carries its marks** beside `codes` on a TV with Drive on, about four times as long. `Json.codes` reads the codes and leaves the marks unread, so Home and a show page are no slower (`DriveSizeTest`).
- **A list changed here while a hub's answer was on its way** is joined with that answer before it's sent. **A hub with a new id** is asked for its lists before anything goes to it.
- **A join killed at any line** (`CloudJoinTest`, on both hubs): who was renamed is decided person by person, from what the store holds, and the store is on flash before the join is called done.
  Where this TV and the household have different episodes of one show, the later list shows at first; the other's come back after an hour in which nobody said otherwise, and only once Drive runs again.
- **The oldest believable time is 1 November 2026**, before the app's first version; and 2001, the date the old default teams carry on purpose.
- Whatever stamps an item itself uses `RecordStore.now()`.
- **Turning on and off** take turns (`SyncManager.cloudOn`, `cloudOff`), and refuse the main thread. Off stops a turning on that's still waiting for Google. Whichever way Drive goes off, also when somebody was only asked who is who, the clock is the TV's own again.
- **A TV whose lists are gone from flash** (`CloudLostStoreTest`) while what it remembers about Google isn't: it writes nothing there until it has read its own files back. Without that its next file would have replaced the only copy with an empty one. A person whose lists wait and who
  doesn't come within a day isn't waited for any longer. On a TV without a hub that person's PIN isn't in the copy, so they stay locked until one is made. `Journal.compact` has the new store on flash before the old one goes.
- **Out of memory** over a file counts as a failed try: the loop lives on, and Settings doesn't say all is well.

**A PIN stays as somebody left it** (`Pins`, `PinKeptTest`; also with Drive off). A person's name, color, picture and PIN are one record and the later one wins, so a TV that hadn't heard of a new PIN took it off by changing the color. Setting, changing or taking off a PIN (on a TV, its setup page
or `catseye profiles pin`) now also writes `pinAt`, later than anything known about that person. Every other edit is written as before, and one that changes nothing isn't written at all.
- **Two records with `pinAt`:** the later decision about the PIN stands, whichever record is later. A TV that knows it puts it back in the same sync.
- **A record without it, after one with it,** comes from an app before 1.51. The same PIN: `pinAt` is written back. Only the PIN is different, or there's a new one: somebody did that there, and it's given a time. The PIN is gone and something else changed too: that TV just didn't know, and it's put back.
- **Neither has it:** as in 1.50, the later record wins. **So a PIN made before 1.51 is protected only once it has been set again.** Guessing brought back PINs that had been taken off, for the whole house: the hub hands on only the last record.
- Beside TVs on 1.46 to 1.50: a PIN taken off there **and** a color, name or picture changed before that TV's next sync comes back, so take it off again. One an old TV lost stays lost until a 1.51 TV that knows it is on. An old TV that was off while a PIN was changed or taken off can still bring the old one back
  with an edit. And a PIN taken off with only 1.46 to 1.50 TVs on, with a color changed later, can come back when a 1.51 TV that slept through it all wakes, if the PIN was made on 1.51, or a 1.51 TV that still has a PIN from before 1.51.

### Google Drive's screens (1.51; mockups approved 2026-12-29)
`GoogleDriveSettings` is a part of its own in Settings > Hub and sync, under the hub's and above Streams on this TV. **A build without the app ID, and the preview, show nothing of any of this** (`CloudSetup.on`; `GoogleDriveFlowTest.anOrdinaryBuildShowsNothingAtAll`).
The words are `CloudCopy`, the line for each state `CloudLine`, which screen is up `CloudSetup`, and the screens `ui/CloudUi.kt`.

- **Sizes:** full screens are one centred column of at most 720 dp (the code screen 816) inside the 40/30 dp safe area; titles 28 sp, body 20 sp, nothing under 16 sp; a question over Settings is 620 dp with the safe answer focused.
- **Large text** (`Fit`): a remote can't scroll to words nothing is focused on, so a screen takes the TV's text size as far as all of it fits, a tenth at a time, and never less than normal. The code is sized in dp, so it's never smaller than at normal text. Labels with a name in them wrap (`PillButton(maxLines)`). In Settings the whole part scrolls into view with its buttons, so the line that says how it's going is always there.
- **Remote:** the first button has focus as a screen appears. Back is always the quiet answer and one step: Not now, Keep it, Later, Cancel, the question before. When a button leaves with the state, focus goes to the first one first, or it would fall to Settings' menu and open another section.
- **Off** shows Set up. **On** shows Sync now, Turn off on this TV, Delete the Google copy, and the account. "Up to date" is only said after a good check, "Connected" only after the first save.
- **Turning on:** [a PIN from anybody here who has one] > what it does > the address, the code and a QR (the address only) > who is who > saving > Connected. The sign-in stays in memory until all of that is answered, so leaving at any point before keeps nothing and sends nothing. "Not my account" on Connected, when this TV made the copy just now, takes everything out of that account again.
- **Who is who** (`WhoIsWho`, `CloudPeek`): the names in the copy are read first. The same id, or a name that's there once on each side, is the same person, and the screen before says whose names those are. Anybody else with something of their own is asked about, and each person in the copy is offered once. An empty "Me" is left out, as when joining a hub.
  Whoever is matched takes the name, color and picture in the copy, however new this TV's own are ("Me is Sam" used to rename Sam to Me on every TV); a PIN made here stays.
  Another account than before with nothing in it: "Whose lists go to this account?", nobody picked.
- **A person whose PIN this TV was never told** is locked here. The copy only says there is a PIN, never which, so the TV can't check it: one is made on this TV (typed twice), right after connecting, or later with "Riley's PIN" in Settings or a press on them on "Who's watching?", which needs a sign-in to the same Google account first.
- **While the code is up the screen stays on** (`KeepScreenOnHere`), and only then: on a real TV the screen saver covered it after 5 minutes. With the app left, or the TV asleep, the hold is let go and the waiting goes on; the sign-in finishes when it's back, or says the code ran out.
- **Turning off** sends what waits for at most 15 s, says so, and Don't wait ends that. **Deleting** marks the home file first, so no TV fills the copy again, then deletes the rest. Stopped halfway, Settings says "Couldn't finish deleting" with Try again. The other TVs turn themselves off at their next check and say why.
- **Another household:** `SyncManager.finishJoin` asks before anything is merged (`PairResult.OtherHome`), on the TV, also when the join was started on the setup page. No turns Drive off here first, and sends nothing. Back leaves the join open, and nothing syncs until it's answered.
- **The set-up guide** of a new TV without a hub offers "Get them from Google Drive" on Who's watching.

**What the owner sees in their Drive.** Google's server refuses a TV the hidden app folder ("Invalid device flow scope", 2026-12-29, although its guide lists it), so the copy is ordinary files. The permission is `drive.file`: the app sees only files it made.
```
My Drive
  Cats Eye                              made by the first TV
    home.json                           one per household: on, or stopped
    tv-c07a55e1b2904d38-full.json.gz    two per TV: everything it knows,
    tv-c07a55e1b2904d38-new.json.gz     and what changed since
```
| The owner | What happens |
|---|---|
| Renames a file or the folder | Nothing. A file is known by the app's own mark (`appProperties.catseye`), never by its name |
| Moves a file, or deletes the folder after moving them out | Nothing. Files are listed by the mark, never by folder. A new file goes beside the owner's own if there's no folder |
| Puts everything, or just `home.json`, in the bin | The same as deleting it: every TV stops at its next check, keeps its lists, and says "The Google copy was deleted or started over." None fills it again by itself |
| Takes it out of the bin | Nothing, until somebody presses Connect again on each TV |
| Empties the bin | It's gone for good; the TVs still have their lists |
| Puts one TV's files in the bin | That TV notices at its next check and writes them again |
| Opens a file and changes it | A damaged TV file is passed over, never taken for an empty list. With a damaged `home.json` nothing is sent, and Settings says it can't reach Google |
| Shares a file | Whoever they share it with can read it, which the first screen says. A file somebody else shares with them is never read |
| Has a file without the mark (from the 1.50 test) | Not ours: never read, never a second home |
| Presses Delete the Google copy | `home.json` stays with one word in it, "stopped", for the other TVs. The folder stays too: the app can't see whether the owner has put anything else in it |

`GoogleDrive`, `OwnersDriveTest`, `CloudOwnersHandsTest`. A download or an update by id looks at the bin itself: Drive serves a binned file as if nothing had happened.

**Also in the engine**
- **A hub joined, left or changed while Drive was off** (`CloudSync.movedWhileOff`, `otherHub`; `CloudTurnOnTest`). The join's new ids go into who is who then too, and turning on again asks "This TV joined a different home" first, then who is who. Without both, a TV took its own renaming for somebody deleting everything, on every TV. The renaming is written down before the store changes (`SyncClient.onRename`), so an app closed in the middle of it still knows; and as long as who is who is open, the store isn't compared with what Drive remembers.
- **Turning on is all or nothing** (`CloudSync.turnOn`): who is who is taken over only once the copy is there. On anything but ON, this TV's own account, book, sign-in and email are as they were; so is it after Cancel, and a home file made just then is taken away again. The picks and the account are saved together with `connected`.
- **Two TVs set up in the same seconds:** the one whose home file came second is asked who is who, like any later TV. If the other one's people aren't in Drive yet, it looks again for up to a minute (`CloudPeek.lookWell`).
- **One of this TV's files in the bin** is noticed at the next check (asked by id, as a listing can be a step behind), and the full file is written again at once.
- **Deleting is remembered before the first file is touched.** With Google's storage full, this TV's own files go first, to make room for the note.
- **Over the 1.50 test build:** a sign-in kept while Drive is off is forgotten at the start, unused. The test's `catseye-proof.json.gz` has no mark, so it isn't seen; the owner can delete it.
- **Off for more than 30 days** (`CloudBook.offAt`, `CloudRun.lookForLoss`, `CloudLongOffTest`): the store has dropped its delete marks by then, so what's missing counts as deleted, dated just after Drive went off: anything changed elsewhere since wins. Only a store with less than a tenth of what's remembered counts as lost.
- **Out of memory** while turning on, looking or deleting is said in words, and Drive stays as it was.

### Three faults seen on a TV on 2026-12-29
- **A team's programme** (`TeamMatch.theirs`, `TeamTitlesTest`): "Team Nuggets" is a French children's show. **Losing a real game is worse than an odd extra,** so on an ordinary channel the nickname is enough however it's written ("Broncos/Chiefs", "Boston Red Sox", "Nuggets"), unless the guide files it as a drama, a film or the like, or an unknown word stands right before it ("Team Nuggets"; not looked at in a sports section). A place alone ("Good Day Wisconsin") needs a game or a sport in the title. On a children's channel only a game counts: by the title, the guide's category or the scoreboard.
- **After a night** (`AppState.sportsBack`, `SportsRows.still`): the sports rows are worked out every minute while the app is on screen, and nothing looked as it came back, so last night's stayed up until the tick. What has ended now goes at once and the look starts right away. A card says ON NOW, not LIVE, until the scoreboard has answered (20 s at most).
- **Side by side** (`GameZap.second`, `row`): the "Final" seen there was a cup final: "Premier Sports Cup: Final: Hibernian v Rangers" lost its first part and was split at the next colon. The two sides are the name now, and the channel has its own line. A game that's over in its own picture isn't offered, nor the one that's on by another of its channels. An old cup match shown again is still offered: ESPN doesn't list every early round, so its silence says nothing.
