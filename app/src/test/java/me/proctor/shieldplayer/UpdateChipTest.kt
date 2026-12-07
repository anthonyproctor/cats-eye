package me.proctor.shieldplayer

import me.proctor.shieldplayer.ui.UpdateWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.24: the Home Update ready chip's words. */
class UpdateChipTest {
    @Test fun namesTheVersion() = assertEquals("⬆ Update ready: 1.24.1", UpdateWords.chip("1.24.1", busy = false))
    @Test fun busyHidesTheVersion() = assertEquals("Updating…", UpdateWords.chip("1.24.1", busy = true))
    @Test fun shortEnoughForTheBar() = assertTrue(UpdateWords.chip("10.20.30", busy = false).length <= 28)
}
