package me.proctor.shieldplayer.shots

import me.proctor.shieldplayer.DemoMode
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.StreamSlot
import me.proctor.shieldplayer.VodItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 1.17 (recheck-1.16.2 N2): nothing plays after the activity stops. The movie player gives back its stream slot (and
 * lease) on ON_STOP, so no provider connection can open or read on it, and takes one again on ON_START.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class OffScreenTest {
    @Test fun moviePlayerLetsGoOnStop() {
        val h = ShotHarness()
        val show = h.state.library.shows.first()
        val info = DemoMode.seriesInfo(show)!!
        h.state.playVod(VodItem.Ep(show, info.episodes.getValue(info.seasons.first()), 0), 0)
        h.settle(4_000) { StreamSlot.heldNow() > 0 }
        assertTrue("playing holds a slot", StreamSlot.heldNow() > 0)

        h.controller.pause().stop() // Home: the launcher comes to the front
        h.settle(1_500)
        assertEquals("off screen, no slot (no stream, no lease) is held", 0, StreamSlot.heldNow())
        h.settle(3_000)
        assertEquals("and nothing takes one back while off screen", 0, StreamSlot.heldNow())
        assertTrue(h.state.screen is Screen.VodPlayer)

        h.controller.start().resume() // back to Cats Eye: the player takes a slot again
        h.settle(4_000) { StreamSlot.heldNow() > 0 }
        assertTrue(StreamSlot.heldNow() > 0)
        h.state.screen = Screen.Browse(me.proctor.shieldplayer.Tab.HOME)
        h.settle(1_000)
        assertEquals("leaving the player gives it back", 0, StreamSlot.heldNow())
    }
}
