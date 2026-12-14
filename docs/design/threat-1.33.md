# Threat check 1.33: the Fantasy page's data (hub and fetcher only)

What changed: `catseye-feeds` makes five more kinds of read-only GET to ESPN's fantasy read host, writes a third
snapshot (`league.json`), and the hub sends it as a `league` key inside the existing `/v1/feeds/fantasy` answer. No new
endpoint, listener, secret or trust path. The cookies stay where 1.9 put them (`/etc/catseye-feeds/espn.json`, 600,
user `catseye-feeds`); the hub never sees them. The design and its second opinion are the owner's private notes
(2026-12-13); this is the public summary.

- New calls, exact `fullmatch` allowlist: `?view=mStatus`, `?scoringPeriodId=N&view=mBoxscore&view=mMatchupScore`,
  `?view=mTeam`, `?view=mSettings` on the league path, and the public `seasons/YYYY?view=proTeamSchedules_wl`. The old
  `mMatchupScore&mTeam` call and the opponent's roster call are gone: one boxscore filtered to this team gives both
  lineups (about 62 KB instead of about 1 MB a minute).
- Header rules at the one network call (`https_get`): a Cookie only goes to ESPN's league paths, never to the public
  schedule or to Kalshi, and only in the `espn_s2=...; SWID={...}` shape; `x-fantasy-filter` only in its pinned,
  integers-only form; the boxscore never goes out without it. All refused before a socket opens.
- What ESPN's answers carry that never reaches a snapshot: the SWID (member and owner ids), every league member's
  real name, user-uploaded team logo links on other hosts, the league's name. Snapshots are built field by field;
  tests plant all of these and grep every snapshot, log line, status line and the TV's decrypted answer.
- Untrusted input: 1 MB cap and 15 s deadline as before; `RecursionError` caught; numbers finite and bounded (NaN,
  Infinity and true/false refused in the fetcher and again in the hub); ids typed (player id an int, negative only in
  the D/ST range; event id 1 to 15 digits; pro team one of the 32); text cut and stripped of control and bidi
  characters; counts capped (20 a side, 20 standings, 40 games, 64 KB). Off-schema means `league: null`.
- Expired cookies: the last data stays, flagged `error: "auth"` (the hub adds `stale: true`); the fetcher backs off
  to 10 minutes and after three refusals in a row stops calling ESPN until the settings file's mtime changes.
- Politeness: per-feed want files (`fantasy.want`, `bets.want`; the hub touches only the one asked for), a minute
  plus or minus 10 s only in a game window, else 5 minutes (under the hub's 10-minute stale limit), standings every
  30 minutes, roster every 15, schedule every 6 hours, settings daily, 6 hours off-season, `Retry-After` honored on
  429 and 503 (clamped to 30 minutes).
- Cookie refresh: `hub/espn-push.sh` sends the Mac's cookie file on ssh's stdin to `install-fantasy --from-file -`
  under `sudo -n`. Never in argv, a temp file or the hub box's home folder.
- Releases: `scripts/release.sh` now also refuses the ESPN cookies (every common form) or anything shaped like an
  espn_s2 value in the repo or the unzipped APK. Fixtures come from `tools/scrub_fantasy_fixture.py`, which refuses to
  write if a GUID, cookie, member field, outside URL, the real league id or any real name survives.
- A LAN attacker gains nothing new: same signed, allowlisted, sealed endpoint; a TV still sends nothing that reaches
  the fetcher. A compromised allowed TV sees what the page shows (both lineups, standings, fantasy team names).
