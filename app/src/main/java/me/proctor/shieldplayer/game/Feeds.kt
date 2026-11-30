package me.proctor.shieldplayer.game

/**
 * 1.9 Bets and Fantasy, display only. They come from the household's Pi hub (its feeds fetcher holds the logins; this
 * TV never does), already trimmed to a fixed schema. The TV only filters them to the game on screen.
 */
data class BetRow(val ticker: String, val title: String, val side: String, val count: Int, val avgPrice: Int?, val lastPrice: Int?, val status: String, val result: String)
data class FantasyRow(val player: String, val proTeam: String, val position: String, val slot: String, val projected: Double?, val actual: Double?)
/** This week's fantasy matchup: his team's score and the opponent's (live when ESPN has it), projections if any. */
data class Matchup(val period: Int, val score: Double?, val projected: Double?, val oppName: String, val oppScore: Double?, val oppProjected: Double?)
data class FeedView<T>(val rows: List<T>, val needsLogin: Boolean, val stale: Boolean, val matchup: Matchup? = null)

object FeedParse {
    private val MONTHS = listOf("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC")
    /** ESPN and the betting side spell a few teams differently. */
    private val ALIASES = mapOf("WSH" to listOf("WAS"), "WAS" to listOf("WSH"), "JAX" to listOf("JAC"), "LAR" to listOf("LA"), "GS" to listOf("GSW"),
        "NY" to listOf("NYK"), "SA" to listOf("SAS"), "UTAH" to listOf("UTA"), "NO" to listOf("NOP"), "CHW" to listOf("CWS"), "ATH" to listOf("OAK"))

    private fun data(m: Map<*, *>?) = m?.get("data") as? Map<*, *>
    private fun stale(m: Map<*, *>?) = m?.get("stale") == true
    private fun n(v: Any?) = (v as? Number)?.toInt()

    fun bets(m: Map<*, *>?): FeedView<BetRow>? = data(m)?.let { d ->
        FeedView(GameJson.list(d, "rows", 100).mapNotNull { r ->
            BetRow(GameJson.s(r, "ticker", 64) ?: return@mapNotNull null, GameJson.s(r, "title", 120) ?: "", GameJson.s(r, "side", 4) ?: "",
                n(r["count"]) ?: 0, n(r["avg_price"]), n(r["last_price"]), GameJson.s(r, "status", 20) ?: "", GameJson.s(r, "result", 10) ?: "")
        }, GameJson.s(d, "error") == "auth", stale(m))
    }

    fun fantasy(m: Map<*, *>?): FeedView<FantasyRow>? = data(m)?.let { d ->
        FeedView(GameJson.list(d, "rows", 30).map { r ->
            FantasyRow(GameJson.s(r, "player", 40) ?: "", GameJson.s(r, "pro_team", 6) ?: "", GameJson.s(r, "position", 6) ?: "", GameJson.s(r, "slot", 10) ?: "",
                (r["projected"] as? Number)?.toDouble(), (r["actual"] as? Number)?.toDouble())
        }, GameJson.s(d, "error") == "auth", stale(m), matchup(d["matchup"] as? Map<*, *>))
    }

    private fun d(v: Any?) = (v as? Number)?.toDouble()
    private fun matchup(x: Map<*, *>?): Matchup? = x?.let {
        Matchup(n(it["period"]) ?: return null, d(it["score"]), d(it["projected"]), GameJson.s(it, "opp_name", 40) ?: "", d(it["opp_score"]), d(it["opp_projected"]))
    }

    /** "You 112.4 vs Gridiron Gang 98.1  ·  proj 120.3 to 101.0" (a bye: "You 112.4, no opponent this week"). */
    fun matchupLine(mu: Matchup): String {
        fun f(v: Double?) = v?.let { "%.1f".format(java.util.Locale.US, it) } ?: "0.0"
        val head = if (mu.oppName.isEmpty() && mu.oppScore == null) "You ${f(mu.score)}, no opponent this week"
            else "You ${f(mu.score)} vs ${mu.oppName.ifEmpty { "Opponent" }} ${f(mu.oppScore)}"
        val proj = if (mu.projected != null || mu.oppProjected != null) "  \u00B7  proj ${f(mu.projected)} to ${f(mu.oppProjected)}" else ""
        return head + proj
    }

    /** "KXNFLGAME-26NOV29DENPIT-DEN": this game's date code, then both teams in either order. */
    fun isThisGame(ticker: String, g: Game): Boolean {
        val date = g.dateCode() ?: return false
        val code = date.substring(2, 4) + MONTHS[date.substring(4, 6).toInt() - 1] + date.substring(6, 8)
        val seg = ticker.split('-').getOrNull(1) ?: return false
        if (!seg.startsWith(code)) return false
        val rest = seg.removePrefix(code)
        val a = listOf(g.away.abbr) + ALIASES[g.away.abbr].orEmpty(); val h = listOf(g.home.abbr) + ALIASES[g.home.abbr].orEmpty()
        return a.any { x -> h.any { y -> rest == x + y || rest == y + x } }
    }

    fun betsFor(v: FeedView<BetRow>, g: Game) = v.rows.filter { isThisGame(it.ticker, g) }
    fun fantasyFor(v: FeedView<FantasyRow>, g: Game) = if (g.league != League.NFL) emptyList() else v.rows.filter { it.proTeam == g.home.abbr || it.proTeam == g.away.abbr }

    /** "58¢". */
    fun cents(c: Int?) = c?.let { "$it¢" } ?: "-"
}
