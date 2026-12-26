package me.proctor.shieldplayer.shots

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.github.takahirom.roborazzi.captureRoboImage
import me.proctor.shieldplayer.AppRoot
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.Prefs
import me.proctor.shieldplayer.Screen
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.io.File

/** Counts the remote's presses first, as MainActivity does. */
class TvActivity : ComponentActivity() {
    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean { me.proctor.shieldplayer.ui.looks.RemoteIdle.count(event); return super.dispatchKeyEvent(event) }
}

/**
 * Boots the real app on the JVM (Robolectric, native graphics) signed in to the made-up "demo-public" catalog:
 * bundled demo art from app/src/debug, no network, no real provider, no real login. Screens are 1920x1080
 * (960x540 dp at xhdpi), like the Shield on a 4K TV's 1080p UI.
 */
class ShotHarness(server: String = "demo-public") {
    val controller = Robolectric.buildActivity(TvActivity::class.java).setup()
    val activity: ComponentActivity = controller.get()
    val state: AppState

    init {
        me.proctor.shieldplayer.ui.UiProbe.on = true // the spec's size targets are measured from these boxes
        // Animations off, as with the TV's developer option: Roborazzi captures on a frame clock that stands still,
        // so an animation started during a capture would never finish (and the capture would never return).
        android.provider.Settings.Global.putFloat(activity.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        // A fresh install: decided before the demo sign-in is saved (so the Look is the default, as for a new viewer).
        Prefs.legacyInstall(activity.applicationContext)
        me.proctor.shieldplayer.sync.Teams.starting = me.proctor.shieldplayer.sync.Teams.BEFORE_146 // a household with teams (a new install has none)
        state = AppState(activity.applicationContext, activity.lifecycleScope)
        activity.setContent { AppRoot(state, activity.window) }
        state.signIn(server, "demo", "demo")
        settle(60_000) { state.screen is Screen.Browse }
        settle(1_500)
    }

    /** Runs the main looper (and lets the IO image loads land) until [done] or [ms] pass. */
    fun settle(ms: Long, done: () -> Boolean = { false }) {
        val end = System.currentTimeMillis() + ms
        // idleFor moves the app's clock with real time, so its timers (the expanded card's gate, the controls' fade)
        // run as on the TV; a frozen clock would spin those loops forever.
        while (System.currentTimeMillis() < end && !done()) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40)); Thread.sleep(40) }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** A TV is never in touch mode; Robolectric starts in it, where Compose's view can lose focus for good. */
    fun leaveTouchMode() {
        fun find(v: android.view.View): android.view.View? = if (v.javaClass.name.endsWith("AndroidComposeView")) v else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val v = find(activity.window.decorView) ?: return
        if (!v.hasWindowFocus()) runCatching {
            val root = android.view.View::class.java.getMethod("getViewRootImpl").invoke(activity.window.decorView)
            root.javaClass.methods.firstOrNull { it.name == "windowFocusChanged" && it.parameterTypes.size == 1 }?.invoke(root, true)
                ?: root.javaClass.methods.firstOrNull { it.name == "windowFocusChanged" && it.parameterTypes.size == 2 }?.invoke(root, true, false)
            shadowOf(Looper.getMainLooper()).idle()
        }.onFailure { println("gc touch: $it") }
        if (!v.hasFocus()) v.requestFocusFromTouch()
    }

    /** A remote key press, as the TV sends it. */
    fun press(keyCode: Int) {
        leaveTouchMode()
        activity.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, keyCode))
        activity.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, keyCode))
        settle(300)
    }

    /** Where shots go (default previews/1.17; gc-fix tests use previews/gc). */
    var dirOverride: File? = null

    /** [folder]: a sibling of previews/1.17 (for example "settings" writes to previews/settings). */
    fun shot(name: String, settleMs: Long = 6_000, folder: String? = null) {
        settle(settleMs)
        val base = File(System.getProperty("catseye.previews") ?: "build/previews/1.17")
        val dir = dirOverride ?: if (folder == null) base else File(base.parentFile, folder)
        dir.mkdirs()
        activity.window.decorView.captureRoboImage(File(dir, "$name.png").absolutePath)
    }
}
