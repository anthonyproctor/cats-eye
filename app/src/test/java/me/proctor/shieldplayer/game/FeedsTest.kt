package me.proctor.shieldplayer.game

import me.proctor.shieldplayer.sync.HubCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress

/** 1.9 Bets and Fantasy, TV side: display rows filtered to the game; the TV never holds the logins (threat check M1). */
class FeedsTest {
    private fun t(abbr: String) = GameTeam(abbr, abbr, abbr, abbr, abbr, null, null, null)
    private val game = Game("1", League.NFL, java.time.Instant.parse("2026-11-29T18:00:00Z").toEpochMilli(), "", "", "in", "", null, null,
        home = t("PIT"), away = t("DEN"), downDistance = null, possession = null, lastPlay = null, odds = null, broadcast = null)

    @Test fun betsAreFilteredToThisGame() {
        val v = FeedParse.bets(mapOf("stale" to false, "data" to mapOf("rows" to listOf(
            mapOf("ticker" to "KXNFLGAME-26NOV29DENPIT-DEN", "title" to "Denver at Pittsburgh", "side" to "yes", "count" to 10, "avg_price" to 58, "last_price" to 61, "status" to "active", "result" to ""),
            mapOf("ticker" to "KXNFLGAME-26NOV29KCLV-KC", "title" to "", "side" to "no", "count" to 3, "avg_price" to 40, "last_price" to null, "status" to "active", "result" to ""),
            mapOf("ticker" to "KXNFLGAME-26NOV30DENPIT-DEN", "side" to "yes", "count" to 1),
            "junk", mapOf("no" to "ticker"),
        ), "error" to null)))!!
        assertEquals(listOf(10), FeedParse.betsFor(v, game).map { it.count })
        assertFalse(v.needsLogin)
        assertTrue(FeedParse.bets(mapOf("data" to mapOf("rows" to emptyList<Any>(), "error" to "auth")))!!.needsLogin)
        assertNull(FeedParse.bets(null))
        assertTrue(FeedParse.isThisGame("KXNFLGAME-26NOV29PITDEN", game))
        assertEquals("58¢", FeedParse.cents(58))
    }

    @Test fun fantasyOnlyPlayersInThisGame() {
        val v = FeedParse.fantasy(mapOf("data" to mapOf("rows" to listOf(
            mapOf("player" to "Sample Passer", "pro_team" to "DEN", "position" to "QB", "slot" to "QB", "projected" to 17.2, "actual" to 14.36),
            mapOf("player" to "Other", "pro_team" to "KC", "position" to "RB", "slot" to "RB")), "error" to null)))!!
        assertEquals(listOf("Sample Passer"), FeedParse.fantasyFor(v, game).map { it.player })
        assertEquals(emptyList<FantasyRow>(), FeedParse.fantasyFor(v, game.copy(league = League.NBA)))
    }

    @Test fun fantasyMatchupLine() {
        val v = FeedParse.fantasy(mapOf("data" to mapOf("rows" to emptyList<Any>(), "error" to null, "matchup" to mapOf(
            "period" to 13, "score" to 112.44, "projected" to 120.3, "opp_name" to "Sample Three", "opp_score" to 98.1, "opp_projected" to 101.0))))!!
        assertEquals("You 112.4 vs Sample Three 98.1  \u00B7  proj 120.3 to 101.0", FeedParse.matchupLine(v.matchup!!))
        assertEquals("You 3.0, no opponent this week", FeedParse.matchupLine(Matchup(5, 3.0, null, "", null, null)))
        assertEquals("You 0.0 vs Opponent 0.0", FeedParse.matchupLine(Matchup(5, null, null, "", 0.0, null)))
        assertNull(FeedParse.fantasy(mapOf("data" to mapOf("rows" to emptyList<Any>(), "matchup" to mapOf("score" to 1))))!!.matchup)
        assertNull(FeedParse.fantasy(mapOf("data" to mapOf("rows" to emptyList<Any>())))!!.matchup)
    }

    @Test fun m1TheAppHoldsNoBettingOrFantasyLogins() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "src/main").isDirectory || File(it, "app/src/main").isDirectory }
        val main = if (File(root, "src/main").isDirectory) File(root, "src/main") else File(root, "app/src/main")
        val banned = listOf("espn_s2", "swid", "elections.kalshi.com", "kalshi_ed25519", "lm-api-reads", "cats-eye-kalshi", "cats-eye-espn", "catseye-feeds/")
        main.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "xml", "json", "txt") }.forEach { f ->
            val text = f.readText().lowercase()
            banned.forEach { b -> assertFalse("${f.name} mentions $b", b in text) }
        }
    }

    @Test fun m1TheBuiltInHubHasNoFeeds() {
        val hub = HubCore("hubA", "TV hub", ByteArray(32) { it.toByte() }, { 1_800_000_000_000L })
        val r = hub.handle("GET", "/v1/feeds/bets", emptyMap(), "", InetAddress.getByName("192.168.1.20"))
        assertEquals(401, r.status) // unsigned: refused before anything else
        val c = me.proctor.shieldplayer.sync.SyncClient(me.proctor.shieldplayer.sync.RecordStore("tv1", { 1_800_000_000_000L }), { m, p, b, h -> hub.handle(m, p, h.mapKeys { it.key.lowercase() }, b, InetAddress.getByName("192.168.1.20")) }, null) { 1_800_000_000_000L }
        c.pair(hub.currentCode(), "TV")
        val e = runCatching { c.signed("GET", "/v1/feeds/bets") }.exceptionOrNull() as me.proctor.shieldplayer.sync.HubRefused
        assertEquals(404, e.status)
        assertEquals("not_configured", e.code)
    }
}
