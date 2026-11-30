package me.proctor.shieldplayer.shots

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import me.proctor.shieldplayer.BufferPreset
import me.proctor.shieldplayer.Doctor
import me.proctor.shieldplayer.NetLink
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.SettingsMenu
import me.proctor.shieldplayer.ui.DoctorCard
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 1.18 Playback doctor screens against the spec's targets ("1.18: Playback doctor"). Shots go to previews/1.18. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class DoctorShotsTest {
    private fun dir() = File(File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile, "1.18").apply { mkdirs() }

    @Test fun theCardMeetsItsTargets() {
        UiProbe.on = true; UiProbe.boxes.clear()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        android.provider.Settings.Global.putFloat(activity.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        val a = Doctor.advise(NetLink(NetLink.Kind.WIFI, NetLink.Band.GHZ_2_4, -60, 72), 3_100_000, 7_800_000, BufferPreset.NORMAL, "2" to "ESPN HD")
        activity.setContent {
            Box(Modifier.fillMaxSize().background(Color(0xFF203040))) {
                DoctorCard(a, onFix = {}, onDismiss = {}, modifier = Modifier.align(Alignment.TopCenter).padding(top = 30.dp))
            }
        }
        val end = System.currentTimeMillis() + 1_500
        while (System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40)); Thread.sleep(20) }
        activity.window.decorView.captureRoboImage(File(dir(), "doctor_card.png").absolutePath)
        val px = 2f
        val card = UiProbe.boxes["doctor_card"]!!
        assertTrue("card at most 640 dp wide (${card.width / px})", card.width / px <= 641f)
        assertEquals("30 dp from the top", 30f, card.top / px, 1f)
        assertEquals("centred", 960f, (card.left + card.right) / 2f, 2f)
    }

    @Test fun theDoctorPageClearCacheAndTheGuideShortcut() {
        val h = ShotHarness()
        SettingsMenu.openOn = SettingsMenu.Section.PLAYBACK
        h.state.screen = Screen.Settings
        h.dirOverride = dir()
        h.shot("settings_playback_doctor", settleMs = 2_500)
        assertTrue("the verdicts are drawn", UiProbe.boxes["doctor_verdicts"]!!.height > 0)
        // "Guide off by an hour?" from the doctor page lands on the guide time setting.
        SettingsMenu.jumpTo = SettingsMenu.Block.GUIDE
        h.settle(1_500)
        h.shot("settings_guide_shift", settleMs = 1_500)
        assertTrue("the guide time words are on screen", UiProbe.boxes.containsKey("guide_shift_words"))
        // Clear cache in Advanced.
        h.state.screen = Screen.Browse(me.proctor.shieldplayer.Tab.HOME); h.settle(500)
        SettingsMenu.openOn = SettingsMenu.Section.ADVANCED
        h.state.screen = Screen.Settings
        h.settle(1_000)
        // Storage sits second in Advanced (found on the garage Shield: at the end it was ten presses away).
        h.press(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        h.shot("settings_clear_cache", settleMs = 2_500)
        assertTrue(UiProbe.boxes.containsKey("cache_usage"))
    }

    @Test fun theGuidesMenuOpensTheGuideTimeSettingAndBackReturns() {
        val h = ShotHarness()
        h.dirOverride = dir()
        h.state.go(me.proctor.shieldplayer.Tab.GUIDE)
        h.settle(2_000)
        h.press(android.view.KeyEvent.KEYCODE_MENU)
        h.shot("guide_menu_shortcut", settleMs = 1_000)
        assertTrue("the shortcut is in the guide's Menu", UiProbe.boxes.containsKey("guide_shift_shortcut"))
        // Down past the three filters to the shortcut, then OK.
        repeat(3) { h.press(android.view.KeyEvent.KEYCODE_DPAD_DOWN) }
        h.press(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
        h.settle(1_500)
        assertTrue("Settings opened", h.state.screen is Screen.Settings)
        h.shot("guide_menu_to_settings", settleMs = 1_000)
        assertTrue(UiProbe.boxes.containsKey("guide_shift_words"))
        // Later moves the guide an hour (As sent's focus hand-off is checked on the garage Shield; Robolectric's
        // focus search across the wrapped row isn't reliable enough to assert it here).
        h.press(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        h.press(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, h.state.guide.shiftHours)
        h.state.guide.setShift(0)
        h.settle(500)
        // Back from the option goes to the menu, Back again returns to the Guide.
        h.press(android.view.KeyEvent.KEYCODE_BACK)
        h.press(android.view.KeyEvent.KEYCODE_BACK)
        h.settle(800)
        assertTrue("back in the Guide (${h.state.screen})", h.state.screen is Screen.Guide)
        // Review LOW 7: after a jump left some other way, an ordinary visit's Back goes Home, not to the old Guide.
        SettingsMenu.open(h.state, SettingsMenu.Block.GUIDE, h.state.screen)
        h.settle(800)
        h.state.go(me.proctor.shieldplayer.Tab.HOME) // left without Back (a profile switch, sign out and so on do this)
        h.settle(800)
        h.state.screen = Screen.Settings
        h.settle(1_000)
        h.press(android.view.KeyEvent.KEYCODE_BACK)
        h.settle(800)
        assertTrue("Back from an ordinary visit goes Home (${h.state.screen})", h.state.screen is Screen.Browse)
    }
}
