package me.proctor.shieldplayer

import me.proctor.shieldplayer.ui.UpdateWords
import me.proctor.shieldplayer.ui.UpdatePrefetch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.24: the Home Update ready chip's words. */
class UpdateChipTest {
    @Test fun namesTheVersion() = assertEquals("⬆ Update ready: 1.24.1", UpdateWords.chip("1.24.1", busy = false))
    @Test fun busyHidesTheVersion() = assertEquals("Updating…", UpdateWords.chip("1.24.1", busy = true))
    @Test fun shortEnoughForTheBar() = assertTrue(UpdateWords.chip("10.20.30", busy = false).length <= 28)
    @Test fun pressedSaysInstallerWhenReady() = assertEquals("Opening the installer for 1.25.0…", UpdateWords.pressed("1.25.0", ready = true))
    @Test fun pressedSaysDownloadingOtherwise() = assertEquals("Downloading 1.25.0…", UpdateWords.pressed("1.25.0", ready = false))
    @Test fun prefetchWaitsOnlyWhilePlaying() {
        val home = me.proctor.shieldplayer.Screen.Browse(me.proctor.shieldplayer.Tab.HOME)
        assertTrue(!UpdatePrefetch.waitForPlayback(home))
    }
}
