package me.proctor.shieldplayer.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.BuildConfig
import me.proctor.shieldplayer.DemoMode
import me.proctor.shieldplayer.Errors
import me.proctor.shieldplayer.Friendly
import me.proctor.shieldplayer.Prefs
import me.proctor.shieldplayer.TrackPrefs
import me.proctor.shieldplayer.XtreamClient

// ---------------------------------------------------------------- tracks

/** Before playback: English audio and subtitles off, unless the viewer picked something else last time. */
fun applyTrackDefaults(player: Player, ctx: Context) {
    val d = TrackPrefs.defaults(Prefs.audioLanguage(ctx), Prefs.subtitleLanguage(ctx))
    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
        .setPreferredAudioLanguage(d.audioLanguage)
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, d.subtitlesOff)
        .apply { d.subtitleLanguage?.let { setPreferredTextLanguage(it) } }
        .build()
}

private data class TrackChoice(val label: String, val selected: Boolean, val pick: () -> Unit)

@OptIn(UnstableApi::class)
private fun audioChoices(player: Player, ctx: Context, done: (String) -> Unit): List<TrackChoice> {
    val out = ArrayList<TrackChoice>()
    var n = 0
    for (g in player.currentTracks.groups) {
        if (g.type != C.TRACK_TYPE_AUDIO) continue
        for (i in 0 until g.length) {
            if (!g.isTrackSupported(i)) continue
            val f = g.getTrackFormat(i)
            val label = TrackPrefs.label(f.language, f.label, f.channelCount, n++)
            out += TrackChoice(label, g.isTrackSelected(i)) {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                    .apply { f.language?.let { setPreferredAudioLanguage(it) } }
                    .build()
                Prefs.setTrackPrefs(ctx, TrackPrefs.normalize(f.language), null)
                done("Audio: $label")
            }
        }
    }
    return out
}

@OptIn(UnstableApi::class)
private fun subtitleChoices(player: Player, ctx: Context, done: (String) -> Unit): List<TrackChoice> {
    val textOff = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
    val out = ArrayList<TrackChoice>()
    out += TrackChoice("Off", textOff) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        Prefs.setTrackPrefs(ctx, null, TrackPrefs.OFF)
        done("Subtitles off")
    }
    var n = 0
    for (g in player.currentTracks.groups) {
        if (g.type != C.TRACK_TYPE_TEXT) continue
        for (i in 0 until g.length) {
            if (!g.isTrackSupported(i)) continue
            val f = g.getTrackFormat(i)
            val label = TrackPrefs.label(f.language, f.label, 0, n++)
            out += TrackChoice(label, !textOff && g.isTrackSelected(i)) {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                    .apply { f.language?.let { setPreferredTextLanguage(it) } }
                    .build()
                Prefs.setTrackPrefs(ctx, null, TrackPrefs.normalize(f.language) ?: TrackPrefs.OFF)
                done("Subtitles: $label")
            }
        }
    }
    return out
}

/**
 * Hold OK (or Menu, or Down in movies and shows): audio and subtitle tracks from Media3, plus any extra
 * actions (Favorite in live TV). The pick is remembered by language for the next title.
 */
@Composable
fun TrackPicker(
    state: AppState,
    player: Player,
    tracksVersion: Int,
    extras: List<Pair<String, () -> Unit>> = emptyList(),
    onDismiss: () -> Unit,
) {
    val t = theme
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val first = remember { FocusRequester() }
    BackHandler { onDismiss() }
    val done: (String) -> Unit = { msg -> state.showToast(msg); onDismiss() }
    val audio = remember(tracksVersion) { audioChoices(player, ctx, done) }
    val subs = remember(tracksVersion) { subtitleChoices(player, ctx, done) }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    var firstUsed = false
    fun Modifier.firstFocus(): Modifier = if (!firstUsed) { firstUsed = true; this.focusRequester(first) } else this
    Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.CenterEnd) {
        Panel(Modifier.width(400.dp).fillMaxHeight().padding(vertical = Dims.safeTop, horizontal = Dims.gutter).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(22.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TitleText("Options", size = TvType.rowTitle)
                extras.forEach { (label, act) -> PillButton(label, onClick = { act(); onDismiss() }, modifier = Modifier.fillMaxWidth().firstFocus()) }
                SectionLabel("Audio")
                if (audio.isEmpty()) TvText("Only one audio track", color = t.textMuted)
                audio.forEach { c ->
                    PillButton((if (c.selected) "✓  " else "     ") + c.label, onClick = c.pick, selected = c.selected,
                        modifier = Modifier.fillMaxWidth().let { if (c.selected) it.firstFocus() else it })
                }
                SectionLabel("Subtitles")
                subs.forEach { c ->
                    PillButton((if (c.selected) "✓  " else "     ") + c.label, onClick = c.pick, selected = c.selected,
                        modifier = Modifier.fillMaxWidth().let { if (audio.isEmpty() && c.selected) it.firstFocus() else it })
                }
                if (subs.size == 1) TvText("No subtitles in this stream", color = t.textMuted)
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Spacer(Modifier.height(6.dp))
    TvText(text.uppercase(), color = theme.accent, size = TvType.small, weight = theme.titleWeight)
}

// ---------------------------------------------------------------- errors

/**
 * Turns a playback failure into a message. A 4xx refusal triggers one fresh account check so "may be in use
 * on another device" is only said when the account really is at its connection limit (or the check fails).
 */
@OptIn(UnstableApi::class)
suspend fun explainPlayback(state: AppState, e: PlaybackException?, streamId: String): Friendly {
    DemoMode.simulatedPlaybackError(streamId)?.let { (code, net, check) -> return Errors.friendly(Errors.forPlayback(code, net, check)) }
    var cause: Throwable? = e?.cause
    var status: Int? = null
    while (cause != null && status == null) {
        status = (cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        cause = cause.cause
    }
    val network = e?.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        e?.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
    val creds = state.creds
    val check = if (status != null && status in 400..499 && creds != null && !DemoMode.isDemo(creds.server)) {
        withContext(Dispatchers.IO) { XtreamClient(creds).accountCheck() }
    } else null
    return Errors.friendly(Errors.forPlayback(status, network, check))
}

/** The error card in both players: what happened, what to do, and OK to try again. */
@Composable
fun PlaybackErrorCard(f: Friendly, debugCode: String?, canZap: Boolean, modifier: Modifier = Modifier) {
    val t = theme
    Panel(modifier.widthIn(max = 660.dp), color = t.overlayPanel) {
        Column(Modifier.padding(horizontal = 34.dp, vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            TitleText(f.title, size = TvType.rowTitle)
            Spacer(Modifier.height(8.dp))
            TvText(f.body, color = t.textMuted, maxLines = 3)
            Spacer(Modifier.height(16.dp))
            if (canZap) Hints("OK" to f.retry, "▲▼" to "Other channel", "Back" to "Exit")
            else Hints("OK" to f.retry, "Back" to "Exit")
            if (BuildConfig.DEBUG && debugCode != null) {
                Spacer(Modifier.height(10.dp))
                TvText("debug: $debugCode", color = t.textMuted.copy(alpha = 0.7f), size = TvType.debug)
            }
        }
    }
}


/** On-screen number pad (the Shield remote has no digits): type a channel number, Go tunes it. */
@Composable
fun ChannelNumberPad(onDone: (Int) -> Unit, onDismiss: () -> Unit) {
    val t = theme
    var digits by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    BackHandler { onDismiss() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(420.dp).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(26.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                TitleText("Channel number", size = TvType.rowTitle)
                Spacer(Modifier.height(10.dp))
                TitleText(digits.ifEmpty { "–" }, size = TvType.hero)
                Spacer(Modifier.height(12.dp))
                val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "Go")
                keys.chunked(3).forEachIndexed { r, rowKeys ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                        rowKeys.forEachIndexed { c, k ->
                            PillButton(k, primary = k == "Go", onClick = {
                                when (k) {
                                    "⌫" -> digits = digits.dropLast(1)
                                    "Go" -> digits.toIntOrNull()?.let(onDone)
                                    else -> if (digits.length < 5) digits += k
                                }
                            }, modifier = Modifier.width(88.dp).let { if (r == 0 && c == 0) it.focusRequester(first) else it })
                        }
                    }
                }
            }
        }
    }
}
