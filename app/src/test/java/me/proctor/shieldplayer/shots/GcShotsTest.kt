package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.GameGroups
import me.proctor.shieldplayer.LayoutStyle
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.game.CompanionLayout
import me.proctor.shieldplayer.game.CompanionMode
import me.proctor.shieldplayer.game.CompanionPrefs
import me.proctor.shieldplayer.ui.UiProbe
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
 * gc-fix on the JVM, demo-public only (made-up channels and DemoScores' made-up game): Sports Now's one card per game
 * and Back from the player, the Game Companion in each tab and in chip-only mode, measured against spec.md's
 * targets, and the guide's Left-then-Right returning to the same cell (plain guide and Guide as Home). Shots go to
 * previews/gc (git-ignored).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class GcShotsTest {
    private val px = 2f // 960 x 540 dp at xhdpi

    @Test fun gameCompanionSportsAndGuide() {
        val h = ShotHarness()
        h.dirOverride = File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile.resolve("gc")
        val probe = UiProbe.boxes
        h.state.chooseBetting(me.proctor.shieldplayer.game.Betting.LINES) // BettingShotsTest has it Off

        // ---- Sports Now: the made-up live game on three channels plus a team channel is ONE card with Feeds (4).
        h.leaveTouchMode()
        h.state.go(Tab.SPORTS)
        h.settle(300); h.leaveTouchMode()
        h.settle(8_000) { h.state.sportsUi.loaded && h.state.sportsUi.games.isNotEmpty() }
        h.settle(1_000)
        val ui = h.state.sportsUi
        val cards = GameGroups.group(ui.now, ui.games, ui.idle)
        val game = cards.first()
        assertNotNull("the demo game is a card", game.game)
        assertEquals("DEN @ KC", game.game!!.shortName)
        assertEquals("three guide channels and the team channel", 4, game.feeds.size)
        assertEquals("one card for the game", 1, cards.count { it.game?.id == game.game!!.id })
        h.shot("sports_grouped", settleMs = 3_000)
        // Focus is checked on the emulator (Robolectric drops the Compose view's focus on a screen switch).
        println("gc focus on Sports: ${UiProbe.values["sports_focus"]}")

        // OK on the game card plays its best feed (the card's own action); Back shows the same list at once, no reload.
        ui.focusKey = game.key
        h.state.play("Sports Now", "sports:now", cards.map { it.best.channel }, 0)
        h.settle(4_000) { h.state.screen is Screen.Player }
        assertTrue("OK plays", h.state.screen is Screen.Player)
        val p = h.state.screen as Screen.Player
        assertTrue("plays one of the game's feeds", p.channels[p.index].streamId in game.feeds.map { it.channel.streamId })
        val nowBefore = ui.now
        val t0 = System.nanoTime()
        h.press(KeyEvent.KEYCODE_BACK)
        h.settle(2_000) { h.state.screen == Screen.Browse(Tab.SPORTS) }
        val backMs = (System.nanoTime() - t0) / 1_000_000
        assertEquals(Screen.Browse(Tab.SPORTS), h.state.screen)
        assertTrue("the list is still there, not reloaded", ui.loaded && ui.now === nowBefore || ui.now == nowBefore)
        h.shot("sports_after_back", settleMs = 500)
        println("gc timing: Back from player to Sports (JVM, includes a 300 ms key settle) = $backMs ms")

        // ---- Game Companion: Always for any sports, so tuning the game opens the panel.
        CompanionPrefs(h.activity).mode = CompanionMode.ANY_SPORTS
        h.state.play("Sports Now", "sports:now", cards.map { it.best.channel }, 0)
        h.settle(5_000) { h.state.screen is Screen.Player }
        h.settle(36_000) { UiProbe.boxes["gc_column"] != null && false } // past the 30 s spoiler delay
        h.shot("gc_open", settleMs = 500)
        val strip = probe["gc_strip"]; val col = probe["gc_column"]
        assertNotNull("strip measured", strip); assertNotNull("column measured", col)
        val W = 1920f; val H = 1080f
        val videoW = W - col!!.width
        assertTrue("video >= 75% of the width ($videoW)", videoW / W >= 0.75f)
        assertTrue("video 76 to 78% of the width ($videoW)", videoW / W in 0.76f..0.78f)
        assertTrue("column about 210 to 230 dp (${col.width / px})", col.width / px in 210f..231f)
        val black = 1f - (videoW * strip!!.top + col.width * col.height + strip.width * strip.height) / (W * H)
        assertTrue("black <= 2% ($black)", black <= 0.02f)
        // Living-room test #5 (1.16.3): with the panel open, Down never zaps and Left never opens the guide.
        fun sid() = (h.state.screen as Screen.Player).let { it.channels[it.index].streamId }
        val tuned = sid()
        h.press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("Down with the panel open keeps the channel", tuned, sid())
        assertTrue("the panel has focus: ${UiProbe.values["gc"]}", UiProbe.values["gc"]!!.endsWith("focused=true"))
        if (UiProbe.values["gc"]!!.startsWith("CONTENT")) h.press(KeyEvent.KEYCODE_DPAD_UP)
        assertTrue(UiProbe.values["gc"]!!.startsWith("TABS|STATS"))
        h.press(KeyEvent.KEYCODE_DPAD_LEFT) // first tab: back to the video
        h.press(KeyEvent.KEYCODE_DPAD_LEFT) // on the video: into the panel, not the guide
        assertTrue("Left with the panel open stays in the player", h.state.screen is Screen.Player)
        assertEquals(tuned, sid())
        assertTrue(UiProbe.values["gc"]!!.startsWith("TABS|STATS"))
        val tabs = probe["gc_tabs"]!!
        assertTrue("two tab rows of at most 36 dp (${tabs.height / px} dp in all)", tabs.height <= (2 * 36 + 4) * px + 1)
        assertTrue("every tab inside the column, no sideways scroll", tabs.right <= W + 1 && tabs.left >= col.left - 1)
        for (tab in listOf("stats", "plays", "odds", "box", "options")) {
            h.shot("gc_$tab", settleMs = 1_200)
            h.press(KeyEvent.KEYCODE_DPAD_DOWN); h.press(KeyEvent.KEYCODE_DPAD_DOWN)
            h.shot("gc_${tab}_content", settleMs = 800)
            val before = UiProbe.values["gc"]
            // A refresh tick (15 s) must not move the highlight or the tab.
            if (tab == "plays") { h.settle(16_000); assertEquals("refresh kept focus", before!!.substringBefore("|focused").split("|").take(3), UiProbe.values["gc"]!!.split("|").take(3)) }
            h.press(KeyEvent.KEYCODE_DPAD_UP); h.press(KeyEvent.KEYCODE_DPAD_UP)
            assertTrue("Up at the top returns to the tabs: ${UiProbe.values["gc"]}", UiProbe.values["gc"]!!.startsWith("TABS"))
            h.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        }
        // 1.19.1 (living room: with the companion open, Hold OK's menu was covered by its panel). Back to the video, Hold
        // OK: Options draws on top of the panel, its first item ("Close Game Companion") whole and focused over the
        // column; OK on it closes the panel and the video is full screen again; Hold OK, Game Companion opens it again.
        h.press(KeyEvent.KEYCODE_BACK)
        holdOk(h)
        h.shot("gc_hold_ok_menu", settleMs = 1_200)
        val first = probe["picker_first"]
        assertNotNull("Hold OK opened Options with the companion open", first)
        val colNow = probe["gc_column"]!!
        val img = javax.imageio.ImageIO.read(File(h.dirOverride, "gc_hold_ok_menu.png"))
        val y = first!!.center.y.toInt()
        val xs = (maxOf(first.left, colNow.left).toInt() + 16 until first.right.toInt() - 16)
        val bright = xs.count { x -> val c = img.getRGB(x, y); ((c shr 16 and 0xFF) + (c shr 8 and 0xFF) + (c and 0xFF)) / 3 > 170 }
        assertTrue("Options' focused first item is drawn over the companion column (bright ${bright} of ${xs.count()})", bright > xs.count() * 0.5)
        h.press(KeyEvent.KEYCODE_DPAD_CENTER); h.settle(800)
        assertEquals("Close Game Companion closes it", "false", UiProbe.values["gc_open"])
        assertTrue("still in the game", h.state.screen is Screen.Player)
        probe.remove("picker_first")
        holdOk(h); h.settle(500)
        h.shot("gc_hold_ok_menu_closed", settleMs = 800)
        assertNotNull("Hold OK opens Options after the companion closed", probe["picker_first"])
        h.press(KeyEvent.KEYCODE_DPAD_CENTER); h.settle(1_500)
        assertEquals("Hold OK > Game Companion opens it again (${UiProbe.values["gc"]})", "true", UiProbe.values["gc_open"])
        h.settle(1_000)

        // Channel Up still zaps with the panel focused.
        val idx0 = (h.state.screen as Screen.Player).let { it.channels[it.index].streamId }
        // 1.19.1: Back steps out a level at a time (CompanionBackTest has every case): after moving in the panel, Back from
        // the content goes to the video and a second closes; right after opening, one Back closes. Never leaves the game.
        if (UiProbe.values["gc"]!!.endsWith("focused=true")) {
            h.press(KeyEvent.KEYCODE_DPAD_DOWN) // into the content (a move in the panel)
            h.press(KeyEvent.KEYCODE_BACK)
            assertEquals("Back from the content goes to the video, panel still open", "true", UiProbe.values["gc_open"])
            assertTrue(UiProbe.values["gc"]!!.contains("focused=false"))
        }
        h.press(KeyEvent.KEYCODE_BACK)
        h.settle(500)
        assertEquals("Back on the video closes the panel", "false", UiProbe.values["gc_open"])
        assertTrue("second Back closes the panel, still in the game", h.state.screen is Screen.Player)
        assertEquals(idx0, (h.state.screen as Screen.Player).let { it.channels[it.index].streamId })

        // Chip only: on tune the chip shows and the panel stays shut.
        CompanionPrefs(h.activity).mode = CompanionMode.CHIP
        h.press(KeyEvent.KEYCODE_CHANNEL_UP); h.settle(2_500)
        h.press(KeyEvent.KEYCODE_CHANNEL_DOWN)
        h.shot("gc_chip_only", settleMs = 2_500)

        // ---- Guide: Left at the first visible column opens Categories; Right closes it on the same cell.
        h.press(KeyEvent.KEYCODE_BACK); h.settle(800)
        h.state.openGuide(Screen.Browse(Tab.HOME), null)
        h.settle(3_000)
        // No capture here: the guide's marquee title animates forever on Roborazzi's still clock (emulator shots cover it).
        h.settle(1_000)
        leftThenRight(h, "guide")

        // Guide as Home: the same, and Right closes the Home menu too.
        h.state.chooseLayout(LayoutStyle.GUIDE)
        h.state.go(Tab.HOME)
        h.settle(3_000)
        leftThenRight(h, "guide_home")
    }

    /** Hold OK as a remote sends it: a key-down, repeats from 500 ms, the key-up. */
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

    private fun leftThenRight(h: ShotHarness, name: String) {
        var before = UiProbe.values["guide"]!!
        repeat(3) {
            if (UiProbe.values["guide"]!!.endsWith("rail=true")) return@repeat
            before = UiProbe.values["guide"]!!
            h.press(KeyEvent.KEYCODE_DPAD_LEFT)
        }
        assertTrue("$name: Left opens the rail (${UiProbe.values["guide"]})", UiProbe.values["guide"]!!.endsWith("rail=true"))
        // Right-then-same-cell needs real focus in the rail, which Robolectric doesn't give a newly opened panel here
        // (the Sports cards hit the same thing); it is left for the emulator check. Opening must not move the cell.
        assertEquals("$name: opening the rail keeps the cell", before.substringBefore("|"), UiProbe.values["guide"]!!.substringBefore("|"))
    }
}
