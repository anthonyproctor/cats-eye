package me.proctor.shieldplayer.shots

import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.game.ExtraScores
import me.proctor.shieldplayer.game.GameData
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 1.49.1: a rerun in the Sports list, on the made-up catalog: Northfield v Harbor Town, a match the soccer board doesn't have. Shots go to previews/sportsreruns. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class SportsRerunsTest {
    @After fun done() { GameData.reset(); ExtraScores.reset() }
    private val match = "pub-29"
    private fun board(state: String?) = if (state == null) """{"events":[]}""" else
        """{"events":[{"id":"7","date":"${java.time.Instant.now().minusSeconds(1800).toString().take(16)}Z","status":{"type":{"state":"$state","shortDetail":"31'"},"displayClock":"31'","period":1},"competitions":[{"competitors":[{"homeAway":"home","score":"1","team":{"id":"1","abbreviation":"NOR","displayName":"Northfield"}},{"homeAway":"away","score":"0","team":{"id":"2","abbreviation":"HAR","displayName":"Harbor Town"}}]}]}]}"""

    @Test fun aRerunIsAReplayAtTheEndAndTheRowAgrees() {
        val asked = java.util.Collections.synchronizedList(ArrayList<String>()); var state: String? = null
        val h = ShotHarness(); val s = h.state; h.dirOverride = File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile.resolve("sportsreruns")
        ExtraScores.reset()
        ExtraScores.fetch = { u, parse -> asked += u; parse(board(state).reader()) }
        h.settle(5_000) { s.guide.data != null }
        fun homeRow() = s.sports.now.map { it.channel.streamId }
        // Home and Live, through several of their minute ticks: the big boards are never asked for.
        s.go(Tab.LIVE); h.settle(1_000); repeat(4) { s.sportsKick(); h.settle(800) }; s.go(Tab.HOME); repeat(2) { s.sportsKick(); h.settle(800) }
        assertEquals("no Sports list open, nothing read", emptyList<String>(), asked.toList()); assertTrue("not known yet, so as before", match in homeRow())

        h.leaveTouchMode(); s.go(Tab.SPORTS); h.settle(15_000) { s.sportsUi.loaded }; h.settle(1_500)
        assertEquals("the soccer board, once: nothing here is college basketball", listOf(true), asked.map { "soccer/all" in it }.distinct()); assertTrue("${asked.size} reads", asked.size <= 2) // (yesterday's too before 6 AM Eastern)
        val ui = s.sportsUi
        fun at(id: String) = ui.order.indexOf("c:$id")
        assertTrue("known as a rerun: ${ui.reruns}", ui.reruns.any { it.startsWith("$match|") })
        assertTrue("still in the list, after the cup game that may be on: ${ui.order}", at(match) > at("pub-30") && at("pub-30") >= 0)
        fun others() = s.ringParts(null, { 30_000L }, AppState.RingFor.OPEN).others.map { it.channel.streamId }
        assertFalse("Other games says the same", match in others()); assertTrue("pub-30" in others())
        assertFalse("Home's and Live's rows are what's on", match in homeRow()); assertTrue("pub-30" in homeRow())
        h.shot("on_now", settleMs = 1_000)
        val job = MainScope().launch { ui.nowRow.scrollToItem(at(match)) }; h.settle(3_000) { job.isCompleted }; h.shot("the_replay", settleMs = 1_000)

        // It turns out to be on: the badge changes, the card stays.
        val before = ui.order; val reads = asked.size
        state = "in"; ExtraScores.clock = { System.currentTimeMillis() + 120_000 }
        s.readBoards(setOf(me.proctor.shieldplayer.game.ExtraBoard.SOCCER), ExtraScores.LIST_AGE_MS); assertTrue(asked.size > reads)
        val cards = me.proctor.shieldplayer.GameGroups.group(ui.now, ui.games, ui.idle); ui.reruns = s.rerunsIn(cards); h.settle(600)
        assertTrue(ui.reruns.none { it.startsWith("$match|") }); assertEquals("every card where it was", before, ui.order); assertTrue(match in others())
        h.shot("live_after_all", settleMs = 500)

        // Left: no more reads, however long the app stays open.
        s.go(Tab.HOME); h.settle(1_000); val left = asked.size; repeat(3) { s.sportsKick(); h.settle(700) }; assertEquals(left, asked.size)
    }

    @Test fun aNewVisitPutsTheRowInOrderAgain() {
        var state: String? = null; val h = ShotHarness(); val s = h.state; val ui = s.sportsUi
        ExtraScores.reset()
        ExtraScores.fetch = { _, parse -> parse(board(state).reader()) }; h.settle(5_000) { s.guide.data != null }
        fun visit() { val was = ui.updatedAt; h.leaveTouchMode(); s.go(Tab.SPORTS); h.settle(20_000) { ui.updatedAt > was }; h.settle(1_000) }
        fun replays() = ui.reruns.map { ui.order.indexOf("c:" + it.substringBefore('|')) }.filter { it >= 0 }
        visit(); val first = ui.order; assertTrue(first.indexOf("c:$match") in replays())
        state = "in"; ExtraScores.clock = { System.currentTimeMillis() + 120_000 }
        // Back from the player: the card says LIVE now and stays where it was.
        s.go(Tab.HOME); h.settle(500); ui.focusKey = "c:$match"; visit()
        assertTrue(ui.reruns.none { it.startsWith("$match|") }); assertEquals(first, ui.order)
        // The next day's visit, say: a rerun by the last list, on by this one.
        ui.focusKey = null // (the card takes it as it gets focus back; Robolectric has no focus here)
        state = null; ExtraScores.clock = { System.currentTimeMillis() + 240_000 }; s.reruns.clear(); s.go(Tab.HOME); h.settle(500); visit(); assertTrue(ui.reruns.any { it.startsWith("$match|") })
        state = "in"; ExtraScores.clock = { System.currentTimeMillis() + 360_000 }; s.go(Tab.HOME); h.settle(500); visit()
        assertTrue("on now, so before every replay: ${ui.order} ${ui.reruns}", replays().isNotEmpty() && ui.order.indexOf("c:$match") < replays().min())
        // Back again with nothing new: the order is still kept, so a later change can't move the row under them.
        s.go(Tab.HOME); h.settle(500); visit(); assertTrue("the order is kept", ui.order.isNotEmpty())
        s.go(Tab.HOME); h.settle(500) // this app outlives the test: left on Sports, it would read boards during the next one
    }
}
