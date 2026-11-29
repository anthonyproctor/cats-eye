package me.proctor.shieldplayer.ui

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.proctor.shieldplayer.titleCase
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.BuildConfig
import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.DemoMode
import me.proctor.shieldplayer.Epg
import me.proctor.shieldplayer.NowNext
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Xtream
import me.proctor.shieldplayer.XtreamClient

private const val OVERLAY_MS = 5_000L

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(state: AppState, p: Screen.Player) {
    val t = theme
    val ctx = LocalContext.current
    val creds = state.creds ?: return
    // A login for this stream: leased from the hub's pool (or this device's own login without a hub).
    var playCreds by remember { mutableStateOf<me.proctor.shieldplayer.Credentials?>(null) }
    var leaseId by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) { onDispose { state.sync.release(leaseId) } }

    var channels by remember { mutableStateOf(p.channels) }
    var listTitle by remember { mutableStateOf(p.title) }
    var index by remember { mutableIntStateOf(p.index.coerceIn(0, channels.lastIndex)) }
    // Previous channel (list, index, list title). Seeded from the last channel watched in an earlier visit.
    var previous by remember {
        mutableStateOf(state.lastLive?.takeIf { it.streamId != channels.getOrNull(p.index)?.streamId }
            ?.let { Triple(listOf(it), 0, state.categoryName(it.categoryId)?.let { n -> n.titleCase() } ?: "Last channel") })
    }
    var numberBuffer by remember { mutableStateOf("") }
    var numberToken by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf<String?>(null) }
    var numberPad by remember { mutableStateOf(false) }
    val channel = channels[index]
    // Derived, so it updates when the guide or the short-EPG fallback arrives.
    val nowNext = state.guide.nowNext(channel, System.currentTimeMillis() / 1000)
    var overlayToken by remember { mutableIntStateOf(0) }
    var overlayVisible by remember { mutableStateOf(true) }
    var buffering by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<Pair<me.proctor.shieldplayer.Friendly, String?>?>(null) }
    var longPressHandled by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf(false) }
    var tracksVersion by remember { mutableIntStateOf(0) }
    var retryToken by remember { mutableIntStateOf(0) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val focus = remember { FocusRequester() }

    // Media3's own logs can include the stream URI (which holds the login). Turn them off.
    remember { androidx.media3.common.util.Log.setLogLevel(androidx.media3.common.util.Log.LOG_LEVEL_OFF); 0 }

    val player = remember {
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)
        ExoPlayer.Builder(ctx)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(ctx, http), liveCaptionExtractors()))
            .build()
            .apply { playWhenReady = true; applyTrackDefaults(this, ctx) }
    }
    var triedHls by remember { mutableStateOf(false) }
    var readyIndex by remember { mutableIntStateOf(-1) }

    DisposableEffect(Unit) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(s: Int) {
                buffering = s == Player.STATE_BUFFERING
                if (s == Player.STATE_READY) {
                    error = null
                    readyIndex = index
                }
            }

            override fun onPlayerError(e: PlaybackException) {
                val ch = channels[index]
                val demoUri = DemoMode.streamUri(ctx, playCreds ?: creds, ch.streamId)
                if (!triedHls && demoUri == null) {
                    triedHls = true
                    player.setMediaItem(MediaItem.Builder().setUri(Xtream.streamUrl(playCreds ?: creds, ch.streamId, "m3u8")).setMimeType(MimeTypes.APPLICATION_M3U8).build())
                    player.prepare()
                } else {
                    buffering = false
                    // Map the real signal (HTTP status, network, a fresh account check) to a clear message.
                    scope.launch { error = explainPlayback(state, e, ch.streamId) to e.errorCodeName; overlayToken++ }
                }
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) { tracksVersion++ }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    // Start (or switch to) the selected channel.
    LaunchedEffect(index, retryToken) {
        val ch = channels[index]
        error = null
        if (playCreds == null) {
            when (val a = withContext(kotlinx.coroutines.Dispatchers.IO) { state.sync.acquire(creds, "live") }) {
                is me.proctor.shieldplayer.sync.SyncManager.Access.Ok -> { playCreds = a.creds; leaseId = a.leaseId }
                is me.proctor.shieldplayer.sync.SyncManager.Access.Busy -> {
                    val msg = a.message
                    player.stop(); buffering = false
                    error = me.proctor.shieldplayer.Friendly(me.proctor.shieldplayer.ErrorKind.STREAM_LIMIT, msg, "Stop the other stream, or wait a moment and try again.", "Try again") to "lease"
                    overlayToken++
                    return@LaunchedEffect
                }
            }
        }
        val pc = playCreds ?: creds
        // Debug test channels rehearse "in use on another device" and "can't reach" without any network.
        if (DemoMode.simulatedPlaybackError(ch.streamId) != null) {
            player.stop()
            delay(600)
            buffering = false
            error = explainPlayback(state, null, ch.streamId) to "simulated"
            overlayToken++
            return@LaunchedEffect
        }
        buffering = true
        triedHls = false
        readyIndex = -1
        overlayToken++
        val demoUri = DemoMode.streamUri(ctx, pc, ch.streamId)
        val item = if (demoUri != null) {
            player.repeatMode = Player.REPEAT_MODE_ONE
            MediaItem.Builder().setUri(demoUri).setMimeType(MimeTypes.VIDEO_MP2T).build()
        } else {
            player.repeatMode = Player.REPEAT_MODE_OFF
            MediaItem.Builder().setUri(Xtream.streamUrl(pc, ch.streamId, "ts")).setMimeType(MimeTypes.VIDEO_MP2T).build()
        }
        player.setMediaItem(item)
        player.prepare()
        // Guide: wait a moment so fast zapping doesn't fire a request per channel.
        delay(450)
        val nowSec = System.currentTimeMillis() / 1000
        // Guide data first (XMLTV cache); otherwise the short EPG fallback fills in and this recomposes.
        state.guide.requestFallback(ch)
    }

    // Only channels actually watched (about 10 s of playback) go into Recently watched, not every zap stop.
    LaunchedEffect(readyIndex, index) {
        if (readyIndex == index) {
            delay(10_000)
            state.markWatched(channels[index])
        }
    }

    LaunchedEffect(overlayToken) {
        overlayVisible = true
        delay(OVERLAY_MS)
        overlayVisible = false
    }

    LaunchedEffect(picker, numberPad) { if (!picker && !numberPad) runCatching { focus.requestFocus() } }
    LaunchedEffect(notice) { if (notice != null) { delay(2500); notice = null } }
    DisposableEffect(Unit) { onDispose { state.lastLive = channels.getOrNull(index) } }

    BackHandler(enabled = !picker) { state.closePlayer(p.copy(channels = channels, index = index), channels[index]) }

    fun switchTo(list: List<Channel>, i: Int, title: String) {
        previous = Triple(channels, index, listTitle)
        channels = list
        listTitle = title
        index = i.coerceIn(0, list.lastIndex)
        overlayToken++
    }

    fun lastChannel() {
        val prev = previous ?: run { notice = "No previous channel yet"; return }
        switchTo(prev.first, prev.second, prev.third)
        state.showToast("Previous channel")
    }

    fun tuneNumber(n: Int) {
        val inList = channels.indexOfFirst { it.number == n }
        when {
            inList >= 0 -> if (inList != index) switchTo(channels, inList, listTitle)
            else -> {
                val found = state.channelByNumber(n)
                if (found == null) notice = "No channel $n"
                else switchTo(found.second.channels, found.second.channels.indexOf(found.first), found.second.category.name.titleCase())
            }
        }
    }

    fun zap(delta: Int) {
        if (channels.size < 2) { overlayToken++; return }
        previous = Triple(channels, index, listTitle)
        index = Math.floorMod(index + delta, channels.size)
    }

    LaunchedEffect(numberToken) {
        if (numberBuffer.isEmpty()) return@LaunchedEffect
        delay(if (numberBuffer.length >= 4) 500 else 1600)
        val n = numberBuffer.toIntOrNull()
        numberBuffer = ""
        if (n != null) tuneNumber(n)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focus)
            .focusable()
            .onKeyEvent { ev ->
                if (picker || numberPad) return@onKeyEvent false // overlays own the D-pad while open
                val isOk = ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter
                when {
                    ev.type == KeyEventType.KeyDown && (ev.key == Key.DirectionUp || ev.key == Key.ChannelUp) -> { zap(+1); true }
                    // Fire TV remote: play/pause shows the overlay (live can't pause); rewind/fast-forward zap.
                    ev.type == KeyEventType.KeyDown && ev.key == Key.MediaPlayPause -> { overlayToken++; true }
                    ev.type == KeyEventType.KeyDown && ev.key == Key.MediaFastForward -> { zap(+1); true }
                    ev.type == KeyEventType.KeyDown && ev.key == Key.MediaRewind -> { zap(-1); true }
                    ev.type == KeyEventType.KeyDown && (ev.key == Key.DirectionDown || ev.key == Key.ChannelDown) -> { zap(-1); true }
                    // Live key map (docs/design/spec.md): Up/Down zap, Left (or Guide) opens the guide,
                    // Right/Info shows the overlay, OK toggles it (or retries after an error), Hold OK or Menu: options.
                    ev.type == KeyEventType.KeyDown && (ev.key == Key.DirectionLeft || ev.key == Key.Guide) -> {
                        state.openGuide(p.copy(channels = channels, index = index, title = listTitle), channels[index].streamId); true
                    }
                    ev.type == KeyEventType.KeyDown && (ev.key == Key.Menu || ev.key == Key.Captions) -> { picker = true; true }
                    // Right (or a Last/Previous key) flips to the previous channel; Info shows the overlay.
                    ev.type == KeyEventType.KeyDown && (ev.key == Key.DirectionRight || ev.key == Key.LastChannel || ev.key == Key.MediaPrevious) -> { lastChannel(); true }
                    ev.type == KeyEventType.KeyDown && ev.key == Key.Info -> { overlayToken++; true }
                    // Number entry from remote digits: type, then it tunes after a short pause.
                    ev.type == KeyEventType.KeyDown && digitOf(ev.key) != null -> {
                        if (numberBuffer.length < 5) numberBuffer += digitOf(ev.key)
                        numberToken++
                        true
                    }
                    ev.type == KeyEventType.KeyDown && isOk -> {
                        if (ev.nativeKeyEvent.repeatCount == 1) longPressHandled = true
                        true
                    }
                    ev.type == KeyEventType.KeyUp && isOk -> {
                        when {
                            longPressHandled -> { longPressHandled = false; picker = true } // after the key-up
                            error != null -> retryToken++
                            overlayVisible -> overlayVisible = false
                            else -> overlayToken++
                        }
                        true
                    }
                    else -> false
                }
            }
    ) {
        AndroidView(
            factory = { c ->
                PlayerView(c).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    useController = false
                    isFocusable = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    subtitleView?.let { me.proctor.shieldplayer.subs.SubtitleSettings(c).style.applyTo(it) }
                    this.player = player
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (buffering && error == null) {
            Box(Modifier.align(Alignment.Center).offset(y = (-96).dp)) { Spinner(64.dp, Color.White) }
        }

        // Sits above the info panel so the two never overlap.
        error?.let { (f, code) -> PlaybackErrorCard(f, code, canZap = channels.size > 1, modifier = Modifier.align(Alignment.Center).offset(y = (-30).dp)) }

        AnimatedVisibility(
            visible = overlayVisible,
            modifier = Modifier.fillMaxSize(),
            enter = fadeIn() + slideInVertically { it / 8 },
            exit = fadeOut() + slideOutVertically { it / 8 },
        ) {
            Overlay(
                channel = channel,
                listTitle = listTitle,
                position = "${index + 1} of ${channels.size}",
                nowNext = nowNext,
                isFavorite = state.isFavorite(channel.streamId),
                canZap = channels.size > 1,
            )
        }
        if (picker) {
            val ch = channels[index]
            val extras = ArrayList<Pair<String, () -> Unit>>()
            val now = nowNext?.now
            if (ch.archiveDays > 0 && now != null) extras += "\u21BA  Start over" to { state.replay(ch, now.start, now.stop, now.title) }
            previous?.let { pr -> pr.first.getOrNull(pr.second)?.let { pc -> extras += "\u21C4  Last channel${pc.number?.let { " ($it)" } ?: ""}" to { lastChannel() } } }
            extras += "#  Channel number" to { numberPad = true }
            extras += "\u25A6  Multiview" to { state.openMultiview(channels.drop(index).take(4) + channels.take(maxOf(0, 4 - (channels.size - index))), 2) }
            extras += (if (state.isFavorite(ch.streamId)) "\u2605  Remove from Favorites" else "\u2606  Add to Favorites") to { state.toggleFavorite(ch) }
            TrackPicker(state, player, tracksVersion, extras = extras, live = true) { picker = false }
        }
        if (numberPad) {
            ChannelNumberPad(onDone = { n -> numberPad = false; tuneNumber(n) }, onDismiss = { numberPad = false })
        }
        // Typed digits, then "No channel 123" when it doesn't exist.
        if (numberBuffer.isNotEmpty() || notice != null) {
            Panel(Modifier.align(Alignment.TopEnd).padding(top = 100.dp, end = Dims.gutter), color = theme.overlayPanel, radius = 16.dp) {
                Box(Modifier.padding(horizontal = 22.dp, vertical = 12.dp)) {
                    if (numberBuffer.isNotEmpty()) TitleText(numberBuffer + "\u2009_", color = Color.White, size = TvType.hero)
                    else TvText(notice ?: "", color = Color.White, weight = theme.titleWeight)
                }
            }
        }
        Toast(state.toast)
    }
}

@Composable
private fun Overlay(channel: Channel, listTitle: String, position: String, nowNext: NowNext?, isFavorite: Boolean, canZap: Boolean) {
    val t = theme
    Box(Modifier.fillMaxSize()) {
        // Top: list name and clock on a soft scrim.
        Box(
            Modifier.fillMaxWidth().height(150.dp)
                .background(Brush.verticalGradient(listOf(Color(0xD9000000), Color(0x80000000), Color.Transparent)))
        )
        TopInfo(listTitle, position)

        // Bottom: channel info panel.
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(300.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000), Color(0xF2000000))))
        )
        Panel(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = Dims.gutter, end = Dims.gutter, bottom = 62.dp),
            color = t.overlayPanel,
        ) {
            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(176.dp, 99.dp).clip(RoundedCornerShape(t.cardRadius))) {
                    ChannelArt(channel, Modifier.fillMaxSize(), monogramSize = 36.sp())
                }
                Spacer(Modifier.width(24.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        channel.number?.let {
                            TitleText("$it", color = t.accent)
                            Spacer(Modifier.width(14.dp))
                        }
                        TitleText(channel.name, Modifier.weight(1f, fill = false))
                        if (isFavorite) {
                            Spacer(Modifier.width(12.dp))
                            TvText("★", color = t.favorite, size = TvType.screenTitle)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    GuideLines(nowNext)
                }
            }
        }
        val hint = buildString {
            if (canZap) append("▲ ▼  Change channel      ")
            append("\u25C0 Guide      \u25B6 Last channel      Hold OK  Options")
        }
        TvText(
            hint, size = TvType.small, color = Color.White.copy(alpha = 0.7f),
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 56.dp, bottom = 18.dp),
        )
    }
}

@Composable
private fun GuideLines(nn: NowNext?) {
    val t = theme
    if (nn == null) return
    nn.now?.let { now ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            TvText("Now", color = t.accent, weight = t.titleWeight, modifier = Modifier.width(64.dp))
            TvText(now.title, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(14.dp))
            TvText("${formatTime(now.start)} – ${formatTime(now.stop)}", color = t.textMuted, size = TvType.small)
        }
        val total = (now.stop - now.start).coerceAtLeast(1)
        val done = ((System.currentTimeMillis() / 1000 - now.start).toFloat() / total).coerceIn(0f, 1f)
        Box(
            Modifier.padding(start = 64.dp, top = 8.dp, bottom = 8.dp).widthIn(max = 520.dp).fillMaxWidth().height(5.dp)
                .clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.18f))
        ) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(done).clip(RoundedCornerShape(3.dp)).background(t.accent))
        }
    }
    nn.next?.let { next ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            TvText("Next", color = t.textMuted, weight = t.titleWeight, modifier = Modifier.width(64.dp))
            TvText(next.title, color = t.textMuted, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(14.dp))
            TvText(formatTime(next.start), color = t.textMuted, size = TvType.small)
        }
    }
}


private fun Int.sp() = androidx.compose.ui.unit.TextUnit(this.toFloat(), androidx.compose.ui.unit.TextUnitType.Sp)


private fun digitOf(k: Key): String? = when (k) {
    Key.Zero, Key.NumPad0 -> "0"; Key.One, Key.NumPad1 -> "1"; Key.Two, Key.NumPad2 -> "2"; Key.Three, Key.NumPad3 -> "3"
    Key.Four, Key.NumPad4 -> "4"; Key.Five, Key.NumPad5 -> "5"; Key.Six, Key.NumPad6 -> "6"; Key.Seven, Key.NumPad7 -> "7"
    Key.Eight, Key.NumPad8 -> "8"; Key.Nine, Key.NumPad9 -> "9"
    else -> null
}


/**
 * Live MPEG-TS: declare CEA-608 (CC1) and CEA-708 (service 1) caption channels carried in the video stream, so
 * Media3 decodes them as text tracks. They start off; the picker's Captions section turns them on.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun liveCaptionExtractors(): androidx.media3.extractor.DefaultExtractorsFactory =
    androidx.media3.extractor.DefaultExtractorsFactory().setTsSubtitleFormats(listOf(
        androidx.media3.common.Format.Builder().setSampleMimeType(androidx.media3.common.MimeTypes.APPLICATION_CEA608).setAccessibilityChannel(1).setLanguage("en").build(),
        androidx.media3.common.Format.Builder().setSampleMimeType(androidx.media3.common.MimeTypes.APPLICATION_CEA708).setAccessibilityChannel(1).setLanguage("en").build(),
    ))
