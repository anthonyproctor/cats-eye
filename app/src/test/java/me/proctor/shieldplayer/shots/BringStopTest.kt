package me.proctor.shieldplayer.shots

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Independent review of 1.45, L9: Home closes the phone page at once, as phone sign-in does, not when a frame is next drawn. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class BringStopTest {
    private fun open(p: Int) = runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress(me.proctor.shieldplayer.PhoneSignInServer.lanAddress(), p), 500) } }.isSuccess

    @Test fun homeStopsThePageAtOnce() {
        assumeNotNull("needs a network", me.proctor.shieldplayer.PhoneSignInServer.lanAddress())
        val h = ShotHarness(); val s = h.state
        s.openBring(); h.settle(600); val b = s.bring!!
        b.startPhone(); h.settle(5_000) { b.url != null }
        val port = java.net.URL(b.url).port
        assertTrue(open(port))
        h.controller.pause().stop()
        assertFalse("closed before anything else runs", open(port)); assertFalse(b.phoneOn)
    }
}
