package me.proctor.shieldplayer.shots

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.github.takahirom.roborazzi.captureRoboImage
import me.proctor.shieldplayer.ui.StreamMovedScreen
import me.proctor.shieldplayer.ui.TvType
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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize

/**
 * 1.17 stream priority: the "Stream moved" screen against its size and look targets (docs/design/spec.md "Stream
 * priority"): full screen, a column at most 720 dp wide and centred, text at least 16 sp, focus on "Try again".
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class StreamShotsTest {
    private fun settle(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40)); Thread.sleep(20) }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun streamMovedScreenMeetsItsTargets() {
        UiProbe.on = true
        UiProbe.boxes.clear(); UiProbe.focused.clear()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        android.provider.Settings.Global.putFloat(activity.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        var tried = 0
        activity.setContent { StreamMovedScreen("Living room", 2, waiting = false, onTryAgain = { tried++ }, onOk = {}) }
        settle(1_500)
        val dir = File(System.getProperty("catseye.previews") ?: "build/previews/1.17").apply { mkdirs() }
        activity.window.decorView.captureRoboImage(File(dir, "stream_moved.png").absolutePath)

        val px = 2f // xhdpi: 1 dp = 2 px; font scale 1, so 1 sp = 2 px
        val screen = UiProbe.boxes["moved_screen"]!!
        assertEquals("full screen width", 1920f, screen.width, 1f)
        assertEquals("full screen height", 1080f, screen.height, 1f)
        val panel = UiProbe.boxes["moved_panel"]!!
        assertTrue("column at most 720 dp (${panel.width / px})", panel.width <= 720 * px + 1)
        assertEquals("centred", 960f, panel.center.x, 2f)
        assertEquals("centred", 540f, panel.center.y, 40f)
        assertTrue("title at least 16 sp", TvType.screenTitle.value >= 16f && UiProbe.boxes["moved_title"]!!.height >= 16 * px)
        assertTrue("body at least 16 sp", TvType.body.value >= 16f && UiProbe.boxes["moved_body"]!!.height >= 16 * px)
        assertEquals("Try again has focus", true, UiProbe.focused["moved_try"])
        val tryBox = UiProbe.boxes["moved_try"]!!; val ok = UiProbe.boxes["moved_ok"]!!
        assertTrue("Try again comes first, then OK", tryBox.right <= ok.left)
        activity.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_CENTER))
        activity.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_CENTER))
        settle(500)
        assertEquals("OK on the remote presses Try again", 1, tried)

        activity.setContent { StreamMovedScreen("Living room", 2, waiting = true, onTryAgain = {}, onOk = {}) }
        settle(1_000)
        activity.window.decorView.captureRoboImage(File(dir, "stream_moved_waiting.png").absolutePath)
    }

    /** Settings > Streams on this TV with no hub (the demo sign-in): preferred login and the no-priority note. */
    @Test fun streamsSectionWithNoHub() {
        val h = ShotHarness()
        h.activity.setContent {
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSizeBg()) {
                androidx.compose.foundation.layout.Column { me.proctor.shieldplayer.ui.StreamsSection(h.state, me.proctor.shieldplayer.ui.KeyboardHost()) }
            }
        }
        h.shot("settings_streams_no_hub", settleMs = 1_500)
        assertTrue("the section is on screen", UiProbe.boxes["streams_section"] != null)
    }
}

@androidx.compose.runtime.Composable
private fun androidx.compose.ui.Modifier.fillMaxSizeBg() = this.fillMaxSize().background(me.proctor.shieldplayer.ui.theme.backgroundSolid)
