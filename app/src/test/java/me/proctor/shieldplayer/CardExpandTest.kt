package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CardExpandTest {
    @Test fun expandsOnlyAfterTheDwell() {
        val g = ExpandGate()
        g.key(down = true, repeatCount = 0, now = 0); g.key(false, 0, 50)
        g.focus("r|m:1", 50)
        assertFalse(g.ready(1_000))
        assertTrue(g.ready(1_550))
    }

    @Test fun skimmingAlongARowNeverExpands() {
        val g = ExpandGate()
        // A press every 400 ms for 10 s: focus changes each time, the dwell never completes.
        for (i in 0 until 25) {
            val t = i * 400L
            g.key(true, 0, t); g.focus("r|m:$i", t); g.key(false, 0, t + 80)
            assertFalse(g.ready(t + 399))
        }
    }

    @Test fun noExpansionWhileTheDpadIsHeld() {
        val g = ExpandGate()
        g.focus("r|m:1", 0)
        g.key(true, 0, 0)
        g.key(true, 5, 100) // auto-repeat: held
        assertFalse(g.ready(5_000))
        assertEquals(120, g.waitMs(5_000))
        g.key(false, 0, 5_000)
        assertFalse(g.ready(5_100)) // quiet time after the last key
        assertTrue(g.ready(5_000 + ExpandGate.QUIET_MS))
    }

    @Test fun refocusingTheSameCardKeepsItsDwell() {
        val g = ExpandGate()
        g.focus("r|m:1", 0)
        g.focus("r|m:1", 1_400) // back from the expanded card's buttons
        assertTrue(g.ready(1_500))
    }

    @Test fun clearedFocusNeverExpands() {
        val g = ExpandGate()
        g.focus(null, 0)
        assertFalse(g.ready(10_000))
    }

    @Test fun waitIsBoundedBelowSoTheLoopNeverSpins() {
        val g = ExpandGate()
        g.focus("k", 0)
        assertTrue(g.waitMs(10_000) >= 32)
        assertEquals(1_500, g.waitMs(0))
    }

    @Test fun oneTrailerViewIsReusedNeverOnePerCard() {
        var destroyed = 0
        val slot = SingleSlot<Any> { destroyed++ }
        val a = slot.obtain { Any() }
        repeat(50) { assertSame(a, slot.obtain { Any() }) } // fifty cards, one view
        assertEquals(1, slot.created); assertEquals(1, slot.live)
        slot.release() // pause, background or player start
        assertEquals(1, destroyed); assertEquals(0, slot.live); assertNull(slot.current())
        slot.release() // twice is harmless
        assertEquals(1, destroyed)
        slot.obtain { Any() }
        assertEquals(2, slot.created); assertEquals(1, slot.live)
    }

    @Test fun primaryButtonLabels() {
        val m = Movie("1", "Fake Film (2020)", null, null, "c", 0, "mp4")
        val s = Show("2", "Fake Show", null, null, null, null, null, "c", 0)
        assertEquals("Play", CardInfo.primaryLabel(Tile.Film(m), null))
        assertEquals("Resume 42 min", CardInfo.primaryLabel(Tile.Film(m), ResumePoint('m', "1", null, 42 * 60_000L + 5_000, 90 * 60_000L, 0)))
        assertEquals("Resume 1 h 5 min", CardInfo.primaryLabel(Tile.Film(m), ResumePoint('m', "1", null, 65 * 60_000L, 120 * 60_000L, 0)))
        assertEquals("Resume S3 E1", CardInfo.primaryLabel(Tile.Series(s), ResumePoint('e', "9", "2", 1_000, 2_000, 0, "S3:E1")))
        assertEquals("Play", CardInfo.primaryLabel(Tile.Series(s), null))
        assertEquals("Play", CardInfo.primaryLabel(Tile.Series(s), ResumePoint('e', "9", "2", 1_000, 2_000, 0, "garbled")))
    }

    @Test fun badgesInOrderAndSkipBlanks() {
        assertEquals(listOf("★ 7.8", "2021", "3 seasons", "New episode", "TV-MA"), CardInfo.badges(7.8, 2021, 3, 1, "TV-MA"))
        assertEquals(listOf("2019", "1 season", "4 new episodes"), CardInfo.badges(null, 2019, 1, 4, " "))
        assertEquals(emptyList<String>(), CardInfo.badges(0.0, null, 0, 0, null))
        assertEquals(listOf("PG-13"), CardInfo.badges(null, null, null, null, "PG-13"))
    }

    /** final-1.16.1 M1: Back collapsed the card and the dwell, still counted, expanded it again at once. */
    @Test fun backKeepsTheCardClosedUntilFocusMoves() {
        val g = ExpandGate()
        g.focus("m:1", 0)
        assertTrue(g.ready(2_000))
        g.dismiss() // Back
        assertFalse(g.ready(2_100)); assertFalse(g.ready(60_000))
        g.focus("m:2", 61_000); assertTrue(g.ready(63_000)) // focus moved: the next card expands as usual
        g.focus("m:1", 64_000); assertTrue(g.ready(66_000)) // and coming back to the first one does too
    }
}
