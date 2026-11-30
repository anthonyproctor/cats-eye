package me.proctor.shieldplayer.game

import me.proctor.shieldplayer.MiniJson

/**
 * Game Companion (1.9): the data side, plain Kotlin so it runs in JVM tests.
 * Live scores come from ESPN's public site API (unofficial, so every field is optional and every parse degrades to
 * "nothing" rather than failing). Betting lines and fantasy come only through the hub (see GameData).
 */
enum class League(val key: String, val path: String, val label: String) {
    NFL("nfl", "football/nfl", "NFL"), NBA("nba", "basketball/nba", "NBA"), NHL("nhl", "hockey/nhl", "NHL"),
    MLB("mlb", "baseball/mlb", "MLB"), NCAAF("ncaaf", "football/college-football", "NCAAF");

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key }
        /** "nfl.den" (the Teams keys) -> NFL. */
        fun ofTeamKey(teamKey: String) = when (teamKey.substringBefore('.')) { "ncaa" -> NCAAF; else -> of(teamKey.substringBefore('.')) }
    }
}

data class GameTeam(
    val id: String, val abbr: String, val name: String, val displayName: String, val location: String,
    val score: String?, val logo: String?, val record: String?,
)

data class Odds(val details: String?, val overUnder: String?, val homeMoneyline: String?, val awayMoneyline: String?, val provider: String?)

data class Game(
    val id: String, val league: League, val startMs: Long?, val name: String, val shortName: String,
    /** "pre", "in" or "post" (ESPN's status.type.state). */
    val state: String, val detail: String, val clock: String?, val period: Int?,
    val home: GameTeam, val away: GameTeam,
    val downDistance: String?, val possession: String?, val lastPlay: String?, val odds: Odds?, val broadcast: String?,
) {
    val live get() = state == "in"
    val final get() = state == "post"
    /** "DEN 7 · PIT 3", or "DEN at PIT" before kickoff. */
    val scoreLine get() = if (state == "pre") "${away.abbr} at ${home.abbr}" else "${away.abbr} ${away.score ?: "0"} · ${home.abbr} ${home.score ?: "0"}"
    /** YYYYMMDD in US Eastern, the date betting tickers use. */
    fun dateCode(): String? = startMs?.let { java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("America/New_York") }.format(java.util.Date(it)) }
}

data class StatLine(val label: String, val away: String, val home: String)
data class Play(val text: String, val clock: String?, val period: Int?, val scoring: Boolean)
data class Summary(val stats: List<StatLine>, val plays: List<Play>, val odds: Odds?)

object GameJson {
    const val MAX_DEPTH = 64

    /** MiniJson with a nesting bound first (a hostile or broken answer can't blow the stack), never throws. */
    fun parseObj(text: String?): Map<*, *>? {
        if (text == null || text.length > 8 * 1024 * 1024) return null
        var depth = 0; var inStr = false; var esc = false
        for (ch in text) {
            if (inStr) { if (esc) esc = false else if (ch == '\\') esc = true else if (ch == '"') inStr = false; continue }
            when (ch) { '"' -> inStr = true; '{', '[' -> if (++depth > MAX_DEPTH) return null; '}', ']' -> depth-- }
        }
        return runCatching { MiniJson.parse(text) as? Map<*, *> }.getOrNull()
    }

    fun m(v: Any?, k: String): Map<*, *>? = (v as? Map<*, *>)?.get(k) as? Map<*, *>
    fun list(v: Any?, k: String, cap: Int = 200): List<Map<*, *>> = ((v as? Map<*, *>)?.get(k) as? List<*>)?.asSequence()?.take(cap)?.filterIsInstance<Map<*, *>>()?.toList().orEmpty()
    fun s(v: Any?, k: String, n: Int = 120): String? = when (val x = (v as? Map<*, *>)?.get(k)) {
        is String -> clean(x, n)
        is Number -> if (x.toDouble() % 1.0 == 0.0) x.toLong().toString() else x.toString()
        is Boolean -> x.toString()
        else -> null
    }?.takeIf { it.isNotBlank() }
    fun i(v: Any?, k: String): Int? = when (val x = (v as? Map<*, *>)?.get(k)) { is Number -> x.toInt(); is String -> x.toIntOrNull(); else -> null }
    /** No control characters (they'd do odd things on screen), bounded. */
    fun clean(s: String, n: Int = 120) = s.replace(Regex("[\\u0000-\\u001f\\u007f-\\u009f]"), " ").trim().take(n)
}

object EspnScores {
    const val SCOREBOARD_CAP = 2 * 1024 * 1024
    const val SUMMARY_CAP = 2 * 1024 * 1024
    fun scoreboardUrl(l: League) = "https://site.api.espn.com/apis/site/v2/sports/${l.path}/scoreboard"
    fun summaryUrl(l: League, id: String): String? = if (id.matches(Regex("[0-9]{1,15}"))) "https://site.api.espn.com/apis/site/v2/sports/${l.path}/summary?event=$id" else null

    /** Team logos only from ESPN's CDN over https (threat check: input limits). */
    fun espnLogo(u: String): Boolean = runCatching { java.net.URI(u) }.getOrNull()?.let { it.scheme == "https" && it.userInfo == null && (it.host == "espncdn.com" || it.host?.endsWith(".espncdn.com") == true) } == true

    fun parseScoreboard(league: League, text: String?): List<Game>? {
        val root = GameJson.parseObj(text) ?: return null
        return GameJson.list(root, "events", 120).mapNotNull { runCatching { event(league, it) }.getOrNull() }
    }

    private fun team(c: Map<*, *>): GameTeam? {
        val t = GameJson.m(c, "team") ?: return null
        val abbr = GameJson.s(t, "abbreviation", 6)?.uppercase() ?: return null
        val rec = GameJson.list(c, "records", 4).firstOrNull()?.let { GameJson.s(it, "summary", 12) }
        return GameTeam(GameJson.s(t, "id", 12) ?: abbr, abbr, GameJson.s(t, "name", 40) ?: GameJson.s(t, "shortDisplayName", 40) ?: abbr,
            GameJson.s(t, "displayName", 60) ?: abbr, GameJson.s(t, "location", 40) ?: "", GameJson.s(c, "score", 6),
            GameJson.s(t, "logo", 300)?.takeIf(::espnLogo), rec)
    }

    private fun event(league: League, e: Map<*, *>): Game? {
        val id = GameJson.s(e, "id", 15)?.takeIf { it.matches(Regex("[0-9]+")) } ?: return null
        val comp = GameJson.list(e, "competitions", 2).firstOrNull() ?: return null
        val cs = GameJson.list(comp, "competitors", 4)
        val home = cs.firstOrNull { GameJson.s(it, "homeAway") == "home" }?.let(::team) ?: return null
        val away = cs.firstOrNull { GameJson.s(it, "homeAway") == "away" }?.let(::team) ?: return null
        val status = GameJson.m(e, "status") ?: GameJson.m(comp, "status")
        val type = GameJson.m(status, "type")
        val sit = GameJson.m(comp, "situation")
        val possId = GameJson.s(sit, "possession", 12)
        val o = GameJson.list(comp, "odds", 4).firstOrNull()
        val start = GameJson.s(e, "date", 30)?.let { d ->
            runCatching { java.time.Instant.parse(if (Regex("T\\d\\d:\\d\\dZ$").containsMatchIn(d)) d.dropLast(1) + ":00Z" else d).toEpochMilli() }.getOrNull()
        }
        return Game(
            id, league, start, GameJson.s(e, "name", 100) ?: "${away.displayName} at ${home.displayName}", GameJson.s(e, "shortName", 30) ?: "${away.abbr} @ ${home.abbr}",
            GameJson.s(type, "state", 8) ?: "pre", GameJson.s(type, "shortDetail", 40) ?: GameJson.s(type, "detail", 40) ?: "",
            GameJson.s(status, "displayClock", 10), GameJson.i(status, "period"), home, away,
            GameJson.s(sit, "downDistanceText", 60) ?: GameJson.s(sit, "shortDownDistanceText", 30),
            listOf(home, away).firstOrNull { possId != null && it.id == possId }?.abbr,
            GameJson.s(GameJson.m(sit, "lastPlay"), "text", 200),
            o?.let { Odds(GameJson.s(it, "details", 30), GameJson.s(it, "overUnder", 10), GameJson.s(GameJson.m(it, "homeTeamOdds"), "moneyLine", 8), GameJson.s(GameJson.m(it, "awayTeamOdds"), "moneyLine", 8), GameJson.s(GameJson.m(it, "provider"), "name", 30)) },
            GameJson.list(comp, "broadcasts", 4).flatMap { b -> ((b["names"] as? List<*>)?.filterIsInstance<String>()).orEmpty() }.firstOrNull()?.let { GameJson.clean(it, 20) },
        )
    }

    /** Team stats side by side, the latest plays first, and the odds (ESPN's pick center). */
    fun parseSummary(text: String?, away: String, home: String): Summary? {
        val root = GameJson.parseObj(text) ?: return null
        val teams = GameJson.list(GameJson.m(root, "boxscore"), "teams", 4)
        fun side(abbr: String, fallback: Int) = teams.firstOrNull { GameJson.s(GameJson.m(it, "team"), "abbreviation", 6)?.uppercase() == abbr } ?: teams.getOrNull(fallback)
        val a = side(away, 0); val h = side(home, 1)
        val hs = GameJson.list(h, "statistics", 60).associateBy { GameJson.s(it, "label", 40) ?: GameJson.s(it, "name", 40) ?: "" }
        val stats = GameJson.list(a, "statistics", 60).mapNotNull { st ->
            val label = GameJson.s(st, "label", 40) ?: GameJson.s(st, "name", 40) ?: return@mapNotNull null
            StatLine(label, GameJson.s(st, "displayValue", 20) ?: "-", GameJson.s(hs[label], "displayValue", 20) ?: "-")
        }.take(24)
        fun play(p: Map<*, *>) = GameJson.s(p, "text", 220)?.let { Play(it, GameJson.s(GameJson.m(p, "clock"), "displayValue", 10), GameJson.i(GameJson.m(p, "period"), "number"), p["scoringPlay"] == true) }
        val drives = GameJson.m(root, "drives")
        val drivePlays = (GameJson.list(drives, "previous", 40) + listOfNotNull(GameJson.m(drives, "current"))).flatMap { GameJson.list(it, "plays", 60) }
        val raw = drivePlays.ifEmpty { GameJson.list(root, "plays", 2000) }
        val plays = raw.takeLast(20).mapNotNull(::play).reversed()
        val pc = GameJson.list(root, "pickcenter", 6).firstOrNull()
        val odds = pc?.let { Odds(GameJson.s(it, "details", 30), GameJson.s(it, "overUnder", 10), GameJson.s(GameJson.m(it, "homeTeamOdds"), "moneyLine", 8), GameJson.s(GameJson.m(it, "awayTeamOdds"), "moneyLine", 8), GameJson.s(GameJson.m(it, "provider"), "name", 30)) }
        return Summary(stats, plays, odds)
    }
}

/** Which game is this channel showing? Channel name first, then the guide title, else ask. */
object GameMatch {
    sealed interface Result {
        data class One(val game: Game) : Result
        data class Pick(val choices: List<Game>) : Result
        data object RedZone : Result
        data object None : Result
    }

    private val hints = listOf(
        Regex("(?i)\\bNFL\\b") to League.NFL, Regex("(?i)\\bNBA\\b") to League.NBA, Regex("(?i)\\bNHL\\b") to League.NHL,
        Regex("(?i)\\bMLB\\b") to League.MLB, Regex("(?i)\\b(NCAAF|CFB|COLLEGE FOOTBALL)\\b") to League.NCAAF,
    )

    fun leagueHint(vararg texts: String?): League? = texts.filterNotNull().firstNotNullOfOrNull { t -> hints.firstOrNull { it.first.containsMatchIn(t.take(200)) }?.second }

    fun isRedZone(channel: String) = Regex("(?i)\\bred\\s?zone\\b").containsMatchIn(channel.take(200))

    /** Plain word-bounded contains (no regex built from data); text is cut to 200 characters first. */
    private fun words(text: String, w: String): Boolean {
        if (w.length < 3) return false
        val t = text.take(200)
        var from = 0
        while (true) {
            val i = t.indexOf(w, from, ignoreCase = true)
            if (i < 0) return false
            val before = i == 0 || !t[i - 1].isLetterOrDigit()
            val after = i + w.length >= t.length || !t[i + w.length].isLetterOrDigit()
            if (before && after) return true
            from = i + 1
        }
    }

    /** The team's full name, its nickname, or (college only) the school; abbreviations only in "DEN @ PIT" form. */
    fun mentions(text: String, t: GameTeam, league: League): Boolean =
        words(text, t.displayName) || words(text, t.name) || (league == League.NCAAF && t.location.length >= 4 && words(text, t.location))

    private fun abbrPair(text: String): Pair<String, String>? =
        Regex("\\b([A-Z]{2,4})\\s*(?:@|at|vs\\.?|v)\\s*([A-Z]{2,4})\\b").find(text.take(200))?.let { it.groupValues[1] to it.groupValues[2] }

    fun match(channelName: String, guideTitle: String?, games: List<Game>, category: String? = null): Result {
        if (isRedZone(channelName)) return Result.RedZone
        val hint = leagueHint(channelName, category, guideTitle)
        val pool = if (hint != null) games.filter { it.league == hint } else games
        if (pool.isEmpty()) return Result.None
        fun best(hits: List<Game>) = hits.singleOrNull() ?: hits.filter { it.live }.singleOrNull()
        val byChannel = pool.filter { mentions(channelName, it.home, it.league) || mentions(channelName, it.away, it.league) }
        best(byChannel)?.let { return Result.One(it) }
        if (!guideTitle.isNullOrBlank()) {
            val both = pool.filter { mentions(guideTitle, it.home, it.league) && mentions(guideTitle, it.away, it.league) }
            best(both)?.let { return Result.One(it) }
            abbrPair(guideTitle)?.let { (x, y) -> pool.filter { setOf(it.home.abbr, it.away.abbr) == setOf(x, y) }.singleOrNull()?.let { return Result.One(it) } }
            val one = pool.filter { mentions(guideTitle, it.home, it.league) || mentions(guideTitle, it.away, it.league) }
            best(one)?.let { return Result.One(it) }
        }
        val choices = byChannel.ifEmpty { pool.filter { !it.final } }.sortedWith(compareBy<Game>({ !it.live }, { it.startMs ?: Long.MAX_VALUE })).take(16)
        return if (choices.isEmpty()) Result.None else Result.Pick(choices)
    }

    /** For Your Teams on Home: this team's game today (live first, then next to start, then a finished one). */
    fun forTeam(teamWords: List<String>, abbr: String?, games: List<Game>): Game? {
        val mine = games.filter { g -> listOf(g.home, g.away).any { t -> (abbr != null && t.abbr.equals(abbr, true)) || teamWords.any { w -> t.name.equals(w, true) || t.displayName.endsWith(" $w", true) } } }
        return mine.firstOrNull { it.live } ?: mine.filter { it.state == "pre" }.minByOrNull { it.startMs ?: Long.MAX_VALUE } ?: mine.lastOrNull { it.final }
    }
}

/**
 * Spoiler delay: streams run 30 to 60 s behind live, so the panel shows what ESPN said [delayMs] ago.
 * Bounded by count and age; nothing old enough yet means "nothing to show yet", never something ahead.
 */
class SpoilerBuffer<T>(private val maxItems: Int = 48, private val maxAgeMs: Long = 4 * 60_000L) {
    private val items = ArrayDeque<Pair<Long, T>>()
    @Synchronized fun add(at: Long, v: T) {
        if (items.isNotEmpty() && items.last().first > at) return
        items.addLast(at to v)
        while (items.size > maxItems || (items.size > 1 && at - items.first().first > maxAgeMs && items[1].first <= at - maxAgeMs)) items.removeFirst()
    }
    @Synchronized fun view(now: Long, delayMs: Long): T? = items.lastOrNull { it.first <= now - delayMs }?.second
    @Synchronized fun size() = items.size
    @Synchronized fun newest(): T? = items.lastOrNull()?.second
}

/** A small LRU with both a count and a byte budget (periodic-work rule 7). */
class BoundedCache<K, V>(private val maxCount: Int, private val maxBytes: Long) {
    private class Entry<V>(val value: V, val bytes: Long, val at: Long)
    private val map = LinkedHashMap<K, Entry<V>>(16, 0.75f, true)
    var bytes = 0L; private set
    @Synchronized fun put(k: K, v: V, size: Long, at: Long) {
        map.remove(k)?.let { bytes -= it.bytes }
        if (size > maxBytes) return
        map[k] = Entry(v, size, at); bytes += size
        val it = map.entries.iterator()
        while ((map.size > maxCount || bytes > maxBytes) && it.hasNext()) { val e = it.next(); bytes -= e.value.bytes; it.remove() }
    }
    @Synchronized fun get(k: K): Pair<V, Long>? = map[k]?.let { it.value to it.at }
    @Synchronized fun size() = map.size
    @Synchronized fun clearAll() { map.clear(); bytes = 0 }
}

/** Exponential backoff to 10 minutes when ESPN or the hub is down (periodic-work rule 5). */
class Backoff(private val baseMs: Long = 15_000, private val maxMs: Long = 10 * 60_000L) {
    private var fails = 0
    private var until = 0L
    @Synchronized fun ready(now: Long) = now >= until
    @Synchronized fun failed(now: Long) { fails++; until = now + minOf(maxMs, baseMs shl minOf(fails - 1, 10)) }
    @Synchronized fun ok() { fails = 0; until = 0 }
    @Synchronized fun waitMs(now: Long) = maxOf(0, until - now)
}

/** Settings > Game Companion: when the chip or panel shows up on its own. */
enum class CompanionMode(val label: String) {
    OFF("Off"), CHIP("Score chip only"), MY_TEAMS("Always for my teams"), ANY_SPORTS("Always for any sports");

    companion object { val DEFAULT = CHIP }
}

object CompanionRules {
    /** "Which game?" (or RedZone's list) is up and nothing else owns the D-pad: it takes focus as it opens, so Down
     *  picks a game instead of changing the channel (1.13 QA, 59 and 63). */
    fun pickerTakesFocus(open: Boolean, hasGame: Boolean, choices: Int, redZone: Boolean, blocked: Boolean): Boolean =
        open && !blocked && choices > 0 && (!hasGame || redZone)

    /** Focus stays in the panel: Up, Down and Right never leave it; Left (handled by the panel) goes back to the video. */
    fun panelKeepsFocus(direction: String): Boolean = direction == "Up" || direction == "Down" || direction == "Right"

    /** What happens on tune for a matched game. [mine] = one of his teams is playing; [perGame] = his Hold OK toggle for this game. */
    fun onTune(mode: CompanionMode, mine: Boolean, perGame: Boolean?): Pair<Boolean, Boolean> { // (show chip, open panel)
        if (perGame == false) return false to false
        if (perGame == true) return true to true
        return when (mode) {
            CompanionMode.OFF -> false to false
            CompanionMode.CHIP -> true to false
            CompanionMode.MY_TEAMS -> true to mine
            CompanionMode.ANY_SPORTS -> true to true
        }
    }

    const val DEFAULT_DELAY_S = 30
    const val MAX_DELAY_S = 120
    const val STEP_S = 10
    fun slower(s: Int) = minOf(MAX_DELAY_S, s + STEP_S)
    fun faster(s: Int) = maxOf(0, s - STEP_S)
    /** The panel closes itself a few minutes after FINAL. */
    const val CLOSE_AFTER_FINAL_MS = 3 * 60_000L
    /** Refresh pace: 15 s while live and the panel is open, 30 s for the chip or Home, 5 min when nothing is live. */
    fun refreshMs(live: Boolean, panelOpen: Boolean) = when { !live -> 5 * 60_000L; panelOpen -> 15_000L; else -> 30_000L }
}

/** Game Companion labels (1.13 QA). Pure so they're tested in CompanionLayoutTest. */
object CompanionText {
    /** ESPN's one-line odds: hockey calls its line the puck line. */
    fun lineLabel(league: League) = if (league == League.NHL) "Puck line" else "Spread"
    /** "VAN at BOS  ·  7:00 PM", without a dangling dot when ESPN sends no detail. */
    fun pickerLabel(g: Game) = "${g.away.abbr} at ${g.home.abbr}" + g.detail.trim().takeIf { it.isNotEmpty() }?.let { "  ·  $it" }.orEmpty()
    /** The spoiler-delay buttons, short enough for the panel (the line above them says what they do). */
    const val SLOWER = "Ahead? Slower"
    const val FASTER = "Behind? Faster"
}

/** Where the Game Companion panel sits, so the player's own overlays keep out of it (1.13 QA). */
object CompanionLayout {
    /** The panel takes the right quarter (spec.md). */
    const val PANEL_FRACTION = 0.25f
    /** Width left for the info bar, clock, error card and badges while the panel is open. */
    fun overlayFraction(open: Boolean) = if (open) 1f - PANEL_FRACTION else 1f
    /** Bottom of the player's clock panel (24 dp inset plus the panel itself). */
    const val CLOCK_BOTTOM_DP = 90
    /** The score chip sits below the clock, never on it. */
    const val CHIP_TOP_DP = 104
}
