package me.proctor.shieldplayer.game

/**
 * 1.41: a game's own page from the league page (owner, 2026-12-20: "scores from games played, and if i click on the
 * live game or game thats over ... some stats and ... highlights"). Plain Kotlin so it runs in JVM tests. Everything
 * comes from ESPN's public summary for one event (the same host and call the Game Companion uses,
 * `site.api.espn.com/.../summary?event=<id>`); every field is optional and a missing section is empty, which the page
 * hides. Football only (NFL and college football): the stat rows and leaders are football's.
 */
data class DetailSide(val abbr: String, val name: String, val logo: String?, val score: String?, val record: String?, val line: List<String>, val winner: Boolean)

/** One team stat row: what ESPN calls it, both teams' values. */
data class DetailStat(val label: String, val away: String, val home: String)

/** One leader: "Passing", "M. Rudolph", "25/37, 200 YDS". */
data class DetailLeader(val category: String, val name: String, val line: String)

/** One scoring play, oldest first: the quarter, clock, team, what happened and the score after it. */
data class DetailScore(val period: Int?, val clock: String?, val team: String?, val text: String, val away: Int?, val home: Int?)

/** A highlight clip ESPN lists for the game: [hls] or [mp4] are checked https links on ESPN's two clip hosts. No thumbnail: ESPN's sit on a host the image loader doesn't use. */
data class Clip(val id: String, val headline: String, val seconds: Int?, val hls: String?, val mp4: String?, val expiresMs: Long?) {
    /** The stream the player opens: HLS (adaptive) first, else the MP4. */
    val url get() = hls ?: mp4
}

data class GameDetail(
    val state: String, val status: String, val period: Int?, val clock: String?,
    val away: DetailSide, val home: DetailSide,
    val stats: List<DetailStat>,
    val awayLeaders: List<DetailLeader>, val homeLeaders: List<DetailLeader>,
    val scoring: List<DetailScore>,
    /** Live only: "2nd & 10 at PIT 40", who has the ball, the last play. */
    val downDistance: String?, val possession: String?, val lastPlay: String?,
    val clips: List<Clip>,
    /** 1.41 (owner 12/20, "id rather see one big highlight"): ESPN's season year, type (2 regular, 3 post) and week. */
    val season: Int? = null, val seasonType: Int? = null, val week: Int? = null,
) {
    val live get() = state == "in"
    val final get() = state == "post"
    val weight: Long get() = 400L + 2L * (stats.size * 40 + (awayLeaders + homeLeaders).sumOf { it.name.length + it.line.length + 20 } +
        scoring.sumOf { it.text.length + 30 } + clips.sumOf { it.headline.length + (it.hls?.length ?: 0) + (it.mp4?.length ?: 0) + 30 } +
        (lastPlay?.length ?: 0) + (downDistance?.length ?: 0))
}

object GameDetailParse {
    const val CLIPS_CAP = 12
    const val SCORING_CAP = 40

    /** The football rows the page shows, in order: (ESPN stat name, label). */
    val ROWS = listOf("totalYards" to "Total yards", "netPassingYards" to "Passing", "rushingYards" to "Rushing", "turnovers" to "Turnovers",
        "thirdDownEff" to "3rd down", "possessionTime" to "Time of possession", "totalPenaltiesYards" to "Penalties")

    /** Leaders: (ESPN category, label). */
    val LEADERS = listOf("passingYards" to "Passing", "rushingYards" to "Rushing", "receivingYards" to "Receiving")

    /**
     * The hosts a clip may stream from (ESPN's summary, checked with curl 2026-12-20): the HLS playlists on Disney's
     * media CDN and the progressive MP4s on ESPN's Akamai host. Both answered with no sign-in. The watch.auth links
     * beside them need an ESPN login and are never used.
     */
    val CLIP_HOSTS = setOf("cmp-espn.media.dssott.com", "espnmedia-cdn.akamaized.net")

    /** A clip or segment URL the player may open: https, one of [CLIP_HOSTS], no login, no port, a plain path. */
    fun clipUrl(u: String?): Boolean {
        val uri = u?.takeIf { it.length <= 2048 }?.let { runCatching { java.net.URI(it) }.getOrNull() } ?: return false
        return uri.scheme == "https" && uri.host in CLIP_HOSTS && uri.userInfo == null && uri.port == -1 && uri.rawFragment == null &&
            (uri.rawPath ?: "").let { p -> p.startsWith("/") && ".." !in p && "//" !in p }
    }

    private fun mediaUrl(u: String?, ext: String): String? = u?.takeIf { clipUrl(it) && (it.substringBefore('?').endsWith(ext)) }

    /**
     * Clips ESPN lists for the game, newest last as ESPN orders them, skipping any past its expiry ([nowMs]) or limited
     * to devices that don't include a set-top box (`deviceRestrictions` whitelist without "settop").
     */
    fun clips(root: Map<*, *>, nowMs: Long): List<Clip> {
        val J = GameJson
        return J.list(root, "videos", 40).mapNotNull { v ->
            val id = J.s(v, "id", 15)?.takeIf { it.matches(Regex("[0-9]{1,15}")) } ?: return@mapNotNull null
            val headline = J.s(v, "headline", 120) ?: J.s(v, "title", 120) ?: return@mapNotNull null
            val dr = J.m(v, "deviceRestrictions")
            val devices = (dr?.get("devices") as? List<*>)?.filterIsInstance<String>()
            if (J.s(dr, "type", 12) == "whitelist" && devices != null && "settop" !in devices) return@mapNotNull null
            val expires = SchedJson.time(J.s(J.m(v, "timeRestrictions"), "expirationDate", 30))
            if (expires != null && expires <= nowMs) return@mapNotNull null
            val src = J.m(J.m(v, "links"), "source")
            val hls = mediaUrl(J.s(J.m(src, "HLS"), "href", 400), ".m3u8")
            val mp4 = mediaUrl(J.s(src, "href", 400), ".mp4") ?: mediaUrl(J.s(J.m(src, "HD"), "href", 400), ".mp4")
            if (hls == null && mp4 == null) return@mapNotNull null
            Clip(id, headline, J.i(v, "duration")?.takeIf { it in 1..36_000 }, hls, mp4, expires)
        }.distinctBy { it.id }.take(CLIPS_CAP)
    }

    /** The header's status words: "Final", "Final/OT", or "Q3 4:12" / "OT 1:20" / "Halftime" while on. */
    fun status(state: String, shortDetail: String?, period: Int?, clock: String?): String = when (state) {
        // ESPN's own words: "Final", "Final/OT", "Final/2OT".
        // Review L3: anything else ESPN files as over ("Postponed", "Canceled") keeps its own words.
        "post" -> shortDetail?.replace(" ", "")?.takeIf { Regex("(?i)Final(/[0-9]?OT)?").matches(it) }?.let { "Final" + it.drop(5).uppercase() }
            ?: shortDetail?.takeIf { it.isNotBlank() && !it.contains("final", true) } ?: "Final"
        "in" -> when {
            shortDetail != null && Regex("(?i)half|end of").containsMatchIn(shortDetail) -> shortDetail
            period == null -> shortDetail ?: "Live"
            else -> (if (period > 4) (if (period == 5) "OT" else "${period - 4}OT") else "Q$period") + (clock?.let { " $it" } ?: "")
        }
        else -> shortDetail ?: ""
    }

    fun parse(text: String?, nowMs: Long): GameDetail? {
        val root = GameJson.parseObj(text) ?: return null
        return runCatching { parseRoot(root, nowMs) }.getOrNull()
    }

    private fun parseRoot(root: Map<*, *>, nowMs: Long): GameDetail? {
        val J = GameJson
        fun abbrOf(m: Map<*, *>?) = J.s(J.m(m, "team"), "abbreviation", 8)?.uppercase()
        val comp = J.list(J.m(root, "header"), "competitions", 2).firstOrNull() ?: return null
        val cs = J.list(comp, "competitors", 4)
        val hc = cs.firstOrNull { J.s(it, "homeAway") == "home" } ?: return null
        val ac = cs.firstOrNull { J.s(it, "homeAway") == "away" } ?: return null
        val status = J.m(comp, "status")
        val type = J.m(status, "type")
        val state = J.s(type, "state", 8) ?: "pre"
        val period = J.i(status, "period")
        val clock = J.s(status, "displayClock", 10)
        fun side(c: Map<*, *>, other: Map<*, *>): DetailSide {
            val t = J.m(c, "team")
            val abbr = abbrOf(c) ?: "?"
            val rec = J.list(c, "record", 4).firstOrNull { J.s(it, "type", 12) == "total" }?.let { J.s(it, "summary", 12) ?: J.s(it, "displayValue", 12) }
            val score = J.s(c, "score", 4)
            val win = c["winner"] == true || (state == "post" && c["winner"] == null &&
                (score?.toIntOrNull() ?: -1) > (J.s(other, "score", 4)?.toIntOrNull() ?: Int.MAX_VALUE))
            return DetailSide(abbr, J.s(t, "shortDisplayName", 30) ?: J.s(t, "name", 30) ?: J.s(t, "displayName", 40) ?: abbr,
                SchedJson.logo(t), score, rec, J.list(c, "linescores", 12).map { J.s(it, "displayValue", 4) ?: J.s(it, "value", 4) ?: "-" }, state == "post" && win)
        }
        val away = side(ac, hc); val home = side(hc, ac)
        val idToAbbr = mapOf(J.s(J.m(hc, "team"), "id", 12) to home.abbr, J.s(J.m(ac, "team"), "id", 12) to away.abbr)

        // Team stats by ESPN's stat name (the box score's team table).
        val bt = J.list(J.m(root, "boxscore"), "teams", 4)
        fun stats(abbr: String, fallback: Int): Map<String, String> =
            J.list(bt.firstOrNull { abbrOf(it) == abbr } ?: bt.getOrNull(fallback), "statistics", 80).mapNotNull { s -> J.s(s, "name", 60)?.let { n -> J.s(s, "displayValue", 16)?.let { n to it } } }.toMap()
        val sa = stats(away.abbr, 0); val sh = stats(home.abbr, 1)
        val rows = if (sa.isEmpty() && sh.isEmpty()) emptyList() else ROWS.mapNotNull { (n, label) ->
            if (sa[n] == null && sh[n] == null) null else DetailStat(label, sa[n] ?: "-", sh[n] ?: "-")
        }

        // Leaders per team: passing, rushing, receiving.
        val lt = J.list(root, "leaders", 4)
        fun leaders(abbr: String, fallback: Int): List<DetailLeader> {
            val t = lt.firstOrNull { abbrOf(it) == abbr } ?: lt.getOrNull(fallback) ?: return emptyList()
            val cats = J.list(t, "leaders", 12).associateBy { J.s(it, "name", 30) }
            return LEADERS.mapNotNull { (k, label) ->
                val l = J.list(cats[k], "leaders", 2).firstOrNull() ?: return@mapNotNull null
                val a = J.m(l, "athlete") ?: return@mapNotNull null
                val name = J.s(a, "shortName", 28) ?: J.s(a, "displayName", 28) ?: return@mapNotNull null
                DetailLeader(label, name, J.s(l, "displayValue", 40) ?: return@mapNotNull null)
            }
        }

        val scoring = J.list(root, "scoringPlays", 200).mapNotNull { p ->
            val text = J.s(p, "text", 160) ?: return@mapNotNull null
            val team = J.s(J.m(p, "team"), "abbreviation", 8)?.uppercase() ?: J.s(J.m(p, "team"), "id", 12)?.let { idToAbbr[it] }
            DetailScore(J.i(J.m(p, "period"), "number"), J.s(J.m(p, "clock"), "displayValue", 8), team, text, J.i(p, "awayScore"), J.i(p, "homeScore"))
        }.takeLast(SCORING_CAP)

        // Live: the current drive's last play (the scoreboard's copy is fresher; the page prefers it when it has one).
        val cur = if (state == "in") J.m(J.m(root, "drives"), "current") else null
        val last = J.list(cur, "plays", 60).lastOrNull()
        val dd = J.s(J.m(last, "end"), "downDistanceText", 40)?.takeIf { it.isNotBlank() }
        val poss = abbrOf(cur) ?: J.s(J.m(J.m(last, "end"), "team"), "id", 12)?.let { idToAbbr[it] }

        return GameDetail(state, status(state, J.s(type, "shortDetail", 40), period, clock), period, clock, away, home, rows,
            leaders(away.abbr, 0), leaders(home.abbr, 1), scoring, dd, if (state == "in") poss else null, J.s(last, "text", 200)?.trim(),
            clips(root, nowMs), J.i(J.m(J.m(root, "header"), "season"), "year"), J.i(J.m(J.m(root, "header"), "season"), "type"),
            J.i(J.m(root, "header"), "week"))
    }

    /** Words in a headline that mark a whole-game recap rather than one play ("...: Game Highlights", "Recap"). */
    private val RECAP = Regex("(?i)\\b(highlights|recap|full game)\\b")

    /** The game's recap among ESPN's clips (the longest whose headline says so), or null. */
    fun recap(clips: List<Clip>): Clip? = clips.filter { RECAP.containsMatchIn(it.headline) }.maxByOrNull { it.seconds ?: 0 }

    /** Scoring plays grouped by quarter label ("1st quarter" ... "Overtime"), in order. */
    fun byQuarter(s: List<DetailScore>): List<Pair<String, List<DetailScore>>> =
        s.groupBy { quarterName(it.period) }.toList()

    fun quarterName(p: Int?): String = when (p) {
        1 -> "1st quarter"; 2 -> "2nd quarter"; 3 -> "3rd quarter"; 4 -> "4th quarter"
        null -> "Scoring"
        else -> if (p == 5) "Overtime" else "Overtime ${p - 4}"
    }

    /** The line score's column heads: 1 2 3 4, then OT (OT2 ...), then T. */
    fun lineHeads(n: Int): List<String> = (1..n).map { if (it <= 4) "$it" else if (it == 5) "OT" else "OT${it - 4}" } + "T"
}

/**
 * The "Watch on YouTube" fallback when ESPN lists no clips: a YouTube search for the game's highlights. No API key and
 * no video id lookup (ids need YouTube's Data API); the YouTube TV app opens its search results for the words.
 */
object HighlightSearch {
    /** 1.48: only the NFL posts its own full game videos. */
    fun where(l: SportLeague): String = if (l == SportLeague.NFL) "The NFL's full game video, in the YouTube app" else "This game's highlights, in the YouTube app"

    /** "Bears vs Bills highlights Dec 19 2026" (the date the game was played, US Eastern, as YouTube titles use it). */
    fun query(awayName: String, homeName: String, startMs: Long): String {
        val d = java.time.Instant.ofEpochMilli(startMs).atZone(SchedTime.EASTERN).toLocalDate()
        val date = java.time.format.DateTimeFormatter.ofPattern("MMM d yyyy", java.util.Locale.US).format(d)
        return "${GameJson.clean(awayName, 40)} vs ${GameJson.clean(homeName, 40)} highlights $date"
    }

    /**
     * The NFL's own full-game video, nicknames and "Game Highlights" first (the owner's lead, 12/20): "Dolphins vs
     * Packers Game Highlights Week 15 2026", close to how the league's channel titles them. Postseason: no week
     * number. College football adds "College Football".
     */
    fun fullGame(awayShort: String, homeShort: String, nfl: Boolean, season: Int?, seasonType: Int?, week: Int?): String =
        listOfNotNull("${GameJson.clean(awayShort, 30)} vs ${GameJson.clean(homeShort, 30)} Game Highlights", if (nfl) null else "College Football",
            week?.takeIf { seasonType != 3 && it in 1..30 }?.let { "Week $it" }, season?.toString()).joinToString(" ")

    /** About how long a game runs, for when ESPN gives no end time. */
    const val GAME_MS = 210 * 60_000L
    /** The full video usually shows up a few hours after the game. */
    const val POSTED_WITHIN_MS = 2 * 3600_000L

    /** True while the game ended (start plus about 3.5 h) less than about 2 hours ago (1.42: was 4, longer than it takes): say the video may not be up yet. */
    fun maybeNotPosted(startMs: Long, nowMs: Long, endMs: Long? = null): Boolean = nowMs < (endMs ?: (startMs + GAME_MS)) + POSTED_WITHIN_MS

    const val NOT_YET = "The NFL usually posts the full video within a couple of hours."

    fun webUrl(q: String) = "https://www.youtube.com/results?search_query=" + java.net.URLEncoder.encode(q, "UTF-8")
}

/**
 * What the game page offers for highlights (1.41, owner, 12/20: "5 ... small highlights ... id
 * rather see one big highlight"). A finished game leads with ONE big tile: ESPN's own recap when its clips have one,
 * else the NFL's full-game video on YouTube; the short clips sit under it as "More clips". YouTube only for a finished
 * game: a live one keeps Watch as its action and its clips as "In-progress clips". Nothing before kickoff.
 */
object HighlightPlan {
    enum class Big { RECAP, YOUTUBE, NONE }
    data class Plan(val big: Big, val recap: Clip?, val more: List<Clip>, val live: Boolean) {
        /** The clips row's title. */
        val moreTitle get() = if (live) "In-progress clips (${more.size})" else "More clips (${more.size})"
    }

    fun plan(d: GameDetail?, phase: LiveLink.Phase): Plan {
        val clips = d?.clips.orEmpty()
        return when {
            phase == LiveLink.Phase.UPCOMING && d?.final != true -> Plan(Big.NONE, null, emptyList(), false)
            // Owner, 12/20, on a live game: no YouTube while it's on; Watch is the action, clips sit below.
            phase == LiveLink.Phase.LIVE || d?.live == true -> Plan(Big.NONE, null, clips, true)
            else -> GameDetailParse.recap(clips).let { r -> if (r != null) Plan(Big.RECAP, r, clips - r, false) else Plan(Big.YOUTUBE, null, clips, false) }
        }
    }
}

/** The highlight player's keys (pure, for the tests and the spec's key map). */
object ClipKeys {
    enum class Action { TOGGLE, BACK_10, AHEAD_10, NEXT, PREVIOUS, CLOSE, SHOW, NONE }
    const val SEEK_MS = 10_000L
    fun action(key: String): Action = when (key) {
        "Back" -> Action.CLOSE
        "Center", "Enter", "PlayPause", "Play", "Pause" -> Action.TOGGLE
        "Left", "Rewind" -> Action.BACK_10
        "Right", "FastForward" -> Action.AHEAD_10
        "Down", "Next" -> Action.NEXT
        "Up", "Previous" -> Action.PREVIOUS
        else -> Action.SHOW
    }
}
