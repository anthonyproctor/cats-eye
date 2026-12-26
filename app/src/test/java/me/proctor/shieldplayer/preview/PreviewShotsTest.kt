package me.proctor.shieldplayer.preview

import androidx.activity.ComponentActivity
import me.proctor.shieldplayer.shots.setContent
import androidx.lifecycle.lifecycleScope
import me.proctor.shieldplayer.AppRoot
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.ui.UiProbe
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1.37 size targets (spec.md "1.37"), measured on the 960 x 540 dp canvas at xhdpi (2 px a dp). Shots in previews/preview. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class PreviewShotsTest {
    private val px = 2f

    @Test fun thePillOnEveryScreenButThePlayersAndTheSettingsWayOut() {
        val h = PreviewHarness()
        val s = h.state
        for (tab in listOf(Tab.HOME, Tab.LIVE, Tab.MOVIES, Tab.SPORTS)) {
            s.go(tab); h.settle(2_500)
            val pill = UiProbe.boxes["previewpill"]!!
            assertEquals("pill 32 dp tall on $tab", 32f, pill.height / px, 1f)
            assertTrue("pill at most 200 dp wide on $tab (${pill.width / px})", pill.width / px <= 200.5f)
            assertEquals("pill 170 dp from the right on $tab", 170f, (1920 - pill.right) / px, 1f)
            assertEquals("pill 12 dp from the top on $tab", 12f, pill.top / px, 1f)
            // It never covers a card: every card's box (probed rows) starts below it.
            UiProbe.boxes.filterKeys { it.startsWith("card") || it.startsWith("row") }.values.forEach { b ->
                assertTrue("pill overlaps $b on $tab", !(b.overlaps(pill)))
            }
            h.shot("preview_" + tab.name.lowercase())
        }
        s.screen = Screen.Settings; h.settle(3_000)
        h.shot("preview_settings")
        UiProbe.boxes.remove("previewpill")
        s.playVod(me.proctor.shieldplayer.VodItem.Film(s.library.movies.first()), 0); h.settle(4_000)
        assertTrue("no pill over the movie player", UiProbe.boxes["previewpill"] == null)
    }
}

/** A class of its own: the other test turns preview on for its JVM (one JVM per test class). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class PreviewSignInShotsTest {
    private val px = 2f

    @Test fun lookAroundFirstOnTheSignInScreen() {
        UiProbe.on = true
        val c = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val a = c.get()
        android.provider.Settings.Global.putFloat(a.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        // 1.39: a fresh TV opens the first-run guide; this test is about the sign-in screen behind it.
        me.proctor.shieldplayer.Prefs.setFirstRunDone(a.applicationContext)
        val state = AppState(a.applicationContext, a.lifecycleScope)
        a.setContent { AppRoot(state, a.window) }
        state.start()
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end && UiProbe.boxes["lookaround"] == null) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40)); Thread.sleep(40) }
        assertEquals(Screen.Login, state.screen)
        val b = UiProbe.boxes["lookaround"]!!
        assertTrue("at least 200 dp wide (${b.width / px})", b.width / px >= 199.5f)
        assertTrue("at least 48 dp tall (${b.height / px})", b.height / px >= 47.5f)
        assertTrue("no pill outside preview", UiProbe.boxes["previewpill"] == null)
        val dir = java.io.File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile.resolve("preview").apply { mkdirs() }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(2000))
        a.window.decorView.captureRoboImage(java.io.File(dir, "signin.png").absolutePath)
        // Review N2: with a sign-in error above it, the column shows only the button and stays clear of the credit.
        state.signIn("not a server", "u", "p")
        val end2 = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < end2 && state.loginError == null) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40)); Thread.sleep(40) }
        UiProbe.boxes.remove("lookaround_line")
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1500))
        assertTrue("an error shows", state.loginError != null)
        assertTrue("no caption under the button with an error", UiProbe.boxes["lookaround_line"] == null)
        val b2 = UiProbe.boxes["lookaround"]!!
        assertTrue("the button ends above the credit line (${b2.bottom / px} dp)", b2.bottom / px <= 470f)
        a.window.decorView.captureRoboImage(java.io.File(dir, "signin_error.png").absolutePath)
    }
}
