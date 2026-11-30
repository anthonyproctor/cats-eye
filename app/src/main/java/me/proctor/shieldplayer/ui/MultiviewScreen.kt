package me.proctor.shieldplayer.ui

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.DemoMode
import me.proctor.shieldplayer.Friendly
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Xtream
import me.proctor.shieldplayer.XtreamClient

/**
 * Multiview: 2 or 4 live tiles, each its own player. OK picks which tile you hear; Hold OK (or Menu) opens the
 * tile menu (change channel, full screen, audio). Many plans allow one stream, so a note says so up front.
 */
@Composable
fun MultiviewScreen(state: AppState, s: Screen.Multiview) {
    val t = theme
    var tiles by remember { mutableIntStateOf(if (state.light) 2 else s.tiles) }
    val picks = remember { mutableStateListOf<Channel?>().apply { repeat(4) { add(s.channels.getOrNull(it)) } } }
    var audioTile by remember { mutableIntStateOf(0) }
    var focusedTile by remember { mutableIntStateOf(0) }
    var fullscreen by remember { mutableStateOf<Int?>(null) }
    var tileMenu by remember { mutableStateOf<Int?>(null) }
    var chooser by remember { mutableStateOf<Int?>(null) }
    var limit by remember { mutableStateOf<Pair<Int, Int>?>(null) } // (max, active) when below the tile count
    var acknowledged by remember { mutableStateOf(false) }
    val requesters = remember { List(4) { FocusRequester() } }

    // Read the account's limits before starting (fresh for a real account; the demo mirrors 1 stream).
    LaunchedEffect(tiles) {
        val c = state.creds
        val (max, active) = if (c != null && !DemoMode.isDemo(c.server)) {
            withContext(Dispatchers.IO) { XtreamClient(c).accountCheck() }?.let { it.maxConnections to it.activeConnections }
                ?: (state.account.maxConnections to state.account.activeConnections)
        } else state.account.maxConnections to state.account.activeConnections
        // With a login pool, each login is one more stream.
        val streams = maxOf(max, state.sync.poolSize())
        limit = if (streams < tiles) streams to active else null
        if (limit == null) acknowledged = true
    }

    BackHandler(enabled = tileMenu == null && chooser == null) {
        when {
            fullscreen != null -> fullscreen = null
            else -> state.screen = s.returnTo
        }
    }
    LaunchedEffect(fullscreen, tileMenu, chooser, acknowledged, tiles) {
        if (tileMenu == null && chooser == null && acknowledged) runCatching { requesters[(fullscreen ?: focusedTile).coerceAtMost(tiles - 1)].requestFocus() }
    }

    val playing = acknowledged // nothing starts until the note has been seen (or isn't needed)
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(Modifier.fillMaxSize()) {
            if (fullscreen == null) {
                Row(Modifier.fillMaxWidth().padding(start = Dims.gutter, end = Dims.gutter, top = 18.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    TitleText("Multiview", color = Color.White, size = TvType.rowTitle)
                    Spacer(Modifier.width(20.dp))
                    PillButton("2 tiles", onClick = { tiles = 2; acknowledged = false; audioTile = audioTile.coerceAtMost(1) }, selected = tiles == 2)
                    Spacer(Modifier.width(8.dp))
                    // Light mode: at most 2 tiles (4 decoders is too much for a small stick).
                    if (!state.light) PillButton("4 tiles", onClick = { tiles = 4; acknowledged = false }, selected = tiles == 4)
                    else TvText("Light mode: 2 tiles", color = Color.White.copy(alpha = 0.6f))
                    Spacer(Modifier.weight(1f))
                    Hints("OK" to "Sound", "Hold OK" to "Tile menu")
                }
            }
            val (w, h) = if (tiles == 2) 436.dp to 245.dp else 352.dp to 198.dp // 4 tiles stay inside the TV safe area
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    for (row in 0 until (if (tiles == 2) 1 else 2)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            for (col in 0 until 2) {
                                val i = row * 2 + col
                                val isFull = fullscreen == i
                                val hidden = fullscreen != null && !isFull
                                MultiTile(
                                    state = state, channel = picks[i], playing = playing, audio = audioTile == i,
                                    width = if (isFull) 960.dp else if (hidden) 1.dp else w,
                                    height = if (isFull) 540.dp else if (hidden) 1.dp else h,
                                    requester = requesters[i],
                                    onFocused = { focusedTile = i },
                                    onOk = { audioTile = i },
                                    onLong = { tileMenu = i },
                                )
                            }
                        }
                    }
                }
            }
        }

        limit?.takeIf { !acknowledged }?.let { (max, active) ->
            LimitNote(max, active, tiles, onTry = { acknowledged = true }, onBack = { state.screen = s.returnTo })
        }
        tileMenu?.let { i ->
            TileMenu(
                title = picks[i]?.name ?: "Empty tile",
                onAudio = { audioTile = i; tileMenu = null },
                onChange = { tileMenu = null; chooser = i },
                onFull = { tileMenu = null; fullscreen = if (fullscreen == i) null else i },
                fullLabel = if (fullscreen == i) "Back to tiles" else "Full screen",
                onDismiss = { tileMenu = null },
            )
        }
        chooser?.let { i ->
            ChannelChooser(state, onPick = { ch -> picks[i] = ch; chooser = null }, onDismiss = { chooser = null })
        }
        Toast(state.toast)
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun MultiTile(
    state: AppState,
    channel: Channel?,
    playing: Boolean,
    audio: Boolean,
    width: Dp,
    height: Dp,
    requester: FocusRequester,
    onFocused: () -> Unit,
    onOk: () -> Unit,
    onLong: () -> Unit,
) {
    val t = theme
    val ctx = LocalContext.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    var error by remember(channel?.streamId) { mutableStateOf<Friendly?>(null) }
    var long by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(focused) { if (focused) onFocused() }
    // Each tile leases its own login from the hub: tile 2 gets the second household login.
    var tileCreds by remember(channel?.streamId, playing) { mutableStateOf<me.proctor.shieldplayer.Credentials?>(null) }
    var leaseId by remember(channel?.streamId, playing) { mutableStateOf<String?>(null) }
    // 1.16.2 (M1): each tile's connection opens only through its own slot, taken and given back with its lease.
    val slot = remember(channel?.streamId, playing) { java.util.concurrent.atomic.AtomicReference<me.proctor.shieldplayer.StreamSlot?>(null) }
    DisposableEffect(slot) { onDispose { slot.getAndSet(null)?.release() } }
    LaunchedEffect(channel?.streamId, playing) {
        if (channel == null || !playing) return@LaunchedEffect
        when (val a = state.sync.acquire(state.creds!!, "multiview")) {
            is me.proctor.shieldplayer.sync.SyncManager.Access.Ok -> { slot.getAndSet(me.proctor.shieldplayer.StreamSlot("multiview"))?.release(); tileCreds = a.creds; leaseId = a.leaseId }
            is me.proctor.shieldplayer.sync.SyncManager.Access.Busy -> error = Friendly(me.proctor.shieldplayer.ErrorKind.STREAM_LIMIT, a.message, "", "Try again")
        }
    }
    DisposableEffect(leaseId) { val id = leaseId; onDispose { state.sync.release(id) } }
    LaunchedEffect(leaseId) {
        val mine = leaseId ?: return@LaunchedEffect
        state.sync.leaseLost.collect { id -> if (id == mine) { slot.getAndSet(null)?.release(); leaseId = null; tileCreds = null; error = Friendly(me.proctor.shieldplayer.ErrorKind.STREAM_LIMIT, "This tile lost its stream slot.", "", "Try again") } }
    }
    val player = remember(channel?.streamId, playing, tileCreds) {
        val c = tileCreds
        if (channel == null || !playing || c == null) null else {
            val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(15_000).setReadTimeoutMs(30_000)
            ExoPlayer.Builder(ctx).setMediaSourceFactory(DefaultMediaSourceFactory(ctx).setDataSourceFactory(me.proctor.shieldplayer.GatedDataSource.Factory(DefaultDataSource.Factory(ctx, http), { slot.get() }))).build().apply {
                val demo = DemoMode.streamUri(ctx, c, channel.streamId)
                repeatMode = if (demo != null) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                setMediaItem(MediaItem.Builder().setUri(demo ?: Xtream.streamUrl(c, channel.streamId, "ts")).setMimeType(MimeTypes.VIDEO_MP2T).build())
                playWhenReady = true
                prepare()
            }
        }
    }
    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) { scope.launch { error = explainPlayback(state, e, channel?.streamId ?: "") } }
        }
        player?.addListener(l)
        onDispose { player?.removeListener(l); player?.release() }
    }
    LaunchedEffect(player, audio) { player?.volume = if (audio) 1f else 0f }

    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier.size(width, height)
            .focusRequester(requester)
            .focusable(interactionSource = interaction)
            .onKeyEvent { ev ->
                val ok = ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter
                when {
                    ok && ev.type == KeyEventType.KeyDown -> { if (ev.nativeKeyEvent.repeatCount == 1) long = true; true }
                    ok && ev.type == KeyEventType.KeyUp -> { if (long) { long = false; onLong() } else onOk(); true }
                    ev.key == Key.Menu && ev.type == KeyEventType.KeyDown -> { onLong(); true }
                    else -> false
                }
            }
            .clip(shape)
            .background(Color(0xFF0B0F18))
            .border(if (focused) 3.dp else 1.dp, if (focused) t.focusBorder else Color.White.copy(alpha = 0.15f), shape),
    ) {
        if (player != null) {
            AndroidView(factory = { c ->
                PlayerView(c).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    useController = false; isFocusable = false; descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
            }, update = { it.player = player }, modifier = Modifier.fillMaxSize())
        }
        if (width > 2.dp) {
            Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color(0xB3000000)).padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TvText(channel?.let { listOfNotNull(it.number?.toString(), it.name).joinToString("  ") } ?: "Empty tile  ·  Hold OK to pick",
                    color = Color.White, size = 18.sp, modifier = Modifier.weight(1f))
                if (audio && channel != null) TvText("♪ Sound", color = t.accent, size = 18.sp, weight = t.titleWeight)
            }
            error?.let { f ->
                Box(Modifier.align(Alignment.Center).padding(16.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xE6000000)).padding(12.dp)) {
                    Column { TvText(f.title, color = Color.White, size = 18.sp, maxLines = 2) }
                }
            }
        }
    }
}

@Composable
private fun LimitNote(max: Int, active: Int, tiles: Int, onTry: () -> Unit, onBack: () -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    BackHandler { onBack() }
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(600.dp).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(30.dp)) {
                TitleText("Multiview needs $tiles streams", size = TvType.rowTitle)
                Spacer(Modifier.height(10.dp))
                TvText(
                    "Your account allows $max stream${if (max == 1) "" else "s"}, so extra tiles may not play. Upgrade your plan for multiview.",
                    maxLines = 3,
                )
                if (active > 0) TvText("$active stream${if (active == 1) " is" else "s are"} in use right now.", color = t.textMuted)
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton("Try anyway", onClick = onTry, primary = true, modifier = Modifier.focusRequester(first))
                    PillButton("Back", onClick = onBack)
                }
            }
        }
    }
}

@Composable
private fun TileMenu(title: String, onAudio: () -> Unit, onChange: () -> Unit, onFull: () -> Unit, fullLabel: String, onDismiss: () -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    BackHandler { onDismiss() }
    Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(420.dp).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TitleText(title, size = TvType.rowTitle)
                PillButton("Change channel", onClick = onChange, modifier = Modifier.fillMaxWidth().focusRequester(first))
                PillButton(fullLabel, onClick = onFull, modifier = Modifier.fillMaxWidth())
                PillButton("Sound from this tile", onClick = onAudio, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun ChannelChooser(state: AppState, onPick: (Channel) -> Unit, onDismiss: () -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    val all = remember { state.visibleLiveGroups().flatMap { it.channels }.distinctBy { it.streamId } }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    BackHandler { onDismiss() }
    Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.CenterEnd) {
        Panel(Modifier.width(420.dp).padding(vertical = Dims.safeTop, horizontal = Dims.gutter).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(20.dp)) {
                TitleText("Pick a channel", size = TvType.rowTitle)
                Spacer(Modifier.height(10.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.height(420.dp)) {
                    itemsIndexed(all, key = { _, c -> c.streamId }) { i, c ->
                        PillButton(listOfNotNull(c.number?.toString(), c.name).joinToString("  "), onClick = { onPick(c) },
                            modifier = Modifier.fillMaxWidth().let { if (i == 0) it.focusRequester(first) else it })
                    }
                }
            }
        }
    }
}
