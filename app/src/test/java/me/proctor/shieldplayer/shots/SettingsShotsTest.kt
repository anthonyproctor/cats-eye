package me.proctor.shieldplayer.shots

import me.proctor.shieldplayer.LookId
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.SettingsMenu
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1.17 two-pane Settings: each section in Cinematic, and one in each other Look, to previews/settings. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class SettingsShotsTest {
    @Test fun everySection() {
        val h = ShotHarness()
        h.state.chooseLook(LookId.CINEMATIC)
        h.state.screen = Screen.Settings
        h.settle(1_500)
        SettingsMenu.Section.entries.forEachIndexed { i, s ->
            if (i > 0) h.press(android.view.KeyEvent.KEYCODE_DPAD_DOWN) // down the menu: focusing an item shows its section
            h.shot("%02d_%s".format(i + 1, s.name.lowercase()), settleMs = 2_500, folder = "settings")
            val menu = UiProbe.boxes["settings-menu"]!!
            val share = menu.width / 1920f
            assertTrue("menu pane is ${share * 100}% of the width", share in 0.28f..0.32f)
            val pane = UiProbe.boxes["settings-pane"]!!
            assertTrue("the options pane stays on screen", pane.right <= 1920f + 1)
        }
        // Into the options (Advanced; About has nothing to press in Light mode) and Back to the menu: still in Settings.
        h.press(android.view.KeyEvent.KEYCODE_DPAD_UP)
        h.press(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        h.shot("advanced_in_options", settleMs = 1_500, folder = "settings")
        h.press(android.view.KeyEvent.KEYCODE_BACK) // options -> menu
        assertEquals(Screen.Settings, h.state.screen)
        h.shot("advanced_back_to_menu", settleMs = 1_000, folder = "settings")
        for ((id, name) in listOf(LookId.PILLS to "pills", LookId.RAIL to "rail")) {
            h.state.chooseLook(id)
            h.shot("look_${name}_advanced", settleMs = 2_500, folder = "settings")
        }
    }
}
