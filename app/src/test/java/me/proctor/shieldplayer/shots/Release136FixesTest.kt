package me.proctor.shieldplayer.shots

import me.proctor.shieldplayer.MultiviewAudio
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.game.ScheduleData
import me.proctor.shieldplayer.game.SportLeague
import me.proctor.shieldplayer.ui.MultiviewHooks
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

/** 1.36 small fixes: the League page's toast and Settings > Audio's side-by-side line. */
class MultiviewAudioNoteTest {
    @Test fun noteOnlyWhileSideBySide() {
        assertNull(MultiviewAudio.settingsNote("one"))
        assertEquals("Surround is off while two games play side by side.", MultiviewAudio.settingsNote("two"))
        assertEquals(MultiviewAudio.SURROUND_OFF, MultiviewAudio.settingsNote("starting"))
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class LeagueToastTest {
    private val realFetch = ScheduleData.fetch
    @After fun reset() { ScheduleData.fetch = realFetch }

    /** The 1.31 League page had no Toast, so "Reminder set" and "Not on your channels" never showed there. */
    @Test fun leaguePageShowsItsToast() {
        ScheduleData.fetch = { _, _ -> null } // no network in tests
        val h = ShotHarness()
        h.state.openLeague(SportLeague.NFL); h.settle(1_500)
        assertTrue(h.state.screen is Screen.League)
        UiProbe.boxes.remove("toast")
        h.state.showToast("Not on your channels"); h.settle(600)
        h.shot("league_toast", settleMs = 600, folder = "1.36")
        val box = assertNotNull("the toast draws on the League page", UiProbe.boxes["toast"]).let { UiProbe.boxes["toast"]!! }
        assertTrue("the toast sits at the bottom (top ${box.top} px of 1080)", box.top > 1080 * 0.7f && box.bottom <= 1080f)
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class AudioSideBySideLineTest {
    @After fun reset() { MultiviewHooks.state = "one" }

    private fun openAudio(h: ShotHarness, shot: String) {
        me.proctor.shieldplayer.SettingsMenu.openOn = me.proctor.shieldplayer.SettingsMenu.Section.AUDIO
        h.state.screen = Screen.Settings
        h.shot(shot, settleMs = 1_500, folder = "1.36") // the probes fill on the captured frame
    }

    @Test fun quietLineOnlyWhileTwoGamesPlay() {
        val h = ShotHarness()
        openAudio(h, "settings_audio_one_game")
        assertNotNull("Settings > Audio is showing", UiProbe.boxes["audio"])
        assertNull("one game: no line", UiProbe.boxes["audio:sbs"])
        h.state.screen = Screen.Browse(me.proctor.shieldplayer.Tab.LIVE); h.settle(1_000)
        UiProbe.boxes.clear()
        MultiviewHooks.state = "two"
        openAudio(h, "settings_audio_side_by_side")
        val line = assertNotNull("two games: the line shows", UiProbe.boxes["audio:sbs"]).let { UiProbe.boxes["audio:sbs"]!! }
        assertTrue("one line (${line.height} px)", line.height < 80f)
    }
}
