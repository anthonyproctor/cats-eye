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
| Up | Next channel (Channel Up too) | Show the bar |
| Down | Previous channel (Channel Down too) | Audio & subtitles |
| Left | Open the guide on this channel | Skip back 10 s. Held, the step grows to 30 s, then 60 s. The thumb moves first, and the seek happens when you let go. |
| Right | Last channel: flips back to the channel watched before (a Last or Previous key does the same) | Skip ahead, same steps as Left |
| Info | Show the info overlay | (none) |
| 0 to 9 | Type a channel number. It shows top right and tunes after a short pause (sooner at 4 digits). A missing number shows "No channel 123". | (none) |
| OK | Show or hide the overlay, or try again after an error | Play or pause, or try again after an error |
| Hold OK | Options: Start over (archive channels), Last channel, Channel number (on-screen pad, since the Shield remote has no digits), Multiview, Favorite, Audio, Subtitles | Audio & subtitles |
| Menu / Captions | Options | Audio & subtitles |
| Back | Back to the list or guide | Back to the details page (position saved) |

- Menus and the track picker open on the OK key-up, never under the finger, and they hold focus until Back.
- **Next episode:** a card appears 25 s before the end, focused on "Play now" with a 10 s countdown. Cancel lets the episode finish and stop.
- **Tracks:** English audio and subtitles off by default. The last pick is remembered by language, not by track number, and applied to the next title.
- **Back on Home:** Back on Home's tab bar asks "Leave Cats Eye?". Stay is focused.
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
- **Names:** "Project Cats Eye" is the launcher label, and "Cats Eye" is used inside the app. In the top bar, the logo and "Cats Eye" take the place of the Home tab, so no row was added and no style changed.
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
