package me.proctor.shieldplayer

import me.proctor.shieldplayer.SubtitleList.In
import org.junit.Assert.assertEquals
import org.junit.Test

/** Living room 1.17 #8: 36 unnamed tracks no longer stand between the viewer and "Find online subtitles". */
class SubtitleListTest {
    @Test fun unnamedTracksCollapse() {
        val rows = SubtitleList.rows(List(36) { In(null, null, false) })
        assertEquals(1, rows.size)
        assertEquals("Unnamed track (36 in this file)", rows[0].label)
        assertEquals(0, rows[0].index)
    }

    @Test fun namedByLanguageAndDuplicatesCollapse() {
        val rows = SubtitleList.rows(listOf(In("en", null, false), In("eng", "Track 2", false), In("fr", null, false), In("en", null, true), In("xx", null, false)))
        assertEquals(listOf("English", "Français", "English (forced)", "Track 5 (xx)"), rows.map { it.label })
        assertEquals(listOf(0, 1), rows[0].members)
    }

    @Test fun closedCaptionsKeepTheirName() {
        assertEquals("Closed captions (CC1)", SubtitleList.rows(listOf(In(null, null, false, "Closed captions (CC1)")))[0].label)
    }
}
