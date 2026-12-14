package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 1.34.2: a "stream limit" right after this TV's own stream dropped waits and checks again before blaming another device. */
class LimitGraceTest {
    private val t0 = 1_000_000_000L

    @Test fun onlyTheStreamLimitWaits() {
        val g = LimitGrace()
        for (k in ErrorKind.entries.filter { it != ErrorKind.STREAM_LIMIT }) assertNull(g.nextWait(k, t0, wasOpen = true))
    }

    @Test fun midPlayDropWaitsFiveTimesThenGivesUp() {
        val g = LimitGrace()
        var now = t0
        val waits = mutableListOf<Long>()
        while (true) { val w = g.nextWait(ErrorKind.STREAM_LIMIT, now, wasOpen = true) ?: break; waits += w; now += w }
        assertEquals(listOf(5_000L, 10_000L, 15_000L, 20_000L, 30_000L), waits)
        assertEquals(80_000L, waits.sum())
    }

    @Test fun freshStartWithNoRecentStreamShowsTheLimitAtOnce() {
        assertNull(LimitGrace().nextWait(ErrorKind.STREAM_LIMIT, t0, wasOpen = false))
    }

    @Test fun aStreamOpenWithinNinetySecondsCounts() {
        val g = LimitGrace()
        g.streamOpen(t0)
        assertEquals(5_000L, g.nextWait(ErrorKind.STREAM_LIMIT, t0 + 60_000, wasOpen = false))
        val old = LimitGrace()
        old.streamOpen(t0)
        assertNull(old.nextWait(ErrorKind.STREAM_LIMIT, t0 + 120_000, wasOpen = false))
    }

    @Test fun aFailureWithinNinetySecondsCountsToo() {
        val g = LimitGrace()
        assertNull(g.nextWait(ErrorKind.STREAM_LIMIT, t0, wasOpen = false))
        assertEquals(5_000L, g.nextWait(ErrorKind.STREAM_LIMIT, t0 + 20_000, wasOpen = false))
    }

    @Test fun playingAgainResetsTheWaits() {
        val g = LimitGrace()
        assertEquals(5_000L, g.nextWait(ErrorKind.STREAM_LIMIT, t0, wasOpen = true))
        assertEquals(10_000L, g.nextWait(ErrorKind.STREAM_LIMIT, t0 + 5_000, wasOpen = true))
        g.streamOpen(t0 + 20_000)
        assertEquals(5_000L, g.nextWait(ErrorKind.STREAM_LIMIT, t0 + 30_000, wasOpen = true))
    }

    @Test fun aLaterDropGetsAFreshWindow() {
        val g = LimitGrace()
        var now = t0
        while (true) { now += g.nextWait(ErrorKind.STREAM_LIMIT, now, wasOpen = true) ?: break }
        assertEquals(5_000L, g.nextWait(ErrorKind.STREAM_LIMIT, now + 10 * 60_000, wasOpen = true))
    }
}
