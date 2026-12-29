package me.proctor.shieldplayer.shots

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.Prefs
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.SetupCopy
import me.proctor.shieldplayer.sync.SyncManager
import me.proctor.shieldplayer.AppRoot
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1.50: on Android 17, looking for a hub opens a system box. Nothing looks until the person says there are more TVs. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class HubSearchTest {
    private fun settle(ms: Long, done: () -> Boolean = { false }) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end && !done()) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40)); Thread.sleep(20) }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun theWelcomeScreenLooksForNothing() {
        assertTrue("a TV on a hub", SyncManager.lookAtStart(SyncManager.Mode.CLIENT, 37))
        assertFalse("a new TV on Android 17", SyncManager.lookAtStart(SyncManager.Mode.NONE, 37))
        assertTrue("older ones have no box, and hear an invite", SyncManager.lookAtStart(SyncManager.Mode.NONE, 36))

        UiProbe.on = true; UiProbe.boxes.clear(); UiProbe.focused.clear()
        val a = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        Prefs.legacyInstall(a.applicationContext)
        val state = AppState(a.applicationContext, a.lifecycleScope)
        a.setContent { AppRoot(state, a.window) }
        state.start()
        val atStart = state.sync.searches
        settle(5_000) { UiProbe.boxes["guide_btn0"] != null }
        assertEquals(Screen.FirstRun, state.screen)
        settle(1_500)
        assertEquals("the first screen didn't look", atStart, state.sync.searches)
        // Down to "There are more TVs", OK: now it does.
        fun key(k: Int) { a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, k)); a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, k)); settle(600) }
        key(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(true, UiProbe.focused["pillbtn:${SetupCopy.MORE_TVS}"])
        key(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
        settle(3_000) { state.sync.searches > atStart }
        assertTrue(state.sync.searches > atStart)
    }
}
