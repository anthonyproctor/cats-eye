package me.proctor.shieldplayer.ui

import android.content.Context
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.Credentials
import me.proctor.shieldplayer.MultiviewLayout
import me.proctor.shieldplayer.StreamSlot
import me.proctor.shieldplayer.SwapController
import me.proctor.shieldplayer.game.CompanionEngine
import me.proctor.shieldplayer.game.GameEvents
import java.util.concurrent.atomic.AtomicReference

/*
 * 1.36 multiview screens (docs/design/spec.md "1.36"). Tile A is the live player the viewer was already watching
 * (PlayerScreen's own ExoPlayer, its lease and its view). Tile B is made here: its own ExoPlayer, StreamSlot, gated
 * data source, buffer cap and PCM-only sink, on the hub lease 1.35's MultiviewSession asks for. The two views are
 * fixed: [views] P (left tile / big) and S (right tile / inset). A swap in the L retargets the players' outputs
 * between them; only tiles <-> L lays them out again (second opinion 9).
 */

/** Tests only (the JVM shots have no hub): when set, tile B's lease answer. Never set by app code. */
object MultiviewHooks {
    @Volatile var acquireForTests: (suspend () -> me.proctor.shieldplayer.sync.Multiview.Result)? = null
    /** The last swap-to-drawn times (ms), newest last, for the shots test and the soak (bounded). */
    val swapMs = java.util.concurrent.ConcurrentLinkedDeque<Long>()
    /** Swaps whose first drawn panel showed "Holding", "Showing in" or a spinner (must stay 0 for warm tiles). */
    @Volatile var holdAfterSwap = 0
    /** "one", "starting" or "two", logged (tag CatsEyeMv) for the soak; states only. */
    @Volatile var state = "one"
        set(v) { if (v != field) { field = v; runCatching { android.util.Log.i("CatsEyeMv", "state=$v slots=${StreamSlot.heldNow()}") } } }
    fun record(ms: Long, held: Boolean) { swapMs.addLast(ms); while (swapMs.size > 200) swapMs.pollFirst(); if (held) holdAfterSwap++ }
}

/** Tile B's player kit, built the way PlayerScreen builds tile A's, with the multiview caps. */
@OptIn(UnstableApi::class)
class MvTileB(ctx: Context) {
    val slotRef = AtomicReference<StreamSlot?>(null)
    private val user = Any()
    val gate = me.proctor.shieldplayer.PcmGate.Holder()
    private val delay = me.proctor.shieldplayer.DelayAudioProcessor().apply { delayMs = me.proctor.shieldplayer.PictureSound.delay(ctx) }
    private val tuning = me.proctor.shieldplayer.StreamTuning()
    /** 20 s and 16 MB at most (design "Buffers"): two players on a 2 GB Shield. */
    private val load = DefaultLoadControl.Builder().setBufferDurationsMs(5_000, 20_000, 1_000, 2_000)
        .setTargetBufferBytes(16 * 1024 * 1024).setPrioritizeTimeOverSizeThresholds(false).build()
    val player: ExoPlayer = run {
        val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(15_000).setReadTimeoutMs(30_000)
        val gated = me.proctor.shieldplayer.GatedDataSource.Factory(DefaultDataSource.Factory(ctx, http), { slotRef.get() }, user)
        val renderers = me.proctor.shieldplayer.renderersWithDelay(ctx, delay, gate).apply { setMediaCodecSelector(tuning.codecSelector); setEnableDecoderFallback(true) }
        ExoPlayer.Builder(ctx, renderers).setTrackSelector(me.proctor.shieldplayer.catsEyeTrackSelector(ctx)).setLoadControl(load)
            .setMediaSourceFactory(DefaultMediaSourceFactory(gated, liveCaptionExtractors())).build()
            .apply { playWhenReady = true; volume = 0f }
    }
    val leveler = me.proctor.shieldplayer.AudioLeveler(ctx, player, me.proctor.shieldplayer.AudioLevel.plan(false, me.proctor.shieldplayer.AudioLevel.Boost.OFF, 0)).apply { muted = true }

    init { gate.gate?.set(true) }

    var channels by mutableStateOf<List<Channel>>(emptyList())
    var index by mutableIntStateOf(0)
    var listTitle = ""
    var buffering by mutableStateOf(true)
    var firstFrame by mutableStateOf(false)
    /** "Starting…", the hub's countdown, or null once it plays. */
    var status by mutableStateOf<String?>("Starting…")
    var creds: Credentials? = null
    val channel: Channel? get() = channels.getOrNull(index)
    /** Decoder watch (TileDecoderPolicy): the video decoder's name and the frame counts at the window start. */
    @Volatile var decoderName: String? = null
    var retries = 0

    fun play(ctx: Context) {
        val c = creds ?: return
        val ch = channel ?: return
        buffering = true; firstFrame = false
        val demo = me.proctor.shieldplayer.DemoMode.streamUri(ctx, c, ch.streamId)
        player.repeatMode = if (demo != null) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        player.setMediaItem(MediaItem.Builder().setUri(demo ?: me.proctor.shieldplayer.Xtream.streamUrl(c, ch.streamId, "ts")).setMimeType(MimeTypes.VIDEO_MP2T).build())
        player.prepare()
        if (UiProbe.on) UiProbe.values["tunedB"] = "${ch.streamId} at ${System.nanoTime()}"
    }

    fun stop() { runCatching { player.stop() } }

    fun release() { leveler.release(); slotRef.getAndSet(null)?.release(); releaseAfterFrame(player, "tile-b") }
}

/**
 * The multiview session on screen: the swap model, both tiles' companion engines, the event queue, the board warmer,
 * tile B's kit, the two fixed views and the swap stamps. Lives as long as two games are up.
 */
@Stable
class MultiviewUi(ctx: Context, val session: me.proctor.shieldplayer.sync.MultiviewSession, src: me.proctor.shieldplayer.game.CompanionSource) {
    val model = SwapController()
    /** Bumped on every model change so Compose redraws the layout and labels. */
    var version by mutableIntStateOf(0)
    val engines = arrayOf(CompanionEngine('A', src), CompanionEngine('B', src))
    val events = GameEvents()
    val feeds = me.proctor.shieldplayer.game.DelayedFeeds()

    /** A game's tile delay (ms); untagged (null) or a game on neither tile: the longer of the two. */
    fun delayOf(id: String?): Long = engines.firstOrNull { id != null && it.game?.id == id }?.let { it.delayS * 1000L }
        ?: (engines.maxOf { it.delayS } * 1000L)
    val b = MvTileB(ctx)
    val idle = me.proctor.shieldplayer.IdleGuard()
    var asking by mutableStateOf(false)
    /** Key-down time of the last swap; the panel's first frame after it stamps the swap-to-drawn time. */
    var swapAt = 0L
    var swapSeq by mutableIntStateOf(0)
    /** The two fixed views (P: left / big, S: right / inset). P is the player's own "live-view". */
    var viewP: PlayerView? = null
    var viewS: PlayerView? = null

    val companionOpen get() = model.mode == SwapController.Mode.L
    val heard get() = model.heard
    val heardEngine get() = engines[model.heard]

    fun bump() { version++ }

    /**
     * Puts each tile's player in the view the model says, touching only what changed (a swap: two calls, each player
     * gets exactly one new surface; nothing is laid out again). Main thread.
     */
    fun bindViews(playerA: ExoPlayer) {
        val p = viewP ?: return; val s = viewS ?: return
        val inP = if (model.tileIn(0) == 0) playerA else b.player
        val inS = if (model.tileIn(1) == 0) playerA else b.player
        if (s.player !== inS) s.player = inS // moves inS's output here first (its old view keeps the other player)
        if (p.player !== inP) p.player = inP
    }

    /** Volumes follow the heard tile in the same main-thread step as the swap. */
    fun applyVolumes(levelerA: me.proctor.shieldplayer.AudioLeveler) {
        levelerA.muted = model.volume(0) == 0f
        b.leveler.muted = model.volume(1) == 0f
    }

    fun teardown() {
        engines.forEach { it.close() }
        events.clear()
        runCatching { viewS?.player = null }
        b.release()
    }
}

/** Where view P goes: the left tile, the big video in the L, or (one game) the whole screen. */
fun Modifier.multiviewView(mv: MultiviewUi?, view: Int, fallback: Modifier): Modifier {
    if (mv == null) return fallback
    @Suppress("UNUSED_EXPRESSION") mv.version
    val l = mv.companionOpen
    return this.layout { m, cons ->
        val w = cons.maxWidth.toFloat(); val h = cons.maxHeight.toFloat()
        val box = if (l) MultiviewLayout.l(w, h).let { if (view == 0) it.big else it.inset }
            else MultiviewLayout.tiles(w, h).let { if (view == 0) it.left else it.right }
        val p = m.measure(Constraints.fixed(box.w.toInt(), box.h.toInt()))
        layout(cons.maxWidth, cons.maxHeight) { p.place(box.x.toInt(), box.y.toInt()) }
    }
}

/** View S: created once with multiview and kept for its life; only its bounds change (tiles <-> L). */
@OptIn(UnstableApi::class)
@Composable
fun MultiviewSecondView(mv: MultiviewUi, playerA: ExoPlayer) {
    @Suppress("UNUSED_EXPRESSION") mv.version
    androidx.compose.ui.viewinterop.AndroidView(
        factory = { c ->
            PlayerView(c).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                useController = false; isFocusable = false
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                setShutterBackgroundColor(android.graphics.Color.BLACK)
                tag = "live-view-s"
                mv.viewS = this
                mv.bindViews(playerA)
            }
        },
        modifier = Modifier.fillMaxSize().multiviewView(mv, 1, Modifier).probe("mv_view_s"),
    )
}

/**
 * What's drawn around the videos: in tiles, each tile's name and score bug underneath and the heard tile's outline
 * and "Sound"; in the L, the inset's scrim bar with the other game's score and its outline. Never over the big video
 * except a tile's own "Starting…" or "Can't play" cover, kept to that tile's box. [statusA]: tile A's cover text
 * (null: playing), [loadingA]: tile A has no picture yet.
 */
@Composable
fun BoxScope.MultiviewChrome(mv: MultiviewUi, nameA: String, hintOn: Boolean, statusA: String?, loadingA: Boolean) {
    val t = theme
    @Suppress("UNUSED_EXPRESSION") mv.version
    @Suppress("UNUSED_EXPRESSION") mv.engines[0].tick; @Suppress("UNUSED_EXPRESSION") mv.engines[1].tick
    val names = arrayOf(nameA, mv.b.channel?.name ?: "")
    fun cover(tile: Int): Pair<Boolean, String?> = if (tile == 0) (loadingA || statusA != null) to statusA else (mv.b.status != null || !mv.b.firstFrame) to mv.b.status
    BoxWithConstraints(Modifier.matchParentSize()) {
        val w = maxWidth.value; val h = maxHeight.value
        if (!mv.companionOpen) {
            val tl = MultiviewLayout.tiles(w, h)
            // Design pass: the clock top right, inside the safe area, as on one game.
            ClockText(size = TvType.body, color = Color.White.copy(alpha = 0.75f), modifier = Modifier.align(Alignment.TopEnd).padding(top = 24.dp, end = Dims.gutter).probe("mv_clock"))
            for (view in 0..1) {
                val box = if (view == 0) tl.left else tl.right
                val tile = mv.model.tileIn(view)
                val heard = tile == mv.heard
                val bug = mv.engines[tile].bug()
                val desc = "${if (view == 0) "Left" else "Right"} game, ${names[tile]}${bug?.let { ", $it" } ?: ""}${if (heard) ", sound on" else ""}"
                // Heard: a 3 dp accent outline; the other: 1 dp at 20% so its edge still reads on a dark picture.
                Box(Modifier.offset(box.x.dp, box.y.dp).size(box.w.dp, box.h.dp).border(if (heard) 3.dp else 1.dp, if (heard) t.accent else Color.White.copy(alpha = 0.2f))
                    .a11y(desc, androidx.compose.ui.semantics.Role.Image).probe(if (view == 0) "mv_tile_left" else "mv_tile_right")) {
                    cover(tile).let { (on, text) -> if (on) TileCover(text, small = false) }
                }
                Column(Modifier.offset(box.x.dp, (box.y + box.h + 8f).dp).width(box.w.dp).probe("mv_label_$view")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TvText(names[tile], Modifier.weight(1f, fill = false), size = 20.sp, color = Color.White, weight = t.titleWeight)
                        if (heard) { Spacer(Modifier.width(12.dp)); SpeakerIcon(t.accent, Modifier.size(20.dp).probe("mv_speaker")); Spacer(Modifier.width(6.dp)); TvText("Sound", size = 20.sp, color = t.accent) }
                    }
                    // Nothing old enough yet (a fresh tune): "Score in N s", never a blank or a frozen wait.
                    val wait = me.proctor.shieldplayer.TileWords.scoreIn(mv.engines[tile].holding())
                    TvText(bug ?: wait ?: " ", size = 20.sp, color = if (bug != null) Color.White else Color.White.copy(alpha = 0.6f))
                }
            }
            if (hintOn) MultiviewHintBar(Modifier.align(Alignment.BottomCenter).padding(bottom = 30.dp).probe("mv_hint"))
        } else {
            val l = MultiviewLayout.l(w, h)
            val other = 1 - mv.heard
            cover(mv.heard).let { (on, text) -> if (on) Box(Modifier.offset(l.big.x.dp, l.big.y.dp).size(l.big.w.dp, l.big.h.dp)) { TileCover(text, small = false) } }
            val bug = mv.engines[other].bug()
            // Design pass D1: the inset is a clean picture; its score lives in the strip (MultiviewCompanionLayer).
            Box(Modifier.offset(l.inset.x.dp, l.inset.y.dp).size(l.inset.w.dp, l.inset.h.dp).border(1.dp, Color.White.copy(alpha = 0.2f))
                .a11y("Other game, ${names[other]}${bug?.let { ", $it" } ?: ""}, Play Pause to swap", androidx.compose.ui.semantics.Role.Image).probe("mv_inset")) {
                cover(other).let { (on, text) -> if (on) TileCover(text, small = true) }
            }
        }
    }
}

/** The other game's line at the right end of the L's strip: "Other game  DEN 22 · KC 38 · 6:48 4th   ⏯ Swap" (D1, D2). */
@Composable
fun MultiviewOtherLine(mv: MultiviewUi, modifier: Modifier) {
    @Suppress("UNUSED_EXPRESSION") mv.version
    val e = mv.engines[1 - mv.heard]
    @Suppress("UNUSED_EXPRESSION") e.tick
    val score = e.bug()?.replace(" - ", " ") ?: me.proctor.shieldplayer.TileWords.scoreIn(e.holding()) ?: (if (mv.heard == 0) mv.b.channel?.name else null) ?: ""
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        TvText("Other game", size = 16.sp, color = Color.White.copy(alpha = 0.7f))
        Spacer(Modifier.width(10.dp))
        TvText(score, Modifier.weight(1f, fill = false), size = 18.sp, color = Color.White)
        Spacer(Modifier.width(16.dp))
        WhiteKey("\u23EF"); Spacer(Modifier.width(6.dp)); TvText("Swap", size = 16.sp, color = Color.White)
    }
}

/** Design pass: "⏯ or ◀ ▶ Switch sound   Hold OK Options   Back One game", white key caps, 16 sp. */
@Composable
fun MultiviewHintBar(modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        WhiteKey("\u23EF"); Spacer(Modifier.width(6.dp)); TvText("or", size = 16.sp, color = Color.White.copy(alpha = 0.8f)); Spacer(Modifier.width(6.dp))
        WhiteKey("\u25C0"); Spacer(Modifier.width(4.dp)); WhiteKey("\u25B6"); Spacer(Modifier.width(8.dp)); TvText("Switch sound", size = 16.sp, color = Color.White)
        Spacer(Modifier.width(28.dp)); WhiteKey("Hold OK"); Spacer(Modifier.width(8.dp)); TvText("Options", size = 16.sp, color = Color.White)
        Spacer(Modifier.width(28.dp)); WhiteKey("Back"); Spacer(Modifier.width(8.dp)); TvText("One game", size = 16.sp, color = Color.White)
    }
}

@Composable
private fun WhiteKey(label: String) {
    Box(Modifier.border(1.5.dp, Color.White, androidx.compose.foundation.shape.RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 1.dp)) {
        TvText(label, size = 16.sp, color = Color.White, weight = theme.titleWeight)
    }
}

/** A single-colour speaker (design pass: not the colour emoji). */
@Composable
fun SpeakerIcon(color: Color, modifier: Modifier) {
    androidx.compose.foundation.Canvas(modifier) {
        val w = size.width; val h = size.height
        val body = androidx.compose.ui.graphics.Path().apply {
            moveTo(w * 0.08f, h * 0.36f); lineTo(w * 0.30f, h * 0.36f); lineTo(w * 0.55f, h * 0.12f)
            lineTo(w * 0.55f, h * 0.88f); lineTo(w * 0.30f, h * 0.64f); lineTo(w * 0.08f, h * 0.64f); close()
        }
        drawPath(body, color)
        val st = androidx.compose.ui.graphics.drawscope.Stroke(width = w * 0.09f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        drawArc(color, -45f, 90f, false, topLeft = androidx.compose.ui.geometry.Offset(w * 0.40f, h * 0.30f), size = androidx.compose.ui.geometry.Size(w * 0.36f, h * 0.40f), style = st)
        drawArc(color, -50f, 100f, false, topLeft = androidx.compose.ui.geometry.Offset(w * 0.38f, h * 0.12f), size = androidx.compose.ui.geometry.Size(w * 0.58f, h * 0.76f), style = st)
    }
}

/** A tile's own cover while it starts or can't play: a spinner and one short line, inside that tile only. */
@Composable
private fun BoxScope.TileCover(text: String?, small: Boolean) {
    Box(Modifier.matchParentSize().background(Color(0xCC000000))) {
        Column(Modifier.align(Alignment.Center).padding(if (small) 6.dp else 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (text == null || text.startsWith("Starting") || text.startsWith("Reconnecting")) Spinner(if (small) 20.dp else 28.dp, Color.White)
            if (text != null && !small) { Spacer(Modifier.height(8.dp)); TvText(text, size = 16.sp, color = Color.White, maxLines = 2) }
        }
    }
}

/** The "Still watching both?" card (idle guard). OK keeps both; Back closes the other game. */
@Composable
fun BoxScope.StillWatchingCard() {
    Panel(Modifier.align(Alignment.Center).width(460.dp), color = theme.overlayPanel) {
        Column(Modifier.padding(24.dp)) {
            TitleText("Still watching both games?", size = TvType.rowTitle)
            Spacer(Modifier.height(10.dp))
            TvText("OK keeps both. Back closes the other game and frees its login.", maxLines = 3)
        }
    }
}

/** Tile B's decoder and drop watch (TileDecoderPolicy), and the frame callback that clears its loading cover. */
@OptIn(UnstableApi::class)
fun watchTileB(mv: MultiviewUi, onFail: (String) -> Unit, onRetry: () -> Unit): Player.Listener {
    val b = mv.b
    b.player.addAnalyticsListener(object : AnalyticsListener {
        override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) { b.decoderName = decoderName }
    })
    val l = object : Player.Listener {
        override fun onPlaybackStateChanged(s: Int) {
            b.buffering = s == Player.STATE_BUFFERING
            if (s == Player.STATE_READY) { b.status = null; b.retries = 0 }
        }
        override fun onRenderedFirstFrame() { b.firstFrame = true; b.status = null }
        override fun onPlayerError(e: PlaybackException) {
            me.proctor.shieldplayer.ErrorLog.add("multiview", "tile-b " + e.errorCodeName)
            if (me.proctor.shieldplayer.TileDecoderPolicy.isDecoderFailure(e.errorCode)) { onFail(me.proctor.shieldplayer.TileDecoderPolicy.MESSAGE); return }
            if (b.retries < 3) { b.retries++; b.status = "Reconnecting\u2026"; onRetry() } else onFail("The other game stopped: its stream isn't answering.")
        }
    }
    b.player.addListener(l)
    return l
}
