# The custom setup file

One small JSON file that sets how Cats Eye looks and behaves for one profile. Load it on the setup page
(Settings > Hub and sync > Open setup page on a laptop > **Custom setup file**), then **Validate and apply**.
**Export current** downloads what the profile uses now, so you can edit it and load it back, or copy it to another profile.

Every setting is optional. Anything the app doesn't understand is reported in plain words and skipped; a file
that isn't valid JSON is rejected without changing anything.

## Example

```json
{
  "version": 1,
  "name": "Game day setup",
  "layout": "look",
  "home": [
    "featured",
    "teams",
    "Colorado sports",
    "continue",
    "new_episodes",
    { "row": "top_rated", "visible": false }
  ],
  "custom_rows": [
    { "title": "Colorado sports", "type": "channels", "match": "Avs|Avalanche|Nuggets|Broncos" },
    { "title": "Star Trek", "type": "shows", "match": "star trek" }
  ],
  "hidden_categories": ["FR | Cinema", "24/7 Cartoons"],
  "colors": { "accent": "#FFB020" },
  "remote": { "right": "info", "up_down": "zap" }
}
```

## Settings

| Setting | What it does | Values |
|---|---|---|
| `version` | File format | `1` |
| `name`, `notes` | Your own labels; ignored by the app | any text |
| `layout` | How Home opens for this profile: `look` is Home in the profile's Look (Cinematic, Clean pills or Library rail, picked in Settings), `guide` opens into the TV guide with a small video area. The old `glass`, `cinema`, `hub` and `classic` were removed in 1.17; a file that still has one gets a note and uses `look`. | `look` (default), `guide` |
| `home` | Home rows, top to bottom. A row name, a custom row's title, or `{"row": "...", "visible": false}` to hide it. Rows you leave out keep their usual place after yours. At most 9 rows show, and empty rows always hide. | see the row list below |
| `custom_rows` | Your own rows. `title` is what shows on screen; `type` is `channels`, `movies` or `shows`; `match` is a pattern checked against the name, any case. `|` means "or". | |
| `hidden_categories` | Provider categories to hide everywhere (guide, search, Home, Live). Exact category names, any case. Added to the profile's Lineup settings. | list of names |
| `colors.accent` | Highlight color | `"#RRGGBB"` |
| `remote.right` | What Right does while watching live TV | `last_channel` (default), `info` |
| `remote.up_down` | Up and Down while watching | `zap` (default: Up = next channel), `zap_reversed` |

### Home row names

`featured`, `continue`, `teams`, `new_episodes`, `my_shows`, `because`, `my_movies`, `recent_shows`,
`recent_movies`, `top_rated`, `genre`, `favorites`

The default order is TV shows first, then movies, then everything else. Sports only show up when relevant.

- `featured`: one of your teams playing right now (live only), else the next episode of the show you're watching,
  else a new episode of a show you follow, else a top-rated or new movie.
- `teams`: Your Teams. Only appears when one of your teams is live or starts within about an hour, and it never
  goes above Continue Watching, whatever order your file uses. There are no league rows on Home.
- `because`: "Because You Watched", from the last show you watched (or the last movie if you haven't watched a show).
- `favorites`: Favorite Channels, low on the page by default. Hide it with `{"row": "favorites", "visible": false}`.
- `genre`: one genre row a day, rotating.

## Asking Claude to write one

Paste this into Claude, change the wishes, and paste the answer into the setup page:

> Write a Cats Eye custom setup file (JSON, version 1). The format: `layout` is look or guide.
> `home` is an ordered list of row names from: featured, continue, teams, new_episodes,
> my_shows, because, my_movies, recent_shows, recent_movies, top_rated, genre, favorites, or a custom row's title, or
> {"row": name, "visible": false} to hide one. `custom_rows` is a list of {title, type (channels, movies or
> shows), match (a case-insensitive pattern, use | for "or")}. `hidden_categories` is a list of exact provider
> category names. `colors.accent` is "#RRGGBB". `remote.right` is last_channel or info; `remote.up_down` is
> zap or zap_reversed. Only output the JSON.
>
> What I want: Home in my Look; shows before movies; a row of Colorado sports channels (Avalanche,
> Nuggets, Broncos); hide Top Rated; hide the French categories "FR | Cinema" and "FR | Sport"; a gold accent.

## Friendly errors you might see

- "This isn't valid JSON..." : a missing comma, quote or bracket. Nothing was changed.
- "Unknown home row ..." : a typo in a row name; the list of valid names follows.
- "custom_rows[1] needs a "match"" : the second custom row (counting from 0) has no pattern.
- "colors.accent should look like "#FFB020"" : use six hex digits.
