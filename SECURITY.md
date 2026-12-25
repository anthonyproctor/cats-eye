# Security

Cats Eye holds a household's provider logins, runs small web servers on the TV and on a home hub, and keeps
every TV's lists in step. A hole in any of that matters more than a layout bug, so please report it privately.

## Reporting a problem

[Open a private advisory](https://github.com/anthonyproctor/cats-eye/security/advisories/new). Only the
maintainer sees it. Please don't open a public issue for something that could be used against someone's home.

It helps to say the app version (Settings, About) or the hub version (`catseye_hub.py status`), what you did and
what happened as steps someone else can follow, and what an attacker needs first: a device on the home Wi-Fi, a
web page someone on the LAN opens, a provider that sends crafted data, or code already on the TV.

This is one person's project. There is no bounty and no promised reply time. Fixes ship as an ordinary release,
and you're credited if you want to be. Fixes go into the newest release only.

## What counts as a hole

- **Setup and phone sign-in:**
  - getting in without the link or the code on the TV, or from a web page on the same LAN;
  - a code that works twice or after it expires;
  - script running from a name, id or category (a profile, a login label, a provider's category names);
  - a server answering a Host it didn't issue (DNS rebinding);
  - the Bring your favorites page (1.45; movies and shows since 1.46) showing a hidden or locked channel or title, an address or a login, opening for a new
    device after its code runs out, or staying up after its screen closes.
- **Pairing:**
  - joining any way other than a code from the hub (or the TV's own code approved with `catseye invite approve`);
  - claiming an invite without the code on that TV's screen;
  - taking another device's id or credentials;
  - a device choosing its own role (TV, admin or hub);
  - guessing codes with no hard total limit.
- **Hub identity:** a TV sending its lists, credentials or logins to any hub other than the one it paired with
  and that proved itself; following an mDNS name, a "moved" note or "replaces" to another machine; uploading the
  TV's own logins without the viewer choosing to.
- **Logins:**
  - a TV or any non-admin device reading or rewriting the whole pool (a TV gets one leased login at a time);
  - a login, stream URL, key or token in a log, report, crash message, CLI output or exception text.
- **Stream priority (1.17):** any request that revokes or releases another device's lease; a device making itself (or
  another) a priority TV, or changing the household's logins or order, without the household admin PIN or the admin
  role; a TV creating, changing or removing the household admin PIN (only the admin does, from the CLI);
  guessing the PIN past its hourly limit; a revoke the TV accepts without the hub's signature.
- **Hub and TV uptime:** running either out of memory or threads, or blocking it with slow or oversized requests.
- **Updates:** installing anything signed with a different key, an older version, another package, or a
  download that wasn't https.
- **Egress:** any host beyond the provider, TMDB, OpenSubtitles, ESPN (`site.api.espn.com` for scores and the game
  summary, and `a.espncdn.com` for team logos and player headshots, both part of the approved ESPN scores feature), GitHub, the YouTube embed, the extra guide
  (XMLTV) host the viewer types in, and the image hosts that guide names for programme art and channel logos (https
  public names only, checked on every redirect), or any of those over http. An extra guide or logo address a person
  types in is not an accepted risk over http (the provider http acceptance under "Accepted risks" covers only the
  provider's own API, streams and guide): https is preferred, and an http guide address is allowed but Settings
  warns that anyone on the way can change it. Logo and programme art addresses the guide names are https only.
  Approved by the owner on 2026-11-29 for 1.9 (their words: "I approve"): the Pi's `catseye-feeds` fetcher alone also calls Kalshi's API host and
  ESPN's fantasy read host (`lm-api-reads.fantasy.espn.com`), https only, GET only, no redirects; the hub and the
  TVs never do.
  Game Companion Full (stadium, part of the approved ESPN scores feature): the TV reads the game summary from
  `site.api.espn.com/apis/site/v2/sports/{sport}/{league}/summary?event=<digits>` (https, GET, no redirects, 2 MB
  counted cap, 6 s connect and 10 s read timeouts, depth-bounded parse) and headshots from `a.espncdn.com` only, through
  ESPN's resizer `/combiner/i?img=/i/headshots/<sport>/players/full/<digits>.png&w=96&h=70` (built by the app from a
  checked path, never a URL taken whole from the answer), loaded by the app's image loader in its strict mode (https, same
  host on every redirect hop) with its byte cap and cache budget. Only while the panel is open and the app is on
  screen; nothing about the TV or the viewer is sent.
  1.41 highlights (owner 2026-12-20, asking for game highlights, "preferably would play in the app"; the two hosts
  confirmed by the owner on 2026-12-20): a football game's page lists the clips ESPN's summary names and plays them in the
  app's own Media3 player, streamed and never stored. Only `cmp-espn.media.dssott.com` (HLS playlists and segments) and
  `espnmedia-cdn.akamaized.net` (progressive MP4), https only (network security config), no login, no port, no `..`;
  every request the player makes (playlist, variant, segment, captions) goes through `ClipDataSource`: GET, the two
  hosts checked before it opens, redirects followed by hand (at most 3) with every hop checked before it's requested. ESPN's `watch.auth` links (which need an ESPN
  login) are never used. Only while the game page's player is open and the app is on screen; nothing about the TV or
  the viewer is sent beyond the request itself. With no clips, "Watch on YouTube" hands a search to the YouTube app;
  Cats Eye itself calls nothing for that.
  The TV also calls www.netflix.com (public Top 10 file only), approved by the owner 2026-11-29 ('yes approve
  netflix.com'), for 1.16's Top 10 row: `/tudum/top10/data/all-weeks-countries.tsv`, https only, GET only, redirects
  only to https on www.netflix.com itself (at most 3, any other host refused), a 60 MB byte cap and a 5-minute total
  limit, weekly, single-flight, only while the app is idle. It is streamed: only the US newest week is kept, never
  the file. Nothing about the TV or the viewer is sent. (top10.netflix.com, approved first, only redirects here, so
  the app never calls it.)
  The TV also calls en.wikipedia.org (MediaWiki API, originals lists only), approved by the owner 2026-11-29 ('b is
  fine'), for 1.16's "Made by" movie lists: `/w/api.php` prefix search and page wikitext of the "List of ... original
  films" pages, https only, GET only, no redirects, a 3 MB body cap and timeouts per page, a second apart, weekly,
  single-flight, with a descriptive User-Agent that names the app only.
  The TV also calls datasets.imdbws.com (title.ratings only), approved by the owner 2026-11-29 ('yes add imdb ratings
  please'): `/title.ratings.tsv.gz`, https only, GET only, same-host redirects only, 24 MB compressed and 96 MB
  decompressed caps and a 5-minute total limit, weekly (daily at most when many new titles were seen), single-flight,
  only while idle. It is decompressed as it streams and only the IMDb ids this TV already knows are kept. IMDb data is
  for personal, non-commercial use under IMDb's non-commercial licence: anyone running their own copy must follow it.

## What isn't

- Someone with the Wi-Fi password sniffing hub traffic. It's plain HTTP on the LAN by design: logins, keys and codes
  inside it are encrypted end to end (to the pinned hub key on the way in, for one device on the way out), but
  lists and titles are readable. That's a stated limit.
- Provider streams over http (that's how providers work).
- The profile PIN. It's a kids lock, not a password.
- Anything that needs root on the TV or the hub machine already.

## Accepted risks

- **Provider logins over plain http.** Accepted by the owner on 2026-11-29 (their words: "accepted risk on the
  cleartext"). The IPTV provider serves only http (no https on 443, 8443 or 8080, checked 2026-11-29), so the
  username and password cross the network unencrypted, and only the provider can fix that. The password is used for
  nothing else. The scan still lists MobSF's "clear text traffic to all domains" finding in every report; it doesn't
  fail the gate. Revisit if the provider offers https. Covers the provider's own API, streams and guide only; a
  guide or logo address a person types in should use https.

- **The household PIN is a household key (1.38).** Anyone who learns it can add a TV (Add a TV), add or remove logins
  and make their TV the main TV. The first PIN can be made only from the hub's shell, the catseye tool, or the one TV
  that typed the installer's setup code within 60 minutes while no PIN exists. A LAN attacker can burn the 20 wrong
  guesses an hour and pause pairing (a denial of service, not a takeover); `code --setup` on the hub reopens it.

## How it's built (the short version)

- Pairing never sends the code and gives nothing to guess it against offline: it's SPEKE under the one-time code,
  and the hub signs the exchange with its own P-256 key, which the device pins (the fingerprint is that key's).
  See `docs/design/pairing-v3.md`. Every later request is HMAC-signed (method, path, time, nonce, body hash) with
  a key only that device and the hub hold, every answer is signed back, and a nonce is refused for the whole
  time window, across hub restarts. Passwords, keys and approval codes sent to the hub are sealed to its pinned
  key (ECDH P-256, AES-GCM) and bound to the request. See `docs/hub-protocol.md`.
- Roles come from the code's purpose on the hub (`code`, `code --admin`, `code --move`), never from the device.
- The hub keeps logins, device keys and codes encrypted with a key file kept apart from the database (mode 600,
  data folder 700). The TV keeps its own logins and hub credentials under an Android Keystore key.
- Every server (hub, setup page, phone sign-in, report download) checks the peer before reading, has a small
  worker pool, a 10-second deadline per request, a body cap, a Host check (421) and JSON-only APIs (415).
