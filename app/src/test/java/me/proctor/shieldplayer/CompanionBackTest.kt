package me.proctor.shieldplayer

import me.proctor.shieldplayer.game.CompanionBack
import me.proctor.shieldplayer.game.CompanionFocus
import me.proctor.shieldplayer.game.FullFocus
import me.proctor.shieldplayer.game.CompanionFocus.Zone as C
import me.proctor.shieldplayer.game.FullFocus.Zone as F
import org.junit.Assert.assertEquals
import org.junit.Test

/** 1.19.1: Back in the Game Companion steps out one level at a time; right after opening, one Back closes it. */
class CompanionBackTest {
    private val CLOSE = CompanionFocus.BackStep.CLOSE
    private val VIDEO = CompanionFocus.BackStep.TO_VIDEO
    private val CONTENT = CompanionFocus.BackStep.TO_CONTENT

    @Test fun rightAfterOpeningOneBackCloses() {
        // The owner's two presses: the panel opens with focus inside it; the first Back only moved focus to the video.
        assertEquals(CLOSE, CompanionBack.step(panelFocused = true, navigated = false, full = false, compactZone = C.TABS, fullZone = F.VIDEO))
        assertEquals(CLOSE, CompanionBack.step(panelFocused = true, navigated = false, full = true, compactZone = C.TABS, fullZone = F.LEFT))
    }

    @Test fun compactStepsOut() {
        assertEquals(CONTENT, CompanionBack.step(true, true, false, C.TABS, F.VIDEO))   // the tab row at the top
        assertEquals(VIDEO, CompanionBack.step(true, true, false, C.CONTENT, F.VIDEO))
        assertEquals(CLOSE, CompanionBack.step(true, true, false, C.VIDEO, F.VIDEO))
        assertEquals(CLOSE, CompanionBack.step(false, true, false, C.CONTENT, F.VIDEO)) // focus on the video
    }

    @Test fun fullStepsOut() {
        assertEquals(CONTENT, CompanionBack.step(true, true, true, C.TABS, F.TOP))      // the top bar's menu
        assertEquals(VIDEO, CompanionBack.step(true, true, true, C.TABS, F.LEFT))
        assertEquals(VIDEO, CompanionBack.step(true, true, true, C.TABS, F.RIGHT))
        assertEquals(CLOSE, CompanionBack.step(true, true, true, C.TABS, F.VIDEO))
        assertEquals(CLOSE, CompanionBack.step(false, true, true, C.TABS, F.LEFT))
    }

    /** Review 1.19.1 LOW 5: from the top menu, Back goes back to where focus came from. */
    @Test fun theTopMenuStepsBackToWhereFocusCameFrom() {
        assertEquals(VIDEO, CompanionBack.step(true, true, false, C.TABS, F.VIDEO, menuFromVideo = true))
        assertEquals(CONTENT, CompanionBack.step(true, true, false, C.TABS, F.VIDEO, menuFromVideo = false))
        assertEquals(VIDEO, CompanionBack.step(true, true, true, C.TABS, F.TOP, menuFromVideo = true))
    }

    /** Review 1.19.1 MED 2: in the panel OK acts on the key-up and only for a tap; a hold never runs the row. */
    @Test fun okInThePanelActsOnTheKeyUpOfATap() {
        val c = me.proctor.shieldplayer.ui.CompanionState()
        val holds = mutableListOf<Boolean>()
        c.onHoldOk = { holds += it }
        // A tap: nothing on the key-down, act on the key-up.
        assertEquals(false, c.okKey(true, 1_000, 1_000, 0, false))
        assertEquals(true, c.okKey(false, 1_000, 1_100, 0, false))
        // A hold with repeats: Options once at the first repeat, the row never.
        assertEquals(false, c.okKey(true, 2_000, 2_000, 0, false))
        assertEquals(false, c.okKey(true, 2_000, 2_500, 1, true))
        assertEquals(false, c.okKey(true, 2_000, 2_550, 2, false))
        assertEquals(false, c.okKey(false, 2_000, 2_700, 0, false))
        assertEquals(listOf(false), holds)
        // A remote with no repeats: the hold is known at the key-up; Options then, the row never.
        assertEquals(false, c.okKey(true, 5_000, 5_000, 0, false))
        assertEquals(false, c.okKey(false, 5_000, 5_000 + OkHold.HOLD_MS, 0, false))
        assertEquals(listOf(false, true), holds)
        // The key-up of the OK that opened the panel (its key-down went elsewhere): nothing.
        assertEquals(false, c.okKey(false, 9_000, 9_100, 0, false))
        assertEquals(2, holds.size)
    }
}
