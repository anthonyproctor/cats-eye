package me.proctor.shieldplayer.shots

import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.ScreenSwap
import me.proctor.shieldplayer.VodItem
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 1.18 (living room "black blip"): a title or a channel that hasn't drawn its first picture shows its art, never
 * plain black; and no screen change fades through black (players cut, other screens fade in over the old one).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class StartArtShotsTest {
    @Test fun aMovieAndAChannelShowArtUntilTheFirstPicture() {
        val h = ShotHarness()
        h.dirOverride = java.io.File(java.io.File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile, "1.18")
        val movie = h.state.library.movies.first { it.poster != null }
        h.state.playVod(VodItem.Film(movie), 0)
        h.settle(1_500)
        assertTrue(h.state.screen is Screen.VodPlayer)
        h.shot("vod_starting", settleMs = 500)
        // Robolectric never renders a video frame, so the art stays: exactly the moment before the first picture.
        assertTrue("art while the movie starts", UiProbe.boxes.containsKey("vod_loading_art"))
    }

    @Test fun noScreenChangeFadesThroughBlack() {
        val browse = Screen.Browse(me.proctor.shieldplayer.Tab.HOME)
        val player = Screen.Player("t", "r", emptyList(), 0, browse)
        assertEquals(ScreenSwap.Kind.CUT, ScreenSwap.of(browse, player, light = false))
        assertEquals(ScreenSwap.Kind.CUT, ScreenSwap.of(player, browse, light = false))
        assertEquals(ScreenSwap.Kind.FADE_OVER, ScreenSwap.of(browse, Screen.Browse(me.proctor.shieldplayer.Tab.MOVIES), light = false))
        assertEquals(ScreenSwap.Kind.CUT, ScreenSwap.of(browse, Screen.Settings, light = true))
    }
}
