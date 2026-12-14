package me.proctor.shieldplayer.game

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review nit on the 1.34.1 hotfix: FinalReachesPanelTest proves the arithmetic (nextChangeAt says when the view moves)
 * but stayed green with the panel's wake deleted. This test goes red if the wake goes:
 *  - the multiview engine's [CompanionEngine.wake] must bump [CompanionEngine.tick] at nextChangeAt, so a tile's score
 *    bug and the panel bound to it reach FINAL at the delay, before the next poll (10 minutes after FINAL);
 *  - GameCompanionLayer (one game) and MultiviewPollers (each engine) must actually run that wake, keyed on the tick it
 *    bumps. Those are Compose effects with no JVM harness here, so this reads their source, comments stripped.
 * Teams and numbers are made up.
 */
class FinalWakeTest {
    @After fun reset() = GameData.reset()

    private fun board(state: String, detail: String, clock: String, dd: String?) =
        """{"events":[{"id":"401","date":"2026-12-14T01:20Z","name":"Buffalo Bills at Green Bay Packers","shortName":"BUF @ GB",
        "status":{"displayClock":"$clock","period":4,"type":{"state":"$state","shortDetail":"$detail"}},
        "competitions":[{"competitors":[
        {"homeAway":"home","score":"37","team":{"id":"9","abbreviation":"GB","name":"Packers","displayName":"Green Bay Packers","location":"Green Bay"}},
        {"homeAway":"away","score":"40","team":{"id":"2","abbreviation":"BUF","name":"Bills","displayName":"Buffalo Bills","location":"Buffalo"}}]
        ${if (dd != null) ""","situation":{"downDistanceText":"$dd","possession":"9"}""" else ""}}]}]}"""

    private object Src : CompanionSource {
        override fun games(leagues: Collection<League>) = GameData.allToday(leagues)
        override fun board(league: League, maxAgeMs: Long) = GameData.scoreboard(league, maxAgeMs)
        override fun summary(g: Game, maxAgeMs: Long): Summary? = null
        override fun delayed(gameId: String, delayMs: Long) = GameData.delayed(gameId, delayMs)
        override fun delayedSummary(g: Game, delayMs: Long) = GameData.delayedSummary(g, delayMs)
        override fun nextChangeAt(g: Game, delayMs: Long) = GameData.nextChangeAt(g, delayMs)
        override fun oldestAt(gameId: String) = GameData.oldestAt(gameId)
        override fun failing(league: League) = GameData.failing(league)
        override fun retryInMs(league: League) = GameData.retryInMs(league)
        override fun pick(streamId: String): String? = null
        override fun delayS(streamId: String) = 30
        override fun pin(gameId: String) = GameData.pin(gameId)
        override fun unpin(gameId: String) = GameData.unpin(gameId)
    }

    @Test fun engineWakesToFinalBeforeTheNextPoll() = runBlocking {
        val t0 = 1_797_220_000_000L
        var now = t0
        var polls = 0
        GameData.clock = { now }
        GameData.fetch = { url, _ -> if (!url.contains("/scoreboard")) null else if (polls == 0) board("in", "0:14 - 4th", "0:14", "3rd & 10 at GB 20") else board("post", "Final", "0:00", null) }
        val e = CompanionEngine('A', Src) { now }
        e.tune("s1", "NFL 1", null, null)
        e.pickGame(GameData.scoreboard(League.NFL, 0)!!.single())
        val firstPace = e.step(); polls++
        now += firstPace // the 15 s poll lands Final
        val nextPoll = now + e.step()
        val finalAt = now
        assertTrue("after FINAL the poll is slow (that's the bug's setup)", nextPoll - finalAt >= 5 * 60_000L)
        assertTrue("not Final yet: the delay holds it", e.shown()?.final != true)

        // MultiviewPollers' schedule: wake, the tick bump restarts the effect, wake again, until nothing is waiting.
        val tickBefore = e.tick
        var wakes = 0
        while (now < nextPoll && e.shown()?.final != true) {
            if (!e.wake { ms -> now += ms }) break
            wakes++
        }
        val shown = e.shown()
        assertNotNull("the tile's view reached Final", shown)
        val s = shown!!
        assertTrue("Final, by wake not poll (wakes=$wakes)", s.final && wakes > 0)
        assertTrue("the wake bumped tick, so Compose recomputes the tile and its panel", e.tick > tickBefore)
        assertTrue("Final shows at the 30 s delay, not at the next poll", now <= finalAt + 30_000L + DelayedWake.MARGIN_MS + 1_000L)
        assertTrue(now < nextPoll)
        assertTrue(e.bug()!!.contains("Final"))
        assertFalse("nothing left waiting: no wake", e.wake { ms -> now += ms })
    }

    @Test fun onceSleepsUntilDueThenBumps() = runBlocking {
        var now = 1_000L
        var bumps = 0
        val slept = ArrayList<Long>()
        assertTrue(DelayedWake.once({ 31_000L }, { now }, { ms -> slept += ms; now += ms }) { bumps++ })
        assertEquals(listOf(30_000L + DelayedWake.MARGIN_MS), slept)
        assertEquals(1, bumps)
        assertTrue("an overdue change wakes at once", DelayedWake.once({ 500L }, { now }, { ms -> slept += ms }) { bumps++ })
        assertEquals(DelayedWake.MARGIN_MS, slept.last())
        assertFalse(DelayedWake.once({ null }, { now }, { slept += it }) { bumps++ })
        assertEquals(2, bumps)
    }

    private fun source(name: String): String =
        listOf(java.io.File("src/main/java/me/proctor/shieldplayer/ui/$name"), java.io.File("app/src/main/java/me/proctor/shieldplayer/ui/$name"))
            .first { it.isFile }.readText()
            .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("//[^\n]*"), "")

    /** The body of composable [fn] (from its declaration to the next top-level declaration). */
    private fun body(src: String, fn: String): String {
        val start = src.indexOf(fn).also { assertTrue("$fn is in GameCompanionUi.kt", it >= 0) }
        val end = Regex("\n(@Composable|fun |private fun |internal fun |class |object |private class )").find(src, start + fn.length)?.range?.first ?: src.length
        return src.substring(start, end)
    }

    @Test fun theOneGamePanelRunsTheWake() {
        val b = body(source("GameCompanionUi.kt"), "fun BoxScope.GameCompanionLayer(")
        assertTrue("GameCompanionLayer wakes at nextChangeAt and bumps tick, keyed on tick",
            Regex("""LaunchedEffect\(tick,[^)]*\)\s*\{[^}]*DelayedWake\.once\(\{\s*GameData\.nextChangeAt\(g, delayS \* 1000L\)\s*\}[^\n]*\{\s*tick\+\+\s*\}""").containsMatchIn(b))
    }

    @Test fun eachMultiviewEngineRunsTheWake() {
        val b = body(source("GameCompanionUi.kt"), "fun MultiviewPollers(")
        assertTrue("MultiviewPollers runs each engine's wake, keyed on its tick",
            Regex("""for \(e in mv\.engines\) LaunchedEffect\([^)]*e\.tick[^)]*\)\s*\{\s*e\.wake\s*\{""").containsMatchIn(b))
    }
}
