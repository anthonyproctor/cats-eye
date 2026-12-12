package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.AccountCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.30: after the hub's intro job lets go of a login, the TV rechecks the provider for a few seconds. */
class LeaseSettleTest {
    private val busy = AccountCheck(authOk = true, active = true, maxConnections = 1, activeConnections = 1)
    private val free = AccountCheck(authOk = true, active = true, maxConnections = 1, activeConnections = 0)

    @Test fun rechecksUntilTheJobsConnectionDrains() {
        val answers = ArrayDeque(listOf(busy, busy, free))
        var slept = 0L
        val c = LeasePolicy.settle(8_000, busy, { answers.removeFirst() }, { slept += it })
        assertFalse(LeasePolicy.busyOutside(c))
        assertEquals(3_000L, slept)
    }

    @Test fun givesUpAfterSettleTimeAndNeverWaitsWithoutTheFlag() {
        var slept = 0L
        var asked = 0
        assertTrue(LeasePolicy.busyOutside(LeasePolicy.settle(4_000, busy, { asked++; busy }, { slept += it })))
        assertEquals(4_000L, slept); assertEquals(4, asked)
        slept = 0
        assertTrue(LeasePolicy.busyOutside(LeasePolicy.settle(0, busy, { busy }, { slept += it })))
        assertEquals(0L, slept)
        assertEquals(free, LeasePolicy.settle(8_000, free, { busy }, { slept += it }))   // free at once: no wait
        assertEquals(0L, slept)
        LeasePolicy.settle(60_000, busy, { busy }, { slept += it })                      // capped
        assertEquals(LeasePolicy.MAX_SETTLE_MS, slept)
    }
}
