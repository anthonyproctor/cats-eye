# Guide and round 2 design spec

Scope: the live TV guide, plus round 1 polish. It's written for a 1080p TV at 10 feet. Compose draws on a 960 x 540 dp canvas (xhdpi).

**Sources:** The guide patterns below come from general familiarity with how these apps behave, not from their documentation; I made no lookups for that part, and I've copied no assets, names or icons. The Apple HIG numbers and other cited sources are in `spec.md`.

**What's in round 2:** the account allows one connection, so the guide shows no live preview. The details panel shows artwork. XMLTV is often sparse or empty, so empty rows show "No guide information".

## What I take from the best guides
- **TiviMate:** a dense grid that is fast to cross. Focus stays on the same time when you move between channels. Each program's title sticks to the left edge while its start is off screen. Back jumps to Now before it leaves the guide.
- **Channels DVR:** a calm grid. Past programs are dimmed, the program on now has a quiet tint, and one clear focus treatment beats many colors.
- **Apple TV app (live guide):** a large details area above the grid with artwork and a live preview. Focus feels physical: a springy scale, never a jump cut.
- **Plex Live TV:** a now line across the grid, and quick jumps to a category or to Now.

## Layout (dp)
- **Details panel:** 0 to 176. Channel artwork (16:9), title, time line, two lines of description, and an action hint.
- **Time header (pinned):** 40 tall. The date sits over the channel column ("Today", "Tomorrow", or "Sat Nov 28"), with half-hour labels over the grid.
- **Grid:**
  - Channel column 236 wide: number, logo, name.
  - Program lane scaled at 6 dp per minute, so 30 minutes is 180 dp and about 1 hour 50 minutes is visible.
  - Rows are 60 tall, about 5 visible.

## Type scale and spacing (10 foot)
- Text sizes: 40 hero, 30 screen title, 24 row title, 22 body, 20 card or cell text and minimum UI text, 16 debug only.
- Spacing grid: 4 dp base. Gutters are 48 dp at the screen edge, 20 between cards, and 4 between guide cells.
- Corner radius comes from the theme.
- Contrast: text on video always sits on a darkened panel, never bare.

## Focus and motion
- **Cards:** focus scale comes from the theme (1.06 to 1.10) with a soft shadow.
- **Guide cells:** grow by a fixed 8 dp on a spring (damping 0.6, stiffness 400), so wide and narrow cells feel the same. The focused cell draws on top.
- **Time scroll:** one shared time offset moves the header, every row and the now line together on a spring (damping 0.9). Only placement changes, so rows don't recompose while it animates.
- **Anchored focus:**
  - Left and Right move a program at a time. The new program's start becomes the anchor time, and the view shifts only when the next start would leave the right edge.
  - Up and Down keep the anchor, so you land on whatever airs at that time on the next channel.
  - The focused row stays second from the top.
- **Holding a key:** after 3 repeats, Up or Down pages 5 channels and Left or Right jumps 2 hours.
- **Now line:** a 2 dp accent line across the grid with a time pill in the header. It moves every 30 seconds.
- **Names that don't fit** scroll (marquee) only while focused, and never rearrange the layout.

## How it fits with home and the player
- **Home:**
  - The header reads Guide, Search, Settings.
  - A hero at the top shows "Continue watching" for the last channel, or "On now" for the first favorite or first channel, with its program, progress and Next, plus Watch and Guide buttons.
  - Holding OK on a card opens a small menu (Watch, Favorite, Show in Guide). The focused row's title shows that hint.
- **Player:** Left opens the guide on the current channel at Now, Right shows the info overlay, and Up and Down zap. Back from the guide returns to the player.
- **Guide:**
  - OK on a program airing now tunes it.
  - OK on a future program opens details.
  - Back jumps to Now first, then leaves.
- **Connection limits:** live previews run only when the account allows at least two connections, since many plans allow one. Otherwise the preview shows the channel's artwork.

## Data
- **Source:** XMLTV from `xmltv.php`, parsed as a stream. Only channels the account has (matched on `epg_channel_id`, case- and space-insensitive) are kept, for 6 hours back through 3 days ahead.
- **Cache:** stored per account as a compact index plus a separate file of descriptions, so descriptions stay out of memory. It refreshes after 12 hours, or when it covers less than 6 hours ahead. Settings has "Update guide".
- **Fallback:** if XMLTV is missing, the guide fetches `get_short_epg` for the rows on screen, two requests at a time.
