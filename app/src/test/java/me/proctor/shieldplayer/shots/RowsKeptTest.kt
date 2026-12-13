package me.proctor.shieldplayer.shots

import me.proctor.shieldplayer.LookId
import me.proctor.shieldplayer.RowsStats
import me.proctor.shieldplayer.SportTag
import me.proctor.shieldplayer.SportsItem
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.Tile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Review 1.22.2 B-B1: the sports rows change on their own tick and never throw the kept tab rows away, and once the
 * tabs are built ahead, switching to Home builds nothing on the main thread (the 1.7 s Home switch of 1.22.0).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class RowsKeptTest {
    @Test fun sportsChangeKeepsHomeAndHomeNeverBuildsOnMain() {
        val h = ShotHarness()
        // The harness's small memory class turns Light mode on by itself; this is about Full mode (Light keeps one tab).
        h.state.setPerformance("full")
        assertTrue("Full mode", !h.state.light)
        h.state.chooseLook(LookId.CINEMATIC)
        h.state.go(Tab.HOME); h.settle(1_500)
        h.state.go(Tab.MOVIES); h.settle(4_000) // the other tabs are built ahead, off the main thread
        val ch = h.state.rowsCached(Tab.LIVE).flatMap { it.tiles }.filterIsInstance<Tile.Live>().first().channel
        val v0 = h.state.rowsVersion
        val sv0 = h.state.sportsVersion
        val main0 = RowsStats.mainBuilds
        val kept0 = RowsStats.hits
        // A game comes on: the sports list changes.
        h.state.publishSportsNow(listOf(SportsItem(ch, SportTag.entries.first(), "Test game", 0, 0, event = true, mine = false, section = null)))
        h.settle(500)
        assertTrue("the sports rows moved on (${h.state.sportsVersion} vs $sv0)", h.state.sportsVersion > sv0)
        assertEquals("a sports change never bumps rowsVersion", v0, h.state.rowsVersion)
        h.state.go(Tab.HOME); h.settle(1_500)
        assertEquals("Home's switch built nothing on the main thread", main0, RowsStats.mainBuilds)
        assertTrue("Home's rows were the kept ones", RowsStats.hits > kept0)
        // And Live shows the new sports row first, without a rebuild.
        h.state.go(Tab.LIVE); h.settle(1_500)
        assertEquals(main0, RowsStats.mainBuilds)
        // 1.31: Coming Up and Leagues (rows of their own cards) sit above Sports on Now; it leads the tile rows.
        assertEquals("live:sports", h.state.withSports(Tab.LIVE, h.state.rowsCached(Tab.LIVE)).first { it.cards.isEmpty() }.id)
    }

    /** Light mode (cheap boxes) builds nothing ahead: one tab's rows are kept, the rest are built when opened. */
    @Test fun lightBuildsNothingAhead() {
        val h = ShotHarness()
        h.state.setPerformance("light")
        h.state.chooseLook(LookId.CINEMATIC)
        h.state.go(Tab.HOME); h.settle(1_500)
        val bg0 = RowsStats.background
        h.state.go(Tab.MOVIES); h.settle(3_000)
        assertEquals("nothing built in the background in Light mode", bg0, RowsStats.background)
    }

    /** Recheck S1 (#24): after a profile switch, Home's first rows are built for the new profile, never the kept ones. */
    @Test fun profileSwitchNeverServesKeptRows() {
        val h = ShotHarness()
        h.state.setPerformance("full")
        h.state.chooseLook(LookId.CINEMATIC)
        h.state.go(Tab.HOME); h.settle(1_500)
        h.state.go(Tab.MOVIES); h.settle(3_000) // Home is kept, built ahead
        val p = h.state.profiles.firstOrNull() ?: return // the demo sign-in has its default profile
        assertTrue("Home is kept before the switch", Tab.HOME in h.state.keptTabs())
        h.state.chooseProfile(p)
        assertTrue("the switch drops every kept tab (${h.state.keptTabs()})", h.state.keptTabs().isEmpty())
        h.settle(2_000)
        h.state.go(Tab.HOME); h.settle(1_500)
        // Whatever Home shows now was built after the switch (kept rows from before it are gone).
        assertTrue(h.state.keptTabs().all { it == Tab.HOME || it in Tab.nav })
    }

    /** Recheck S2: cancelling the build ahead (a player opening) stops it; nothing new starts. */
    @Test fun cancelStopsBuildingAhead() {
        val h = ShotHarness()
        h.state.setPerformance("full")
        h.state.chooseLook(LookId.CINEMATIC)
        h.state.go(Tab.HOME); h.settle(1_500)
        h.state.go(Tab.MOVIES); h.settle(450) // the build ahead has just started
        h.state.cancelPrewarm()
        val bg0 = RowsStats.background
        h.settle(3_000)
        assertEquals("nothing building after the cancel", 0, h.state.rowsBuildsInFlight())
        assertEquals("no build ahead finished after the cancel", bg0, RowsStats.background)
    }
}
