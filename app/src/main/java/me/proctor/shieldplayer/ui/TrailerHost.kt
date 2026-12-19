package me.proctor.shieldplayer.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebView
import me.proctor.shieldplayer.SingleSlot
import me.proctor.shieldplayer.Trailers

/**
 * The ONE trailer WebView in the app (1.16). The detail page's preview and the expanded browse card both play through
 * it; it is reused from card to card and never made per card. Lifecycle, strictly:
 * - [view] makes it on first use (or hands back the live one, taken off its old parent);
 * - [stop] blanks it when a card collapses or a preview leaves (kept for the next card);
 * - [destroy] tears it down on pause, background, player start, or when its screen leaves.
 * YouTube's own IFrame embed only (youtube-nocookie.com, muted autoplay, no controls): nothing is extracted or
 * downloaded, and the provider's stream is never used for a preview (the account allows one connection).
 * Crash recovery is the 1.10 rule: [TrailerPreviews.starting] is set while a trailer starts, so if the app dies there
 * previews switch themselves off on the next launch. All calls on the main thread.
 */
@SuppressLint("SetJavaScriptEnabled")
object TrailerHost {
    private val main = Handler(Looper.getMainLooper())
    private val slot = SingleSlot<WebView> { w ->
        runCatching { (w.parent as? ViewGroup)?.removeView(w) }
        runCatching { w.stopLoading(); w.loadUrl("about:blank"); w.removeJavascriptInterface("CatsEye"); w.destroy() }
    }
    /** Bumped on every play and stop, so a late callback from an old video is ignored. */
    private var gen = 0
    private var playing = false
    private var onStarted: (() -> Unit)? = null
    private var onFailed: (() -> Unit)? = null
    private var appCtx: Context? = null
    /** The card's mute toggle, for this run of the app. Trailers always start muted, then unmute if asked. */
    var wantSound = false; private set

    /** How many WebViews this process has made (the Settings test report and the soak can read it). */
    val createdCount get() = slot.created
    val liveCount get() = slot.live

    fun view(ctx: Context): WebView {
        val w = slot.obtain { build(ctx) }
        runCatching { (w.parent as? ViewGroup)?.removeView(w) }
        return w
    }

    /** The live WebView, if any (the full-screen trailer's window takes it off its parent when it closes). */
    fun currentView(): WebView? = slot.current()

    /** Plays [videoId] (a bare 11-character YouTube id, nothing else) in the live view. */
    fun play(ctx: Context, videoId: String, started: () -> Unit, failed: () -> Unit) {
        if (!me.proctor.shieldplayer.preview.NetGate.allowed("trailer")) { failed(); return } // 1.37: WebView's network is Chromium's own, past the socket lock
        val id = Trailers.youtubeId(videoId)?.takeIf { it == videoId.trim() } ?: run { failed(); return }
        val w = slot.current() ?: return
        gen++; playing = false
        onStarted = started; onFailed = failed
        appCtx = ctx.applicationContext
        TrailerPreviews.starting(ctx, true)
        w.loadDataWithBaseURL("https://www.youtube-nocookie.com", html(id, gen), "text/html", "utf-8", null)
    }

    /** Full screen with sound (1.17, owner bug): after the viewer pressed Trailer, so it counts as a gesture. */
    private var onFailedCode: ((Int?) -> Unit)? = null
    fun playFull(ctx: Context, videoId: String, started: () -> Unit, failed: (Int?) -> Unit) {
        if (!me.proctor.shieldplayer.preview.NetGate.allowed("trailer")) { failed(null); return } // 1.37: see play()
        val id = Trailers.youtubeId(videoId)?.takeIf { it == videoId.trim() } ?: run { failed(null); return }
        val w = slot.current() ?: return
        gen++; playing = false
        onStarted = started; onFailed = { failed(null) }; onFailedCode = failed
        appCtx = ctx.applicationContext
        TrailerPreviews.starting(ctx, true)
        w.loadDataWithBaseURL("https://www.youtube-nocookie.com", html(id, gen, full = true), "text/html", "utf-8", null)
    }
    fun setPaused(p: Boolean) { slot.current()?.evaluateJavascript(if (p) "window.cePause&&cePause(true)" else "window.cePause&&cePause(false)", null) }
    /** Seeks by whole seconds (only a number reaches the script). */
    fun seekBy(seconds: Int) { slot.current()?.evaluateJavascript("window.ceSeek&&ceSeek(${seconds.coerceIn(-600, 600)})", null) }

    fun setSound(on: Boolean) {
        wantSound = on
        slot.current()?.evaluateJavascript(if (on) "window.ceMute&&ceMute(false)" else "window.ceMute&&ceMute(true)", null)
    }

    fun stop() {
        gen++; playing = false; onStarted = null; onFailed = null; onFailedCode = null
        slot.current()?.let { runCatching { it.stopLoading(); it.loadUrl("about:blank") } }
        appCtx?.let { TrailerPreviews.starting(it, false) }
    }

    fun destroy() { stop(); slot.release() }

    private val bridge = object {
        @JavascriptInterface fun started(g: Int) = main.post {
            if (g != gen) return@post
            playing = true; appCtx?.let { TrailerPreviews.starting(it, false) }
            if (wantSound) slot.current()?.evaluateJavascript("window.ceMute&&ceMute(false)", null)
            onStarted?.invoke()
        }
        @JavascriptInterface fun failed(g: Int) = main.post { if (g == gen) { appCtx?.let { TrailerPreviews.starting(it, false) }; onFailed?.invoke() } }
        /** The embed's error code (101 and 150: the owner disabled embedding). */
        @JavascriptInterface fun failedCode(g: Int, code: Int) = main.post {
            if (g != gen) return@post
            appCtx?.let { TrailerPreviews.starting(it, false) }
            val f = onFailedCode
            if (f != null) f(code) else onFailed?.invoke()
        }
        @JavascriptInterface fun timeout(g: Int) = main.post { if (g == gen && !playing) { appCtx?.let { TrailerPreviews.starting(it, false) }; onFailed?.invoke() } }
    }

    private fun build(ctx: Context) = WebView(ctx).apply {
        isFocusable = false; isFocusableInTouchMode = false
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        settings.javaScriptEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false // muted autoplay
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        @Suppress("DEPRECATION") run { settings.allowFileAccessFromFileURLs = false; settings.allowUniversalAccessFromFileURLs = false }
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        // The page itself never navigates anywhere (the player iframe loads inside it): links, redirects and pop-ups are refused.
        webViewClient = object : android.webkit.WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView?, r: android.webkit.WebResourceRequest?) = r?.isForMainFrame != false
        }
        addJavascriptInterface(bridge, "CatsEye")
    }

    /** Only a checked id and a counter ever reach the page's script. */
    internal fun html(videoId: String, g: Int, full: Boolean = false) = """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body{margin:0;background:transparent;overflow:hidden}#p{position:absolute;inset:0;width:100%;height:100%}</style></head><body>
<div id="p"></div><script src="https://www.youtube.com/iframe_api"></script><script>
var pl=null;window.ceMute=function(m){if(pl){if(m){pl.mute()}else{pl.unMute()}}};
window.cePause=function(p){if(pl){if(p){pl.pauseVideo()}else{pl.playVideo()}}};
window.ceSeek=function(s){if(pl){pl.seekTo(Math.max(0,pl.getCurrentTime()+s),true)}};
function onYouTubeIframeAPIReady(){pl=new YT.Player('p',{host:'https://www.youtube-nocookie.com',videoId:'$videoId',
playerVars:{autoplay:1,mute:${if (full) 0 else 1},controls:0,playsinline:1,modestbranding:1,rel:0,iv_load_policy:3,disablekb:1,fs:0},
events:{onReady:function(e){${if (full) "e.target.unMute();e.target.setVolume(100)" else "e.target.mute()"};e.target.playVideo()},onStateChange:function(e){if(e.data===1)CatsEye.started($g)},onError:function(e){CatsEye.failedCode($g,(e&&e.data)|0)}}})}
setTimeout(function(){CatsEye.timeout($g)},8000)
</script></body></html>"""
}
