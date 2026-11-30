package me.proctor.shieldplayer.shots

import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.LookId
import me.proctor.shieldplayer.ResumePoint
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Living room 1.17 #2: Home opens with the hero, Continue Watching directly under it as the first row, and focus on
 * the hero's primary button; Down from the hero goes into Continue Watching. On the Shield Continue Watching arrived
 * after Top 10 (resume points load a moment later) and the rows list kept Top 10 at the top by key, so Continue
 * Watching sat above the viewport. Checked on open, when Continue Watching arrives late, and after a tab switch.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class HomeOpensOnContinueTest {
    @Test fun continueWatchingIsTheFirstRowUnderTheHero() {
        val h = ShotHarness()
        for (id in listOf(LookId.CINEMATIC, LookId.RAIL)) {
            h.state.chooseLook(id); h.state.go(Tab.HOME); h.settle(2_000)
            fun ui() = h.state.browseUi(Tab.HOME) // a new one when the Look changes
            // Start with nothing to resume, so the first row is something else, and scroll past nothing.
            h.state.resume.forEach { h.state.clearResume(it.kind, it.id) }
            h.settle(1_500)
            // Continue Watching arrives late (as the resume points do on the TV), above whatever row was first.
            val movie = h.state.library.movies.first()
            h.state.saveResume(ResumePoint('m', movie.id, null, 600_000, 6_000_000, System.currentTimeMillis()))
            h.settle(2_000)
            fun firstRowKey() = ui().column.layoutInfo.visibleItemsInfo.firstOrNull()?.key
            println("home-cw $id: screen=${h.state.screen} first=${ui().column.firstVisibleItemIndex} keys=${ui().column.layoutInfo.visibleItemsInfo.map { it.key }} resume=${h.state.resume.size}")
            h.shot("home_cw_${id.name.lowercase()}_before", settleMs = 500, folder = "home-cw")
            assertEquals("$id: list at the top", 0, ui().column.firstVisibleItemIndex)
            assertEquals("$id: Continue Watching is the first row", AppState.CONTINUE, firstRowKey())
            h.shot("home_cw_${id.name.lowercase()}", settleMs = 1_000, folder = "home-cw")
            // A tab switch and back: still at the top, hero focused, Down into Continue Watching.
            h.state.go(Tab.MOVIES); h.settle(1_500); h.state.go(Tab.HOME); h.settle(2_000)
            assertEquals("$id after a tab switch: Continue Watching first", AppState.CONTINUE, firstRowKey())
            assertTrue("$id: focus starts on the hero (no row tile focused)", ui().focusKey == null)
            me.proctor.shieldplayer.ui.UiProbe.values.remove("home-focus-row")
            h.shot("home_cw_${id.name.lowercase()}_tabswitch", settleMs = 1_000, folder = "home-cw")
            h.press(android.view.KeyEvent.KEYCODE_DPAD_DOWN); h.settle(800)
            h.shot("home_cw_${id.name.lowercase()}_down", settleMs = 1_000, folder = "home-cw")
            assertEquals("$id: Down from the hero goes into Continue Watching", AppState.CONTINUE, me.proctor.shieldplayer.ui.UiProbe.values["home-focus-row"])
            h.state.screen = Screen.Settings; h.settle(500)
        }
    }
}
