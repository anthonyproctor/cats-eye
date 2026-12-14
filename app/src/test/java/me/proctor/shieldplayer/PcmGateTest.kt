package me.proctor.shieldplayer

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.36 multiview audio (second opinion 11): while two games play, both players' sinks take PCM only, so the unheard
 * tile's volume 0 works (a bitstream ignores it); back on one game passthrough returns, and the player is told the
 * capabilities changed each time. The receiver itself is only provable in the living room.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PcmGateTest {
    private var capsChanged = 0
    private val inner: AudioSink = java.lang.reflect.Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, m, _ ->
        when (m.name) {
            "supportsFormat" -> true // the receiver takes AC3 and E-AC3
            "getFormatSupport" -> AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
            else -> when (m.returnType) { java.lang.Boolean.TYPE -> false; java.lang.Integer.TYPE -> 0; java.lang.Long.TYPE -> 0L; java.lang.Float.TYPE -> 0f; else -> null }
        }
    } as AudioSink

    private val ac3 = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3).build()
    private val eac3 = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_E_AC3).build()
    private val pcm = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).build()

    @Test fun pcmOnlyWhileTwoGamesThenPassthroughReturns() {
        val g = PcmGate(inner)
        g.setListener(object : AudioSink.Listener {
            override fun onPositionDiscontinuity() {}
            override fun onUnderrun(bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {}
            override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) {}
            override fun onAudioCapabilitiesChanged() { capsChanged++ }
        })
        assertTrue("one game: passthrough as before", g.supportsFormat(ac3))
        assertTrue(g.set(true))
        assertFalse("two games: no bitstream", g.supportsFormat(ac3))
        assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, g.getFormatSupport(eac3))
        assertTrue("PCM always", g.supportsFormat(pcm))
        assertFalse("no change, no notice", g.set(true))
        assertTrue(g.set(false))
        assertTrue("back on one game: passthrough returns", g.supportsFormat(ac3))
        assertEquals("the player is told each time, so it re-selects audio", 2, capsChanged)
    }
}
