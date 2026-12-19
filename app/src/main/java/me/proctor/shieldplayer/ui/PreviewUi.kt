package me.proctor.shieldplayer.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.proctor.shieldplayer.preview.Preview

/** 1.37 "Look around first" (spec.md "1.37"): the sign-in button, the preview pill and the way back. */
object PreviewWords {
    const val BUTTON = "Look around first"
    const val BUTTON_LINE = "Made-up shows and games. No login needed."
    /** Short enough for the 200 dp pill at 18 sp (review N3); the full words are in Settings and on the sign-in screen. */
    const val PILL = "Preview: made up"
    const val SETTINGS = "Preview: made-up shows and games. Nothing you do here is kept."
    const val SIGN_IN = "Sign in"
    /** The marker couldn't be written (Preview.open failed closed). */
    const val OPEN_FAILED = "Couldn't open the preview. Check this TV has free space, then try again."
}

fun android.content.Context.findActivity(): android.app.Activity? {
    var c: android.content.Context? = this
    while (c is android.content.ContextWrapper) { if (c is android.app.Activity) return c; c = c.baseContext }
    return null
}

/** Clears the top bar's Search and profile buttons (right 40 dp safe area plus about 125 dp of buttons). */
val PILL_END = 170.dp

/**
 * Under the sign-in help line: opens the made-up catalog (the app restarts into preview). [compact] (an error is
 * showing above it) drops the heading and the caption, so the column never reaches the credit at the bottom.
 */
@Composable
fun LookAroundRow(modifier: Modifier = Modifier, compact: Boolean = false) {
    val t = theme
    val ctx = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    // Review L2: entering preview restarts the app, which would take this TV's built-in hub off the network for the
    // whole household. A TV that is the hub doesn't offer it.
    val isHub = remember { runCatching { me.proctor.shieldplayer.sync.SyncManager.get(ctx).mode == me.proctor.shieldplayer.sync.SyncManager.Mode.SELF }.getOrDefault(false) }
    if (isHub) return
    androidx.compose.foundation.layout.Column(modifier) {
        if (!compact) { TvText("No TV service yet?", color = t.text, weight = t.titleWeight); Spacer(Modifier.height(10.dp)) }
        PillButton(PreviewWords.BUTTON, onClick = { ctx.findActivity()?.let { failed = !Preview.open(it) } }, modifier = Modifier.widthIn(min = 200.dp).probe("lookaround"))
        if (failed) { Spacer(Modifier.height(8.dp)); TvText(PreviewWords.OPEN_FAILED, color = t.text, size = TvType.small, maxLines = 2, modifier = Modifier.probe("lookaround_failed")) }
        if (!compact) { Spacer(Modifier.height(8.dp)); TvText(PreviewWords.BUTTON_LINE, color = t.textMuted, size = TvType.small, maxLines = 2, modifier = Modifier.probe("lookaround_line")) }
    }
}

/**
 * The pill at the top right of every screen but the players, while previewing: in the top bar's row, left of Search
 * and the profile button, so it never covers a card or a button. Not focusable.
 */
@Composable
fun PreviewPill(modifier: Modifier = Modifier) {
    val t = theme
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier.padding(top = 12.dp, end = PILL_END).height(32.dp).widthIn(max = 200.dp).probe("previewpill")
            .background(t.backgroundSolid, shape).border(2.dp, t.accent, shape).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        androidx.tv.material3.Text(PreviewWords.PILL, color = t.text, fontSize = 18.sp, fontFamily = t.font, maxLines = 1)
    }
}

/** Settings' Account block in preview: what this is, and the way out. */
@Composable
fun PreviewAccount() {
    val t = theme
    val ctx = LocalContext.current
    TvText(PreviewWords.SETTINGS, color = t.textMuted, maxLines = 2, modifier = Modifier.padding(start = Dims.gutter, top = 6.dp))
    PillRow(Modifier.padding(start = Dims.gutter, top = 12.dp)) {
        PillButton(PreviewWords.SIGN_IN, primary = true, onClick = { ctx.findActivity()?.let { Preview.leave(it) } })
    }
}
