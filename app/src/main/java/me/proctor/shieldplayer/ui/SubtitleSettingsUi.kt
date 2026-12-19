package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
import kotlinx.coroutines.delay
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.PhoneLink
import me.proctor.shieldplayer.PhoneSignInServer
import me.proctor.shieldplayer.TrackPrefs
import me.proctor.shieldplayer.subs.SubMode
import me.proctor.shieldplayer.subs.SubStyle
import me.proctor.shieldplayer.subs.SubtitleSettings
import java.util.concurrent.CompletableFuture

private val LANGS = listOf("en", "es", "fr", "de", "it", "pt")

/** A row of choices where exactly one is on. */
@Composable
private fun Choices(label: String, options: List<String>, selected: Int, stacked: Boolean = false, onPick: (Int) -> Unit) {
    val t = theme
    val pills = @Composable {
        PillRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEachIndexed { i, o -> PillButton(if (i == selected) "✓ $o" else o, onClick = { onPick(i) }, selected = i == selected) }
        }
    }
    // Beside the preview the column is narrow: the label goes above the pills, so "✓ Medium" has the whole width
    // (living room 1.17 #1: beside a 118 dp label it had about 100 dp and lost "Medium").
    if (stacked) Column(Modifier.padding(top = 8.dp)) { TvText(label, color = t.textMuted); pills() }
    else Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
        TvText(label, color = t.textMuted, modifier = Modifier.width(118.dp))
        pills()
    }
}

/**
 * Settings > Subtitles: OpenSubtitles key and optional login (typed here or sent from the phone), languages,
 * auto-fetch, the household default, and the look, with a live preview drawn by the real subtitle view.
 */
@Composable
fun SubtitleSection(state: AppState, keyboard: KeyboardHost, onPhone: () -> Unit) {
    val t = theme
    val ctx = LocalContext.current
    val s = remember { SubtitleSettings(ctx) }
    var version by remember { mutableIntStateOf(0) } // bump to re-read settings
    @Suppress("UNUSED_EXPRESSION") version
    var key by remember { mutableStateOf("") }
    var user by remember { mutableStateOf(s.username) }
    var pass by remember { mutableStateOf("") }
    val fKey = remember { TvFieldState() }
    val fUser = remember { TvFieldState() }
    val fPass = remember { TvFieldState() }
    var style by remember { mutableStateOf(s.style) }
    fun setStyle(v: SubStyle) { style = v; s.style = v }

    SectionTitle("Subtitles", Modifier.padding(start = Dims.gutter, top = 28.dp))
    Column(Modifier.padding(start = Dims.gutter, end = Dims.gutter)) {
        TvText(
            "Missing subtitles come from OpenSubtitles.com. API key: ${s.maskedKey()}. Login: ${if (s.hasLogin) "set" else "not set (only needed if downloads are refused)"}. " +
                "Downloads today: ${s.quota.used} (about ${s.quota.remaining} left of 100).",
            color = t.textMuted, maxLines = 3, modifier = Modifier.padding(top = 6.dp),
        )
        PillRow(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 10.dp)) {
            Box(Modifier.width(300.dp)) {
                TvTextField(key, { key = it }, "New API key", fieldState = fKey, password = true, keyboard = keyboard, label = "API key",
                    onImeAction = { if (key.isNotBlank()) { s.apiKey = key; key = ""; version++; state.showToast("API key saved") } })
            }
            Box(Modifier.width(260.dp)) {
                TvTextField(user, { user = it }, "Username", fieldState = fUser, keyboard = keyboard, label = "Username",
                    onImeAction = { s.username = user; version++; fPass.editing = true })
            }
            Box(Modifier.width(240.dp)) {
                TvTextField(pass, { pass = it }, "Password", fieldState = fPass, password = true, keyboard = keyboard, imeAction = ImeAction.Done,
                    onImeAction = { if (pass.isNotEmpty()) { s.password = pass; pass = ""; version++; state.showToast("OpenSubtitles login saved") } })
            }
        }
        PillRow(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 10.dp)) {
            PillButton("Enter these on your phone", onClick = onPhone)
            PillButton(if (s.autoFetch) "✓ Fetch missing subtitles" else "Fetch missing subtitles: off", selected = s.autoFetch,
                onClick = { s.autoFetch = !s.autoFetch; version++ })
        }
        // Languages: tap to add or remove; the first one picked is the main language.
        val langs = s.languages
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
            TvText("Languages", color = t.textMuted, modifier = Modifier.width(150.dp))
            PillRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LANGS.forEach { l ->
                    val i = langs.indexOf(l)
                    PillButton(TrackPrefs.label(l, null, 0, 0) + if (i >= 0) " ${i + 1}" else "", selected = i >= 0, onClick = {
                        s.languages = if (i >= 0) (langs - l).ifEmpty { listOf("en") } else langs + l
                        version++
                    })
                }
            }
        }
        Choices("Turn on", listOf("Never", "Always", "Only foreign audio"), listOf(SubMode.OFF, SubMode.ON, SubMode.FOREIGN).indexOf(s.mode)) {
            s.mode = listOf(SubMode.OFF, SubMode.ON, SubMode.FOREIGN)[it]; version++
        }

        // The look, with a live preview beside the controls.
        Row(Modifier.padding(top = 8.dp)) {
            Column(Modifier.weight(1f)) {
                Choices("Size", SubStyle.SIZES, style.size, stacked = true) { setStyle(style.copy(size = it)) }
                Choices("Color", SubStyle.COLORS.map { it.first }, style.color, stacked = true) { setStyle(style.copy(color = it)) }
                Choices("Box", listOf("Off", "On"), if (style.box) 1 else 0, stacked = true) { setStyle(style.copy(box = it == 1)) }
                if (style.box) Choices("Box opacity", SubStyle.OPACITY, style.boxOpacity, stacked = true) { setStyle(style.copy(boxOpacity = it)) }
                Choices("Edge", SubStyle.EDGES, style.edge, stacked = true) { setStyle(style.copy(edge = it)) }
                Choices("Position", listOf("Lower", "Raised"), if (style.raised) 1 else 0, stacked = true) { setStyle(style.copy(raised = it == 1)) }
            }
            Spacer(Modifier.width(20.dp))
            SubtitlePreview(style, Modifier.padding(top = 10.dp).size(352.dp, 198.dp))
        }
    }
}

/** The real Media3 subtitle view over a stand-in picture, so the preview matches the player exactly. */
@OptIn(UnstableApi::class)
@Composable
fun SubtitlePreview(style: SubStyle, modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(14.dp)).background(Brush.linearGradient(listOf(Color(0xFF3B5B7A), Color(0xFF9FB6C8), Color(0xFF2B2F3A))))) {
        AndroidView(
            factory = { c -> SubtitleView(c) },
            // Drawn about twice the player's scale so the text can be judged in a small box.
            update = { v -> style.applyTo(v, scale = 2f); v.setCues(listOf(style.previewCue())) },
            modifier = Modifier.fillMaxSize(),
        )
        TvText("Preview", color = Color.White.copy(alpha = 0.8f), size = TvType.small, modifier = Modifier.align(Alignment.TopStart).padding(10.dp))
    }
}

/** QR for entering the OpenSubtitles details from a phone. Same one-time, LAN-only server as sign-in. */
@Composable
fun SubtitlePhoneOverlay(onDone: (String?) -> Unit) {
    val t = theme
    val ctx = LocalContext.current
    var url by remember { mutableStateOf<String?>(null) }
    var shortUrl by remember { mutableStateOf<String?>(null) }
    val close = remember { FocusRequester() }
    BackHandler { onDone(null) }
    DisposableEffect(Unit) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val srv = PhoneSignInServer(PhoneLink(), PhoneSignInServer.Kind.SUBTITLES) { f ->
            val s = SubtitleSettings(ctx)
            f["apikey"]?.let { s.apiKey = it }
            f["os_username"]?.let { s.username = it }
            f["os_password"]?.let { s.password = it }
            main.post { onDone("Subtitle settings saved from your phone") }
            CompletableFuture.completedFuture(null)
        }
        url = if (runCatching { srv.start() }.getOrDefault(false)) srv.url else null
        shortUrl = if (url != null) srv.shortUrl else null
        onDispose { srv.stop() }
    }
    LaunchedEffect(Unit) { runCatching { close.requestFocus() }; delay(5 * 60_000L); onDone(null) }
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(640.dp).trapFocus(), color = t.overlayPanel) {
            Row(Modifier.padding(28.dp), verticalAlignment = Alignment.CenterVertically) {
                url?.let { QrImage(it, Modifier.size(180.dp)) }
                Spacer(Modifier.width(24.dp))
                Column {
                    TitleText("OpenSubtitles on your phone", size = TvType.rowTitle)
                    TvText(url?.let { "Scan the code, or open:" } ?: "Needs Wi-Fi or Ethernet.", color = t.textMuted)
                    (shortUrl ?: url)?.let { androidx.tv.material3.Text(it, color = t.accent, fontSize = TvType.small, fontFamily = t.font, maxLines = 2) }
                    TvText("Home network only, one use, 5 minutes.", color = t.textMuted, size = TvType.small)
                    Spacer(Modifier.height(12.dp))
                    PillButton("Close", onClick = { onDone(null) }, modifier = Modifier.focusRequester(close))
                }
            }
        }
    }
}
