package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MonogramTest {
    @Test fun monograms() {
        assertEquals("DN", Monogram.of("Demo News 24"))
        assertEquals("DN", Monogram.of("US: Demo News HD"))
        assertEquals("DN", Monogram.of("|UK| Demo News"))
        assertEquals("GO", Monogram.of("Golf"))
        assertEquals("HD", Monogram.of("HD")) // nothing else to use
        assertEquals("TV", Monogram.of("***"))
    }

    @Test fun colorIndexInRange() {
        for (n in listOf("a", "Demo", "", "zzz")) assertTrue(Monogram.colorIndex(n, 8) in 0..7)
    }
}
