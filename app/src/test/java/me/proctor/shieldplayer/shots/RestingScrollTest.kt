package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.LookId
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.ui.RowFit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 1.18 living room (Anthony's photo): after going Down into the rows and back Up to the hero or the chips, the rows
 * rest where they did on first load, in every Look, on Home, Movies and Shows; and a focused card is never cut off.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class RestingScrollTest {
    @Test fun rowsComeBackToRestInEveryLook() {
        val h = ShotHarness()
        h.dirOverride = java.io.File(java.io.File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile, "1.18")
        // Cinematic and Library rail keep a fixed hero over the rows (where the photo's cut-off happened). Clean pills
        // scrolls its hero with the list by design, so its rows rest by the usual pivot; its shot is taken for a look.
        for (look in listOf(LookId.CINEMATIC, LookId.RAIL, LookId.PILLS)) for (tab in listOf(Tab.HOME, Tab.MOVIES, Tab.SHOWS)) {
            h.state.chooseLook(look)
            h.state.go(tab)
            h.settle(1_500)
            val col = h.state.browseUi(tab).column
            val rest = col.firstVisibleItemIndex to col.firstVisibleItemScrollOffset
            repeat(2) { h.press(KeyEvent.KEYCODE_DPAD_DOWN) }
            h.press(KeyEvent.KEYCODE_DPAD_DOWN)
            repeat(4) { h.press(KeyEvent.KEYCODE_DPAD_UP) } // rows, then the chips or the hero
            h.settle(1_200)
            val name = "${look.name.lowercase()}_${tab.name.lowercase()}"
            h.shot("rest_$name", settleMs = 300)
            if (look != LookId.PILLS) assertEquals("$name rests where it opened", rest, col.firstVisibleItemIndex to col.firstVisibleItemScrollOffset)
        }
    }

    @Test fun aFocusedCardIsScrolledUpUntilItFits() {
        // A 210 dp rows area (Cinematic's hero and the chips above it), anchor 50, a 195 dp poster: scrolls up enough.
        val d = RowFit.distance(offset = 300f, size = 195f, containerSize = 210f, anchor = 50f, margin = 6f)
        assertTrue("card bottom inside: ${300 - d + 195}", 300 - d + 195 <= 210f - 6f + 0.01f)
        // Room to spare: the plain pivot.
        assertEquals(250f, RowFit.distance(offset = 300f, size = 100f, containerSize = 400f, anchor = 50f, margin = 6f), 0.01f)
        // 1.19: the 0.75 card scale under the chips is gone (the hero slides away; DensityTargetTest checks a focused
        // card is whole on screen in every Look and Size).
        // Taller than the whole area: the pivot (its top shows).
        assertEquals(250f, RowFit.distance(offset = 300f, size = 500f, containerSize = 400f, anchor = 50f, margin = 6f), 0.01f)
    }
}
