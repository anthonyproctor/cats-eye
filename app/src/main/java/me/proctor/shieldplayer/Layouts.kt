package me.proctor.shieldplayer

import me.proctor.shieldplayer.sync.Json

/**
 * How Home is arranged: LOOK (the profile's Look: Cinematic, Clean pills or Library rail, see Looks.kt) or GUIDE
 * (Guide as Home). 1.17 cuts: the classic layouts (Glass, Cinema, Hub, Classic) are gone; a stored one is migrated
 * to Cinematic with its default accent (Looks.resolveLayout, [REMOVED]).
 */
enum class LayoutStyle(val label: String, val blurb: String) {
    LOOK("Look", "Home in the profile's Look"),
    GUIDE("Guide", "Opens into the TV guide with a small video area");

    companion object {
        /** Stored names of the cut classic layouts (old records and setup files may still carry them). */
        val REMOVED = setOf("GLASS", "CINEMA", "HUB", "CLASSIC")
        fun parse(s: String?) = entries.firstOrNull { it.name.equals(s, true) } ?: LOOK
        fun parseOrNull(s: String?) = entries.firstOrNull { it.name.equals(s, true) }
    }
}

/** View options, remembered per screen and per profile. */
data class ViewOptions(
    val mode: String = "rows",        // rows | grid | list
    val size: String = "M",           // S | M | L
    val art: String = "poster",       // poster | wide
    val density: String = "comfortable", // comfortable | compact
    val info: Boolean = true,         // the info panel (billboard)
    val sort: String = "default",     // default | newest | az | rating | recent
) {
    val scale get() = when (size) { "S" -> 0.8f; "L" -> 1.25f; else -> 1f }
    /**
     * 1.47: which options do something in this view, so the View panel never lists one that doesn't. Rows are drawn by the
     * Look (their art and spacing with them), and a page with its hero has no info panel. A list has no cards to size.
     */
    fun offers(live: Boolean, hero: Boolean): Set<String> = buildSet {
        if (mode != "list") add("size")
        if (mode == "grid" && !live) add("art")
        if (mode != "rows") add("density")
        if (mode != "rows" || !hero) add("info")
    }
    fun toJson() = Json.obj("mode" to mode, "size" to size, "art" to art, "density" to density, "info" to info, "sort" to sort)

    companion object {
        val MODES = listOf("rows", "grid", "list"); val SIZES = listOf("S", "M", "L"); val ARTS = listOf("poster", "wide")
        val DENSITIES = listOf("comfortable", "compact"); val SORTS = listOf("default", "newest", "az", "rating", "recent")
        /** Channels have no date and no rating. */
        fun sorts(live: Boolean) = if (live) SORTS - setOf("newest", "rating") else SORTS
        fun parse(json: String?): ViewOptions {
            val m = Json.parseObj(json) ?: return ViewOptions()
            fun pick(k: String, allowed: List<String>, d: String) = Json.s(m, k)?.takeIf { it in allowed } ?: d
            return ViewOptions(pick("mode", MODES, "rows"), pick("size", SIZES, "M"), pick("art", ARTS, "poster"),
                pick("density", DENSITIES, "comfortable"), m["info"] as? Boolean ?: true, pick("sort", SORTS, "default"))
        }
    }
}

/** Sorting a row's items by the View option. [recent] is the last-watched time when known. */
fun <T> sortItems(items: List<T>, sort: String, title: (T) -> String, added: (T) -> Long, rating: (T) -> Double?, recent: (T) -> Long?): List<T> = when (sort) {
    "newest" -> items.sortedByDescending(added)
    "az" -> items.sortedBy { title(it).lowercase() }
    "rating" -> items.sortedByDescending { rating(it) ?: -1.0 }
    "recent" -> items.sortedByDescending { recent(it) ?: 0L }
    else -> items
}

/**
 * The default Home: TV shows first, movies second, sports only when relevant. At most [MAX] rows; empty rows hide.
 * Your Teams is only filled when one of the teams is live or starts within the hour, and it sits after Continue
 * Watching. There is no game-day reshuffle and no league rows.
 */
object HomePlan {
    const val MAX = 9
    val DEFAULT_ORDER = listOf("featured", "continue", "teams", "new_episodes", "my_shows", "because", "my_movies",
        "recent_shows", "recent_movies", "top_rated", "genre", "favorites")
    val NAMES = mapOf("featured" to "Featured", "continue" to "Continue Watching", "teams" to "Your Teams (only when a game is on or soon)",
        "new_episodes" to "New Episodes", "my_shows" to "My Shows", "because" to "Because You Watched", "my_movies" to "My Movies",
        "recent_shows" to "Recently Updated Shows", "recent_movies" to "Recently Added Movies", "top_rated" to "Top Rated",
        "genre" to "Genre of the day", "favorites" to "Favorite Channels")
    /** 1.22.2 took these off Home (genres stay on Movies and Shows, channels on Live). One a profile had pinned stays. */
    val OFF_HOME = setOf("new_episodes", "because", "top_rated", "genre", "favorites")

    /** Every row in the profile's order: the saved ones, then the ones it never placed. */
    fun fullOrder(saved: List<CustomSetup.Row>?): List<CustomSetup.Row> =
        saved.orEmpty() + DEFAULT_ORDER.filter { id -> saved.orEmpty().none { it.id == id } }.map { CustomSetup.Row(it, true) }

    /** 1.48: the rows Settings lists: only ones that can be on Home. A pinned row shows whatever its Hide says, so it counts as shown. */
    fun settingsRows(all: List<CustomSetup.Row>, pinned: Set<String>): List<CustomSetup.Row> =
        all.filter { it.id !in OFF_HOME || it.id in pinned }.map { if (it.id in pinned) it.copy(visible = true) else it }

    /** [id] goes above the row listed before it; rows Settings doesn't list keep their place in the record. */
    fun moveUp(all: List<CustomSetup.Row>, id: String, pinned: Set<String>): List<CustomSetup.Row> {
        val listed = settingsRows(all, pinned).map { it.id }
        val above = listed.getOrNull(listed.indexOf(id) - 1) ?: return all
        val row = all.firstOrNull { it.id == id } ?: return all
        return all.filter { it !== row }.toMutableList().apply { add(indexOfFirst { it.id == above }, row) }
    }

    /** Older setup files may name rows that were renamed. */
    private val aliases = mapOf("recent" to "recent_shows")

    /** [available]: rows with something in them. [order]/[hidden]: the viewer's settings (or the custom setup file). */
    fun plan(available: Set<String>, order: List<String> = DEFAULT_ORDER, hidden: Set<String> = emptySet(), custom: List<String> = emptyList()): List<String> {
        val o = order.map { aliases[it] ?: it }.filter { it in DEFAULT_ORDER || it in custom }.distinct()
        val full = o + DEFAULT_ORDER.filter { it !in o } + custom.filter { it !in o }
        // Your Teams never goes above Continue Watching, even in a custom order.
        val fixed = if ("teams" in full && "continue" in full && full.indexOf("teams") < full.indexOf("continue"))
            full.filter { it != "teams" }.let { l -> l.toMutableList().apply { add(l.indexOf("continue") + 1, "teams") } } else full
        return fixed.filter { it in available && it !in hidden }.take(MAX)
    }

    /** One genre a day, rotating through the genres the catalog has. */
    fun genreOfTheDay(genres: List<String>, epochDay: Long): String? = genres.sorted().takeIf { it.isNotEmpty() }?.let { it[(epochDay % it.size).toInt()] }

    /**
     * The featured spot: one of their teams playing right now (live only, never "upcoming"), else the next episode of the
     * show in progress, else a new episode of a followed show, else a top-rated or new movie.
     */
    enum class Featured { GAME, NEXT_EPISODE, NEW_EPISODE, NEW_MOVIE, NONE }
    fun featured(teamLive: Boolean, showInProgress: Boolean, newEpisode: Boolean, movie: Boolean) = when {
        teamLive -> Featured.GAME; showInProgress -> Featured.NEXT_EPISODE; newEpisode -> Featured.NEW_EPISODE; movie -> Featured.NEW_MOVIE; else -> Featured.NONE
    }
}

/** Finding their teams' games in the guide: by team nickname or city in the programme title, word-bounded. */
object TeamMatch {
    private val names = mapOf(
        "nfl.den" to listOf("Broncos"), "nba.den" to listOf("Nuggets"), "nhl.col" to listOf("Avalanche", "Avs"), "nfl.gb" to listOf("Packers"),
        "nba.mil" to listOf("Bucks"), "mlb.mil" to listOf("Brewers"), "ncaa.wis" to listOf("Badgers", "Wisconsin"),
    )

    fun words(key: String, display: String?): List<String> = names[key] ?: listOfNotNull(display?.substringBefore(" (")?.substringAfterLast(' '))

    /** True when the programme title mentions the team (whole words, any case). */
    // 1.43: the plain look first; compiling the pattern for every title of a big list was most of a slow channel lookup.
    fun mentions(title: String, teamWords: List<String>) = teamWords.any { w -> title.contains(w, ignoreCase = true) && Regex("""(?i)(^|[^a-z])${Regex.escape(w)}([^a-z]|$)""").containsMatchIn(title) }

    /** Words above that are a place as well: alone they say nothing about a team ("Good Day Wisconsin"). */
    private val places = setOf("Wisconsin")
    /** What shows about a team are called. */
    private val coverage = Regex("""(?i)\b(pre-?game|post-?game|halftime|kick-?off|countdown|warm-?up|daily|weekly|tonight|today|live|report|insiders?|inside|talk|huddle|xtra|extra|access|recap|preview|review|training camp|press conference|game ?day|primetime|playbook)\b""")
    private val children = Regex("""(?i)\b(kids?|kinder|children'?s?|enfants?|enfance|jeunesse|infantil|junior|jr|cartoons?|nick|nickelodeon|disney|boomerang|gulli|tiji|piwi|teletoon|baby)\b""")
    /** What a guide files something under when it surely isn't about a team. (Not news, talk or documentaries: teams have those.) */
    private val elsewhere = Regex("""(?i)\b(drama|movies?|films?|sitcoms?|comedy|cooking|food|animat\w+|anime|soap|musical|mystery|fantasy|sci-?fi|science fiction|horror|romance)\b""")
    private val sportsSection = Regex("""(?i)\bsports?\b""")
    private val unrelated = Regex("""(?i)\b(dancing with the stars|chicken nuggets|magic school bus|wild kratts|shark tank)\b""")

    /**
     * 1.51: the programme is the team's: their game, or a show about them. [mentions] alone took "Team Nuggets", a French children's show, for Denver's, and "Good Day
     * Wisconsin" for the Badgers. **Losing a real game is worse than an odd extra,** so on an ordinary channel the nickname is enough, however it's written
     * ("Broncos/Chiefs", "Boston Red Sox", "Nuggets"), unless it's plainly something else: the guide says a drama or a film, or an unknown word stands right before it
     * ("Team Nuggets", but not in a sports section). A place needs a game, or a sport in the title. On a children's channel only a game counts: by the title, the guide, or the scoreboard ([onBoard]).
     */
    fun theirs(title: String, teamWords: List<String>, guideCategory: String?, section: String?, channel: String, onBoard: () -> Boolean = { false }): Boolean {
        if (!mentions(title, teamWords)) return false
        val sport = SportsDetect.programmeTag(title, null) != null || SportsDetect.leagueByTeams(title) != null
        val filed = SportsDetect.epgIsSports(guideCategory)
        if (listOfNotNull(channel, section, guideCategory).any { children.containsMatchIn(it) }) return sport || filed && SportsDetect.namesTeams(title) || onBoard()
        val game = SportsDetect.isEvent(title, null)
        if (!mentions(title, teamWords.filter { it !in places })) return sport || game && !SportsDetect.isNewsOrTalk(title) || onBoard()
        if (sport || game || filed || coverage.containsMatchIn(title)) return true
        if (unrelated.containsMatchIn(title) || guideCategory != null && elsewhere.containsMatchIn(guideCategory)) return onBoard()
        return section != null && sportsSection.containsMatchIn(section) || !SportsDetect.oddWordBefore(title, teamWords) || onBoard()
    }

    /**
     * 1.26.1 (garage 12/6: four CBC Atlantic stations showed "MIA 10 · DEN 41 LIVE" in Your Teams while airing news; the
     * provider's guide listed the game on them). With US channels preferred ([isUs] not null), a team whose game is on
     * a US channel keeps only its US channels; a team found only abroad keeps those, so a game is never lost.
     */
    fun <T> preferUs(items: List<T>, teamOf: (T) -> String?, isUs: ((T) -> Boolean)?): List<T> {
        if (isUs == null) return items
        val onUs = items.filter(isUs).mapNotNull(teamOf).toSet()
        return items.filter { isUs(it) || teamOf(it) !in onUs }
    }
}

/**
 * The custom setup file: a JSON file you can write by hand (or ask Claude to write), import on the setup page,
 * and share. Everything is optional. Validation gives friendly errors instead of failing silently.
 */
object CustomSetup {
    data class Row(val id: String, val visible: Boolean)
    data class CustomRow(val id: String, val title: String, val type: String, val match: String)
    data class Config(
        val layout: LayoutStyle?, val rows: List<Row>, val customRows: List<CustomRow>, val hiddenCategories: List<String>,
        val accent: Long?, val rightKey: String?, val upDownKeys: String?,
    )

    data class Result(val config: Config?, val errors: List<String>)

    /** Problems that stop a file from being applied (unknown settings are only notes). */
    fun blocking(errors: List<String>) = errors.filterNot { it.startsWith("Unknown setting") || it.startsWith("Note:") }

    fun parse(text: String): Result {
        val errors = ArrayList<String>()
        val m = runCatching { MiniJson.parse(text) as? Map<*, *> }.getOrNull()
            ?: return Result(null, listOf("This isn't valid JSON. Check for a missing comma or quote. Tip: paste it into a JSON checker."))
        val v = (m["version"] as? Number)?.toInt()
        if (v != null && v != 1) errors += "\"version\" should be 1 (this file says $v)."
        val known = setOf("version", "layout", "home", "custom_rows", "hidden_categories", "colors", "remote", "name", "notes")
        m.keys.map { it.toString() }.filter { it !in known }.forEach { errors += "Unknown setting \"$it\" (ignored). Known: ${known.sorted().joinToString(", ")}." }
        val layout = Json.s(m, "layout")?.let { l -> LayoutStyle.entries.firstOrNull { it.name.equals(l, true) } ?: if (l.uppercase() in LayoutStyle.REMOVED) {
            errors += "Note: the \"$l\" layout was removed in 1.17; this file uses the Look (Cinematic by default)."; LayoutStyle.LOOK } else run { errors += "\"layout\" must be one of ${LayoutStyle.entries.joinToString { it.name.lowercase() }} (got \"$l\")."; null } }
        val rows = ArrayList<Row>()
        (m["home"] as? List<*>)?.forEachIndexed { i, r ->
            when (r) {
                is String -> rows += Row(r, true)
                is Map<*, *> -> Json.s(r, "row")?.let { rows += Row(it, r["visible"] as? Boolean ?: true) } ?: run { errors += "home[$i] needs a \"row\" name." }
                else -> errors += "home[$i] should be a row name like \"continue\" or {\"row\": \"teams\", \"visible\": false}."
            }
        } ?: m["home"]?.let { errors += "\"home\" should be a list of rows." }
        val custom = ArrayList<CustomRow>()
        (m["custom_rows"] as? List<*>)?.forEachIndexed { i, r ->
            val o = r as? Map<*, *>
            val title = Json.s(o, "title"); val match = Json.s(o, "match"); val type = Json.s(o, "type") ?: "channels"
            when {
                o == null || title.isNullOrBlank() -> errors += "custom_rows[$i] needs a \"title\"."
                match.isNullOrBlank() -> errors += "custom_rows[$i] (\"$title\") needs a \"match\", like \"Avs|Nuggets\"."
                type !in setOf("channels", "movies", "shows") -> errors += "custom_rows[$i] \"type\" must be channels, movies or shows."
                runCatching { Regex(match) }.isFailure -> errors += "custom_rows[$i] \"match\" isn't a valid pattern: $match"
                else -> custom += CustomRow("custom:${i}", title, type, match)
            }
        }
        val known2 = HomePlan.DEFAULT_ORDER.toSet() + custom.map { it.id } + custom.map { it.title }
        rows.filter { it.id !in known2 }.forEach { errors += "Unknown home row \"${it.id}\". Rows: ${HomePlan.DEFAULT_ORDER.joinToString(", ")}, or a custom row's title." }
        val hidden = (m["hidden_categories"] as? List<*>)?.mapNotNull { it as? String }.orEmpty()
        val accent = (m["colors"] as? Map<*, *>)?.let { c -> Json.s(c, "accent")?.let { hex ->
            Regex("#?([0-9a-fA-F]{6})").matchEntire(hex.trim())?.groupValues?.get(1)?.toLong(16)?.or(0xFF000000)
                ?: run { errors += "colors.accent should look like \"#FFB020\"."; null }
        } }
        val remote = m["remote"] as? Map<*, *>
        val right = Json.s(remote, "right")?.let { r -> r.takeIf { it in setOf("last_channel", "info") } ?: run { errors += "remote.right must be \"last_channel\" or \"info\"."; null } }
        val updown = Json.s(remote, "up_down")?.let { r -> r.takeIf { it in setOf("zap", "zap_reversed") } ?: run { errors += "remote.up_down must be \"zap\" or \"zap_reversed\"."; null } }
        val resolvedRows = rows.map { r -> custom.firstOrNull { it.title == r.id }?.let { Row(it.id, r.visible) } ?: r }
        return Result(Config(layout, resolvedRows, custom, hidden, accent, right, updown), errors)
    }

    fun export(c: Config): String = Json.obj(
        "version" to 1, "layout" to c.layout?.name?.lowercase(),
        "home" to c.rows.map { if (it.visible) it.id else mapOf("row" to it.id, "visible" to false) },
        "custom_rows" to c.customRows.map { mapOf("title" to it.title, "type" to it.type, "match" to it.match) },
        "hidden_categories" to c.hiddenCategories,
        "colors" to (c.accent?.let { mapOf("accent" to "#%06X".format(it and 0xFFFFFF)) } ?: emptyMap<String, String>()),
        "remote" to listOfNotNull(c.rightKey?.let { "right" to it }, c.upDownKeys?.let { "up_down" to it }).toMap(),
    )
}
