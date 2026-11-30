# Re-check: Cats Eye 1.16.2 (branch `fix-b1`, versionCode 17)

Independent re-checker, 2026-11-29. I didn't build any of it. Range: `batch1..fix-b1` (19 fix commits on top of
376194f, the batch1 merge). Prior reports: `check-1.14-1.15.md` (int2) and `final-1.16.1.md` (batch1).
Product code is untouched; one test-tool commit (below). Nothing pushed or published.
Emulator only: my own AVD `tv_recheck1162` on `emulator-5582`, debug build, servers `demo-public` and `demo` (with a
made-up fixture I wrote: duplicate feeds, an adult VOD and series category, a Horror section, a fixture Top 10 week
and IMDb ratings). The Shield and real logins and keys were never touched. The Pi was used only in a temp folder.

## Verdict: SHIP-WITH-NOTES

Every HIGH and MEDIUM from both reports is fixed. The ones the builder called weakly tested I proved on the
emulator: Home during Test feeds now goes silent at once and stays silent with the launcher in front (two runs,
35 s or more); the Top 10 row leaves out an adult film, an adult series and a film in a section the profile hid,
each of which matches a fixture Top 10 entry; Back closes the expanded card and it stays closed; the hide dialog
takes focus; Settings > Hidden keeps focus; Recently added leaves out a new adult section by name.
StreamGate holds up under review: no deadlock, release on every exit path of the live player, and the races Codex
raised open at most one short-lived connection on the same login (LOW, below).

No HIGH, no second-provider-connection path, no privacy leak and no crash came from this batch. What to know:

1. **N1 (MEDIUM, new in this fix):** "Keep" on the hide dialog (Rows list and the guide's Categories) sends focus
   behind the still-open panel. Nothing visible has focus; Hold OK then opens a tile's menu over the panel. Back
   recovers. Cosmetic-plus, not a blocker.
2. **N2 (pre-existing since 1.13, not from this batch):** the movie player and the Guide-as-Home mini preview keep
   playing after Home (audio still on 39 s and 17 s later, launcher in front), holding their stream and lease. 1.16.2
   fixed this only for the live player. Installing 1.16.2 doesn't make it worse than what's on the TV now, so it
   doesn't hold this release, but it's the same failure as int2's H1 and should be the next fix.
3. The hub soak on the Pi fails one check, identically on `main`'s hub (control run): one `/v1/hello` got 503
   during the request flood. Everything else on the Pi passed. Not from this batch.
4. **Before tagging:** `scripts/release.sh` fails at step 2 as the branch stands, because `hub/install.sh` still
   names v1.16.1 (`test_release.InstallShTest`). Only the two REF lines need to change (the hub file is unchanged,
   so the checksums already match). With that one edit in the working tree the whole gate passes (below); I put
   the file back afterwards. The builder should commit it.

## Prior findings

Paths under `app/src/main/java/me/proctor/shieldplayer/`, lines at `fix-b1` (a2e1b01).

### check-1.14-1.15 (int2)

| # | Finding | Status | Where | Proof |
|---|---|---|---|---|
| H1 | Home during Test feeds keeps streaming | **FIXED** | `StreamGate.kt:103-122` (LiveTuneGuard), `ui/PlayerScreen.kt:309` (no tune off screen), `:410-414` (ON_STOP: guard, cancel, stop, slot then lease released), `:461` (retune only after Back or a finished test) | Emulator, two runs (test started from the player, and from the tile's Feeds picker, Home pressed during feed 2): Cats Eye's AudioTrack gone at once, launcher (`com.google.android.tvlauncher`) the resumed activity, no player in `dumpsys audio` at 1, 5, 9, 14, 22, 37 s and 7 to 35 s; no codec or audio logcat lines from the app after Home. Reopening plays again; Back during a test returns to the best feed ("HD · 4 feeds"). `dumpsys media_session`: Cats Eye has no MediaSession, so audio is the record. Screens 21-24. |
| M1 | Reconnect opens the recorder beside a test feed | **FIXED** | `ui/PlayerScreen.kt:286` and `:291` (bail before and after the backoff when a test started or the app left), plus the recorder now opens through the same slot as the player (`:187`), so even a missed case waits 2.5 s for the player's connection and is refused | Code and `StreamGateTest` (a second user is refused while the first is open). The trigger needs timeshift on plus a mid-test drop; not reproducible on the emulator. |
| M2 | `#N` / `(N)` event channels merge | **FIXED** | `BestFeed.kt:23` (only BACKUP, BKP, ALT number an alternate), `:48` (a bracket of only numbers stays in the name), `:64` | `BestFeedTest` cases; fixture `NHL 01`/`NHL 02` stayed apart, `Summit Sports FHD/HD/4K/RAW` grouped as "Feeds (4)" (screen 20). |
| M3 | Hide this channel on a group does nothing | **FIXED** | `AppState.kt:841-849` (`rawFeedGroup`, every member hidden) | Code and `HidingTest`. |
| M4 | Favorites on a non-first feed vanish | **FIXED** | `AppState.kt:1343` (`favoriteEntries`), `migrateGroupFavorites` | Code and `BestFeedTest`. See N7 for a side effect. |
| M5 | Hide dialog never takes focus (Rows list, guide Categories) | **PARTIAL** | `ui/HidingUi.kt:56-57`, `ui/Browse.kt:907`, `ui/GuideScreen.kt:523` | Emulator: Hold OK on Horror (Rows) and News (guide Categories) puts focus on "Hide this section"; OK hides it (screens 09, 13, 28). But "Keep" loses focus: N1. |
| M6 | Settings > Hidden loses focus after Hide/Show selected | **FIXED** | `ui/HidingUi.kt:101`, `:103` | Emulator: after Hide selected and after Show selected, focus is on Done (screens 16, 17). |
| M7 | Recently added shows adult names | **FIXED** | `WhatsNew.kt:93-96`, `AppState.kt` `recentlyAdded` | Emulator: fixture v2 added `XXX NEW ARRIVALS` (channel `Scarlet Late Show`) and `WINTER GAMES`; Recently added (1) lists only Winter Games; neither adult name anywhere in the dump (screen 18). Adult sections also absent from Settings > Hidden and the guide's Categories. |
| M8 | Last watch of a channel not saved | **FIXED** | `ui/PlayerScreen.kt:165-175` (`state.feeds.save` on an app-level thread; pause saves) | Code and `WatchSaverTest`. |
| M9 | Stale frame-rate `applied` after finish | **FIXED** | `FrameRateMatch.kt:154-160`, `:185-199` | Code and `FrameRateMatchTest`. A real mode switch is untestable on the emulator (one 60 Hz mode). |
| L1, L2, L4, L5, L9, L10 | | Fixed per commits | | Unit tests (`HidingTest`, `SportsNowTest`, `FocusRulesTest`, `test_catseye_cli`); L5 proved by the new CLI test on the Pi and Mac. |
| L3 | Tile Hide skips confirmation | Fixed in code | `ui/Browse.kt:422-425`, `:458` | Not exercised on the emulator. |
| L6 | Guide chip a11y, rail "◎" | **PARTIAL** | `ui/GuideScreen.kt:611` | `a11y_check` still fails the chip: focusable `[80,344][349,432]`, label `[80,352][349,432]` (8 px off, the tool allows 6). The "◎" now speaks "Sports". |
| L7 | Cinema rail Rows item a11y | OPEN (not claimed) | | `a11y_check` still fails `[20,934][164,1030]` on every Cinema screen. |

### final-1.16.1 (batch1)

| # | Finding | Status | Where | Proof |
|---|---|---|---|---|
| H1 | Top 10 skips adult and hidden filters | **FIXED** | `AppState.kt:762-769`, `Vod.kt:205-213` (`Catalog.visibleVod`), `ui/ServiceChips.kt:90-96`, `:108-110`, `ui/PlayerCast.kt:145` | Emulator, fixture week: film #1 `Guarding Stars` (in `FOR ADULTS`), TV #1 `After Hours Club` (in `FOR ADULTS SERIES`) never showed; the row read #2 Station Twelve Nights, #2 Obsidian Hour, #3, #3, #4, #5 (screen 02). After hiding the Horror section from the Rows list, Obsidian Hour left the row (5 entries, screen 14). Chips and coverage use the same lists; they need TMDB or Wikipedia lists I couldn't load, so those two are code-checked only. |
| M1 | Back on the expanded card re-opens it | **FIXED** | `ui/ExpandedCard.kt:185` (`gate.dismiss()`) | Emulator: Back on the card, still closed 5 s and 11 s later; moving focus lets the next card expand (screens 03, 04). See N3 for Back from the card's buttons. |
| M2 | Netflix and IMDb send the device User-Agent | **FIXED** | `ServiceSync.kt:314`, `Imdb.kt:180`, `WhereToWatch.kt:405-409` (`CatsEye/1.16.2`) | Code and `UserAgentTest`. Not captured on the wire (TLS). See N6. |
| M3 | Queued round re-downloads / skips backoff | **FIXED** | `Services.kt:253` (`roundDue`), checked at the top of every round: `ServiceSync.kt:71`, `:150`, `:244`, `Imdb.kt:153` | Code and tests. Kotlin `continue` in `do/while` goes to `finish()`, so a not-due round ends cleanly. |
| M4 | Wikipedia lists cut to 500 | **FIXED** | `Services.kt:189`, `ServiceSync.kt:54` | Code and test. |
| M5 | Provider TMDB id hides Wikipedia lists | **FIXED** | `Services.kt:206-216` | Code and test. |
| M6 | Top 10 films match on title alone | **FIXED** | `NetflixTop10.kt:75-80` (within 3 years of the chart week) | Code and `NetflixTop10Test`. |
| M7 | Card buttons overflow, "Episodes" clipped | **FIXED** | `ui/ExpandedCard.kt:196`, `:211`, `:264-270` | Emulator: show card reads Play, +, Episodes, all inside (screen 45); "+" speaks "Add to My List". |

## New findings

**N1 (MEDIUM, from the M5 fix). "Keep" on the hide dialog sends focus behind the open panel.**
`ui/Browse.kt:943` and `ui/GuideScreen.kt:535`. Proved three times on the emulator: Rows list, Hold OK on Horror,
Keep: no node has visible focus (it sits on the Home tab or a tile under the panel, screens 10, 11); a Hold OK then
opened that tile's options menu on top of the Rows list (screen 12). Guide Categories, Keep: focus lands on the
"All channels" chip behind the Jump-to panel (screen 29). Back recovers. Likely cause: the `requestFocus` runs in the
same callback that clears `hideAsk`, while `trapFocus(enabled = hideAsk == null)` is still off and the dialog still
holds focus. Fix: request the row's focus in a `LaunchedEffect` keyed on `hideAsk` becoming null.

**N2 (pre-existing since 1.13, HIGH impact, not a regression). The movie player and the Guide-as-Home preview keep
playing after Home.** `ui/VodPlayerScreen.kt` has no lifecycle handling at all (same on `main` and `batch1`);
`ui/GuideScreen.kt:586-597` `MiniPreview` doesn't either. Proved: a movie played on with the launcher in front, its
AudioTrack `started` at 2, 15 and 41 s, and it resumed at 1:11 when reopened (screens 25, 26); the Guide-as-Home
preview's track was `started` 2 and 17 s after Home (screen 42). Each holds its stream and lease, so on a
one-connection login it blocks other TVs, the same harm as int2's H1. StreamGate's comment says a released slot
stops everything "once the app left the screen", but only the live player releases on ON_STOP. Fix: the live
player's pattern (guard, stop, release slot then lease on ON_STOP; retake on ON_START) in both. Codex raised it too.

**N3 (LOW). Back from the expanded card's buttons takes two presses.** `ui/ExpandedCard.kt:132-135`, `:185`.
With focus on Play, the first Back does nothing visible; the second goes to the card (spec says one). Seen twice
(screens 07, 08). `focusCard()` reports success from `runCatching` even when the request doesn't move focus, and
clears `inButtons`. That branch predates this batch. Codex #6 flagged the area.

**N4 (LOW). StreamGate races and same-user overlap (Codex #1, #2, #5 rated HIGH; I rate LOW).**
`StreamGate.kt:38` lets one user (one factory) hold several connections at once: HLS playlist plus segment loads,
or a zap's new load opening before the old one closes. `:73-85`: a release between the `held` check and
`inner.open()` can still open one connection; the next `read()` throws and closes it. The recorder's `stop()`
closing from another thread (`Timeshift.kt:226-230`) can free the slot just before its `open` runs, then
`running == false` closes it at once. Each is at most one short-lived connection on the same login, not a second
stream, and needs a narrow scheduling window. In `ui/MultiviewScreen.kt:200-210` the lease's `onDispose` runs before
the slot's (reverse declaration order), so the lease goes back a moment before the slot is released.
Sound: one lock per slot, no nested locks; `wait` releases the monitor; ExoPlayer's loader interrupt turns a waiting
`enter` into `Refused`; `close()` and `leave()` are idempotent; the live player releases slot then lease on ON_STOP,
on lease loss and on dispose; a re-taken lease always gets a fresh slot and releases the old one.

**N5 (LOW, pre-existing).** `MiniPreview` doesn't listen to `leaseLost` (Codex #4), so a lost lease keeps the
preview's slot held until the effect ends.

**N6 (LOW, pre-existing).** Two public fetches still send Android's default UA with the device model:
`guide/Fetch.kt:73` (the guide download) and `PlayerTools.kt:168` (the update APK download). Outside M2's named
fetchers.

**N7 (LOW).** `AppState.migrateGroupFavorites` rewrites favorites from a feed to its group's first feed and saves
it (synced). With grouping later turned off, or on a 1.13 TV sharing the profile, the favorite now sits on a
different feed than the one picked.

**NIT.** The show card's summary is cut off at the card's bottom edge (screen 45).

Codex (read-only, `codex exec --sandbox read-only` on `git archive fix-b1` plus the diff) raised 6 items: #1, #2, #5
are N4 (LOW); #3 is N2 (confirmed on the emulator, pre-existing); #4 is N5; #6 is N3. It found nothing wrong in the
filters, focus, UA, queued-round, Wikipedia or hub changes, and neither did I apart from N1 and N7. It missed N1.

## Checks

| Check | Result |
|---|---|
| Unit tests `./gradlew cleanTestDebugUnitTest testDebugUnitTest` | **PASS**: 473 tests, 0 failures, 0 errors, 0 skipped (74 suites) |
| Hub tests on the **Pi** (Raspbian armv7, system python3 3.11.2, cryptography 38.0.4) | **PASS**: 80 tests, 169.7 s |
| Hub tests on the Mac (venv, cryptography 50.0.2) | **PASS**: 80 tests, 55.4 s |
| `hub/soak.py --minutes 10` on the **Pi** (port 8899, temp db and key in the temp folder) | **FAIL on one check, same as `main`**: rss 25.0 to 25.0 MB, 2 threads, p50 sync 21.2 ms, p99 41.3 ms, DB+WAL −366 KB, 0 call failures in the steady phase, alive after abuse, abuse peak 25.5 MB. One `/v1/hello` got 503 during the request flood. Three runs of fix-b1's hub and one of `main`'s hub all hit that 503 (the bare soak crashes on it; a wrapper recorded it instead so the summary prints). Not from this batch. |
| `hub/soak.py --minutes 10` on the Mac | FAIL only on p99 sync 9,702 ms (the loopback first-connect stall); p50 1.9 ms, rss −0.05 MB, 3 threads, 0 5xx, 0 failures, worst hello under abuse 12.9 ms. The Pi shows p99 41 ms, so this is the host. |
| `scripts/release.sh` | As committed: **FAIL at step 2** (`test_the_committed_install_sh_matches_this_release`: install.sh names v1.16.1). With release.sh's own step-6 rewrite applied to install.sh in the working tree (REF to v1.16.2 only), **PASS, exit 0**: signer = release key `7acaedb6…0e53`, privacy guard clean on repo and APK, scan gate PASS with 0 HIGH or CRITICAL; the one HIGH is the accepted MobSF cleartext item. install.sh restored afterwards (md5 identical to my backup). |
| Scan (`build/release/scan-report.md`) | semgrep 0/0/4 MED/1 LOW; bandit 0/0/11/39; osv-scanner 0; pip-audit skipped (apt dependency); detekt 5,645 quality; MobSF 0 CRIT, 1 HIGH (accepted), 11 MED, score 58/100 |
| `tools/soak_tv.py --minutes 20` | **PASS** (run 2). See below. |
| `tools/a11y_check.py` | 6 of 10 screens pass; failures are the known L7 and L6 items |
| Codex second opinion | 6 items, all checked above |

### TV soak (emulator-5582, demo-public, local login, Cinema layout)

| Metric | Run 2 (valid) |
|---|---|
| Result | PASS |
| Phases | VOD 10 min, zap 6 min, screen saver 4 min |
| Playback checks | vod_start, vod_end, zap_start, zap_end: all `front = me.proctor.shieldplayer`, `playing = true`, no Reconnecting |
| Zapping | 10 reads, 6 distinct (`2 of 6` … `6 of 6`, `1 of 6`) |
| Crash / restart in a phase | none |
| Java heap growth in VOD | +4.6 MB (range 9.5 to 32.4 MB) |
| Threads first/last | 42 / 23, not climbing |
| PSS max / image cache | 127.7 MB / 0.0 MB |
| Planted strings in logcat | 0 of 2 (the typed password) |
| Jank | 13 frames, 92% (emulator, reported only) |
| Screens | `previews/fixb1/soak/` (git-ignored) |

Run 1 failed only `vod_end: in front but not playing`: Featured was the next episode of a show resumed at S4:E3,
and the 3-minute demo episodes ran out of the series before 10 minutes, so the player returned to Home. Not an app
fault (every other check passed: heap −3.9 MB, threads 41 to 21, 9 zap reads, 0 planted). For run 2 I played S1:E1
of The Alder Street Files for 75 s first, so Featured had a long queue.

### a11y (`tools/a11y_check.py --serial emulator-5582`)

| Screen | Result |
|---|---|
| Search, Settings, Settings > Hidden, Settings > Recently added, Player, Player options | PASS |
| Home, Live, Sports (Cinema) | FAIL only on the rail's Rows item `[20,934][164,1030]` (L7) |
| Guide | FAIL on the filter chip `[80,344][349,432]` (L6, partial) |

## Emulator QA (`previews/fixb1/`, git-ignored)

| Area | Result | Screens |
|---|---|---|
| Home in each layout: Glass, Cinema, Hub, Classic, Guide-as-Home | PASS. Back: Cinema to the rail then "Leave Cats Eye?" with Stay focused; Hub and Classic straight to the prompt; Guide-as-Home's Menu has "Guide: All channels" | 02, 34-41, 43 |
| Sports | Renders with chips (demo-public: games on; my fixture: "No sports on right now") | 32, a11y |
| Hiding: Rows list, guide Categories, Settings > Hidden | Works; focus FAIL on Keep (N1) | 09-17, 28, 29 |
| Guide filter: All, Sports only, Favorites (empty state, Show all) | PASS | 30, 31 |
| Best feed: Feeds picker (player and tile), Test feeds, Back, Home | PASS (H1) | 20-24, 47 |
| Expanded card: Back, buttons, Episodes fit | PASS, N3 | 03-08, 45 |
| Top 10 row with adult and hidden titles in the fixture week | PASS (H1) | 02, 14 |
| IMDb badges (fixture ratings) | PASS: "IMDb 7.8" on Lumen Drift, "IMDb 8.1" on a show | 44, 45 |
| Game picker focus | PASS: "Which game?" takes focus on the first game; Back closes the panel | 46 |
| Guide-as-Home | PASS, but the preview plays on after Home (N2) | 41, 42 |
| VOD after Home | FAIL, pre-existing (N2) | 25, 26 |

## Method notes

- This Mac's first TCP connect per new process to 127.0.0.1 stalls 5 to 20 s (every `adb` call took 20 to 30 s).
  For QA and the tools I ran a small persistent helper that speaks the adb server protocol from one long-lived
  process and an `adb` shim that forwards `shell`, `exec-out`, `logcat` and `devices` to it, refusing any serial but
  `emulator-5582` (scratchpad only, not committed). The tools ran unchanged; `soak_tv.py` found the shim through a
  temporary HOME because its adb path is fixed. No adb server or other emulator was killed.
- Pi: everything ran in `~/catseye-check-20261129164748` (hub/ copied with scp, a control copy of `main`'s hub,
  `TMPDIR` inside it, test hubs on 127.0.0.1:8899). Nothing under /opt, /var/lib or /etc, no service, sudo or
  systemctl. Test hubs stopped and the folder deleted at the end.
- Fixtures were all made up: `files/demo/real-fixture.json` (server `demo`), `files/services/top10.txt`,
  `files/imdb/known.tsv` and `ratings.tsv`. The emulator AVD `tv_recheck1162` is shut down.

## Test-tool changes (committed separately, no product code)

- `2f091f4` soak_tv: the two int2 checker fixes that never reached this branch (create the `--shots` folder; read
  "N of M" when a profile name follows it). `tools/test_soak_tv test_a11y_check`: 19 pass.
