package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.BringCopy
import me.proctor.shieldplayer.BringState.Mode
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1.45. A class of its own: a second activity in one JVM never gets the window's focus, so its arrows go nowhere. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class BringPickTest {
    private fun focused(name: String) = UiProbe.focused[name] == true

    /** Picking on the TV with keys only, from the first screen: search, tick, count, Done. */
    @Test fun pickOnTheTv() {
        val h = ShotHarness(); val s = h.state
        val ok = KeyEvent.KEYCODE_DPAD_CENTER; val right = KeyEvent.KEYCODE_DPAD_RIGHT
        s.openBring(); h.settle(1_000); val b = s.bring!!
        // A frame is drawn before every arrow: without one there's no layout for the focus to move in.
        h.shot("start", 300, "bring"); h.settle(5_000) { focused("pillbtn:${BringCopy.PHONE}") }
        h.press(KeyEvent.KEYCODE_DPAD_DOWN); h.settle(5_000) { focused("pillbtn:${BringCopy.HERE}") }
        assertTrue("Down goes to picking on this TV", focused("pillbtn:${BringCopy.HERE}"))
        h.press(ok); h.settle(5_000) { b.mode == Mode.SEARCH }; h.settle(500)
        assertEquals(Mode.SEARCH, b.mode)
        val typed = s.visibleLiveGroups().first().channels.first().name.take(3); b.query = typed; h.shot("search_typed", 1_200, "bring")
        repeat(6) { h.press(right) }; h.press(ok); h.settle(400)
        assertEquals("OK in the results ticks", 1, b.list.toAdd.size)
        h.shot("search", 300, "bring")
        h.press(ok); h.settle(300); assertEquals("and OK again takes it out", 0, b.list.toAdd.size); h.press(ok); h.settle(300)
        h.shot("search", 300, "bring"); repeat(12) { h.press(KeyEvent.KEYCODE_DPAD_DOWN) }; h.press(ok); h.settle(300)
        assertEquals("Down on the last result stays in the results", typed, b.query)
        h.press(KeyEvent.KEYCODE_BACK); assertEquals("Back goes to the pad first", Mode.SEARCH, b.mode)
        h.press(KeyEvent.KEYCODE_BACK); h.settle(400); assertEquals(if (b.list.rows.isEmpty()) Mode.START else Mode.LIST, b.mode)
    }
}
