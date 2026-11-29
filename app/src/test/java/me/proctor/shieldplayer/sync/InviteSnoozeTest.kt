package me.proctor.shieldplayer.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InviteSnoozeTest {
    @Test fun notNowWaitsSevenDays() {
        val t0 = 1_800_000_000_000L
        assertTrue(InviteSnooze.shouldAsk(0, t0)) // never snoozed
        val until = InviteSnooze.until(t0)
        assertFalse(InviteSnooze.shouldAsk(until, t0 + 6 * 86_400_000L))
        assertTrue(InviteSnooze.shouldAsk(until, t0 + 7 * 86_400_000L))
    }
}
