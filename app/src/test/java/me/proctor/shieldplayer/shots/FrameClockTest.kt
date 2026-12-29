package me.proctor.shieldplayer.shots
import android.os.Looper
import me.proctor.shieldplayer.Tab
import org.junit.*
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.*
/** The full run of 1.49.2: a test that ends with a frame asked for must not freeze the next one's screen (ShotHarness.freeFrameClock). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class FrameClockTest {
    private fun frameAsked(): Boolean {
        val c = Class.forName("androidx.compose.ui.platform.AndroidUiDispatcher")
        return c.getDeclaredField("scheduledFrameDispatch").apply { isAccessible = true }.get(androidx.compose.ui.platform.AndroidUiDispatcher.Main[kotlin.coroutines.ContinuationInterceptor]!!) as Boolean
    }
    @Test fun a_endsMidFrame() {
        val h = ShotHarness(); h.ready(); var n = 0
        while (!frameAsked() && n++ < 200) { h.state.go(if (n % 2 == 0) Tab.LIVE else Tab.HOME); shadowOf(Looper.getMainLooper()).runOneTask() }
        Assert.assertTrue("a frame is on its way as this ends", frameAsked())
    }
    @Test fun b_theNextOneDraws() { val h = ShotHarness(); h.ready(20_000); h.close() }
}
