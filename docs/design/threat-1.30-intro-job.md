**The hub intro finder was removed in 1.36 (2026-12-14, the owner's call). This doc is kept for history only.**

# Threat check 1.30: the hub's intro job pulls episode audio with the household's provider logins

Written before it is switched on anywhere. The job is OFF unless the hub runs `serve --intro-job`.

What changed: a thread inside the hub (`hub/catseye_intro_job.py`) borrows one household login, asks the provider for
its series list and one season (`player_api.php` `get_series`, `get_series_info`), and has ffmpeg read the first
10 minutes of up to 3 episodes (audio kept, video dropped), fingerprints them with fpcalc, and writes
`intro/<episode key>` records (`{"start","end","src":"match"}`, ms) that sync to TVs.

- What it trusts: the provider (same as a TV does), the hub's own records (Continue Watching keys a TV wrote), and
  ffmpeg/fpcalc from Debian. A TV can only steer which show and season are scanned (by watching it); it can't choose
  a URL, host, login or file: the host comes from the login, the ids from the provider's own answers (parsed to
  integers), the extension is cut to 5 letters and digits.
- The login is never used twice at once (owner rule, 1.17): the job only starts when no TV holds, waits on or is handing
  over a lease and no TV has streamed for 15 minutes. Every TV lease request first kills the job's ffmpeg (SIGKILL)
  and waits for it to exit before the TV is answered. That wait happens under the hub lock, so it is capped at 0.5 s
  (`JOB_KILL_WAIT_S`; a SIGKILLed ffmpeg is normally gone in milliseconds). If it still hasn't exited (stuck in the
  kernel), its login counts as busy (`Hub.job_held`) until the process is gone: the TV gets another free login, or 409
  if there is none, never a login whose connection may still be open, and the job can't start again meanwhile.
  Tested: `test_a_tv_lease_kills_the_download_first_and_the_job_never_takes_the_login_back`,
  `test_a_download_that_wont_die_never_wedges_the_hub_or_goes_to_a_tv`. Not covered: a `player_api` call in flight
  can overlap a TV's first seconds (each call has a 45 s wall-clock deadline, `API_DEADLINE_S`, and get_series also
  stops at the next row once a TV asks); it is an API call, not a stream, and providers count streams
  (`active_cons`).
- Connection drain (review 1.30 #2): the provider may count the killed ffmpeg connection as active for a few seconds
  after the kill. A TV that then reads `active_cons >= max_connections` would move off that login. So: by default the
  job never runs on a login whose connection limit is unreadable, and never when `active_cons` is already above 0; and for 8 s after a yield every lease answer carries `settle_ms`, which
  makes a 1.30 TV recheck the login each second for up to that long instead of giving it up (older TVs ignore it).
  **Measured live 2026-12-12 (garage login, max_connections 1, from the Beelink on the home IP): after a stopped
  stream, a new stream was accepted in 0.5 s on 3 of 3 tries (14:45 MST), and `active_cons` in `user_info` dropped to
  0 just 0.2 s after the stream stopped, 3 of 3 tries (15:03 MST). (An earlier draft said "within 15 s": that was only
  how often it was checked, not how long the drain took.) The provider also let a movie and a live channel on that
  login flow side by side for 40 s (`active_cons` stayed 1), so from the home IP the limit isn't a hard stream count.
  A TV gates playback on `active_cons < max_connections` (`LeasePolicy`), and that reads clear in 0.2 s, well inside
  the 8 s settle, so one-connection logins are allowed by default (`allow_single=True`); set it False to go back.
  Older 1.29 TVs ignore `settle_ms` and check `active_cons` once; by the time the hub has killed ffmpeg, answered the
  lease, and the TV has decrypted the login and called `user_info`, the 0.2 s drain is normally over, so they are
  fine too. (Review 1.30 second opinion #1 assumed a 15 s drain from the old wording; the measurement says
  otherwise.)**
- Logins outside the pool are invisible (review 1.30 #4): the hub only knows the leases it handed out. A TV signed in
  with the same account directly (not through the hub), or the same account used on a phone or another app, isn't a
  lease. The `active_cons > 0` check at the start of each season catches such a stream if it is running then; one
  that starts while the job is downloading is not seen, and could find the login one connection short until the
  season ends (at most 3 downloads).
- A restart (review 1.30 #4): leases live in memory, so the quiet window also counts from the hub's start; the job
  can't begin in the first 15 minutes after a restart even if a TV was mid-episode.
- Which login (review 1.30 #5): a season is scanned only with the login whose account wrote its Continue Watching
  record; a season from a login outside the pool is skipped, never tried with another provider's login.
- Secrets: the stream URL holds the password. It goes to ffmpeg in a mode-600 file inside a mode-700 temp folder
  (the concat demuxer), never on a command line (`ps` on the box shows no password). There is one folder per
  season; each episode's list file and audio file are deleted as soon as that episode is done, on every path (a
  match, a failed download, a failed fingerprint, a TV taking the login back), and the folder when the season ends.
  Nothing logs a URL, login, title or show: the hub prints only "gave its login back for a TV", and admin status
  shows counts and a one-word result. `api()` builds the URL in memory only.
- Certificates (second review 1.30): the episode URL carries the password, so ffmpeg must check the provider's TLS
  certificate. FFmpeg before 8.0 doesn't by default (Debian 13, which the hub runs, ships 7.1). Tested on this Mac's
  ffmpeg 9.0 (no older build here): `-tls_verify`/`-ca_file` on the command line do NOT reach the URL the concat
  demuxer opens (`-tls_verify 0` there still refused a self-signed server, and `-ca_file` naming its certificate
  didn't get it accepted), but per-file `option` lines in the list file do. So the list says `option tls_verify 1`
  and `option ca_file <system bundle>` (`/etc/ssl/certs/ca-certificates.crt` on Debian) after the URL. Proved by
  `test_an_https_episode_is_refused_without_a_trusted_certificate`: a self-signed https server is refused with the
  system bundle and never sees a request (the password-bearing path is never sent), and is accepted when `ca_file`
  names its own certificate, which shows the option reaches the https open. The lines are harmless for http logins
  and still apply if an http URL redirects to https. A concat demuxer without the `option` directive would reject
  the list (no download), never fetch unverified. Not proved on 7.1 itself here: worth one run on the hub box
  before the job is switched on. The fallback (Python reads the stream, or https logins are skipped) wasn't needed.
- Servers: a login's server must be http or https (else the job raises before any URL or file exists), and the job's
  API opener has only the http, https, redirect and error handlers (no file:, ftp:, data: or environment proxy).
  get_series stops reading at the first TMDB match.
- A hostile or broken provider: each `player_api` call has a 45 s wall-clock deadline for the whole answer (connect
  and each read are also capped at 20 s, and each read's socket timeout is cut to the time left, so a provider
  trickling bytes can't stretch it); get_series is capped at 64 MB, get_series_info at 4 MB, user_info at 64 KB.
  ffmpeg reads at most 10 minutes of input (`-t` is given as an input option before `-i`, and again on the output)
  and is killed after 14 minutes of wall clock; fpcalc output is parsed as numbers only; a failed episode just drops
  out. ffmpeg's protocols are limited to file, http, https, tcp, tls and crypto. `file` has to stay on (ffmpeg opens
  the list file with it, and `-safe 0` lets that list name a URL), so a hostile playlist served as an episode could
  point ffmpeg at a local file the `catseye` user can read; what it reads only becomes audio that is fingerprinted on
  the box and deleted, never sent anywhere. The service sandbox is what limits it and must stay: ffmpeg runs as the
  hub's unprivileged `catseye` user under ProtectSystem=strict, ProtectHome, PrivateTmp, NoNewPrivileges and MemoryMax.
  (It also parses untrusted media, the same exposure as any player.)
- Provider load: at most 24 downloads and 30 API calls a day, one season at a time with 10 minutes between seasons; a
  season with no match, or with 3 failures in a row, waits a week, and an episode a scan didn't match waits a week
  too. Matched state is per episode: episode 5 of a season whose first three matched is still scanned (with its
  neighbours). Failures back off from 1 minute doubling to an hour; a failed series list isn't asked for again for an
  hour, and that wait isn't counted as a failure (no backoff, the season isn't set aside). The series list is asked
  for once per season scanned (it isn't kept between scans; see Memory). Each download is roughly the first 10
  minutes of one episode at full bitrate (100 to 300 MB).
- A LAN attacker: no new listener, endpoint or record a TV can write that the job trusts beyond the resume keys
  above. Intro records are written with origin `hub`; a paired TV could forge one (same as any record today); the app
  only accepts a start in the first 10 minutes and a length of 10 s to 3 minutes, so the worst case is a wrong
  Skip Intro button. A viewer who undoes a matched skip deletes that episode's record; the job never matches that
  episode again (the tombstone counts, and the hub remembers undone keys after tombstones are cleaned up) and never
  writes over a record that exists.
- Silence and hum: fingerprint values repeated for more than about 3 s (digital silence, a constant hum) don't count
  toward an alignment, and a shared stretch needs at least 30% distinct values, so two episodes with silent or muted
  openings don't produce a false intro.
- Memory (review 1.30 #1): ffmpeg and fpcalc are child processes in the hub's cgroup. The service file now has
  MemoryMax=256M and the job refuses to start under a smaller cgroup limit. The series list is matched as it streams
  by: only rows carrying the show's TMDB id or normalized title are kept (at most 50), never the whole list, and
  nothing is cached between scans; get_series_info is capped at 4 MB. ffmpeg raises its own
  oom_score_adj to 1000 so the kernel kills it before the hub, and the service sets OOMPolicy=continue so that kill
  doesn't make systemd stop the hub (its default would drop every TV lease). A live hub still on the 1.29 unit file
  (96M) keeps the job off by this check.
- Not done: a Codex second opinion on this note (process rule 2), and the job has never run against the real provider.
