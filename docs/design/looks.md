# Looks (1.17)

Cats Eye has three Looks: **Cinematic** (the default for new installs), **Clean pills** and **Library rail**. They
are three ways to dress the same app, chosen per profile in Settings > Appearance with an accent color. The mockups
they came from are the 1.17 Design canvas (Main/CinematicShow, PillsHome/PillsShow, RailHome/RailShow).

## The split

A Look is a thin shell. It owns exactly three things, behind the `LookShell` interface
(`ui/looks/LookShell.kt`):

| Piece | Cinematic (`Cinematic.kt`) | Clean pills (`Pills.kt`) | Library rail (`Rail.kt`) |
|---|---|---|---|
| Nav | text tabs on top, accent underline | pill capsule, date, time, search, avatar | left rail, icons and labels (icons only on the show page) |
| Home hero | full-bleed backdrop, scrims, logo or title, meta with IMDb, white Resume pill, Episodes, My List, dots | the focused title's blurred tinted wash, its details on the right | inset rounded hero card |
| Show page | backdrop frame, season chips, 16:9 still cards, Also on | poster left, pill buttons, episode side panel, cast row | collapsed rail, hero card, season chips, 3-column episode grid |

Plus a palette (`LookThemes.kt`: colors, radii and one focus treatment), and which Home rows it draws as wide 16:9
cards (`wideRows`: Continue Watching and New Episodes in Cinematic and Library rail).

Everything else is **shared** and never asks which Look is on:

- Rows, posters, channel cards, the wide card (`LandscapeCard`), the 1.16 expanded card, Top 10, service chips,
  Sports, search, settings and both players.
- The data behind the hero (`heroItems`, `HeroState`, `rememberTileArt`) and behind a show page (`ShowPageModel`
  and `rememberShowPage` in `DetailScreens.kt`: loading, TMDB details and stills, new-episode marks, watched state,
  the primary action, playing).
- The building blocks a Look arranges (`LookParts.kt`, `LookShell.kt`): `PrimaryPill`, `GhostPill`, `IconCircle`,
  `HeroText`, `HeroButtons`, `LookTitle`, `MetaRow`, `SeasonChips`, `EpisodeStillCard`, `EpisodeRowItem`,
  `ShowActions`, `WatchedMenu`, `StillBackdrop`, `TintedWash`, and the icon set (`LookIcons.kt`).

The classic layouts (Glass, Cinema, Hub, Classic) were cut in 1.17; Guide as Home is a Home choice in every Look.

**Size (1.19).** Settings > Appearance > Size, Compact (default) or Comfortable (1.18's sizes), per profile and
stored with the Look. Every measurement it changes lives in `UiSizes` (`ui/UiSizes.kt`, read through `LocalUiSize`):
card base, pill and chip padding, the round button, row title and gaps, Cinematic's top bar, and each Look's hero
height. Shared components read it; a Look file only picks its hero height and, in Compact, the shared
`HeroTextCompact` (title with meta, one line). Nothing Look-specific asks which Size is on outside `ui/looks/`.

**Woven hero (1.19).** Cinematic's art is full bleed behind the top of the page and fades into the page under the
first row. With focus in the rows the hero block (and the chips) slides up under the nav and the art dims and lifts
(`rememberHeroReveal`, 400 ms, instant with reduced motion); Library rail's inset card slides away the same way.
Every Look's hero text sits on `HeroScrim` (at least 82% under the text, 4.5:1 over white art, `HeroScrimTest`).

## The rule for a new feature

Build it once, in the shared part. A feature is a model or a component that takes plain data and reads colors,
shapes and focus from `theme`. A Look only decides **where** it sits, with one line in each Look file. If a feature
needs a Look-specific branch anywhere outside `ui/looks/`, that's a sign it belongs in the shared part with a
parameter instead.

Checklist:

1. Put state and actions in a model (like `ShowPageModel`) or `AppState`, never in a Look file.
2. Draw it with a shared component that takes `theme` colors and the shared focus treatment.
3. Add it to each Look's layout (usually one call per Look), or to none if it belongs inside a shared screen.
4. Add it to the JVM screenshots (`LookShotsTest`) so all three Looks are seen at once.

## Art

Heroes and show pages use the TMDB backdrop and title logo (text when there is no logo), with episode stills from
TMDB's season call. Cards use the provider's art first (no extra calls), then TMDB, then the poster's wash, then a
quiet gradient with the title: never a blank box. All of it goes through `Images` (memory LRU, disk budget, 6
downloads at once) and the TMDB JSON cache, so the 1.10 budgets apply.

## Focus and motion

- One focus treatment per Look, everywhere: a modest scale (Cinematic 1.05, Pills 1.08, Rail 1.04) and a white
  outline. No glow and no tilt. Pills adds a round play button on the focused poster.
- Calm motion: backdrops are still (no Ken Burns on Looks) and cross-fade over 0.6 to 0.7 s. The hero rotates every
  12 s, and only after the remote has been idle for 10 s; never in Light mode.
- Cheap on a 2017 Shield: the Pills blur is the `WASH` image (decoded once at 40 px with a box blur, drawn
  stretched), never a per-frame blur. Backgrounds sit in their own layer behind the rows, so focus changes don't
  relayout them.

## Migration

`Looks.resolveLayout` (owner: Cinematic is the main look; 1.17 cut the classic layouts). Look and Guide are kept.
Anyone on a classic layout moves to Cinematic with its default accent, once (`AppState.loadLayoutPrefs` stores the
Look and `"v": 17`): a stored Cinema, Hub or Classic, a Glass chosen in 1.17, or an older install on the old default
(Glass) that picked a Cinema or Amber theme, which used to keep Glass. Everyone else, new installs included, gets the
Look. An unknown stored name is ignored. Guide as Home on an older install keeps its classic theme until a Look is
picked (`Prefs.legacyInstall`). Tested in `LooksTest`.

## Screenshots

`app/src/test/java/me/proctor/shieldplayer/shots/` boots the real app on the JVM (Robolectric native graphics and
Roborazzi, test dependencies only) signed in to the made-up `demo-public` catalog with the bundled demo art, and
writes 1920x1080 PNGs to `previews/1.17/` (git-ignored): each Look's Home, show page and Settings > Appearance, and
the player overlay. No emulator, no network, no real provider or login.

Harness notes (1.17): the harness moves Robolectric's clock with real time while it settles, and warms the image
cache first. A screen composed for the first time inside a capture can start a focus scroll that Roborazzi's
drain (which runs the looper without moving the clock) never lets finish; sampled with a moving clock, Clean pills
Home showed no scroll in progress and an unmoving list for 6 s, so that hang is the harness's frozen frame clock,
not a scroll that never settles. Home shots are captured twice so rows first laid out by a capture get their art.

