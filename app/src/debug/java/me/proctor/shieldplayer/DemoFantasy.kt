package me.proctor.shieldplayer

import android.content.Context
import java.io.File

/**
 * 1.34 (debug only): a made-up fantasy week for demo-public, so the Fantasy tile and page can be tried and
 * screenshotted with no hub and no network. The answer is the hub's own golden fixture (made-up teams and players,
 * real NFL abbreviations), its times moved so the 11 AM games kicked off with DemoScores' live game (50 minutes before
 * sign-in) and the Chiefs' game is DemoScores' Broncos at Chiefs, so a starter is LIVE with a real-looking clock.
 *
 * The state can be switched for screenshots: a file `demo_fantasy` in the app's external files folder (adb writes it)
 * holding "bye", "auth", "stale", "off" (season over), "noweek" (no matchup this week) or "none" (no feed at all, as
 * on a TV that isn't set up), or [mode] set by a test. Release builds have none of this.
 */
object DemoFantasy {
    @Volatile var mode: String? = null
    /** How many times the TV asked (tests count polls). */
    @Volatile var reads = 0
    private const val GOLDEN_KICK = 1797184800000L // the golden fixture's 11 AM Mountain kickoffs
    private const val DEMO_KC_EVENT = "401873119" // KC's game in the fixture; becomes DemoScores' game 900001

    fun install(ctx: Context) {
        val dir = runCatching { ctx.getExternalFilesDir(null) }.getOrNull()
        me.proctor.shieldplayer.game.FantasyFeed.demo = { answer(mode ?: dir?.let { d -> runCatching { File(d, "demo_fantasy").readText().trim() }.getOrNull() }) }
    }

    private fun load(name: String): Map<*, *>? =
        javaClass.classLoader?.getResourceAsStream("demo/$name")?.use { it.readBytes().toString(Charsets.UTF_8) }?.let { MiniJson.parse(it) as? Map<*, *> }

    fun answer(m: String?): Map<*, *>? {
        reads++
        if (m == "down") throw java.io.IOException("demo: the hub isn't answering")
        if (m == "none") return null
        val raw = load(if (m == "bye") "fantasy_league_bye.json" else "fantasy_league.json") ?: return null
        val delta = DemoScores.kickMs - GOLDEN_KICK
        @Suppress("UNCHECKED_CAST")
        fun walk(x: Any?): Any? = when (x) {
            is Map<*, *> -> {
                val o = LinkedHashMap<String, Any?>()
                for ((k, v) in x) o[k as String] = when {
                    (k == "kickoff" || k == "as_of") && v is Number -> v.toLong() + delta
                    k == "event_id" && v == DEMO_KC_EVENT -> "900001"
                    else -> walk(v)
                }
                // DemoScores' game is Broncos at Chiefs.
                if (o["pro_team"] == "KC" && o["event_id"] == "900001" && o.containsKey("at_home")) { o["at_home"] = true; o["opp"] = "DEN" }
                o
            }
            is List<*> -> x.map { walk(it) }
            else -> x
        }
        val league = (walk(raw) as MutableMap<String, Any?>)
        league["as_of"] = System.currentTimeMillis() - if (m == "stale" || m == "auth") 42 * 60_000L else 20_000L
        if (m == "auth") { league["error"] = "auth"; league["stale"] = true }
        if (m == "stale") league["stale"] = true
        if (m == "off" || m == "noweek") {
            league["week_kind"] = if (m == "off") "off" else "none"; league["opp"] = null; league["opp_lineup"] = emptyList<Any>()
            if (m == "off") { league["round"] = "Off-season"; league["lineup"] = emptyList<Any>(); league["games"] = emptyList<Any>() }
            @Suppress("UNCHECKED_CAST") (league["me"] as? MutableMap<String, Any?>)?.let { it["score"] = null; it["projected"] = null; it["win_prob"] = null }
        }
        return mapOf("stale" to (m == "stale" || m == "auth"), "data" to mapOf("rows" to emptyList<Any>(), "matchup" to null, "league" to league))
    }
}
