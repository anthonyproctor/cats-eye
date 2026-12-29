package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.media3.common.C
import androidx.media3.common.Player
import me.proctor.shieldplayer.Credentials
import me.proctor.shieldplayer.RangeServer
import me.proctor.shieldplayer.ResumePoint
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.VodItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 1.49.1: the movie player itself, on a local server that refuses a part of the file (HTTP 416), as the living room TV's
 * provider did on 12/27/2026. The movie is the made-up demo clip: 3 minutes, English and Spanish sound and subtitles.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class MovieRetryTest {
    private val file = listOf(File("src/main/res/raw/demo_vod.mkv"), File("app/src/main/res/raw/demo_vod.mkv")).first { it.exists() }.readBytes()
    private val server = RangeServer(file)
    /** The picture and sound, not the index at the very end of the file (every start reads that first). */
    private fun media(at: Long) = at in 1 until 1_352_000L
    private val at = 90_000L
    private lateinit var h: ShotHarness
    private var id = ""
    private var sawReconnecting = false
    /** Out of the player first: a spinner still turning when a test fails leaves the next test's screen frozen (one frame clock a JVM). */
    @After fun stop() {
        if (::h.isInitialized) { h.state.screen = Screen.Browse(me.proctor.shieldplayer.Tab.HOME); h.step(1_500); h.controller.pause().stop().destroy(); h.settle(300) }
        server.stop()
    }

    private fun texts(): List<String> {
        fun find(v: android.view.View): RootForTest? = v as? RootForTest ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val out = ArrayList<String>()
        fun add(n: SemanticsNode) { n.config.getOrNull(SemanticsProperties.Text)?.forEach { out += it.text }; n.children.forEach(::add) }
        find(h.activity.window.decorView)?.semanticsOwner?.unmergedRootSemanticsNode?.let(::add)
        return out
    }
    private fun card() = texts().any { it.startsWith("This isn") || it.startsWith("This title isn") || it.startsWith("This account may") }
    private fun until(ms: Long, done: () -> Boolean): Boolean { h.step(ms) { if (texts().any { it.startsWith("Reconnecting") }) sawReconnecting = true; done() }; return done().also { if (!it) println("waited in vain: ${h.state.screen.javaClass.simpleName}, state ${player()?.playbackState} at ${player()?.currentPosition} of ${player()?.duration}, asked ${server.starts}, refused ${server.refused}, ${texts()} ${player()?.playerError?.stackTraceToString()?.take(3_000)}") } }
    private fun player(): Player? {
        fun all(v: android.view.View): List<androidx.media3.ui.PlayerView> = if (v is androidx.media3.ui.PlayerView) listOf(v) else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty()
        return windows().flatMap(::all).firstOrNull()?.player
    }
    /** Where the player is as it next starts: the stand-in sound here plays as fast as it's read, so later says nothing. */
    private fun nextStart(): () -> Long? {
        var from: Long? = null; val p = player()!!
        p.addListener(object : Player.Listener { override fun onPlaybackStateChanged(st: Int) { if (st == Player.STATE_BUFFERING && from == null) from = p.currentPosition } })
        return { from }
    }
    private fun ready() = player()?.playbackState == Player.STATE_READY
    private fun playing(type: Int) = player()!!.currentTracks.groups.filter { it.type == type && it.isSelected }.map { it.getTrackFormat(0).language }

    private fun open(from: Long = at) {
        pretendDecoders()
        h = ShotHarness()
        // Signed in to the made-up catalog; only the login changes, so the movie comes from the local server.
        h.state.javaClass.getDeclaredMethod("setCreds", Credentials::class.java).apply { isAccessible = true }.invoke(h.state, Credentials(server.base, "made-up", "made-up"))
        val m = h.state.library.movies.first().copy(ext = "mkv"); id = m.id
        h.state.setMovieWatched(m, false) // a test before this one may have finished it
        h.state.saveResume(ResumePoint('m', id, null, from, 180_000, System.currentTimeMillis()))
        h.state.playVod(VodItem.Film(m), from)
    }

    private fun spanish(p: Player) { p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setPreferredAudioLanguage("es").setPreferredTextLanguage("es").setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build() }

    /**
     * Mid movie: it was playing, the viewer goes back half a minute, and that part is refused five times. (Not from the first minute:
     * the stand-in decoders here start only once the rest of the file has loaded, refused or not.)
     */
    @Test fun refusedForAMomentPlaysOnByItself() {
        open(); assertTrue(until(20_000) { player() != null }); val p = player()!!; p.pause() // the stand-in sound would run to the end
        assertTrue("it plays first", until(20_000) { ready() } && !sawReconnecting)
        val item = p.currentMediaItem; var stopped: Long? = null; var from: Long? = null; var again = false
        p.addListener(object : Player.Listener {
            override fun onPlayerError(e: androidx.media3.common.PlaybackException) { if (stopped == null) stopped = p.currentPosition }
            override fun onPlaybackStateChanged(st: Int) { if (stopped == null) return; if (st == Player.STATE_BUFFERING && from == null) from = p.currentPosition; if (st == Player.STATE_READY) again = true }
        })
        server.refuse = { media(it) && server.refused < 5 }
        p.seekTo(60_000); p.play()
        assertTrue("plays again by itself", until(40_000) { again || card() } && !card())
        assertTrue("it said Reconnecting", sawReconnecting)
        assertEquals(60_000L, stopped); assertEquals("from the same spot", stopped, from)
        assertTrue("still playing", p.playWhenReady)
        assertTrue("the same item, its subtitles and their timing with it", item == p.currentMediaItem)
        assertEquals(5, server.refused); assertEquals("one connection at a time", 1, server.maxOpen)
    }

    @Test fun pausedStaysPausedWithTheSameTracks() {
        server.refuse = { media(it) && server.refused < 5 }
        open(); assertTrue(until(20_000) { player() != null }); spanish(player()!!)
        assertTrue(until(20_000) { sawReconnecting || card() } && !card())
        h.key(KeyEvent.KEYCODE_MEDIA_PAUSE)
        assertTrue(until(30_000) { ready() || card() } && !card())
        h.step(1_500)
        assertFalse("paused", player()!!.playWhenReady); assertEquals("where it was", at, player()!!.currentPosition)
        assertEquals(listOf("es"), playing(C.TRACK_TYPE_AUDIO)); assertEquals(listOf("es"), playing(C.TRACK_TYPE_TEXT))
    }

    @Test fun refusedEveryTimeShowsTheCardAndOkTriesFromThere() {
        server.refuse = { media(it) }
        open(); assertTrue("the card in the end", until(60_000) { card() }); assertTrue("after trying", sawReconnecting)
        // (Each start also asks once for the beginning, right after the index, before it moves to the place.)
        val spot = server.starts.last { media(it) }; val asked = server.refused
        assertEquals("three starts, three asks each: ${server.starts}", 9, server.starts.count { it == spot })
        h.step(8_000); assertTrue(card()); assertEquals("and it stops there", asked, server.refused)
        assertEquals("the saved place is untouched", at, h.state.resumeFor('m', id)?.positionMs)
        server.refuse = { false }; val before = player()!!.currentPosition; val from = nextStart(); h.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue("OK plays it", until(20_000) { ready() }); assertFalse(card())
        assertEquals("the place, under the card", at, before)
        assertEquals("from the same byte", spot, server.starts.last { media(it) }); assertEquals("and the same moment", at, from())
    }

    @Test fun backWhileReconnectingLeavesAtOnce() {
        server.refuse = { media(it) }
        open(); assertTrue(until(20_000) { sawReconnecting || card() } && !card())
        h.press(KeyEvent.KEYCODE_BACK)
        assertFalse("gone", h.state.screen is Screen.VodPlayer)
        val asked = server.starts.size; h.step(9_000)
        assertEquals("nothing more is asked for", asked, server.starts.size)
        assertEquals(at, h.state.resumeFor('m', id)?.positionMs)
    }

    /** A copy that ends early, answered as if all were well: the picture froze, the clock ran on and the movie was marked watched. */
    @Test fun aShorterCopyNeverFinishesTheMovie() {
        // Cut between two clusters, so nothing in it looks broken.
        val cut = (1_000_000 until file.size).first { file[it] == 0x1F.toByte() && file[it + 1] == 0x43.toByte() && file[it + 2] == 0xB6.toByte() && file[it + 3] == 0x75.toByte() }
        server.copy = { if (media(it) && it > 600_000) cut else null }
        open(); assertTrue("the card, not the end", until(60_000) { card() || h.state.screen !is Screen.VodPlayer } && card()); assertTrue(sawReconnecting)
        assertEquals("the saved place", at, h.state.resumeFor('m', id)?.positionMs)
        assertFalse("not watched", h.state.movieWatched(h.state.library.movies.first { it.id == id }))
        assertEquals("the spot, three starts of three", 9, server.starts.count { it > 600_000 && media(it) })
    }

    /** The last seconds: a refusal there is the end of the movie, not an error. */
    @Test fun refusedAtTheEndIsTheEnd() {
        server.refuse = { media(it) }
        open(from = 179_000L)
        assertTrue("it ends: ${texts()}", until(30_000) { h.state.screen !is Screen.VodPlayer || card() } && !card())
        assertEquals("one start: ${server.starts}", 1, server.starts.count { it == 0L }); assertNull("finished, so off Continue Watching", h.state.resumeFor('m', id))
    }

    /**
     * 1.49.2: OK on the card takes the server's word for how long the file is now: the provider may have replaced it. (All the picture and sound,
     * then nothing: the stand-in decoders here start only once the rest of the file has loaded.)
     */
    @Test fun okTakesAFileThatIsShorterNow() {
        val short = 1_352_144; assertTrue("more than a hair shorter", file.size - short > file.size / 1_000); val late = 170_000L
        server.copy = { if (media(it)) short else null }
        open(late); assertTrue("the card", until(60_000) { card() }); val asked = server.starts.size; val from = nextStart(); h.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue("OK plays it", until(30_000) { ready() || h.state.screen !is Screen.VodPlayer || card() } && !card()); assertEquals("from the same moment", late, from())
        assertTrue("to the end", until(30_000) { h.state.screen !is Screen.VodPlayer || card() } && !card())
        assertEquals("one ask for that part", 1, server.starts.drop(asked).count { media(it) && it > 600_000 })
    }

    /** 1.49.2: OK, and the copy stops well before the end the file promises: the card again, never a frozen picture and "watched". */
    @Test fun okOnACopyThatStopsEarlyNeverFinishesTheMovie() {
        val cut = (1_000_000 until file.size).first { file[it] == 0x1F.toByte() && file[it + 1] == 0x43.toByte() && file[it + 2] == 0xB6.toByte() && file[it + 3] == 0x75.toByte() }
        server.copy = { if (media(it) && it > 600_000) cut else null }
        open(); assertTrue("the card", until(60_000) { card() }); val asked = server.starts.size; h.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue("OK asks again", until(20_000) { cut.toLong() in server.starts.drop(asked) })
        assertTrue("the card again", until(60_000) { card() || h.state.screen !is Screen.VodPlayer } && card())
        assertFalse("not watched", h.state.movieWatched(h.state.library.movies.first { it.id == id }))
        assertEquals("the saved place", at, h.state.resumeFor('m', id)?.positionMs)
    }

    /** 1.49.2: a copy a hair shorter isn't refused, and the movie still finishes. */
    @Test fun aCopyAHairShorterPlaysToTheEnd() {
        server.copy = { if (media(it)) file.size - 1_000 else null }
        open(170_000); assertTrue("plays to the end", until(60_000) { h.state.screen !is Screen.VodPlayer || card() } && !card())
        assertFalse("never a Reconnecting", sawReconnecting); assertNull("finished, so off Continue Watching", h.state.resumeFor('m', id))
    }

    private fun episode(n: Int) = me.proctor.shieldplayer.Episode("made-up-$n", 1, n, "Part $n", "mkv", 180, null, null)

    /** 1.49.2: the connection dies, and the viewer moves to another episode while it says Reconnecting. */
    @Test fun anotherEpisodeDuringAReconnectStartsAtItsOwnPlace() {
        open(); assertTrue(until(20_000) { player() != null }); h.state.screen = Screen.Browse(me.proctor.shieldplayer.Tab.HOME); h.step(1_000)
        h.state.playVod(VodItem.Ep(h.state.library.shows.first(), listOf(episode(1), episode(2), episode(3)), 0), at)
        assertTrue(until(20_000) { player() != null }); val p = player()!!; p.pause()
        assertTrue("it plays first", until(20_000) { ready() })
        var failed = false; val strays = ArrayList<String>()
        fun second() = p.currentMediaItem?.localConfiguration?.uri?.lastPathSegment == "made-up-2.mkv"
        p.addListener(object : Player.Listener {
            override fun onPlayerError(e: androidx.media3.common.PlaybackException) { failed = true }
            override fun onPositionDiscontinuity(a: Player.PositionInfo, b: Player.PositionInfo, reason: Int) { if (second() && b.positionMs == 60_000L) strays += "$reason at ${b.positionMs}" }
        })
        server.cutAfter = { if (media(it)) 0 else null }; p.seekTo(60_000)
        assertTrue("the connection dies", until(40_000) { failed } && !card())
        server.cutAfter = { null }; h.key(KeyEvent.KEYCODE_MEDIA_NEXT); assertTrue("the next episode", second())
        h.step(4_000)
        assertEquals("never moved to the old one's place", emptyList<String>(), strays); assertFalse(card())
    }

    @Test fun pausedStaysPausedWhenTheConnectionDies() {
        open(); assertTrue(until(20_000) { player() != null }); val p = player()!!; p.pause()
        assertTrue("it plays first", until(20_000) { ready() })
        server.cutAfter = { if (media(it)) 0 else null }; p.seekTo(60_000)
        assertTrue(until(40_000) { sawReconnecting || card() } && !card()); server.cutAfter = { null }
        assertTrue("it comes back", until(40_000) { ready() || card() } && !card()); h.step(500)
        assertFalse("still paused", p.playWhenReady); assertEquals("where it was", 60_000L, p.currentPosition)
    }
}
