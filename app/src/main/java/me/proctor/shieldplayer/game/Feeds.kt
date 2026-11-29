package me.proctor.shieldplayer.game

/**
 * 1.9 Bets and Fantasy, display only. They come from the household's Pi hub (its feeds fetcher holds the logins; this
 * TV never does), already trimmed to a fixed schema. The TV only filters them to the game on screen.
 */
data class BetRow(val ticker: String, val title: String, val side: String, val count: Int, val avgPrice: Int?, val lastPrice: Int?, val status: String, val result: String)
data class FantasyRow(val player: String, val proTeam: String, val position: String, val slot: String, val projected: Double?, val actual: Double?)
data class FeedView<T>(val rows: List<T>, val needsLogin: Boolean, val stale: Boolean)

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
        }, GameJson.s(d, "error") == "auth", stale(m))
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
