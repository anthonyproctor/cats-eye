package me.proctor.shieldplayer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** gc-fix: when Left in the guide grid opens the Categories rail (the key path itself is in GcShotsTest). */
class GuideNavTest {
    private val now = 1_000_000L      // the view's start when it shows now
    private val min = now - 2 * 3600  // two hours back for catch-up

    @Test fun leftOnTheFirstVisibleCellAtNowOpensTheRail() {
        assertTrue(GuideNav.leftOpensRail(cellStart = now - 600, viewStart = now, nowView = now, minTime = min)) // started before the edge
        assertTrue(GuideNav.leftOpensRail(cellStart = now, viewStart = now, nowView = now, minTime = min))
    }

    @Test fun leftFurtherInStillMovesBackACell() {
        assertFalse(GuideNav.leftOpensRail(cellStart = now + 1800, viewStart = now, nowView = now, minTime = min))
    }

    @Test fun scrolledIntoTheFutureOrPastLeftPagesBackUntilNowOrTheStart() {
        assertFalse(GuideNav.leftOpensRail(cellStart = now + 7200, viewStart = now + 7200, nowView = now, minTime = min))
        assertFalse(GuideNav.leftOpensRail(cellStart = now - 3600, viewStart = now - 3600, nowView = now, minTime = min))
        assertTrue("at the earliest programme there's nothing to page to", GuideNav.leftOpensRail(cellStart = min, viewStart = min, nowView = now, minTime = min))
    }
}
