# Where to watch (1.11)

Cats Eye says which of the streaming apps on this TV have a title, and opens the app there.

## What the owner asked for (exactly)
- Services come from the apps installed on the TV. There is no list to keep.
- TMDB watch providers, in the region chosen in Settings, say where a title streams. The TMDB key is the one set in
  Settings or by the hub; nothing is hardcoded.
- Search shows three sections: **In Cats Eye** (the usual rows), **On your apps**, and a dimmed **Elsewhere** whose
  cards offer **Get the app**.
- Movie and show pages get an **Also on ...** line.
- Not in My List or any watchlist, and no trending row.
- TMDB and JustWatch are credited in Settings > About only (owner's choice for a household app, 2026-11-29; spec.md).

## How it works
- **Installed apps.** `StreamingApps.ALL` (the launch table in `WhereToWatch.kt`) lists every package each app
  ships under. Each one, plus the two app stores, is a `<package>` in the manifest's `<queries>` so Android 11+ lets
  Cats Eye see it: packages only, never the all-packages permission, no new intent queries (tests check). An app
  counts as on this TV only when its launch activity resolves to that same package. The list is worked out fresh
  each time, held in memory, and never logged, reported, synced or sent to TMDB.
- **Open other apps (per profile).** Settings > Where to watch. Default on, but off for a profile with a PIN (the
  kids lock), because opening another app steps outside Cats Eye's PIN and adult hiding. Off: no "On your apps", no
  "Elsewhere", no Also on line, no TMDB search calls, and the launcher refuses. Stored on this TV only.
- **Lookups.** Search waits 700 ms after the last key (a new key cancels the wait and the lookup), then makes one
  `/search/multi` call (movies and shows only, `include_adult=false`, at most 8 titles) and one
  `/{movie|tv}/{id}/watch/providers` call per title, one call at a time, all inside a 10 s deadline. A title page
  makes one providers call (8 s deadline). Only `flatrate`, `free` and `ads` offers count; rent and buy don't. If
  TMDB can't be checked, search says "Couldn't check where to watch."
- **Bounds.** 5 s connect and 6 s read timeouts, no redirects, a 256 KB (search) or 512 KB (providers) body cap read
  through a counting loop, one call in flight, at most 60 calls a minute. `MiniJson` refuses nesting past 64.
  Provider answers are cached per title and region: in memory (200 entries, 256 KB, a day) and on disk in
  `cache/watch` (500 files, 1 MB, a day, least recently used first). Search answers stay in memory only (30
  queries, 128 KB, 30 minutes), so what someone typed is never written to disk.
- **Parsing.** Odd or hostile fields are skipped, never thrown: TMDB ids must match `[1-9][0-9]{0,9}` before they go
  into a URL, a cache file name or a log line (the artwork lookups now check provider-sent ids the same way); at
  most 50 offers per kind and 60 in all; names lose control characters and are cut to 60 characters; poster paths
  must be a plain `.jpg` or `.png` file name on `image.tmdb.org`. Provider logos and TMDB's `link` field aren't used.
- **Privacy.** The typed search goes to TMDB (same host and key as artwork). Logs carry the API path only.
- **Region.** The owner asked for a region setting, so Settings > Where to watch cycles a fixed list of countries
  (the threat check suggested the device locale only; the default is still the TV's country if it's on the list,
  else US). Only that country's block of TMDB's answer is read.

## Opening an app
Every launch follows the viewer pressing OK on a card or button. Nothing launches from the search intent, voice, a
timer or `onNewIntent` (a test checks the callers). Each launch uses the table only, an explicit package,
`FLAG_ACTIVITY_NEW_TASK` and nothing else (no grants, no results, no `parseUri`), and each step is resolve-checked:
if the activity that would answer isn't in that same package, the step is skipped.
1. **The app's search with the title**: a `VIEW` of the search link below, pinned to the installed package.
2. **The app's home**: its Leanback launch intent, else its normal launch intent.

There is no title-page step: TMDB gives no per-app title ids, so there is nothing trustworthy to put in one.
A launch that throws (`ActivityNotFoundException`, `SecurityException`) falls to the next step, then shows
"Couldn't open <app>".

"Get the app" opens the Amazon Appstore on Fire TV (`amzn://apps/android?p=`, pinned to `com.amazon.venezia`) and
Google Play elsewhere (`market://details?id=`, pinned to `com.android.vending`), shown only when that store
resolves.

## Deep-link table
No link has been tried on a real Shield or Fire TV yet. Rows marked **package confirmed on Shield; link format
unverified** have their package seen installed on the owner's Shield (read-only `pm list packages`, 2026-11-29;
packages in bold); every other row is **unverified**. Flip `verified` in
`StreamingApps.ALL` (and here) only after the link has opened the right screen on both devices.

| App | Packages (TV first) | Get the app: Play / Fire | Search link | Status |
|---|---|---|---|---|
| Netflix | **com.netflix.ninja**, com.netflix.mediaclient | com.netflix.ninja / com.netflix.ninja | `https://www.netflix.com/search?q={q}` | package confirmed on Shield; link format unverified |
| Prime Video | **com.amazon.amazonvideo.livingroom**, **com.amazon.amazonvideo.livingroom.nvidia**, com.amazon.avod.thirdpartyclient, com.amazon.avod | com.amazon.amazonvideo.livingroom / built in | `https://www.amazon.com/gp/video/search?phrase={q}` | package confirmed on Shield; link format unverified |
| Disney+ | com.disney.disneyplus | same / same | `https://www.disneyplus.com/search?q={q}` | unverified |
| HBO Max | com.wbd.stream, com.hbo.hbonow | com.wbd.stream / com.wbd.stream | `https://play.hbomax.com/search?q={q}` | unverified |
| Hulu | **com.hulu.livingroomplus**, com.hulu.plus | com.hulu.livingroomplus / same | `https://www.hulu.com/search?q={q}` | package confirmed on Shield; link format unverified |
| Peacock | **com.peacocktv.peacockandroid** | same / same | `https://www.peacocktv.com/search?q={q}` | package confirmed on Shield; link format unverified |
| Paramount+ | com.cbs.ott, com.cbs.app | com.cbs.ott / com.cbs.ott | `https://www.paramountplus.com/search/?q={q}` | unverified |
| Apple TV | com.apple.atve.androidtv.appletv, com.apple.atve.amazon.appletv, com.apple.atve.android.appletv | com.apple.atve.androidtv.appletv / com.apple.atve.amazon.appletv | `https://tv.apple.com/search?term={q}` | unverified |
| YouTube TV | com.google.android.youtube.tvunplugged | same / none | none (home) | unverified |
| YouTube | **com.google.android.youtube.tv**, com.amazon.firetv.youtube, com.google.android.youtube | com.google.android.youtube.tv / com.amazon.firetv.youtube | `https://www.youtube.com/results?search_query={q}` | package confirmed on Shield; link format unverified |
| Crunchyroll | com.crunchyroll.crunchyroid | same / same | `https://www.crunchyroll.com/search?q={q}` | unverified |
| Tubi | com.tubitv | same / same | `https://tubitv.com/search/{q}` | unverified |
| Pluto TV | tv.pluto.android | same / same | none (home) | unverified |
| Starz | com.bydeluxe.d3.android.program.starz | same / same | none (home) | unverified |
| Plex | com.plexapp.android | same / same | none (home) | unverified |
| Sling TV | com.sling | same / same | none (home) | unverified |

TMDB provider names map to apps by name (`StreamingApps.forProvider`): "X Amazon Channel" plays in Prime Video,
"X Apple TV Channel" in Apple TV, Roku Premium Channels in no app we know, and the longest name wins ("YouTube TV"
before "YouTube"). Providers with no app still show by name, dimmed, with no action.

## Credit
- JustWatch: "Streaming data from JustWatch via TMDB." in Settings > About only (owner, 2026-11-29: a household app;
  before that it sat beside the search sections, under the Also on line, in the chooser and in Settings).
- TMDB: the logo plus "This product uses the TMDB API but is not endorsed or certified
  by TMDB." in Settings > About (unchanged).

## Threat check MUSTs (docs/design/threat-1.11.md)
Each has a test in `WhereToWatchThreatTest` (`m1` to `m11`).

## To check on a real device later
- Each package name, and whether each search link opens the app's search (or falls to home cleanly).
- That the Fire TV Prime Video app is found by one of the listed packages (on the Shield it is `com.amazon.amazonvideo.livingroom.nvidia` and `com.amazon.amazonvideo.livingroom`).
- That "Get the app" opens the right store page on each device.
