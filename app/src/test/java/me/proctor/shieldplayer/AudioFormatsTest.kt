package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Living room 1.17 #6: no silent playback; an audio format this TV can't play is named. */
class AudioFormatsTest {
    @Test fun namesTheFormats() {
        assertEquals("EAC3", AudioFormats.name("audio/eac3"))
        assertEquals("AC3", AudioFormats.name("audio/ac3"))
        assertEquals("DTS", AudioFormats.name("audio/vnd.dts"))
        assertEquals("TrueHD", AudioFormats.name("audio/true-hd"))
        assertEquals("unknown", AudioFormats.name(null))
    }

    @Test fun messageOnlyWhenNothingPlays() {
        assertEquals("Audio format not supported (EAC3)", AudioFormats.unsupported(listOf("audio/eac3" to false)))
        assertEquals("Audio format not supported (DTS, AC3)", AudioFormats.unsupported(listOf("audio/vnd.dts" to false, "audio/ac3" to false, "audio/ac3" to false)))
        assertNull("an AAC track plays: no message", AudioFormats.unsupported(listOf("audio/eac3" to false, "audio/mp4a-latm" to true)))
        assertNull("passthrough or a decoder: no message", AudioFormats.unsupported(listOf("audio/eac3" to true)))
        assertNull("no audio at all: nothing to say", AudioFormats.unsupported(emptyList()))
    }
}
