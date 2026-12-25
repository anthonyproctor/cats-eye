package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.SettingsMenu
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.game.Betting
import me.proctor.shieldplayer.game.CompanionMode
import me.proctor.shieldplayer.game.CompanionPrefs
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 1.46: Betting on this TV in both states, on the made-up catalog: Settings, and the companion's side panel over a game
 *  whose made-up scores answer does hold odds. Shots go to previews/betting; Full is in FullShotsTest, the guide in FirstRunShotsTest. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class BettingShotsTest {
    @Test fun settingsAndPanelWithBettingOffAndOn() {
        val h = ShotHarness()
        h.dirOverride = File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile.resolve("betting")
        assertEquals("a new install", Betting.OFF, h.state.betting)
        for (b in Betting.entries) {
            h.state.chooseBetting(b)
            UiProbe.values.remove("gc"); UiProbe.boxes.remove("betting_row")
            val n = b.name.lowercase()
            h.leaveTouchMode(); h.state.go(Tab.SPORTS); h.settle(300); h.leaveTouchMode()
            fun cards() = h.state.sportsUi.let { ui -> me.proctor.shieldplayer.GameGroups.group(ui.now, ui.games, ui.idle) }
            h.settle(15_000) { h.state.sportsUi.loaded && cards().firstOrNull()?.game != null }
            h.settle(3_000)
            val cards = cards()
            assertTrue("$b: the made-up game leads", cards.first().game != null)
            CompanionPrefs(h.activity).mode = CompanionMode.ANY_SPORTS
            h.state.play("Sports Now", "sports:now", cards.map { it.best.channel }, 0)
            h.settle(5_000) { h.state.screen is Screen.Player }
            h.settle(34_000) // past the spoiler delay
            h.shot("panel_open_$n", settleMs = 500) // the panel is laid out on a draw
            assertTrue("$b: the side panel is up (${UiProbe.values.filterKeys { it.startsWith("gc") }}, ${(h.state.screen as? Screen.Player)?.let { it.title + it.index }})", UiProbe.values["gc"] != null)
            // Every tab the keys reach, left to right.
            val seen = LinkedHashSet<String>()
            repeat(8) { seen += UiProbe.values["gc"]!!.split("|")[1]; h.press(KeyEvent.KEYCODE_DPAD_RIGHT) }
            assertEquals("$b", if (b == Betting.OFF) listOf("STATS", "PLAYS", "BOX", "OPTIONS") else listOf("STATS", "PLAYS", "BETS", "BOX", "OPTIONS"), seen.toList())
            repeat(2) { h.press(KeyEvent.KEYCODE_DPAD_LEFT) } // Plays with it off, Bets with it on
            h.shot("panel_$n", settleMs = 1_200)
            val tabs = UiProbe.boxes["gc_tabs"]!!
            assertTrue("two tab rows at most", tabs.height <= (2 * 36 + 4) * 2f + 1)
            h.press(KeyEvent.KEYCODE_BACK); h.press(KeyEvent.KEYCODE_BACK); h.press(KeyEvent.KEYCODE_BACK)
            h.settle(1_000)
            SettingsMenu.openOn = SettingsMenu.Section.SPORTS; h.state.screen = Screen.Settings
            h.shot("settings_$n", settleMs = 1_500)
            val row = UiProbe.boxes["betting_row"]!!
            assertTrue("the betting row is on screen (${row.top}..${row.bottom})", row.top >= 0f && row.bottom <= 1080f && row.height > 40f)
        }
    }
}

/** 1.46: Live on a TV that never picked a team: Coming Up's one card, and OK lands in Settings, Sports and scores; Back returns. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class AddTeamsShotsTest {
    @Test fun comingUpSaysHowToAddTeams() {
        val h = ShotHarness()
        h.dirOverride = File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile.resolve("betting")
        me.proctor.shieldplayer.sync.Teams.starting = emptyList(); h.state.teamsChanged()
        h.state.go(Tab.LIVE); h.settle(1_500)
        h.press(KeyEvent.KEYCODE_DPAD_DOWN); h.press(KeyEvent.KEYCODE_DPAD_DOWN)
        h.shot("coming_up_no_teams", settleMs = 2_000)
        val card = UiProbe.boxes["upcard:addteams"]!!
        assertTrue("on screen (${card.top}..${card.bottom})", card.height > 100f && card.bottom <= 1080f)
    }
}
