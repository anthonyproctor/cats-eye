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
        // Living room review #17: focus moves back to the ticked row (else Done) in the same handler that clears the
        // ticks, before the buttons leave; HiddenChecklistTest checks it lands there.
        assertTrue(s.contains("onClick = { bulk(true) }") && s.contains("onClick = { bulk(false) }"))
        assertTrue(s.contains("runCatching { (back ?: first).requestFocus() }"))
    }

    /** Review L4: key(v) rebuilt both Picture buttons on a toggle, so focus jumped to Update guide. */
    @Test fun pictureTogglesKeepFocus() {
        assertFalse(src("PictureQualityUi.kt").contains("androidx.compose.runtime.key(v)"))
    }

    /** Review L6: the guide filter chip's label sat on a smaller box than its focusable node. */
    @Test fun guideFilterChipLabelMatchesItsNode() {
        assertFalse(src("GuideScreen.kt").contains("OK to change\").height(34.dp)"))
    }

    /** 1.17 (owner): the floating expanded card is gone (its M7 button-fit check went with it). */
    @Test fun noFloatingExpandedCard() {
        assertTrue(java.io.File("src/main/java/me/proctor/shieldplayer/ui/ExpandedCard.kt").let { !it.exists() } &&
            java.io.File("app/src/main/java/me/proctor/shieldplayer/ui/ExpandedCard.kt").let { !it.exists() })
        assertFalse(src("Browse.kt").contains("ExpandedCardLayer"))
    }
}
