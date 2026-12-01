package me.proctor.shieldplayer.shots

import me.proctor.shieldplayer.LookId
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Living room 1.17 #1 (blocker): on the Shield the hero's Resume / Play / Details pills drew only the bottom pixels
 * of their words, and Settings' selected "✓ Medium" lost "Medium". At the Shield's density (320, xhdpi) and at font
 * scale 1.0 and 1.15, every pill label on Home (Cinematic and Library rail) and Settings > Audio and subtitles must
 * sit whole inside its pill, on one line. Shots go to previews/pills.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class PillLabelTest {
    @Test fun fontScale100() = check(1.0f)
    @Test fun fontScale115() = check(1.15f)

    private fun check(scale: Float) {
        RuntimeEnvironment.setFontScale(scale)
        val h = ShotHarness()
        assertEquals(320, h.activity.resources.displayMetrics.densityDpi)
        assertEquals(scale, h.activity.resources.configuration.fontScale, 0.001f)
        val tag = "x" + (scale * 100).toInt()
        // Settings first, while focus is fresh (the same order as SettingsShotsTest).
        h.state.chooseLook(LookId.CINEMATIC)
        me.proctor.shieldplayer.SettingsMenu.openOn = me.proctor.shieldplayer.SettingsMenu.Section.AUDIO
        UiProbe.values.keys.removeIf { it.startsWith("pill:") }
        h.state.screen = Screen.Settings
        h.shot("settings_audio_$tag", settleMs = 2_500, folder = "pills")
        val sp = UiProbe.values.filterKeys { it.startsWith("pill:") }
        assertTrue("the selected Size pill is measured ($sp)", sp.containsKey("pill:✓ Medium"))
        assertTrue("the selected Color pill is measured", sp.keys.any { it.startsWith("pill:✓ ") && it != "pill:✓ Medium" })
        sp.forEach { (k, v) -> assertEquals("settings at font scale $scale: $k", "ok", v) }
        for ((id, name) in listOf(LookId.CINEMATIC to "cinematic", LookId.RAIL to "rail")) {
            h.state.chooseLook(id); h.state.go(Tab.HOME)
            UiProbe.values.keys.removeIf { it.startsWith("pill:") }
            h.shot("${name}_home_$tag", folder = "pills")
            val pills = UiProbe.values.filterKeys { it.startsWith("pill:") }
            assertTrue("$name: the hero's pills were measured ($pills)", pills.keys.any { it.startsWith("pill:Resume") || it.startsWith("pill:Play") })
            // 1.20 minimal pass: Details / Episodes is a round icon that shows its label on focus (no label pill to measure).
            if (id == LookId.CINEMATIC) assertTrue("cinematic: the Details or Episodes icon button is there", UiProbe.boxes.keys.any { it == "iconlabel:Details" || it == "iconlabel:Episodes" })
            pills.forEach { (k, v) -> assertEquals("$name at font scale $scale: $k", "ok", v) }
            UiProbe.boxes["hero"]?.let { assertTrue("$name hero within 55% (${it.bottom})", it.bottom <= 1080f * me.proctor.shieldplayer.Looks.HERO_MAX_SHARE + 1) }
        }
    }
}
