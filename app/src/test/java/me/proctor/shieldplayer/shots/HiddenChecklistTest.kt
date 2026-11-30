package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import androidx.activity.compose.setContent
import me.proctor.shieldplayer.ui.HiddenOverlay
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Living room review #17: tick a section, one press to Hide selected, a confirmation, focus back on the row. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class HiddenChecklistTest {
    @Test fun hideSelectedIsOnePressFromTheTickedRow() {
        val h = ShotHarness()
        val s = h.state
        h.activity.setContent { HiddenOverlay(s) {} }
        h.settle(1_000)
        UiProbe.values.remove("hiddenrow")
        var downs = 0
        while (UiProbe.values["hiddenrow"] == null && downs < 60) { h.press(KeyEvent.KEYCODE_DPAD_DOWN); downs++ }
        val row = UiProbe.values["hiddenrow"]!!
        h.press(KeyEvent.KEYCODE_DPAD_CENTER) // tick it
        h.press(KeyEvent.KEYCODE_DPAD_RIGHT) // one press to the action bar
        assertEquals("Right from the ticked row lands on Hide selected", true, UiProbe.focused["hideselected"])
        h.shot("hidden_bar_focus", settleMs = 400, folder = "livingroom")
        h.press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue("confirmed by name: ${s.toast}", s.toast?.startsWith("Hidden: ") == true)
        assertEquals("focus is back on the row it came from", row, UiProbe.values["hiddenrow"])
        assertTrue(s.lineup.hiddenSections.isNotEmpty())
    }
}
