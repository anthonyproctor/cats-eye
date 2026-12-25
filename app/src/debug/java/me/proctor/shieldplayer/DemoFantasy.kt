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
 * holding "bye", "auth", "stale", "off" (season over: 1.40's final card), "offseason" (1.40: next season's draft), "noweek" (no matchup this week) or "none" (no feed at all, as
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

    /**
     * 1.40 (debug only): on a test TV signed in to a real service, a file `fantasy_force` in the app's external files
     * folder (adb writes it) rewrites the hub's real answer: "done" (the championship decided: champion, their place, final
     * places) or "off" (next season's league exists, with a draft date); anything else, or no file, leaves it alone.
     */
    fun installForce(ctx: Context) {
        val dir = runCatching { ctx.getExternalFilesDir(null) }.getOrNull() ?: return
        me.proctor.shieldplayer.game.FantasyFeed.debugEdit = { a -> force(a, runCatching { File(dir, "fantasy_force").readText().trim() }.getOrNull()) }
    }

    @Suppress("UNCHECKED_CAST")
    fun force(answer: Map<*, *>?, m: String?): Map<*, *>? {
        if (answer == null || (m != "done" && m != "off")) return answer
        val data = (answer["data"] as? Map<*, *>)?.let { LinkedHashMap(it as Map<String, Any?>) } ?: return answer
        val league = (data["league"] as? Map<*, *>)?.let { LinkedHashMap(it as Map<String, Any?>) } ?: return answer
        val stand = (league["standings"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
        val me = (league["me"] as? Map<*, *>)?.get("id")
        league["week_kind"] = "off"; league["round"] = "Off-season"; league["opp"] = null; league["opp_lineup"] = emptyList<Any>()
        league["lineup"] = emptyList<Any>(); league["games"] = emptyList<Any>()
        // Made-up final places for the screenshot: the hub's standings order, with the 2 seed as champion.
        val order = stand.indices.toMutableList().also { if (it.size > 1) { it[0] = 1; it[1] = 0 } }
        val places = order.mapIndexed { place, i -> mapOf("id" to stand[i]["id"], "place" to place + 1) }
        val champ = stand.getOrNull(order.firstOrNull() ?: 0)
        data["league"] = league
        data["around"] = mapOf("v" to 1, "as_of" to System.currentTimeMillis(), "error" to null, "stale" to false, "season" to league["season"],
            "phase" to m, "week" to 18, "matchup_period" to 17, "me_out" to false,
            "champion" to champ?.let { mapOf("id" to it["id"], "name" to it["name"]) }, "my_place" to places.firstOrNull { it["id"] == me }?.get("place"),
            "draft_ms" to if (m == "off") System.currentTimeMillis() + 250L * 86_400_000L else null,
            "next_season" to if (m == "off") ((league["season"] as? Number)?.toInt() ?: 2026) + 1 else null,
            "places" to places, "matchups" to emptyList<Any>(), "games" to emptyList<Any>())
        return LinkedHashMap(answer as Map<String, Any?>).also { it["data"] = data }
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
        // 1.40: Around the league from the hub's around golden (a real week 15 league, fake names), its times moved too.
        val around = (load("fantasy_around.json")?.let { walk(it) } as? MutableMap<String, Any?>)?.also { ar ->
            ar["as_of"] = league["as_of"]
            if (m == "stale" || m == "auth") ar["stale"] = true
            if (m != "bye") {  // the live golden is a regular-season week: no playoff rounds
                ar["phase"] = "regular"; ar["week"] = league["week"]; ar["matchup_period"] = league["matchup_period"]
                (ar["matchups"] as? List<*>)?.forEach { x -> (x as? MutableMap<String, Any?>)?.let { it["tier"] = "regular"; it["round"] = league["round"] } }
            }
        }
        val out = mapOf("stale" to (m == "stale" || m == "auth"), "data" to mapOf("rows" to emptyList<Any>(), "matchup" to null, "league" to league, "around" to around))
        // "off": the championship decided (final card); "offseason": next season's league exists (draft date).
        return when (m) { "off" -> force(out, "done"); "offseason" -> force(out, "off"); else -> out }
    }
}
