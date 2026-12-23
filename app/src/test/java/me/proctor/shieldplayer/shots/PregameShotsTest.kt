package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.ReminderStore
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.game.GameData
import me.proctor.shieldplayer.game.ScheduleData
import me.proctor.shieldplayer.game.SportLeague
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 1.42: OK on a game that starts soon asks "Go to channel now" or "Set a reminder" (made-up teams and channels). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class PregameShotsTest {
    private val row = "game:800000004"
    private var network = "TVN"
    private var answer: (String, Int) -> String? = { _, _ -> null }
    @After fun reset() { ScheduleData.reset(); GameData.reset() }

    private fun open(inMinutes: Long): ShotHarness {
        UiProbe.boxes.clear(); UiProbe.focused.clear()
        val at = java.time.Instant.now().plusSeconds(inMinutes * 60).truncatedTo(java.time.temporal.ChronoUnit.MINUTES).toString().replace(":00Z", "Z")
        answer = { u: String, _: Int ->
            if ("football/nfl/scoreboard" in u) javaClass.getResource("/gamepage/scoreboard_week.json")!!.readText().replace("2026-12-21T23:15Z", at).replace("TVN", network) else null
        }
        ScheduleData.fetch = answer; GameData.fetch = answer
        val h = ShotHarness()
        h.dirOverride = File(File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile, "1.42")
        return h
    }

    private fun focusRow(h: ShotHarness) {
        h.state.openLeague(SportLeague.NFL)
        h.settle(4_000) { UiProbe.boxes.containsKey(row) }
        h.shot("nfl_upcoming", settleMs = 2_500) // the list draws on a capture (GamePageShotsTest does the same)
        repeat(8) { if (UiProbe.focused[row] != true) h.press(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertTrue("the game has focus: ${UiProbe.focused.filterValues { it }.keys} ${ScheduleData.leagueGames(SportLeague.NFL)?.value?.map { it.id + it.network }}", UiProbe.focused[row] == true)
    }
    private fun ok(h: ShotHarness) { h.press(KeyEvent.KEYCODE_DPAD_CENTER); h.settle(2_000) { h.state.pregameAsk != null }; h.settle(600) }

    @Test fun okAsksThenGoesToTheChannelOrSetsTheReminder() {
        val h = open(45)
        val ch = h.state.rawLive.first().channels.first()
        network = "ESPN2"
        h.state.saveChannelEdits(h.state.channelEdits().copy(renamed = mapOf(ch.streamId to "US: ESPN 2")))
        ScheduleData.reset(); ScheduleData.fetch = answer // Home may have read the week with the old network
        focusRow(h)
        ok(h)
        assertNotNull("the choice is up", h.state.pregameAsk)
        assertEquals(ch.streamId, h.state.pregameAsk!!.channel.streamId)
        assertTrue("Go to channel now has focus", UiProbe.focused["pregame:go"] == true)
        h.shot("pregame_choice", settleMs = 500)
        // Back: nothing set, and the game keeps focus.
        h.press(KeyEvent.KEYCODE_BACK); h.settle(1_200)
        assertNull(h.state.pregameAsk); assertTrue(h.state.screen is Screen.League)
        assertTrue("focus is back on the game", UiProbe.focused[row] == true)
        assertFalse(ReminderStore.load(h.activity).hasGame("game:football/nfl:800000004"))
        // Down to the reminder: set, and asked again it says so.
        ok(h); h.press(KeyEvent.KEYCODE_DPAD_DOWN); h.press(KeyEvent.KEYCODE_DPAD_CENTER); h.settle(1_200)
        assertTrue(ReminderStore.load(h.activity).hasGame("game:football/nfl:800000004"))
        assertTrue("focus is back on the game", UiProbe.focused[row] == true)
        ok(h); assertTrue(h.state.pregameAsk!!.reminded)
        h.shot("pregame_reminded", settleMs = 500)
        // Another screen opening takes the choice with it (review 1.42 #1).
        val league = h.state.screen
        h.state.openGuide(league, null); assertNull(h.state.pregameAsk)
        h.state.screen = league; h.settle(2_500); h.shot("nfl_again", settleMs = 500)
        repeat(8) { if (UiProbe.focused[row] != true) h.press(KeyEvent.KEYCODE_DPAD_DOWN) }
        ok(h); assertNotNull(h.state.pregameAsk)
        // A reminder comes due over the choice: the choice goes, and the reminder's button has focus (review 1.42 #1).
        val soon = System.currentTimeMillis() / 1000
        me.proctor.shieldplayer.ui.ReminderUi.toggleGame(h.activity, "game:football/nfl:9", "football/nfl:9", "Bees at Foxes", soon + 2, ch, null)
        h.settle(8_000) { UiProbe.focused["reminder:go"] == true }
        assertNull("the choice made way", h.state.pregameAsk)
        assertTrue("the reminder has focus", UiProbe.focused["reminder:go"] == true)
        h.shot("reminder_over_choice", settleMs = 300)
        h.press(KeyEvent.KEYCODE_BACK); h.settle(1_500)
        repeat(8) { if (UiProbe.focused[row] != true) h.press(KeyEvent.KEYCODE_DPAD_DOWN) }
        ok(h); assertNotNull(h.state.pregameAsk)
        // OK on Go: the channel plays.
        h.press(KeyEvent.KEYCODE_DPAD_CENTER); h.settle(1_000)
        val p = h.state.screen as Screen.Player
        assertEquals(ch.streamId, p.channels[p.index].streamId)
    }

    /** 1.43: moving on while the channel is still being looked up never opens the first game's choice over another. */
    @Test fun movingOnWhileItLooksDropsTheChoice() {
        val h = open(45); network = "ESPN2"
        val ch = h.state.rawLive.first().channels.first()
        h.state.saveChannelEdits(h.state.channelEdits().copy(renamed = mapOf(ch.streamId to "US: ESPN 2")))
        ScheduleData.reset(); ScheduleData.fetch = answer
        focusRow(h)
        val f = ScheduleData.leagueGames(SportLeague.NFL)!!.value.first { it.id == "800000004" }
        // The lookup waits at the league read until let go (nothing cached, so it has to ask).
        val gate = java.util.concurrent.CountDownLatch(1); val asked = java.util.concurrent.CountDownLatch(1)
        fun hold() { ScheduleData.reset(); ScheduleData.fetch = { u: String, n: Int -> asked.countDown(); gate.await(20, java.util.concurrent.TimeUnit.SECONDS); answer(u, n) } }
        var reminders = 0
        fun ask(title: String) = h.state.askPregame(title, f.startMs, f, f.network, null, { false }, { reminders++; "set" })
        hold(); ask("First")
        assertTrue("it is looking", asked.await(10, java.util.concurrent.TimeUnit.SECONDS))
        ask("Again"); assertNull(h.state.pregameAsk) // the same game pressed twice: one lookup
        h.press(KeyEvent.KEYCODE_DPAD_UP)
        gate.countDown(); h.settle(3_000)
        assertNull("no choice about a game they left", h.state.pregameAsk); assertEquals(0, reminders)
        // OK on the game they moved to asks about that one.
        ask("Second"); h.settle(4_000) { h.state.pregameAsk != null }
        assertEquals("Second", h.state.pregameAsk!!.title)
        h.state.closePregame()
        // Moving on with no channel to offer still sets the reminder.
        h.state.askPregame("Third", f.startMs, f.copy(network = "No Such Net"), "No Such Net", null, { false }, { reminders++; "set" })
        h.state.remoteMoved(); h.settle(4_000) { reminders > 0 }
        assertNull(h.state.pregameAsk); assertEquals(1, reminders)
        // And so does OK on another game before the first is done: the first keeps its reminder, the second gets its choice.
        h.state.askPregame("Fourth", f.startMs, f.copy(network = "No Such Net"), "No Such Net", null, { false }, { reminders++; "set" })
        h.state.remoteMoved(); ask("Fifth")
        h.settle(6_000) { h.state.pregameAsk != null && reminders > 1 }
        assertEquals("Fifth", h.state.pregameAsk!!.title); assertEquals(2, reminders)
    }

    @Test fun aGameDaysAwayOrOnNoChannelIsJustTheReminder() {
        val h = open(60 * 24)
        focusRow(h); ok(h)
        assertNull(h.state.pregameAsk)
        assertTrue(ReminderStore.load(h.activity).hasGame("game:football/nfl:800000004"))
    }

    @Test fun noChannelFoundIsJustTheReminder() {
        val h = open(45)
        focusRow(h); ok(h)
        assertNull(h.state.pregameAsk)
        assertTrue(ReminderStore.load(h.activity).hasGame("game:football/nfl:800000004"))
    }
}
