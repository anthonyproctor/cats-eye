package me.proctor.shieldplayer.game

/**
 * stadium (1.17): Game Companion "Full", the data and the rules, plain Kotlin so it runs in JVM tests
 * (docs/design/spec.md "stadium"). Everything comes from the ESPN summary the panel already fetches; every field is
 * optional, and a missing section is an empty list or null, which the view hides.
 */

/** Settings > Game Companion > Companion style. */
enum class CompanionStyle(val label: String) {
    FULL("Full"), COMPACT("Compact"), CHIP("Chip only");

    companion object {
        /** Full on a TV whose display has a 3840-wide mode (a 4K TV), else Compact. */
        fun defaultFor(maxModeWidthPx: Int) = if (maxModeWidthPx >= 3840) FULL else COMPACT
        fun parse(s: String?) = entries.firstOrNull { it.name == s }
    }
}

data class Leader(val category: String, val name: String, val position: String?, val stat: String, val detail: String?, val headshot: String?) {
    /** "141 YDS · 11/19, 1 TD" */
    val statLine get() = listOfNotNull(stat, detail).joinToString(" · ")
    val initials get() = name.split(' ', '.').filter { it.isNotBlank() }.let { p -> (p.firstOrNull()?.take(1).orEmpty() + (p.drop(1).lastOrNull()?.take(1).orEmpty())).uppercase() }
}

/** One paired bar: the label, both display values and the numbers behind the bar. */
data class Dominance(val label: String, val away: String, val home: String, val awayNum: Float, val homeNum: Float) {
    /** The away team's share of the bar, 0..1 (half and half when both are 0). */
    val awayShare get() = if (awayNum + homeNum <= 0f) 0.5f else (awayNum / (awayNum + homeNum)).coerceIn(0f, 1f)
}

/** [x] is the share of regulation elapsed when it happened (0..1, past 1 in overtime). */
data class ScoringPlay(val period: Int?, val clock: String?, val team: String?, val text: String, val awayScore: Int?, val homeScore: Int?, val x: Float?) {
    val key get() = "$period|$clock|$team|${text.take(30)}"
}

data class Drive(val team: String?, val x0: Float, val x1: Float, val score: Boolean, val result: String?)

data class FullSummary(
    val awayLeaders: List<Leader>, val homeLeaders: List<Leader>,
    val dominance: List<Dominance>,
    val awayLine: List<String>, val homeLine: List<String>,
    /** Home win %, oldest first, at most [FullParse.WP_POINTS] points; empty when ESPN has none (NHL). */
    val winProb: List<Float>,
    /** Oldest first. */
    val scoring: List<ScoringPlay>,
    val drives: List<Drive>,
    val redZone: Boolean?,
    val awayColor: Long?, val homeColor: Long?,
    val regulation: Int,
) {
    val weight: Long get() = 200L + 2L * ((awayLeaders + homeLeaders).sumOf { it.name.length + it.stat.length + (it.detail?.length ?: 0) + (it.headshot?.length ?: 0) + 20 } +
        dominance.size * 40 + scoring.sumOf { it.text.length + 30 } + drives.size * 30 + winProb.size * 4 + (awayLine.size + homeLine.size) * 4)
}

/** How many periods a game has in regulation, and how long each is (seconds; 0 when there is no clock). */
fun League.periods() = when (this) { League.NHL -> 3; League.MLB -> 9; else -> 4 }
fun League.periodSeconds() = when (this) { League.NBA -> 12 * 60; League.NHL -> 20 * 60; League.MLB -> 0; else -> 15 * 60 }

object FullParse {
    const val WP_POINTS = 64
    const val SCORING_CAP = 300
    const val DRIVES_CAP = 40
    const val LEADERS_CAP = 5

    /** "9:04" or "2.5" (seconds left in the period) to seconds; null when it isn't a clock. */
    fun clockSeconds(s: String?): Float? {
        if (s.isNullOrBlank() || s.length > 8) return null
        val m = Regex("^(\\d{1,2}):(\\d{2})(?:\\.\\d+)?$").find(s.trim())
        if (m != null) return m.groupValues[1].toFloat() * 60 + m.groupValues[2].toFloat()
        return s.trim().toFloatOrNull()?.takeIf { it >= 0f && it < 3600f }
    }

    /** Share of regulation elapsed at [period] with [clock] left; overtime runs past 1. MLB: the middle of the inning. */
    fun elapsed(league: League, period: Int?, clock: String?): Float? {
        val p = period?.takeIf { it in 1..20 } ?: return null
        val n = league.periods(); val len = league.periodSeconds()
        if (len == 0) return ((p - 0.5f) / n)
        val left = (clockSeconds(clock) ?: return (p - 0.5f) / n).coerceIn(0f, len.toFloat())
        val periodLen = if (p > n && league == League.NHL) 5 * 60f else if (p > n) (if (league == League.NBA) 5 * 60f else 10 * 60f) else len.toFloat()
        val inPeriod = ((periodLen - left.coerceAtMost(periodLen)) / periodLen)
        return (p - 1 + inPeriod) / n
    }

    /** "fb4f14" to 0xFFFB4F14, only when bright enough to see on the dark panel. */
    fun teamColor(hex: String?): Long? {
        val h = hex?.trim()?.removePrefix("#")?.takeIf { it.matches(Regex("[0-9a-fA-F]{6}")) } ?: return null
        val v = h.toLong(16)
        val r = (v shr 16) and 0xFF; val g = (v shr 8) and 0xFF; val b = v and 0xFF
        val lum = 0.2126 * r + 0.7152 * g + 0.0722 * b
        return if (lum < 45) null else 0xFF000000L or v
    }

    /** Headshots only from ESPN's CDN, through its resizer (about 8 KB instead of 250 KB). */
    fun headshot(href: String?): String? {
        val u = href?.let { runCatching { java.net.URI(it) }.getOrNull() } ?: return null
        if (u.scheme != "https" || u.host != "a.espncdn.com" || u.userInfo != null || u.port != -1 || u.rawQuery != null) return null
        val path = u.rawPath ?: return null
        if (!path.matches(Regex("/i/headshots/[a-z-]{2,20}/players/full/[0-9]{1,12}\\.png"))) return null
        return "https://a.espncdn.com/combiner/i?img=$path&w=96&h=70"
    }

    private fun num(s: String?): Float? = s?.trim()?.removeSuffix("%")?.toFloatOrNull()
    /** "5-14" or "20/39" to 5/14; "29:44" to seconds; "52" to 52. */
    fun statNumber(s: String?): Float? {
        val t = s?.trim() ?: return null
        Regex("^(\\d+)[-/](\\d+)$").find(t)?.let { m -> val a = m.groupValues[1].toFloat(); val b = m.groupValues[2].toFloat(); return if (b <= 0f) 0f else a / b }
        Regex("^(\\d{1,3}):(\\d{2})$").find(t)?.let { m -> return m.groupValues[1].toFloat() * 60 + m.groupValues[2].toFloat() }
        return num(t)
    }

    private class Want(val label: String, val names: List<String>)
    private fun wants(league: League): List<Want> = when (league) {
        League.NFL, League.NCAAF -> listOf(Want("Total yards", listOf("totalYards")), Want("Passing yards", listOf("netPassingYards")),
            Want("Rushing yards", listOf("rushingYards")), Want("3rd down", listOf("thirdDownEff")), Want("Turnovers", listOf("turnovers")),
            Want("Possession", listOf("possessionTime")))
        League.NBA -> listOf(Want("FG %", listOf("fieldGoalPct")), Want("3PT %", listOf("threePointFieldGoalPct")), Want("Rebounds", listOf("totalRebounds")),
            Want("Assists", listOf("assists")), Want("Turnovers", listOf("totalTurnovers", "turnovers")), Want("Paint points", listOf("pointsInPaint")))
        League.NHL -> listOf(Want("Shots", listOf("shotsTotal")), Want("Saves", listOf("__saves")), Want("Hits", listOf("hits")),
            Want("Faceoffs won", listOf("faceoffsWon")), Want("Power play", listOf("__pp")), Want("Blocked shots", listOf("blockedShots")))
        League.MLB -> listOf(Want("Hits", listOf("hits")), Want("Runs", listOf("runs")), Want("Errors", listOf("errors")))
    }

    /** Parses the Full view's sections from a summary answer already parsed by [GameJson.parseObj]. Never throws. */
    fun parse(root: Map<*, *>, league: League, awayAbbr: String, homeAbbr: String): FullSummary? = runCatching { parseOrThrow(root, league, awayAbbr, homeAbbr) }.getOrNull()

    private fun parseOrThrow(root: Map<*, *>, league: League, awayAbbr: String, homeAbbr: String): FullSummary {
        val J = GameJson
        fun abbrOf(m: Map<*, *>?) = J.s(J.m(m, "team"), "abbreviation", 6)?.uppercase()

        // Header: line scores, team ids (plays name teams by id), colors.
        val comp = J.list(J.m(root, "header"), "competitions", 2).firstOrNull()
        val cs = J.list(comp, "competitors", 4)
        fun competitor(abbr: String, side: String) = cs.firstOrNull { abbrOf(it) == abbr } ?: cs.firstOrNull { J.s(it, "homeAway") == side }
        val hc = competitor(homeAbbr, "home"); val ac = competitor(awayAbbr, "away")
        val idToAbbr = mapOf(J.s(J.m(hc, "team"), "id", 12) to homeAbbr, J.s(J.m(ac, "team"), "id", 12) to awayAbbr)
        fun line(c: Map<*, *>?) = J.list(c, "linescores", 12).map { J.s(it, "displayValue", 4) ?: J.s(it, "value", 4) ?: "-" }

        // Leaders: per team, one row per category (its first leader).
        val leaderTeams = J.list(root, "leaders", 4)
        fun leaders(abbr: String, fallback: Int): List<Leader> {
            val t = leaderTeams.firstOrNull { abbrOf(it) == abbr } ?: leaderTeams.getOrNull(fallback) ?: return emptyList()
            return J.list(t, "leaders", 12).mapNotNull { cat ->
                val l = J.list(cat, "leaders", 3).firstOrNull() ?: return@mapNotNull null
                val a = J.m(l, "athlete") ?: return@mapNotNull null
                val name = J.s(a, "shortName", 28) ?: J.s(a, "displayName", 28) ?: return@mapNotNull null
                val catName = J.s(cat, "name", 30) ?: ""
                val ms = J.m(l, "mainStat")
                val stat = ms?.let { m -> J.s(m, "value", 10)?.let { v -> listOfNotNull(v, J.s(m, "label", 8)).joinToString(" ") } }
                    ?: J.s(l, "displayValue", 24)?.let { v -> abbrFor(catName)?.let { "$v $it" } ?: v } ?: return@mapNotNull null
                Leader(catName, name, J.s(J.m(a, "position"), "abbreviation", 4), stat, J.s(l, "summary", 30)?.takeIf { ms != null }, headshot(J.s(J.m(a, "headshot"), "href", 200)))
            }.take(LEADERS_CAP)
        }
        // NHL: the goalie with the most saves, from the box score's player tables.
        val players = J.list(J.m(root, "boxscore"), "players", 4)
        fun goalie(abbr: String, fallback: Int): Leader? {
            val t = players.firstOrNull { abbrOf(it) == abbr } ?: players.getOrNull(fallback) ?: return null
            val g = J.list(t, "statistics", 8).firstOrNull { J.s(it, "name", 20) == "goalies" } ?: return null
            val keys = (g["keys"] as? List<*>)?.map { it as? String }.orEmpty()
            val si = keys.indexOf("saves").takeIf { it >= 0 } ?: return null
            return J.list(g, "athletes", 6).mapNotNull { e ->
                val st = (e["stats"] as? List<*>)?.getOrNull(si) as? String ?: return@mapNotNull null
                val a = J.m(e, "athlete") ?: return@mapNotNull null
                val n = st.trim().toIntOrNull() ?: return@mapNotNull null
                Leader("saves", J.s(a, "shortName", 28) ?: J.s(a, "displayName", 28) ?: return@mapNotNull null, J.s(J.m(a, "position"), "abbreviation", 4) ?: "G", "$n SV", null, headshot(J.s(J.m(a, "headshot"), "href", 200))) to n
            }.maxByOrNull { it.second }?.first
        }
        val awayLeaders = (leaders(awayAbbr, 0) + listOfNotNull(if (league == League.NHL) goalie(awayAbbr, 0) else null)).take(LEADERS_CAP)
        val homeLeaders = (leaders(homeAbbr, 1) + listOfNotNull(if (league == League.NHL) goalie(homeAbbr, 1) else null)).take(LEADERS_CAP)

        // Team dominance from the box score's team statistics, by ESPN's stat name.
        val bt = J.list(J.m(root, "boxscore"), "teams", 4)
        fun stats(abbr: String, fallback: Int): Map<String, String> =
            J.list(bt.firstOrNull { abbrOf(it) == abbr } ?: bt.getOrNull(fallback), "statistics", 80).mapNotNull { s -> J.s(s, "name", 80)?.let { n -> J.s(s, "displayValue", 16)?.let { n to it } } }.toMap()
        val sa = stats(awayAbbr, 0); val sh = stats(homeAbbr, 1)
        fun derived(name: String, mine: Map<String, String>, theirs: Map<String, String>, theirScore: String?): String? = when (name) {
            "__saves" -> { val shots = theirs["shotsTotal"]?.toIntOrNull(); val goals = theirScore?.toIntOrNull(); if (shots != null && goals != null) (shots - goals).coerceAtLeast(0).toString() else null }
            "__pp" -> mine["powerPlayGoals"]?.let { g -> mine["powerPlayOpportunities"]?.let { o -> "$g/$o" } }
            else -> mine[name]
        }
        val awayScore = J.s(ac, "score", 4); val homeScore = J.s(hc, "score", 4)
        val dominance = if (sa.isEmpty() || sh.isEmpty()) emptyList() else wants(league).mapNotNull { w ->
            val n = w.names.firstOrNull { derived(it, sa, sh, homeScore) != null } ?: return@mapNotNull null
            val av = derived(n, sa, sh, homeScore) ?: return@mapNotNull null
            val hv = derived(n, sh, sa, awayScore) ?: return@mapNotNull null
            val an = statNumber(av) ?: return@mapNotNull null; val hn = statNumber(hv) ?: return@mapNotNull null
            Dominance(w.label, av, hv, an, hn)
        }

        // Win probability: home %, thinned to at most WP_POINTS (always keeping the newest).
        val wpAll = (root["winprobability"] as? List<*>)?.asSequence()?.take(2000)?.mapNotNull { (it as? Map<*, *>)?.get("homeWinPercentage") as? Number }
            ?.map { it.toFloat().coerceIn(0f, 1f) }?.toList().orEmpty()
        val winProb = if (wpAll.size <= WP_POINTS) wpAll else (0 until WP_POINTS).map { i -> wpAll[(i.toLong() * (wpAll.size - 1) / (WP_POINTS - 1)).toInt()] }

        // Scoring plays: football has its own list; basketball and hockey flag them in plays.
        fun scoring(p: Map<*, *>): ScoringPlay? {
            val text = J.s(p, "text", 200) ?: return null
            val period = J.i(J.m(p, "period"), "number"); val clock = J.s(J.m(p, "clock"), "displayValue", 8)
            val team = abbrOf(p) ?: J.s(J.m(p, "team"), "id", 12)?.let { idToAbbr[it] }
            return ScoringPlay(period, clock, team, text, J.i(p, "awayScore"), J.i(p, "homeScore"), elapsed(league, period, clock))
        }
        val scoringRaw = J.list(root, "scoringPlays", SCORING_CAP).ifEmpty {
            ((root["plays"] as? List<*>)?.asSequence()?.take(3000)?.filterIsInstance<Map<*, *>>()?.filter { it["scoringPlay"] == true }?.toList().orEmpty()).takeLast(SCORING_CAP)
        }
        val scoringList = scoringRaw.mapNotNull(::scoring)

        // NFL drives: who had the ball across the game, for the ribbon under the flow line.
        val dr = J.m(root, "drives")
        val drives = (J.list(dr, "previous", DRIVES_CAP) + listOfNotNull(J.m(dr, "current"))).takeLast(DRIVES_CAP).mapNotNull { d ->
            val s = J.m(d, "start"); val e = J.m(d, "end")
            val x0 = elapsed(league, J.i(J.m(s, "period"), "number"), J.s(J.m(s, "clock"), "displayValue", 8)) ?: return@mapNotNull null
            val x1 = elapsed(league, J.i(J.m(e, "period"), "number"), J.s(J.m(e, "clock"), "displayValue", 8)) ?: x0
            Drive(J.s(J.m(d, "team"), "abbreviation", 6)?.uppercase(), x0, maxOf(x0, x1), d["isScore"] == true, J.s(d, "shortDisplayResult", 12))
        }

        val sit = J.m(root, "situation")
        val redZone = (sit?.get("isRedZone") as? Boolean)
        fun color(c: Map<*, *>?) = teamColor(J.s(J.m(c, "team"), "color", 8)) ?: teamColor(J.s(J.m(c, "team"), "alternateColor", 8))
        return FullSummary(awayLeaders, homeLeaders, dominance, line(ac), line(hc), winProb, scoringList, drives, redZone, color(ac), color(hc), league.periods())
    }

    private fun abbrFor(category: String) = when (category) { "goals" -> "G"; "assists" -> "A"; "points" -> "PTS"; "saves" -> "SV"; else -> null }

    /** Red zone for football: ESPN's flag when the summary has it, else "1st & 10 at KC 15" with the other team's ball. */
    fun redZone(league: League, flag: Boolean?, downDistance: String?, possession: String?): Boolean {
        if (league != League.NFL && league != League.NCAAF) return false
        if (flag != null) return flag
        val m = Regex("at ([A-Z]{2,4}) (\\d{1,2})$").find(downDistance?.trim().orEmpty()) ?: return false
        return possession != null && m.groupValues[1] != possession && m.groupValues[2].toInt() <= 20
    }
}

/** Points for the charts, computed once per data change (never per frame). Coordinates are 0..1. */
object FullCharts {
    data class Pt(val x: Float, val y: Float)

    /**
     * Game flow: the score margin as a step line across the game. y = 0.5 is level; 1.23 (owner read the old chart
     * backwards, ESPN's convention): the away team is the TOP edge and home the BOTTOM edge, so the line moves toward
     * the team that leads (up is away ahead). Scaled to the biggest lead (at least [minScale] points). The x domain is
     * regulation, or longer in overtime.
     */
    fun flow(scoring: List<ScoringPlay>, now: Float?, minScale: Int = 7): Pair<List<Pt>, List<Pt>> {
        val ps = scoring.filter { it.x != null && it.awayScore != null && it.homeScore != null }
        val maxX = maxOf(1f, now ?: 0f, ps.maxOfOrNull { it.x!! } ?: 0f)
        val scale = maxOf(minScale, ps.maxOfOrNull { kotlin.math.abs(it.homeScore!! - it.awayScore!!) } ?: 0).toFloat()
        fun y(margin: Int) = 0.5f + 0.5f * (margin / scale) * 0.9f // margin is home less away: home ahead goes down
        val line = ArrayList<Pt>(ps.size * 2 + 2); val dots = ArrayList<Pt>(ps.size)
        var last = y(0); line += Pt(0f, last)
        for (p in ps) {
            val x = p.x!! / maxX; val ny = y(p.homeScore!! - p.awayScore!!)
            line += Pt(x, last); line += Pt(x, ny); dots += Pt(x, ny); last = ny
        }
        line += Pt(((now ?: ps.lastOrNull()?.x ?: 0f) / maxX).coerceIn(line.last().x, 1f), last)
        return line to dots
    }

    /** Win probability sparkline: away at the top edge, home at the bottom (1.23), so y is the home %: the line moves toward the favourite. */
    fun winProb(points: List<Float>): List<Pt> = if (points.size < 2) emptyList() else points.mapIndexed { i, v -> Pt(i / (points.size - 1f), v) }
}

/** Where everything sits in Full mode (any unit: px or dp). The video keeps 16:9 and is centered; nothing is black. */
object FullLayout {
    const val VIDEO_SHARE = 0.64f
    const val WIDE_SHARE = 0.73f
    const val TOP_SHARE = 0.20f
    const val TEXT_MIN_SP = 16

    data class Box(val x: Float, val y: Float, val w: Float, val h: Float) { val area get() = w * h; val right get() = x + w; val bottom get() = y + h }
    data class Full(val video: Box, val left: Box, val right: Box, val top: Box, val strip: Box, val screenW: Float, val screenH: Float) {
        val blackShare get() = 1f - (video.area + left.area + right.area + top.area + strip.area) / (screenW * screenH)
        val videoWidthShare get() = video.w / screenW
        val topShare get() = top.h / screenH
    }

    /**
     * The U: columns of equal width at each side, full height; the top bar between them; the video under it, centered;
     * the strip under the video. With [whole] the sizes are whole units with an even split (pixels).
     */
    fun compute(w: Float, h: Float, share: Float = VIDEO_SHARE, top: Float = TOP_SHARE, whole: Boolean = false, strip: Boolean = true): Full {
        // 1.46: nothing to put in the strip: the video takes its room (the columns narrow to 13.5%, enough for the score).
        if (!strip) {
            val vw = (w * WIDE_SHARE).let { if (whole) kotlin.math.floor(it / 2f) * 2f else it }
            val vh = (vw * 9f / 16f).let { if (whole) kotlin.math.round(it) else it }
            val cw = (w - vw) / 2f
            return Full(Box(cw, h - vh, vw, vh), Box(0f, 0f, cw, h), Box(cw + vw, 0f, w - cw - vw, h), Box(cw, 0f, vw, h - vh), Box(cw, h, vw, 0f), w, h)
        }
        var vw = w * share
        var th = h * top
        if (whole) { vw = (kotlin.math.floor(vw / 2f) * 2f); th = kotlin.math.floor(th) }
        var vh = vw * 9f / 16f
        if (whole) vh = kotlin.math.round(vh)
        if (th + vh > h) { vh = h - th; vw = vh * 16f / 9f; if (whole) vw = kotlin.math.floor(vw / 2f) * 2f }
        val cw = (w - vw) / 2f
        val video = Box(cw, th, vw, vh)
        return Full(video, Box(0f, 0f, cw, h), Box(cw + vw, 0f, w - cw - vw, h), Box(cw, 0f, vw, th), Box(cw, th + vh, vw, h - th - vh), w, h)
    }

    // Fixed row heights (dp) so what fits is decided here, never by shrinking text below 16 sp.
    const val PAD_DP = 8f
    const val HEADER_DP = 52f
    const val TITLE_DP = 24f
    const val LEADER_DP = 44f
    const val DOMINANCE_DP = 40f
    const val PLAY_DP = 68f

    data class Fit(val leaders: Int, val dominance: Int, val plays: Int)

    /** 1.23: a 16 sp line of the right column's Fantasy or Bets list is 20 dp; each item has 4 dp under it. */
    const val SIDE_LINE_DP = 20f
    const val SIDE_GAP_DP = 4f

    /** How many 16 sp lines [text] takes in a column [widthDp] wide (about 8.6 dp a character, a little generous). */
    fun linesFor(text: String, widthDp: Float): Int {
        // Review B 7: about 9.6 dp a character, so a word wrap never leaves the last line cut with an ellipsis.
        val perLine = maxOf(8, ((widthDp) / 9.6f).toInt())
        return text.split('\n').sumOf { maxOf(1, (it.length + perLine - 1) / perLine) }
    }

    /** How many items from [from] fit in a column [h] dp tall under the team header and the list's title. */
    fun sideFit(h: Float, itemLines: List<Int>, from: Int): Int {
        var left = h - 2 * PAD_DP - HEADER_DP - TITLE_DP
        var n = 0
        for (i in from until itemLines.size) {
            val need = itemLines[i] * SIDE_LINE_DP + SIDE_GAP_DP
            if (need > left) break
            left -= need; n++
        }
        return n
    }

    /**
     * How many leaders (the same on both sides), dominance rows and scoring plays fit in a column [h] dp tall, given
     * how many of each there are. Leaders give way first (5, 4, 3), then dominance rows; plays take what's left.
     */
    fun fit(h: Float, awayLeaders: Int, homeLeaders: Int, dominance: Int, plays: Int): Fit {
        val inner = h - 2 * PAD_DP - HEADER_DP
        fun leadersBlock(n: Int) = if (n > 0) TITLE_DP + n * LEADER_DP else 0f
        fun domBlock(n: Int) = if (n > 0) TITLE_DP + n * DOMINANCE_DP else 0f
        val most = maxOf(awayLeaders, homeLeaders).coerceAtMost(FullParse.LEADERS_CAP)
        var lead = most; var dom = dominance
        val minLead = minOf(3, most)
        while (lead > minLead && leadersBlock(lead) + domBlock(dom) > inner) lead--
        while (dom > 0 && leadersBlock(lead) + domBlock(dom) > inner) dom--
        while (lead > 0 && leadersBlock(lead) + domBlock(dom) > inner) lead--
        val leftLeft = inner - leadersBlock(minOf(lead, awayLeaders))
        val p = if (plays == 0 || leftLeft < TITLE_DP + PLAY_DP) 0 else minOf(plays, ((leftLeft - TITLE_DP) / PLAY_DP).toInt())
        return Fit(lead, dom, p)
    }
}

object FullRules {
    /**
     * Refresh pace with the Full panel open (the app in the foreground; GameData refuses otherwise): 15 s while the
     * clock runs, 60 s at a break, 5 minutes before the start, 10 minutes after FINAL.
     */
    fun refreshMs(state: String?, detail: String?): Long = when (state) {
        "in" -> if (isBreak(detail)) 60_000L else 15_000L
        "post" -> 10 * 60_000L
        else -> 5 * 60_000L
    }

    fun isBreak(detail: String?): Boolean {
        val d = detail?.lowercase() ?: return false
        return "halftime" in d || d.startsWith("end of") || d.startsWith("end ") || "intermission" in d || "delay" in d || "suspended" in d
    }
}

/**
 * 1.23: what Full's right column shows under the home team's header. Team stats (leaders and dominance, as before),
 * the fantasy lineup, or the Bets list. Show in the top bar steps through them.
 */
enum class FullSide(val label: String) {
    STATS("Stats"), FANTASY("Fantasy"), BETS("Bets");

    /** The next view of those there are. */
    fun next(fantasy: Boolean, betting: Betting): FullSide = views(fantasy, betting).let { v -> v[(v.indexOf(this) + 1) % v.size] }

    companion object {
        /** Fantasy only when the Fantasy feed is there for an NFL game; Bets only with betting on (1.46). */
        fun views(fantasy: Boolean, betting: Betting): List<FullSide> = entries.filter { when (it) { STATS -> true; FANTASY -> fantasy; BETS -> betting.shown } }
    }
}

/** Full mode's glanceable focus model: the video keeps focus; arrows reach into a side or the top bar. Pure. */
object FullFocus {
    /** 1.23: STRIP is the strip under the video (Down from the video; Left and Right flip its pages). */
    enum class Zone { VIDEO, LEFT, RIGHT, TOP, STRIP }
    enum class Key { UP, DOWN, LEFT, RIGHT, OK, BACK, MENU, OTHER }
    enum class Effect { NONE, TO_VIDEO, CLOSE, ACTIVATE, TOGGLE_STYLE, PASS, PAGE_BACK, PAGE_ON }
    /** Top bar actions, left to right. */
    /** 1.23: "Compact view" became "Compact" to make room for Other games and the right column's view (Show). */
    enum class Action(val label: String) { COMPACT("Compact"), SLOWER("Slower"), FASTER("Faster"), PICK("Pick game"), GAMES("Other games"), SIDE("Show");
        companion object {
            /** 1.46: Show (the last one) is there only when the right column has something else to show. */
            fun count(views: Int) = if (views > 1) entries.size else entries.size - 1
        }
    }
    data class S(val zone: Zone, val leftRow: Int = 0, val rightRow: Int = 0, val action: Int = 0)

    /** [leftRows]/[rightRows]: how far each column scrolls (0 when everything shows). [actions]: how many the top bar has. */
    fun press(s: S, k: Key, leftRows: Int, rightRows: Int, actions: Int = Action.entries.size, strip: Boolean = true): Pair<S, Effect> = when (s.zone) {
        Zone.VIDEO -> when (k) {
            Key.LEFT -> s.copy(zone = Zone.LEFT) to Effect.NONE
            Key.RIGHT -> s.copy(zone = Zone.RIGHT) to Effect.NONE
            Key.UP -> s.copy(zone = Zone.TOP, action = 0) to Effect.NONE
            // Living-room test #5: no arrow zaps while the panel is open. 1.23 (owner): Down focuses the strip, whose pages
            // Left and Right flip; the scoring plays are still Left.
            Key.DOWN -> (if (strip) s.copy(zone = Zone.STRIP) else s) to Effect.NONE
            Key.BACK -> s to Effect.CLOSE
            else -> s to Effect.PASS // OK shows the player's bar, Menu opens its picker; channel and media keys
        }
        Zone.LEFT -> when (k) {
            Key.UP -> s.copy(leftRow = maxOf(0, s.leftRow - 1)) to Effect.NONE
            Key.DOWN -> s.copy(leftRow = minOf(maxOf(0, leftRows), s.leftRow + 1)) to Effect.NONE
            Key.RIGHT, Key.BACK -> s.copy(zone = Zone.VIDEO) to Effect.TO_VIDEO
            Key.MENU -> s to Effect.TOGGLE_STYLE
            Key.LEFT, Key.OK -> s to Effect.NONE
            Key.OTHER -> s to Effect.PASS
        }
        Zone.RIGHT -> when (k) {
            Key.UP -> s.copy(rightRow = maxOf(0, s.rightRow - 1)) to Effect.NONE
            Key.DOWN -> s.copy(rightRow = minOf(maxOf(0, rightRows), s.rightRow + 1)) to Effect.NONE
            Key.LEFT, Key.BACK -> s.copy(zone = Zone.VIDEO) to Effect.TO_VIDEO
            Key.MENU -> s to Effect.TOGGLE_STYLE
            Key.RIGHT, Key.OK -> s to Effect.NONE
            Key.OTHER -> s to Effect.PASS
        }
        Zone.STRIP -> when (k) {
            Key.LEFT -> s to Effect.PAGE_BACK
            Key.RIGHT -> s to Effect.PAGE_ON
            Key.UP, Key.BACK -> s.copy(zone = Zone.VIDEO) to Effect.TO_VIDEO
            Key.MENU -> s to Effect.TOGGLE_STYLE
            Key.DOWN, Key.OK -> s to Effect.NONE
            Key.OTHER -> s to Effect.PASS
        }
        Zone.TOP -> when (k) {
            Key.LEFT -> s.copy(action = maxOf(0, s.action - 1)) to Effect.NONE
            Key.RIGHT -> s.copy(action = minOf(actions - 1, s.action + 1)) to Effect.NONE
            Key.OK -> s to Effect.ACTIVATE
            Key.DOWN, Key.BACK -> s.copy(zone = Zone.VIDEO) to Effect.TO_VIDEO
            Key.MENU -> s to Effect.TOGGLE_STYLE
            Key.UP -> s to Effect.NONE
            Key.OTHER -> s to Effect.PASS
        }
    }
}
