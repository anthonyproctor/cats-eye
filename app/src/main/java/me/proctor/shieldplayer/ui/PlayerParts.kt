@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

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
import androidx.media3.common.Tracks
import androidx.tv.material3.Surface
import androidx.media3.common.MimeTypes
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
import me.proctor.shieldplayer.AccountCheck
import me.proctor.shieldplayer.ErrorKind
import me.proctor.shieldplayer.Errors
import me.proctor.shieldplayer.LimitGrace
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

private data class TrackChoice(val label: String, val selected: Boolean, val playable: Boolean = true, val reason: String? = null, val pick: () -> Unit)

/**
 * 1.29: every audio track, named with its format and channels ("English, DTS 5.1"). Tracks this TV can't play (no
 * passthrough, no decoder, not even the software one) are listed muted with the reason and can't be picked; a track
 * the software decoder plays is an ordinary choice. The pick is remembered by language, as before.
 */
@OptIn(UnstableApi::class)
private fun audioChoices(player: Player, ctx: Context, done: (String) -> Unit): List<TrackChoice> {
    val found = ArrayList<Pair<Tracks.Group, Int>>()
    for (g in player.currentTracks.groups) if (g.type == C.TRACK_TYPE_AUDIO) for (i in 0 until g.length) found += g to i
    val rows = me.proctor.shieldplayer.AudioRows.rows(found.map { (g, i) ->
        val f = g.getTrackFormat(i)
        me.proctor.shieldplayer.AudioRows.In(f.language, f.label, f.sampleMimeType, f.channelCount, g.isTrackSupported(i), g.isTrackSelected(i))
    })
    return rows.mapIndexed { k, r ->
        val (g, i) = found[k]
        val f = g.getTrackFormat(i)
        TrackChoice(r.text, r.selected, r.playable, r.reason) {
            if (r.playable) {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                    .apply { f.language?.let { setPreferredAudioLanguage(it) } }
                    .build()
                Prefs.setTrackPrefs(ctx, TrackPrefs.normalize(f.language), null)
                done("Audio: ${r.text}")
            }
        }
    }
}

/** "Audio format not supported (EAC3)" when the stream has audio but none of it can play here (living room #6). */
fun audioProblem(player: Player): String? = me.proctor.shieldplayer.AudioFormats.unsupported(
    player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.flatMap { g -> (0 until g.length).map { g.getTrackFormat(it).sampleMimeType to g.isTrackSupported(it) } })

/**
 * 1.21 codec check: the message when the stream has video and no decoder here can play any of it, else null.
 * [allowExceeds]: true before playing (a track that only exceeds what the decoder declares still gets its chance),
 * false after a decoder error (review 1.21 B1).
 */
fun videoProblem(player: Player, allowExceeds: Boolean, live: Boolean): me.proctor.shieldplayer.Friendly? = me.proctor.shieldplayer.VideoSupport.unsupported(
    player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.flatMap { g -> (0 until g.length).map { i ->
        g.getTrackFormat(i).let { f -> me.proctor.shieldplayer.VideoSupport.Track(f.sampleMimeType, f.height, g.getTrackSupport(i)) } } },
    allowExceeds, live)

/** Subtitles off, but forced tracks (signs and foreign dialogue) in the audio's language still show. */
fun subtitlesOffKeepForced(player: Player) {
    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        .setPreferredTextLanguages()
        .setSelectUndeterminedTextLanguage(false)
        .setIgnoredTextSelectionFlags(C.SELECTION_FLAG_DEFAULT)
        .build()
}

/** Subtitles on in [language] (embedded or sideloaded, whichever exists). */
fun subtitlesOn(player: Player, language: String) {
    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        .setPreferredTextLanguage(language)
        .setIgnoredTextSelectionFlags(0)
        .build()
}

/** The track's display name: closed captions and online files say so. */
@OptIn(UnstableApi::class)
fun textTrackLabel(f: androidx.media3.common.Format, n: Int): String = when {
    f.sampleMimeType == MimeTypes.APPLICATION_CEA608 || f.codecs?.contains("608") == true -> "Closed captions (CC${f.accessibilityChannel.takeIf { it > 0 } ?: 1})"
    f.sampleMimeType == MimeTypes.APPLICATION_CEA708 || f.codecs?.contains("708") == true -> "Closed captions (708)"
    f.id?.contains("online") == true -> "Online: " + TrackPrefs.label(f.language, null, 0, n)
    (f.selectionFlags and C.SELECTION_FLAG_FORCED) != 0 -> TrackPrefs.label(f.language, f.label, 0, n) + " (forced)"
    else -> TrackPrefs.label(f.language, f.label, 0, n)
}

@OptIn(UnstableApi::class)
private fun subtitleChoices(player: Player, ctx: Context, onChoice: ((Boolean, String?) -> Unit)?, done: (String) -> Unit): List<TrackChoice> {
    var anyFull = false
    for (g in player.currentTracks.groups) if (g.type == C.TRACK_TYPE_TEXT) for (i in 0 until g.length)
        if (g.isTrackSelected(i) && (g.getTrackFormat(i).selectionFlags and C.SELECTION_FLAG_FORCED) == 0) anyFull = true
    val textOff = !anyFull || player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
    val out = ArrayList<TrackChoice>()
    out += TrackChoice("Off", textOff) {
        subtitlesOffKeepForced(player)
        Prefs.setTrackPrefs(ctx, null, TrackPrefs.OFF)
        onChoice?.invoke(false, null)
        done("Subtitles off")
    }
    // Living room #8: named by language, duplicates collapsed (SubtitleList); online and CC tracks keep their names.
    val found = ArrayList<Pair<Tracks.Group, Int>>()
    for (g in player.currentTracks.groups) if (g.type == C.TRACK_TYPE_TEXT) for (i in 0 until g.length) if (g.isTrackSupported(i)) found += g to i
    val rows = me.proctor.shieldplayer.SubtitleList.rows(found.mapIndexed { n, (g, i) ->
        val f = g.getTrackFormat(i)
        val special = textTrackLabel(f, n).takeIf { it.startsWith("Closed captions") || it.startsWith("Online: ") }
        me.proctor.shieldplayer.SubtitleList.In(f.language, f.label, (f.selectionFlags and C.SELECTION_FLAG_FORCED) != 0, special)
    })
    for (r in rows) {
        val (g, i) = found[r.index]
        run {
            val f = g.getTrackFormat(i)
            val label = r.label
            val selected = !textOff && r.members.any { k -> found[k].let { (gg, ii) -> gg.isTrackSelected(ii) } }
            out += TrackChoice(label, selected) {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setIgnoredTextSelectionFlags(0)
                    .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                    .apply { f.language?.let { setPreferredTextLanguage(it) } }
                    .build()
                Prefs.setTrackPrefs(ctx, null, TrackPrefs.normalize(f.language) ?: TrackPrefs.OFF)
                onChoice?.invoke(true, TrackPrefs.normalize(f.language))
                done("Subtitles: $label")
            }
        }
    }
    return out
}

/** The "Online subtitles" part of the picker (movies and episodes). */
class OnlineSubsUi(
    val status: String?,
    val results: List<me.proctor.shieldplayer.subs.SubResult>,
    val activeFileId: Long?,
    val onPick: (me.proctor.shieldplayer.subs.SubResult) -> Unit,
    val onSearch: (() -> Unit)?,
    /** 1.17: a search is running in the open menu ("Searching OpenSubtitles…" with a spinner). */
    val searching: Boolean = false,
    val langName: (String) -> String = { it },
    /** No results: search again in the next language (inline, the menu stays open). */
    val onOtherLanguage: (() -> Unit)? = null,
    val otherLanguageLabel: String? = null,
)

/** The in-menu online subtitle search (owner bug, 1.17: no closing the menu while work happens, no toast-only flows). */
object OnlineSubsFlow {
    const val SEARCHING = "Searching OpenSubtitles\u2026"
    const val BEST = "best match"
    fun noneFound(lang: String) = "No $lang subtitles found online."
    fun loadedToast(lang: String) = "Subtitles: $lang (OpenSubtitles)"
    /** The result line: language, release name, and "best match" for the file-hash match. */
    fun label(r: me.proctor.shieldplayer.subs.SubResult, langName: (String) -> String): String =
        listOfNotNull(langName(r.language).takeIf { r.language.isNotBlank() }, r.release.ifBlank { "Subtitle ${r.fileId}" }, BEST.takeIf { r.hashMatch }).joinToString("  \u00B7  ")
    /** The viewer's next wanted language after [tried], else a common one they haven't tried. */
    val COMMON = listOf("en", "es", "fr", "de", "it", "pt")
    fun nextLanguage(tried: String, wanted: List<String>): String {
        val all = (wanted + COMMON).distinct()
        val i = all.indexOf(tried)
        return all[(i + 1).mod(all.size)]
    }
}

/** Sync nudge for online subtitles: +/- 0.5 s, remembered per movie or show. */
class SyncUi(val offsetMs: Long, val enabled: Boolean, val onNudge: (Long) -> Unit, val onReset: () -> Unit)

fun offsetWords(ms: Long): String = when {
    ms == 0L -> "In sync (0.0 s)"
    ms > 0 -> "Later by %.1f s".format(java.util.Locale.US, ms / 1000.0)
    else -> "Earlier by %.1f s".format(java.util.Locale.US, -ms / 1000.0)
}

/**
 * Hold OK (or Menu, or Down in movies and shows): audio and subtitle tracks from Media3, plus any extra
 * actions (Favorite in live TV), online subtitles and the sync nudge for movies and shows.
 */
@Composable
fun TrackPicker(
    state: AppState,
    player: Player,
    tracksVersion: Int,
    extras: List<Pair<String, () -> Unit>> = emptyList(),
    online: OnlineSubsUi? = null,
    sync: SyncUi? = null,
    live: Boolean = false,
    onSubtitleChoice: ((Boolean, String?) -> Unit)? = null,
    /** 1.29: "Open in another player", offered when none of the audio can play here, or (1.48, [videoBad]) the picture can't. */
    onOpenElsewhere: (() -> Unit)? = null,
    videoBad: Boolean = false,
    onDismiss: () -> Unit,
) {
    val t = theme
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val first = remember { FocusRequester() }
    BackHandler { onDismiss() }
    val done: (String) -> Unit = { msg -> state.showToast(msg); onDismiss() }
    // Lists are read once per opening: a sync re-time reloads the tracks underneath, and rebuilding the list
    // then would pull focus out from under the viewer. Every choice closes the picker, so nothing goes stale.
    val audio = remember { audioChoices(player, ctx, done) }
    val subs = remember { subtitleChoices(player, ctx, onSubtitleChoice, done) }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    var firstUsed = false
    fun Modifier.firstFocus(): Modifier = if (!firstUsed) { firstUsed = true; this.focusRequester(first) } else this
    Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.CenterEnd) {
        Panel(Modifier.width(460.dp).fillMaxHeight().padding(vertical = Dims.safeTop, horizontal = Dims.gutter).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(22.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TitleText("Options", size = TvType.rowTitle)
                extras.forEachIndexed { i, (label, act) -> PillButton(label, onClick = { act(); onDismiss() }, modifier = Modifier.fillMaxWidth().firstFocus().let { if (i == 0) it.probe("picker_first") else it }) }
                SectionLabel("Audio")
                val problem = remember { audioProblem(player) }
                if (problem != null || videoBad) {
                    problem?.let { TvText(it, color = t.textMuted, maxLines = 2) }
                    if (onOpenElsewhere != null) PillButton(me.proctor.shieldplayer.ExternalPlayer.LABEL, onClick = { onDismiss(); onOpenElsewhere() },
                        modifier = Modifier.fillMaxWidth().firstFocus().probeFocus("picker_open_elsewhere"))
                }
                if (audio.isEmpty()) TvText("No audio in this stream", color = t.textMuted)
                audio.forEach { c ->
                    if (c.playable) PillButton((if (c.selected) "\u2713  " else "     ") + c.label, onClick = c.pick, selected = c.selected,
                        modifier = Modifier.fillMaxWidth().let { if (c.selected) it.firstFocus() else it })
                    // Not focusable, so the D-pad passes over it: it can't be picked.
                    else Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp).a11y("${c.label}, ${c.reason}", androidx.compose.ui.semantics.Role.Image).probe("picker_audio_muted")) {
                        TvText("     " + c.label, color = t.textMuted.copy(alpha = 0.6f), maxLines = 1)
                        c.reason?.let { TvText("     $it", color = t.textMuted.copy(alpha = 0.6f), size = TvType.small) }
                    }
                }
                SectionLabel(if (live) "Captions" else "Subtitles")
                // Living room #8: online subtitles first, so "Find online subtitles" is one Down from here.
                if (online != null) OnlineSubsSection(online)
                subs.forEach { c ->
                    PillButton((if (c.selected) "\u2713  " else "     ") + c.label, onClick = c.pick, selected = c.selected,
                        modifier = Modifier.fillMaxWidth().let { if (audio.none { a -> a.playable && a.selected } && c.selected) it.firstFocus() else it })
                }
                if (subs.size == 1) TvText(if (live) "No captions on this channel" else "No subtitles in this file", color = t.textMuted)
                if (sync != null) androidx.compose.runtime.key("sync") {
                    SectionLabel("Subtitle sync")
                    TvText(if (sync.enabled) offsetWords(sync.offsetMs) else "Sync works with online subtitles.", color = t.textMuted, size = TvType.small)
                    if (sync.enabled) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PillButton("\u2212 0.5 s", onClick = { sync.onNudge(-500) })
                        PillButton("+ 0.5 s", onClick = { sync.onNudge(500) })
                        PillButton("Reset", onClick = sync.onReset)
                    }
                }
            }
        }
    }
}

/** The online part of the menu: search in place, results with focus on the first, or "none" with another language. */
@Composable
fun OnlineSubsSection(online: OnlineSubsUi) {
    val t = theme
    val firstResult = remember { FocusRequester() }
    val otherLang = remember { FocusRequester() }
    // Results land: focus the first. None: focus "Search in another language". Never focus on nothing.
    LaunchedEffect(online.results.isNotEmpty(), online.searching) {
        if (online.searching) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        if (online.results.isNotEmpty()) runCatching { firstResult.requestFocus() }
        else if (online.onOtherLanguage != null) runCatching { otherLang.requestFocus() }
    }
    if (online.searching) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.probe("subs-searching")) {
        Spinner(22.dp); Spacer(Modifier.width(10.dp)); TvText(OnlineSubsFlow.SEARCHING, color = t.textMuted)
    }
    online.status?.let { TvText(it, color = t.textMuted, size = TvType.small, maxLines = 3, modifier = Modifier.probe("subs-status")) }
    // Kept (disabled look) while searching so focus has somewhere to sit until the results take it.
    if (online.onSearch != null || online.searching) PillButton("Find online subtitles", onClick = { online.onSearch?.invoke() }, modifier = Modifier.fillMaxWidth().probeFocus("subs-find"))
    if (!online.searching && online.results.isEmpty()) online.onOtherLanguage?.let { go ->
        PillButton(online.otherLanguageLabel ?: "Search in another language", onClick = go, modifier = Modifier.fillMaxWidth().focusRequester(otherLang).probeFocus("subs-other"))
    }
    online.results.forEachIndexed { i, r ->
        val on = r.fileId == online.activeFileId
        val tags = listOfNotNull(
            if (r.trusted) "trusted" else null,
            "%,d downloads".format(r.downloads), if (r.hearingImpaired) "SDH" else null,
        ).joinToString(" \u00B7 ")
        val line = OnlineSubsFlow.label(r, online.langName)
        Surface(
            onClick = { online.onPick(r) },
            modifier = Modifier.a11y("Subtitles: $line, $tags").fillMaxWidth().let { if (i == 0) it.focusRequester(firstResult).probeFocus("subs-result-0") else it },
            shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(androidx.compose.foundation.shape.RoundedCornerShape(16.dp)),
            colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
                containerColor = if (on) t.tileFocused else t.tile, contentColor = t.text,
                focusedContainerColor = t.text, focusedContentColor = t.backgroundSolid,
            ),
            scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1.03f),
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                androidx.tv.material3.Text((if (on) "\u2713  " else "${i + 1}.  ") + line,
                    fontSize = TvType.small, fontFamily = t.font, fontWeight = t.titleWeight, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                androidx.tv.material3.Text(tags, fontSize = TvType.debug, fontFamily = t.font, maxLines = 1)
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
 * Turns a playback failure into a message. A 4xx refusal triggers a fresh account check so "may be in use on another
 * device" is only said when the account really is at its connection limit. 1.34.2: when this TV's own stream was open
 * or failed moments ago, the provider is probably still counting it, so [onWaiting] shows "Reconnecting…" while
 * [LimitGrace] waits and checks again; null means the account has room now and the caller should try playing again.
 * Every refusal is logged (error name, HTTP status, account check; never a URL or login). Leaving the player cancels.
 */
@OptIn(UnstableApi::class)
suspend fun explainPlayback(state: AppState, e: PlaybackException?, streamId: String, wasOpen: Boolean = false,
                            onWaiting: (Boolean) -> Unit = {}): Friendly? {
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
    val tried = status != null && status in 400..499 && creds != null && !DemoMode.isDemo(creds.server)
    suspend fun check(): AccountCheck? = if (tried && creds != null) withContext(Dispatchers.IO) { XtreamClient(creds).accountCheck() } else null
    val name = e?.errorCodeName ?: "no player error"
    val range = me.proctor.shieldplayer.RangeRefused.of(e)?.words()
    var chk = check()
    var kind = Errors.forPlayback(status, network, chk)
    me.proctor.shieldplayer.ProblemLog.add(me.proctor.shieldplayer.ProblemLog.Kind.PLAYER, Errors.playbackLog(name, status, tried, chk, range))
    try {
        while (true) {
            val wait = LimitGrace.shared.nextWait(kind, System.currentTimeMillis(), wasOpen) ?: break
            onWaiting(true)
            kotlinx.coroutines.delay(wait)
            chk = check()
            kind = Errors.forPlayback(status, network, chk)
            me.proctor.shieldplayer.ProblemLog.add(me.proctor.shieldplayer.ProblemLog.Kind.PLAYER,
                Errors.playbackLog(name, status, tried, chk, range) + " (checked again after ${wait / 1000} s)")
            if (kind != ErrorKind.STREAM_LIMIT) return null
        }
    } finally { onWaiting(false) }
    return Errors.friendly(kind)
}

/** 1.48: first in Options while OK on the error card opens another player. */
const val TRY_AGAIN = "\u21BB  Try again"

/** The error card in both players: what happened, what to do, and OK to try again. */
@Composable
fun PlaybackErrorCard(f: Friendly, debugCode: String?, canZap: Boolean, modifier: Modifier = Modifier, /** 1.48: OK hands it to another player ([ExternalPlayer.takers]). */ elsewhere: Boolean = false) {
    val t = theme
    Panel(modifier.widthIn(max = 660.dp), color = t.overlayPanel) {
        Column(Modifier.padding(horizontal = 34.dp, vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            TitleText(f.title, size = TvType.rowTitle)
            Spacer(Modifier.height(8.dp))
            TvText(f.body, color = t.textMuted, maxLines = 3)
            // 1.48: said in words, since OK usually tries again; that's under Hold OK here ([TRY_AGAIN]).
            if (elsewhere) TvText("Press OK to open it in another player on this TV. Hold OK to try again here.", maxLines = 2, modifier = Modifier.padding(top = 8.dp).probe("error_elsewhere"))
            Spacer(Modifier.height(16.dp))
            if (elsewhere) Hints("OK" to "Another player", "Hold OK" to f.retry, "Back" to "Exit", always = true)
            else if (canZap) Hints("OK" to f.retry, "▲▼" to "Other channel", "Back" to "Exit", always = true)
            else Hints("OK" to f.retry, "Back" to "Exit", always = true)
            if (BuildConfig.DEBUG && debugCode != null) {
                Spacer(Modifier.height(10.dp))
                TvText("debug: $debugCode", color = t.textMuted.copy(alpha = 0.7f), size = TvType.debug)
            }
        }
    }
}


/**
 * 1.29: "Audio format not supported (DTS)" with the way out beside it. Shown once per format when none of the audio can
 * play here, even with the software decoder. [onOpen] null (a local or demo stream): the message alone. OK on "Keep
 * watching" or Back closes it and the picture plays on.
 */
@Composable
fun AudioProblemCard(message: String, onOpen: (() -> Unit)?, onDismiss: () -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    BackHandler { onDismiss() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Box(Modifier.fillMaxSize().padding(top = Dims.safeTop), contentAlignment = Alignment.TopCenter) {
        Panel(Modifier.widthIn(max = 660.dp).trapFocus().probe("audio_problem_card"), color = t.overlayPanel) {
            Column(Modifier.padding(horizontal = 30.dp, vertical = 22.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TitleText(message, size = TvType.rowTitle)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (onOpen != null) PillButton(me.proctor.shieldplayer.ExternalPlayer.LABEL, primary = true, onClick = { onDismiss(); onOpen() },
                        modifier = Modifier.focusRequester(first).probeFocus("audio_open_elsewhere"))
                    PillButton("Keep watching", onClick = onDismiss, modifier = if (onOpen == null) Modifier.focusRequester(first) else Modifier)
                }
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

/** Player menu tools shared by both players: picture mode, audio delay, sleep timer, report a problem. */
fun playerToolExtras(
    state: AppState, ctx: android.content.Context, pictureKey: String,
    pictureMode: Int, setPicture: (Int) -> Unit, audioDelay: Int, setDelay: (Int) -> Unit, episode: Boolean,
): List<Pair<String, () -> Unit>> {
    val ps = me.proctor.shieldplayer.PictureSound
    val next = (pictureMode + 1) % ps.MODES.size
    val sleepLabel = when {
        state.sleepAtEpisodeEnd -> "End of episode"
        state.sleepAt != null -> "${me.proctor.shieldplayer.SleepTimer.minutesLeft(state.sleepAt!!, System.currentTimeMillis())} min left"
        else -> "Off"
    }
    return listOf(
        "▣  Picture: ${ps.MODES[pictureMode]} (next: ${ps.MODES[next]})" to { ps.setMode(ctx, pictureKey, next); setPicture(next); state.showToast("Picture: ${ps.MODES[next]}") },
        "♪  Audio later +50 ms (now ${audioDelay} ms)" to { val v = (audioDelay + 50).coerceAtMost(500); ps.setDelay(ctx, v); setDelay(v); state.showToast("Audio delay: $v ms") },
        "♪  Audio sooner −50 ms" to { val v = (audioDelay - 50).coerceAtLeast(0); ps.setDelay(ctx, v); setDelay(v); state.showToast("Audio delay: $v ms") },
        "☾  Sleep timer: $sleepLabel" to {
            // Cycle: off, 15, 30, 60, 90, end of episode (movies and episodes), off.
            when (val n = me.proctor.shieldplayer.SleepTimer.next(state.sleepAt, state.sleepAtEpisodeEnd, episode, System.currentTimeMillis())) {
                null -> state.setSleep(null)
                me.proctor.shieldplayer.SleepTimer.EPISODE_END -> state.sleepAtEnd()
                else -> state.setSleep(n)
            }
        },
        "⚑  Report a problem" to { state.reportProblem("player") },
    )
}


/**
 * 1.17: a player submenu (Picture & sound, Channel tools). A label written "Name: value" shows the value on a
 * second line, so nothing is cut off (UX review #6).
 */
@Composable
fun OptionsSubMenu(title: String, items: List<Pair<String, () -> Unit>>, dim: Color = Color(0x99000000), onDismiss: () -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    BackHandler { onDismiss() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    // 1.36: a label starting with MENU_HEADER is a section header (not focusable); focus starts on the first item.
    val firstItem = items.indexOfFirst { !it.first.startsWith(MENU_HEADER) }
    Box(Modifier.fillMaxSize().background(dim), contentAlignment = Alignment.CenterEnd) {
        Panel(Modifier.width(460.dp).fillMaxHeight().padding(vertical = Dims.safeTop, horizontal = Dims.gutter).trapFocus().probe("options_panel"), color = t.overlayPanel.copy(alpha = 1f)) { // re-review N7: opaque
            Column(Modifier.padding(22.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TitleText(title, size = TvType.rowTitle)
                items.forEachIndexed { i, (label, act) ->
                    if (label.startsWith(MENU_HEADER)) {
                        TvText(label.removePrefix(MENU_HEADER), Modifier.padding(top = 8.dp, start = 4.dp), color = t.textMuted, weight = t.titleWeight)
                        return@forEachIndexed
                    }
                    val (name, value) = splitLabel(label)
                    Surface(onClick = { act(); onDismiss() }, modifier = Modifier.fillMaxWidth().a11y(label.trimEnd(LABEL_SPLIT[0]).replace(LABEL_SPLIT, ", ")).probeFocus("option:$label").let { if (i == firstItem) it.focusRequester(first) else it },
                        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(androidx.compose.foundation.shape.RoundedCornerShape(16.dp)),
                        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(containerColor = t.tile, contentColor = t.text, focusedContainerColor = t.text, focusedContentColor = t.backgroundSolid),
                        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1.03f)) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            androidx.tv.material3.Text(name, fontSize = TvType.body, fontWeight = t.titleWeight, fontFamily = t.font, maxLines = 1)
                            if (value != null) androidx.tv.material3.Text(value, fontSize = TvType.meta, fontFamily = t.font, maxLines = 2,
                                color = androidx.tv.material3.LocalContentColor.current.copy(alpha = 0.75f))
                        }
                    }
                }
            }
        }
    }
}

/** 1.51: splits a label right here, for names with colons of their own ("Final: Hibernian v Rangers: SPORTS 2" read "Final"). */
const val LABEL_SPLIT = "\u0002"
/** 1.36: marks a section header in [OptionsSubMenu]'s items. */
const val MENU_HEADER = "\u0001"
/** 1.36 design pass: multiview's menus dim the two games behind them to 70%. */
val MULTIVIEW_DIM = Color(0xB3000000)

/** "Buffer for this channel: Normal (OK for Fast start)" -> ("Buffer for this channel", "Normal (OK for Fast start)"). */
fun splitLabel(label: String): Pair<String, String?> {
    if (LABEL_SPLIT in label) return label.substringBefore(LABEL_SPLIT) to label.substringAfter(LABEL_SPLIT).ifEmpty { null }
    val i = label.indexOf(": ")
    return if (i in 1 until label.length - 2) label.substring(0, i) to label.substring(i + 2) else label to null
}
