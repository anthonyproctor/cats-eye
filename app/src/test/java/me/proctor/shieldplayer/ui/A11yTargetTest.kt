package me.proctor.shieldplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 1.13 QA item 7: tools/a11y_check.py failed on Home and Search because the search icon pill and the profile chip
 * were smaller than Compose's 48 dp minimum, so the focusable node was a bigger box than the labelled one.
 */
class A11yTargetTest {
    private fun src(name: String) = File("src/main/java/me/proctor/shieldplayer/ui/$name").readText()

    @Test fun minimumMatchesCompose() {
        assertEquals(48, MIN_TARGET_DP) // Compose's minimumInteractiveComponentSize
    }

    @Test fun smallSurfacesCarryTheirLabelAtTheMinimumSize() {
        val pill = src("Components.kt").substringAfter("fun PillButton(").substringBefore("/** Logo if it loads")
        assertTrue("PillButton must label its focusable box", "modifier.a11yTarget(" in pill)
        val chip = src("ProfilesScreen.kt").substringAfter("fun ProfileChip(")
        assertTrue("ProfileChip must label its focusable box", "modifier.a11yTarget(" in chip.substringBefore("\n}\n"))
    }
}
