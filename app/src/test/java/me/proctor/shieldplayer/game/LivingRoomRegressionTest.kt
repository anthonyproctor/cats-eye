package me.proctor.shieldplayer.game

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regressions from the 1.16.3 living-room test on the owner's Shield (docs/reviews/livingroom-1.16.3.md, items 4 and
 * 5), for both Full and Compact. All teams and numbers here are made up.
 */
class LivingRoomRegressionTest {
    @After fun reset() = GameData.reset()

    // 00:05 US Eastern on Monday 2026-11-30: a Sunday night game is still on.
    private val lateNight = java.time.ZonedDateTime.of(2026, 11, 30, 0, 5, 0, 0, java.time.ZoneId.of("America/New_York")).toInstant().toEpochMilli()

    private fun event(id: String, away: Pair<String, String>, home: Pair<String, String>, startMs: Long, state: String) =
        """{"id":"$id","date":"${java.time.Instant.ofEpochMilli(startMs).toString().substringBefore('.').let { if (it.endsWith("Z")) it else it + "Z" }}",
        "status":{"type":{"state":"$state","shortDetail":"x"}},"competitions":[{"competitors":[
        {"homeAway":"home","team":{"id":"h$id","abbreviation":"${home.first}","name":"${home.second.substringAfterLast(' ')}","displayName":"${home.second}","location":"${home.second.substringBeforeLast(' ')}"}},
        {"homeAway":"away","team":{"id":"a$id","abbreviation":"${away.first}","name":"${away.second.substringAfterLast(' ')}","displayName":"${away.second}","location":"${away.second.substringBeforeLast(' ')}"}}]}]}"""

    private val sfDal = event("501", "SF" to "San Francisco 49ers", "DAL" to "Dallas Cowboys", lateNight - 4 * 3600_000L + 20 * 60_000L, "in")
    private val carTb = event("502", "CAR" to "Carolina Panthers", "TB" to "Tampa Bay Buccaneers", lateNight + 20 * 3600_000L, "pre")

    /** #4: after midnight Eastern the default board is already Monday; yesterday's board is merged so SF at DAL is there. */
    @Test fun lateGameIsFoundAndTomorrowIsNeverOffered() {
        val urls = mutableListOf<String>()
        GameData.clock = { lateNight }
        GameData.fetch = { url, _ ->
            urls += url
            if (url.endsWith("?dates=20261129")) """{"events":[$sfDal]}""" else """{"events":[$carTb]}"""
        }
        val games = GameData.scoreboard(League.NFL)!!
        assertTrue("yesterday's board asked for: $urls", urls.any { it == "https://site.api.espn.com/apis/site/v2/sports/football/nfl/scoreboard?dates=20261129" })
        assertEquals(setOf("501", "502"), games.map { it.id }.toSet())
        val r = GameMatch.match("US| FOX 216 HD", "NFL: San Francisco 49ers at Dallas Cowboys ᴸᶦᵛᵉ", games, "NFL", nowMs = lateNight)
        assertEquals("501", (r as GameMatch.Result.One).game.id)
        // A channel the guide can't name: the choices are games near now only, never tomorrow's.
        val ask = GameMatch.match("SPORTS 9", "NFL Football", games, null, nowMs = lateNight)
        assertTrue(ask is GameMatch.Result.Pick)
        assertEquals(listOf("501"), (ask as GameMatch.Result.Pick).choices.map { it.id })
        val onlyTomorrow = GameMatch.match("SPORTS 9", "NFL Football", games.filter { it.id == "502" }, null, nowMs = lateNight)
        assertEquals(GameMatch.Result.None, onlyTomorrow)
        // Daytime: no extra call.
        assertEquals(null, EspnScores.lateNightYesterday(lateNight + 8 * 3600_000L))
    }

    @Test fun pickerShowsTheTvsLocalTime() {
        val g = EspnScores.parseScoreboard(League.NFL, """{"events":[$carTb]}""")!!.single()
        assertEquals("CAR at TB  ·  Mon 6:05 PM", CompanionText.pickerLabel(g, java.util.TimeZone.getTimeZone("America/Denver")))
    }

    /** #4: "Waiting 30 s" for over 70 s. A big board elsewhere must not evict the watched game's delay buffer. */
    @Test fun spoilerDelayEndsEvenWithBigBoardsAround() {
        var now = lateNight + 12 * 3600_000L
        GameData.clock = { now }
        val nba = """{"events":[${event("601", "DEN" to "Denver Nuggets", "TOR" to "Toronto Raptors", now - 3600_000L, "in")}]}"""
        val ncaaf = """{"events":[${(1..60).joinToString(",") { event("7$it", "A$it" to "Away$it Team$it", "H$it" to "Home$it Club$it", now, "in") }}]}"""
        GameData.fetch = { url, _ -> if (url.contains("college-football")) ncaaf else nba }
        GameData.scoreboard(League.NBA, 0)
        now += 15_000; GameData.scoreboard(League.NCAAF, 0)
        now += 1_000; GameData.scoreboard(League.NBA, 0)
        now += 20_000
        assertNotNull("the watched game shows 30 s behind live after 36 s", GameData.delayed("601", 30_000))
    }

    /** #4: the holding text is a countdown that ends, or says ESPN has nothing: never a stale "Waiting". */
    @Test fun holdingTextIsHonest() {
        assertEquals("Showing in 18 s (30 s behind live)", CompanionRules.holdingText(12_000, 30_000, 0, failing = false))
        assertEquals("Loading scores…", CompanionRules.holdingText(31_000, 30_000, 0, failing = false))
        assertEquals("No data from ESPN right now", CompanionRules.holdingText(5_000, 30_000, null, failing = true))
        assertFalse(CompanionRules.holdingText(0, 30_000, null, false).contains("Waiting"))
    }

    /** #5: with the panel open the D-pad never reaches the player (no zap, no guide); channel and media keys do. */
    @Test fun panelOwnsTheDpad() {
        for (k in listOf(CompanionFocus.Key.UP, CompanionFocus.Key.DOWN, CompanionFocus.Key.LEFT, CompanionFocus.Key.RIGHT)) {
            val (s, e) = CompanionFocus.press(CompanionFocus.S(CompanionFocus.Zone.VIDEO, 0, 0), k, 5, 3)
            assertEquals("Compact $k", CompanionFocus.Effect.NONE, e); assertEquals(CompanionFocus.Zone.TABS, s.zone)
        }
        assertEquals(CompanionFocus.Effect.PASS, CompanionFocus.press(CompanionFocus.S(CompanionFocus.Zone.VIDEO, 0, 0), CompanionFocus.Key.OTHER, 5, 3).second)
        for (k in listOf(FullFocus.Key.UP, FullFocus.Key.DOWN, FullFocus.Key.LEFT, FullFocus.Key.RIGHT)) {
            val (s, e) = FullFocus.press(FullFocus.S(FullFocus.Zone.VIDEO), k, 2, 0)
            assertEquals("Full $k", FullFocus.Effect.NONE, e); assertTrue(s.zone != FullFocus.Zone.VIDEO)
        }
        // Every zone keeps every arrow (no PASS), so the first press always moves something.
        for (z in CompanionFocus.Zone.entries) for (k in listOf(CompanionFocus.Key.UP, CompanionFocus.Key.DOWN, CompanionFocus.Key.LEFT, CompanionFocus.Key.RIGHT))
            assertTrue("$z $k", CompanionFocus.press(CompanionFocus.S(z, 1, 1), k, 5, 3).second != CompanionFocus.Effect.PASS)
        for (z in FullFocus.Zone.entries) for (k in listOf(FullFocus.Key.UP, FullFocus.Key.DOWN, FullFocus.Key.LEFT, FullFocus.Key.RIGHT))
            assertTrue("$z $k", FullFocus.press(FullFocus.S(z), k, 2, 2).second != FullFocus.Effect.PASS)
    }
}
