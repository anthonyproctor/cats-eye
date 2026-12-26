package me.proctor.shieldplayer.game

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * 1.31 schedules and league pages (docs/design/spec.md "1.31"). Plain Kotlin so it runs in JVM tests.
 * ESPN's public JSON, the same pinned host as the Game Companion ([EspnHttp], site.api.espn.com only). Every field is
 * optional: a parse degrades to fewer rows, never a crash. Scores show only on LIVE and Final cards, never on upcoming ones.
 */
enum class SportLeague(val key: String, val path: String, val label: String) {
    NFL("nfl", "football/nfl", "NFL"),
    NBA("nba", "basketball/nba", "NBA"),
    MLB("mlb", "baseball/mlb", "MLB"),
    NHL("nhl", "hockey/nhl", "NHL"),
    EPL("epl", "soccer/eng.1", "Premier League"),
    F1("f1", "racing/f1", "Formula 1"),
    CFB("cfb", "football/college-football", "College Football");

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key }
        const val MBB_PATH = "basketball/mens-college-basketball"
    }
}

/** [place]: a college's name in full ("Purdue Fort Wayne"), which guides use where ESPN's [short] is "Purdue FW" (1.44); "" for the pros, whose city can be two teams'. */
data class SideTeam(val id: String, val abbr: String, val short: String, val name: String, val logo: String?, val place: String = "")

/** One game. [timeKnown] false: ESPN has the date but no start time yet ("TBD"). */
data class Fixture(
    val id: String, val path: String, val startMs: Long, val timeKnown: Boolean, val state: String,
    val home: SideTeam, val away: SideTeam, val network: String?, val note: String? = null,
    /** 1.41: ESPN's score and status words as of the schedule's fetch ("Final/OT"); the minute's board is fresher. */
    val awayScore: String? = null, val homeScore: String? = null, val detail: String? = null,
) {
    val key get() = "$path:$id"
    /** "Broncos at Jets". */
    val title get() = "${away.short} at ${home.short}"
}

/** A household team and the ESPN schedule it reads from. College teams have a football and a basketball schedule. */
data class HouseTeam(val key: String, val path: String, val scheduleId: String, val label: String) {
    /** Stable per schedule ("ncaa.wis" has two). */
    val cardKey get() = "$key#$path"

    companion object {
        private val paths = mapOf("nfl" to "football/nfl", "nba" to "basketball/nba", "nhl" to "hockey/nhl", "mlb" to "baseball/mlb")
        /** ESPN's numeric ids for the college teams the setup page offers (as [me.proctor.shieldplayer.Espn]). */
        val collegeIds = mapOf("wis" to "275", "mich" to "130", "osu" to "194", "colo" to "38", "ala" to "333", "uga" to "61", "tex" to "251", "nd" to "87")

        /** "nfl.den" -> the Broncos' NFL schedule; "ncaa.wis" -> Badgers football AND men's basketball. */
        fun of(key: String, label: String): List<HouseTeam> {
            val lg = key.substringBefore('.'); val abbr = key.substringAfter('.')
            if (!abbr.matches(Regex("[a-z0-9]{1,6}"))) return emptyList()
            if (lg == "ncaa") {
                val id = collegeIds[abbr] ?: return emptyList()
                return listOf(HouseTeam(key, SportLeague.CFB.path, id, "$label football"), HouseTeam(key, SportLeague.MBB_PATH, id, "$label basketball"))
            }
            val p = paths[lg] ?: return emptyList()
            return listOf(HouseTeam(key, p, abbr, label))
        }
    }
}

object SchedJson {
    /** "2026-12-13T18:00Z" (ESPN drops the seconds) or a full ISO instant, to epoch ms. */
    fun time(s: String?): Long? {
        if (s.isNullOrBlank() || s.length > 40) return null
        val d = if (Regex("T\\d\\d:\\d\\dZ$").containsMatchIn(s)) s.dropLast(1) + ":00Z" else s
        return runCatching { Instant.parse(d).toEpochMilli() }.getOrNull()
            ?: runCatching { java.time.OffsetDateTime.parse(d).toInstant().toEpochMilli() }.getOrNull()
    }

    fun logo(t: Map<*, *>?): String? {
        val direct = GameJson.s(t, "logo", 300)
        val first = GameJson.list(t, "logos", 12).firstOrNull()?.let { GameJson.s(it, "href", 300) }
        return EspnScores.logo(direct ?: first)
    }

    fun side(c: Map<*, *>?, path: String = ""): SideTeam? {
        val t = GameJson.m(c, "team") ?: return null
        val abbr = GameJson.s(t, "abbreviation", 8)?.uppercase() ?: return null
        val name = GameJson.s(t, "displayName", 60) ?: abbr
        return SideTeam(GameJson.s(t, "id", 12) ?: abbr, abbr, GameJson.s(t, "shortDisplayName", 30) ?: GameJson.s(t, "name", 30) ?: abbr, name, logo(t),
            if ("college" in path) GameJson.s(t, "location", 40) ?: "" else "")
    }

    /** A broadcast as (kind TV/Streaming or null, market National/Home/Away or null, name). Both ESPN shapes. */
    data class Cast(val kind: String?, val market: String?, val name: String)

    fun casts(comp: Map<*, *>?): List<Cast> {
        val out = ArrayList<Cast>()
        for (b in GameJson.list(comp, "broadcasts", 12) + GameJson.list(comp, "geoBroadcasts", 12)) {
            val media = GameJson.s(GameJson.m(b, "media"), "shortName", 30)
            if (media != null) {
                out += Cast(GameJson.s(GameJson.m(b, "type"), "shortName", 12), GameJson.s(GameJson.m(b, "market"), "type", 12), media)
                continue
            }
            val market = GameJson.s(b, "market", 12)
            ((b["names"] as? List<*>)?.filterIsInstance<String>()).orEmpty().take(4).forEach { out += Cast(null, market, GameJson.clean(it, 30)) }
        }
        return out.filter { it.name.isNotBlank() }.distinctBy { it.name.lowercase() }
    }

    /**
     * The one network to name: national TV, then their team's own market's TV, then national streaming, then any TV,
     * then anything. [mySide] is "home" or "away" when one of their teams plays.
     */
    fun pickNetwork(casts: List<Cast>, mySide: String? = null): String? {
        fun tv(c: Cast) = c.kind == null || c.kind.equals("TV", true)
        fun mkt(c: Cast, m: String) = c.market.equals(m, true)
        return (casts.firstOrNull { tv(it) && mkt(it, "national") }
            ?: mySide?.let { s -> casts.firstOrNull { tv(it) && mkt(it, s) } }
            ?: casts.firstOrNull { mkt(it, "national") }
            ?: casts.firstOrNull { tv(it) }
            ?: casts.firstOrNull())?.name
    }

    /** One event of a scoreboard or a team schedule. [mine] picks the network for their side. */
    fun fixture(path: String, e: Map<*, *>, mine: (SideTeam) -> Boolean = { false }): Fixture? {
        val id = GameJson.s(e, "id", 15)?.takeIf { it.matches(Regex("[0-9]+")) } ?: return null
        val comp = GameJson.list(e, "competitions", 2).firstOrNull() ?: return null
        val cs = GameJson.list(comp, "competitors", 4)
        val home = cs.firstOrNull { GameJson.s(it, "homeAway") == "home" }?.let { side(it, path) } ?: return null
        val away = cs.firstOrNull { GameJson.s(it, "homeAway") == "away" }?.let { side(it, path) } ?: return null
        val start = time(GameJson.s(comp, "date", 30) ?: GameJson.s(e, "date", 30)) ?: return null
        val status = GameJson.m(comp, "status") ?: GameJson.m(e, "status")
        val state = GameJson.s(GameJson.m(status, "type"), "state", 8) ?: "pre"
        val timeKnown = (comp["timeValid"] ?: e["timeValid"]) != false
        val side = when { mine(home) -> "home"; mine(away) -> "away"; else -> null }
        val note = GameJson.list(comp, "notes", 2).firstOrNull()?.let { GameJson.s(it, "headline", 60) }
        val score = { h: String -> GameJson.s(cs.firstOrNull { GameJson.s(it, "homeAway") == h }, "score", 4)?.takeIf { state != "pre" } }
        return Fixture(id, path, start, timeKnown, state, home, away, pickNetwork(casts(comp), side), note,
            score("away"), score("home"), GameJson.s(GameJson.m(status, "type"), "shortDetail", 40))
    }

    fun fixtures(path: String, text: String?, mine: (SideTeam) -> Boolean = { false }): List<Fixture>? {
        val root = GameJson.parseObj(text) ?: return null
        return GameJson.list(root, "events", 400).mapNotNull { runCatching { fixture(path, it, mine) }.getOrNull() }
    }
}

/** Coming Up: the next game for each of their teams. */
object ComingUp {
    const val HORIZON_MS = 14 * 24 * 3600_000L

    data class Card(val fixture: Fixture, val teams: List<HouseTeam>) {
        val key get() = fixture.key
    }

    /**
     * How long a game stays on Coming Up: its usual length plus 2 hours; a game with no time yet (review S3) through the
     * end of its US Eastern day, since it could start at any hour of it.
     */
    fun keepUntil(f: Fixture): Long =
        if (f.timeKnown) f.startMs + LiveLink.durationMs(f.path) + 2 * 3600_000L
        else Instant.ofEpochMilli(f.startMs).atZone(SchedTime.EASTERN).toLocalDate().plusDays(1).atStartOfDay(SchedTime.EASTERN).toInstant().toEpochMilli()

    /** The team's own schedule: the team's id or abbreviation marks its side. */
    fun isTeam(t: SideTeam, team: HouseTeam) = t.id == team.scheduleId || t.abbr.equals(team.scheduleId, true)

    /**
     * Per team the next game within [HORIZON_MS], one card per game (Broncos at Packers is one card for both), soonest
     * first; ties keep the household's team order. A game that has started stays (its card goes LIVE, then Final) until
     * ESPN marks it done or it's [LiveLink.durationMs] plus 2 hours past its start; then the team's next game shows.
     */
    fun build(schedules: List<Pair<HouseTeam, List<Fixture>>>, nowMs: Long): List<Card> {
        val picked = schedules.mapNotNull { (team, list) ->
            list.filter { it.state != "post" && it.startMs - nowMs <= HORIZON_MS && keepUntil(it) > nowMs }
                .minByOrNull { it.startMs }?.let { it to team }
        }
        val byGame = LinkedHashMap<String, Card>()
        for ((f, team) in picked) byGame[f.key] = byGame[f.key]?.let { it.copy(teams = it.teams + team) } ?: Card(f, listOf(team))
        return byGame.values.sortedBy { it.fixture.startMs }
    }
}

/** Times in the viewer's zone: "Today 7:00 PM", "Tomorrow 1:00 PM", "Tue 8:00 PM", "Sat Dec 26 1:00 PM". */
object SchedTime {
    fun clock(ms: Long, zone: ZoneId, h24: Boolean): String =
        DateTimeFormatter.ofPattern(if (h24) "H:mm" else "h:mm a", Locale.US).format(Instant.ofEpochMilli(ms).atZone(zone))

    fun day(ms: Long, nowMs: Long, zone: ZoneId): String {
        val d = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val days = ChronoUnit.DAYS.between(today, d)
        return when {
            days == 0L -> "Today"
            days == 1L -> "Tomorrow"
            days in 2..6 -> DateTimeFormatter.ofPattern("EEE", Locale.US).format(d)
            else -> DateTimeFormatter.ofPattern("EEE MMM d", Locale.US).format(d)
        }
    }

    /** ESPN files a game with no time yet at midnight US Eastern: its day is read there, not in the viewer's zone. */
    val EASTERN: ZoneId = ZoneId.of("America/New_York")

    fun label(ms: Long, nowMs: Long, zone: ZoneId, h24: Boolean, timeKnown: Boolean = true): String =
        if (timeKnown) day(ms, nowMs, zone) + " " + clock(ms, zone, h24) else day(ms, nowMs, EASTERN) + " \u00B7 time TBD"

    /** "Feb 19". */
    fun date(ms: Long, zone: ZoneId): String = DateTimeFormatter.ofPattern("MMM d", Locale.US).format(Instant.ofEpochMilli(ms).atZone(zone))
}

/** Is the league playing now, and if not, when it starts. */
data class Season(val inSeason: Boolean, val nextMs: Long?, val preseason: Boolean = false) {
    /** The off-season tile's line: "Starts Mar 26", "Spring training Feb 19", "Next race Mar 12". */
    fun line(league: SportLeague): String? {
        if (inSeason) return null
        // A league's first day is a US Eastern date (ESPN files date-only games at midnight there).
        val d = nextMs?.let { SchedTime.date(it, SchedTime.EASTERN) } ?: return "Off season"
        return when {
            league == SportLeague.F1 -> "Next race $d"
            preseason && league == SportLeague.MLB -> "Spring training $d"
            preseason -> "Preseason $d"
            else -> "Starts $d"
        }
    }
}

object SeasonParse {
    const val IN_SEASON_AHEAD_MS = 10 * 24 * 3600_000L

    /**
     * From the league's default scoreboard (ESPN jumps it to the next day with games). In season: a game live, or one
     * from 12 hours ago to [IN_SEASON_AHEAD_MS] ahead. Else the first future game (or calendar day) is the start.
     */
    fun fromScoreboard(text: String?, nowMs: Long): Season? {
        val root = GameJson.parseObj(text) ?: return null
        val events = GameJson.list(root, "events", 400)
        val times = events.mapNotNull { e -> SchedJson.time(GameJson.s(e, "date", 30))?.let { it to GameJson.s(GameJson.m(GameJson.m(e, "status"), "type"), "state", 8) } }
        if (times.any { it.second == "in" } || times.any { it.first in (nowMs - 12 * 3600_000L)..(nowMs + IN_SEASON_AHEAD_MS) }) return Season(true, null)
        // Between match days (after midnight ESPN's default board can be empty): a calendar day within 10 days either
        // side is still the season (garage 12/13: the Premier League read "Starts Dec 13" with games that day).
        val cal = calendar(root)
        if (cal.any { it in (nowMs - IN_SEASON_AHEAD_MS)..(nowMs + IN_SEASON_AHEAD_MS) }) return Season(true, null)
        // 1.43 (office TV 12/22, the Tuesday between NFL weeks: "Starts Jan 13"): football's calendar is parts of a season
        // with a start and an end. Inside the regular season or the playoffs is the season, games on the board or not.
        if (parts(root).any { (s, e) -> nowMs in s..e }) return Season(true, null)
        val pre = GameJson.i(GameJson.m(root, "season"), "type") == 1
        val next = times.map { it.first }.filter { it > nowMs }.minOrNull() ?: cal.filter { it > nowMs }.minOrNull()
        return Season(false, next, pre)
    }

    /** The league calendar: a list of day strings, or entries with a startDate. */
    private fun calendar(root: Map<*, *>): List<Long> {
        val lg = GameJson.list(root, "leagues", 2).firstOrNull() ?: return emptyList()
        val cal = (lg["calendar"] as? List<*>).orEmpty().take(400)
        return cal.mapNotNull { c -> when (c) { is String -> SchedJson.time(c); is Map<*, *> -> SchedJson.time(GameJson.s(c, "startDate", 30)); else -> null } }
    }

    /** The regular season's and the playoffs' first and last moment, when the calendar lists them (ESPN's types 2 and 3). */
    private fun parts(root: Map<*, *>): List<Pair<Long, Long>> {
        val cal = (GameJson.list(root, "leagues", 2).firstOrNull()?.get("calendar") as? List<*>).orEmpty().take(400)
        return cal.mapNotNull { c ->
            if (c !is Map<*, *> || GameJson.s(c, "value", 4) !in setOf("2", "3")) return@mapNotNull null
            val s = SchedJson.time(GameJson.s(c, "startDate", 30)) ?: return@mapNotNull null
            val e = SchedJson.time(GameJson.s(c, "endDate", 30)) ?: return@mapNotNull null
            s to e
        }
    }

    /** Leagues row order: in season first (in the household's order), then the rest by start date. */
    fun order(seasons: Map<SportLeague, Season?>): List<SportLeague> {
        val all = SportLeague.entries
        val on = all.filter { seasons[it]?.inSeason != false }
        val off = all.filter { seasons[it]?.inSeason == false }.sortedBy { seasons[it]?.nextMs ?: Long.MAX_VALUE }
        return on + off
    }
}

/** F1: race weekends and their sessions. */
data class F1Session(val label: String, val startMs: Long, val state: String, val network: String?)
data class F1Weekend(val name: String, val startMs: Long, val endMs: Long, val sessions: List<F1Session>)

object F1Parse {
    private val names = mapOf("FP1" to "Practice 1", "FP2" to "Practice 2", "FP3" to "Practice 3", "SS" to "Sprint qualifying",
        "SR" to "Sprint", "QUAL" to "Qualifying", "RACE" to "Race")

    fun weekends(text: String?): List<F1Weekend>? {
        val root = GameJson.parseObj(text) ?: return null
        return GameJson.list(root, "events", 40).mapNotNull { e ->
            val name = GameJson.s(e, "shortName", 60) ?: GameJson.s(e, "name", 80) ?: return@mapNotNull null
            val sessions = GameJson.list(e, "competitions", 10).mapNotNull { c ->
                val ab = GameJson.s(GameJson.m(c, "type"), "abbreviation", 10) ?: return@mapNotNull null
                val at = SchedJson.time(GameJson.s(c, "date", 30) ?: GameJson.s(c, "startDate", 30)) ?: return@mapNotNull null
                F1Session(names[ab.uppercase()] ?: ab, at, GameJson.s(GameJson.m(GameJson.m(c, "status"), "type"), "state", 8) ?: "pre",
                    SchedJson.pickNetwork(SchedJson.casts(c)))
            }.sortedBy { it.startMs }
            val start = SchedJson.time(GameJson.s(e, "date", 30)) ?: sessions.firstOrNull()?.startMs ?: return@mapNotNull null
            val end = SchedJson.time(GameJson.s(e, "endDate", 30)) ?: sessions.lastOrNull()?.startMs ?: start
            F1Weekend(name, start, end, sessions)
        }.sortedBy { it.startMs }
    }

    /** The weekend on now or next (a race finished more than 3 hours ago is over). */
    fun next(weekends: List<F1Weekend>, nowMs: Long): F1Weekend? = weekends.firstOrNull { it.endMs + 3 * 3600_000L > nowMs }

    /** In season while the next weekend is under three weeks away (a summer break is still the season). */
    fun season(weekends: List<F1Weekend>, nowMs: Long): Season {
        val n = next(weekends, nowMs) ?: return Season(false, null)
        return if (n.startMs - nowMs <= 21 * 24 * 3600_000L) Season(true, null) else Season(false, n.startMs)
    }
}

/** Standings: groups (a division, the table, the drivers) under a conference, their teams marked by the UI. */
data class StandRow(val rank: Int, val id: String, val abbr: String, val name: String, val logo: String?, val cells: List<String>)
data class StandGroup(val conference: String, val title: String, val columns: List<String>, val rows: List<StandRow>)

object StandingsParse {
    /** Columns per league: (stat name, header). */
    private val cols = mapOf(
        SportLeague.NFL to listOf("wins" to "W", "losses" to "L", "ties" to "T", "winPercent" to "PCT", "streak" to "STRK"),
        SportLeague.NBA to listOf("wins" to "W", "losses" to "L", "winPercent" to "PCT", "gamesBehind" to "GB", "streak" to "STRK"),
        SportLeague.MLB to listOf("wins" to "W", "losses" to "L", "winPercent" to "PCT", "gamesBehind" to "GB"),
        SportLeague.NHL to listOf("gamesPlayed" to "GP", "wins" to "W", "losses" to "L", "otLosses" to "OTL", "points" to "PTS"),
        SportLeague.EPL to listOf("gamesPlayed" to "GP", "wins" to "W", "ties" to "D", "losses" to "L", "pointDifferential" to "GD", "points" to "PTS"),
        SportLeague.F1 to listOf("championshipPts" to "PTS"),
    )

    /**
     * 1.36: another name ESPN uses for the same column. F1 drivers carry `championshipPts` but constructors carry
     * `points` (live standings checked with curl, 2026-12-13), so without this every constructor row showed "-".
     */
    private val alias = mapOf("championshipPts" to "points")

    fun url(l: SportLeague): String? = when (l) {
        SportLeague.CFB -> "https://site.api.espn.com/apis/site/v2/sports/football/college-football/rankings"
        SportLeague.EPL, SportLeague.F1 -> "https://site.api.espn.com/apis/v2/sports/${l.path}/standings"
        else -> "https://site.api.espn.com/apis/v2/sports/${l.path}/standings?level=3"
    }

    private fun stats(e: Map<*, *>): Map<String, Map<*, *>> = GameJson.list(e, "stats", 80).mapNotNull { s -> GameJson.s(s, "name", 40)?.let { it to s } }.toMap()
    private fun num(s: Map<*, *>?): Double? = (s?.get("value") as? Number)?.toDouble() ?: GameJson.s(s, "displayValue", 12)?.toDoubleOrNull()

    private fun rows(l: SportLeague, entries: List<Map<*, *>>): List<StandRow> {
        val c = cols[l].orEmpty()
        data class R(val row: StandRow, val st: Map<String, Map<*, *>>)
        val rs = entries.mapNotNull { e ->
            val t = GameJson.m(e, "team") ?: GameJson.m(e, "athlete") ?: return@mapNotNull null
            val st = stats(e)
            val name = GameJson.s(t, "displayName", 60) ?: return@mapNotNull null
            val abbr = GameJson.s(t, "abbreviation", 8)?.uppercase() ?: name.take(3).uppercase()
            R(StandRow(0, GameJson.s(t, "id", 12) ?: abbr, abbr, if (l == SportLeague.F1) name else GameJson.s(t, "shortDisplayName", 30) ?: name,
                SchedJson.logo(t), c.map { (k, _) -> GameJson.s(st[k] ?: alias[k]?.let { st[it] }, "displayValue", 12) ?: "-" }), st)
        }
        val sorted = when (l) {
            SportLeague.EPL, SportLeague.F1 -> rs.sortedBy { num(it.st["rank"]) ?: 999.0 }
            SportLeague.NHL -> rs.sortedWith(compareByDescending<R> { num(it.st["points"]) ?: 0.0 }.thenBy { num(it.st["gamesPlayed"]) ?: 0.0 })
            else -> rs.sortedWith(compareByDescending<R> { num(it.st["winPercent"]) ?: 0.0 }.thenByDescending { num(it.st["wins"]) ?: 0.0 })
        }
        return sorted.mapIndexed { i, r -> r.row.copy(rank = i + 1) }
    }

    fun parse(l: SportLeague, text: String?): List<StandGroup>? {
        val root = GameJson.parseObj(text) ?: return null
        if (l == SportLeague.CFB) return rankings(root)
        val headers = cols[l].orEmpty().map { it.second }
        val out = ArrayList<StandGroup>()
        fun walk(node: Map<*, *>, conf: String?) {
            val title = GameJson.s(node, "name", 60) ?: ""
            val entries = GameJson.list(GameJson.m(node, "standings"), "entries", 40)
            if (entries.isNotEmpty()) {
                val t = when (l) { SportLeague.F1 -> if (title.contains("Constructor", true)) "Constructors" else "Drivers"; SportLeague.EPL -> "Table"; else -> title }
                val confName = conf ?: if (l == SportLeague.F1) t else "All"
                out += StandGroup(confName, t, headers, rows(l, entries))
            }
            val kids = GameJson.list(node, "children", 12)
            // The top level's children are conferences (or the season's table, or drivers and constructors).
            kids.forEach { k -> walk(k, conf ?: if (GameJson.list(k, "children", 12).isNotEmpty()) (GameJson.s(k, "abbreviation", 12) ?: GameJson.s(k, "name", 40)) else null) }
        }
        walk(root, null)
        return out
    }

    /** College football: the AP Top 25 (the first poll when there's no AP). */
    private fun rankings(root: Map<*, *>): List<StandGroup> {
        val polls = GameJson.list(root, "rankings", 12)
        val ap = polls.firstOrNull { GameJson.s(it, "type", 12) == "ap" } ?: polls.firstOrNull() ?: return emptyList()
        val rows = GameJson.list(ap, "ranks", 30).mapNotNull { r ->
            val t = GameJson.m(r, "team") ?: return@mapNotNull null
            val name = (GameJson.s(t, "location", 40) ?: GameJson.s(t, "nickname", 40)) ?: return@mapNotNull null
            StandRow(GameJson.i(r, "current") ?: 0, GameJson.s(t, "id", 12) ?: name, GameJson.s(t, "abbreviation", 8)?.uppercase() ?: name.take(4).uppercase(),
                name, SchedJson.logo(t), listOf(GameJson.s(r, "recordSummary", 10) ?: "-", GameJson.s(r, "conference", 16) ?: ""))
        }.sortedBy { it.rank }
        return listOf(StandGroup("AP", GameJson.s(ap, "name", 40) ?: "AP Top 25", listOf("REC", "CONF"), rows))
    }
}

/**
 * Leaders: headline stats only, top 5 each. 1.32: [face] is the player's resized headshot and [logo] their team's
 * resized logo (the fallback), both checked [EspnScores] URLs or null.
 */
data class StatLeader(val name: String, val team: String?, val value: String, val face: String? = null, val logo: String? = null)
data class LeaderCat(val title: String, val leaders: List<StatLeader>)

object LeadersParse {
    private val wanted = mapOf(
        SportLeague.NFL to listOf("passingYards" to "Passing yards", "rushingYards" to "Rushing yards", "receivingYards" to "Receiving yards", "totalTouchdowns" to "Touchdowns"),
        SportLeague.CFB to listOf("passingYards" to "Passing yards", "rushingYards" to "Rushing yards", "receivingYards" to "Receiving yards"),
        SportLeague.NBA to listOf("pointsPerGame" to "Points per game", "reboundsPerGame" to "Rebounds per game", "assistsPerGame" to "Assists per game"),
        SportLeague.NHL to listOf("goals" to "Goals", "points" to "Points"),
        SportLeague.MLB to listOf("avg" to "Batting average", "homeRuns" to "Home runs", "ERA" to "ERA"),
        SportLeague.EPL to listOf("goalsLeaders" to "Goals", "assistsLeaders" to "Assists"),
    )

    /** F1's leaders come from the standings; the rest have their own call. 1.2 MB for NFL and NBA even at limit 5 (counted cap 2 MB). */
    fun url(l: SportLeague): String? = when (l) {
        SportLeague.F1 -> null
        SportLeague.EPL -> "https://site.api.espn.com/apis/site/v2/sports/soccer/eng.1/statistics?limit=5"
        else -> "https://site.api.espn.com/apis/site/v3/sports/${l.path}/leaders?limit=5"
    }

    /**
     * The number to show. ESPN's MLB displayValue is a stat line ("179-567, 42 HR, ..."; emulator pass 12/13), so when it
     * isn't a plain number the value is formatted: batting average ".316", ERA "1.80", counts whole.
     */
    fun shown(cat: String, display: String?, value: Number?): String? {
        if (display != null && Regex("[0-9.+-]{1,10}").matches(display)) return display
        val v = value?.toDouble() ?: return display?.takeIf { it.length <= 8 }
        return when {
            cat == "avg" || cat.endsWith("Pct", true) -> String.format(java.util.Locale.US, "%.3f", v).removePrefix("0")
            cat == "ERA" || cat == "WHIP" -> String.format(java.util.Locale.US, "%.2f", v)
            v % 1.0 == 0.0 -> v.toLong().toString()
            else -> String.format(java.util.Locale.US, "%.1f", v)
        }
    }

    /**
     * 1.32: ESPN's headshot folder for a league (checked with curl, 2026-12-13). The Premier League has none: the
     * soccer folder is 404 for every player tried, so nothing is built for it (its leaders fall back to the club logo).
     */
    fun faceDir(l: SportLeague): String? = when (l) {
        SportLeague.NFL -> "nfl"
        SportLeague.NBA -> "nba"
        SportLeague.MLB -> "mlb"
        SportLeague.NHL -> "nhl"
        SportLeague.CFB -> "college-football"
        SportLeague.F1 -> "rpm"
        SportLeague.EPL -> null
    }

    /** A player's face: the payload's headshot href when there is one, else built from their numeric id; resized and checked. */
    fun face(l: SportLeague, headshotHref: String?, athleteId: String?): String? {
        val built = faceDir(l)?.let { d -> athleteId?.takeIf { Regex("[0-9]{1,12}").matches(it) }?.let { "https://${EspnScores.LOGO_HOST}/i/headshots/$d/players/full/$it.png" } }
        return EspnScores.headshot(headshotHref) ?: EspnScores.headshot(built)
    }

    private fun leader(l: SportLeague, cat: String, e: Map<*, *>): StatLeader? {
        val a = GameJson.m(e, "athlete") ?: return null
        val name = GameJson.s(a, "displayName", 40) ?: GameJson.s(a, "shortName", 30) ?: return null
        val t = GameJson.m(e, "team") ?: GameJson.m(a, "team")
        val team = t?.let { GameJson.s(it, "abbreviation", 8) }
        // Soccer's displayValue is "Matches: 14, Goals: 12": the count is the value.
        val v = if (l == SportLeague.EPL) (e["value"] as? Number)?.toLong()?.toString() else shown(cat, GameJson.s(e, "displayValue", 80), e["value"] as? Number)
        val face = face(l, GameJson.s(GameJson.m(a, "headshot"), "href", 300), GameJson.s(a, "id", 12))
        return StatLeader(name, team, v ?: return null, face, t?.let { SchedJson.logo(it) })
    }

    fun parse(l: SportLeague, text: String?): List<LeaderCat>? {
        val root = GameJson.parseObj(text) ?: return null
        val cats = if (l == SportLeague.EPL) GameJson.list(root, "stats", 40) else GameJson.list(GameJson.m(root, "leaders"), "categories", 40)
        val byName = cats.mapNotNull { c -> GameJson.s(c, "name", 40)?.let { it to c } }.toMap()
        return wanted[l].orEmpty().mapNotNull { (k, title) ->
            val c = byName[k] ?: return@mapNotNull null
            val ls = GameJson.list(c, "leaders", 10).mapNotNull { runCatching { leader(l, k, it) }.getOrNull() }.take(5)
            if (ls.isEmpty()) null else LeaderCat(title, ls)
        }
    }

    /** F1: the top five drivers and constructors by points, from the standings. */
    fun fromF1(groups: List<StandGroup>): List<LeaderCat> = groups.map { g ->
        val drivers = g.title != "Constructors"
        // 1.32: drivers' faces from their ESPN id; constructors have no ESPN picture (initials).
        LeaderCat(if (drivers) "Drivers, points" else "Constructors, points", g.rows.take(5).map {
            StatLeader(it.name, null, it.cells.firstOrNull() ?: "-", if (drivers) face(SportLeague.F1, null, it.id) else null, it.logo)
        })
    }.filter { it.leaders.isNotEmpty() }

    /**
     * The season ESPN's leaders are for ("2026"), only when it isn't the season on now (review N5: MLB in December shows
     * last season's leaders and says so; NBA in December says nothing).
     */
    fun seasonName(text: String?): String? {
        val root = GameJson.parseObj(text)
        val asked = GameJson.s(GameJson.m(root, "requestedSeason"), "displayName", 30) ?: return null
        val current = GameJson.s(GameJson.m(root, "currentSeason"), "displayName", 30) ?: return null
        return asked.takeIf { it != current }
    }
}

/** The league page's Schedule section. */
object LeagueSchedule {
    const val WINDOW_MS = 7 * 24 * 3600_000L

    /**
     * The days to ask for, US Eastern (ESPN's day): today to 7 days ahead, one "dates=YYYYMMDD" each. ESPN refuses day
     * ranges, and a month's NBA or NHL board is 3.4 MB unzipped, past the 2 MB counted cap (emulator pass, 12/13).
     */
    fun days(nowMs: Long, zone: ZoneId = ZoneId.of("America/New_York")): List<String> {
        val f = DateTimeFormatter.BASIC_ISO_DATE
        val d0 = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return (0L..7L).map { f.format(d0.plusDays(it)) }
    }

    /**
     * NFL and college football: the current week's slate (the default scoreboard). The others: each of the next 8 days. Each URL is fetched separately and merged.
     */
    fun urls(l: SportLeague, nowMs: Long): List<String> = when (l) {
        SportLeague.NFL, SportLeague.CFB -> listOf("https://site.api.espn.com/apis/site/v2/sports/${l.path}/scoreboard")
        SportLeague.F1 -> Instant.ofEpochMilli(nowMs).atZone(ZoneId.of("UTC")).year.let { y -> listOf(y, y + 1) }
            .map { "https://site.api.espn.com/apis/site/v2/sports/racing/f1/scoreboard?dates=$it" }
        else -> days(nowMs).map { "https://site.api.espn.com/apis/site/v2/sports/${l.path}/scoreboard?dates=$it&limit=200" }
    }

    /** Not finished, starting before 7 days out (live ones kept); their teams' games first, then by start. */
    fun select(all: List<Fixture>, nowMs: Long, mine: (Fixture) -> Boolean, window: Long = WINDOW_MS): List<Fixture> =
        all.distinctBy { it.key }.filter { it.state != "post" && it.startMs < nowMs + window && (it.state == "in" || it.startMs > nowMs - 4 * 3600_000L) }
            .sortedWith(compareBy<Fixture>({ !mine(it) }, { it.startMs }))
            .take(120)

    /** 1.41: the football pages (NFL, college football) keep the week's finished games, with their scores. */
    fun keepsFinals(l: SportLeague) = l == SportLeague.NFL || l == SportLeague.CFB

    /**
     * 1.41, football: the whole week's slate, finished games too. Their teams' games first; then live, then upcoming
     * (soonest first), then final (latest first). [phase] is this minute's (the live board's) phase of each game.
     */
    fun selectWeek(all: List<Fixture>, nowMs: Long, mine: (Fixture) -> Boolean, phase: (Fixture) -> LiveLink.Phase, window: Long = WINDOW_MS): List<Fixture> {
        fun rank(p: LiveLink.Phase) = when (p) { LiveLink.Phase.LIVE -> 0; LiveLink.Phase.UPCOMING -> 1; LiveLink.Phase.FINAL -> 2 }
        return all.distinctBy { it.key }.filter { it.startMs < nowMs + window }
            .map { it to phase(it) }
            .sortedWith(compareBy<Pair<Fixture, LiveLink.Phase>>({ !mine(it.first) }, { rank(it.second) }, { if (it.second == LiveLink.Phase.FINAL) -it.first.startMs else it.first.startMs }))
            .map { it.first }.take(120)
    }

    /** The football list's section heads. */
    fun weekHead(mine: Boolean, p: LiveLink.Phase): String = when {
        mine -> "Your teams"
        p == LiveLink.Phase.LIVE -> "Live now"
        p == LiveLink.Phase.FINAL -> "Final"
        else -> "This week"
    }
}

/**
 * 1.31 (owner, 2026-12-12: "live games in a schedule should take them to the game"). A schedule card's state and what
 * OK does. The channel comes from Sports Now's own cards ([me.proctor.shieldplayer.GameGroups], best feed first): a
 * game the companion knows (NFL, NBA, NHL, MLB, college football) by ESPN's game id; the others (Premier League,
 * college basketball, F1) by Sports Now's unmatched cards whose guide title names both teams (or the Grand Prix), with
 * the same whole-word matcher ([GameMatch.words]). Pure; tested in SchedulesTest.
 */
object LiveLink {
    enum class Phase { UPCOMING, LIVE, FINAL }
    enum class Action { REMIND, TUNE, NOT_ON_CHANNELS, NOTHING }

    /** The companion's league for a schedule path (null: ESPN's scoreboard isn't read for it). */
    fun league(path: String): League? = League.entries.firstOrNull { it.path == path }

    /** How long a game is taken to run when no fresher state is known. */
    fun durationMs(path: String, label: String? = null): Long = when {
        path.startsWith("racing/") -> if (label == "Race" || label == "Sprint") 150 * 60_000L else 90 * 60_000L
        path.startsWith("football/") || path.startsWith("baseball/") -> 210 * 60_000L
        path.startsWith("hockey/") -> 180 * 60_000L
        path.startsWith("soccer/") -> 120 * 60_000L
        else -> 150 * 60_000L
    }

    /**
     * Upcoming, live or final. [board] is the minute's ESPN scoreboard copy of this game (fresher than the hourly
     * schedule); without it, the schedule's state, then the clock (start to start plus [durationMs]).
     */
    fun phase(state: String, startMs: Long, nowMs: Long, durMs: Long, board: Game? = null, timeKnown: Boolean = true): Phase = when {
        board != null && board.live -> Phase.LIVE
        board != null && board.final -> Phase.FINAL
        board != null -> Phase.UPCOMING // ESPN still says "pre": a late start
        state == "post" -> Phase.FINAL
        state == "in" -> Phase.LIVE
        // Review S3: no time yet ("TBD", filed at midnight Eastern): upcoming until ESPN itself says it's on or over.
        !timeKnown -> Phase.UPCOMING
        nowMs < startMs -> Phase.UPCOMING
        nowMs < startMs + durMs -> Phase.LIVE
        else -> Phase.FINAL
    }

    fun phase(f: Fixture, nowMs: Long, board: Game? = null) = phase(f.state, f.startMs, nowMs, durationMs(f.path), board, f.timeKnown)

    /** OK: a reminder before it starts, the game while it's on (if a channel has it), nothing once it's over. */
    fun action(p: Phase, hasChannel: Boolean): Action = when (p) {
        Phase.UPCOMING -> Action.REMIND
        Phase.LIVE -> if (hasChannel) Action.TUNE else Action.NOT_ON_CHANNELS
        Phase.FINAL -> Action.NOTHING
    }

    private fun text(i: me.proctor.shieldplayer.SportsItem) =
        me.proctor.shieldplayer.GameGroups.normalize(i.channel.name) + " | " + me.proctor.shieldplayer.GameGroups.normalize(i.title)

    private fun names(s: SideTeam) = listOf(s.name, s.short, s.place).filter { it.length >= 3 }.distinct()

    /** Sports Now's card for this game, or null ("Not on your channels"). */
    fun cardFor(f: Fixture, cards: List<me.proctor.shieldplayer.SportsCard>): me.proctor.shieldplayer.SportsCard? {
        val lg = league(f.path)
        if (lg != null) return cards.firstOrNull { it.game?.league == lg && it.game.id == f.id }
        return cards.firstOrNull { c ->
            c.game == null && c.feeds.any { i -> val t = text(i); names(f.home).any { GameMatch.words(t, it) } && names(f.away).any { GameMatch.words(t, it) } }
        }
    }

    /** Sports Now's card for an F1 session on now: a programme naming the Grand Prix, Formula 1 or F1. */
    fun cardForF1(weekend: F1Weekend, cards: List<me.proctor.shieldplayer.SportsCard>): me.proctor.shieldplayer.SportsCard? = cardForF1(weekend.name, cards)
    fun cardForF1(race: String, cards: List<me.proctor.shieldplayer.SportsCard>): me.proctor.shieldplayer.SportsCard? {
        val place = race.replace(Regex("(?i)\\s*(GP|Grand Prix)$"), "").split(' ').lastOrNull()?.takeIf { it.length >= 4 }
        return cards.firstOrNull { c ->
            c.game == null && c.feeds.any { i ->
                val t = text(i)
                GameMatch.words(t, "Formula 1") || GameMatch.words(t, "F1") || (place != null && GameMatch.words(t, "$place Grand Prix"))
            }
        }
    }

    /**
     * 1.41: a started game's scores for a league page row. The minute's board first; else, for a game the schedule
     * itself says is over, the schedule's own final score. Null while nothing is known (the row says "Live now").
     */
    data class RowScore(val away: String, val home: String, val awayWins: Boolean, val homeWins: Boolean, val status: String)

    fun rowScore(f: Fixture, p: Phase, board: Game?): RowScore? {
        fun win(a: String?, b: String?): Boolean { val x = a?.toIntOrNull() ?: return false; val y = b?.toIntOrNull() ?: return false; return x > y }
        return when {
            p == Phase.FINAL && board != null && board.final -> RowScore(board.away.score ?: "0", board.home.score ?: "0",
                win(board.away.score, board.home.score), win(board.home.score, board.away.score), GameDetailParse.status("post", board.detail, null, null))
            p == Phase.FINAL && f.state == "post" && f.awayScore != null && f.homeScore != null -> RowScore(f.awayScore, f.homeScore,
                win(f.awayScore, f.homeScore), win(f.homeScore, f.awayScore), GameDetailParse.status("post", f.detail, null, null))
            p == Phase.LIVE && board != null && board.live -> RowScore(board.away.score ?: "0", board.home.score ?: "0", false, false,
                GameDetailParse.status("in", board.detail, board.period, board.clock))
            else -> null
        }
    }

    /** "DEN 7 · NYJ 3 · Q2" while on, "Final · DEN 24 · NYJ 17" after; null without ESPN's copy (no score known). */
    fun scoreLine(board: Game?): String? = board?.let { g ->
        val s = "${g.away.abbr} ${g.away.score ?: "0"} · ${g.home.abbr} ${g.home.score ?: "0"}"
        when { g.final -> "Final · $s"; g.live -> "$s · ${GameZap.shortPeriod(g)}"; else -> null }
    }
}
