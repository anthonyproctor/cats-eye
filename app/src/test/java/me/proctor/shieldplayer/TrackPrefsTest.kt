package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Test

class TrackPrefsTest {
    @Test fun defaultsAreEnglishAudioSubtitlesOff() {
        assertEquals(TrackDefaults("en", true, null), TrackPrefs.defaults(null, null))
        assertEquals(TrackDefaults("en", true, null), TrackPrefs.defaults("", TrackPrefs.OFF))
    }

    @Test fun lastChoiceIsRemembered() {
        assertEquals(TrackDefaults("es", false, "en"), TrackPrefs.defaults("es", "en"))
        assertEquals(TrackDefaults("fr", true, null), TrackPrefs.defaults("fr", TrackPrefs.OFF))
    }

    @Test fun labels() {
        assertEquals("English", TrackPrefs.label("en", null, 2, 0))
        assertEquals("Español", TrackPrefs.label("es", null, 2, 1))
        assertEquals("Commentary (5.1)", TrackPrefs.label("en", "Commentary", 6, 0))
        assertEquals("Track 3", TrackPrefs.label("und", null, 2, 2))
        assertEquals("Track 1", TrackPrefs.label(null, " ", 0, 0))
    }

    @Test fun languageNormalisation() {
        assertEquals("en", TrackPrefs.normalize("eng"))
        assertEquals("en", TrackPrefs.normalize("en-US"))
        assertEquals("es", TrackPrefs.normalize("spa"))
        assertEquals("fr", TrackPrefs.normalize("fre"))
        assertEquals("de", TrackPrefs.normalize("ger"))
        assertEquals(null, TrackPrefs.normalize("und"))
        assertEquals(null, TrackPrefs.normalize(null))
    }
}
