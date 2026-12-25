package me.proctor.shieldplayer.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import me.proctor.shieldplayer.AppState

/**
 * Owner bug (1.17): "Trailer feature just brings me to YouTube and then nothing" (the YouTube TV app opened to its
 * home on `vnd.youtube:`). Trailers now play INSIDE Cats Eye, full screen with sound, through the one [TrailerHost]
 * WebView and YouTube's embed. OK plays or pauses, Left and Right seek 10 s, Back closes and focus goes back to the
 * Trailer button. If the embed refuses (the owner turned embedding off: errors 101 and 150, or any other error), it
 * says "This trailer can't play here" and offers "Open in YouTube" ([TrailerLauncher.youtubeTv]). Fire TV and Light
 * mode keep the external app (no WebView there).
 */
object TrailerFull {
    enum class Phase { LOADING, PLAYING, PAUSED, FAILED }
    const val SEEK_S = 10
    const val CANT_PLAY = "This trailer can't play here"
    const val OPEN_IN_YOUTUBE = "Open in YouTube"

    /** Embedding disabled by the video's owner (YouTube IFrame API error codes). */
    fun embedRefused(code: Int) = code == 101 || code == 150

    /** In the app, or the external fallback: never on Fire TV or in Light mode. */
    fun inApp(fireTv: Boolean, light: Boolean) = !fireTv && !light

    /** What a key does on the full-screen trailer (pure, for the tests and the spec key map). */
    enum class Action { TOGGLE, BACK_10, AHEAD_10, CLOSE, NONE }
    fun action(k: Key, phase: Phase): Action = when {
        k == Key.Back -> Action.CLOSE
        phase == Phase.FAILED -> Action.NONE // the fallback panel's buttons take the D-pad
        k == Key.DirectionCenter || k == Key.Enter || k == Key.NumPadEnter || k == Key.MediaPlayPause -> Action.TOGGLE
        k == Key.DirectionLeft || k == Key.MediaRewind -> Action.BACK_10
        k == Key.DirectionRight || k == Key.MediaFastForward -> Action.AHEAD_10
        else -> Action.NONE
    }
}

/**
 * The page's Trailer button: in the app (full screen, with sound) when allowed, else the external intent as before.
 * Living room 1.17 #5: on the Shield the embed played its sound over a BLACK picture, because the WebView's video
 * surface isn't composited when the WebView sits inside Compose (AndroidView). The full-screen trailer now puts the
 * WebView in its own window (a full-screen Dialog), where the video draws. "Open in YouTube" stays as the fallback
 * when the embed refuses, on the watch link pinned to the YouTube TV app's ShellActivity.
 */
fun openTrailer(ctx: Context, state: AppState, id: String?, external: Intent?) {
    val vid = id?.let { me.proctor.shieldplayer.Trailers.youtubeId(it) }
    if (vid != null && TrailerFull.inApp(TrailerLauncher.isFireTv(ctx), state.light)) { state.trailerFull = vid; return }
    if (vid != null) TrailerLauncher.youtubeTvApp(ctx, vid)?.let { i -> if (runCatching { ctx.startActivity(i) }.isSuccess) return }
    external?.let { runCatching { ctx.startActivity(it) } }
}

/** Full-screen trailer over the detail page while [AppState.trailerFull] is set. [returnFocus]: the Trailer button. */
@Composable
fun TrailerFullScreen(state: AppState, returnFocus: FocusRequester?) {
    val id = state.trailerFull ?: return
    val ctx = LocalContext.current
    var phase by remember(id) { mutableStateOf(TrailerFull.Phase.LOADING) }
    var code by remember(id) { mutableStateOf<Int?>(null) }
    val focus = remember { FocusRequester() }
    val openFocus = remember { FocusRequester() }
    fun close() {
        TrailerHost.destroy()
        state.trailerFull = null
        returnFocus?.let { r -> runCatching { r.requestFocus() } }
    }
    BackHandler { close() }
    // Off screen (Home, or another app): the WebView goes, and so does the trailer.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) { TrailerHost.destroy(); state.trailerFull = null } }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs); TrailerHost.destroy() }
    }
    LaunchedEffect(phase) { runCatching { if (phase == TrailerFull.Phase.FAILED) openFocus.requestFocus() else focus.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(focus).focusable()
        .onKeyEvent { ev ->
            if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
            when (TrailerFull.action(ev.key, phase)) {
                TrailerFull.Action.TOGGLE -> { val p = phase == TrailerFull.Phase.PLAYING; TrailerHost.setPaused(p); phase = if (p) TrailerFull.Phase.PAUSED else TrailerFull.Phase.PLAYING; true }
                TrailerFull.Action.BACK_10 -> { TrailerHost.seekBy(-TrailerFull.SEEK_S); true }
                TrailerFull.Action.AHEAD_10 -> { TrailerHost.seekBy(TrailerFull.SEEK_S); true }
                TrailerFull.Action.CLOSE -> { close(); true }
                TrailerFull.Action.NONE -> false
            }
        }) {
        if (phase != TrailerFull.Phase.FAILED) {
            // Its own window (living room #5): a WebView's video inside Compose drew black on the Shield. The dialog
            // takes the remote while it's up; the same key map applies (OK, Left/Right 10 s, Back closes).
            val onKey = rememberUpdatedStateCompat { k: Key -> when (TrailerFull.action(k, phase)) {
                TrailerFull.Action.TOGGLE -> { val p = phase == TrailerFull.Phase.PLAYING; TrailerHost.setPaused(p); phase = if (p) TrailerFull.Phase.PAUSED else TrailerFull.Phase.PLAYING; true }
                TrailerFull.Action.BACK_10 -> { TrailerHost.seekBy(-TrailerFull.SEEK_S); true }
                TrailerFull.Action.AHEAD_10 -> { TrailerHost.seekBy(TrailerFull.SEEK_S); true }
                TrailerFull.Action.CLOSE -> { close(); true }
                TrailerFull.Action.NONE -> false
            } }
            var own by remember(id) { mutableStateOf<android.view.Window?>(null) }
            // The trailer's window covers the app's, so the screen is held from there. YouTube doesn't say when it's over: the no-picture limit ends it.
            own?.let { w -> KeepScreenOn(phase, w) { listOf(ScreenAwake.Play(wanted = phase != TrailerFull.Phase.PAUSED, moving = false)) } }
            DisposableEffect(id) {
                val dlg = TrailerWindow.show(ctx) { k -> onKey.value(k) }
                own = dlg?.window
                TrailerHost.playFull(ctx, id, started = { phase = TrailerFull.Phase.PLAYING }, failed = { c -> code = c; phase = TrailerFull.Phase.FAILED; TrailerHost.destroy() })
                onDispose { TrailerWindow.dismiss(dlg) }
            }
        }
        when (phase) {
            TrailerFull.Phase.LOADING -> Box(Modifier.align(Alignment.Center)) { Spinner(64.dp, Color.White) }
            TrailerFull.Phase.PAUSED -> TvText("❚❚  Paused   OK to play  ·  ◀ ▶ 10 s  ·  Back to close", color = Color.White,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp))
            TrailerFull.Phase.FAILED -> FailedTrailer(ctx, id, code, openFocus) { close() }
            TrailerFull.Phase.PLAYING -> {}
        }
    }
}

@Composable
private fun <T> rememberUpdatedStateCompat(v: T) = androidx.compose.runtime.rememberUpdatedState(v)

/** The full-screen trailer's own window: a black full-screen Dialog holding the one TrailerHost WebView. */
private object TrailerWindow {
    fun show(ctx: Context, onKey: (Key) -> Boolean): android.app.Dialog? {
        val act = generateSequence(ctx) { (it as? android.content.ContextWrapper)?.baseContext }.firstOrNull { it is android.app.Activity } as? android.app.Activity ?: return null
        val web = TrailerHost.view(act)
        val dlg = android.app.Dialog(act, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.setContentView(web, android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT))
        dlg.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
        dlg.setCancelable(false)
        dlg.setOnKeyListener { _, code, ev ->
            if (ev.action != android.view.KeyEvent.ACTION_DOWN) return@setOnKeyListener code == android.view.KeyEvent.KEYCODE_BACK
            onKey(Key(code)) || code == android.view.KeyEvent.KEYCODE_BACK
        }
        runCatching { dlg.show() }
        return dlg
    }
    fun dismiss(d: android.app.Dialog?) {
        if (d == null) return
        runCatching { (TrailerHost.currentView()?.parent as? android.view.ViewGroup)?.removeView(TrailerHost.currentView()) }
        runCatching { d.dismiss() }
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.FailedTrailer(ctx: Context, id: String, code: Int?, first: FocusRequester, onClose: () -> Unit) {
    Panel(Modifier.align(Alignment.Center).probe("trailer-failed"), color = theme.overlayPanel) {
        Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TitleText(TrailerFull.CANT_PLAY)
            TvText(if (code != null && TrailerFull.embedRefused(code)) "Its owner only allows it on YouTube." else "YouTube's player couldn't start it.", color = theme.textMuted)
            TrailerLauncher.youtubeTv(ctx, id)?.let { i ->
                PillButton(TrailerFull.OPEN_IN_YOUTUBE, primary = true, modifier = Modifier.focusRequester(first), onClick = { onClose(); runCatching { ctx.startActivity(i) } })
            }
            PillButton("Close", onClick = onClose, modifier = if (TrailerLauncher.youtubeTv(ctx, id) == null) Modifier.focusRequester(first) else Modifier)
        }
    }
}

/**
 * The YouTube TV app's watch link: what [TrailerLauncher.youtubeTv] builds (pure, tested). Verified on the test
 * Shield (YouTube for Android TV 5.30, 2026-11-30): the https watch link sent to [TV_ACTIVITY] starts the video;
 * `vnd.youtube:` and the bare package opened the app without playing.
 */
object YoutubeIntent {
    const val TV_PACKAGE = "com.google.android.youtube.tv"
    const val TV_ACTIVITY = "com.google.android.apps.youtube.tv.activity.ShellActivity"
    fun watchUrl(id: String) = "https://www.youtube.com/watch?v=$id"
    val FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    fun build(id: String, pkg: String?, activity: String? = null): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(watchUrl(id))).apply {
        pkg?.let { setPackage(it) }
        if (pkg != null && activity != null) setClassName(pkg, activity)
        addFlags(FLAGS)
        // No "force_fullscreen" or "finish_on_ended": from another app those extras send YouTube to its old
        // StandalonePlayerActivity, which sat black at 0:00 on the test Shield (2026-11-30).
    }
}
