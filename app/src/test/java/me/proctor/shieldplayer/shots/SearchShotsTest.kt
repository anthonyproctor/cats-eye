package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Living room review #14: Search's compact pad on the left with live results beside it (spec size targets). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class SearchShotsTest {
    @Test fun padAndResultsShareTheScreen() {
        val h = ShotHarness()
        val s = h.state
        s.searchQuery = ""; s.searchOpenKeyboard = true; s.searchUi.focusKey = null
        s.screen = Screen.Search
        h.settle(1_500)
        h.leaveTouchMode()
        h.shot("search_empty", settleMs = 500, folder = "livingroom")
        // Type "the" with the D-pad from "a": t (row 3, col 1), h (row 1, col 1), e (row 0, col 4).
        fun go(vararg keys: Int) = keys.forEach { h.press(it) }
        val D = KeyEvent.KEYCODE_DPAD_DOWN; val U = KeyEvent.KEYCODE_DPAD_UP; val R = KeyEvent.KEYCODE_DPAD_RIGHT; val L = KeyEvent.KEYCODE_DPAD_LEFT
        val OK = KeyEvent.KEYCODE_DPAD_CENTER
        go(D, D, D, R, OK, U, U, OK, U, R, R, R, OK)
        assertEquals("the", s.searchQuery)
        h.settle(1_500)
        h.shot("search_typed", settleMs = 800, folder = "livingroom")
        val px = h.activity.resources.displayMetrics.density
        val pad = UiProbe.boxes["searchpad"]!!; val res = UiProbe.boxes["searchresults"]!!
        assertTrue("pad ${pad.width / px} dp wide (target at most 300)", pad.width / px <= 300f)
        assertTrue("results start right of the pad", res.left >= pad.right - 1f)
        assertTrue("results at least 560 dp wide (${res.width / px})", res.width / px >= 560f)
        assertTrue("pad keys fit on screen", pad.bottom / px <= 540f)
        // Right from the pad's right column moves into the results; Back returns to the pad.
        go(R, R) // f, then the first movie
        assertTrue("focus reached a result: ${s.searchUi.focusKey}", s.searchUi.focusKey?.startsWith("search:movies|") == true)
        h.shot("search_results_focus", settleMs = 500, folder = "livingroom")
        go(KeyEvent.KEYCODE_BACK)
        assertTrue("still on Search after Back in the results", s.screen == Screen.Search)
        go(KeyEvent.KEYCODE_DEL)
        assertEquals("th", s.searchQuery)
        go(KeyEvent.KEYCODE_BACK)
        assertTrue("Back on the pad goes Home", s.screen is Screen.Browse)
    }
}
