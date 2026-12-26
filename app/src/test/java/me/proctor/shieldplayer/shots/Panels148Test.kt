package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import me.proctor.shieldplayer.Credentials
import me.proctor.shieldplayer.ErrorKind
import me.proctor.shieldplayer.FeedGroup
import me.proctor.shieldplayer.Friendly
import me.proctor.shieldplayer.game.Clip
import me.proctor.shieldplayer.game.CompanionMode
import me.proctor.shieldplayer.game.CompanionPrefs
import me.proctor.shieldplayer.sync.Multiview
import me.proctor.shieldplayer.ui.ClipPlayer
import me.proctor.shieldplayer.ui.FeedPicker
import me.proctor.shieldplayer.ui.MultiviewHooks
import me.proctor.shieldplayer.ui.PlaybackErrorCard
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private val OK = KeyEvent.KEYCODE_DPAD_CENTER

/** 1.48, with the remote: panels that said one thing and did another. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class SmallPanelsTest {
    @Test fun feedsClipsAndTheErrorCard() {
        val h = ShotHarness(); val s = h.state
        val g = FeedGroup("k", s.surfLineup().take(2))
        fun feeds(test: (() -> Unit)?) { UiProbe.boxes.remove("feeds_test_note"); h.activity.setContent { FeedPicker(s, g, "Channel", null, {}, test, {}) }; h.step(800) }
        feeds(null); assertFalse("no line about a button that isn't there", UiProbe.boxes.containsKey("feeds_test_note"))
        feeds {}; assertTrue("with the button, its line", UiProbe.boxes.containsKey("feeds_test_note"))

        // Clips with no address, so nothing goes out on the network: pausing one doesn't pause the next.
        val clips = (1..3).map { Clip("$it", "Clip $it", 30, null, null, null) }
        var at by mutableIntStateOf(0)
        h.activity.setContent { ClipPlayer(clips, at, { at = it }, {}) }; h.step(800)
        assertEquals("0 paused=false", UiProbe.values["clip"])
        h.key(OK); assertEquals("0 paused=true", UiProbe.values["clip"])
        h.key(KeyEvent.KEYCODE_DPAD_DOWN); assertEquals("the next one plays", "1 paused=false", UiProbe.values["clip"])

        val f = Friendly(ErrorKind.PLAYBACK, "This TV can't play this video", "It's HEVC 4K, and this TV has no decoder for it. Try another feed or channel, or a lower quality version.")
        fun card(elsewhere: Boolean) { UiProbe.boxes.remove("error_elsewhere"); h.activity.setContent { PlaybackErrorCard(f, null, canZap = true, elsewhere = elsewhere) }; h.step(500) }
        card(false); assertFalse(UiProbe.boxes.containsKey("error_elsewhere"))
        card(true); assertTrue("says what OK does, on screen", UiProbe.boxes["error_elsewhere"].let { it != null && it.right <= 1920f && it.width > 200f })
        h.shotAll("cant_decode_card")
    }
}

/** Hold OK > Close Game Companion is remembered for the game, as opening it is. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class CompanionClosedTest {
    @Test fun closingIsRemembered() {
        val h = ShotHarness(); val s = h.state
        val games = { h.activity.getSharedPreferences("game_companion", android.content.Context.MODE_PRIVATE).getString("games", null).orEmpty() }
        val a = s.surfLineup().first { it.streamId == "pub-25" }
        UiProbe.boxes.remove("gc_column")
        s.play("NFL", "x", listOf(a), 0); h.step(5_000)
        h.holdOk(); h.key(OK); h.step(3_000)
        assertTrue("open, and remembered: ${games()}", UiProbe.boxes.containsKey("gc_column") || UiProbe.boxes.containsKey("gcf_left")); val opened = games(); assertTrue(opened, opened.isNotEmpty())
        h.holdOk(); h.key(OK); h.step(1_500)
        assertTrue("closed is remembered too: $opened then ${games()}", games().isNotEmpty() && games() != opened)
    }
}

/** Two games: Turn off Game Companion turns it off, not just the panel. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class MultiviewTurnOffTest {
    @After fun clear() { MultiviewHooks.acquireForTests = null }

    @Test fun offMeansOff() {
        val h = ShotHarness(); val s = h.state; val prefs = CompanionPrefs(h.activity)
        prefs.mode = CompanionMode.CHIP
        MultiviewHooks.acquireForTests = { Multiview.Result.Ok(Credentials("demo-public", "demo", "demo"), "TEST-B", "L2", "k2", "Demo 2", 45_000, 15_000, 0) }
        val lineup = s.surfLineup(); val a = lineup.first { it.streamId == "pub-25" }
        s.play("NFL", "x", listOf(a) + lineup.filter { it.streamId != a.streamId }.take(5), 0); h.step(8_000)
        h.holdOk(); h.key(KeyEvent.KEYCODE_DPAD_DOWN); h.key(KeyEvent.KEYCODE_DPAD_DOWN); h.key(OK); h.step(4_000)
        h.key(OK); h.step(6_000) { MultiviewHooks.state == "two" }; h.step(2_000)
        assertEquals("two", MultiviewHooks.state)
        h.holdOk(); h.key(OK); h.step(2_000) // Game Companion
        fun at() = UiProbe.values["gc"].orEmpty() // zone|tab|row|key
        repeat(8) { if ("|OPTIONS|" !in at()) h.key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        repeat(14) { if ("|op-off|" !in at()) h.key(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertTrue("on the row: ${at()}", "CONTENT|OPTIONS|" in at() && "|op-off|" in at())
        h.key(OK); h.step(500)
        assertEquals("off for good", CompanionMode.OFF, CompanionPrefs(h.activity).mode)
        assertEquals("Game Companion: Off", s.toast)
        assertEquals("both games play on", "two", MultiviewHooks.state)
    }
}
