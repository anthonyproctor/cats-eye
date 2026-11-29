package me.proctor.shieldplayer.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.ImgSpec
import me.proctor.shieldplayer.Tmdb
import me.proctor.shieldplayer.rememberImage

/** TMDB details for a detail page, loaded once per title (cached on disk by Tmdb). Null with no key. */
@Composable
fun rememberTmdb(tv: Boolean, tmdbId: String?, title: String, year: Int?, ready: Boolean = true): Tmdb.Details? {
    val ctx = LocalContext.current
    val d by produceState<Tmdb.Details?>(null, tmdbId, title, ready) {
        if (!ready) return@produceState
        value = withContext(Dispatchers.IO) { runCatching { if (tv) Tmdb.show(ctx, tmdbId, title, year) else Tmdb.movie(ctx, tmdbId, title, year) }.getOrNull() }
    }
    return d
}

/** A darkened average of the backdrop, for color-matched detail pages. */
fun tintOf(img: ImageBitmap?): Color? {
    val b = img?.asAndroidBitmap() ?: return null
    return runCatching {
        val small = android.graphics.Bitmap.createScaledBitmap(b.copy(android.graphics.Bitmap.Config.ARGB_8888, false), 8, 8, true)
        var r = 0L; var g = 0L; var bl = 0L
        for (x in 0 until 8) for (y in 0 until 8) { val p = small.getPixel(x, y); r += (p shr 16) and 255; g += (p shr 8) and 255; bl += p and 255 }
        // Keep the hue, pull it dark enough for white text.
        val hsv = FloatArray(3); android.graphics.Color.RGBToHSV((r / 64).toInt(), (g / 64).toInt(), (bl / 64).toInt(), hsv)
        hsv[1] = (hsv[1] * 1.1f).coerceAtMost(0.75f); hsv[2] = 0.2f
        Color(android.graphics.Color.HSVToColor(hsv))
    }.getOrNull()
}

/** Full-bleed backdrop with a slow Ken Burns drift (off in Light mode) and scrims in the page's tint. */
@Composable
fun HeroBackdrop(url: String?, fallback: String?, light: Boolean, onTint: (Color?) -> Unit = {}) {
    val t = theme
    val back = rememberImage(url, if (light) ImgSpec.BACKDROP else ImgSpec.HERO) ?: rememberImage(fallback, ImgSpec.BACKDROP)
    val tint = remember(back) { tintOf(back) }
    LaunchedEffect(tint) { onTint(tint) }
    val base = tint ?: t.backgroundSolid
    Box(Modifier.fillMaxSize().background(base)) {
        if (back != null) {
            val drift = if (light) null else rememberInfiniteTransition(label = "kenburns").animateFloat(0f, 1f,
                infiniteRepeatable(tween(26_000, easing = LinearEasing), RepeatMode.Reverse), label = "drift")
            Image(back, null, contentScale = ContentScale.Crop, alignment = Alignment.TopEnd, modifier = Modifier.fillMaxSize().graphicsLayer {
                val k = drift?.value ?: 0f
                scaleX = 1.04f + 0.07f * k; scaleY = scaleX
                translationX = -size.width * 0.02f * k; translationY = size.height * 0.012f * k
            })
        }
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to base.copy(alpha = 0.97f), 0.42f to base.copy(alpha = 0.8f), 0.8f to base.copy(alpha = 0.15f), 1f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to base)))
    }
}

/** The title's clear logo over the art, falling back to the title as text. */
@Composable
fun TitleOrLogo(logo: String?, text: @Composable () -> Unit) {
    val img = rememberImage(logo, ImgSpec.CLEARLOGO)
    if (img != null) Image(img, null, contentScale = ContentScale.Fit, alignment = Alignment.CenterStart,
        modifier = Modifier.widthIn(max = 440.dp).heightIn(max = 120.dp).height(110.dp))
    else text()
}

/** Small outlined badges: content rating, year, runtime, 4K / HDR. */
@Composable
fun Badges(items: List<String>) {
    val t = theme
    if (items.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        items.forEach { b ->
            Box(Modifier.clip(RoundedCornerShape(5.dp)).background(Color.White.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 2.dp)) {
                Text(b, color = Color.White, fontSize = 15.sp, fontFamily = t.font, fontWeight = t.titleWeight)
            }
        }
    }
}

/** Badges from what we know: TMDB rating and runtime, the provider's year, and 4K/HDR from the title or category. */
fun badgesFor(d: Tmdb.Details?, year: Int?, runtimeSec: Int?, vararg names: String?): List<String> {
    val text = names.filterNotNull().joinToString(" ")
    return listOfNotNull(
        d?.rating,
        (year ?: d?.year)?.toString(),
        (d?.runtimeMin ?: runtimeSec?.div(60))?.takeIf { it > 0 }?.let { m -> if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m" },
        if (Regex("""(?i)\b(4k|uhd|2160p)\b""").containsMatchIn(text)) "4K" else null,
        if (Regex("""(?i)\b(hdr|hdr10|dolby vision|dv)\b""").containsMatchIn(text)) "HDR" else null,
    )
}

/** Cast with headshots (initials when TMDB has no photo). */
@Composable
fun CastRow(cast: List<Tmdb.Person>, modifier: Modifier = Modifier) {
    val t = theme
    if (cast.isEmpty()) return
    LazyRow(modifier, contentPadding = PaddingValues(end = 120.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        items(cast.size) { i ->
            val p = cast[i]
            Column(Modifier.width(92.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val img = rememberImage(Tmdb.face(p.photo), ImgSpec.POSTER)
                Box(Modifier.size(64.dp).clip(CircleShape).background(t.tile), contentAlignment = Alignment.Center) {
                    if (img != null) Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    else Text(p.name.split(' ').mapNotNull { it.firstOrNull() }.take(2).joinToString(""), color = t.textMuted, fontSize = 20.sp)
                }
                Spacer(Modifier.height(4.dp))
                Text(p.name, color = t.text, fontSize = 13.sp, fontFamily = t.font, maxLines = 1)
                p.role?.let { Text(it, color = t.textMuted, fontSize = 12.sp, fontFamily = t.font, maxLines = 1) }
            }
        }
    }
}

/** TMDB attribution, required wherever TMDB data is shown in About. */
const val TMDB_NOTICE = "This product uses the TMDB API but is not endorsed or certified by TMDB."

// ---------------------------------------------------------------- trailers

object TrailerLauncher {
    /** The YouTube app (vnd.youtube:) if one handles it, else any app that opens the watch link. Null: hide the button. */
    fun intentFor(ctx: Context, id: String): Intent? {
        val app = Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:$id"))
        val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$id"))
        return listOf(app, web).firstOrNull { handles(ctx, it) }
    }

    @Suppress("DEPRECATION")
    private fun handles(ctx: Context, i: Intent) = runCatching { ctx.packageManager.queryIntentActivities(i, 0).isNotEmpty() }.getOrDefault(false)

    fun isFireTv(ctx: Context) = Build.MANUFACTURER.equals("Amazon", true) || ctx.packageManager.hasSystemFeature("amazon.hardware.fire_tv")
}

/**
 * Hover preview settings. OFF by default: on the test emulator the WebView's GPU process aborted and took the app
 * down, so it's opt-in until it's proven on the Shield. Never in Light mode or on Fire TV. If the app dies while a
 * preview is starting, previews switch themselves off on the next launch.
 */
object TrailerPreviews {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("trailers", Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = sp(ctx).getBoolean("preview", false)
    fun setEnabled(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("preview", v).putBoolean("starting", false).apply()
    fun allowed(ctx: Context, light: Boolean) = enabled(ctx) && !light && !TrailerLauncher.isFireTv(ctx)
    fun starting(ctx: Context, v: Boolean) { sp(ctx).edit().putBoolean("starting", v).commit() }
    /** Called at launch: true when the last preview crashed the app (previews are then turned off). */
    fun recoverFromCrash(ctx: Context): Boolean {
        if (!sp(ctx).getBoolean("starting", false)) return false
        sp(ctx).edit().putBoolean("starting", false).putBoolean("preview", false).commit(); return true
    }
}

/**
 * Experiment: a muted trailer in the hero area after [delayMs] of focus, through YouTube's own IFrame embed
 * (youtube-nocookie.com, autoplay, muted, no controls). Embed only: nothing is extracted or downloaded.
 * Stops (and the WebView is destroyed) as soon as focus moves. Calls [onFailed] if the embed can't play.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TrailerPreview(videoId0: String, modifier: Modifier = Modifier, delayMs: Long = 2000, onStarted: () -> Unit = {}, onFailed: () -> Unit = {}) {
    // Only a bare 11-character YouTube id ever reaches the page's script.
    val videoId = me.proctor.shieldplayer.Trailers.youtubeId(videoId0)?.takeIf { it == videoId0.trim() } ?: return
    var show by remember(videoId) { mutableStateOf(false) }
    var playing by remember(videoId) { mutableStateOf(false) }
    val ctx = LocalContext.current
    LaunchedEffect(videoId) { show = false; playing = false; delay(delayMs); show = true }
    if (!show) return
    val html = """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body{margin:0;background:transparent;overflow:hidden}#p{position:absolute;inset:0;width:100%;height:100%}</style></head><body>
<div id="p"></div><script src="https://www.youtube.com/iframe_api"></script><script>
function onYouTubeIframeAPIReady(){new YT.Player('p',{host:'https://www.youtube-nocookie.com',videoId:'$videoId',
playerVars:{autoplay:1,mute:1,controls:0,playsinline:1,modestbranding:1,rel:0,iv_load_policy:3,disablekb:1,fs:0},
events:{onReady:function(e){e.target.mute();e.target.playVideo()},onStateChange:function(e){if(e.data===1)CatsEye.started()},onError:function(){CatsEye.failed()}}})}
setTimeout(function(){CatsEye.timeout()},8000)
</script></body></html>"""
    // Bridge calls arrive on a WebView thread: hop to the main thread before touching Compose state.
    val main = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    val bridge = remember(videoId) {
        object {
            @android.webkit.JavascriptInterface fun started() { main.post { playing = true; TrailerPreviews.starting(ctx, false); onStarted() } }
            @android.webkit.JavascriptInterface fun failed() { main.post { onFailed() } }
            @android.webkit.JavascriptInterface fun timeout() { main.post { if (!playing) onFailed() } }
        }
    }
    var view by remember { mutableStateOf<android.webkit.WebView?>(null) }
    DisposableEffect(videoId) {
        TrailerPreviews.starting(ctx, true)
        onDispose { TrailerPreviews.starting(ctx, false); view?.apply { stopLoading(); loadUrl("about:blank"); destroy() }; view = null }
    }
    AndroidView(factory = { c ->
        android.webkit.WebView(c).apply {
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
                override fun shouldOverrideUrlLoading(v: android.webkit.WebView?, r: android.webkit.WebResourceRequest?) = r?.isForMainFrame != false
            }
            addJavascriptInterface(bridge, "CatsEye")
            loadDataWithBaseURL("https://www.youtube-nocookie.com", html, "text/html", "utf-8", null)
            view = this
        }
    }, modifier = modifier.graphicsLayer { alpha = if (playing) 1f else 0f })
}

@Suppress("unused") private val keepDp: Dp = 0.dp
