package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import me.proctor.shieldplayer.VodKeys.Action as A
import me.proctor.shieldplayer.VodKeys.Where as W

/** 1.20: the movie and episode player's keys, one thing per key per state (spec "1.20: VOD player key map"). */
class VodKeysTest {

    @Test fun okOnTheVideo() {
        assertEquals(A.PLAY_PAUSE, VodKeys.okUp(OkHold.Press.SHORT, error = false, skipIntro = false))
        assertEquals(A.OPTIONS, VodKeys.okUp(OkHold.Press.HOLD, error = false, skipIntro = false))
        assertEquals(A.RETRY, VodKeys.okUp(OkHold.Press.SHORT, error = true, skipIntro = false))
        assertEquals(A.SKIP_INTRO, VodKeys.okUp(OkHold.Press.SHORT, error = false, skipIntro = true))
    }

    /** 1.19: the key-up of the OK that picked an episode or a button reached the video and paused it. */
    @Test fun aStrayOkKeyUpDoesNothing() {
        assertEquals(A.NONE, VodKeys.okUp(OkHold.Press.NONE, error = false, skipIntro = false))
        assertEquals(A.NONE, VodKeys.okUp(OkHold.Press.NONE, error = true, skipIntro = true))
    }

    /** 1.19: Left past Previous episode or Right past Episodes seeked the video. */
    @Test fun leftAndRightNeverSeekFromTheEpisodeRow() {
        assertEquals(A.SCRUB_BACK, VodKeys.leftRight(W.VIDEO, right = false))
        assertEquals(A.SCRUB_AHEAD, VodKeys.leftRight(W.VIDEO, right = true))
        assertEquals(A.NONE, VodKeys.leftRight(W.EPISODE_ROW, right = false))
        assertEquals(A.NONE, VodKeys.leftRight(W.EPISODE_ROW, right = true))
        assertEquals(A.PASS, VodKeys.leftRight(W.OTHER, right = true))
    }

    @Test fun aTapIsTenSeconds() {
        assertEquals(10_000L, ScrubRules.stepMs(1_000, 1_000))
        assertTrue(ScrubRules.accept(0, 1_000, lastMoveAt = 990))
    }

    /** 1.19 grew the step by the count of key events: a two-second hold (about 30 repeats) jumped over half an hour. */
    @Test fun holdingGrowsByTimeAndIsThrottled() {
        // A 2 s hold at the system's 50 ms repeat: moves at most every 150 ms, 10 s each, so well under 3 minutes.
        var last = 0L; var moved = 0L
        val down = 10_000L
        var t = down
        if (ScrubRules.accept(0, t, last)) { last = t; moved += ScrubRules.stepMs(down, t) }
        t += 500
        while (t <= down + 2_000) { if (ScrubRules.accept(1, t, last)) { last = t; moved += ScrubRules.stepMs(down, t) }; t += 50 }
        assertTrue("moved $moved ms", moved in 60_000L..180_000L)
        assertEquals(30_000L, ScrubRules.stepMs(down, down + 2_500))
        assertEquals(60_000L, ScrubRules.stepMs(down, down + 4_000))
        assertFalse(ScrubRules.accept(3, 1_100, lastMoveAt = 1_000))
        assertTrue(ScrubRules.accept(3, 1_150, lastMoveAt = 1_000))
    }

    /**
     * Review 1.20 V2: paused with the cast row under the episode row, Right at the row's end jumped down into the cast
     * (the 2D focus search), and past the cast row's end it seeked. Now the row moves by hand and stays put at its ends,
     * and a key in the cast row is the cast row's (never a seek).
     */
    @Test fun pausedWithTheCastRowRightStaysInTheEpisodeRow() {
        assertEquals(A.NONE, VodKeys.leftRight(W.EPISODE_ROW, right = true))
        assertEquals(2, VodKeys.rowMove(3, 2, right = true)) // Episodes is the last: stay
        assertEquals(0, VodKeys.rowMove(3, 0, right = false)) // Previous is the first: stay
        assertEquals(1, VodKeys.rowMove(3, 0, right = true))
        assertEquals(0, VodKeys.rowMove(2, 1, right = false))
        assertEquals(A.PASS, VodKeys.leftRight(W.CAST_ROW, right = true))
        assertEquals(A.PASS, VodKeys.leftRight(W.CAST_ROW, right = false))
    }

    /** Review 1.20 V3: a long hold accelerates but one hold moves at most 10 minutes. */
    @Test fun oneHoldIsCapped() {
        var moved = 0L; var last = 0L; val down = 0L; var t = 0L
        while (t <= 10_000) { if (ScrubRules.accept(if (t == 0L) 0 else 1, t, last)) { last = t; val st = ScrubRules.cappedStep(ScrubRules.stepMs(down, t), moved); moved += st }; t += 50 }
        assertEquals(ScrubRules.MAX_PER_HOLD_MS, moved)
        assertEquals(0L, ScrubRules.cappedStep(60_000, ScrubRules.MAX_PER_HOLD_MS))
        assertEquals(10_000L, ScrubRules.cappedStep(10_000, 0))
    }
}
