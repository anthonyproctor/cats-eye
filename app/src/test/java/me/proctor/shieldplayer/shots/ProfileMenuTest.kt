package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Review 1.20 S1: in Cinematic the profile menu is the way to Settings. With five profiles at font scale 1.15 its
 * Settings button must come into view when focus reaches it (the menu scrolls), never sit below the screen's edge.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class ProfileMenuTest {
    @Test fun settingsStaysReachableWithFiveProfilesAtLargeFont() {
        RuntimeEnvironment.setFontScale(1.15f)
        val h = ShotHarness()
        h.dirOverride = java.io.File(java.io.File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile, "1.20")
        val s = h.state
        listOf("Second", "Third", "Fourth", "Fifth").forEach { s.addProfile(it) }
        h.settle(1_000)
        assertTrue("five profiles (${s.profiles.size})", s.profiles.size >= 5)
        s.profileSwitcher = true
        h.settle(1_000)
        // Down until the Settings button has focus (it is the last item).
        var i = 0
        while (UiProbe.focused["pillbtn:Settings"] != true && i < 12) { h.press(KeyEvent.KEYCODE_DPAD_DOWN); i++ }
        h.shot("profile_menu_5_profiles_x115", settleMs = 1_000)
        assertTrue("Settings got focus after $i presses", UiProbe.focused["pillbtn:Settings"] == true)
        val b = UiProbe.boxes["profilemenu_settings"]
        assertNotNull("Settings measured", b)
        assertTrue("Settings is on screen ($b)", b!!.top >= 0f && b.bottom <= 1080f + 1f)
    }
}
