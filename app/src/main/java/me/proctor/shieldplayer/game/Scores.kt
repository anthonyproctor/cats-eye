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

    /** "football", "basketball": the sport both the pros and the colleges play. */
    val sport get() = path.substringBefore('/')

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
data class Summary(val stats: List<StatLine>, val plays: List<Play>, val odds: Odds?, val full: FullSummary? = null)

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
    fun scoreboardUrl(l: League, date: String? = null) = "https://site.api.espn.com/apis/site/v2/sports/${l.path}/scoreboard" +
        (date?.takeIf { it.matches(Regex("[0-9]{8}")) }?.let { "?dates=$it" } ?: "")

    /**
     * stadium (living-room test, 1.16.3: 49ers at Cowboys was missing, only tomorrow's CAR at TB offered): after midnight
     * US Eastern, ESPN's default scoreboard is already the new day, so a late game still on is only on yesterday's.
     * Until 6 AM Eastern this is yesterday's date (yyyyMMdd), to fetch and merge; else null.
     */
    fun lateNightYesterday(nowMs: Long): String? {
        val et = java.time.Instant.ofEpochMilli(nowMs).atZone(java.time.ZoneId.of("America/New_York"))
        return if (et.hour < 6) et.toLocalDate().minusDays(1).format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE) else null
    }
    fun summaryUrl(l: League, id: String): String? = if (id.matches(Regex("[0-9]{1,15}"))) "https://site.api.espn.com/apis/site/v2/sports/${l.path}/summary?event=$id" else null

    /** Team logos only from ESPN's CDN over https (threat check: input limits). */
    fun espnLogo(u: String): Boolean = runCatching { java.net.URI(u) }.getOrNull()?.let { it.scheme == "https" && it.userInfo == null && it.port == -1 && it.host == LOGO_HOST } == true

    /** Review N6: logos come from ESPN's one image host (SECURITY.md), nothing wider. */
    const val LOGO_HOST = "a.espncdn.com"

    /**
     * Review S4: ESPN's team logos run to 4096 px (the Jets), past the image loader's 8 MP rule, so the card fell back
     * to "NYJ". Every logo goes through ESPN's resizer at 96 x 96 instead. Only a plain image path on [LOGO_HOST]
     * (letters, digits, / _ . -, ending .png or .jpg, no "..") is passed on; anything else is no logo.
     */
    fun logo(u: String?, px: Int = 96): String? {
        if (u.isNullOrBlank() || !espnLogo(u)) return null
        val uri = runCatching { java.net.URI(u) }.getOrNull() ?: return null
        val path = uri.rawPath ?: return null
        // Review 1.32: no "//" anywhere in the path (the resizer could read "//evil.example/x.png" as another host).
        if (uri.rawQuery != null || uri.rawFragment != null || ".." in path || "//" in path || !Regex("/[A-Za-z0-9/_.-]{1,200}\\.(png|jpg)").matches(path)) return null
        if (path.startsWith("/combiner/")) return null
        return "https://$LOGO_HOST/combiner/i?img=$path&w=$px&h=$px"
    }

    /**
     * 1.32: a player's headshot through the same resizer and checks as [logo], square-cropped (ESPN's headshots are
     * 600 x 436) so it fills a circle. Null for anything [logo] refuses, and (review 1.32) for any path but a headshot's
     * own shape, the Game Companion's rule ([HEADSHOT_PATH], FullCompanion.headshot).
     */
    fun headshot(u: String?, px: Int = 96): String? {
        val path = u?.let { runCatching { java.net.URI(it).rawPath }.getOrNull() } ?: return null
        if (!HEADSHOT_PATH.matches(path)) return null
        return logo(u, px)?.let { "$it&scale=crop" }
    }

    /** A headshot's path on ESPN's image host: league folder, then the numeric athlete id. */
    val HEADSHOT_PATH = Regex("/i/headshots/[a-z-]{2,20}/players/full/[0-9]{1,12}\\.png")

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
            logo(GameJson.s(t, "logo", 300)), rec)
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
    /** [league] set: also the Full view's sections (stadium), from the same answer. */
    fun parseSummary(text: String?, away: String, home: String, league: League? = null): Summary? {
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
        return Summary(stats, plays, odds, league?.let { FullParse.parse(root, it, away, home) })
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
    fun words(text: String, w: String): Boolean {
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

    fun abbrPair(text: String): Pair<String, String>? =
        Regex("\\b([A-Z]{2,4})\\s*(?:@|at|vs\\.?|v)\\s*([A-Z]{2,4})\\b").find(text.take(200))?.let { it.groupValues[1] to it.groupValues[2] }

    /** Live, or starting or started near [nowMs] (6 h before to 3 h after): never tomorrow's game (living-room test #4). */
    fun near(g: Game, nowMs: Long): Boolean = g.live || g.startMs == null || (g.startMs in (nowMs - 6 * 3600_000L)..(nowMs + 3 * 3600_000L))

    /**
     * Channel name, then the guide title by both teams inside the game's time window (the same matcher Sports Now
     * groups games with, [me.proctor.shieldplayer.GameGroups.gameFor]), then abbreviations, then one team; else ask,
     * offering only games near now, live first. Without [nowMs] every game is a candidate (tests of the old rules).
     */
    fun match(channelName: String, guideTitle: String?, games: List<Game>, category: String? = null, nowMs: Long? = null): Result {
        if (isRedZone(channelName)) return Result.RedZone
        val name = me.proctor.shieldplayer.GameGroups.normalize(channelName)
        val title = guideTitle?.let { me.proctor.shieldplayer.GameGroups.normalize(it) }
        val hint = leagueHint(name, category, title)
        val nearAll = if (nowMs == null) games else games.filter { near(it, nowMs) }
        val pool = if (hint != null) nearAll.filter { it.league == hint } else nearAll
        if (pool.isEmpty()) return Result.None
        fun best(hits: List<Game>) = hits.singleOrNull() ?: hits.filter { it.live }.singleOrNull()
        val byChannel = pool.filter { mentions(name, it.home, it.league) || mentions(name, it.away, it.league) }
        best(byChannel)?.let { return Result.One(it) }
        if (!title.isNullOrBlank()) {
            val nowS = (nowMs ?: System.currentTimeMillis()) / 1000
            val item = me.proctor.shieldplayer.SportsItem(me.proctor.shieldplayer.Channel("", name, "", null), me.proctor.shieldplayer.SportTag.OTHER,
                title, nowS, nowS + 60, event = false, mine = false, section = category)
            runCatching { me.proctor.shieldplayer.GameGroups.gameFor(item, pool) }.getOrNull()?.let { return Result.One(it) }
        }
        val guideTitle = title
        if (!guideTitle.isNullOrBlank()) {
            val both = pool.filter { mentions(guideTitle, it.home, it.league) && mentions(guideTitle, it.away, it.league) }
            best(both)?.let { return Result.One(it) }
            abbrPair(guideTitle)?.let { (x, y) -> pool.filter { setOf(it.home.abbr, it.away.abbr) == setOf(x, y) }.singleOrNull()?.let { return Result.One(it) } }
            val one = pool.filter { mentions(guideTitle, it.home, it.league) || mentions(guideTitle, it.away, it.league) }
            best(one)?.let { return Result.One(it) }
        }
        val choices = byChannel.ifEmpty { pool.filter { !it.final || (nowMs != null && it.live) } }.sortedWith(compareBy<Game>({ !it.live }, { it.startMs ?: Long.MAX_VALUE })).take(16)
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
    /** 1.49: [view], but nothing when that snapshot was already [maxStaleMs] old back then (nobody had been asking ESPN). */
    @Synchronized fun fresh(now: Long, delayMs: Long, maxStaleMs: Long): T? =
        items.lastOrNull { it.first <= now - delayMs }?.takeIf { now - delayMs - it.first <= maxStaleMs }?.second
    /**
     * 1.34.1: when [view] next changes on its own (the oldest snapshot not yet [delayMs] old comes due), or null when it
     * already shows the newest. The panel wakes then, so the delayed view never waits for the next poll (10 minutes
     * after FINAL in Full, 5 in Compact): living room, BUF at GB, stuck on "0:14 - 4th" after the final.
     */
    @Synchronized fun nextChangeAt(now: Long, delayMs: Long): Long? = items.firstOrNull { it.first > now - delayMs }?.let { it.first + delayMs }
    /** 1.49: does [p] hold for the snapshot in view at [from] (unless it was [maxStaleMs] old by then), or for any since? */
    @Synchronized fun since(from: Long, maxStaleMs: Long, p: (T) -> Boolean): Boolean =
        items.lastOrNull { it.first <= from }?.takeIf { from - it.first <= maxStaleMs }?.let { p(it.second) } == true || items.any { it.first > from && p(it.second) }
    @Synchronized fun size() = items.size
    @Synchronized fun newest(): T? = items.lastOrNull()?.second
    @Synchronized fun oldestAt(): Long? = items.firstOrNull()?.first
    /** 1.36: the kept snapshots' weight (the summary history's byte cap). */
    @Synchronized fun weight(w: (T) -> Long): Long = items.sumOf { w(it.second) }
    @Synchronized fun dropOldest() { if (items.isNotEmpty()) items.removeFirst() }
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
    /**
     * 1.48: the panel after a match: asked for ([manual], or tuned from its own Other games: [keep]), open; [same] game (or still
     * RedZone) as before, which is only the guide changing, as it was left; else what the settings say ([opens]).
     */
    fun openAfterMatch(open: Boolean, manual: Boolean, keep: Boolean, same: Boolean, opens: Boolean): Boolean = if (manual || keep) true else if (same) open else opens

    /** 1.48: RedZone is every game, not one of their teams', so it opens the panel by itself only for "Always for any sports" (and never with Chip only). */
    fun redZoneOpens(mode: CompanionMode, style: CompanionStyle): Boolean = mode == CompanionMode.ANY_SPORTS && style != CompanionStyle.CHIP

    /** "Which game?" (or RedZone's list) is up and nothing else owns the D-pad: it takes focus as it opens, so Down
     *  picks a game instead of changing the channel (1.13 QA, 59 and 63). */
    fun pickerTakesFocus(open: Boolean, hasGame: Boolean, choices: Int, redZone: Boolean, blocked: Boolean): Boolean =
        open && !blocked && choices > 0 && (!hasGame || redZone)

    /** Focus stays in the panel: Up, Down and Right never leave it; Left (handled by the panel) goes back to the video. */
    fun panelKeepsFocus(direction: String): Boolean = direction == "Up" || direction == "Down" || direction == "Right"

    /** What happens on tune for a matched game. [mine] = one of their teams is playing; [perGame] = their Hold OK toggle for this game. */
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

    /**
     * What the panel says while it has nothing old enough to show (living-room test: "Waiting 30 s" for 70 s and more).
     * [oldestAt] is ESPN's oldest snapshot of this game; [failing] means the last fetch failed. Always a real state:
     * a countdown that ends when the snapshot is old enough, "No data from ESPN" when calls fail, never a stale wait.
     */
    fun holdingText(now: Long, delayMs: Long, oldestAt: Long?, failing: Boolean): String = when {
        oldestAt == null && failing -> "No data from ESPN right now"
        oldestAt == null -> "Loading scores…"
        else -> {
            val left = ((oldestAt + delayMs - now + 999) / 1000).coerceAtLeast(0)
            if (left > 0) "Showing in $left s (${delayMs / 1000} s behind live)" else "Loading scores…"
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
    /** 1.48: [pickerLabel] as the TV may show it: [shown] is the snapshot from the panel delay ago; with none, a game that's on has no clock and no Final. */
    fun heldPickerLabel(g: Game, shown: Game?, zone: java.util.TimeZone) = pickerLabel(shown ?: if (g.state == "pre") g else g.copy(detail = ""), zone)

    /** RedZone's row for a game: score, quarter and clock from the panel delay ago ([shown]); only who plays while there's nothing that old. */
    fun redZoneRow(g: Game, shown: Game?): String = if (shown == null && g.state != "pre") "${g.away.abbr} at ${g.home.abbr}" else (shown ?: g).let { "${it.scoreLine}  ${it.detail}" }

    /** RedZone's order (live, then by start), by what's shown: a game that has just ended doesn't give it away by dropping down the list. */
    fun redZoneOrder(games: List<Game>, shown: (Game) -> Game?): List<Game> = games.map { it to shown(it) }
        .sortedWith(compareBy({ (g, d) -> if (d != null) !d.live else g.state == "pre" }, { (g, _) -> g.startMs ?: Long.MAX_VALUE })).map { it.first }

    fun pickerLabel(g: Game, zone: java.util.TimeZone? = null) = "${g.away.abbr} at ${g.home.abbr}" +
        (if (zone != null && g.state == "pre" && g.startMs != null) localStart(g.startMs, zone) else g.detail.trim()).takeIf { it.isNotEmpty() }?.let { "  ·  $it" }.orEmpty()
    /** "Mon 6:15 PM" in this TV's time zone (living-room test: ESPN's "8:15 PM EST" on a Mountain-time TV). */
    fun localStart(ms: Long, zone: java.util.TimeZone): String =
        java.text.SimpleDateFormat("EEE h:mm a", java.util.Locale.US).apply { timeZone = zone }.format(java.util.Date(ms))
    /** The spoiler-delay buttons, short enough for the panel (the line above them says what they do). */
    const val SLOWER = "Ahead? Slower"
    const val FASTER = "Behind? Faster"
}

/** Where the Game Companion panel sits, so the player's own overlays keep out of it (1.13 QA; gc-fix squeeze-back). */
object CompanionLayout {
    /** gc-fix (revised after the design read): the video's share of the width, 16:9 kept (spec.md: 76 to 78%). */
    const val VIDEO_SHARE = 0.77f
    /** The right column's share of the width (about 221 dp of 960). */
    const val PANEL_FRACTION = 1f - VIDEO_SHARE
    /** On a 16:9 screen the strip under the video is the height the video leaves: 23% here. */
    const val STRIP_FRACTION = 1f - VIDEO_SHARE
    /** Tabs: two compact rows, each at most 36 dp (spec.md target), all visible at once. */
    const val TAB_H_DP = 34
    const val TAB_ROWS = 2
    const val TEXT_MIN_SP = 16

    data class Box(val x: Float, val y: Float, val w: Float, val h: Float) { val area get() = w * h }
    data class Squeeze(val video: Box, val column: Box, val strip: Box, val screenW: Float, val screenH: Float) {
        /** Screen left uncovered by the video, the column and the strip (black). */
        val blackShare get() = 1f - (video.area + column.area + strip.area) / (screenW * screenH)
        val videoWidthShare get() = video.w / screenW
        val stripShare get() = strip.h / screenH
    }

    /**
     * The L-shaped squeeze-back: the video keeps 16:9 at the top left at [share] of the width; the column takes exactly
     * the width left over, full height; the strip runs under the video across its width and takes the height the
     * video leaves, so nothing is black. Any size works (px or dp).
     */
    fun squeeze(w: Float, h: Float, share: Float = VIDEO_SHARE): Squeeze {
        var vw = w * share
        var vh = vw * 9f / 16f
        if (vh > h) { vh = h; vw = vh * 16f / 9f }
        return Squeeze(Box(0f, 0f, vw, vh), Box(vw, 0f, w - vw, h), Box(0f, vh, vw, h - vh), w, h)
    }

    /** Width share left for the info bar, clock, error card and badges while the panel is open. */
    fun overlayFraction(open: Boolean) = if (open) 1f - PANEL_FRACTION else 1f
    /** Bottom of the player's clock panel (24 dp inset plus the panel itself). */
    const val CLOCK_BOTTOM_DP = 90
    /** The score chip sits below the clock, never on it. */
    const val CHIP_TOP_DP = 104
    /** 1.17: status panels on the right (Reconnecting) start here: below the clock (ends about 56 dp), above the chip. */
    const val STATUS_TOP_DP = 60
    /** 1.17: a toast's bottom edge while the live info panel is up, clear of the panel. */
    const val TOAST_OVER_PANEL_DP = 270
}

/** gc-fix: the panel's tabs, in order. The strip shows the score, so Box holds what the old Score tab did. */
/** 1.23: Bets is back in Odds' place (its last section is this game's lines, which is what Odds showed). */
enum class CompanionTab(val label: String) { STATS("Stats"), PLAYS("Plays"), BETS("Bets"), FANTASY("Fantasy"), BOX("Box"), OPTIONS("\u22EF");

    companion object {
        /** The tabs there are: Fantasy with its feed on an NFL game, Bets with betting on (1.46). */
        fun of(fantasy: Boolean, betting: Betting): List<CompanionTab> = entries.filter { when (it) { FANTASY -> fantasy; BETS -> betting.shown; else -> true } }

        /** At most two rows. With Bets, as always: three and the rest. Without it, one row of four, or two and three. */
        fun rows(tabs: List<CompanionTab>): List<List<CompanionTab>> {
            val split = when { BETS in tabs -> 3; tabs.size <= 4 -> tabs.size; else -> 2 }
            return listOf(tabs.take(split), tabs.drop(split)).filter { it.isNotEmpty() }
        }
    }
}

/**
 * gc-fix: one predictable focus model for the panel, pure so it's tested in CompanionFocusTest. The panel is ONE
 * focus target that draws its own highlight from this state, so a data refresh can never move focus, and the
 * selected tab and row are kept by key, not by position.
 */
object CompanionFocus {
    enum class Zone { VIDEO, TABS, CONTENT }
    enum class Key { UP, DOWN, LEFT, RIGHT, OK, BACK, OTHER }
    enum class Effect { NONE, TO_VIDEO, CLOSE, ACTIVATE, PASS }
    data class S(val zone: Zone, val tab: Int, val row: Int)

    /** [tabs] tabs and [rows] content rows on the selected tab; [tabbed] false for "Which game?" (content only). */
    fun press(s: S, k: Key, tabs: Int, rows: Int, tabbed: Boolean = true): Pair<S, Effect> = when (s.zone) {
        // Living-room test #5: with the panel open the D-pad never zaps or opens the guide. Any arrow on the video goes
        // into the panel; only Channel Up/Down, media keys, digits and OK (Key.OTHER/OK) stay the player's.
        Zone.VIDEO -> when (k) {
            Key.RIGHT, Key.LEFT, Key.UP, Key.DOWN -> (if (tabbed && tabs > 0) s.copy(zone = Zone.TABS) else s.copy(zone = Zone.CONTENT, row = s.row.coerceIn(0, maxOf(0, rows - 1)))) to Effect.NONE
            Key.BACK -> s to Effect.CLOSE
            else -> s to Effect.PASS
        }
        Zone.TABS -> when (k) {
            Key.LEFT -> if (s.tab <= 0) s.copy(zone = Zone.VIDEO) to Effect.TO_VIDEO else s.copy(tab = s.tab - 1, row = 0) to Effect.NONE
            Key.RIGHT -> s.copy(tab = minOf(tabs - 1, s.tab + 1), row = if (s.tab + 1 < tabs) 0 else s.row) to Effect.NONE
            Key.DOWN -> (if (rows > 0) s.copy(zone = Zone.CONTENT, row = s.row.coerceIn(0, rows - 1)) else s) to Effect.NONE
            Key.UP, Key.OK -> s to Effect.NONE
            Key.BACK -> s.copy(zone = Zone.VIDEO) to Effect.TO_VIDEO
            Key.OTHER -> s to Effect.PASS
        }
        Zone.CONTENT -> when (k) {
            Key.UP -> if (s.row <= 0) (if (tabbed) s.copy(zone = Zone.TABS, row = 0) else s) to Effect.NONE else s.copy(row = s.row - 1) to Effect.NONE
            Key.DOWN -> s.copy(row = minOf(maxOf(0, rows - 1), s.row + 1)) to Effect.NONE
            Key.LEFT -> if (tabbed) s to Effect.NONE else s.copy(zone = Zone.VIDEO) to Effect.TO_VIDEO
            Key.RIGHT -> s to Effect.NONE
            Key.OK -> s to Effect.ACTIVATE
            Key.BACK -> s.copy(zone = Zone.VIDEO) to Effect.TO_VIDEO
            Key.OTHER -> s to Effect.PASS
        }
    }

    /** What Back does with the panel open (1.19.1, [CompanionBack]). */
    enum class BackStep { CLOSE, TO_VIDEO, TO_CONTENT }

    /** 1.22.3: the same keys with any repeat suffixed ("k", "k#2", "k#3"), in order, so a list never shows two equal keys. */
    fun uniqueKeys(keys: List<String>): List<String> {
        val seen = HashMap<String, Int>(); val used = HashSet<String>(); val out = ArrayList<String>(keys.size)
        for (k in keys) {
            var n = (seen[k] ?: 0) + 1; var u = if (n == 1) k else "$k#$n"
            while (!used.add(u)) { n++; u = "$k#$n" }
            seen[k] = n; out += u
        }
        return out
    }

    /** After a refresh: the row with the same key keeps the highlight (it may have moved); else the nearest row. */
    fun keepRow(oldKey: String?, oldRow: Int, keys: List<String>): Int {
        if (keys.isEmpty()) return 0
        val i = oldKey?.let { keys.indexOf(it) } ?: -1
        return if (i >= 0) i else oldRow.coerceIn(0, keys.size - 1)
    }
}

/**
 * 1.19.1 (owner: Back "takes two presses"; the panel's menu at the top is its own level): Back steps out one level at
 * a time and never leaves the game. From the menu at the top of the panel (Compact's tab row, Full's top bar) it goes
 * back to where focus came from (the content, or the video: review 1.19.1 LOW 5); from the content to the video; with focus on the video it closes the panel. Right after the
 * panel opens (nothing pressed in it yet) one Back closes it: those were the two presses (the panel opens with focus
 * inside it, and 1.19's first Back only moved focus to the video). Pure (CompanionBackTest).
 */
object CompanionBack {
    fun step(panelFocused: Boolean, navigated: Boolean, full: Boolean, compactZone: CompanionFocus.Zone, fullZone: FullFocus.Zone,
             menuFromVideo: Boolean = false): CompanionFocus.BackStep = when {
        !panelFocused || !navigated -> CompanionFocus.BackStep.CLOSE
        // Review 1.19.1 LOW 5: from the top menu, Back goes to where you came from (the video, or the content).
        full -> when (fullZone) {
            FullFocus.Zone.TOP -> if (menuFromVideo) CompanionFocus.BackStep.TO_VIDEO else CompanionFocus.BackStep.TO_CONTENT
            FullFocus.Zone.LEFT, FullFocus.Zone.RIGHT, FullFocus.Zone.STRIP -> CompanionFocus.BackStep.TO_VIDEO
            FullFocus.Zone.VIDEO -> CompanionFocus.BackStep.CLOSE
        }
        else -> when (compactZone) {
            CompanionFocus.Zone.TABS -> if (menuFromVideo) CompanionFocus.BackStep.TO_VIDEO else CompanionFocus.BackStep.TO_CONTENT
            CompanionFocus.Zone.CONTENT -> CompanionFocus.BackStep.TO_VIDEO
            CompanionFocus.Zone.VIDEO -> CompanionFocus.BackStep.CLOSE
        }
    }
}
