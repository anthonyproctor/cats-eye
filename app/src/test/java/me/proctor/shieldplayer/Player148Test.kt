package me.proctor.shieldplayer

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** 1.48: the player's smaller promises. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Player148Test {
    private val ctx: Context get() = org.robolectric.RuntimeEnvironment.getApplication()
    private fun ui(f: String) = File(listOf(File("src/main/java/me/proctor/shieldplayer/ui"), File("app/src/main/java/me/proctor/shieldplayer/ui")).first { it.isDirectory }, f).readText()

    @Test fun aPictureThisTvCantDecodeCanGoToAnotherPlayer() {
        val hevc = VideoSupport.unsupported(listOf(VideoSupport.Track("video/hevc", 2160, C.FORMAT_UNSUPPORTED_TYPE)), allowExceeds = false, live = true)
        assertTrue(VideoSupport.isUnsupported(hevc))
        assertFalse(VideoSupport.isUnsupported(Errors.friendly(ErrorKind.PLAYBACK))); assertFalse(VideoSupport.isUnsupported(null))
        val url = "http://tv.example:8080/live/x.ts"
        assertFalse("no player on this TV: OK tries again, as before", ExternalPlayer.takers(ctx, url))
        shadowOf(ctx.packageManager).addResolveInfoForIntent(ExternalPlayer.viewIntent(url, null), ResolveInfo().apply {
            activityInfo = ActivityInfo().apply { packageName = "org.example.player"; name = "Main"; applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = "org.example.player" } } })
        assertTrue(ExternalPlayer.takers(ctx, url)); assertFalse("not the demo clip", ExternalPlayer.takers(ctx, "android.resource://x/1"))
    }

    /** Guide as Home's small picture: subtitles off unless they're on, as in the player. */
    @Test fun thePreviewUsesThisTvsTracks() {
        val p = me.proctor.shieldplayer.ui.previewPlayer(ctx, androidx.media3.datasource.DefaultDataSource.Factory(ctx))
        try {
            assertTrue(C.TRACK_TYPE_TEXT in p.trackSelectionParameters.disabledTrackTypes)
            assertEquals(TrackPrefs.defaults(Prefs.audioLanguage(ctx), Prefs.subtitleLanguage(ctx)).audioLanguage, p.trackSelectionParameters.preferredAudioLanguages.firstOrNull())
        } finally { p.release() }
    }

    /** Two players at once: each knows its own sound; the shared flag is whichever started last. */
    @Test fun surroundIsKnownPerPlayer() {
        val off = AudioLevel.plan(false, AudioLevel.Boost.OFF, 0)
        val a = androidx.media3.exoplayer.ExoPlayer.Builder(ctx).build(); val b = androidx.media3.exoplayer.ExoPlayer.Builder(ctx).build()
        val la = AudioLeveler(ctx, a, off); val lb = AudioLeveler(ctx, b, off)
        fun starts(p: androidx.media3.exoplayer.ExoPlayer, encoding: Int) { p.analyticsCollector.onAudioTrackInitialized(androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig(encoding, 48_000, 0, false, false, 4_096)); shadowOf(android.os.Looper.getMainLooper()).idle() }
        try {
            starts(a, C.ENCODING_AC3); starts(b, C.ENCODING_PCM_16BIT)
            assertTrue("the game going to the receiver", la.passthrough); assertFalse(lb.passthrough)
        } finally { a.release(); b.release() }
    }

    /**
     * WEAK: these two read the source, so they'd pass on code that's wired but wrong. A JVM test can't give a live stream a sound
     * it can't play beside two games, or a surround receiver to the channel volume's message.
     */
    @Test fun wiring() {
        val p = ui("PlayerScreen.kt")
        assertTrue("the sound card never covers two games", Regex("""audioCardBusy = [^\n]*\n[^\n]*mv != null, mvMenu, mvPicker != null\)""").containsMatchIn(p))
        assertTrue("this player's own surround, not the last one's", "if (leveler.passthrough) \"Not available" in p)
    }
}
