package me.proctor.shieldplayer.ui

import androidx.compose.ui.graphics.Color
import me.proctor.shieldplayer.AccentId
import me.proctor.shieldplayer.LookId
import me.proctor.shieldplayer.ui.looks.CINEMATIC_TEXT_END
import me.proctor.shieldplayer.ui.looks.HeroScrim
import me.proctor.shieldplayer.ui.looks.LookThemes
import me.proctor.shieldplayer.ui.looks.PILLS_TEXT_END
import me.proctor.shieldplayer.ui.looks.RAIL_TEXT_END
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.19 (spec "woven hero"): the hero's text must stay readable over bright art. Wherever the text sits, the scrim is at
 * least [HeroScrim.TEXT_ALPHA] of the page colour, and through it the text and the muted meta keep a contrast of at
 * least 4.5:1 over pure white art (the worst case) in every Look.
 */
class HeroScrimTest {
    private val white = Color.White

    @Test fun textKeepsFourAndAHalfToOneOverWhiteArtInEveryLook() {
        for (look in LookId.entries) {
            val p = LookThemes.of(look, AccentId.AMBER)
            val (end, fromEnd) = when (look) { LookId.CINEMATIC -> CINEMATIC_TEXT_END to false; LookId.RAIL -> RAIL_TEXT_END to false; LookId.PILLS -> PILLS_TEXT_END to true }
            // Every point the text can reach, from the edge to where the text column ends.
            for (i in 0..20) {
                val x = if (fromEnd) 1f - end * i / 20f else end * i / 20f
                val a = HeroScrim.alphaAt(x, end, fromEnd)
                assertTrue("$look at $x: scrim $a", a >= HeroScrim.TEXT_ALPHA - 0.005f)
                for ((name, c) in listOf("text" to p.text, "muted" to p.textMuted, "white title" to Color.White)) {
                    val cr = HeroScrim.contrast(c, white, p.backgroundSolid, a)
                    assertTrue("$look $name at $x: contrast $cr", cr >= 4.5)
                }
            }
        }
    }

    @Test fun theScrimFadesOutPastTheText() {
        assertEquals(HeroScrim.EDGE_ALPHA, HeroScrim.alphaAt(0f, 0.5f), 0.005f)
        assertEquals(HeroScrim.TEXT_ALPHA, HeroScrim.alphaAt(0.5f, 0.5f), 0.005f)
        assertEquals(0f, HeroScrim.alphaAt(0.5f + HeroScrim.FADE, 0.5f), 0.005f)
        assertEquals(0f, HeroScrim.alphaAt(1f, 0.5f), 0.005f)
        // Mirrored for text on the right (Clean pills).
        assertEquals(HeroScrim.EDGE_ALPHA, HeroScrim.alphaAt(1f, 0.4f, fromEnd = true), 0.005f)
        assertEquals(HeroScrim.TEXT_ALPHA, HeroScrim.alphaAt(0.6f, 0.4f, fromEnd = true), 0.005f)
        assertEquals(0f, HeroScrim.alphaAt(0f, 0.4f, fromEnd = true), 0.005f)
        // The contrast arithmetic itself: white on black is 21:1, white on white 1:1.
        assertEquals(21.0, HeroScrim.contrast(Color.White, Color.Black, Color.Black, 0f), 0.01)
        assertEquals(1.0, HeroScrim.contrast(Color.White, Color.White, Color.Black, 0f), 0.01)
    }
}
