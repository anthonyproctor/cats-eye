package me.proctor.shieldplayer.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Focus rules from the 1.14/1.15 check that only showed on a TV (no Compose UI test runner here), checked in the
 * source so they can't quietly come back.
 */
class FocusRulesTest {
    private fun src(name: String) = listOf(File("src/main/java/me/proctor/shieldplayer/ui/$name"), File("app/src/main/java/me/proctor/shieldplayer/ui/$name"))
        .first { it.exists() }.readText()

    /** M5: a trapped list panel refused the Hide dialog's focus request, so OK opened the row instead of hiding it. */
    @Test fun hideDialogGetsFocusOverTrappedLists() {
        val browse = src("Browse.kt")
        assertFalse(browse.contains(".background(Color(0xFF101214)).trapFocus())"))
        assertTrue(browse.contains(".trapFocus(enabled = hideAsk == null)"))
        val guide = src("GuideScreen.kt")
        assertTrue(guide.contains(".trapFocus(enabled = hideAsk == null)"))
        assertTrue(src("Components.kt").contains("onExit = { if (enabled) cancelFocusChange() }"))
    }

    /** M6: Hide selected and Show selected left composition while focused; focus moves to Done first. */
    @Test fun hiddenSettingsKeepFocusAfterHideSelected() {
        val s = src("HidingUi.kt")
        assertTrue(s.contains("state.setSectionsHidden(picked.toList(), true); runCatching { first.requestFocus() }; picked = emptySet()"))
        assertTrue(s.contains("state.setSectionsHidden(picked.toList(), false); runCatching { first.requestFocus() }; picked = emptySet()"))
    }

    /** Review L4: key(v) rebuilt both Picture buttons on a toggle, so focus jumped to Update guide. */
    @Test fun pictureTogglesKeepFocus() {
        assertFalse(src("PictureQualityUi.kt").contains("androidx.compose.runtime.key(v)"))
    }

    /** Review L6: the guide filter chip's label sat on a smaller box than its focusable node. */
    @Test fun guideFilterChipLabelMatchesItsNode() {
        assertFalse(src("GuideScreen.kt").contains("OK to change\").height(34.dp)"))
    }

    /** final-1.16.1 M7: "Episodes" was clipped to "E" and the mute button sat outside the 400 dp card. */
    @Test fun expandedCardButtonsFit() {
        val s = src("ExpandedCard.kt")
        assertFalse(s.contains("\"✓ My List\" else \"+ My List\""))
        assertTrue(s.contains("Modifier.width(if (tv) WIDTH_SHOW else WIDTH)"))
        assertTrue(s.contains("(if (tile is Tile.Series) WIDTH_SHOW else WIDTH).toPx()"))
    }
}
