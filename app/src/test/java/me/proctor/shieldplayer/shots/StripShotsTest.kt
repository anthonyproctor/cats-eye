package me.proctor.shieldplayer.shots

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.github.takahirom.roborazzi.captureRoboImage
import me.proctor.shieldplayer.game.EspnScores
import me.proctor.shieldplayer.game.FullFocus
import me.proctor.shieldplayer.game.Game
import me.proctor.shieldplayer.game.GameData
import me.proctor.shieldplayer.game.GameTeam
import me.proctor.shieldplayer.game.League
import me.proctor.shieldplayer.game.StripPage
import me.proctor.shieldplayer.game.Summary
import me.proctor.shieldplayer.ui.CompanionState
import me.proctor.shieldplayer.ui.FullCompanionPanel
import me.proctor.shieldplayer.ui.FullUi
import me.proctor.shieldplayer.ui.UiProbe
import me.proctor.shieldplayer.ui.companionVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 1.46: Full's strip on a TV with no hub, 960 x 540 dp: before, during and after, the league page, and nothing at all. Made-up games; shots in previews/strip. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class StripShotsTest {
    private val dir = File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile!!.resolve("strip")
    private fun team(id: String, abbr: String, name: String, score: String?, rec: String?) = GameTeam(id, abbr, name, name, name, score, null, rec)
    private val t0 = 1_796_580_000_000L
    private fun game(state: String) = Game("900001", League.NFL, t0, "", "DEN @ KC", state, when (state) { "pre" -> "4:25 PM"; "in" -> "7:41 - 3rd"; else -> "Final" }, "7:41", 3, team("12", "KC", "Kansas City Chiefs", "17", "8-3"), team("7", "DEN", "Denver Broncos", "10", "7-4"),
        null, null, if (state == "in") "W. Kerr pass short right to N. Gray for 9 yards to the DEN 14" else null, null, "Demo TV")
    private val summary: Summary get() = EspnScores.parseSummary(javaClass.getResource("/stadium/summary_nfl.json")!!.readText(), "DEN", "KC", League.NFL)!!

    private fun settle(ms: Long) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40)); Thread.sleep(20) }; shadowOf(Looper.getMainLooper()).idle() }

    private fun render(name: String, g: Game, s: Summary?, board: List<Game> = emptyList(), mine: Set<String> = emptySet(), page: StripPage = StripPage.MATCHUP, focus: Boolean = false) {
        UiProbe.on = true; UiProbe.boxes.clear(); UiProbe.values.clear(); FullUi.loadHeadshots = false
        val ctl = Robolectric.buildActivity(ComponentActivity::class.java).setup(); val a = ctl.get()
        val c = CompanionState().apply { open = true; full = true; game = g; this.board = board; this.mine = mine; stripPage = page }
        a.setContent { Box(Modifier.fillMaxSize().background(Color.Black)) { Box(Modifier.companionVideo(c)) { Box(Modifier.fillMaxSize().background(Color(0xFF245A30))) }
            FullCompanionPanel(c, g, g, s, 30, light = false, onDelay = {}, onCompact = {}, onExitPanel = {}) } }
        settle(700)
        if (focus) { runCatching { c.panelFocus.requestFocus() }; settle(200); c.panelFocused = true; c.fz = FullFocus.S(FullFocus.Zone.STRIP); settle(300) }
        dir.mkdirs(); a.window.decorView.captureRoboImage(File(dir, "$name.png").absolutePath)
        ctl.pause().stop().destroy(); settle(100)
    }
    private fun line() = UiProbe.values["gcf_strip_line"].orEmpty()

    /** Three other games on now, as the app's own fetch keeps them, 31 s old. */
    private fun board(): List<Game> {
        fun ev(id: String, a: String, h: String, sa: Int, sh: Int, p: Int) = """{"id":"$id","date":"2026-12-06T18:00Z","status":{"type":{"state":"in","shortDetail":"5:00 - $p"},"displayClock":"5:00","period":$p},"competitions":[{"competitors":[{"homeAway":"home","score":"$sh","team":{"id":"1$id","abbreviation":"$h"}},{"homeAway":"away","score":"$sa","team":{"id":"2$id","abbreviation":"$a"}}]}]}"""
        GameData.reset(); GameData.clock = { t0 }
        GameData.fetch = { _, _ -> """{"events":[${ev("901", "BUF", "NE", 14, 7, 3)},${ev("902", "DAL", "NYG", 21, 3, 4)},${ev("903", "GB", "CHI", 6, 6, 2)},${ev("904", "MIA", "NYJ", 24, 20, 4)}]}""" }
        val b = GameData.scoreboard(League.NFL)!!; GameData.clock = { t0 + 31_000 }
        return b
    }

    @Test fun beforeDuringAndAfter() {
        try {
            render("before", game("pre"), null); assertTrue(line(), line().startsWith("Denver Broncos (7-4) at Kansas City Chiefs (8-3)"))
            val b = board()
            render("during", game("in"), summary, b, setOf("903")); assertEquals("Last play: W. Kerr pass short right to N. Gray for 9 yards to the DEN 14", line())
            assertTrue("inside the strip", UiProbe.boxes["gcf_strip2"]!!.bottom <= UiProbe.boxes["gcf_strip"]!!.bottom)
            render("during_league", game("in"), summary, b, setOf("903"), StripPage.AROUND, focus = true); assertEquals("Around the league, on now", line()); assertTrue(UiProbe.boxes["gcf_strip_page"] != null)
            render("during_scores_only", game("in"), null, b); assertTrue(line().startsWith("Last play"))
            render("after", game("post"), summary, b); assertTrue(line(), line().isNotEmpty())
            for (n in listOf("before", "during", "after")) assertTrue(File(dir, "$n.png").exists())
            // Nothing at all: no strip, and the video is wider.
            val bare = game("in").copy(lastPlay = null, broadcast = null, home = team("12", "KC", "KC", "17", null), away = team("7", "DEN", "DEN", "10", null))
            render("nothing", bare, null, listOf(bare)); assertNull(UiProbe.boxes["gcf_strip"]?.takeIf { it.height > 0 && UiProbe.values["gcf_strip_line"]?.isNotEmpty() == true })
            assertTrue("the video took the room", UiProbe.boxes["gcf_left"]!!.width < 280f)
        } finally { GameData.reset() }
    }
}
