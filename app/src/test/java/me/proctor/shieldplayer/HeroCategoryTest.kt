package me.proctor.shieldplayer

import me.proctor.shieldplayer.ui.looks.quietCategory
import org.junit.Assert.assertEquals
import org.junit.Test

/** Review 1.20: the hero's stand-in line names the category quietly, in sentence case. */
class HeroCategoryTest {
    @Test fun sentenceCase() {
        assertEquals("Staff picks", quietCategory("STAFF PICKS"))
        assertEquals("Ar - series", quietCategory("AR - SERIES"))
        assertEquals("Drama", quietCategory("Drama"))
        assertEquals("TV Shows - Current", quietCategory("TV Shows - Current")) // mixed case is the provider's own: kept
    }
}
