package me.proctor.shieldplayer

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.21: the codec check names what can't play instead of a black screen. */
class VideoSupportTest {
    private val NONE = androidx.media3.common.C.FORMAT_UNSUPPORTED_SUBTYPE
    private fun t(mime: String, h: Int, support: Int) = VideoSupport.Track(mime, h, support)
    private fun pre(vararg tr: VideoSupport.Track) = VideoSupport.unsupported(tr.toList(), allowExceeds = true, live = true)

    @Test fun constantsMatchMedia3() {
        assertEquals(androidx.media3.common.C.FORMAT_HANDLED, VideoSupport.HANDLED)
        assertEquals(androidx.media3.common.C.FORMAT_EXCEEDS_CAPABILITIES, VideoSupport.EXCEEDS)
    }

    @Test fun onePlayableVariantIsEnough() {
        assertNull(pre(t("video/hevc", 2160, NONE), t("video/avc", 1080, VideoSupport.HANDLED)))
        assertNull(pre()) // audio only (radio): nothing to say
    }

    /** Review 1.21 B1: a track that only exceeds what the decoder declares is not "can't play" before playing. */
    @Test fun exceedsCapabilitiesIsNotAMessageBeforePlaying() {
        assertNull(pre(t("video/hevc", 2160, VideoSupport.EXCEEDS)))
        assertNull(pre(t("video/avc", 1080, VideoSupport.EXCEEDS), t("video/hevc", 2160, NONE)))
        // After a real decoder error, the strict check names it.
        assertTrue(VideoSupport.unsupported(listOf(t("video/hevc", 2160, VideoSupport.EXCEEDS)), allowExceeds = false, live = true)!!.body.contains("HEVC 4K"))
    }

    @Test fun noneCanPlay() {
        val f = pre(t("video/hevc", 2160, NONE))!!
        assertEquals("This TV can't play this video", f.title)
        assertTrue(f.body, f.body.contains("HEVC 4K"))
        assertTrue(f.body, f.body.contains("another feed or channel"))
        assertTrue(pre(t("video/hevc", 4320, NONE))!!.body.contains("HEVC 8K"))
        assertTrue(pre(t("video/hevc", 1440, NONE))!!.body.contains("HEVC 1440p"))
        val g = pre(t("video/av01", 1080, NONE), t("video/hevc", 2160, NONE), t("video/av01", 720, NONE))!!
        assertTrue(g.body, g.body.startsWith("It's AV1 720p or AV1 1080p,"))
        // A movie or episode has no feed or channel to try.
        val v = VideoSupport.unsupported(listOf(t("video/hevc", 2160, NONE)), allowExceeds = true, live = false)!!
        assertFalse(v.body, v.body.contains("channel"))
    }

    @Test fun decoderErrorsAreKnown() {
        assertTrue(VideoSupport.isDecoderError(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertTrue(VideoSupport.isDecoderError(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
        assertTrue(VideoSupport.isDecoderError(PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES))
        assertTrue(VideoSupport.isDecoderError(PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED))
        assertFalse(VideoSupport.isDecoderError(PlaybackException.ERROR_CODE_DECODING_FAILED)) // a hiccup: still recovered
        assertFalse(VideoSupport.isDecoderError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
    }
}
