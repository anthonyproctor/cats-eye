# Threat note 1.36: multiview screens and the warm companion engine

Screens only. The leases, the hub and the decoder probe are 1.35's (threat-1.35.md) and unchanged here.

- **New network surface: none.** No listener, endpoint or host. ESPN calls stay on `site.api.espn.com` through
  `GameData` (https, no redirects, counted body caps, single-flight per URL, per-league backoff to 10 minutes,
  foreground only).
- **Call volume:** from the tile picker's opening until the last tile closes, the board warmer reads each "hot" league
  (a game live or starting within 3 hours) every 15 s and every other league at most every 5 minutes (QA S2); each
  tile's engine reads its summary at the panel's pace. Measured in `CompanionEngineTest`: no call is
  caused by a swap, and the 1 s, 5 s and 30 s swap runs stay within 4 calls per 15 s for two leagues.
- **Memory:** the summary history is now capped at 1 MB as well as 4 games; the score history stays at 64 games, with
  the two tile games pinned (a pin is counted and dropped when its tile closes). Both bounds have tests.
- **Spoilers:** fantasy and bet events are tagged by game and wait their own tile's delay, worked out when they're
  drawn (a raised delay still holds them); an untagged event (a settled bet, a player in a game not on screen) waits
  the longer delay. The Fantasy and Bets tabs and the week board show the snapshot at least the panel's delay old, in
  multiview and on one game (QA S3). `GameEventsTest` checks both invariants under random swaps.
- **Leases:** tile B only ever plays on 1.35's `MultiviewSession` answer. `MultiviewHooks.acquireForTests` (main code,
  null by default) lets the JVM tests and the debug-only emulator stand-in answer instead; no release code sets it.
  The stand-in lives in `app/src/debug` (DemoMode), needs the `files/mv_demo_lease` flag that only adb `run-as` on a
  debug build can create, is cleared when another catalog loads, and the player only uses any stand-in for a demo
  login (QA N8). A release APK has no stand-in.
- **Logs:** the `CatsEyeMv` lines carry timings, states and counts only (no URL, login, lease id or channel name).
- **Picture in picture** is never offered with two games up, and ON_STOP releases tile B before tile A.
