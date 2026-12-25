package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.game.GameData
import me.proctor.shieldplayer.game.ScheduleData
import me.proctor.shieldplayer.game.SportLeague
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 1.41: the NFL page's scores and a game's page, on made-up ESPN answers (test/resources/gamepage: invented teams,
 * players and clips), measured against the spec's targets (docs/design/spec.md "1.41") on the 960 x 540 dp canvas
 * (2 px per dp). Shots go to previews/1.41.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class GamePageShotsTest {
    private fun fx(n: String) = javaClass.getResource("/gamepage/$n")!!.readText()
    private fun dp(px: Float) = px / 2f
    private fun box(name: String) = assertNotNull("$name on screen", UiProbe.boxes[name]).let { UiProbe.boxes[name]!! }

    @After fun reset() { ScheduleData.reset(); GameData.reset() }

    private fun harness(): ShotHarness {
        UiProbe.boxes.clear(); UiProbe.focused.clear()
        val answer = { u: String, _: Int ->
            when {
                "/summary?event=800000001" in u -> fx("summary_final_ot.json")
                "/summary?event=800000003" in u -> fx("summary_live.json")
                "/summary?event=800000002" in u -> fx("summary_final_ot.json").replace("Foxes vs. Owls: Game Highlights", "Foxes kick a long field goal")
                "/summary?" in u -> null
                "football/nfl/scoreboard" in u -> fx("scoreboard_week.json")
                else -> null
            }
        }
        ScheduleData.fetch = answer
        GameData.fetch = answer
        val h = ShotHarness()
        h.dirOverride = File(File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile, "1.41")
        return h
    }

    private fun openNfl(h: ShotHarness) {
        h.settle(20_000) { h.state.screen is Screen.Browse }
        h.state.openLeague(SportLeague.NFL)
        h.settle(4_000) { UiProbe.boxes.containsKey("game:800000003") }
    }

    @Test fun nflPageShowsScoresAndOpensTheGameAndBackLandsOnIt() {
        val h = harness()
        openNfl(h)
        h.shot("nfl_scores", settleMs = 2_500)
        // Final rows: both scores, "Final/OT", inside the row; the live row's quarter and clock.
        for (k in listOf("score:800000001:away", "score:800000001:home", "status:800000001", "status:800000003")) box(k)
        val row = box("game:800000001"); val st = box("status:800000001")
        assertTrue("status inside its row", st.right <= row.right + 1 && st.left >= row.left)
        assertTrue("row at least 40 dp tall", dp(row.height) >= 40f)
        // Down into the list (live game first), OK opens its page.
        h.press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue("the live game has focus", UiProbe.focused["game:800000003"] == true)
        h.press(KeyEvent.KEYCODE_DPAD_CENTER); h.settle(300); h.leaveTouchMode(); h.settle(2_200)
        assertTrue(h.state.screen is Screen.Game)
        h.shot("game_live", settleMs = 2_500)
        box("game:header"); box("game:stats"); box("game:leaders")
        assertTrue("team logos at 56 dp", dp(box("game:header").height) >= 56f)
        assertEquals("football/nfl:800000003", h.state.leagueReturn)
        // Live, not on their channels in the test: no YouTube, no big tile; focus starts in the sections.
        assertEquals(null, UiProbe.boxes["game:big"]); assertEquals(null, UiProbe.boxes["game:actions"])
        h.press(KeyEvent.KEYCODE_BACK); h.settle(300); h.leaveTouchMode(); h.settle(2_200)
        assertTrue(h.state.screen is Screen.League)
        // Robolectric gives a lazy list row no focus after a screen switch (FantasyReturnTest says the same), so the
        // row's focus is checked on the TV; here the return was asked for and consumed.
        assertNull(h.state.leagueReturn)
    }

    @Test fun finalGamePageHasHighlightsStatsAndScoring() {
        val h = harness()
        openNfl(h)
        val week = ScheduleData.leagueGames(SportLeague.NFL)!!.value
        h.state.openGame(week.first { it.id == "800000001" }, SportLeague.NFL)
        // Robolectric: the old screen's focus goes with it and the view drops to touch mode (a TV never is).
        h.settle(300); h.leaveTouchMode()
        h.settle(3_000) { UiProbe.boxes.containsKey("game:clips") }
        h.shot("game_final", settleMs = 2_500)
        // One big highlight (ESPN's recap) first, the two short clips under "More clips".
        val big = box("game:big")
        assertEquals(760f, dp(big.width), 2f); assertEquals(96f, dp(big.height), 2f)
        assertTrue("focus starts on the big highlight", UiProbe.focused["game:big"] == true)
        box("game:clips"); box("clip:0"); box("clip:1")
        assertEquals("two short clips, the rest refused or the recap", null, UiProbe.boxes["clip:2"])
        val c = box("clip:0")
        assertEquals(250f, dp(c.width), 2f); assertEquals(96f, dp(c.height), 2f)
        // Down through the sections: the scoring by quarter comes on screen.
        repeat(4) { h.press(KeyEvent.KEYCODE_DPAD_DOWN) }
        h.shot("game_final_scoring", settleMs = 1_500)
        box("game:linescore")
    }

    @Test fun noRecapLeadsWithTheFullGameOnYoutube() {
        val h = harness()
        openNfl(h)
        val week = ScheduleData.leagueGames(SportLeague.NFL)!!.value
        h.state.openGame(week.first { it.id == "800000002" }, SportLeague.NFL)
        h.settle(300); h.leaveTouchMode()
        h.settle(3_000) { UiProbe.boxes.containsKey("game:big") }
        h.shot("game_final_youtube", settleMs = 2_500)
        val big = box("game:big"); val line = box("game:big:line")
        assertEquals(760f, dp(big.width), 2f)
        assertTrue("the line stays inside the tile", line.right <= big.right)
        assertTrue("focus starts on the YouTube tile", UiProbe.focused["game:big"] == true)
        box("clip:2") // all three short clips under it
    }
}
