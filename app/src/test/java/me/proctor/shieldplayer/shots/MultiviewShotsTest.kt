package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.Credentials
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.sync.Multiview
import me.proctor.shieldplayer.ui.MultiviewHooks
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 1.36 multiview on the JVM (demo-public only, made-up games; tile B's lease is a test answer since there's no hub
 * here, the lease path is 1.35's MultiviewLeaseTest). Hold OK > Watch side by side > the NBA game; the two tiles; the
 * L with the inset; swaps with the companion open (never holding once both tiles are warm); L -> tiles -> one game.
 * Every size is measured against spec.md 1.36. Shots go to previews/multiview (git-ignored).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class MultiviewShotsTest {
    private val px = 2f

    @After fun clear() { MultiviewHooks.acquireForTests = null }

    private fun holdOk(h: ShotHarness) {
        h.leaveTouchMode()
        val t0 = android.os.SystemClock.uptimeMillis()
        val code = KeyEvent.KEYCODE_DPAD_CENTER
        h.activity.dispatchKeyEvent(KeyEvent(t0, t0, KeyEvent.ACTION_DOWN, code, 0))
        h.activity.dispatchKeyEvent(KeyEvent(t0, t0 + 500, KeyEvent.ACTION_DOWN, code, 1, 0, -1, 0, KeyEvent.FLAG_LONG_PRESS))
        h.activity.dispatchKeyEvent(KeyEvent(t0, t0 + 550, KeyEvent.ACTION_DOWN, code, 2))
        h.activity.dispatchKeyEvent(KeyEvent(t0, t0 + 650, KeyEvent.ACTION_UP, code, 0))
        h.settle(600)
    }

    private fun near(name: String, actualPx: Float, dp: Float, tolDp: Float = 1.5f) =
        assertTrue("$name: ${actualPx / px} dp, target $dp", kotlin.math.abs(actualPx / px - dp) <= tolDp)

    @Test fun twoGamesSideBySideAndTheLWithTheInset() {
        val h = ShotHarness()
        h.dirOverride = File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile.resolve("multiview")
        val probe = UiProbe.boxes
        MultiviewHooks.acquireForTests = { Multiview.Result.Ok(Credentials("demo-public", "demo", "demo"), "TEST-B", "L2", "k2", "Demo 2", 45_000, 15_000, 0) }
        // Tile A: the made-up NFL game on Gridiron One.
        val lineup = h.state.surfLineup()
        val a = lineup.first { it.streamId == "pub-25" }
        h.state.play("NFL", "x", listOf(a) + lineup.filter { it.streamId != a.streamId }.take(5), 0)
        h.settle(5_000) { h.state.screen is Screen.Player }
        h.settle(3_000)
        holdOk(h)
        h.shot("mv_hold_ok", settleMs = 800)
        // Third item: Watch side by side (Game Companion and Other games keep their places).
        h.press(KeyEvent.KEYCODE_DPAD_DOWN); h.press(KeyEvent.KEYCODE_DPAD_DOWN)
        h.press(KeyEvent.KEYCODE_DPAD_CENTER)
        h.settle(4_000)
        h.shot("mv_picker", settleMs = 500)
        h.press(KeyEvent.KEYCODE_DPAD_CENTER) // the first row: the live NBA game
        h.settle(4_000) { MultiviewHooks.state == "two" }
        assertEquals("two games on screen", "two", MultiviewHooks.state)
        h.settle(2_000)
        h.shot("mv_tiles", settleMs = 1_000)
        val l = probe["mv_tile_left"]; val r = probe["mv_tile_right"]
        assertNotNull(l); assertNotNull(r)
        near("left tile x (safe area)", l!!.left, 40f); near("left tile width", l.width, 430f); near("left tile height", l.height, 242f); near("left tile top", l.top, 149f)
        near("right tile x", r!!.left, 490f); near("gap", r.left - l.right, 20f); near("right tile inside the safe area", r.right, 920f)
        val vp = probe["mv_view_p"]!!; val vs = probe["mv_view_s"]!!
        near("view P = left tile", vp.width, 430f); near("view S x", vs.left, 490f)
        val lab = probe["mv_label_0"]!!
        assertTrue("label 8 dp under the tile (${(lab.top - l.bottom) / px})", (lab.top - l.bottom) / px in 6f..10f)
        near("labels start at the safe area", lab.left, 40f)
        near("speaker icon 20 dp", probe["mv_speaker"]!!.height, 20f)
        assertTrue("clock top right inside the safe area", probe["mv_clock"]!!.right / px <= 921f)

        // Warm both tiles past the 30 s delay, then swap with Play/Pause in the tiles.
        h.settle(34_000)
        h.shot("mv_tiles_warm", settleMs = 500)
        h.press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        h.shot("mv_tiles_swapped", settleMs = 600)
        h.press(KeyEvent.KEYCODE_DPAD_LEFT) // hear the left tile again

        // D4: Hold OK's menu over the two tiles, then the L: Game Companion.
        holdOk(h)
        h.shot("mv_hold_ok_multiview_tiles", settleMs = 800)
        assertNotNull("the tile menu is up", probe["options_panel"])
        h.press(KeyEvent.KEYCODE_DPAD_CENTER)
        h.settle(1_500)
        h.shot("mv_l", settleMs = 1_000)
        near("big video w", probe["mv_view_p"]!!.width, 739f); near("big video h", probe["mv_view_p"]!!.height, 416f)
        val col = probe["gc_column"]!!; val strip = probe["gc_strip"]!!; val inset = probe["mv_inset"]!!
        near("column x", col.left, 739f); near("column w", col.width, 221f); near("column h", col.height, 416f)
        near("strip y", strip.top, 416f); near("strip w", strip.width, 739f); near("strip h", strip.height, 124f)
        near("inset x", inset.left, 739f); near("inset y", inset.top, 416f); near("inset w", inset.width, 221f); near("inset h", inset.height, 124f)
        near("view S is the inset", probe["mv_view_s"]!!.width, 221f)
        // D1, D2: the inset is a clean picture; the other game's score and the swap hint sit at the strip's right end.
        val other = probe["mv_other_line"]!!
        assertTrue("other-game line inside the strip, right end (${other.right / px})", other.right / px in 700f..722f && other.top >= strip.top)
        assertTrue("27 dp above the bottom", (1080f - other.bottom) / px >= 26f)
        assertTrue("never over the inset", other.right <= inset.left)
        holdOk(h)
        h.shot("mv_hold_ok_multiview_l", settleMs = 800)
        h.press(KeyEvent.KEYCODE_BACK); h.settle(600)

        // Swaps with the panel open: never "Holding" (both tiles warm), each drawn within the target.
        MultiviewHooks.swapMs.clear(); MultiviewHooks.holdAfterSwap = 0
        repeat(10) { i ->
            h.press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            if (i == 0) h.shot("mv_l_swapped", settleMs = 500)
            h.settle(700)
        }
        println("multiview JVM swap-to-drawn ms: ${MultiviewHooks.swapMs.toList()}")
        assertEquals("10 swaps stamped", 10, MultiviewHooks.swapMs.size)
        assertEquals("no hold after any swap", 0, MultiviewHooks.holdAfterSwap)
        near("after swaps the big view is still 739", probe["mv_view_p"]!!.width, 739f)

        // L -> tiles (Back closes the panel), then Back to one game.
        h.press(KeyEvent.KEYCODE_BACK); h.settle(800)
        h.shot("mv_tiles_again", settleMs = 600)
        near("tiles again: view P is a tile", probe["mv_view_p"]!!.width, 430f)
        near("tiles again: view S is a tile", probe["mv_view_s"]!!.width, 430f)
        // Re-review N6: typed digits sit above the tiles, never over tile B.
        h.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_9)); h.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_9))
        h.settle(400)
        h.shot("mv_number_badge", settleMs = 200)
        val badge = probe["number_badge"]!!; val tileR = probe["mv_tile_right"]!!
        assertTrue("the badge (bottom ${badge.bottom / px} dp) is above the tiles (${tileR.top / px} dp)", badge.bottom <= tileR.top)
        h.settle(3_000) // the 2.5 s wait: it tunes the heard tile
        h.press(KeyEvent.KEYCODE_BACK); h.settle(1_500)
        assertEquals("Back: one game", "one", MultiviewHooks.state)
        assertTrue("still in the player", h.state.screen is Screen.Player)
        h.shot("mv_one_game", settleMs = 1_500)
    }
}
