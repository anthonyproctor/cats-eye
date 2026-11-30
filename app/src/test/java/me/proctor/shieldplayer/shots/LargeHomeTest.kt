package me.proctor.shieldplayer.shots

import me.proctor.shieldplayer.LargeDemo
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Tab
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1.17: the app signs in to the large synthetic catalog and builds Home's rows (and Movies, Shows) under budget. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class LargeHomeTest {
    companion object {
        /** Off-main sign-in work on the large catalog: about 160 ms on the build Mac (1.18), so a 10x regression fails. */
        const val OFF_MAIN_BUDGET_MS = 1_500L
    }

    @Test fun homeRowsOnTheLargeCatalog() {
        val h = ShotHarness(server = LargeDemo.SERVER)
        assertTrue(h.state.screen is Screen.Browse)
        assertTrue(h.state.library.movies.size >= 7_900)
        // The main-thread part of signing in: garage 1.17 moved the catalog index and feed grouping to a background
        // thread (4 s of frozen screen on the 2017 Shield), so what's left on the main thread is small: under 500 ms.
        println("enterSession ${h.state.enterSessionMs} ms: ${h.state.enterSessionSteps}") // where the cold-start main-thread time goes (M5)
        assertTrue("sign-in main-thread work took ${h.state.enterSessionMs} ms (budget 500)", h.state.enterSessionMs in 1..499)
        // 1.18 (review C2): the background part has its own budget, so a slower CatalogView or feed grouping fails here
        // instead of only showing up as a slower picker-to-Home on the TV.
        println("enterSession off main ${h.state.enterSessionOffMainMs} ms")
        assertTrue("sign-in background work took ${h.state.enterSessionOffMainMs} ms (budget $OFF_MAIN_BUDGET_MS)",
            h.state.enterSessionOffMainMs in 1 until OFF_MAIN_BUDGET_MS)
        h.state.rows(Tab.HOME) // once to warm up
        val t0 = System.nanoTime()
        val rows = h.state.rows(Tab.HOME)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("Home rows on the large catalog took $ms ms (budget 1000)", ms < 1_000)
        assertTrue(rows.isNotEmpty())
        for (tab in listOf(Tab.MOVIES, Tab.SHOWS, Tab.LIVE)) {
            val t1 = System.nanoTime(); h.state.rows(tab); val m = (System.nanoTime() - t1) / 1_000_000
            assertTrue("$tab rows took $m ms (budget 1000)", m < 1_000)
        }
        h.shot("large_home")
    }
}
