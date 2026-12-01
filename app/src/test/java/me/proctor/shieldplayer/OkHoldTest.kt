package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.19.1: Hold OK in the players opens Options however the remote reports the hold. */
class OkHoldTest {

    @Test fun aTapIsShort() {
        val h = OkHold()
        assertFalse(h.down(1_000, 1_000, 0, false))
        assertEquals(OkHold.Press.SHORT, h.up(1_000, 1_120))
    }

    @Test fun theUsualRepeatIsAHold() {
        val h = OkHold()
        h.down(1_000, 1_000, 0, false)
        assertTrue(h.down(1_000, 1_500, 1, true))
        assertFalse(h.down(1_000, 1_550, 2, false)) // counted once
        assertEquals(OkHold.Press.HOLD, h.up(1_000, 1_700))
    }

    /** The 1.19 bug: only repeatCount == 1 counted; a first repeat seen as 2 or later never opened Options. */
    @Test fun aLaterRepeatStillCounts() {
        val h = OkHold()
        h.down(1_000, 1_000, 0, false)
        assertTrue(h.down(1_000, 1_600, 3, false))
        assertEquals(OkHold.Press.HOLD, h.up(1_000, 1_800))
    }

    @Test fun theLongPressFlagAloneCounts() {
        val h = OkHold()
        h.down(1_000, 1_000, 0, false)
        assertTrue(h.down(1_000, 1_100, 0, true))
        assertEquals(OkHold.Press.HOLD, h.up(1_000, 1_200))
    }

    /** A remote that sends no repeats at all: the key-up's own timing decides. */
    @Test fun noRepeatsButHeldLong() {
        val h = OkHold()
        h.down(1_000, 1_000, 0, false)
        assertEquals(OkHold.Press.HOLD, h.up(1_000, 1_000 + OkHold.HOLD_MS))
    }

    /** The first key-down went elsewhere (the OK that opened the player): its key-up does nothing here. */
    @Test fun anUnseenPressIsIgnored() {
        val h = OkHold()
        assertEquals(OkHold.Press.NONE, h.up(500, 2_000))
        // A repeat whose first down was missed still starts a press, and its key-up is a hold.
        assertTrue(h.down(3_000, 3_600, 4, false))
        assertEquals(OkHold.Press.HOLD, h.up(3_000, 3_700))
    }

    @Test fun eachPressStartsClean() {
        val h = OkHold()
        h.down(1_000, 1_000, 0, false); h.down(1_000, 1_500, 1, false); h.up(1_000, 1_600)
        h.down(2_000, 2_000, 0, false)
        assertEquals(OkHold.Press.SHORT, h.up(2_000, 2_100))
    }
}
