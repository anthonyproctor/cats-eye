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
    // Ten minutes on a team game counts as watching it (lets Your Teams appear on game days for this profile).
    LaunchedEffect(channel.streamId) { kotlinx.coroutines.delay(10 * 60_000L); state.noteLiveWatch(channel) }
    // Derived, so it updates when the guide or the short-EPG fallback arrives.
    val nowNext = state.guide.nowNext(channel, System.currentTimeMillis() / 1000)
    var overlayToken by remember { mutableIntStateOf(0) }
    var overlayVisible by remember { mutableStateOf(true) }
    var buffering by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<Pair<me.proctor.shieldplayer.Friendly, String?>?>(null) }
    var longPressHandled by remember { mutableStateOf(false) }
    val companion = rememberCompanion() // 1.9 Game Companion
    var picker by remember { mutableStateOf(false) }
    var tracksVersion by remember { mutableIntStateOf(0) }
    var retryToken by remember { mutableIntStateOf(0) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val focus = remember { FocusRequester() }

    // Media3's own logs can include the stream URI (which holds the login). Turn them off.

    // Audio delay for lip sync (this device), picture mode per channel, and automatic stall recovery.
    val delayProc = remember { me.proctor.shieldplayer.DelayAudioProcessor().apply { delayMs = me.proctor.shieldplayer.PictureSound.delay(ctx) } }
    var audioDelay by remember { mutableIntStateOf(delayProc.delayMs) }
    var reconnecting by remember { mutableStateOf<String?>(null) }
    val budget = remember { me.proctor.shieldplayer.RecoveryBudget() }
    var recoverToken by remember { mutableIntStateOf(0) }
    var pictureMode by remember(channels[index].streamId) { mutableIntStateOf(me.proctor.shieldplayer.PictureSound.mode(ctx, "live:" + channels[index].streamId)) }
    // 1.12: per-channel buffer and decoder settings, stream stats, and the timeshift (pause and rewind) source.
    val tuning = remember { me.proctor.shieldplayer.StreamTuning() }
    val stats = remember { me.proctor.shieldplayer.StreamStats() }
    val upstream = remember {
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)
        DefaultDataSource.Factory(ctx, http)
    }
    val player = remember {
        val renderers = me.proctor.shieldplayer.renderersWithDelay(ctx, delayProc).apply { setMediaCodecSelector(tuning.codecSelector); setEnableDecoderFallback(true) }
        ExoPlayer.Builder(ctx, renderers)
            .setLoadControl(tuning.loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(me.proctor.shieldplayer.TimeshiftDataSource.Factory(upstream), liveCaptionExtractors()))
            .build()
            .apply { playWhenReady = true; applyTrackDefaults(this, ctx); addAnalyticsListener(stats) }
    }
    // Timeshift: the session for the channel on screen (null when off, or after it fell back to direct play).
    var ts by remember { mutableStateOf<me.proctor.shieldplayer.TimeshiftSession?>(null) }
    var tsUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var paused by remember { mutableStateOf(false) }
    var infoOn by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var tick by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    val tsRoot = remember { java.io.File(ctx.cacheDir, "timeshift").also { me.proctor.shieldplayer.TimeshiftSession.clearAll(it) } }
    fun newSession(uri: android.net.Uri): me.proctor.shieldplayer.TimeshiftSession? {
        ts?.close(); ts = null
        val cap = me.proctor.shieldplayer.TimeshiftSession.capFor(me.proctor.shieldplayer.LivePrefs.timeshiftMb(ctx), tsRoot.also { it.mkdirs() }.usableSpace) ?: return null
        return me.proctor.shieldplayer.TimeshiftSession(tsRoot, cap, upstream, uri).also { ts = it }
    }
    fun tsStartAt(pos: Long) { val s = ts ?: return; player.setMediaItem(s.item(pos)); player.prepare() }
    fun tsSeek(deltaMs: Long) {
        val s = ts ?: return
        val target = s.target(player.currentPosition, deltaMs)
        tsStartAt(target ?: s.livePos())
        if (target == null) { paused = false; player.playWhenReady = true; state.showToast("Live") }
        overlayToken++
    }
    fun tsPause(p: Boolean) { if (ts == null) return; paused = p; player.playWhenReady = !p }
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
                // Timeshift: paused past what the buffer holds, so start again from the oldest moment kept.
                if (ts != null && generateSequence(e.cause) { it.cause }.any { it is me.proctor.shieldplayer.TimeshiftBuffer.Evicted }) {
                    ts?.let { s -> tsStartAt(s.oldestPos()) }; return
                }
                // Any other failure: drop timeshift for this tune and use the usual handling (HLS, reconnect, message).
                ts?.close(); ts = null; paused = false
                val demoUri = DemoMode.streamUri(ctx, playCreds ?: creds, ch.streamId)
                if (!triedHls && demoUri == null) {
                    triedHls = true
                    player.setMediaItem(MediaItem.Builder().setUri(Xtream.streamUrl(playCreds ?: creds, ch.streamId, "m3u8")).setMimeType(MimeTypes.APPLICATION_M3U8).build())
                    player.prepare()
                } else if (recoverable(e) && budget.canTry()) {
                    // Network drop or decoder hiccup: reconnect and rejoin live instead of showing an error.
                    me.proctor.shieldplayer.ErrorLog.add("live", e.errorCodeName)
                    recoverToken++
                } else {
                    buffering = false
                    me.proctor.shieldplayer.ErrorLog.add("live", e.errorCodeName)
                    // Map the real signal (HTTP status, network, a fresh account check) to a clear message.
                    scope.launch { error = explainPlayback(state, e, ch.streamId) to e.errorCodeName; overlayToken++ }
                }
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) { tracksVersion++ }
        }
        player.addListener(listener)
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(st: Int) { if (st == Player.STATE_READY) { reconnecting = null; budget.ready(System.currentTimeMillis()) } else budget.unhealthy() }
        })
        onDispose {
            player.removeListener(listener)
            player.release()
            ts?.close(); ts = null
            me.proctor.shieldplayer.Pip.liveAspect = null
        }
    }

    // Start (or switch to) the selected channel.
    // Stall watch: no progress for 10 s while it should be playing counts as a freeze.
    LaunchedEffect(index, retryToken, recoverToken) {
        val d = me.proctor.shieldplayer.StallDetector(10_000)
        while (true) {
            delay(1_000)
            val playing = player.playWhenReady && error == null && player.playbackState != Player.STATE_IDLE
            budget.tick(System.currentTimeMillis())
            if (d.tick(player.currentPosition, System.currentTimeMillis(), playing)) { me.proctor.shieldplayer.ErrorLog.add("live", "stall"); recoverToken++; break }
        }
    }
    // Reconnect with backoff (1, 2, 4, 8 s), rejoining the live edge. The count resets only after a minute of good
    // playback, with an overall cap per channel; after that, the friendly error.
    LaunchedEffect(index, retryToken) { budget.reset() }
    LaunchedEffect(recoverToken) {
        if (recoverToken == 0) return@LaunchedEffect
        if (!budget.canTry()) {
            reconnecting = null; buffering = false
            error = me.proctor.shieldplayer.Errors.friendly(me.proctor.shieldplayer.ErrorKind.UNREACHABLE) to "recovery"
            overlayToken++
            return@LaunchedEffect
        }
        reconnecting = "Reconnecting\u2026"
        delay(budget.use())
        val u = tsUri
        if (u != null && me.proctor.shieldplayer.LivePrefs.timeshift(ctx) && newSession(u) != null) {
            // Timeshift: a fresh recording from the live edge (the old buffer may be the part that broke).
            paused = false; player.playWhenReady = true; tsStartAt(0)
        } else {
            player.stop(); player.prepare(); player.seekToDefaultPosition(); player.playWhenReady = true
        }
    }

    // The hub let this TV's lease go (and it couldn't be re-taken): ask again rather than keep streaming on a login someone else may get.
    LaunchedEffect(Unit) {
        state.sync.leaseLost.collect { id -> if (id == leaseId) { leaseId = null; playCreds = null; state.showToast("Getting the stream slot back\u2026"); retryToken++ } }
    }

    LaunchedEffect(index, retryToken) {
        val ch = channels[index]
        error = null
        if (playCreds == null) {
            when (val a = state.sync.acquire(creds, "live")) {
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
        tuning.use(me.proctor.shieldplayer.LivePrefs.buffer(ctx, ch.streamId), me.proctor.shieldplayer.LivePrefs.decoder(ctx, ch.streamId))
        stats.reset()
        paused = false
        player.playWhenReady = true
        val demoUri = DemoMode.streamUri(ctx, pc, ch.streamId)
        val direct = android.net.Uri.parse(demoUri ?: Xtream.streamUrl(pc, ch.streamId, "ts"))
        tsUri = direct
        val session = if (me.proctor.shieldplayer.LivePrefs.timeshift(ctx)) newSession(direct) else { ts?.close(); ts = null; null }
        val item = if (session != null) {
            player.repeatMode = Player.REPEAT_MODE_OFF // the recorder loops the demo clip itself
            session.item(0)
        } else if (demoUri != null) {
            player.repeatMode = Player.REPEAT_MODE_ONE
            MediaItem.Builder().setUri(demoUri).setMimeType(MimeTypes.VIDEO_MP2T).build()
        } else {
            player.repeatMode = Player.REPEAT_MODE_OFF
            MediaItem.Builder().setUri(direct).setMimeType(MimeTypes.VIDEO_MP2T).build()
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

    LaunchedEffect(picker, numberPad, editing, me.proctor.shieldplayer.FocusNudge.n) { if (!picker && !numberPad && !editing) runCatching { focus.requestFocus() } }
    // Timeshift and stream info: tick once a second; restart from the oldest kept moment if a pause outlasts the buffer.
    LaunchedEffect(ts, infoOn) {
        while (ts != null || infoOn) {
            tick = System.currentTimeMillis()
            ts?.let { s -> if (paused && s.nearlyEvicted(player.currentPosition)) { tsStartAt(s.oldestPos()); state.showToast("Paused as long as the buffer allows") } }
            delay(1_000)
        }
    }
    // Picture-in-picture: offered while something is playing; the stream stops when the app leaves the screen.
    LaunchedEffect(readyIndex, error) {
        // Not for a PIN-locked profile: its picture shouldn't sit over other apps.
        me.proctor.shieldplayer.Pip.liveAspect = if (readyIndex >= 0 && error == null && state.profile?.pin.isNullOrEmpty()) (player.videoSize.width to player.videoSize.height) else null
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        var stopped = false
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            // Off screen (Home, or the picture-in-picture window closed): stop the stream and give the login back.
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                stopped = true; player.stop(); ts?.close(); ts = null; paused = false
                state.sync.release(leaseId); leaseId = null; playCreds = null
            }
            if (e == androidx.lifecycle.Lifecycle.Event.ON_START && stopped) { stopped = false; retryToken++ }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(notice) { if (notice != null) { delay(2500); notice = null } }
    DisposableEffect(Unit) { onDispose { state.lastLive = channels.getOrNull(index) } }

    BackHandler(enabled = !picker && !editing) { state.closePlayer(p.copy(channels = channels, index = index), channels[index]) }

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
            .a11y("Live TV: ${channels[index].name}")
            .onKeyEvent { ev ->
                if (picker || numberPad || editing || companion.panelFocused) return@onKeyEvent false // overlays own the D-pad while open
                if (companion.open && ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionRight) { companion.focusPanel(); return@onKeyEvent true }
                // Pause and rewind (when on): play/pause pauses, rewind and fast-forward move 10 s.
                if (ts != null && ev.type == KeyEventType.KeyDown) when (ev.key) {
                    Key.MediaPlayPause -> { tsPause(!paused); overlayToken++; return@onKeyEvent true }
                    Key.MediaPause -> { tsPause(true); overlayToken++; return@onKeyEvent true }
                    Key.MediaPlay -> { tsPause(false); overlayToken++; return@onKeyEvent true }
                    Key.MediaRewind -> { tsSeek(-10_000); return@onKeyEvent true }
                    Key.MediaFastForward -> { tsSeek(10_000); return@onKeyEvent true }
                    else -> {}
                }
                val isOk = ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter
                when {
                    ev.type == KeyEventType.KeyDown && (ev.key == Key.DirectionUp || ev.key == Key.ChannelUp) -> { zap(if (state.customConfig?.upDownKeys == "zap_reversed") -1 else +1); true }
                    // Fire TV remote: play/pause shows the overlay (live can't pause); rewind/fast-forward zap.
                    ev.type == KeyEventType.KeyDown && ev.key == Key.MediaPlayPause -> { overlayToken++; true }
                    ev.type == KeyEventType.KeyDown && ev.key == Key.MediaFastForward -> { zap(+1); true }
                    ev.type == KeyEventType.KeyDown && ev.key == Key.MediaRewind -> { zap(-1); true }
                    ev.type == KeyEventType.KeyDown && (ev.key == Key.DirectionDown || ev.key == Key.ChannelDown) -> { zap(if (state.customConfig?.upDownKeys == "zap_reversed") +1 else -1); true }
                    // Live key map (docs/design/spec.md): Up/Down zap, Left (or Guide) opens the guide,
                    // Right/Info shows the overlay, OK toggles it (or retries after an error), Hold OK or Menu: options.
                    ev.type == KeyEventType.KeyDown && (ev.key == Key.DirectionLeft || ev.key == Key.Guide) -> {
                        state.openGuide(p.copy(channels = channels, index = index, title = listTitle), channels[index].streamId); true
                    }
                    ev.type == KeyEventType.KeyDown && (ev.key == Key.Menu || ev.key == Key.Captions) -> { picker = true; true }
                    // Right (or a Last/Previous key) flips to the previous channel; Info shows the overlay.
                    // The custom setup file can make Right show the info overlay instead.
                    ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionRight && state.customConfig?.rightKey == "info" -> { overlayToken++; true }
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
                    tag = "live-view"
                    subtitleView?.let { me.proctor.shieldplayer.subs.SubtitleSettings(c).style.applyTo(it) }
                    this.player = player
                }
            },
            update = { v -> v.resizeMode = me.proctor.shieldplayer.PictureSound.resize(pictureMode) },
            // PiP (1.12) shows the whole picture even with the Game Companion (1.9) open; the panel comes back after.
            modifier = if (me.proctor.shieldplayer.Pip.inPip) Modifier.fillMaxSize() else Modifier.companionVideo(companion),
        )

        // With the Game Companion open, the player's own layers keep to the left three quarters, out of its panel (1.13 QA).
        val overlayArea = Modifier.fillMaxHeight().fillMaxWidth(me.proctor.shieldplayer.game.CompanionLayout.overlayFraction(companion.open && !me.proctor.shieldplayer.Pip.inPip))
        if (buffering && error == null && !paused) Box(overlayArea) {
            Box(Modifier.align(Alignment.Center).offset(y = (-96).dp)) { Spinner(64.dp, Color.White) }
        }

        // Sits above the info panel so the two never overlap.
        error?.let { (f, code) -> Box(overlayArea) { PlaybackErrorCard(f, code, canZap = channels.size > 1, modifier = Modifier.align(Alignment.Center).offset(y = (-30).dp)) } }

        AnimatedVisibility(
            visible = overlayVisible && !me.proctor.shieldplayer.Pip.inPip,
            modifier = overlayArea,
            enter = fadeIn() + slideInVertically { it / 8 },
            exit = fadeOut() + slideOutVertically { it / 8 },
        ) {
            Overlay(
                channel = channel,
                listTitle = listTitle,
                position = "${index + 1} of ${channels.size}" + (state.profile?.takeIf { state.profiles.size > 1 }?.let { "  \u00B7  Profile: ${it.name}" } ?: ""),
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
            extras += (if (companion.open) "\u2691  Close Game Companion" else "\u2691  Game Companion") to { companion.toggle() }
            extras += "#  Channel number" to { numberPad = true }
            extras += "\u25A6  Multiview" to { state.openMultiview(channels.drop(index).take(4) + channels.take(maxOf(0, 4 - (channels.size - index))), 2) }
            extras += (if (state.isFavorite(ch.streamId)) "\u2605  Remove from Favorites" else "\u2606  Add to Favorites") to { state.toggleFavorite(ch) }
            ts?.let { s ->
                extras += (if (paused) "\u25B6  Resume" else "\u275A\u275A  Pause") to { tsPause(!paused) }
                if (s.availableMs() > 5_000) extras += "\u23EA  Back 30 s" to { tsSeek(-30_000) }
                if (s.behindMs(player.currentPosition) > me.proctor.shieldplayer.TimeshiftSession.LIVE_SLACK_MS) {
                    extras += "\u23E9  Ahead 30 s" to { tsSeek(30_000) }
                    extras += "\u23ED  Back to live" to { tsSeek(Long.MAX_VALUE / 4) }
                }
            }
            nowNext?.next?.let { nx ->
                val set = ReminderUi.has(ctx, ch.streamId, nx.start)
                extras += (if (set) "\u23F0  Cancel reminder: ${nx.title}" else "\u23F0  Remind me: ${nx.title}") to { state.showToast(ReminderUi.toggle(ctx, ch, nx.title, nx.start, nx.stop)) }
            }
            if (me.proctor.shieldplayer.Pip.supported(ctx) && error == null && state.profile?.pin.isNullOrEmpty()) extras += "\u29C9  Picture in picture" to {
                (ctx as? android.app.Activity)?.let { a -> me.proctor.shieldplayer.Pip.enter(a, player.videoSize.width, player.videoSize.height) }
            }
            extras += (if (infoOn) "\u24D8  Hide stream info" else "\u24D8  Stream info") to { infoOn = !infoOn }
            val buf = me.proctor.shieldplayer.LivePrefs.buffer(ctx, ch.streamId)
            extras += "\u29D7  Buffer for this channel: ${buf.label} (next: ${buf.next().label})" to {
                me.proctor.shieldplayer.LivePrefs.setBuffer(ctx, ch.streamId, buf.next()); state.showToast("Buffer: ${buf.next().label}"); retryToken++
            }
            val dec = me.proctor.shieldplayer.LivePrefs.decoder(ctx, ch.streamId)
            extras += "\u2699  Decoder for this channel: ${dec.label} (next: ${dec.next().label})" to {
                me.proctor.shieldplayer.LivePrefs.setDecoder(ctx, ch.streamId, dec.next()); state.showToast("Decoder: ${dec.next().label}"); retryToken++
            }
            extras += "\u270E  Edit this channel\u2026" to { editing = true }
            extras += playerToolExtras(state, ctx, "live:" + ch.streamId, pictureMode, { pictureMode = it }, audioDelay, { audioDelay = it; delayProc.delayMs = it }, episode = false)
            TrackPicker(state, player, tracksVersion, extras = extras, live = true) { picker = false }
        }
        reconnecting?.let { msg -> Box(overlayArea) {
            Panel(Modifier.align(Alignment.TopEnd).padding(top = 30.dp, end = Dims.gutter), color = theme.overlayPanel, radius = 14.dp) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) { Spinner(22.dp); Spacer(Modifier.width(10.dp)); TvText(msg, color = Color.White) }
            }
        } }
        if (numberPad) {
            ChannelNumberPad(onDone = { n -> numberPad = false; tuneNumber(n) }, onDismiss = { numberPad = false })
        }
        if (!me.proctor.shieldplayer.Pip.inPip) {
            val s = ts
            @Suppress("UNUSED_EXPRESSION") tick // recompose once a second while timeshift or stream info is on
            val behind = s?.behindMs(player.currentPosition)
            if (s != null && (paused || (behind ?: 0) > me.proctor.shieldplayer.TimeshiftSession.LIVE_SLACK_MS)) {
                Box(overlayArea) { TimeshiftBadge(paused, behind ?: 0, Modifier.align(Alignment.TopCenter).padding(top = 30.dp)) }
            }
            if (infoOn) {
                val lines = me.proctor.shieldplayer.StreamInfo.lines(me.proctor.shieldplayer.StreamInfo.snapshot(
                    player.videoFormat, player.audioFormat, stats, (player.bufferedPosition - player.currentPosition).coerceAtLeast(0), tuning, behind))
                StreamInfoPanel(lines, Modifier.align(Alignment.TopStart).padding(start = Dims.gutter, top = 30.dp))
            }
        }
        if (editing) ChannelEditor(state, channels[index].streamId) { editing = false }
        // Typed digits, then "No channel 123" when it doesn't exist.
        if (numberBuffer.isNotEmpty() || notice != null) Box(overlayArea) {
            Panel(Modifier.align(Alignment.TopEnd).padding(top = 100.dp, end = Dims.gutter), color = theme.overlayPanel, radius = 16.dp) {
                Box(Modifier.padding(horizontal = 22.dp, vertical = 12.dp)) {
                    if (numberBuffer.isNotEmpty()) TitleText(numberBuffer + "\u2009_", color = Color.White, size = TvType.hero)
                    else TvText(notice ?: "", color = Color.White, weight = theme.titleWeight)
                }
            }
        }
        if (!me.proctor.shieldplayer.Pip.inPip) GameCompanionLayer(state, companion, channels[index], nowNext?.now?.title, listTitle, blocked = picker || numberPad || editing, onExitPanel = { runCatching { focus.requestFocus() } })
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


internal fun recoverable(e: androidx.media3.common.PlaybackException) = e.errorCode in setOf(
    androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    androidx.media3.common.PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,
    androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
    androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED,
    androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
)
