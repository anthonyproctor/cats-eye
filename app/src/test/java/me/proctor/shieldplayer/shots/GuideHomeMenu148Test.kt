package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.LayoutStyle
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.SettingsMenu
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1.48: Guide as Home's menu has the hour shift, whole on screen, and it opens the guide's settings. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class GuideHomeMenu148Test {
    @Test fun theMenuFitsAndOpensTheShift() {
        val h = ShotHarness(); val s = h.state
        s.chooseLayout(LayoutStyle.GUIDE); s.screen = Screen.Browse(Tab.HOME); h.step(3_000)
        for (i in 0 until 5) { if (UiProbe.boxes.containsKey("guide_home_shift")) break; h.key(KeyEvent.KEYCODE_MENU) }
        h.step(500); h.shotAll("guide_home_menu")
        val b = UiProbe.boxes["guide_home_shift"]; assertTrue("$b", b != null && b.top >= 0f && b.bottom <= 1080f && b.height > 60f)
        val shift = "pillbtn:\u25F7   Guide off by an hour?"
        for (i in 0 until 12) { if (UiProbe.focused[shift] == true) break; h.key(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertTrue(UiProbe.focused[shift] == true)
        // Exit, the last one, can still be reached and is whole when it is.
        for (i in 0 until 12) h.key(KeyEvent.KEYCODE_DPAD_DOWN)
        h.shotAll("guide_home_menu_end")
        for (i in 0 until 12) { if (UiProbe.focused[shift] == true) break; h.key(KeyEvent.KEYCODE_DPAD_UP) }
        h.key(KeyEvent.KEYCODE_DPAD_CENTER); h.step(1_000)
        assertEquals(Screen.Settings, s.screen); assertTrue("the guide's section", SettingsMenu.sectionOf(SettingsMenu.Block.GUIDE) == SettingsMenu.Section.LIVE)
        h.shotAll("guide_shift_settings")
    }
}
