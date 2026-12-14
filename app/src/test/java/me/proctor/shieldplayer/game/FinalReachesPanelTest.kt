package me.proctor.shieldplayer.game

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.34.1 hotfix, living room 2026-12-13: a game went Final (BUF 40, GB 37) but the companion stayed on "0:14 - 4th" and
 * "3rd & 10 at GB 20". The spoiler-delayed view was only recomputed when a poll landed, and after FINAL the poll slows
 * to 10 minutes (Full) or 5 (Compact), so the Final snapshot never became the view until much later.
 * The panel now also wakes at [GameData.nextChangeAt]. This test drives the same schedule the panel runs
 * (GameCompanionLayer: recompute on each poll, and on each wake) with a fake clock. Teams and numbers are made up.
 */
class FinalReachesPanelTest {
    @After fun reset() = GameData.reset()

    private fun board(state: String, detail: String, clock: String, period: Int, away: Int, home: Int, dd: String?) =
        """{"events":[{"id":"401","date":"2026-12-14T01:20Z","name":"Buffalo Bills at Green Bay Packers","shortName":"BUF @ GB",
        "status":{"displayClock":"$clock","period":$period,"type":{"state":"$state","shortDetail":"$detail"}},
        "competitions":[{"competitors":[
        {"homeAway":"home","score":"$home","team":{"id":"9","abbreviation":"GB","name":"Packers","displayName":"Green Bay Packers","location":"Green Bay"}},
        {"homeAway":"away","score":"$away","team":{"id":"2","abbreviation":"BUF","name":"Bills","displayName":"Buffalo Bills","location":"Buffalo"}}]
        ${if (dd != null) ""","situation":{"downDistanceText":"$dd","possession":"9"}""" else ""}}]}]}"""

    private val late = board("in", "0:14 - 4th", "0:14", 4, 40, 37, "3rd & 10 at GB 20")
    private val final = board("post", "Final", "0:00", 4, 40, 37, null)

    /** Runs the panel for [minutes]: polls at [pace] (the second poll and after say Final), wakes when the view is due. */
    private fun run(pace: (Game?) -> Long, delayMs: Long, minutes: Int): List<Pair<Long, Game?>> {
        val t0 = 1_797_220_000_000L
        var now = t0
        var polls = 0
        GameData.clock = { now }
        GameData.fetch = { _, _ -> if (polls == 0) late else final }
        val seen = mutableListOf<Pair<Long, Game?>>()
        var nextPoll = t0
        var wake: Long? = null
        while (now <= t0 + minutes * 60_000L) {
            now = listOfNotNull(nextPoll, wake).min()
            if (now == nextPoll) {
                val g = GameData.scoreboard(League.NFL, 10_000)!!.single(); polls++
                nextPoll = now + pace(g)
            }
            val shown = GameData.delayed("401", delayMs)
            seen += now to shown
            // The panel's wake: GameCompanionLayer's LaunchedEffect(tick, delayS, ...).
            wake = GameData.nextChangeAt(GameData.scoreboard(League.NFL, Long.MAX_VALUE)!!.single(), delayMs)
        }
        return seen
    }

    private fun check(seen: List<Pair<Long, Game?>>, finalPolledAt: Long, delayMs: Long) {
        val firstFinal = seen.firstOrNull { it.second?.final == true }
        assertTrue("the panel reached Final: ${seen.map { it.second?.detail }}", firstFinal != null)
        assertTrue("Final shows once the delay passes, not at the next poll", firstFinal!!.first <= finalPolledAt + delayMs + 1_000)
        val s = firstFinal.second!!
        assertEquals("Final", s.detail)
        assertEquals("0:00", s.clock)
        assertNull("no down and distance after the final", s.downDistance)
        // And it never goes back to the 4th-quarter clock.
        assertTrue(seen.dropWhile { it.second?.final != true }.all { it.second?.final == true })
    }

    @Test fun fullReachesFinalAfterTheDelay() {
        val t0 = 1_797_220_000_000L
        val seen = run({ g -> FullRules.refreshMs(g?.state, g?.detail) }, 30_000, 20)
        check(seen, t0 + 15_000, 30_000)
    }

    @Test fun compactReachesFinalAfterTheDelay() {
        val t0 = 1_797_220_000_000L
        val seen = run({ g -> CompanionRules.refreshMs(g?.live ?: true, true) }, 30_000, 20)
        check(seen, t0 + 15_000, 30_000)
    }

    @Test fun longestDelayToo() {
        val t0 = 1_797_220_000_000L
        val seen = run({ g -> FullRules.refreshMs(g?.state, g?.detail) }, CompanionRules.MAX_DELAY_S * 1000L, 20)
        check(seen, t0 + 15_000, CompanionRules.MAX_DELAY_S * 1000L)
    }

    @Test fun nothingWaitingMeansNoWake() {
        val b = SpoilerBuffer<String>()
        b.add(1_000, "a"); b.add(16_000, "b")
        assertEquals(31_000L, b.nextChangeAt(20_000, 30_000))
        assertEquals(46_000L, b.nextChangeAt(31_000, 30_000))
        assertNull(b.nextChangeAt(46_000, 30_000))
        assertEquals("b", b.view(46_000, 30_000))
    }
}
