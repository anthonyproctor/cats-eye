package me.proctor.shieldplayer

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.36 multiview: the size targets, the swap model (SwapControllerTest), the key map, the idle guard, the decoder policy. */
class MultiviewModelTest {
    private fun near(a: Float, b: Float, tol: Float = 1f) = assertTrue("$a vs $b", kotlin.math.abs(a - b) <= tol)

    @Test fun tilesMatchTheSpecAtBothResolutions() {
        for ((w, h, k) in listOf(Triple(960f, 540f, 1f), Triple(1920f, 1080f, 2f), Triple(3840f, 2160f, 4f))) {
            val t = MultiviewLayout.tiles(w, h)
            near(t.left.w, 430f * k, k); near(t.left.h, 242f * k, k); near(t.left.x, 40f * k, k); near(t.left.y, 149f * k, k)
            near(t.right.x, 490f * k, k); near(t.right.right, w - 40f * k, 0.5f)
            near(t.right.x - t.left.right, 20f * k, 0.5f)
            near(t.left.w / t.left.h, 16f / 9f, 0.01f)
            assertFalse(t.left.overlaps(t.right))
        }
    }

    @Test fun theLWithTheInsetMatchesTheSpec() {
        for ((w, h, k) in listOf(Triple(960f, 540f, 1f), Triple(1920f, 1080f, 2f))) {
            val l = MultiviewLayout.l(w, h)
            near(l.big.w, 739f * k, k); near(l.big.h, 416f * k, k); near(l.big.x, 0f); near(l.big.y, 0f)
            near(l.column.x, 739f * k, k); near(l.column.w, 221f * k, k); near(l.column.h, 416f * k, k)
            near(l.strip.w, 739f * k, k); near(l.strip.h, 124f * k, k); near(l.strip.y, 416f * k, k)
            near(l.inset.x, 739f * k, k); near(l.inset.y, 416f * k, k); near(l.inset.w, 221f * k, k); near(l.inset.h, 124f * k, k)
            near(l.inset.w / l.inset.h, 16f / 9f, 0.02f)
            near(l.blackShare(w, h), 0f, 0.001f)
            val boxes = listOf(l.big, l.column, l.strip, l.inset)
            for (i in boxes.indices) for (j in boxes.indices) if (i < j) assertFalse("$i overlaps $j", boxes[i].overlaps(boxes[j]))
            // Every tab visible: two 34 dp rows leave the content 348 dp in a 416-tall column.
            near(l.column.h / k - 2 * 34f, 348f, 1f)
        }
    }

    @Test fun swapControllerInvariantsOverAThousandRandomOps() {
        val rnd = java.util.Random(36)
        val s = SwapController()
        var relayouts = 0; var swaps = 0; var retargetsOnSwap = 0
        repeat(1_000) {
            when (rnd.nextInt(6)) {
                0, 1 -> { val e = s.swap(); swaps++; if (e.relayout) relayouts++; if (s.mode == SwapController.Mode.L) { assertTrue(e.retarget); retargetsOnSwap++ } else assertFalse("tiles stay put", e.retarget) }
                2 -> s.hearView(rnd.nextInt(2))
                3 -> s.openCompanion()
                4 -> s.closeCompanion()
                5 -> if (rnd.nextInt(10) == 0) s.collapse(rnd.nextInt(2))
            }
            s.check()
            assertEquals("companion bound to the heard tile", s.heard, s.companionTile)
            assertEquals(setOf(0f, 1f), setOf(s.volume(0), s.volume(1)))
        }
        assertEquals("a swap never lays the views out again", 0, relayouts)
        assertTrue(swaps > 200 && retargetsOnSwap > 0)
    }

    @Test fun swapInTilesMovesSoundOnlyAndInTheLMovesTheGameBig() {
        val s = SwapController()
        assertEquals(0, s.heard); assertEquals(0, s.tileIn(0))
        s.swap()
        assertEquals(1, s.heard); assertEquals("tiles stay put", 0, s.tileIn(0))
        val open = s.openCompanion()
        assertTrue("the heard game goes big when the companion opens", open.retarget && open.relayout)
        assertEquals(1, s.tileIn(0))
        val sw = s.swap()
        assertTrue(sw.retarget && !sw.relayout)
        assertEquals(0, s.heard); assertEquals(0, s.tileIn(0))
        assertEquals(1f, s.volume(0)); assertEquals(0f, s.volume(1))
        s.closeCompanion()
        assertEquals(SwapController.Mode.TILES, s.mode)
        assertEquals("hear the right tile", SwapController.Effect(false, false), s.hearView(1))
        assertEquals(1, s.heard)
        assertEquals(null, s.hearView(1))
    }

    @Test fun keyMapMatchesTheTable() {
        val k = MultiviewKeys
        assertEquals(MultiviewKeys.Action.SWAP, k.action(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, false))
        assertEquals(MultiviewKeys.Action.SWAP, k.action(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, true))
        assertEquals(MultiviewKeys.Action.HEAR_LEFT, k.action(KeyEvent.KEYCODE_DPAD_LEFT, false))
        assertEquals(MultiviewKeys.Action.HEAR_RIGHT, k.action(KeyEvent.KEYCODE_DPAD_RIGHT, false))
        assertEquals(MultiviewKeys.Action.TO_PANEL, k.action(KeyEvent.KEYCODE_DPAD_LEFT, true))
        assertEquals(MultiviewKeys.Action.TO_PANEL, k.action(KeyEvent.KEYCODE_DPAD_UP, true))
        assertEquals(MultiviewKeys.Action.ZAP_UP, k.action(KeyEvent.KEYCODE_DPAD_UP, false))
        assertEquals(MultiviewKeys.Action.ZAP_DOWN, k.action(KeyEvent.KEYCODE_DPAD_UP, false, zapReversed = true))
        assertEquals("channel keys zap the heard tile with the panel open", MultiviewKeys.Action.ZAP_UP, k.action(KeyEvent.KEYCODE_CHANNEL_UP, true))
        assertEquals(MultiviewKeys.Action.NEXT_CH, k.action(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, false))
        assertEquals(MultiviewKeys.Action.PREV_CH, k.action(KeyEvent.KEYCODE_MEDIA_REWIND, true))
        assertEquals("no guide preview with two games", MultiviewKeys.Action.GUIDE_REFUSED, k.action(KeyEvent.KEYCODE_GUIDE, false))
        assertEquals(MultiviewKeys.Action.NONE, k.action(KeyEvent.KEYCODE_BACK, false))
    }

    @Test fun idleGuardAsksAfterFourHoursAndClosesAfterAMinuteWithNoAnswer() {
        val g = IdleGuard()
        g.start(0)
        assertEquals(IdleGuard.State.WATCHING, g.state(IdleGuard.IDLE_MS - 1))
        assertEquals(IdleGuard.State.ASKING, g.state(IdleGuard.IDLE_MS))
        assertEquals(IdleGuard.State.ASKING, g.state(IdleGuard.IDLE_MS + 59_000))
        assertEquals(IdleGuard.State.CLOSE_OTHER, g.state(IdleGuard.IDLE_MS + 60_000))
        g.key(IdleGuard.IDLE_MS + 61_000)
        assertEquals("OK keeps both", IdleGuard.State.WATCHING, g.state(IdleGuard.IDLE_MS + 62_000))
    }

    @Test fun decoderPolicy() {
        val p = TileDecoderPolicy
        assertEquals(TileDecoderPolicy.Verdict.KEEP, p.verdict("OMX.Nvidia.h264.decode", 200, 100)) // hardware: never judged by drops
        assertEquals(TileDecoderPolicy.Verdict.KEEP, p.verdict("c2.android.avc.decoder", 20, 280)) // software, under 10%
        assertEquals(TileDecoderPolicy.Verdict.STOP, p.verdict("c2.android.avc.decoder", 30, 270)) // software, 10%
        assertEquals(TileDecoderPolicy.Verdict.KEEP, p.verdict("OMX.google.h264.decoder", 5, 10)) // too few frames to judge
        assertTrue(p.isDecoderFailure(androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertFalse(p.isDecoderFailure(androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
    }

    @Test fun stillWatchingIsAnsweredFirstAndPlayPauseIsNeverSwallowed() {
        val k = MultiviewKeys
        assertEquals(MultiviewKeys.IdleAnswer.KEEP, k.idleAnswer(KeyEvent.KEYCODE_DPAD_CENTER, asking = true))
        assertEquals(MultiviewKeys.IdleAnswer.CLOSE_OTHER, k.idleAnswer(KeyEvent.KEYCODE_BACK, asking = true))
        assertEquals("Play/Pause keeps both and still swaps", MultiviewKeys.IdleAnswer.PASS, k.idleAnswer(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, asking = true))
        assertEquals(MultiviewKeys.IdleAnswer.PASS, k.idleAnswer(KeyEvent.KEYCODE_DPAD_CENTER, asking = false))
        assertEquals(MultiviewKeys.IdleAnswer.PASS, k.idleAnswer(KeyEvent.KEYCODE_BACK, asking = false))
        // The guard itself: any key resets it, so a key in the panel (which also passes through the player's preview
        // handler) clears the question.
        val g = IdleGuard(); g.start(0)
        assertEquals(IdleGuard.State.ASKING, g.state(IdleGuard.IDLE_MS))
        g.key(IdleGuard.IDLE_MS + 1_000)
        assertEquals(IdleGuard.State.WATCHING, g.state(IdleGuard.IDLE_MS + 2_000))
    }

    @Test fun tilesSayScoreInNSeconds() {
        assertEquals("Score in 20 s", TileWords.scoreIn("Showing in 20 s (30 s behind live)"))
        assertEquals("No data from ESPN right now", TileWords.scoreIn("No data from ESPN right now"))
        assertEquals(null, TileWords.scoreIn(null))
    }
}
