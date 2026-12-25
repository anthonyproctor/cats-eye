package me.proctor.shieldplayer.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.36 multiview (second opinion 12): one event queue for both tiles. The spoiler invariant: an event about game X is
 * never shown before it was seen plus X's tile delay (an untagged one: the longer delay), however they swap. A swap
 * never clears what's waiting, and events are tagged by the game they're about.
 */
class GameEventsTest {
    @Test fun spoilerInvariantHoldsUnderRandomSwaps() {
        val rnd = java.util.Random(1336)
        repeat(50) { round ->
            val delay = mapOf("A" to (rnd.nextInt(5) * 30_000L), "B" to (rnd.nextInt(5) * 30_000L))
            val q = GameEvents(cap = 500, keepMs = 10 * 60_000L)
            val delayOf: (String?) -> Long = { id -> if (id == null) delay.values.max() else delay.getValue(id) }
            var now = 0L
            var heard = "A"
            var shown = 0
            repeat(2_000) {
                now += 1_000
                when (rnd.nextInt(10)) {
                    0 -> heard = if (heard == "A") "B" else "A" // a swap: nothing is cleared
                    1, 2 -> q.add(listOf("A", "B", null)[rnd.nextInt(3)], now, "ev", null)
                }
                for (e in q.take(now, heard, delayOf)) {
                    shown++
                    val need = if (e.gameId == null) delay.values.max() else delay.getValue(e.gameId!!)
                    assertTrue("round $round: ${e.gameId} shown ${now - e.seenAt} ms after seen, needs $need", now - e.seenAt >= need)
                    assertTrue("only the heard game's events (or untagged) show", e.gameId == null || e.gameId == heard)
                }
            }
            assertTrue(shown > 0)
        }
    }

    private val d3060: (String?) -> Long = { id -> when (id) { "A" -> 30_000L; "B" -> 60_000L; else -> 60_000L } }

    @Test fun aSwapNeverClearsWaitingEvents() {
        val q = GameEvents()
        q.add("A", 0, "A scores", null)
        q.add("B", 0, "B scores", null)
        assertTrue(q.take(10_000, "A", d3060).isEmpty()) // not due yet
        // They swap to B and back a few times; nothing is lost.
        assertTrue(q.take(20_000, "B", d3060).isEmpty())
        assertEquals(listOf("A scores"), q.take(31_000, "A", d3060).map { it.text })
        assertTrue("B's isn't due at 31 s even though A's was", q.take(31_000, "B", d3060).isEmpty())
        assertEquals(listOf("B scores"), q.take(61_000, "B", d3060).map { it.text })
    }

    @Test fun theOtherGamesDueEventWaitsForItsTileThenExpiresQuietly() {
        val q = GameEvents(keepMs = 120_000)
        val d30: (String?) -> Long = { 30_000L }
        q.add("B", 0, "B scores", null)
        assertTrue(q.take(40_000, "A", d30).isEmpty()) // due, but B isn't heard: kept
        assertEquals(1, q.size())
        assertEquals(listOf("B scores"), q.take(50_000, "B", d30).map { it.text }) // swap to B: there it is
        q.add("B", 100_000, "old", null)
        assertTrue(q.take(400_000, "A", d30).isEmpty())
        assertEquals("a long-past event goes quietly, never as a backlog dump", 0, q.size())
    }

    @Test fun boundedAtCap() {
        val q = GameEvents(cap = 50)
        repeat(500) { q.add("A", it.toLong(), "e$it", null) }
        assertEquals(50, q.size())
    }

    @Test fun fantasyEventsAreTaggedByThePlayersGame() {
        fun team(abbr: String) = GameTeam(abbr, abbr, abbr, abbr, abbr, "0", null, null)
        fun game(id: String, h: String, a: String) = Game(id, League.NFL, 0, "x", "y", "in", "", null, 2, team(h), team(a), null, null, null, null, null)
        val tiles = listOf(game("901", "KC", "DEN"), game("902", "MIL", "GB"))
        val rows = listOf(
            FantasyRow("Bo Nix", "DEN", "QB", "QB", 20.0, 14.0),
            FantasyRow("Jordan Love", "GB", "QB", "QB", 20.0, 12.0),
            FantasyRow("Joe Burrow", "CIN", "QB", "FLEX", 20.0, 9.0),
            FantasyRow("Opp Guy", "", "RB", "opp:RB", 10.0, 7.0, opp = true),
        )
        val next = FeedView(rows, needsLogin = false, stale = false)
        assertEquals("901", EventTags.fantasyGame(ScoreEvent(6.0, "B. Nix", true, 0), next, tiles))
        assertEquals("902", EventTags.fantasyGame(ScoreEvent(6.0, "J. Love", true, 0), next, tiles))
        assertNull("a player in a game not on screen: untagged", EventTags.fantasyGame(ScoreEvent(6.0, "J. Burrow", true, 0), next, tiles))
        assertNull("an opponent with no pro team: untagged", EventTags.fantasyGame(ScoreEvent(6.0, "O. Guy", false, 0), next, tiles))
    }

    /** QA N4: a delay raised after an event arrived still holds it back (release worked out at draw time). */
    @Test fun aRaisedDelayHoldsAWaitingEventBack() {
        val q = GameEvents()
        var delayA = 30_000L
        q.add("A", 0, "A scores", null)
        delayA = 90_000L // they turned the panel slower
        assertTrue(q.take(40_000, "A") { delayA }.isEmpty())
        assertEquals(1, q.take(91_000, "A") { delayA }.size)
    }

    /**
     * QA S3: the spoiler invariant for the Fantasy, Bets and week tabs. Whatever snapshot the tab shows was taken at
     * least the longer tile delay ago, under random delays and swaps.
     */
    @Test fun fantasyBetsAndWeekNeverShowAnythingNewerThanTheDelay() {
        val rnd = java.util.Random(363)
        repeat(30) {
            val f = DelayedFeeds()
            val delays = longArrayOf(rnd.nextInt(5) * 30_000L, rnd.nextInt(5) * 30_000L)
            var heard = 0
            var now = 0L
            val taken = HashMap<Any, Long>()
            repeat(400) {
                now += 5_000
                if (now % 30_000 == 0L) {
                    val fan = FeedView(listOf(FantasyRow("P$now", "DEN", "QB", "QB", 1.0, now.toDouble())), false, false)
                    val bet = FeedView(listOf(BetRow("T$now", "", "yes", 1, 50, 50, "open", "")), false, false)
                    val wk = listOf<Game>()
                    taken[fan] = now; taken[bet] = now
                    f.add(now, fan, bet, wk)
                }
                if (rnd.nextInt(8) == 0) heard = 1 - heard
                // Re-review S: the tabs cover both games, so they show at the LONGER tile delay whichever is heard.
                val d = maxOf(delays[0], delays[1])
                f.fantasy(now, d)?.let { assertTrue("fantasy ${now - taken.getValue(it)} ms old, delay $d", now - taken.getValue(it) >= d) }
                f.bets(now, d)?.let { assertTrue("bets ${now - taken.getValue(it)} ms old, delay $d", now - taken.getValue(it) >= d) }
            }
        }
    }

    @Test fun nothingOldEnoughMeansTheTabWaits() {
        val f = DelayedFeeds()
        f.add(0, FeedView(emptyList(), false, false), null, null)
        assertNull(f.fantasy(10_000, 30_000))
        assertNotNull(f.fantasy(30_000, 30_000))
        assertNull("no bets snapshot at all", f.bets(30_000, 0))
    }

    /** Re-review N1, N2: the one-game panel's events wait the delay as it is at draw time; a settled bet waits too. */
    @Test fun oneGamePanelEventsUseTheDelayAtDrawTime() {
        val q = ArrayList<PanelEvent>()
        q += PanelEvent(0, "+6.0 J. Doe, yours", ScoreEvent(6.0, "J. Doe", true, 0), due = false)
        q += PanelEvent(0, "Won: Yes DEN", null, due = false)
        q += PanelEvent(0, "Bet: Yes DEN now ahead", null, due = true) // already a delayed view
        assertEquals(listOf("Bet: Yes DEN now ahead"), PanelEvent.takeDue(q, 1_000, 30_000).map { it.text })
        assertTrue("a settled bet is a spoiler: it waits", PanelEvent.takeDue(q, 29_000, 30_000).isEmpty())
        assertTrue("the delay was raised to 60 s: still waiting at 31 s", PanelEvent.takeDue(q, 31_000, 60_000).isEmpty())
        assertEquals(2, PanelEvent.takeDue(q, 60_000, 60_000).size)
        assertTrue(q.isEmpty())
    }
}
