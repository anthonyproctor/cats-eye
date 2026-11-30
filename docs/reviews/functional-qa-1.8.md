# 1.8 functional QA (independent): FAIL, do not ship. Screenshots in /private/tmp/claude-501/qa18/ (01-35).

## BLOCKERS
These are the same as C2 and H3 in the security review.
1. **Open invite → anyone on the LAN can read every login** (catseye_hub.py:272-277, 403-439, 288). Reproduced live.
2. **Stored XSS on the setup page** (setup.html:235 esc, :246, :248, :254, :275).

## SHOULD-FIX
- **CLI prints the provider password** (catseye_cli.py:62, :192). The TV has the same leak in SetupServer.kt:175 ("Test failed: ${it.message}").
- **export --with-logins** keeps an existing file's mode (catseye_cli.py:443).
- **Keyboard:** Next from Username lands on the Show key (TvKeyboard.kt:127-128). OK then reveals the password, and it stays revealed.
- **Guide layout:** Back cycles Guide/Live forever and never reaches the exit prompt (screens 31-33).
- **Cinema:** the Rows panel loses focus to the side menu behind it on Down from the last row (screen 22).
- **a11y:** the Settings theme cards (Glass/Cinema/Amber) have no labels.
- **Recovery:**
  - live recovery has no overall cap (PlayerScreen.kt:174 resets on READY);
  - VOD has no automatic recovery at all.
- **Trailer button** is likely always hidden on Android 11+: `<queries>` lacks the YouTube and VIEW intents (DetailArt.kt:182).
- **Learned Home:**
  - no guard for now < lastChange (HomeLearning.kt:97/101);
  - the "Because You Watched" subject changes outside the weekly gate (:99).
- **Rogue-hub invite prompt** (SyncManager.kt:203). Same as C1 and H8.
- **Classic and Guide layouts** have no Home rows (no Featured, Continue Watching or peek). See the decision below.

## NITS
- After a row jump, the focused card is clipped at the left edge, and the info area lags for about a second.
- The jump list always focuses Featured, not the row you came from.
- Panel text at x=24 sits inside overscan.
- TalkBack reads "Rows Rows" and "View View".
- The View panel is see-through.
- The progress bar overlaps the third title line.
- Hardware Enter types the focused key instead of Next or Done.
- Settings says "at most 9" rows but the docs say 8.
- "Full load in 141719 ms" looks wrong.
- The TMDB credit runs past the safe area (x=1879).
- The manifest comment for CHANGE_WIFI_MULTICAST_STATE is wrong.
- a11y_check.py:35-36 is looser than its docstring, and without --serial it can hit a real device. Make --serial required and refuse non-emulator serials.
- Dead demo.xml branch in GuideRepository.kt:110.
- Cinema shows only the initial, not the profile name.

## NOT TESTED (re-QA must cover)
- search and voice;
- the profile switcher;
- detail page and Trailer;
- player buttons, the Episodes tray, sleep timer, zoom and audio delay;
- progress bars, checks and "X of Y";
- the invite reaching the TV prompt;
- the wrong-signer update on device;
- tv_lowram Light mode;
- the exit prompt in Glass;
- regression: demo playback, subtitles, catch-up mark, multiview note, profile sync with the hub.
