# Threat check: 1.12 Borrowed features (network parts)

Review: drafted by Claude 2026-11-29, then a Codex second opinion (`codex exec --sandbox read-only` on a clean `git archive HEAD` export). Every Codex finding below was checked against the code before it went in.

Covers the parts of 1.12 that touch the network or another app: an external EPG URL, channel-logo fill from the
internet, reminders (a notification and a launch at programme time) and picture-in-picture.

## Split 1.12: yes

CLAUDE.md "How a release gets built" rule 1 says anything that touches the network ships on its own. Split it:

- **1.12 (UI):** reminders, PiP and the other borrowed screen features. No new host, no new parser, no hub change.
  Reminders do add Android permissions (see below), which the owner approves first.
- **1.12.1 (network):** external EPG URL and logo fill. It depends on the XmlPull hardening below, which is
  worth landing first because the provider's own XMLTV goes through the same parser today.

## Assets

- **The external EPG URL.** Paid EPG services and provider `xmltv.php` links usually carry a username and password
  or a token in the URL. Treat it like a login.
- **The TV's uptime.** The guide parser, image cache and flash storage on a Fire TV stick.
- **Viewing habits.** Logo and icon fetches tell the host which channels exist and, per fetch, what's on screen.
- **Provider logins.** Stream and timeshift URLs contain them; reminders must not copy them anywhere.

## Trust boundaries

1. TV to the external EPG host (http or https, user-chosen). Untrusted XML, possibly gzip.
2. TV to the logo source (a fixed public host). Untrusted index and images.
3. TV to image hosts named inside XMLTV (`<icon src>`), chosen by whoever wrote the EPG.
4. The Android notification system and alarm manager (other apps with notification access can read
   notification extras).

## Attackers

**Malicious EPG (or anyone on the path for an http EPG).**
- Today's `XmlPull` caps text nodes at 8 KB but **not element names, attribute names, attribute values or the
  number of attributes** (`readName`, `readAttributes`). One 500 MB attribute value is an out-of-memory crash.
- `openXmltv` has a 60 s read timeout per read, no total deadline and no byte cap, compressed or not; a slow drip
  or a gzip bomb ties up the guide refresh and fills the desc file on flash.
- Entities: unknown entities are kept literally, entity names stop at 10 chars and DOCTYPE internal subsets are
  skipped, so there's no XXE or billion laughs today. That must stay true; don't swap in a platform parser with
  DTD processing. But a numeric reference outside Unicode (`&#x110000;`, `&#-1;`, `&#99999999;`) reaches
  `appendCodePoint` (`XmlPull.appendEntity`), which throws `IllegalArgumentException`; `refreshNow` catches it as
  a failed refresh, so **one bad character reference kills the whole guide**. That's a live bug in the provider
  path today, not just for the external EPG.
- Small bad values also kill the whole guide: a `+1801` timezone passes the `hh > 18` check and throws in
  `ZoneOffset.ofTotalSeconds` (`Xmltv.kt:40 to 45`).
- A refresh failure wipes the guide: `openXmltv` returns null on an HTTP error, which parses as an empty guide and
  is saved as a success, and `refreshNow` deletes the old description file before the new index is written, so a
  failure partway leaves old offsets pointing into new text (`GuideRepository.kt:115 to 128`).
- A description can pose as an icon. Icons are stored inside the description as `\u0001<url>\u0001<desc>`
  (`GuideIcons`), and `&#1;` in a description makes a programme with no `<icon>` look like it has one. Checking
  URLs only at `<icon src>` misses it.
- Programme count isn't capped per channel, so a feed with millions of programmes for one wanted channel grows
  the index and title table.
- Crafted start and stop times feed catch-up. They only ever produce timeshift requests to the user's own
  provider, but durations and starts must be clamped.
- Guide text is shown as plain text (Compose), not HTML, so no script; it can still spoof ("Call this number").
- `<icon src>` can point anywhere, including `http://192.168.1.1/...` or `http://127.0.0.1:<port>/`. `Images`
  follows up to 3 redirects to any scheme and host. That makes the TV send GETs to LAN devices on the attacker's
  behalf and leaks what's on screen to the icon host.

**Malicious provider.** Already controls channel names, logos and its own XMLTV. Logo fill matches on channel
names, so long or crafted names reach the matcher.

**LAN attacker.** Can tamper with an http EPG (same as a malicious EPG). Can read a synced record, so the EPG URL
must not be a synced record. No new server or hub endpoint.

**Logo source compromised.** Could swap logos for offensive or misleading images, or serve a huge index.

**Another app on the TV.**
- Apps with notification-listener access read notification extras and `PendingIntent` targets. A stream URL or
  login in a reminder would leak.
- `MainActivity` is exported. If reminders launch it with a "tune channel X" extra, any app can send the same
  extra and make Cats Eye tune a channel (or a hidden adult channel) on demand.
- A mutable `PendingIntent` can be filled in by whoever holds it.

**PiP.** Video keeps playing over another app. Holds a stream lease and a provider connection after the viewer
has "left". A PIN-locked profile's content could show over another app.

## Hub endpoints

None needed. If the household wants one EPG URL on every TV later, reuse v2: an admin sets it with
`POST /v1/admin/keys {"name": "epg", ...}` (one new allowed name), **sealed in the request body** (today that
endpoint takes the value in plain JSON, so the URL and its token would cross the LAN readable), and it has to be
added to `import_from` or it's lost on a hub move, and TVs get it inside `keys_enc` from
`GET /v1/keys`, encrypted for each device. **Never as a synced record**: any paired device can write any record
and anyone on the Wi-Fi can read them.

## Input limits (external EPG and the provider's XMLTV, same parser)

- Compressed download cap 100 MB; decompressed cap 400 MB (counted after `GZIPInputStream`); total deadline 5
  minutes for the whole refresh; 3 redirects at most, never https to http, never from a public host to a private
  or loopback address.
- `XmlPull`: element and attribute names at most 128 chars; at most 32 attributes per element; attribute values at
  most 8 KB (drop the rest); nesting depth at most 32; numeric character references outside 0x1 to 0x10FFFF (or surrogates) become U+FFFD,
  never an exception.
- Programmes: at most 2,000 per channel inside the window and 400,000 total; titles at most 300 chars; the desc
  file at most 64 MB. Over a cap: stop adding, keep what's parsed, say "Guide trimmed".
- Bad scalars (out-of-range character references, timezones past +/-18:00, unparseable dates) drop that field or
  programme and parsing goes on.
- Times: a programme longer than 24 hours or starting outside the parse window is dropped; catch-up start and
  duration are clamped to the channel's archive window.
- External EPG fills channels the provider's guide doesn't cover. Replacing provider data is an explicit setting.
- The URL: http or https; shown and logged as host only.

## Images (logo fill and EPG icons)

- Logo fill uses one fixed source, pinned in code. It must be on the egress list (SECURITY.md) or added to it
  with the owner's OK; `raw.githubusercontent.com` already is, `*.github.io` is not. Pin the index to a tag or
  commit so a push to the source can't swap images; update the pin in a release.
- Fetch the index once (cap 4 MB, 7-day cache), match names locally (names cut to 200 chars, no regex built from
  them), fetch only matched logos.
- Icons from XMLTV and the logo source: https only, host not an IP literal, not `localhost`, not `*.local`,
  `*.lan`, `*.home` or a single-label name; each redirect is checked the same way. Anything else: monogram.
- SVG isn't decoded (no SVG library); skip it.
- The rules are checked at the fetch, on every hop, not where the URL was read: that covers the `GuideIcons`
  delimiter trick and redirects. Each source has its own host list (EPG icons: any public https host; logo fill:
  the pinned host only), so an allowed origin can't bounce the TV to another host.
- Everything goes through `Images` (6 MB per file, existing disk budget and 7-day trim). Its decode bounds aren't
  enough on their own: `sampleFor` stops halving when the short side would reach 0, so a tiny PNG that is
  1 x 100,000,000 pixels decodes at full size, and the blur path's `createScaledBitmap` can grow a tall narrow
  image. Refuse anything over 4096 px on a side or 8 million pixels from `inJustDecodeBounds`, before decoding.

## Keep the last good guide

- A failed or empty download never replaces a good guide; an empty feed counts only when the server said 200
  with a valid empty `<tv>`.
- Index and descriptions are written as one generation (new files, then one rename or a pointer swap), so a
  crash at any step leaves the old pair intact.

## Secrets handling

- The EPG URL is stored like a login (Android Keystore-backed), never in a synced record, a backup without the
  passphrase, a report, `/v1/status` or a log. Logs and errors show the host only.
- Reminders store a channel key and programme start, never a stream URL, login or EPG URL.

## Reminders

- **Permissions** (new; the owner decides, since CLAUDE.md says INTERNET is the only real permission):
  `POST_NOTIFICATIONS` on Android 13+. An inexact alarm (`setWindow`, a few minutes early) needs no permission;
  an exact alarm needs `SCHEDULE_EXACT_ALARM`, which Android 14 denies by default. Recommend inexact plus "starts
  in 2 minutes" text. Re-arm on app start rather than adding `RECEIVE_BOOT_COMPLETED`.
- **Launch:** Android blocks starting an activity from the background. Launch only from the viewer tapping the
  notification (its content intent). No full-screen intent (`USE_FULL_SCREEN_INTENT` is restricted on 14).
- `PendingIntent.getActivity`, `FLAG_IMMUTABLE`, explicit component, pointing at a new **non-exported**
  activity. Not a receiver or service that then starts an activity: Android 12+ blocks that notification
  trampoline (the app targets 37). Extras: reminder id only; the receiver looks the channel up
  in the current catalog and checks the profile lock before tuning.
- At most 50 reminders; past ones drop at fire time; the store is written only when it changes.

## PiP

- `setAutoEnterEnabled` only while video plays; not on a PIN prompt, sign-in or settings screen.
- In PiP the stream lease keeps renewing (the activity is paused, not stopped). On PiP close, release the lease
  and the player at once.
- Leaving PiP for a locked profile goes back through the profile PIN.
- No new network work in PiP: guide refresh and sync follow the idle rules (15 minutes).

## MUST (each one testable)1. **M1 XmlPull caps.** Unit tests feed a 50 MB attribute value, a 1 MB element name, 10,000 attributes, depth
   10,000, a billion-laughs DOCTYPE and an external entity: parse finishes, memory stays under 64 MB, no entity
   expands, no file or network read happens; `&#x110000;`, `&#-1;` and `&#xD800;` inside a title parse to U+FFFD
   and the rest of the guide loads.
2. **M2 Download caps.** Tests with a local fake server: gzip bomb stops at 400 MB decompressed; a 1-byte-a-second
   drip stops at the 5-minute total deadline (fake clock); https to http and public to private redirects refused.
3. **M3 Programme caps.** Test: 10,000 programmes for one channel keeps 2,000; desc file never passes 64 MB;
   over-24-hour programmes dropped; catch-up clamps to the archive window.
4. **M4 EPG URL is a secret.** Privacy guard plants an EPG URL with a marker token; grep sync records, backups,
   reports, status, logcat and CLI output. Only the host appears, and only in Settings.
5. **M5 Image host rules.** Tests: `http://`, `https://192.168.1.1/`, `https://127.0.0.1/`, `https://nas.local/`,
   `https://printer/` and a redirect to any of them make no request.
6. **M6 Logo source pinned.** Test: the logo fetcher builds URLs only for the pinned host and ref; index over
   4 MB is refused.
7. **M7 Reminder intents.** Tests: every `PendingIntent` is an immutable, explicit activity intent (Android 12+
   tap test on the emulator); the reminder target is not
   exported (manifest check); notification extras contain no `http`, no login and no EPG URL; an external
   `ACTION_SEARCH` or `VIEW` to `MainActivity` with a reminder extra tunes nothing.
8. **M8 Guide survives bad input.** Tests: `+1801` timezone, `&#x110000;`, a 500 on the download, and a crash
   injected between each write step: the previous guide still loads, with its descriptions matching.
9. **M9 Icon checks at fetch.** Tests: a description of `&#1;http://192.168.1.1/x&#1;` makes no request; an
   allowed logo host redirecting to another public https host makes no second request; a 1 x 100,000,000 PNG
   and a 50,000 x 2 PNG are refused before decode.
10. **M10 Reminder bounds.** Test: the 51st reminder is refused; fired ones are removed; no flash write when
   nothing changed.
11. **M11 PiP lease.** Emulator soak: enter PiP, play 2 minutes, close; the hub shows the lease released within one
   heartbeat; no player thread left.
12. **M12 Egress.** Any new host is in SECURITY.md before the build that uses it, approved by the owner;
    `network_security_config.xml` sets it https-only.
13. **M13 Permissions.** Manifest test lists the exact permissions; anything beyond INTERNET and the existing
    hub/update ones was approved in writing.

## Stated limits

- An http EPG can be tampered with by anyone on the path; Settings says so and suggests https.
- DNS that resolves a public-looking name to a LAN address can still steer an icon fetch; the name rules above
  stop the easy cases only.
- Guide text can say false things; it is shown as the provider or EPG wrote it.
