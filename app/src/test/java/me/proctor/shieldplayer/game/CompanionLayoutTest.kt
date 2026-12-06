package me.proctor.shieldplayer.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.13 QA item 5: the Game Companion panel's labels and the space it leaves the player's own overlays. */
class CompanionLayoutTest {
    private fun team(abbr: String) = GameTeam(abbr, abbr, abbr, abbr, abbr, null, null, null)
    private fun game(league: League, detail: String) =
        Game("1", league, null, "", "", "in", detail, null, null, team("BOS"), team("VAN"), null, null, null, null, null)

    @Test fun nhlOddsSayPuckLine() {
        assertEquals("Puck line", CompanionText.lineLabel(League.NHL))
        assertEquals("Spread", CompanionText.lineLabel(League.NFL))
        assertEquals("Spread", CompanionText.lineLabel(League.NBA))
    }

    @Test fun pickerRowsHaveNoDanglingDot() {
        assertEquals("VAN at BOS", CompanionText.pickerLabel(game(League.NHL, "")))
        assertEquals("VAN at BOS", CompanionText.pickerLabel(game(League.NHL, "  ")))
        assertEquals("VAN at BOS  ·  7:00 PM", CompanionText.pickerLabel(game(League.NHL, "7:00 PM")))
    }

    @Test fun theOverlayKeepsOutOfThePanel() {
        assertEquals(1f, CompanionLayout.overlayFraction(open = false))
        assertEquals(0.77f, CompanionLayout.overlayFraction(open = true), 0.0001f)
        assertEquals(1f, CompanionLayout.overlayFraction(true) + CompanionLayout.PANEL_FRACTION, 0.0001f)
        // The score chip sits below the clock (top inset 24 + the clock panel), never on it.
        assertTrue(CompanionLayout.CHIP_TOP_DP >= CompanionLayout.CLOCK_BOTTOM_DP + 8)
    }

    /** gc-fix targets (spec.md, revised): video 76 to 78% of the width, column about 210 to 230 dp, no black, tab rows <= 36 dp. */
    @Test fun squeezeBackMeetsTheTargets() {
        for ((w, h) in listOf(1920f to 1080f, 3840f to 2160f, 960f to 540f)) {
            val sq = CompanionLayout.squeeze(w, h)
            assertTrue("video width ${sq.videoWidthShare}", sq.videoWidthShare in 0.76f..0.78f)
            assertTrue("black ${sq.blackShare}", sq.blackShare <= 0.0001f)
            assertEquals("16:9 video", 16f / 9f, sq.video.w / sq.video.h, 0.001f)
            assertEquals("column takes exactly the rest", w, sq.video.w + sq.column.w, 0.01f)
            assertEquals("strip runs under the video", sq.video.w, sq.strip.w, 0.01f)
            assertEquals(h, sq.video.h + sq.strip.h, 0.01f)
        }
        val px = CompanionLayout.squeeze(1920f, 1080f)
        assertTrue("1080p video ${px.video.w}", px.video.w in 1460f..1500f)
        val dp = CompanionLayout.squeeze(960f, 540f)
        assertTrue("column ${dp.column.w} dp", dp.column.w in 210f..230f)
        assertTrue(CompanionLayout.TAB_H_DP <= 36)
        assertTrue(CompanionLayout.TEXT_MIN_SP >= 16)
    }

    /** 1.23: Bets is back, in Odds' place (this game's lines are its last section). */
    @Test fun betsTabIsBackInOddsPlace() {
        assertEquals(listOf("Stats", "Plays", "Bets", "Fantasy", "Box"), CompanionTab.entries.dropLast(1).map { it.label })
    }
}
