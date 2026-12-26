package me.proctor.shieldplayer.shots

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.Reminder
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.game.CompanionMode
import me.proctor.shieldplayer.game.CompanionPrefs
import me.proctor.shieldplayer.game.CompanionStyle
import me.proctor.shieldplayer.ui.CompanionState
import me.proctor.shieldplayer.ui.GameCompanionLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1.48: a panel closed by hand stays closed while the guide changes, and a new tune opens it as the settings say. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class CompanionRetuneTest {
    private fun run(sports: (ShotHarness) -> Channel, matched: (CompanionState) -> Boolean) {
        val h = ShotHarness(); val s = h.state
        CompanionPrefs(h.activity).apply { mode = CompanionMode.ANY_SPORTS; setStyle(CompanionStyle.COMPACT) }
        val game = sports(h); val news = Channel("n1", "World Weather 24", "1", null)
        var on by mutableStateOf(game); var title by mutableStateOf<String?>("NFL Football: Broncos at Chiefs")
        val c = CompanionState()
        h.activity.setContent { Box(Modifier.fillMaxSize()) { GameCompanionLayer(s, c, on, title, null) {} } }
        h.settle(10_000) { c.open }
        assertTrue("opens by itself", c.open && matched(c))
        c.open = false; h.settle(500); title = "NFL Football: Broncos at Chiefs, second half"; h.settle(3_000)
        assertFalse("closed by hand: the guide changing doesn't open it", c.open); assertTrue(matched(c))
        title = null; on = news; h.settle(2_000); assertFalse(c.open)
        title = "NFL Football: Broncos at Chiefs"; on = game; h.settle(10_000) { c.open }
        assertTrue("back from the news: a new tune", c.open)
    }

    @Test fun aGame() = run({ h -> h.state.surfLineup().first { it.streamId == "pub-25" } }) { it.game != null }
}

/** RedZone, the same. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class RedZoneRetuneTest {
    @Test fun redZone() {
        val h = ShotHarness(); val s = h.state
        CompanionPrefs(h.activity).apply { mode = CompanionMode.ANY_SPORTS; setStyle(CompanionStyle.COMPACT) }
        val rz = Channel("rz", "NFL RedZone", "1", null); val news = Channel("n1", "World Weather 24", "1", null)
        var on by mutableStateOf(rz); var title by mutableStateOf<String?>(null)
        val c = CompanionState()
        h.activity.setContent { Box(Modifier.fillMaxSize()) { GameCompanionLayer(s, c, on, title, null) {} } }
        h.settle(10_000) { c.open }; assertTrue(c.open && c.redZone)
        c.open = false; h.settle(500); title = "NFL RedZone, live"; h.settle(3_000); assertFalse("stays closed", c.open)
        title = null; on = news; h.settle(2_000); on = rz; h.settle(10_000) { c.open }; assertTrue("a new tune", c.open)
    }
}

/** Tune in on a Formula 1 session's reminder tunes the channel of its network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class F1TuneTest {
    @Test fun tuneInTunes() {
        val h = ShotHarness(); val s = h.state
        val ch = s.surfLineup().last()
        s.saveChannelEdits(s.channelEdits().withName(ch.streamId, "US: ESPN 2")); h.settle(500)
        val now = System.currentTimeMillis() / 1000
        s.tuneGame(Reminder("game:f1:Bahrain GP:Race", "ESPN 2", "Bahrain GP Race", now, now + 7_200, game = "f1"))
        h.settle(15_000) { s.screen is Screen.Player }
        val p = s.screen as Screen.Player
        assertEquals(ch.streamId, p.channels[p.index].streamId)
        // A network this lineup doesn't have: Live, and it says so.
        s.tuneGame(Reminder("game:f1:Miami GP:Race", "Nowhere Network", "Miami GP Race", now, now + 7_200, game = "f1"))
        h.settle(15_000) { s.screen !is Screen.Player }
        assertFalse(s.screen is Screen.Player); assertTrue("${s.toast}", s.toast?.startsWith("Miami GP Race isn't on") == true)
    }
}
