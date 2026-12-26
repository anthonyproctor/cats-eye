package me.proctor.shieldplayer.preview

import android.os.Looper
import androidx.activity.ComponentActivity
import me.proctor.shieldplayer.shots.setContent
import androidx.lifecycle.lifecycleScope
import me.proctor.shieldplayer.AppRoot
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.Screen
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.io.File
import com.github.takahirom.roborazzi.captureRoboImage

/**
 * 1.37: boots the app as a preview process does: preview on (sockets locked), the app on a [PreviewContext] over the
 * real one, opened from AppState.start() with no sign-in typed. [real] is the unwrapped context the test inspects.
 */
class PreviewHarness {
    init { Preview.enterForTest() } // before the activity: its base context is wrapped as MainActivity's is
    val controller = Robolectric.buildActivity(PreviewTestActivity::class.java).setup()
    val activity: ComponentActivity = controller.get()
    val real: android.content.Context = org.robolectric.RuntimeEnvironment.getApplication()
    val before: Set<String>
    val pctx: PreviewContext
    val state: AppState

    init {
        me.proctor.shieldplayer.ui.UiProbe.on = true
        android.provider.Settings.Global.putFloat(activity.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        before = snapshot()
        pctx = PreviewContext(real)
        state = AppState(pctx, activity.lifecycleScope)
        activity.setContent { AppRoot(state, activity.window) }
        state.start()
        settle(60_000) { state.screen is Screen.Browse }
        settle(1_500)
    }

    /** Every file under the app's data folder, outside the preview folders and settings (path -> size and time). */
    fun snapshot(): Set<String> {
        val root = File(real.applicationInfo.dataDir)
        val skip = listOf(File(real.filesDir, Preview.DIR), File(real.cacheDir, Preview.DIR), File(real.noBackupFilesDir, Preview.DIR)).map { it.canonicalPath + File.separator }
        return root.walkTopDown().filter { it.isFile }.map { it.canonicalPath }
            .filter { p -> skip.none { p.startsWith(it) } && !File(p).name.startsWith(Preview.PREFS_PREFIX) }
            .map { "$it:${File(it).length()}:${File(it).lastModified()}" }.toSet()
    }

    fun settle(ms: Long, done: () -> Boolean = { false }) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end && !done()) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40)); Thread.sleep(40) }
        shadowOf(Looper.getMainLooper()).idle()
    }

    fun shot(name: String, settleMs: Long = 4_000) {
        settle(settleMs)
        val dir = File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile.resolve("preview")
        dir.mkdirs()
        activity.window.decorView.captureRoboImage(File(dir, "$name.png").absolutePath)
    }
}

/** The test's stand-in for MainActivity's preview wrapping (attachBaseContext). */
class PreviewTestActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(if (Preview.active) PreviewContext(newBase, PreviewContext(newBase.applicationContext)) else newBase)
    }
}
