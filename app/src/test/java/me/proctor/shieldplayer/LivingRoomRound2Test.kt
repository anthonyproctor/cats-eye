package me.proctor.shieldplayer

import me.proctor.shieldplayer.ui.ClockWidth
import me.proctor.shieldplayer.ui.SportsCardDims
import me.proctor.shieldplayer.ui.ToastHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Regression tests for the smaller docs/reviews/livingroom-1.16.3.md items fixed in round 2. */
class LivingRoomRound2Test {
    private fun src(rel: String) = listOf(File("src/main/java/me/proctor/shieldplayer"), File("app/src/main/java/me/proctor/shieldplayer")).first { it.isDirectory }.resolve(rel).readText()

    /** #26: the clock keeps one width from 9:59 to 10:00, so the nav beside it doesn't move. */
    @Test fun clockReservesItsWidestTime() {
        assertEquals(ClockWidth.widest("9:59 PM"), ClockWidth.widest("10:00 PM"))
        assertEquals("00:00 PM", ClockWidth.widest("9:59 PM"))
        assertEquals(ClockWidth.widest("09:59"), ClockWidth.widest("23:59"))
    }

    /** #28: two Toasts on screen at once (a fade between screens) draw one message, the newest screen's. */
    @Test fun onlyTheNewestToastDraws() {
        val a = Any(); val b = Any()
        ToastHost.owners += a; ToastHost.owners += b
        try { assertTrue(ToastHost.draws(b)); assertTrue(!ToastHost.draws(a)) } finally { ToastHost.owners.remove(a); ToastHost.owners.remove(b) }
    }

    /** #27: the Sports Now card's title stops at the logo column; a new chip scrolls the rows back to the start. */
    @Test fun sportsCardTitleNeverRunsUnderTheLogo() {
        assertEquals(SportsCardDims.LOGO - SportsCardDims.TITLE_END, androidx.compose.ui.unit.Dp(12f)) // the card's padding
        val s = src("ui/SportsNowScreen.kt")
        assertTrue(s.contains("Modifier.fillMaxWidth().padding(end = SportsCardDims.TITLE_END)"))
        assertTrue(s.contains("ui.nowRow.scrollToItem(0); ui.soonRow.scrollToItem(0)"))
    }
}

/** #15, #21: episode titles that are file names. */
class EpisodeTitleTest {
    @Test fun fileNameTitlesBecomeTitles() {
        assertEquals("Episode 2", EpisodeTitle.clean("Taken - Made Up Show - S01E02", 2))
        assertEquals("The Search", EpisodeTitle.clean("Made Up Show - S01E03 - The Search", 3))
        assertEquals("Pilot", EpisodeTitle.clean("Pilot", 1))
        assertEquals("Episode 4", EpisodeTitle.clean("", 4))
        assertEquals("Episode", EpisodeTitle.clean(null, 0))
        assertEquals("Homecoming", EpisodeTitle.clean("Show.S02E10.Homecoming", 10))
    }
}

/** #18: surfing from the guide counts each channel once. */
class GuideSurfTest {
    @Test fun eachChannelOnce() {
        val a = Channel("a", "A", "1", 5); val b = Channel("b", "B", "1", 6)
        assertEquals(listOf(a, b), me.proctor.shieldplayer.ui.GuideSurf.once(listOf(a, b, a, b)))
    }
}
