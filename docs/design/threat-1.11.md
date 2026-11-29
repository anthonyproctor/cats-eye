# Threat check: 1.11 Where to watch

Review: drafted by Claude 2026-11-29, then a Codex second opinion (`codex exec --sandbox read-only` on a clean `git archive HEAD` export). Every Codex finding below was checked against the code before it went in.

Design: TMDB watch-provider lookups for a title; the viewer's services inferred from installed apps (Android 11+
`<queries>` with known package names); deep links into those apps (title page, then the app's search, then the
app's home); Search gets three sections: "In Cats Eye", "On your apps", and a dimmed "Elsewhere".

## Assets

- **Which streaming apps are installed.** It's a fair proxy for what the household pays for. Private.
- **What the viewer searches for.** Already sent to TMDB for artwork; this adds watch-provider calls.
- **The TMDB key.** Already on the TV (from Settings or the hub's `GET /v1/keys`). Unchanged.
- **The kids lock and adult filter.** Launching another app steps outside Cats Eye's profile PIN and adult
  hiding.

## Trust boundaries

1. TV to TMDB (https, already allowed egress). TMDB's JSON is untrusted input.
2. Cats Eye to other apps on the TV: the package manager (who is installed) and `startActivity` (what we launch).
3. The exported `MainActivity` (`ACTION_SEARCH`, already exported) as a way in from other apps.

No hub change. The TV already gets the TMDB key over v2. **No new hub endpoints.**

## Attackers

**LAN attacker.** Nothing new to reach: no new server, no new hub endpoint. TMDB is https, so they can't tamper
with answers short of a trusted CA problem.

**Malicious or changed TMDB response** (a TMDB bug, a compromised CDN, a test fixture gone wrong). Can send huge
or deeply nested JSON (`MiniJson` has no depth cap; `Artwork.get` reads the whole body with `readBytes()`),
thousands of providers, long names, a `link` URL or `logo_path` to anywhere. The dangerous move would be the
builder treating any string from TMDB as something to launch: an `intent:` URI parsed with `Intent.parseUri` can
name an exported component in another app and pass it extras (a confused deputy), and a `market:`, `tel:` or web
URL would send the viewer somewhere TMDB chose. TMDB's watch-provider data gives provider ids, names and logos,
not per-app title ids, so the "title page" tier has no trustworthy source in this design.

**Another app on the TV.**
- A sideloaded app can take a known package name (say a streaming app's) if the real app isn't installed. Cats
  Eye would list it under "On your apps" and launch it, and it could show a fake sign-in. Cats Eye can't tell
  without checking signing certificates.
- Any app can send `ACTION_SEARCH` with a query to `MainActivity`. Today that only fills Search. It must never
  lead to launching another app without the viewer pressing OK.
- A launched app can return results or call back; Cats Eye launches with no result expected and no URI grants.

**Malicious provider.** Titles from the provider feed the TMDB lookup, and the provider's own `tmdb` /
`tmdb_id` field (`Vod.kt:114`, `:130`) goes straight into TMDB request paths (`Artwork.movie` builds
`/movie/$id`) and the path is logged (`Artwork.get`). An id like `603?append_to_response=...` or `603/../..`
changes the request and puts provider text in logs. Where to watch adds `/movie/$id/watch/providers`, the same
hole. A crafted title only changes which film is matched (display risk).

## Design changes (recommended before building)

1. **Deep links come only from a table compiled into the app**, one row per known package: package name, the
   TMDB provider ids it covers, and up to three intent templates. The only variable that may go into a template
   is a URL-encoded search string or a numeric id checked by regex. Nothing from TMDB is ever launched.
2. **Drop "title page" unless the table has a real per-app id source.** TMDB doesn't supply per-app title ids.
   Ship search then home; keep the title tier as a table slot for apps with a documented, id-free title link.
3. **Respect the profile.** A per-profile "Open other apps" setting, off for PIN-locked (kids) profiles and on
   otherwise. When off, "On your apps" and "Elsewhere" are hidden and the launch code refuses too (launching
   another app escapes the lock). Don't tie it to the adult-category setting: that is off by default
   (`Prefs.showAdult`), so the feature would be dark for everyone. TMDB lookups use `include_adult=false` while
   adult categories are hidden.

## Hub endpoints

None. Installed apps are computed on each TV and never synced, reported or sent to the hub.

## Input limits

- TMDB body cap 512 KB per call, read through a counting stream (today `Artwork.get` uses `readBytes()` with no
  cap); `MiniJson` gets a depth cap (64) that rejects cleanly. (`Json.parseObj` already catches `Throwable`, so
  this is about a real limit, not a missing catch.)
- Every TMDB id, from the provider or from TMDB, must match `^[1-9][0-9]{0,9}$` before it goes into a URL, a
  cache file name or a log line; otherwise no lookup.
- Use only the country from the device locale (`results[<CC>]`); ignore the rest. At most 50 providers per
  category (flatrate, free, ads, rent, buy); names cut to 60 chars; provider ids must be positive integers.
- `logo_path` must match `^/[A-Za-z0-9_-]{1,64}\.(jpg|png)$` and is fetched only from `image.tmdb.org` over
  https. Anything else: no logo, a monogram.
- TMDB's `link` field is ignored.
- Search: TMDB calls only after the viewer pauses typing (at least 400 ms) and at least 2 characters; at most one
  call in flight; queries over 100 chars are cut.

## Secrets and privacy

- The TMDB key handling is unchanged (never logged; path-only log line).
- The installed-app list lives in memory only, refreshed on resume; never written to a synced record, a report,
  `/v1/status`, a log or a TMDB request.
- Watch-provider calls send a TMDB id and a country, nothing else.

## Caching

- Watch providers per title: 24 hours, at most 500 entries and 1 MB on disk, least-recently-used eviction, a
  test proves both bounds (CLAUDE.md "Periodic work" rule 7). The existing TMDB cache folder has a 7-day TTL but
  no count or byte bound; the new entries must not inherit that.
- Provider logos go through `Images` (existing disk budget and decode bounds).

## `<queries>` and launching

- Add explicit `<package>` entries only. Never `QUERY_ALL_PACKAGES`, never a broad `<intent>` query added for this
  feature.
- Launch with an explicit package (`setPackage`), `resolveActivity` first, and refuse if the resolved activity's
  package isn't the expected one. Home tier uses `getLeanbackLaunchIntentForPackage` (fallback
  `getLaunchIntentForPackage`). `FLAG_ACTIVITY_NEW_TASK` only; no `FLAG_GRANT_*`, no `startActivityForResult`, no
  `Intent.parseUri`, no `intent:` or `android-app:` schemes.
- Every launch follows a viewer pressing OK on that row. No launch from `onNewIntent`, search intents, voice
  results or a timer.
- `ActivityNotFoundException` and `SecurityException` fall back one tier, then show "Couldn't open <app>".

## MUST (each one testable)1. **M1 Launch table only.** Unit test: for a TMDB fixture with a hostile `link`, `logo_path` and provider name
   (`intent://...#Intent;component=...;end`, `javascript:`, `tel:`), the intents built contain none of those
   strings; every intent has an explicit package from the table.
2. **M2 Resolve check.** Test with a fake PackageManager: if the resolved package differs from the table's, no
   launch and the next tier is tried.
3. **M3 No launch without a key press.** Test: an `ACTION_SEARCH` intent with any query never results in
   `startActivity` to another package.
4. **M4 Profile respect.** Tests: a profile with "Open other apps" off shows no "On your apps" or "Elsewhere" and
   the launcher refuses a direct call; an ordinary profile with adult hidden still shows them, and its TMDB calls
   carry `include_adult=false`.
5. **M5 Bounded TMDB parsing.** Tests: 5 MB body, depth-10,000 JSON, 10,000 providers, 1 MB name: no crash, the
   section shows "Couldn't check where to watch".
6. **M6 Logo source.** Test: a `logo_path` that's absolute, has `..`, a host or a query yields no network call.
7. **M7 Installed apps stay local.** The privacy guard: install a fixture package list, then grep sync records,
   reports, status, logcat and TMDB request URLs for a package name. None.
8. **M8 Cache bounds.** Test: 600 titles cached, 500 remain; byte bound holds; entries older than 24 h refetch.
9. **M9 Manifest.** Test (`aapt dump` or a manifest unit check): no `QUERY_ALL_PACKAGES`; every new `<queries>`
   entry is a `<package>` from the launch table; no new permission.
10. **M10 TMDB id check.** Test: provider items with `tmdb` of `603?x=1`, `603/../1`, `603#a` and a marker
    string make no TMDB request, no cache file and no log line containing them.
11. **M11 Search debounce.** Test: typing 10 characters quickly makes one TMDB call.

## Stated limits

- A sideloaded app using a real app's package name looks like that app. Certificate pinning per app would catch
  it but breaks whenever a store re-signs; not planned.
- Provider data is TMDB's (sourced from JustWatch) and can be wrong or late; "Elsewhere" is a hint, not a promise.
