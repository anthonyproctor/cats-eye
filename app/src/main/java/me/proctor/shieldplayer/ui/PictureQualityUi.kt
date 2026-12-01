package me.proctor.shieldplayer.ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import kotlinx.coroutines.delay
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.DisplayModeMatcher
import me.proctor.shieldplayer.FeedGroup
import me.proctor.shieldplayer.FpsEstimator
import me.proctor.shieldplayer.FrameRates
import me.proctor.shieldplayer.PicturePrefs
import me.proctor.shieldplayer.RateMatch
import me.proctor.shieldplayer.StreamInfo

// ------------------------------------------------------------------ frame rate matching

/** One player's frame rate matching. Call [streamStarted] each time a new stream is prepared. */
class RateMatchHandle(val setting: RateMatch) {
    internal var token by mutableIntStateOf(0)
    internal var live = true
    internal val fps = FpsEstimator()
    fun streamStarted(live: Boolean) { this.live = live; fps.reset(); DisplayModeMatcher.hold(); token++ }
}

private fun android.content.Context.activity(): android.app.Activity? {
    var c: android.content.Context? = this
    while (c is android.content.ContextWrapper) { if (c is android.app.Activity) return c; c = c.baseContext }
    return null
}

/**
 * Frame rate matching for [player] (1.15). Decides once per stream, after it starts: the declared rate when the
 * stream has one, else a second of rendered frames measured. The TV goes back to its own mode when the player
 * closes (after a short grace) or the app leaves the screen (at once).
 */
@OptIn(UnstableApi::class)
@Composable
fun rememberRateMatch(state: AppState, player: ExoPlayer): RateMatchHandle {
    val ctx = LocalContext.current
    val activity = remember { ctx.activity() }
    val h = remember { RateMatchHandle(PicturePrefs.rateMatch(ctx)) }
    DisposableEffect(player) {
        // Media3 also votes through Surface.setFrameRate, which switches seamlessly on panels that can (and is
        // ignored where a switch would blank the screen, which is what the mode switch below is for).
        runCatching {
            player.videoChangeFrameRateStrategy = if (h.setting == RateMatch.OFF) C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
                else C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
        }
        val l = VideoFrameMetadataListener { presentationTimeUs, _, _, _ -> h.fps.onFrame(presentationTimeUs) }
        if (h.setting != RateMatch.OFF) player.setVideoFrameMetadataListener(l)
        onDispose {
            runCatching { player.clearVideoFrameMetadataListener(l) }
            // 1.19.1: leaving a movie or show puts the TV back at once, as part of the Back the viewer pressed, instead of
            // 2.5 s later while they browse (which read as a random black blip). Live TV keeps the grace, so a trip to the
            // guide and straight back doesn't switch twice (and live only switches when the viewer chose On).
            activity?.let { DisplayModeMatcher.restore(it, now = !h.live) }
        }
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) activity?.let { DisplayModeMatcher.restore(it, now = true) }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(h.token) {
        if (h.token == 0 || activity == null) return@LaunchedEffect
        if (!h.setting.applies(h.live)) { DisplayModeMatcher.restore(activity); return@LaunchedEffect }
        // Living room 1.17 #25: the switch came after the picture started. The stream's declared frame rate is known
        // as soon as its tracks are (before the first frame), so the mode is chosen then. Only when the stream
        // declares none does it wait for the picture and measure, and either way it switches once per stream.
        fun declared(): androidx.media3.common.Format? = player.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
            ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } } ?: player.videoFormat
        var waited = 0
        while (waited < 15_000 && declared()?.frameRate?.takeIf { it > 1f } == null && !(player.playbackState == Player.STATE_READY && player.videoFormat != null)) { delay(50); waited += 50 }
        val f = declared() ?: player.videoFormat ?: return@LaunchedEffect
        var rate = FrameRates.declared(f.frameRate)
        // A rate and whether the picture had started yet: no stream address or name, so nothing private.
        android.util.Log.i("CatsEye", "Frame rate: " + (rate?.let { "declared $it fps" } ?: "not declared, measuring") + ", before first picture: " + !h.fps.sawFrame)
        if (rate == null) {
            while (waited < 15_000 && !(player.playbackState == Player.STATE_READY && player.videoFormat != null)) { delay(250); waited += 250 }
            var w = 0
            while (h.fps.result == null && w < 4_000) { delay(100); w += 100 }
            rate = h.fps.result
        }
        android.util.Log.i("CatsEye", "Frame rate: " + (rate?.let { "$it fps" } ?: "not known (timing too uneven), no switch")) // a rate only
        rate ?: return@LaunchedEffect
        // L9: never switch the TV once the app has left the screen (the restore on ON_STOP already ran).
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return@LaunchedEffect
        val before = DisplayModeMatcher.switches
        DisplayModeMatcher.match(activity, rate, FrameRates.presumedInterlaced(h.live, f.height, rate))?.let { state.showToast(it) }
        // 1.19.1 (living room, no sound on EAC3 after a switch, live and VOD): the switch re-syncs HDMI and the sink
        // reports no passthrough for a moment. The selector re-selects when the sink reports the change
        // (catsEyeTrackSelector); as a second line, once the re-sync has settled, audio that still can't play is
        // selected again against the settled sink.
        android.util.Log.i("CatsEye", "Display mode switch: " + (if (DisplayModeMatcher.switches != before) "yes" else "no (already right, no such mode, or already applied)"))
        if (DisplayModeMatcher.switches != before) {
            delay(me.proctor.shieldplayer.HDMI_SETTLE_MS)
            if (audioProblem(player) != null) {
                android.util.Log.i("CatsEye", "Audio re-selected after a display mode switch")
                me.proctor.shieldplayer.reselectAudio(player)
            }
        }
    }
    return h
}

// ------------------------------------------------------------------ settings

/** Settings > Picture: frame rate matching and grouping duplicate feeds. */
@Composable
fun PictureQualitySection(state: AppState) {
    val t = theme
    val ctx = LocalContext.current
    var v by remember { mutableIntStateOf(0) }
    SectionTitle("Picture", Modifier.padding(start = Dims.gutter, top = 28.dp))
    // 1.16.2 (L4): read again when a toggle changes them, without rebuilding the buttons (key(v) dropped focus, so
    // the next OK landed on Update guide).
    run {
        val rm = remember(v) { PicturePrefs.rateMatch(ctx) }
        val group = remember(v) { PicturePrefs.groupFeeds(ctx) }
        TvText(
            when (rm) {
                RateMatch.OFF -> "Match frame rate is off: the TV stays at its own refresh rate."
                RateMatch.ON -> "Match frame rate is on: the TV switches to each video's rate (23.976 for films, 50 or 59.94 for TV). The screen may go dark for a moment."
                RateMatch.VOD_ONLY -> "Match frame rate is on for movies and shows only. Live TV stays at the TV's own rate."
            },
            color = t.textMuted, maxLines = 4, modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 6.dp),
        )
        PillRow(Modifier.padding(start = Dims.gutter, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            PillButton("Match frame rate: ${rm.label}", onClick = { PicturePrefs.setRateMatch(ctx, rm.next()); v++ })
            PillButton(if (group) "Duplicate feeds: one entry" else "Duplicate feeds: show all", onClick = {
                PicturePrefs.setGroupFeeds(ctx, !group); state.regroupFeeds(); v++
            })
        }
    }
}

// ------------------------------------------------------------------ best feed

/** A small 4K / FHD / HD / SD tag, shown once a feed has been measured. */
@Composable
fun QualityBadge(text: String, modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(Color.White.copy(alpha = 0.16f)).padding(horizontal = 8.dp, vertical = 2.dp)) {
        TvText(text, size = TvType.small, color = Color.White, weight = theme.titleWeight)
    }
}

/** What the picker says about one feed: "1080 at 59.94 fps · 8.1 Mbps · stalled twice". */
fun feedSummary(state: AppState, ch: Channel): String {
    val r = state.feeds.record(ch.streamId) ?: return "Not measured yet"
    val parts = ArrayList<String>()
    if (r.height > 0) parts += "${r.height}" + (if (r.fps > 0) " at ${"%.2f".format(r.fps).trimEnd('0').trimEnd('.')} fps" else "")
    if (r.codec.isNotEmpty()) parts += r.codec
    if (r.bps > 0) parts += StreamInfo.mbps(r.bps)
    parts += when (r.stalls) { 0 -> if (r.height > 0) "no stalls" else "not measured yet"; 1 -> "stalled once"; 2 -> "stalled twice"; else -> "stalled ${r.stalls} times" }
    return parts.joinToString("  ·  ")
}

/**
 * The "Feeds (3)" picker. Automatic plays the best known feed; picking one remembers it for this channel.
 * [playing] marks the feed on screen (null outside the player). [onTest] runs "Test feeds" (null hides it: 1.17 moved it to Settings > Advanced).
 */
@Composable
fun FeedPicker(state: AppState, group: FeedGroup, title: String, playing: String?, onChoose: (String?) -> Unit, onTest: (() -> Unit)?, onDismiss: () -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    BackHandler { onDismiss() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    @Suppress("UNUSED_VARIABLE") val v = state.feeds.version // recompose when a record or pick changes
    val pick = state.feeds.pick(group)
    val ranked = state.feeds.ranked(group)
    Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.CenterEnd) {
        Panel(Modifier.width(560.dp).fillMaxHeight().padding(vertical = Dims.safeTop, horizontal = Dims.gutter).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(22.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TitleText("Feeds (${group.size})", size = TvType.rowTitle)
                TvText(title, color = t.textMuted)
                PillButton((if (pick == null) "✓  " else "") + "Automatic: best known feed", selected = pick == null,
                    onClick = { onChoose(null) }, modifier = Modifier.fillMaxWidth().focusRequester(first))
                ranked.forEach { ch ->
                    val badge = state.feeds.badge(ch.streamId)
                    val mark = when { ch.streamId == pick -> "✓  "; else -> "" }
                    Column {
                        PillButton(mark + ch.name + (if (ch.streamId == playing) "  ·  Playing" else ""), selected = ch.streamId == pick,
                            onClick = { onChoose(ch.streamId) }, modifier = Modifier.fillMaxWidth(),
                            leading = badge?.let { b -> @Composable { QualityBadge(b); Spacer(Modifier.width(8.dp)) } })
                        TvText(feedSummary(state, ch), size = TvType.small, color = t.textMuted, modifier = Modifier.padding(start = 18.dp, top = 2.dp))
                    }
                }
                Spacer(Modifier.width(1.dp))
                if (onTest != null) PillButton("▶  Test feeds (a few seconds each)", onClick = onTest, modifier = Modifier.fillMaxWidth())
                TvText("Plays each feed in turn on this stream, one at a time.", size = TvType.small, color = t.textMuted, maxLines = 2)
            }
        }
    }
}

/** Shown while "Test feeds" runs. Back stops it. */
@Composable
fun FeedTestPanel(step: Int, of: Int, name: String, modifier: Modifier = Modifier) {
    Panel(modifier, color = theme.overlayPanel, radius = 14.dp) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Spinner(22.dp); Spacer(Modifier.width(10.dp))
            TvText("Testing feed $step of $of: $name  ·  Back to stop", color = Color.White)
        }
    }
}
