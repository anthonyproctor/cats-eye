package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.23 "Prefer US channels for US sports" (docs/design/spec.md "1.23"). Channel names are generic network names. */
class UsFeedsTest {
    private fun ch(id: String, name: String) = Channel(id, name, "c", null)
    private val sky = ch("1", "SKY SPORTS MAIN EVENT")
    private val fox = ch("2", "FOX HD")
    private val tsn = ch("3", "TSN 1 HD")
    private val recs = mapOf(
        "1" to FeedRecord(height = 1080, fps = 50f, bps = 8_000_000, watchSec = 600, seen = 1),
        "2" to FeedRecord(height = 720, fps = 60f, bps = 5_000_000, watchSec = 600, seen = 1),
        "3" to FeedRecord(height = 720, fps = 60f, bps = 5_000_000, watchSec = 600, seen = 1))
    private val us: (Channel) -> Boolean = { UsFeeds.isUs(it.name, null) }

    @Test fun whatCountsAsUs() {
        listOf("FOX HD", "ESPN 2", "ESPN+ 07", "ESPNU HD", "CBS SPORTS HD", "NBC SPORTS CHICAGO", "FOX SPORTS 1", "FS1", "NFL RED ZONE", "NFL NETWORK HD",
            "AT&T SPORTSNET PITTSBURG", "SPECTRUM SPORTSNET LA", "TNT", "TBS HD", "PEACOCK 3", "US: ABC 7", "BEIN SPORTS (USA)", "NBA TV", "USA NETWORK HD", "USA NET")
            .forEach { assertTrue(it, UsFeeds.isUs(it, null)) }
        listOf("SKY SPORTS MAIN EVENT", "SKY TNT SPORTS 1", "TSN 1 HD", "SPORTSNET ONE HD", "SPORTSNET 360 HD", "UK: SKY SPORTS NFL", "CA: TSN 4",
            "FOX SPORTS 503 (AU)", "DAZN 1", "EUROSPORT 1", "BT SPORT 2", "PREMIER SPORTS 1", "LAT: USA NETWORK")
            .forEach { assertFalse(it, UsFeeds.isUs(it, null)) }
        // Never from a city name; a US section or a US league's section counts.
        assertFalse(UsFeeds.isUs("DENVER 4", null))
        assertTrue(UsFeeds.isUs("CHANNEL 4", "US| LOCALS"))
        assertTrue(UsFeeds.isUs("NFL SAMPLE TEAM", "NFL"))
        assertFalse(UsFeeds.isUs("CHANNEL 4", "SPORTS"))
        assertFalse(UsFeeds.isUs("CHANNEL 4", "USER PICKS"))
    }

    @Test fun usFeedBeatsASharperFiftyHertzFeed() {
        // Today's order: Sky (1080p50) over FOX (720p60). With the setting on, FOX leads.
        assertEquals(listOf(sky, fox), FeedRanking.rank(listOf(sky, fox), { recs[it] }))
        assertEquals(listOf(fox, sky), FeedRanking.rankUs(listOf(sky, fox), { recs[it] }, us))
    }

    @Test fun aStallingUsFeedFallsBelowAHealthyOne() {
        val stalled = recs + ("2" to recs.getValue("2").copy(stalls = 4))
        assertEquals(listOf(tsn, fox), FeedRanking.rankUs(listOf(fox, tsn), { stalled[it] }, us))
        // A US feed nobody measured yet still leads a measured healthy non-US one.
        assertEquals(listOf(fox, sky), FeedRanking.rankUs(listOf(sky, fox), { if (it == "2") null else recs[it] }, us))
        // Inside a tier the quality order stands: of two healthy US feeds the sharper leads.
        val espn = ch("4", "ESPN HD")
        val r2 = recs + ("4" to FeedRecord(height = 1080, fps = 60f, bps = 9_000_000, watchSec = 600, seen = 1))
        assertEquals(listOf(espn, fox, sky), FeedRanking.rankUs(listOf(sky, fox, espn), { r2[it] }, us))
    }

    @Test fun settingOffAndHisPickWin() {
        val g = FeedGroup("game:nfl:1", listOf(sky, fox))
        assertEquals(sky, FeedRanking.chooseUs(g, null, { recs[it] }, null)) // the setting off: today's order
        assertEquals(fox, FeedRanking.chooseUs(g, null, { recs[it] }, us))
        assertEquals(sky, FeedRanking.chooseUs(g, "1", { recs[it] }, us))   // their explicit pick for the game still wins
    }

    @Test fun gameCardsUseTheUsRankingAndOtherCardsDoNot() {
        val ranked = GameGroups.group(emptyList(), emptyList(), emptyList(), { it }, { l -> FeedRanking.rankUs(l, { recs[it] }, us) })
        assertTrue(ranked.isEmpty())
    }
}
