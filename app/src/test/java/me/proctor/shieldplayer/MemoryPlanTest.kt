package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 1.21: decoded art sized for the device, trimmed on the system's warnings, decoded at the display size. */
class MemoryPlanTest {
    @Test fun cacheBySizeClass() {
        // Full mode (not low-RAM, Light off: the Shield) keeps 1.20's 64 MB whatever the memory class (review 1.21 S4).
        assertEquals(MemoryPlan.DEFAULT_CACHE_KB, MemoryPlan.cacheKb(256, lowRam = false, light = false))
        assertEquals(MemoryPlan.DEFAULT_CACHE_KB, MemoryPlan.cacheKb(192, lowRam = false, light = false))
        assertEquals(MemoryPlan.DEFAULT_CACHE_KB, MemoryPlan.cacheKb(0, lowRam = false, light = false)) // unknown
        // Light mode or a low-RAM device: a twelfth of the memory class, 12 to 64 MB.
        assertEquals(MemoryPlan.MIN_CACHE_KB, MemoryPlan.cacheKb(128, lowRam = true, light = false)) // a 1 GB stick
        assertEquals(16 * 1024, MemoryPlan.cacheKb(192, lowRam = false, light = true))
        assertEquals(MemoryPlan.MIN_CACHE_KB, MemoryPlan.cacheKb(64, lowRam = false, light = true)) // never under 12 MB
        assertEquals(MemoryPlan.MIN_CACHE_KB, MemoryPlan.cacheKb(0, lowRam = true, light = true)) // unknown
    }

    @Test fun trimLevels() {
        assertEquals(MemoryPlan.Trim.HALF, MemoryPlan.trim(20))     // UI hidden
        assertEquals(MemoryPlan.Trim.QUARTER, MemoryPlan.trim(10))  // running low
        assertEquals(MemoryPlan.Trim.QUARTER, MemoryPlan.trim(15))  // running critical
        assertEquals(MemoryPlan.Trim.ALL, MemoryPlan.trim(40))      // background
        assertEquals(MemoryPlan.Trim.ALL, MemoryPlan.trim(80))      // complete
        assertEquals(MemoryPlan.Trim.NONE, MemoryPlan.trim(0))
    }

    @Test fun decodeAtDisplaySize() {
        // A 600 x 900 poster sampled by 2 is 300 x 450: scaled to 300 tall, not kept at 450.
        assertEquals(450 to 300, MemoryPlan.scaleTo(300, 450, 300))
        assertNull(MemoryPlan.scaleTo(300, 320, 300)) // within 10%: left alone
        assertNull(MemoryPlan.scaleTo(200, 250, 300)) // never upscaled
        assertNull(MemoryPlan.scaleTo(0, 0, 300))
    }
}
