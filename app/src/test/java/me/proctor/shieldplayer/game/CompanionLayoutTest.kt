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
        // Info bar, clock, error card and badges get the left three quarters while the panel is open.
        assertEquals(1f, CompanionLayout.overlayFraction(open = false))
        assertEquals(0.75f, CompanionLayout.overlayFraction(open = true))
        assertEquals(1f, CompanionLayout.overlayFraction(true) + CompanionLayout.PANEL_FRACTION, 0.0001f)
        // The score chip sits below the clock (top inset 24 + the clock panel), never on it.
        assertTrue(CompanionLayout.CHIP_TOP_DP >= CompanionLayout.CLOCK_BOTTOM_DP + 8)
    }

    @Test fun delayButtonLabelsFitThePanel() {
        // At 20 sp (about 11 dp a character) inside a 240 dp panel with 14 dp padding and a pill's 2 x 18 dp.
        for (l in listOf(CompanionText.SLOWER, CompanionText.FASTER) + Tabs.labels) assertTrue(l, l.length * 11 + 36 <= 240 - 28)
    }

    private object Tabs { val labels = listOf("Score", "Stats", "Plays", "Odds", "Bets", "Fantasy") }
}
