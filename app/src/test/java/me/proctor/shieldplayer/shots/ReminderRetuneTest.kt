package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.Credentials
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.sync.Multiview
import me.proctor.shieldplayer.ui.MultiviewHooks
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** "<channel> at <when>": what the player last started. */
private fun started() = UiProbe.values["tuned"].orEmpty()
private fun startedB() = UiProbe.values["tunedB"].orEmpty()
private fun on(l: List<Channel>, i: Int) = { started().startsWith(l[i].streamId + " at ") }

private fun players(v: android.view.View): List<androidx.media3.ui.PlayerView> = if (v is androidx.media3.ui.PlayerView) listOf(v)
    else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { players(g.getChildAt(it)) } }.orEmpty()

/** 1.48: a reminder's channel is what plays, whatever place it has in its list; the channel already on isn't started over. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class ReminderRetuneTest {
    @Test fun theSamePlaceInAnotherListIsAnotherChannel() {
        pretendDecoders()
        val h = ShotHarness(); val s = h.state; val l = s.surfLineup()
        s.play("One", "x", listOf(l[0], l[1], l[2]), 0)
        h.step(10_000, on(l, 0)); assertTrue(started(), on(l, 0)())
        s.play("Two", "reminder", listOf(l[5], l[6], l[7]), 0); h.step(10_000, on(l, 5))
        assertTrue("the new channel is started: ${started()}", on(l, 5)()); val second = started()
        // The same channel again, at another place in another list: it plays on.
        s.play("Three", "reminder", listOf(l[8], l[9], l[5]), 2); h.step(2_000)
        // Only a player that plays can show this (LiveTuneAgainTest has the rule itself): the pretend decoder has to have worked.
        val shown = windows().flatMap(::players).single { it.tag == "live-view" }.player!!
        assertEquals("the demo clip plays here: ${shown.playerError?.stackTraceToString()?.take(3_000)}", null, shown.playerError); assertTrue("state ${shown.playbackState}", shown.playbackState == 2 || shown.playbackState == 3)
        assertEquals("not started over", second, started())
        // And the list is the new one: Down goes to what's under it there.
        h.key(KeyEvent.KEYCODE_DPAD_DOWN); h.step(4_000, on(l, 9)); assertTrue(started(), on(l, 9)())
        h.key(KeyEvent.KEYCODE_BACK); h.step(1_000)
        assertFalse(s.screen is Screen.Player)
        assertEquals("the last channel is the one that was on", l[9].streamId, s.lastLive?.streamId)
    }
}

/** 1.48: side by side: a reminder's channel ends it, a favorite as the second game has the favorites to step through, and the menu says each thing once. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class MultiviewListsTest {
    @After fun clear() { MultiviewHooks.acquireForTests = null }

    private fun focusedItem() = UiProbe.focused.filter { it.value && it.key.startsWith("option:") }.keys.firstOrNull()?.removePrefix("option:")

    @Test fun favoritesStepAndAReminderEndsIt() {
        val h = ShotHarness(); val s = h.state; val l = s.surfLineup()
        MultiviewHooks.acquireForTests = { Multiview.Result.Ok(Credentials("demo-public", "demo", "demo"), "TEST-B", "L2", "k2", "Demo 2", 45_000, 15_000, 0) }
        l.takeLast(3).forEach { if (!s.isFavorite(it.streamId)) s.toggleFavorite(it) }
        s.play("One", "x", listOf(l[0], l[1]), 0); h.step(10_000, on(l, 0)); h.step(1_500)
        h.holdOk(); h.key(KeyEvent.KEYCODE_DPAD_DOWN); h.key(KeyEvent.KEYCODE_DPAD_DOWN); h.key(KeyEvent.KEYCODE_DPAD_CENTER); h.step(4_000)
        for (i in 0 until 40) { if (focusedItem()?.startsWith("\u2605") == true) break; h.key(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertTrue("a favorite is picked: ${focusedItem()}", focusedItem()?.startsWith("\u2605") == true)
        h.key(KeyEvent.KEYCODE_DPAD_CENTER); h.step(6_000) { MultiviewHooks.state == "two" }; h.step(1_500)
        assertEquals("two", MultiviewHooks.state)

        UiProbe.focused.clear(); h.holdOk()
        val menu = UiProbe.focused.keys.filter { it.startsWith("option:") }
        assertTrue("$menu", menu.any { "Close the other game" in it }); assertFalse("the same thing under two names", menu.any { "Just this game" in it })
        h.shotAll("two_games_menu")
        h.key(KeyEvent.KEYCODE_BACK)
        h.key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) // hear the favorite
        val b = startedB(); assertTrue(b, b.isNotEmpty()); h.key(KeyEvent.KEYCODE_DPAD_UP); h.step(3_000) { startedB() != b }
        assertNotEquals("Up steps to the next favorite", b.substringBefore(" at "), startedB().substringBefore(" at "))
        assertTrue("which is a favorite", s.isFavorite(startedB().substringBefore(" at ")))
        // A reminder for another channel: one game, and it's that one.
        s.play("Two", "reminder", listOf(l[5], l[6]), 0)
        h.step(8_000) { MultiviewHooks.state == "one" && on(l, 5)() }
        assertTrue(started(), on(l, 5)())
        assertEquals("one", MultiviewHooks.state)
        h.key(KeyEvent.KEYCODE_BACK); h.step(800)
        assertEquals(l[5].streamId, s.lastLive?.streamId)
    }
}
