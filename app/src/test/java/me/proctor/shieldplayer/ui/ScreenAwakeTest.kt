package me.proctor.shieldplayer.ui

import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import me.proctor.shieldplayer.shots.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.shots.ShotHarness
import me.proctor.shieldplayer.ui.ScreenAwake.Play
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The screen saver stays away while something plays, and only then: the rule, and the window's own flag. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class ScreenAwakeTest {
    private val cap = ScreenAwake.NO_PICTURE_MS
    private fun hold(vararg p: Play, front: Boolean = true, noPicture: Long = 0) = ScreenAwake.hold(p.toList(), front, noPicture)

    @Test fun theRule() {
        val playing = Play(wanted = true, moving = true); val loading = Play(wanted = true, moving = false)
        assertTrue("live, a movie, a show, catch-up, a clip, the guide's small picture", hold(playing)); assertTrue("playing for hours", hold(playing, noPicture = 0))
        assertTrue("tuning, buffering, reconnecting, the next episode loading", hold(loading, noPicture = cap - 1))
        assertFalse("ten minutes with no picture", hold(loading, noPicture = cap))
        assertFalse("paused", hold(Play(wanted = false, moving = false)))
        assertFalse("the end", hold(loading.copy(ended = true))); assertFalse("an error, or the login went to another TV", hold(loading.copy(stopped = true)))
        assertTrue("two games, one paused or failed", hold(loading.copy(stopped = true), playing)); assertFalse("two games, both stopped", hold(loading.copy(stopped = true), Play(false, false)))
        assertFalse("not in front", hold(playing, front = false)); assertFalse("nothing playing", hold())
    }

    /** Whatever plays video has to say so: a new player that forgets would let the screen saver in again. */
    @Test fun everyPlayerHoldsTheScreen() {
        val dir = listOf(File("src/main/java/me/proctor/shieldplayer"), File("app/src/main/java/me/proctor/shieldplayer")).first { it.exists() }
        val files = dir.walkTopDown().filter { it.extension == "kt" }.toList()
        val players = files.filter { "ExoPlayer.Builder(" in it.readText() || "TrailerHost.playFull(" in it.readText() }.map { it.name }.toSet()
        assertEquals(setOf("PlayerScreen.kt", "VodPlayerScreen.kt", "GuideScreen.kt", "GameDetailUi.kt", "MultiviewUi.kt", "TrailerPlayer.kt"), players)
        for (f in players - "MultiviewUi.kt") assertTrue(f, "KeepScreenOn(" in files.first { it.name == f }.readText()) // (tile B is held by the live player)
        val others = files.filter { it.name != "ScreenAwake.kt" && Regex("keepScreenOn\\s*=|FLAG_KEEP_SCREEN_ON").containsMatchIn(it.readText()) }.map { it.name }
        assertEquals("one owner of the flag", emptyList<String>(), others)
    }

    /** A real Media3 player with its state in our hands. */
    private class Fake : SimpleBasePlayer(Looper.getMainLooper()) {
        var st = Player.STATE_READY; var play = true
        fun to(state: Int = st, playing: Boolean = play) { st = state; play = playing; invalidateState() }
        override fun getState(): State = State.Builder().setAvailableCommands(Player.Commands.Builder().addAllCommands().build()).setPlayWhenReady(play, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(st).setPlaylist(ImmutableList.of(MediaItemData.Builder("x").setMediaItem(MediaItem.EMPTY).build())).build()
        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> { play = playWhenReady; return Futures.immediateVoidFuture() }
    }

    /** The TV's clock moves [ms]; the half-second check runs on real time, so it gets a moment to look. */
    private fun run(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
        repeat(12) { Thread.sleep(100); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)) }
    }
    private fun on(a: ComponentActivity) = a.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0

    @Test fun theWindowFollowsThePlayer() {
        val ctl = Robolectric.buildActivity(ComponentActivity::class.java).setup(); val a = ctl.get(); val p = Fake()
        var shown by mutableStateOf(true); var channel by mutableStateOf("1"); var ended by mutableStateOf(false)
        assertFalse(on(a))
        a.setContent { if (shown) KeepScreenOn(channel) { listOf(ScreenAwake.of(p, ended = ended)) } }
        run(700); assertTrue("playing", on(a))
        p.pause(); run(700); assertFalse("paused", on(a)); p.play(); run(700); assertTrue("playing again", on(a))
        // A phone link (Bring your favorites) opened and closed meanwhile, in either order, changes nothing.
        val link = Any(); ScreenAwake.set(a.window, link, true); ScreenAwake.set(a.window, link, false); assertTrue("after the phone link", on(a))
        ScreenAwake.set(a.window, link, true); p.pause(); run(700); assertTrue("the link still needs it", on(a)); ScreenAwake.set(a.window, link, false); assertFalse("and nothing is left on", on(a))
        // Loading: held, but not all night; a new channel starts the wait again.
        p.play(); p.to(Player.STATE_BUFFERING); run(5 * 60_000L); assertTrue("still loading", on(a)); run(6 * 60_000L); assertFalse("ten minutes with no picture", on(a))
        channel = "2"; run(700); assertTrue("another channel", on(a)); p.to(Player.STATE_READY); run(12 * 60_000L); assertTrue("playing on", on(a))
        p.to(Player.STATE_ENDED); run(700); assertTrue("the next episode is on its way", on(a)); ended = true; run(700); assertFalse("the end", on(a))
        ended = false; p.to(Player.STATE_READY); run(700); assertTrue(on(a))
        ctl.pause(); run(700); assertTrue("a small window over another app", on(a)); ctl.stop(); assertFalse("the app left the front, at once", on(a)); run(700); assertFalse(on(a))
        ctl.start().resume(); run(700); assertTrue("back", on(a))
        shown = false; run(700); assertFalse("the player closed", on(a))
    }

    /** The real live player on the made-up catalog: held while it tunes; this computer has no video decoder, so it ends in the error card, which lets go. */
    @Test fun theLivePlayerItself() {
        val h = ShotHarness(); val c = h.state.visibleLiveGroups().first().channels
        assertFalse("browsing", on(h.activity))
        h.state.play("Live", "live:x", c, 0)
        // Looked at after every step: on a busy computer one step can outlast a wait on the clock.
        var held = false; var steps = 0
        while (!held && steps++ < 200) { h.settle(1); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)); held = on(h.activity); if (!held) Thread.sleep(20) }
        assertTrue("in the player", h.state.screen is Screen.Player); assertTrue("held while it tunes", held)
        h.settle(20_000) { !on(h.activity) }
        assertFalse("an error card lets the screen saver in", on(h.activity))
        h.press(android.view.KeyEvent.KEYCODE_BACK); h.settle(1_500); assertFalse("closed", on(h.activity))
    }
}
