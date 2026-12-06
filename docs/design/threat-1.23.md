# Threat check 1.23: catseye-feeds additions (written before deploying, Pi only)

What changed: the fetcher makes three more kinds of GET, all to hosts it already used, and writes more rows inside the
schemas the hub already enforces. The TV, the hub and the pairing are unchanged.

- Kalshi public markets: `GET /trade-api/v2/markets?series_ticker=(KXNFLGAME|KXNBAGAME|KXNHLGAME|KXNCAAFGAME)&status=open&limit=200`,
  exact path in the allowlist regex, no key and no signature sent (public data), same 1 MB cap, 15 s deadline, no
  redirects. Only today's (US Eastern) tickers are kept; prices are 0 to 100 cents or dropped.
- ESPN fantasy: the opponent's roster, the same allowlisted `forTeamId=N&view=mRoster` call as ours, with N from
  ESPN's own schedule answer (never from a TV); same cookie handling. Only starters, names cut to 40 characters.
- Trusted: nothing new. A TV still sends nothing that reaches the fetcher; the hub still validates every row.
- A LAN attacker: no new listener, no new file the hub reads, no new secret. A hostile upstream: rows are trimmed to
  the fixed schema, capped (100 bets rows, 64 KB snapshot), and a failure of either new call only leaves its rows out.
- Display only: still no POST, PUT or DELETE anywhere in the fetcher.
- Not done: a Codex second opinion on this note (process rule 2); flagged in the release report.
