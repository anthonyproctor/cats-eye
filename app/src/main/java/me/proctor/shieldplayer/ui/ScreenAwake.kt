package me.proctor.shieldplayer.ui

import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.Player
import kotlinx.coroutines.delay

/**
 * Keeps the TV's screen saver away while something plays (spec.md "Screen saver"; on a real Fire TV Stick it started in the
 * middle of a game). The one place in the app that touches FLAG_KEEP_SCREEN_ON: whoever needs the screen says so under
 * its own name, and the flag is on while anyone does. No wake lock. Main thread only.
 */
object ScreenAwake {
    /** Loading or reconnecting with no picture this long: the screen saver may have the TV. */
    const val NO_PICTURE_MS = 10 * 60_000L

    /**
     * One player. [wanted]: it's meant to play (not paused). [moving]: the picture is moving now. [ended]: over, with nothing
     * after it. [stopped]: a message is up instead (an error, or the login went to another TV).
     */
    data class Play(val wanted: Boolean, val moving: Boolean, val ended: Boolean = false, val stopped: Boolean = false)

    fun of(p: Player, stopped: Boolean = false, ended: Boolean = false, wanted: Boolean = p.playWhenReady) = Play(wanted, p.isPlaying, ended, stopped)

    /** [noPictureMs]: since any of [plays] last moved (or since this one was opened). */
    fun hold(plays: List<Play>, inFront: Boolean, noPictureMs: Long): Boolean =
        inFront && plays.any { it.wanted && !it.ended && !it.stopped && (it.moving || noPictureMs < NO_PICTURE_MS) }

    private val holders = java.util.WeakHashMap<Window, MutableSet<Any>>()

    fun set(w: Window?, who: Any, on: Boolean) {
        w ?: return
        val s = holders.getOrPut(w) { HashSet() }
        val was = s.isNotEmpty()
        if (on) s += who else s -= who
        if (s.isNotEmpty() != was) { if (was) w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}

/** 1.51: holds the screen for as long as this is on it: a code somebody is typing on a phone. Let go at once when the app leaves the front, held again when it's back. */
@Composable
fun KeepScreenOnHere() {
    val ctx = LocalContext.current
    val w = remember(ctx) { ctx.activity()?.window }
    val me = remember { Any() }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(w, lifecycle) {
        fun hold() = ScreenAwake.set(w, me, lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) ScreenAwake.set(w, me, false) else if (e == Lifecycle.Event.ON_START || e == Lifecycle.Event.ON_RESUME) hold() }
        hold(); lifecycle.addObserver(o)
        onDispose { lifecycle.removeObserver(o); ScreenAwake.set(w, me, false) }
    }
}

/**
 * Holds the screen while [plays] should be playing, for as long as this is on screen. [key]: what the viewer chose (a channel, a
 * title); a new one starts the no-picture wait again. [window]: only for a player in a window of its own.
 */
@Composable
fun KeepScreenOn(key: Any?, window: Window? = null, plays: () -> List<ScreenAwake.Play>) {
    val ctx = LocalContext.current
    val w = window ?: remember(ctx) { ctx.activity()?.window }
    val me = remember { Any() }
    val now = rememberUpdatedState(plays)
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(w, lifecycle) {
        // Let go at once when the app leaves the front, not when something is next drawn. A small window (PiP) is still in front.
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) ScreenAwake.set(w, me, false) }
        lifecycle.addObserver(o)
        onDispose { lifecycle.removeObserver(o); ScreenAwake.set(w, me, false) }
    }
    LaunchedEffect(key, w, lifecycle) {
        fun clock() = android.os.SystemClock.elapsedRealtime()
        var movedAt = clock()
        while (true) {
            val p = now.value()
            if (p.any { it.wanted && it.moving }) movedAt = clock()
            ScreenAwake.set(w, me, ScreenAwake.hold(p, lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED), clock() - movedAt))
            delay(500)
        }
    }
}
