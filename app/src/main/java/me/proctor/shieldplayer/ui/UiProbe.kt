package me.proctor.shieldplayer.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot

/**
 * 1.17: named on-screen boxes for the screenshot tests to measure against the spec's size targets (the hero's
 * height, the Pills widened card). Off unless a test turns it on; then it records bounds in pixels.
 */
object UiProbe {
    @Volatile var on = false
    val boxes = java.util.concurrent.ConcurrentHashMap<String, androidx.compose.ui.geometry.Rect>()
    /** gc-fix: small state strings for focus tests (the guide's focused cell and whether its rail is open). */
    val values = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** Which probed controls have focus (the spec's "this button has focus" targets). */
    val focused = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    /** Review 1.19 C3/D8: the demo catalog has no streaming services; screenshot tests set this to draw the chip bar. */
    @Volatile var fakeChips = false
}

fun Modifier.probeFocus(name: String): Modifier = if (!UiProbe.on) this else this.onFocusChanged { UiProbe.focused[name] = it.hasFocus }

/** 1.19: the box unclipped (position and full size), so a row cut by the screen edge reports how much is cut. */
fun Modifier.probeFull(name: String): Modifier = if (!UiProbe.on) this else this.onGloballyPositioned {
    val p = it.positionInRoot(); UiProbe.boxes[name] = androidx.compose.ui.geometry.Rect(p.x, p.y, p.x + it.size.width, p.y + it.size.height)
}

fun Modifier.probe(name: String): Modifier = if (!UiProbe.on) this else this.onGloballyPositioned { UiProbe.boxes[name] = it.boundsInRoot() }
