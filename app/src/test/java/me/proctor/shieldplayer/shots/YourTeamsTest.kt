package me.proctor.shieldplayer.shots

import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.SettingsMenu
import me.proctor.shieldplayer.sync.Teams
import me.proctor.shieldplayer.ui.UiProbe
import me.proctor.shieldplayer.ui.YourTeams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1.18: Settings > Sports and scores > Your Teams on the TV, the same list and record as the setup page. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class YourTeamsTest {
    @Test fun leaguesAndTeamsComeFromTheSetupPagesList() {
        assertEquals(listOf("NFL", "NBA", "NHL", "MLB", "College"), YourTeams.LEAGUES.map { it.second })
        assertEquals(32, YourTeams.teams("nfl").size)
        assertTrue(YourTeams.teams("nfl").all { it.first in Teams.ALL })
        assertEquals(Teams.ALL.size, YourTeams.LEAGUES.sumOf { YourTeams.teams(it.first).size })
        assertTrue("names without the league", YourTeams.teams("nfl").any { it.second == "Broncos" })
        assertEquals(listOf("a", "b"), YourTeams.toggle(listOf("a"), "b"))
        assertEquals(listOf("a"), YourTeams.toggle(listOf("a", "b"), "b"))
        assertTrue(YourTeams.summary(Teams.BEFORE_146).startsWith("Following Broncos, Nuggets, Avalanche, Packers, Bucks, Brewers, Wisconsin Badgers."))
    }

    @Test fun toggleSavesToTheHouseholdRecordAndBack() {
        val h = ShotHarness()
        h.dirOverride = java.io.File(java.io.File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile, "1.18")
        val before = Teams.selected(h.state.sync.store)
        SettingsMenu.openOn = SettingsMenu.Section.SPORTS
        h.state.screen = Screen.Settings
        h.shot("settings_your_teams", settleMs = 2_000)
        assertTrue(UiProbe.boxes.containsKey("teams_leagues"))
        assertTrue(UiProbe.boxes.containsKey("teams_list"))
        // The pane's first option is the NFL pill; the team pills sit below. Toggle one team on, then off again.
        val key = "nfl.ari"
        Teams.save(h.state.sync.store, YourTeams.toggle(before, key))
        assertTrue(key in Teams.selected(h.state.sync.store))
        Teams.save(h.state.sync.store, YourTeams.toggle(Teams.selected(h.state.sync.store), key))
        assertEquals(before, Teams.selected(h.state.sync.store))
    }
}
