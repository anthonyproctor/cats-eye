package me.proctor.shieldplayer.ui

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.Catchup
import me.proctor.shieldplayer.DemoMode
import me.proctor.shieldplayer.Friendly
import me.proctor.shieldplayer.ResumePoint
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Vod
import me.proctor.shieldplayer.VodItem

private const val NEXT_CARD_AT_MS = 25_000L   // show "Next episode" this close to the end
private const val NEXT_COUNTDOWN_S = 10

/**
 * Movies and episodes. Key map (docs/design/spec.md): OK play/pause; Left/Right skip 10 s (held: 30 s, then
 * 60 s steps) on a scrub bar that seeks when you let go; Hold OK, Down or Menu: audio and subtitles;
 * Up: show the bar; Back: exit (position saved).
 */
@OptIn(UnstableApi::class)
@Composable
fun VodPlayerScreen(state: AppState, s: Screen.VodPlayer) {
    val t = theme
    val ctx = LocalContext.current
    val creds = state.creds ?: return
    val scope = rememberCoroutineScope()
    var item by remember { mutableStateOf(s.item) }
    var startMs by remember { mutableLongStateOf(s.startMs) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(true) }
    var buffering by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<Pair<Friendly, String>?>(null) }
    var overlayToken by remember { mutableIntStateOf(0) }
    var overlay by remember { mutableStateOf(true) }
    var scrubTarget by remember { mutableStateOf<Long?>(null) }
    var scrubToken by remember { mutableIntStateOf(0) }
    var seekStreak by remember { mutableIntStateOf(0) }
    var picker by remember { mutableStateOf(false) }
    var tracksVersion by remember { mutableIntStateOf(0) }
    var longPress by remember { mutableStateOf(false) }
    var nextCancelledFor by remember { mutableStateOf<String?>(null) }
    var retryToken by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }

    remember { androidx.media3.common.util.Log.setLogLevel(androidx.media3.common.util.Log.LOG_LEVEL_OFF); 0 }

    val player = remember {
        val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(15_000).setReadTimeoutMs(30_000)
        ExoPlayer.Builder(ctx).setMediaSourceFactory(DefaultMediaSourceFactory(ctx).setDataSourceFactory(DefaultDataSource.Factory(ctx, http))).build()
            .apply { playWhenReady = true; applyTrackDefaults(this, ctx) }
    }

    fun title(i: VodItem) = when (i) { is VodItem.Film -> i.movie.title; is VodItem.Ep -> i.show.title; is VodItem.Replay -> i.title }
    @Composable fun subtitle(i: VodItem) = when (i) {
        is VodItem.Film -> i.movie.year?.toString()
        is VodItem.Ep -> i.episodes[i.index].let { "S${it.season}:E${it.number}  ${it.title}" }
        is VodItem.Replay -> "\u21BA Replay  \u00B7  ${i.channel.name}  \u00B7  ${formatTime(i.start)} \u2013 ${formatTime(i.stop)}"
    }
    fun itemKey(i: VodItem) = when (i) { is VodItem.Film -> i.movie.id; is VodItem.Ep -> i.episodes[i.index].id; is VodItem.Replay -> i.channel.streamId }
    var queryFormTried by remember { mutableStateOf(false) }
    val next = (item as? VodItem.Ep)?.let { e -> e.episodes.getOrNull(e.index + 1) }

    fun save() {
        val pos = player.currentPosition
        val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        val now = System.currentTimeMillis()
        when (val i = item) {
            is VodItem.Film -> state.saveResume(ResumePoint('m', i.movie.id, null, pos, dur, now))
            is VodItem.Ep -> i.episodes[i.index].let { e -> state.saveResume(ResumePoint('e', e.id, i.show.id, pos, dur, now, "S${e.season}:E${e.number}")) }
            is VodItem.Replay -> {} // catch-up isn't part of Continue Watching
        }
    }

    fun playNext(): Boolean {
        val i = item as? VodItem.Ep ?: return false
        if (i.index + 1 >= i.episodes.size) return false
        save()
        item = i.copy(index = i.index + 1)
        startMs = 0
        return true
    }

    DisposableEffect(Unit) {
        val l = object : Player.Listener {
            override fun onPlaybackStateChanged(st: Int) {
                buffering = st == Player.STATE_BUFFERING
                if (st == Player.STATE_ENDED) {
                    save()
                    if (nextCancelledFor == itemKey(item) || !playNext()) state.screen = s.returnTo
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying || player.playWhenReady }
            override fun onTracksChanged(tracks: Tracks) { tracksVersion++ }
            override fun onPlayerError(e: PlaybackException) {
                val r = item as? VodItem.Replay
                if (r != null && !queryFormTried && DemoMode.vodUri(ctx, creds) == null) {
                    // Panels differ: if the path form fails, try the query form once.
                    queryFormTried = true
                    player.setMediaItem(MediaItem.fromUri(Catchup.queryUrl(creds, r.channel.streamId, r.start, r.stop, state.serverZone)), player.currentPosition)
                    player.prepare()
                    return
                }
                buffering = false
                scope.launch { error = explainPlayback(state, e, itemKey(item)) to e.errorCodeName; overlayToken++ }
            }
        }
        player.addListener(l)
        onDispose { save(); player.removeListener(l); player.release() }
    }

    LaunchedEffect(item, retryToken) {
        error = null
        queryFormTried = false
        val uri = DemoMode.vodUri(ctx, creds) ?: when (val i = item) {
            is VodItem.Film -> Vod.movieUrl(creds, i.movie.id, i.movie.ext)
            is VodItem.Ep -> i.episodes[i.index].let { e -> Vod.episodeUrl(creds, e.id, e.ext) }
            is VodItem.Replay -> Catchup.pathUrl(creds, i.channel.streamId, i.start, i.stop, state.serverZone)
        }
        player.setMediaItem(MediaItem.fromUri(uri), startMs.coerceAtLeast(0))
        player.prepare()
        player.playWhenReady = true
        overlayToken++
        if (startMs > 0 && retryToken == 0) state.showToast("Resuming from ${formatClock(startMs)}")
    }

    LaunchedEffect(Unit) {
        var n = 0
        while (true) {
            position = player.currentPosition
            duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0
            if (++n % 20 == 0) save()
            delay(500)
        }
    }
    LaunchedEffect(overlayToken) { overlay = true; delay(5000); if (player.isPlaying && scrubTarget == null) overlay = false }
    // Scrubbing seeks once you stop pressing, so holding the button doesn't rebuffer at every step.
    LaunchedEffect(scrubToken) {
        val target = scrubTarget ?: return@LaunchedEffect
        delay(650)
        player.seekTo(target)
        scrubTarget = null
        seekStreak = 0
        overlayToken++
    }
    LaunchedEffect(picker) { if (!picker) runCatching { focus.requestFocus() } }
    BackHandler(enabled = !picker) { save(); state.screen = s.returnTo }

    fun scrub(direction: Int) {
        val d = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        seekStreak++
        val step = when { seekStreak < 4 -> 10_000L; seekStreak < 10 -> 30_000L; else -> 60_000L }
        scrubTarget = ((scrubTarget ?: player.currentPosition) + direction * step).coerceIn(0, d - 1000)
        scrubToken++
        overlayToken++
    }

    val remaining = if (duration > 0) duration - position else Long.MAX_VALUE
    val showNext = next != null && error == null && remaining <= NEXT_CARD_AT_MS && nextCancelledFor != itemKey(item) && !picker

    Box(
        Modifier.fillMaxSize().background(Color.Black).focusRequester(focus).focusable().onKeyEvent { ev ->
            // The picker and the next-episode card sit inside this box: let their buttons have the D-pad.
            if (picker || showNext) return@onKeyEvent false
            val ok = ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter
            if (ev.type == KeyEventType.KeyUp) {
                if (ok) {
                    when {
                        longPress -> { longPress = false; picker = true } // opens after the key-up, never under the finger
                        error != null -> { startMs = player.currentPosition; retryToken++ }
                        else -> { player.playWhenReady = !player.playWhenReady; playing = player.playWhenReady; overlayToken++ }
                    }
                    return@onKeyEvent true
                }
                return@onKeyEvent false
            }
            when (ev.key) {
                Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { if (ev.nativeKeyEvent.repeatCount == 1) longPress = true; true }
                Key.MediaPlayPause, Key.Spacebar -> { player.playWhenReady = !player.playWhenReady; overlayToken++; true }
                Key.MediaPlay -> { player.playWhenReady = true; overlayToken++; true }
                Key.MediaPause -> { player.playWhenReady = false; overlayToken++; true }
                Key.DirectionLeft, Key.MediaRewind -> { scrub(-1); true }
                Key.DirectionRight, Key.MediaFastForward -> { scrub(+1); true }
                Key.DirectionDown, Key.Menu, Key.Captions -> { picker = true; true }
                Key.DirectionUp, Key.Info -> { overlayToken++; true }
                else -> false
            }
        }
    ) {
        AndroidView(factory = { c ->
            PlayerView(c).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                useController = false; isFocusable = false; descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                this.player = player
            }
        }, modifier = Modifier.fillMaxSize())

        if (buffering && error == null) Box(Modifier.align(Alignment.Center)) { Spinner(64.dp, Color.White) }
        error?.let { (f, code) -> PlaybackErrorCard(f, code, canZap = false, modifier = Modifier.align(Alignment.Center)) }

        AnimatedVisibility(overlay || !playing || scrubTarget != null, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().height(170.dp).background(Brush.verticalGradient(listOf(Color(0xE6000000), Color.Transparent))))
                TopInfo(title(item), subtitle(item))
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(240.dp).background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xF2000000)))))
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = Dims.gutter, end = Dims.gutter, bottom = 30.dp)) {
                    if (!playing && scrubTarget == null) TitleText("❚❚  Paused", color = Color.White, size = TvType.rowTitle)
                    Spacer(Modifier.height(14.dp))
                    ScrubBar(position, duration, scrubTarget)
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TvText(formatClock(scrubTarget ?: position), color = Color.White, weight = t.titleWeight)
                        Spacer(Modifier.weight(1f))
                        Hints("OK" to (if (playing) "Pause" else "Play"), "◀ ▶" to "Skip 10 s", "Hold OK" to "Audio & subtitles")
                        Spacer(Modifier.weight(1f))
                        TvText(if (duration > 0) "−" + formatClock(duration - (scrubTarget ?: position)) else "", color = Color.White, weight = t.titleWeight)
                    }
                }
            }
        }

        AnimatedVisibility(
            showNext, modifier = Modifier.align(Alignment.BottomEnd).padding(end = Dims.gutter, bottom = 150.dp),
            enter = fadeIn() + slideInHorizontally { it / 3 }, exit = fadeOut() + slideOutHorizontally { it / 3 },
        ) {
            if (next != null) NextEpisodeCard("S${next.season}:E${next.number}  ${next.title}",
                onPlay = { playNext() }, onCancel = { nextCancelledFor = itemKey(item); runCatching { focus.requestFocus() } })
        }

        if (picker) TrackPicker(state, player, tracksVersion) { picker = false }
        Toast(state.toast)
    }
}

/** Progress track and a thumb; while scrubbing, a bigger thumb shows where you'll land before it seeks. */
@Composable
private fun ScrubBar(position: Long, duration: Long, target: Long?) {
    val t = theme
    val shown = target ?: position
    val frac = if (duration > 0) (shown.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val playedFrac = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    BoxWithConstraints(Modifier.fillMaxWidth().height(22.dp)) {
        val w = maxWidth
        Box(Modifier.align(Alignment.CenterStart).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.25f)))
        Box(Modifier.align(Alignment.CenterStart).fillMaxWidth(playedFrac).height(6.dp).clip(RoundedCornerShape(3.dp)).background(t.accent))
        if (target != null) {
            val a = minOf(playedFrac, frac)
            val b = maxOf(playedFrac, frac)
            Box(Modifier.align(Alignment.CenterStart).offset(x = w * a).width(w * (b - a)).height(6.dp).background(Color.White.copy(alpha = 0.6f)))
        }
        val thumb = if (target != null) 22.dp else 16.dp
        Box(Modifier.align(Alignment.CenterStart).offset(x = w * frac - thumb / 2).size(thumb).clip(CircleShape).background(Color.White))
    }
}

@Composable
private fun NextEpisodeCard(label: String, onPlay: () -> Unit, onCancel: () -> Unit) {
    val t = theme
    val play = remember { FocusRequester() }
    var seconds by remember { mutableIntStateOf(NEXT_COUNTDOWN_S) }
    LaunchedEffect(Unit) {
        runCatching { play.requestFocus() }
        while (seconds > 0) { delay(1000); seconds-- }
        onPlay()
    }
    Panel(Modifier.widthIn(max = 430.dp).trapFocus(), color = t.overlayPanel) {
        Column(Modifier.padding(22.dp)) {
            TvText("NEXT EPISODE", color = t.accent, size = 18.sp, weight = t.titleWeight)
            Spacer(Modifier.height(4.dp))
            TitleText(label, size = TvType.rowTitle)
            Spacer(Modifier.height(4.dp))
            TvText("Playing in $seconds s", color = t.textMuted)
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton("▶  Play now", onClick = onPlay, primary = true, modifier = Modifier.focusRequester(play))
                PillButton("Cancel", onClick = onCancel)
            }
        }
    }
}

/** Title and clock on a dark panel so they read over any picture. */
@Composable
fun TopInfo(title: String, subtitle: String?) {
    val t = theme
    Row(Modifier.fillMaxWidth().padding(horizontal = Dims.gutter, vertical = 24.dp), verticalAlignment = Alignment.Top) {
        Panel(color = t.overlayPanel, radius = 16.dp) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                TitleText(title, color = Color.White, size = TvType.rowTitle)
                subtitle?.let { TvText(it, color = Color.White.copy(alpha = 0.85f)) }
            }
        }
        Spacer(Modifier.weight(1f))
        Panel(color = t.overlayPanel, radius = 16.dp) {
            Box(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) { ClockText(size = TvType.rowTitle, color = Color.White) }
        }
    }
}
