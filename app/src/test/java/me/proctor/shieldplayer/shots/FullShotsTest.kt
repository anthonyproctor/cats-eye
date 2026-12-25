package me.proctor.shieldplayer.shots

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import com.github.takahirom.roborazzi.captureRoboImage
import me.proctor.shieldplayer.game.EspnScores
import me.proctor.shieldplayer.game.FullFocus
import me.proctor.shieldplayer.game.FullLayout
import me.proctor.shieldplayer.game.Game
import me.proctor.shieldplayer.game.GameTeam
import me.proctor.shieldplayer.game.League
import me.proctor.shieldplayer.game.Summary
import me.proctor.shieldplayer.ui.CompanionState
import me.proctor.shieldplayer.ui.FullCompanionPanel
import me.proctor.shieldplayer.ui.FullUi
import me.proctor.shieldplayer.ui.TvText
import me.proctor.shieldplayer.ui.UiProbe
import me.proctor.shieldplayer.ui.companionVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * stadium: Game Companion Full on the JVM for NFL, NBA and NHL (made-up fixtures, no network; headshots show initials),
 * measured against spec.md's targets at 1080p and 4K. Shots go to previews/stadium (git-ignored). The video is a
 * stand-in gradient placed by the same modifier the player uses.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class FullShotsTest {
    private val dir = File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile.resolve("stadium")

    private fun fixture(n: String) = javaClass.getResource("/stadium/summary_$n.json")!!.readText()
    private fun team(id: String, abbr: String, score: String, rec: String) = GameTeam(id, abbr, abbr, abbr, abbr, score, null, rec)
    private fun nfl() = Game("900001", League.NFL, null, "", "DEN @ KC", "in", "7:41 - 3rd", "7:41", 3, team("12", "KC", "17", "8-3"), team("7", "DEN", "10", "7-4"),
        "2nd & 6 at DEN 14", "KC", "W. Kerr pass short right to N. Gray for 9 yards to the DEN 14", null, "Demo TV")
    private fun nba() = Game("900002", League.NBA, null, "", "DEN @ LAL", "post", "Final", "0.0", 4, team("13", "LAL", "115", "12-9"), team("7", "DEN", "105", "15-6"),
        null, null, "Made-up player A2 makes 2-pt shot", null, "Demo TV")
    private fun nhl() = Game("900003", League.NHL, null, "", "COL @ DAL", "in", "8:30 - 2nd", "8:30", 2, team("25", "DAL", "1", "13-8-2"), team("17", "COL", "2", "15-6-1"),
        null, null, "Made-up skater C3 Goal (2) Deflected", null, "Demo TV")

    private fun settle(ms: Long = 600) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40)); Thread.sleep(20) }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun render(name: String, g: Game, summary: Summary?, pxW: Float, pxH: Float, zone: FullFocus.Zone = FullFocus.Zone.VIDEO,
                       betting: me.proctor.shieldplayer.game.Betting = me.proctor.shieldplayer.game.Betting.LINES, linesKept: Boolean = false): CompanionState {
        UiProbe.on = true; UiProbe.boxes.clear()
        FullUi.loadHeadshots = false
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val c = CompanionState().apply { open = true; full = true; game = g; this.betting = betting; hub = true
            if (linesKept) { stripPage = me.proctor.shieldplayer.game.StripPage.LINES; side = me.proctor.shieldplayer.game.FullSide.BETS } }
        activity.setContent {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                Box(Modifier.companionVideo(c)) {
                    Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF2E6B3A), Color(0xFF1C4426)))), contentAlignment = Alignment.Center) {
                        TvText("Video (stand-in)", color = Color.White.copy(alpha = 0.6f), size = 20.sp)
                    }
                }
                FullCompanionPanel(c, g, g, summary, 30, light = false, onDelay = {}, onCompact = {}, onExitPanel = {})
            }
        }
        settle()
        if (zone != FullFocus.Zone.VIDEO) {
            // Robolectric can't always give a fresh Compose view real focus; the highlight is drawn from state either way.
            runCatching { c.panelFocus.requestFocus() }
            settle(200)
            c.panelFocused = true; c.fz = FullFocus.S(zone, action = 0)
            settle(300)
        }
        dir.mkdirs()
        activity.window.decorView.captureRoboImage(File(dir, "$name.png").absolutePath)
        measure(name, pxW, pxH)
        // Leave nothing running for the next test class in this sandbox.
        controller.pause().stop().destroy()
        settle(100)
        return c
    }

    /** Measures the drawn boxes against spec.md's targets. */
    private fun measure(name: String, W: Float, H: Float) {
        val b = UiProbe.boxes
        val top = b["gcf_top"]!!; val left = b["gcf_left"]!!; val right = b["gcf_right"]!!; val strip = b["gcf_strip"]!!
        val videoL = left.right; val videoR = right.left
        val videoW = videoR - videoL; val videoH = strip.top - top.bottom
        println("stadium $name: video ${videoW.toInt()} x ${videoH.toInt()} px (${"%.1f".format(100 * videoW / W)}% of width), columns ${left.width.toInt()} / ${right.width.toInt()} px, top bar ${top.height.toInt()} px (${"%.1f".format(100 * top.height / H)}%), strip ${strip.height.toInt()} px, ${UiProbe.values["gcfull"]}")
        assertTrue("$name: video >= 60% of the width", videoW / W >= 0.60f)
        assertEquals("$name: 16:9 video", 16f / 9f, videoW / videoH, 0.01f)
        assertEquals("$name: columns equal", left.width, right.width, 2f)
        assertEquals("$name: centered", W / 2, (videoL + videoR) / 2, 2f)
        assertTrue("$name: top bar <= 20% of the height", top.height <= 0.2f * H + 1f)
        assertTrue("$name: columns full height", left.height >= H - 1 && right.height >= H - 1)
        assertTrue("$name: strip reaches the bottom", strip.bottom >= H - 1)
        val covered = left.width * H + right.width * H + top.width * top.height + strip.width * strip.height + videoW * videoH
        assertTrue("$name: no black (${1 - covered / (W * H)})", 1 - covered / (W * H) <= 0.005f)
    }

    private fun summary(n: String, g: Game) = EspnScores.parseSummary(fixture(n), g.away.abbr, g.home.abbr, g.league)

    @Test fun nflNbaNhlAt1080p() {
        render("full_nfl", nfl(), summary("nfl", nfl()), 1920f, 1080f)
        val fit = UiProbe.values["gcfull"]!!
        assertTrue("NFL: 4 leaders (not 5, so text stays 16 sp), 6 dominance rows, 3 scoring plays ($fit)", fit.endsWith("lead=4|dom=6|plays=3"))
        // 1.23 (owner read the charts backwards): away is the top edge, home the bottom, beside each chart, inside the
        // top bar; the old legend and the label row above win probability are gone.
        for (c in listOf("gcf_flow", "gcf_wp")) {
            val top = UiProbe.boxes[c + "_top"]!!; val bottom = UiProbe.boxes[c + "_bottom"]!!; val chart = UiProbe.boxes[c]!!
            assertTrue("$c: away label at the top edge", kotlin.math.abs(top.top - chart.top) <= chart.height * 0.25f && top.bottom < chart.center.y)
            assertTrue("$c: home label at the bottom edge", kotlin.math.abs(bottom.bottom - chart.bottom) <= chart.height * 0.25f && bottom.top > chart.center.y)
            assertTrue("$c: labels left of the chart", top.right <= chart.left && bottom.right <= chart.left)
            assertTrue("$c: inside the top bar", chart.bottom <= UiProbe.boxes["gcf_top"]!!.bottom + 1f)
        }
        render("full_nba", nba(), summary("nba", nba()), 1920f, 1080f)
        render("full_nhl", nhl(), summary("nhl", nhl()), 1920f, 1080f)
        assertTrue("NHL: no win probability chart", UiProbe.boxes["gcf_wp"] == null)
        render("full_nfl_top_focused", nfl(), summary("nfl", nfl()), 1920f, 1080f, FullFocus.Zone.TOP)
        render("full_nfl_left_focused", nfl(), summary("nfl", nfl()), 1920f, 1080f, FullFocus.Zone.LEFT)
        // Missing sections: a summary with no Full data still draws the frame, and nothing is black.
        render("full_nfl_no_summary", nfl(), null, 1920f, 1080f)
        assertTrue("no flow chart without scoring plays", UiProbe.boxes["gcf_flow"] == null)
    }

    /** 1.46: before kickoff the top bar's right side has the lines; with betting off it's empty, a kept Lines page and Bets
     *  column fall back, and Show is gone from the top bar. */
    @Test fun bettingOffHidesTheLines() {
        val odds = me.proctor.shieldplayer.game.Odds("KC -3.5", "44.5", "-180", "155", "Sample Book")
        val g = nfl().copy(state = "pre", detail = "4:25 PM", odds = odds, downDistance = null, possession = null)
        for (b in me.proctor.shieldplayer.game.Betting.entries) {
            val n = b.name.lowercase()
            render("full_betting_$n", g, null, 1920f, 1080f, betting = b)
            assertEquals("$b: the lines in the top bar", b.lines, UiProbe.boxes["gcf_odds"] != null)
            render("full_betting_${n}_top", g, null, 1920f, 1080f, FullFocus.Zone.TOP, b)
            render("full_betting_${n}_strip", g, null, 1920f, 1080f, FullFocus.Zone.STRIP, b, linesKept = true).let { c ->
                assertEquals(if (b.lines) "Spread KC -3.5" else null, UiProbe.values["gcf_strip_line"]?.takeIf { it.startsWith("Spread") }?.substringBefore("  "))
                assertEquals(if (b.shown) me.proctor.shieldplayer.game.FullSide.BETS else me.proctor.shieldplayer.game.FullSide.STATS, c.side)
                assertEquals("$b: page hint", b.shown, UiProbe.boxes["gcf_strip_page"] != null)
            }
        }
    }

    @Config(qualifiers = "w960dp-h540dp-land-xxxhdpi")
    @Test fun nflAt4K() {
        render("full_nfl_4k", nfl(), summary("nfl", nfl()), 3840f, 2160f)
        val v = FullLayout.compute(3840f, 2160f, whole = true).video
        assertEquals(2456f, v.w); assertEquals(1382f, v.h)
    }

    /** All text at least 16 sp: no smaller size anywhere in the Full view's source. */
    @Test fun noTextUnder16sp() {
        val src = listOf("app/src/main/java/me/proctor/shieldplayer/ui/GameCompanionFullUi.kt", "src/main/java/me/proctor/shieldplayer/ui/GameCompanionFullUi.kt")
            .map(::File).first { it.exists() }.readText()
        val sizes = Regex("(\\d+(?:\\.\\d+)?)\\.sp").findAll(src).map { it.groupValues[1].toFloat() }.toList()
        assertTrue(sizes.isNotEmpty())
        assertTrue("sizes $sizes", sizes.all { it >= FullLayout.TEXT_MIN_SP })
    }
}
