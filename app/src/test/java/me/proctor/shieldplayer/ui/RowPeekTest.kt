package me.proctor.shieldplayer.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Test

class RowPeekTest {
    /** The focused row (at the anchor) plus its padding, the next title and half the next cards must fit. */
    private fun fits(area: Float, info: Boolean, scale: Float): Boolean {
        val f = RowPeek.fit(area.dp, info, scale)
        val card = 195f * f.cardScale
        val used = f.billboard.value + RowPeek.ANCHOR.value + card + 70f + card * (if (scale > 1f) 0.4f else 0.5f)
        return used <= area + 0.5f
    }

    @Test fun nextRowAlwaysPeeks() {
        for (area in listOf(440f, 454f, 480f)) for (info in listOf(true, false)) for (s in listOf(0.8f, 1f, 1.25f))
            assertTrue("area=$area info=$info scale=$s", fits(area, info, s))
    }

    @Test fun sizesStillDiffer() {
        val s = RowPeek.fit(454.dp, false, 0.8f).cardScale; val m = RowPeek.fit(454.dp, false, 1f).cardScale; val l = RowPeek.fit(454.dp, false, 1.25f).cardScale
        assertTrue(s < m && m < l)
        assertTrue(RowPeek.fit(454.dp, true, 1f).billboard.value >= 64f)
        val si = RowPeek.fit(454.dp, true, 0.8f).cardScale; val mi = RowPeek.fit(454.dp, true, 1f).cardScale; val li = RowPeek.fit(454.dp, true, 1.25f).cardScale
        assertTrue("info on: $si < $mi < $li", si < mi && mi < li)
    }
}
