package me.proctor.shieldplayer

import me.proctor.shieldplayer.sync.SyncPacing
import me.proctor.shieldplayer.ui.spoken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CachesAndPacingTest {
    @Test fun diskTrimExpiresThenEvictsLeastRecentlyUsed() {
        val now = 10_000_000_000L
        val files = listOf(DiskTrim.Entry("old", 10, now - 8 * 86_400_000L), DiskTrim.Entry("a", 40, now - 3000), DiskTrim.Entry("b", 40, now - 2000), DiskTrim.Entry("c", 40, now - 1000))
        val gone = DiskTrim.plan(files, budget = 90, ttl = 7 * 86_400_000L, now = now)
        assertEquals(listOf("old", "a"), gone) // expired first, then the oldest-used until under budget
        assertTrue(DiskTrim.plan(files.drop(1), 1000, 7 * 86_400_000L, now).isEmpty())
    }

    @Test fun samplingUsesTheLargerSide() {
        assertEquals(1, Images.sampleFor(342, 513, 300))
        assertEquals(2, Images.sampleFor(600, 900, 300))
        assertEquals(16, Images.sampleFor(300, 6000, 300))   // a very tall image can't decode huge
        assertEquals(2, Images.sampleFor(3840, 2160, 1920))
    }

    @Test fun recoveryResetsOnlyAfterAMinuteHealthyAndHasACap() {
        val b = RecoveryBudget(healthyMs = 60_000, totalCap = 6)
        repeat(4) { b.use() }
        assertFalse(b.canTry())
        b.ready(0); b.tick(30_000); assertFalse(b.canTry())   // up again, but not for long enough
        b.tick(61_000); assertTrue(b.canTry())                // a minute of good playback
        repeat(2) { b.use() }
        b.ready(100_000); b.tick(200_000)
        assertFalse(b.canTry())                               // the overall cap: 6 reconnects, then the friendly error
    }

    @Test fun syncPacing() {
        assertEquals(15 * 60_000L, SyncPacing.nextDelay(active = false, fails = 0, idleMs = 0))
        assertEquals(60_000L, SyncPacing.nextDelay(true, 0, 0))
        assertEquals(15 * 60_000L, SyncPacing.nextDelay(true, 0, 31 * 60_000L))
        assertEquals(120_000L, SyncPacing.nextDelay(true, 2, 0))
        assertEquals(10 * 60_000L, SyncPacing.nextDelay(true, 9, 0))
    }

    @Test fun iconWordsAreSaidOnce() {
        assertEquals("Rows", spoken("≡   Rows"))
        assertEquals("View", spoken("☰ View"))
        assertEquals("Search", spoken("⌕"))
    }
}
