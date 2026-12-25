package me.proctor.shieldplayer.game

/**
 * 1.46: the strip on a TV with no fantasy league (no home hub, or a hub without one): it's about the game on screen, from the
 * ESPN answers the companion already has (spec.md "1.46: the strip without fantasy"). Pure, tested in GameStripTest. The games
 * and the summary come in as the TV may show them (the spoiler delay already applied); nothing here fetches.
 */
object GameStrip {
    /** What the rest of the panel shows already, so the strip never says it again. */
    data class OnScreen(val awayLeaders: Boolean = false, val homeLeaders: Boolean = false, val scoring: Boolean = false)

    /** Characters that fit one line of the strip at 18 sp (and, bold at 20 sp, before a play wraps to a second line). */
    const val LINE_CHARS = 58
    const val BOLD_CHARS = 50

    /** The first page, or null when there's nothing to say that isn't on screen. */
    fun game(g: Game, s: Summary?, on: OnScreen, around: Around?, zone: java.util.TimeZone): StripText.Strip? {
        val l = (items(g, s, on, zone) + listOfNotNull(around?.takeIf { g.state != "pre" }?.let { "Around the league: " + pack(it.games, LINE_CHARS - 19).first }))
            // All of it is on screen already: said again rather than a bar with nothing in it. No strip only when there's nothing anywhere.
            .ifEmpty { items(g, s, OnScreen(), zone).take(2) }
        val first = l.firstOrNull() ?: return null
        // A play that takes two lines leaves room for one line under it.
        return StripText.Strip(first, l.getOrNull(1), null, false, l.getOrNull(2)?.takeIf { first.length <= BOLD_CHARS })
    }

    /** Compact's strip has the score and the last play already: who's leading the way, or the matchup before the start. */
    fun compact(g: Game, s: Summary?, zone: java.util.TimeZone): List<String> =
        if (g.state == "pre") before(g, s, OnScreen(), zone) else leaders(g, s?.full, OnScreen())

    private fun items(g: Game, s: Summary?, on: OnScreen, zone: java.util.TimeZone): List<String> {
        if (g.state == "pre") return before(g, s, on, zone)
        val who = leaders(g, s?.full, on)
        // Basketball scores every few seconds: its latest play says more than its latest basket.
        val scored = if (on.scoring || g.league == League.NBA) null else s?.full?.scoring?.lastOrNull()?.takeIf { it.text.isNotBlank() }
        val score = scored?.let { p -> "Last score (" + listOfNotNull(p.team, listOfNotNull(period(g.league, p.period), p.clock?.takeIf { g.league != League.MLB }).joinToString(" ").ifEmpty { null }).joinToString(", ") + "): ${p.text.trim()}" }
        val play = (g.lastPlay ?: s?.plays?.firstOrNull()?.text)?.trim()?.takeIf { it.isNotEmpty() && it != scored?.text?.trim() }?.let { "Last play: $it" }
        return if (g.final) who + listOfNotNull(score, play.takeIf { score == null }) else listOfNotNull(score, play) + who
    }

    /** Season leaders when ESPN has them and they aren't on screen; else the teams with their records, and when and where. */
    private fun before(g: Game, s: Summary?, on: OnScreen, zone: java.util.TimeZone): List<String> {
        val at = listOfNotNull(g.startMs?.let { CompanionText.localStart(it, zone) } ?: g.detail.trim().ifEmpty { null }, g.broadcast?.let { "On $it" }).joinToString("  \u00B7  ").ifEmpty { null }
        fun team(t: GameTeam) = t.displayName + (t.record?.let { " ($it)" } ?: "")
        return leaders(g, s?.full, on).ifEmpty { if (g.away.record != null || g.home.record != null || at != null) listOf("${team(g.away)} at ${team(g.home)}") else emptyList() } + listOfNotNull(at)
    }

    /** ESPN's category, and how its number reads after the name ("T. Hale 241 pass"). Null: ESPN's own label. */
    private fun wanted(l: League): List<Pair<String, String?>> = when (l) {
        League.NFL, League.NCAAF -> listOf("passingYards" to "pass", "rushingYards" to "rush", "receivingYards" to "rec")
        League.NBA -> listOf("points" to "PTS", "rebounds" to "REB", "assists" to "AST")
        League.NHL -> listOf("points" to "PTS", "goals" to "G", "assists" to "A", "saves" to "SV")
        League.MLB -> listOf("hits" to "H", "avg" to "AVG", "homeRuns" to "HR", "RBIs" to "RBI", "rbi" to "RBI", "strikeouts" to "K")
    }

    /** One line a team, for the teams whose leaders aren't on screen: "DEN: T. Hale 241 pass \u00B7 R. Cole 78 rush". */
    fun leaders(g: Game, f: FullSummary?, on: OnScreen): List<String> {
        if (f == null) return emptyList()
        fun line(abbr: String, l: List<Leader>): String? {
            val parts = wanted(g.league).mapNotNull { (cat, unit) ->
                val x = l.firstOrNull { it.category.equals(cat, true) } ?: return@mapNotNull null
                val n = x.stat.trim().substringBefore(' ')
                if (n.isEmpty() || n.toFloatOrNull() == 0f) null else "${x.name} $n ${unit ?: x.stat.substringAfter(' ', "")}".trim()
            }
            return pack(parts, LINE_CHARS - abbr.length - 2, "  \u00B7  ").first.ifEmpty { null }?.let { "$abbr: $it" }
        }
        return listOfNotNull(if (on.awayLeaders) null else line(g.away.abbr, f.awayLeaders), if (on.homeLeaders) null else line(g.home.abbr, f.homeLeaders))
    }

    private fun period(l: League, p: Int?): String? = when {
        p == null -> null
        l == League.MLB -> "Inn $p"
        p > l.periods() -> "OT"
        l == League.NHL -> "P$p"
        else -> "Q$p"
    }

    /** As many whole [parts] as fit [max] characters (always one), and the rest. */
    private fun pack(parts: List<String>, max: Int, sep: String = "  |  "): Pair<String, List<String>> {
        var out = ""; var n = 0
        for (p in parts) { val next = if (n == 0) p else out + sep + p; if (n > 0 && next.length > max) break; out = next; n++ }
        return out to parts.drop(n)
    }

    /** The same league's other games: those on now, else the rest of today's. [games]: one short text each, in order. */
    data class Around(val live: Boolean, val games: List<String>) {
        fun strip(): StripText.Strip {
            val (a, rest) = pack(games, LINE_CHARS)
            val (b, left) = pack(rest, LINE_CHARS)
            return StripText.Strip(if (live) "Around the league, on now" else "Around the league, later today", a, null, false, b.ifEmpty { null }?.let { if (left.isEmpty()) it else "$it  +${left.size}" })
        }
    }

    /**
     * [board]: the league's games as the companion last fetched them; [mine]: ids of games with one of the viewer's teams (first);
     * [shown]: a game as the TV may show it now (the spoiler delay), null when nothing is old enough: then no score is given.
     */
    fun around(g: Game, board: List<Game>, mine: Set<String>, shown: (Game) -> Game?, now: Long, zone: java.util.TimeZone): Around? {
        val order = compareBy<Game>({ it.id !in mine }, { it.startMs ?: Long.MAX_VALUE }, { it.id })
        val others = board.filter { it.league == g.league && it.id != g.id }.sortedWith(order)
        val on = others.filter { it.live }
        if (on.isNotEmpty()) return Around(true, on.map { x -> shown(x)?.takeIf { it.state != "pre" }?.let { "${it.scoreLine} ${GameZap.shortPeriod(it)}".trim() } ?: "${x.away.abbr} at ${x.home.abbr}" })
        fun day(ms: Long) = java.util.Calendar.getInstance(zone).run { timeInMillis = ms; get(java.util.Calendar.YEAR) * 1000 + get(java.util.Calendar.DAY_OF_YEAR) }
        val at = java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).apply { timeZone = zone }
        val later = others.filter { it.state == "pre" && it.startMs != null && it.startMs > now && day(it.startMs) == day(now) }
        return if (later.isEmpty()) null else Around(false, later.map { "${it.away.abbr} at ${it.home.abbr} ${at.format(java.util.Date(it.startMs!!))}" })
    }
}
