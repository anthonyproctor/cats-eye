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
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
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

/** Typed channel numbers (living room review #6, 1.17). */
object NumberEntry {
    const val WAIT_MS = 2_500L
    /** After a digit: wait for the next one; 4 digits (the longest numbers) tune sooner. */
    fun waitMs(digits: Int): Long = if (digits >= 4) 500L else WAIT_MS
}

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(state: AppState, p: Screen.Player) {
    val t = theme
    val ctx = LocalContext.current
    val creds = state.creds ?: return
    // A login for this stream: leased from the hub's pool (or this device's own login without a hub).
    var playCreds by remember { mutableStateOf<me.proctor.shieldplayer.Credentials?>(null) }
    var leaseId by remember { mutableStateOf<String?>(null) }
    // 1.16.2 (H1, M1): every provider connection this screen opens (direct play, the recorder, a feed test) goes
    // through this slot, taken with the login and given back with it. Released means nothing can open again.
    val slotRef = remember { java.util.concurrent.atomic.AtomicReference<me.proctor.shieldplayer.StreamSlot?>(null) }
    val guard = remember { me.proctor.shieldplayer.LiveTuneGuard() }
    fun giveBackLogin() { slotRef.getAndSet(null)?.release(); state.sync.release(leaseId); leaseId = null; playCreds = null }
    DisposableEffect(Unit) { onDispose { slotRef.getAndSet(null)?.release(); state.sync.release(leaseId) } }

    // 1.48: one set for the life of the player; a reminder that switches an open player goes through "a new tune request" below.
    // Keyed by the request (M4, up to 1.47) the listeners kept the old set, and the same place in the new list kept the old stream.
    var channels by remember { mutableStateOf(p.channels) }
    var listTitle by remember { mutableStateOf(p.title) }
    var index by remember { mutableIntStateOf(p.index.coerceIn(0, p.channels.lastIndex)) }
    val tuned = remember { longArrayOf(p.tune) }
    val tunes = remember { intArrayOf(0) } // how many times a channel has been started here
    // Previous channel (list, index, list title). Seeded from the last channel watched in an earlier visit.
    var previous by remember {
        mutableStateOf(state.lastLive?.takeIf { it.streamId != channels.getOrNull(p.index)?.streamId }
            ?.let { Triple(listOf(it), 0, state.categoryName(it.categoryId)?.let { n -> n.titleCase() } ?: "Last channel") })
    }
    var numberBuffer by remember { mutableStateOf("") }
    var numberToken by remember { mutableIntStateOf(0) }
    // 1.36 re-review N3: the tile that was heard when typing started gets the number, even after a swap mid-entry.
    var numberTile by remember { mutableIntStateOf(0) }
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
    val okHold = remember { me.proctor.shieldplayer.OkHold() } // 1.19.1: Hold OK by repeat, flag or time
    val companion = rememberCompanion(state.betting, remember { state.sync.mode == me.proctor.shieldplayer.sync.SyncManager.Mode.CLIENT }) // 1.9 Game Companion
    var picker by remember { mutableStateOf(false) }
    // 1.23 game switching: opened from a game row (Sports Now, Your Teams, Other games), Up and Down step live games.
    var gameOrigin by remember { mutableStateOf(me.proctor.shieldplayer.game.GameZap.fromGameRow(p.rowId)) }
    var ring by remember { mutableStateOf<List<me.proctor.shieldplayer.game.GameStop>>(emptyList()) }
    var ringLoaded by remember { mutableStateOf(false) }
    val ringAt = remember { longArrayOf(0L) }
    var otherGames by remember { mutableStateOf(false) }
    val companionPrefs = remember { me.proctor.shieldplayer.game.CompanionPrefs(ctx) }
    companion.onOtherGames = { otherGames = true }
    var liveSub by remember { mutableStateOf<String?>(null) } // 1.17: "ps" or "tools" submenu
    var tracksVersion by remember { mutableIntStateOf(0) }
    var retryToken by remember { mutableIntStateOf(0) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    // 1.36 multiview: two games side by side (null: one game, as before). View P is this player's own view.
    var mv by remember { mutableStateOf<MultiviewUi?>(null) }
    var mvPicker by remember { mutableStateOf<List<Pair<String, () -> Unit>>?>(null) }
    var mvMenu by remember { mutableStateOf(false) }
    var mvHint by remember { mutableStateOf(false) }
    val viewPRef = remember { java.util.concurrent.atomic.AtomicReference<PlayerView?>(null) }
    // Listeners and collectors set up above the multiview functions reach them through these (assigned below).
    // Hold OK inside the companion panel opens the two-game menu while two games are up (else Options, as before).
    companion.onHoldOk = { atUp ->
        if (mv != null) { if (atUp) mvMenu = true else state.runAfterOkUp { mvMenu = true } }
        else if (atUp) picker = true else state.runAfterOkUp { picker = true }
    }
    val mvEnd = remember { arrayOf<(Int, String?) -> Unit>({ _, _ -> }) }
    val mvGoneRef = remember { arrayOf<(String, String?) -> Boolean>({ _, _ -> false }) }
    // QA S2: the board warmer runs from the tile picker's opening until the last tile closes.
    var mvWarm by remember { mutableStateOf(false) }
    val warmer = remember { me.proctor.shieldplayer.game.BoardWarmer(me.proctor.shieldplayer.game.CompanionSource.Live(me.proctor.shieldplayer.game.CompanionPrefs(ctx))) }

    // Media3's own logs can include the stream URI (which holds the login). Turn them off.

    // Audio delay for lip sync (this device), picture mode per channel, and automatic stall recovery.
    val delayProc = remember { me.proctor.shieldplayer.DelayAudioProcessor().apply { delayMs = me.proctor.shieldplayer.PictureSound.delay(ctx) } }
    var audioDelay by remember { mutableIntStateOf(delayProc.delayMs) }
    var reconnecting by remember { mutableStateOf<String?>(null) }
    val checkingLogin by state.sync.awayChecking.collectAsState()
    val budget = remember { me.proctor.shieldplayer.RecoveryBudget() }
    var recoverToken by remember { mutableIntStateOf(0) }
    var pictureMode by remember(channels[index].streamId) { mutableIntStateOf(me.proctor.shieldplayer.PictureSound.mode(ctx, "live:" + channels[index].streamId)) }
    // 1.12: per-channel buffer and decoder settings (Settings > Advanced) and stream stats.
    val tuning = remember { me.proctor.shieldplayer.StreamTuning() }
    val stats = remember { me.proctor.shieldplayer.StreamStats() }
    // 1.18 Playback doctor: bytes in, the stall count, and what the stream arrives at against what it needs.
    val meter = remember { me.proctor.shieldplayer.ByteMeter() }
    val stalls = remember { me.proctor.shieldplayer.StallCounter() }
    val pause = remember { me.proctor.shieldplayer.PauseCycle() } // one count per pause (review MED 2)
    val rate = remember { me.proctor.shieldplayer.RateWindow() }
    val doctor = remember { me.proctor.shieldplayer.DoctorStore.of(ctx) }
    var advice by remember { mutableStateOf<me.proctor.shieldplayer.DoctorAdvice?>(null) }
    val upstream = remember {
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)
            .setTransferListener(meter)
        DefaultDataSource.Factory(ctx, http)
    }
    val playerUser = remember { Any() }
    val gatedUpstream = remember { me.proctor.shieldplayer.GatedDataSource.Factory(upstream, { slotRef.get() }, playerUser) }
    val gateA = remember { me.proctor.shieldplayer.PcmGate.Holder() } // 1.36: PCM only while two games play
    val player = remember {
        val renderers = me.proctor.shieldplayer.renderersWithDelay(ctx, delayProc, gateA).apply { setMediaCodecSelector(tuning.codecSelector); setEnableDecoderFallback(true) }
        ExoPlayer.Builder(ctx, renderers)
            .setTrackSelector(me.proctor.shieldplayer.catsEyeTrackSelector(ctx)) // 1.19.1: audio re-selected when HDMI audio changes
            .setLoadControl(tuning.loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(gatedUpstream, liveCaptionExtractors()))
            .build()
            .apply { playWhenReady = true; applyTrackDefaults(this, ctx); addAnalyticsListener(stats) }
    }
    // Living room #6: say so when none of the audio can play here, instead of playing silent (once per format).
    var audioWarned by remember { mutableStateOf<String?>(null) }
    // 1.29: the message comes with "Open in another player" beside it (AudioProblemCard), not as a toast.
    var audioCard by remember { mutableStateOf<String?>(null) }
    var audioCardClosed by remember { mutableIntStateOf(0) } // focus goes back to the player when the card closes
    // 1.19.1: only once the audio capabilities have settled (an HDMI re-sync reports none for a moment); new tracks
    // (the re-selection when they come back) cancel the wait.
    // Review 1.19.1 LOW 8: the wait restarts only when the problem itself changes, not on every track change.
    val audioNow = remember(tracksVersion) { audioProblem(player) }
    LaunchedEffect(audioNow) {
        audioNow ?: return@LaunchedEffect
        kotlinx.coroutines.delay(me.proctor.shieldplayer.AUDIO_SETTLE_MS)
        val msg = audioProblem(player) ?: return@LaunchedEffect
        if (msg != audioWarned) { audioWarned = msg; android.util.Log.w("CatsEye", msg); audioCard = msg; me.proctor.shieldplayer.ProblemLog.add(me.proctor.shieldplayer.ProblemLog.Kind.AUDIO, msg) }
    }
    LaunchedEffect(audioNow) { if (audioNow == null) audioCard = null } // a re-selection or another channel plays
    // 1.17 volume leveling (Settings > Audio) and this channel's own volume (Picture & sound), per profile.
    var volTick by remember { mutableIntStateOf(0) }
    val volKey = "l:" + (state.feedHeadOf(channel.streamId) ?: channel.streamId)
    val leveler = remember { me.proctor.shieldplayer.AudioLeveler(ctx, player, me.proctor.shieldplayer.AudioLevel.plan(false, me.proctor.shieldplayer.AudioLevel.Boost.OFF, 0)) }
    LaunchedEffect(volKey, volTick) {
        leveler.update(me.proctor.shieldplayer.AudioLevel.plan(me.proctor.shieldplayer.AudioLevel.leveling(ctx), me.proctor.shieldplayer.AudioLevel.boost(ctx),
            me.proctor.shieldplayer.AudioLevel.channelDb(ctx, state.profile?.id, volKey)))
    }
    // 1.15: frame rate matching, and which of a channel's duplicate feeds plays (with what each one showed).
    val rateMatch = rememberRateMatch(state, player)
    ProblemLogHook(player, channel.name, live = true) // 1.22: the problem log
    var feedId by remember { mutableStateOf<String?>(null) }
    val watchRef = remember { java.util.concurrent.atomic.AtomicReference<me.proctor.shieldplayer.FeedWatch?>(null) }
    var forcedFeed by remember { mutableStateOf<String?>(null) }
    var feedsOpen by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf<Triple<Int, Int, String>?>(null) }
    var testJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var testGen by remember { mutableIntStateOf(0) }
    val stepFailed = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    // 1.21 codec check: no decoder on this TV for any of the stream's video: stop and say so plainly instead of a
    // black screen. Review 1.21 B1: a track that only exceeds what the decoder declares still gets played (that's for
    // the decoder-error path below), so this never stops, or fails, a feed the TV can play. In a feed test a feed
    // with no decoder at all is a failed feed (it would otherwise "play" as sound only and come out neutral).
    LaunchedEffect(tracksVersion) {
        val f = videoProblem(player, allowExceeds = true, live = true) ?: return@LaunchedEffect
        if (testing != null) { watchRef.get()?.failed(); stepFailed.set(true); player.stop(); return@LaunchedEffect }
        if (error != null) return@LaunchedEffect
        android.util.Log.w("CatsEye", "Video format not supported: " + f.body.substringAfter("It's ").substringBefore(",")) // codec and size only
        me.proctor.shieldplayer.ErrorLog.add("live", "VIDEO_UNSUPPORTED")
        player.stop(); buffering = false
        error = f to "VIDEO_UNSUPPORTED"; overlayToken++
    }
    fun endWatch() {
        val w = watchRef.getAndSet(null) ?: return
        val now = System.currentTimeMillis()
        state.feeds.save(w, now) // app-level thread: survives the screen closing (M8)
    }
    /** Pause (M8): save what this feed showed so far, and keep watching it as a fresh stretch. */
    fun saveWatchSoFar() {
        val w = watchRef.get() ?: return
        endWatch()
        watchRef.set(me.proctor.shieldplayer.FeedWatch(w.streamId).also { if (player.playbackState == Player.STATE_READY) it.ready(System.currentTimeMillis()) })
    }
    // Stream info (Settings > Advanced, 1.17 cuts): on for every channel while the setting is on.
    val infoOn = remember { me.proctor.shieldplayer.LivePrefs.streamInfo(ctx) }
    var editing by remember { mutableStateOf(false) }
    var tick by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    var triedHls by remember { mutableStateOf(false) }
    /** The channel that has played since it was tuned (null while one is starting). */
    var readyId by remember { mutableStateOf<String?>(null) }
    // 1.18 (living room "black blip"): until a channel's first picture, its art stays up under the spinner.
    var firstFrame by remember { mutableStateOf(false) }
    /** What the stream arrives at and needs: measured, else what a debug test channel pretends. */
    fun rates(streamId: String): Pair<Long, Long> = me.proctor.shieldplayer.DemoMode.simulatedStall(streamId)
        ?: (rate.arrivingBps to (rate.neededBps.takeIf { it > 0 } ?: listOf(player.videoFormat?.bitrate ?: -1, player.audioFormat?.bitrate ?: -1).filter { it > 0 }.sum().toLong()))
    /** Remembers the last stream's numbers for the doctor page (when it ends, never on a timer). */
    fun saveLastStream() {
        val ch = channels.getOrNull(index) ?: return
        val (a, n) = rates(ch.streamId)
        doctor.saveLast(me.proctor.shieldplayer.LastStream(ch.name, a, n, System.currentTimeMillis() / 1000))
    }
    /** A rebuffer or freeze on the playing channel. The third in two minutes brings up the doctor's line. */
    fun noteStall() {
        if (me.proctor.shieldplayer.BuildConfig.DEBUG) android.util.Log.d("CatsEye", "doctor: stall (ready=${readyId == channels[index].streamId}, recent=${stalls.recent})")
        if (testing != null || readyId != channels[index].streamId) return
        if (!stalls.stall(System.currentTimeMillis())) return
        val ch = channels[index]
        val (arriving, needed) = rates(ch.streamId)
        val buf = tuning.buffer
        val fid = feedId
        val byHand = me.proctor.shieldplayer.LivePrefs.buffer(ctx, ch.streamId) != me.proctor.shieldplayer.BufferPreset.NORMAL
        scope.launch {
            // A buffer set by hand wins: the doctor neither records nor raises this channel then (review MED 3).
            val raisedNow = if (byHand) false else withContext(Dispatchers.IO) { doctor.episode(ch.streamId) }
            val link = withContext(Dispatchers.IO) { me.proctor.shieldplayer.NetLinkReader.read(ctx) }
            if (channels.getOrNull(index)?.streamId != ch.streamId) return@launch // zapped meanwhile
            val lighter = me.proctor.shieldplayer.Doctor.lighterFeed(state.feeds.groupOf(ch.streamId), fid) { state.feeds.record(it) }
            advice = me.proctor.shieldplayer.Doctor.advise(link, arriving, needed, buf, lighter?.let { it.streamId to it.name }, raisedNow, bufferSetByHand = byHand)
            me.proctor.shieldplayer.ErrorLog.add("live", "doctor:" + advice?.fix?.name)
        }
    }
    fun applyFix(a: me.proctor.shieldplayer.DoctorAdvice) {
        val ch = channels[index]
        advice = null
        when (a.fix) {
            me.proctor.shieldplayer.DoctorFix.LIGHTER_FEED -> state.feeds.groupOf(ch.streamId)?.let { g ->
                state.feeds.setPick(g, a.feedId)
                state.showToast("This channel now plays ${g.members.firstOrNull { it.streamId == a.feedId }?.name ?: "a lighter feed"}")
            }
            me.proctor.shieldplayer.DoctorFix.BIGGER_BUFFER -> { doctor.raise(ch.streamId); state.showToast("Bigger buffer on for ${ch.name}") }
            me.proctor.shieldplayer.DoctorFix.RECONNECT -> state.showToast("Reconnecting\u2026")
        }
        retryToken++ // same lease, same slot: a retune picks up the feed or the buffer
    }

    DisposableEffect(Unit) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(s: Int) {
                buffering = s == Player.STATE_BUFFERING
                if (s == Player.STATE_BUFFERING) { watchRef.get()?.rebuffer(System.currentTimeMillis()); if (pause.buffering()) noteStall() }
                if (s == Player.STATE_READY) {
                    pause.ready()
                    watchRef.get()?.ready(System.currentTimeMillis())
                    error = null
                    readyId = channels.getOrNull(index)?.streamId
                }
            }

            override fun onPlayerError(e: PlaybackException) {
                val ch = channels[index]
                // 1.36: tile A's decoder failed with two games up: the other game carries on as the one game.
                if (mv != null && me.proctor.shieldplayer.TileDecoderPolicy.isDecoderFailure(e.errorCode)) {
                    me.proctor.shieldplayer.ErrorLog.add("multiview", "tile-a " + e.errorCodeName)
                    mvEnd[0](1, me.proctor.shieldplayer.TileDecoderPolicy.MESSAGE); return
                }
                // Test feeds: a feed that won't play is a result, not something to recover from.
                if (testing != null) { watchRef.get()?.failed(); stepFailed.set(true); player.stop(); return }
                // The usual handling: HLS, reconnect, message.
                val fid = feedId ?: ch.streamId
                val demoUri = DemoMode.streamUri(ctx, playCreds ?: creds, fid)
                // 1.21 codec check, after a real decoder error (strict: exceeds counts as can't play now). First, so a
                // video this TV can't decode isn't loaded a second time as m3u8 (review 1.21 N4).
                val undecodable = if (me.proctor.shieldplayer.VideoSupport.isDecoderError(e.errorCode)) videoProblem(player, allowExceeds = false, live = true) else null
                if (undecodable != null) {
                    buffering = false
                    watchRef.get()?.failed()
                    me.proctor.shieldplayer.ErrorLog.add("live", e.errorCodeName)
                    error = undecodable to e.errorCodeName; overlayToken++
                } else if (!triedHls && demoUri == null) {
                    triedHls = true
                    pause.restart() // the fallback's buffering is the app's own
                    player.setMediaItem(MediaItem.Builder().setUri(Xtream.streamUrl(playCreds ?: creds, fid, "m3u8")).setMimeType(MimeTypes.APPLICATION_M3U8).build())
                    player.prepare()
                } else if (recoverable(e) && budget.canTry()) {
                    // Network drop or decoder hiccup: reconnect and rejoin live instead of showing an error.
                    me.proctor.shieldplayer.ErrorLog.add("live", e.errorCodeName)
                    recoverToken++
                } else {
                    buffering = false
                    watchRef.get()?.failed()
                    me.proctor.shieldplayer.ErrorLog.add("live", e.errorCodeName)
                    // Map the real signal (HTTP status, network, a fresh account check) to a clear message.
                    // 1.34.2: right after our own stream dropped, "Reconnecting…" and a quiet re-check before blaming another device.
                    val wasOpen = firstFrame
                    scope.launch {
                        val f = explainPlayback(state, e, ch.streamId, wasOpen) { reconnecting = if (it) "Reconnecting\u2026" else null }
                        if (channels.getOrNull(index)?.streamId != ch.streamId) return@launch // zapped away meanwhile
                        if (f == null) retryToken++ else { error = f to e.errorCodeName; overlayToken++ }
                    }
                }
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) { tracksVersion++ }
            override fun onRenderedFirstFrame() { firstFrame = true }
        }
        player.addListener(listener)
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(st: Int) { if (st == Player.STATE_READY) { reconnecting = null; budget.ready(System.currentTimeMillis()); me.proctor.shieldplayer.LimitGrace.shared.streamOpen(System.currentTimeMillis()) } else budget.unhealthy() }
        })
        onDispose {
            testJob?.cancel()
            saveLastStream()
            endWatch()
            player.removeListener(listener)
            leveler.release() // never leak an audio effect
            releaseAfterFrame(player, "live") // 1.22 item 7c: never wait on the release to leave
            me.proctor.shieldplayer.Pip.liveAspect = null
        }
    }

    // Start (or switch to) the selected channel.
    // Stall watch: no progress for 10 s while it should be playing counts as a freeze.
    LaunchedEffect(channel.streamId, retryToken, recoverToken) {
        val d = me.proctor.shieldplayer.StallDetector(10_000)
        while (true) {
            delay(1_000)
            val playing = player.playWhenReady && error == null && player.playbackState != Player.STATE_IDLE
            budget.tick(System.currentTimeMillis())
            if (player.playbackState == Player.STATE_READY) player.videoFormat?.let { f ->
                watchRef.get()?.sample(f.height, rateMatch.fps.result ?: f.frameRate, me.proctor.shieldplayer.StreamInfo.codecName(f.sampleMimeType, null), stats.measuredBps)
            }
            if (testing != null) continue // a test step has its own deadline
            rate.sample(System.currentTimeMillis(), meter.total, player.bufferedPosition)
            // Debug test channel "Test: keeps pausing": a pretend pause every 15 s, so the doctor can be seen without a bad network.
            if (me.proctor.shieldplayer.DemoMode.simulatedStall(channels[index].streamId) != null && player.playbackState == Player.STATE_READY &&
                System.currentTimeMillis() / 1000 % 15 == 0L) noteStall()
            if (d.tick(player.currentPosition, System.currentTimeMillis(), playing)) {
                me.proctor.shieldplayer.ErrorLog.add("live", "stall"); me.proctor.shieldplayer.ProblemLog.add(me.proctor.shieldplayer.ProblemLog.Kind.STALL, "Live picture froze (stall)"); watchRef.get()?.rebuffer(System.currentTimeMillis()); if (pause.freeze()) noteStall(); recoverToken++; break
            }
        }
    }
    // Reconnect with backoff (1, 2, 4, 8 s), rejoining the live edge. The count resets only after a minute of good
    // playback, with an overall cap per channel; after that, the friendly error.
    LaunchedEffect(channel.streamId, retryToken) { budget.reset() }
    LaunchedEffect(recoverToken) {
        if (recoverToken == 0) return@LaunchedEffect
        if (!budget.canTry()) {
            reconnecting = null; buffering = false
            error = me.proctor.shieldplayer.Errors.friendly(me.proctor.shieldplayer.ErrorKind.UNREACHABLE) to "recovery"
            overlayToken++
            return@LaunchedEffect
        }
        if (testing != null || !guard.mayTune()) return@LaunchedEffect // a test step has its own handling (M1)
        reconnecting = "Reconnecting\u2026"
        val gen = testGen; val at = tunes[0]
        delay(budget.use())
        // 1.48: tuned meanwhile (a channel change, a reminder): that one has already been prepared, so it isn't prepared again.
        if (tunes[0] != at) { reconnecting = null; return@LaunchedEffect }
        // A test started (or the app left the screen) during the backoff: never reconnect beside it (M1).
        if (testGen != gen || testing != null || !guard.mayTune()) { reconnecting = null; return@LaunchedEffect }
        pause.restart() // the reconnect's buffering is the app's own, never a second pause
        player.stop(); player.prepare(); player.seekToDefaultPosition(); player.playWhenReady = true
    }

    // The hub let this TV's lease go (and it couldn't be re-taken): ask again rather than keep streaming on a login someone else may get.
    LaunchedEffect(Unit) {
        state.sync.leaseLost.collect { id -> if (mvGoneRef[0](id, null)) return@collect; if (id == leaseId) { slotRef.getAndSet(null)?.release(); leaseId = null; playCreds = null; if (guard.mayTune()) { state.showToast("Getting the stream slot back\u2026"); retryToken++ } } }
    }
    // 1.17: a priority TV took this login. The slot is already released (StreamGate); stop at once and say where it went.
    var movedBy by remember { mutableStateOf<String?>(null) }
    var movedWaiting by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        state.sync.leaseRevoked.collect { r -> if (mvGoneRef[0](r.handle, r.by)) return@collect; if (r.handle == leaseId) {
            slotRef.getAndSet(null)?.release(); player.stop(); buffering = false; reconnecting = null
            leaseId = null; playCreds = null; movedBy = r.by; movedWaiting = false
        } }
    }
    LaunchedEffect(movedWaiting) {
        // "Try again": ask now, then every 30 s while the message is up; resume on this channel when one frees up.
        while (movedWaiting && guard.mayTune()) {
            when (val a = state.sync.acquire(creds, "live")) {
                is me.proctor.shieldplayer.sync.SyncManager.Access.Ok -> {
                    // M1: the app may have left the screen while acquire() waited; never hold a lease off screen.
                    if (!guard.mayTune()) { state.sync.release(a.leaseId); return@LaunchedEffect }
                    val ns = me.proctor.shieldplayer.StreamSlot("live")
                    playCreds = a.creds; leaseId = a.leaseId; slotRef.getAndSet(ns)?.release(); state.sync.bindSlot(a.leaseId, ns)
                    a.note?.let(state::showToast)
                    movedBy = null; movedWaiting = false; retryToken++
                }
                is me.proctor.shieldplayer.sync.SyncManager.Access.Busy -> {
                    // 1.50: asking again won't change this one; only the person knows. Its card takes over.
                    if (a.retry == me.proctor.shieldplayer.sync.AwayWords.ANYWAY) {
                        error = me.proctor.shieldplayer.Friendly(me.proctor.shieldplayer.ErrorKind.STREAM_LIMIT, a.message, a.body, a.retry) to "lease"
                        movedBy = null; movedWaiting = false; overlayToken++
                        return@LaunchedEffect
                    }
                    delay(StreamWords.RETRY_MS)
                }
            }
        }
    }

    // 1.48: by the channel, not its place in the list: another list's channel in the same place is tuned, and the channel
    // already playing isn't started over because it sits somewhere else in the new list.
    LaunchedEffect(channel.streamId, retryToken) {
        val ch = channels[index]
        // Off screen (H1): nothing tunes, re-takes a lease or opens a stream until the app is back in front.
        if (!guard.mayTune() || movedBy != null) return@LaunchedEffect
        error = null
        if (playCreds == null || slotRef.get() == null) {
            when (val a = state.sync.acquire(creds, "live")) {
                is me.proctor.shieldplayer.sync.SyncManager.Access.Ok -> {
                    if (!guard.mayTune()) { state.sync.release(a.leaseId); return@LaunchedEffect }
                    playCreds = a.creds; leaseId = a.leaseId
                    me.proctor.shieldplayer.StreamSlot("live").let { ns -> slotRef.getAndSet(ns)?.release(); state.sync.bindSlot(a.leaseId, ns) }
                    a.note?.let(state::showToast)
                }
                is me.proctor.shieldplayer.sync.SyncManager.Access.Busy -> {
                    player.stop(); buffering = false
                    error = me.proctor.shieldplayer.Friendly(me.proctor.shieldplayer.ErrorKind.STREAM_LIMIT, a.message, a.body, a.retry) to "lease"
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
            error = (explainPlayback(state, null, ch.streamId) ?: me.proctor.shieldplayer.Errors.friendly(me.proctor.shieldplayer.ErrorKind.PLAYBACK)) to "simulated"
            overlayToken++
            return@LaunchedEffect
        }
        // Duplicate feeds (1.15): the viewer's pick, else the best known, else this entry. A test step forces one.
        saveLastStream()
        endWatch()
        val group = state.feeds.groupOf(ch.streamId)
        val feed = forcedFeed?.let { id -> group?.members?.firstOrNull { it.streamId == id } } ?: state.feeds.feedFor(ch)
        feedId = feed.streamId
        if (group != null) watchRef.set(me.proctor.shieldplayer.FeedWatch(feed.streamId))
        buffering = true
        triedHls = false
        readyId = null
        firstFrame = false
        overlayToken++
        // 1.18: the viewer's per-channel buffer wins; else the doctor's bigger one for a channel that keeps pausing.
        tuning.use(me.proctor.shieldplayer.effectiveBuffer(me.proctor.shieldplayer.LivePrefs.buffer(ctx, ch.streamId), doctor.raised(ch.streamId)),
            me.proctor.shieldplayer.LivePrefs.decoder(ctx, ch.streamId))
        stats.reset()
        rate.reset()
        if (testing == null) stalls.tuned(System.currentTimeMillis())
        pause.reset()
        player.playWhenReady = true
        val demoUri = DemoMode.streamUri(ctx, pc, feed.streamId)
        val direct = android.net.Uri.parse(demoUri ?: Xtream.streamUrl(pc, feed.streamId, "ts"))
        val item = if (demoUri != null) {
            player.repeatMode = Player.REPEAT_MODE_ONE
            MediaItem.Builder().setUri(demoUri).setMimeType(MimeTypes.VIDEO_MP2T).build()
        } else {
            player.repeatMode = Player.REPEAT_MODE_OFF
            MediaItem.Builder().setUri(direct).setMimeType(MimeTypes.VIDEO_MP2T).build()
        }
        tunes[0]++
        player.setMediaItem(item)
        player.prepare()
        if (UiProbe.on) UiProbe.values["tuned"] = "${ch.streamId} at ${System.nanoTime()}" // tests: which channel was started, and when
        // 1.36 (QA N3): never a display mode switch with two games up (two streams can't both own the mode).
        if (testing == null && mv == null) rateMatch.streamStarted(live = true) else rateMatch.fps.reset() // a test step: measure, never switch
        // Guide: wait a moment so fast zapping doesn't fire a request per channel.
        delay(450)
        val nowSec = System.currentTimeMillis() / 1000
        // Guide data first (XMLTV cache); otherwise the short EPG fallback fills in and this recomposes.
        state.guide.requestFallback(ch)
    }

    // Only channels actually watched (about 10 s of playback) go into Recently watched, not every zap stop.
    LaunchedEffect(readyId, channel.streamId) {
        if (readyId == channel.streamId) {
            delay(10_000)
            state.markWatched(channels[index])
        }
    }

    LaunchedEffect(overlayToken) {
        overlayVisible = true
        delay(OVERLAY_MS)
        overlayVisible = false
    }

    LaunchedEffect(picker, numberPad, editing, feedsOpen, otherGames, advice, mvMenu, mvPicker == null, me.proctor.shieldplayer.FocusNudge.n) { if (!picker && !numberPad && !editing && !feedsOpen && !otherGames && !mvMenu && mvPicker == null && (advice == null || companion.open)) runCatching { focus.requestFocus() } }
    LaunchedEffect(audioCardClosed) { if (audioCardClosed > 0) runCatching { focus.requestFocus() } }
    LaunchedEffect(channel.streamId) { advice = null } // a new channel: the old channel's advice doesn't apply
    LaunchedEffect(error, testing) { if (error != null || testing != null) advice = null }
    // Stream info: tick once a second.
    LaunchedEffect(infoOn) {
        while (infoOn) { tick = System.currentTimeMillis(); delay(1_000) }
    }
    // Picture-in-picture: offered while something is playing; the stream stops when the app leaves the screen.
    LaunchedEffect(readyId, error, mv) {
        // Not for a PIN-locked profile: its picture shouldn't sit over other apps. 1.36: never with two games up.
        me.proctor.shieldplayer.Pip.liveAspect = if (mv == null && readyId != null && error == null && state.profile?.pin.isNullOrEmpty()) (player.videoSize.width to player.videoSize.height) else null
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            // Off screen (Home, or the picture-in-picture window closed): stop the stream and give the login back.
            // The guard goes first, so a cancelled feed test's cleanup can't retune behind the launcher (H1).
            if (e == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) saveWatchSoFar() // M8: a pause (or PiP) keeps what was seen
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                // 1.36: tile B's ask is cancelled and its login released first; never picture in picture with two games.
                if (mv != null) mvEnd[0](0, null)
                guard.onStop()
                testJob?.cancel(); testJob = null; testing = null; forcedFeed = null; endWatch()
                player.stop()
                leveler.pause()
                giveBackLogin()
            }
            if (e == androidx.lifecycle.Lifecycle.Event.ON_START && guard.stopped) { guard.onStart(); leveler.resume(); retryToken++ }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    // The screen saver stays away while this plays, tunes or reconnects: one game or two, whole, in the corner or in a small window.
    KeepScreenOn(channel.streamId) { listOfNotNull(ScreenAwake.of(player, stopped = error != null || movedBy != null), mv?.let { ScreenAwake.of(it.b.player) }) }
    LaunchedEffect(notice) { if (notice != null) { delay(2500); notice = null } }
    DisposableEffect(Unit) { onDispose { state.lastLive = channels.getOrNull(index) } }
    // 1.36: the player leaving with two games up (any way out) stops tile B and gives its login back.
    DisposableEffect(Unit) { onDispose { mv?.let { m -> m.b.stop(); m.session.closeB(); m.teardown(); MultiviewHooks.state = "one" } } }

    /**
     * Test feeds (1.15): plays each of this channel's feeds for a few seconds, one at a time, on the login this
     * player already holds. Never a second connection: the previous feed is stopped, and the provider given a
     * second to see it close, before the next one opens. Back stops it.
     */
    fun startFeedTest() {
        if (testJob?.isActive == true) return
        val start = index
        val g = state.feeds.groupOf(channels[start].streamId) ?: return
        guard.testStarted(); testGen++
        testJob = scope.launch {
            var finished = false
            try {
                var w = 0
                while (playCreds == null && w < 10_000) { delay(250); w += 250 } // the stream's own lease
                if (playCreds == null) return@launch
                for ((i, m) in g.members.withIndex()) {
                    testing = Triple(i + 1, g.size, m.name)
                    endWatch(); player.stop()
                    delay(1_000)
                    stepFailed.set(false); forcedFeed = m.streamId; retryToken++
                    var t = 0
                    while (t < 12_000 && player.playbackState != Player.STATE_READY && !stepFailed.get()) { delay(250); t += 250 }
                    if (player.playbackState == Player.STATE_READY) delay(5_000)
                    else if (!stepFailed.get()) watchRef.get()?.failed()
                    endWatch()
                }
                val best = state.feeds.ranked(g).first()
                val pick = state.feeds.pick(g)
                state.showToast(if (pick != null) "Tested ${g.size} feeds. Your pick stays on." else "Tested ${g.size} feeds. Best: ${best.name}")
                finished = true
            } finally {
                testing = null; forcedFeed = null
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    runCatching { endWatch(); player.stop() }
                    delay(1_000)
                }
                // Back to the best (or the viewer's pick) on this channel; never after ON_STOP cancelled it (H1).
                if (guard.retuneAfterTest(index == start, finished)) retryToken++
            }
        }
    }
    // A test asked for from a list (Hold OK > Feeds > Test feeds) starts once this player has opened.
    LaunchedEffect(Unit) {
        if (state.feeds.pendingTest != null && state.feeds.pendingTest == channels[index].streamId) { state.feeds.pendingTest = null; startFeedTest() }
    }
    BackHandler(enabled = testing != null && !feedsOpen) { guard.stopTestByBack(); testJob?.cancel() }
    BackHandler(enabled = !picker && !editing && !feedsOpen && !otherGames && testing == null && audioCard == null) { ExitTiming.backAt = android.os.SystemClock.uptimeMillis(); state.closePlayer(p.copy(channels = channels, index = index), channels[index]) }
    // 1.36: with two games (companion closed), Back is back to one game: the heard one, the other login released.
    BackHandler(enabled = mv != null && !companion.open && !mvMenu && mvPicker == null) { mv?.let { m -> mvEnd[0](m.heard, null) } }
    /** 1.29: hands this channel's stream (the URL the player already has) to another app; the player closes first. */
    fun openElsewhere() {
        val ch = channels[index]
        me.proctor.shieldplayer.ExternalPlayer.open(ctx, player.currentMediaItem?.localConfiguration?.uri?.toString(), ch.name) {
            state.closePlayer(p.copy(channels = channels, index = index), ch)
        }?.let { state.showToast(it) }
    }
    fun canOpenElsewhere() = me.proctor.shieldplayer.ExternalPlayer.usable(player.currentMediaItem?.localConfiguration?.uri?.toString())
    // 1.48: a picture this TV can't decode: another player may, so that's what OK does (trying again here can't work).
    val videoBad = me.proctor.shieldplayer.VideoSupport.isUnsupported(error?.first)
    val elsewhere = remember(videoBad, error) { videoBad && me.proctor.shieldplayer.ExternalPlayer.takers(ctx, player.currentMediaItem?.localConfiguration?.uri?.toString()) }

    fun switchTo(list: List<Channel>, i: Int, title: String) {
        previous = Triple(channels, index, listTitle)
        // Living room review #7: a one-channel list (the seeded last channel, say) surfs the full lineup.
        val surf = me.proctor.shieldplayer.SurfList.resolve(title, list, i, state::surfLineup)
        channels = surf.channels
        listTitle = surf.title
        index = surf.index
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

    /** What the TV shows of a game: ESPN's snapshot from the channel's panel delay ago (no spoilers), else nothing. */
    fun shownGame(stop: me.proctor.shieldplayer.game.GameStop) =
        stop.game?.let { me.proctor.shieldplayer.game.GameData.fresh(it.id, companionPrefs.delayS(stop.channel.streamId) * 1000L) }?.takeIf { it.state != "pre" }

    /** 1.23: the live games, one best feed each, in the owner's order (GameZap.ring). Off the main thread. */
    suspend fun buildRing(mode: AppState.RingFor): Pair<List<me.proctor.shieldplayer.game.GameStop>, Set<me.proctor.shieldplayer.game.ExtraBoard>> {
        // 1.31: the same pass the schedule cards use (AppState.liveSportsCards), so both tune the same feed.
        val on = channels.getOrNull(index)
        val parts = withContext(Dispatchers.IO) { state.ringParts(on, { companionPrefs.delayS(it.streamId) * 1000L }, mode) }
        val bets = withContext(Dispatchers.IO) { me.proctor.shieldplayer.game.FeedParse.bets(state.sync.feed("bets")) }
        val fan = withContext(Dispatchers.IO) { me.proctor.shieldplayer.game.FeedParse.fantasy(state.sync.feed("fantasy")) }
        return me.proctor.shieldplayer.game.GameZap.ring(parts.cards, { card -> state.pickFeed(card)
        }, bets?.rows.orEmpty().filter { me.proctor.shieldplayer.game.BetsPlan.open(it) }.map { it.ticker },
            fan?.rows.orEmpty().filter { !it.opp && it.starter }.map { it.proTeam }.toSet(),
            // Ordered by the scores the TV shows (review B 9): the panel delay of each game's feed (1.49: its own, not the
            // default, so the order is never ahead of the card), else no score.
            shown = { st -> shownGame(st) ?: me.proctor.shieldplayer.game.GameZap.hideScore(st.game!!) },
            myTeam = { g -> isMyTeamGame(state, g) }, others = parts.others, watching = parts.watching, keep = parts.keep) to parts.wants
    }

    fun delayMs(ch: Channel) = companionPrefs.delayS(ch.streamId) * 1000L

    fun shownScore(stop: me.proctor.shieldplayer.game.GameStop) = me.proctor.shieldplayer.game.GameZap.shownScore(stop, delayMs(stop.channel))

    /** Tunes a game on the ring: its best feed, the ring as the channel list, and a small score toast. */
    fun tuneStop(st: me.proctor.shieldplayer.game.GameStop) {
        if (channels.getOrNull(index)?.streamId != st.channel.streamId) {
            companion.keepOpen = companion.open // from the companion: it stays open on the new game
            previous = Triple(channels, index, listTitle)
            // 1.49: the card that was pressed, found by what it is: the ring may have been rebuilt since the row drew it.
            val at = me.proctor.shieldplayer.game.GameZap.tuneList(ring, st)
            channels = at.first
            listTitle = "Live games"
            index = at.second
        }
        gameOrigin = true
        overlayToken++
        state.showToast(me.proctor.shieldplayer.game.GameZap.toast(st, shownScore(st)))
    }

    fun zap(delta: Int) {
        if (channels.size < 2) { overlayToken++; return }
        previous = Triple(channels, index, listTitle)
        val was = channels[index].streamId
        index = Math.floorMod(index + delta, channels.size)
        if (channels[index].streamId == was) overlayToken++ // the same channel listed twice: nothing to tune, but the panel moves on
    }

    // ---------------------------------------------------------------- 1.36 multiview (spec.md "1.36")
    fun mvTuneEngine(m: MultiviewUi, tile: Int) {
        val ch = if (tile == 0) channels[index] else m.b.channel ?: return
        val title = state.guide.nowNext(ch, System.currentTimeMillis() / 1000)?.now?.title
        m.engines[tile].tune(ch.streamId, ch.name, title, if (tile == 0) listTitle else m.b.listTitle)
    }

    /** After any model change: views, volumes, the panel's game, a redraw, and the spoken "Now hearing". */
    fun mvApply(m: MultiviewUi, e: me.proctor.shieldplayer.SwapController.Effect?, swapped: Boolean) {
        if (e?.retarget == true) m.bindViews(player)
        m.applyVolumes(leveler)
        companion.game = m.heardEngine.game; companion.choices = m.heardEngine.choices
        m.bump()
        if (swapped) {
            m.swapSeq++
            val name = if (m.heard == 0) channels[index].name else m.b.channel?.name.orEmpty()
            viewPRef.get()?.announceForAccessibility("Now hearing $name")
        }
    }

    fun mvSwap(m: MultiviewUi, at: Long) { m.swapAt = at; mvApply(m, m.model.swap(), swapped = true) }

    /** Back to one game. [keep] 0: tile A stays; 1: the heard tile B's channel moves to tile A's login and player. */
    fun endMultiview(keep: Int, msg: String?) {
        val m = mv ?: return
        val chB = m.b.channel; val listB = m.b.channels; val idxB = m.b.index; val titleB = m.b.listTitle
        // Tile A's player back in view P before tile B's player goes.
        viewPRef.get()?.player = player
        m.b.stop()
        m.session.closeB()
        m.teardown()
        mv = null; mvMenu = false; mvPicker = null; mvWarm = false
        companion.open = false; companion.game = null // matched afresh for the one game left, so the panel does what the settings say
        gateA.gate?.set(false) // passthrough returns on one game
        leveler.muted = false
        me.proctor.shieldplayer.ui.MultiviewHooks.state = "one"
        if (keep == 1 && chB != null && listB.isNotEmpty()) { switchTo(listB, idxB, titleB.ifEmpty { "Channels" }); retryToken++ }
        msg?.let { state.showToast(it) }
    }

    /**
     * A tile's lease was revoked or lost while two games were up. Tile B: back to tile A with a toast. Tile A: tile B's
     * login carries on as the one game (MultiviewSession moved it), tuned in this player. True when it was a tile's.
     */
    fun mvGone(handle: String, by: String?): Boolean {
        val m = mv ?: return false
        val why = by?.let { "moved to $it" } ?: "lost its stream slot"
        val wasB = m.session.b?.leaseId == handle
        val bLease = m.session.b?.leaseId; val bSlot = m.session.b?.slot; val bCreds = m.b.creds
        val c = m.session.onGone(handle) ?: return false
        if (wasB) { endMultiview(0, "Your other game $why."); return true }
        // Tile A went: adopt tile B's lease, slot and login here, then play tile B's channel on it.
        m.b.slotRef.set(null) // the slot now belongs to this player; teardown must not release it
        if (!c.last && bLease != null && bSlot != null && bCreds != null) {
            leaseId = bLease; playCreds = bCreds; slotRef.set(bSlot)
            endMultiview(1, "Your other game $why. Keeping this one.")
            return true
        }
        // QA N6: tile A went while tile B was still being asked for: no game is left, so it's the full Stream moved
        // card (or the lost-slot retry), exactly as with one game.
        slotRef.getAndSet(null)?.release(); leaseId = null; playCreds = null
        endMultiview(0, null)
        player.stop(); buffering = false; reconnecting = null
        if (by != null) { movedBy = by; movedWaiting = false } else if (guard.mayTune()) { state.showToast("Getting the stream slot back\u2026"); retryToken++ }
        return true
    }

    mvEnd[0] = ::endMultiview
    mvGoneRef[0] = ::mvGone

    /** Hold OK > Watch side by side > a channel: tile B on the hub's second login (1.35's MultiviewSession). */
    fun startMultiview(listB: List<Channel>, idxB: Int, titleB: String) {
        if (mv != null) return
        val slotA = slotRef.get() ?: run { state.showToast("Start this channel first, then add a second game."); return }
        val formatA = player.videoFormat?.let { me.proctor.shieldplayer.DecoderProbe.Format(it.sampleMimeType ?: "", it.width, it.height) }
        val own = creds
        val sess = me.proctor.shieldplayer.sync.MultiviewSession(scope,
            acquireB = { tileA, onWait ->
                // QA N8: the stand-in only ever answers for a demo login (tests and the debug emulator soak).
                MultiviewHooks.acquireForTests?.takeIf { me.proctor.shieldplayer.DemoMode.isDemo(own.server) }?.invoke() ?: state.sync.acquireMultiview(own, tileA, probe = {
                    // Debug demo logins run on an emulator, whose decoders aren't the TV's: the probe is for real TVs.
                    me.proctor.shieldplayer.DemoMode.isDemo(own.server) ||
                        me.proctor.shieldplayer.DecoderProbe.probe(formatA, me.proctor.shieldplayer.DecoderProbe.Device) is me.proctor.shieldplayer.DecoderProbe.Answer.Ok
                }, onWait = onWait)
            },
            release = state.sync::release, bindSlot = state.sync::bindSlot, setRole = state.sync::setTileRole)
        sess.adoptA(leaseId, slotA)
        val m = MultiviewUi(ctx, sess, me.proctor.shieldplayer.game.CompanionSource.Live(companionPrefs))
        m.viewP = viewPRef.get()
        m.b.channels = listB; m.b.index = idxB.coerceIn(0, (listB.size - 1).coerceAtLeast(0)); m.b.listTitle = titleB
        m.idle.start(System.currentTimeMillis())
        companion.open = false
        gateA.gate?.set(true)
        // QA N7: no reselectAudio here. PcmGate.set tells the renderer its sink's capabilities changed, and the track
        // selector (allowInvalidateSelectionsOnRendererCapabilitiesChange) re-selects the audio on its own; a forced
        // reselect would reload the stream once more. The receiver itself is a living room check.
        mv = m
        mvTuneEngine(m, 0); mvTuneEngine(m, 1)
        mvApply(m, null, swapped = false)
        val hints = ctx.getSharedPreferences("multiview", android.content.Context.MODE_PRIVATE)
        val seen = hints.getInt("hint_sessions", 0)
        mvHint = seen < 3
        if (seen < 3) hints.edit().putInt("hint_sessions", seen + 1).apply()
        me.proctor.shieldplayer.ui.MultiviewHooks.state = "starting"
        watchTileB(m, onFail = { why -> if (mv === m) endMultiview(0, why) }, onRetry = {
            scope.launch { delay(2_000L * m.b.retries); if (mv === m) m.b.play(ctx) }
        })
        sess.openB { st ->
            if (mv !== m) return@openB
            when (st) {
                me.proctor.shieldplayer.sync.MultiviewSession.BState.Idle -> Unit
                is me.proctor.shieldplayer.sync.MultiviewSession.BState.Waiting ->
                    m.b.status = if (st.waitS == null) "Starting\u2026" else "Starting\u2026 waiting for the other TV to stop (${st.waitS} s)"
                is me.proctor.shieldplayer.sync.MultiviewSession.BState.Playing -> {
                    m.b.creds = st.creds
                    m.b.slotRef.set(sess.b?.slot)
                    m.b.leveler.update(me.proctor.shieldplayer.AudioLevel.plan(me.proctor.shieldplayer.AudioLevel.leveling(ctx), me.proctor.shieldplayer.AudioLevel.boost(ctx),
                        me.proctor.shieldplayer.AudioLevel.channelDb(ctx, state.profile?.id, "l:" + (m.b.channel?.let { state.feedHeadOf(it.streamId) ?: it.streamId } ?: ""))))
                    m.b.play(ctx)
                    me.proctor.shieldplayer.ui.MultiviewHooks.state = "two"
                }
                is me.proctor.shieldplayer.sync.MultiviewSession.BState.Failed -> endMultiview(0, st.message)
            }
        }
    }

    /** Tile B's channel changes (zap, a typed number): same lease, same slot, a retune. */
    fun mvZapB(m: MultiviewUi, delta: Int) {
        if (m.b.channels.size < 2) return
        m.b.index = Math.floorMod(m.b.index + delta, m.b.channels.size)
        if (m.b.creds != null) m.b.play(ctx)
        mvTuneEngine(m, 1); m.bump()
    }

    /** The picker for tile B: live games first, then Favorites, then this list (never tile A's own channel). */
    fun openMvPicker() {
        val aId = channels[index].streamId
        mvWarm = true
        scope.launch {
            // 1.49: the extra scoreboards get two seconds, side by side. 1.49.1: past that, events still waiting on one are left out.
            val wants = runCatching { buildRing(AppState.RingFor.OPENING).second }.getOrDefault(emptySet())
            if (wants.isNotEmpty()) { val reads = wants.map { b -> scope.launch(Dispatchers.IO) { runCatching { state.readBoards(setOf(b)) } } }; kotlinx.coroutines.withTimeoutOrNull(2_000) { reads.forEach { it.join() } } }
            val stops = runCatching { buildRing(AppState.RingFor.OPEN).first }.getOrDefault(emptyList())
            val items = ArrayList<Pair<String, () -> Unit>>()
            val seen = HashSet<String>().apply { add(aId) }
            val aGame = companion.game?.id
            val games = me.proctor.shieldplayer.game.GameZap.second(stops, aId, aGame) { me.proctor.shieldplayer.game.GameZap.over(it, delayMs(it.channel)) }.filter { seen.add(it.channel.streamId) }.take(12)
            if (games.isNotEmpty()) items += MENU_HEADER + "Live games" to {}
            games.forEach { st ->
                val shown = shownGame(st)
                // Design pass: the period on live rows ("DEN 22 · KC 31 · 4th"), spoiler-delayed like every score.
                val line = shown?.let { g -> "${g.scoreLine} · ${g.detail.substringAfterLast(" - ")}" }
                    ?: shownScore(st)?.let { "${it.line} · ${it.period}" } ?: st.name
                items += me.proctor.shieldplayer.game.GameZap.row(line, st.channel.name) to { startMultiview(stops.map { it.channel }, stops.indexOf(st), "Live games") }
            }
            val lineup = state.surfLineup()
            val favs = state.favorites.mapNotNull { id -> lineup.firstOrNull { it.streamId == id } }.filter { seen.add(it.streamId) }.take(12)
            if (favs.isNotEmpty()) items += MENU_HEADER + "Favorites" to {}
            // 1.48: the favorites as the second game's list, so its Up, Down and Next channel go somewhere.
            favs.forEachIndexed { i, ch -> items += me.proctor.shieldplayer.game.GameZap.row(ch.name, null, "\u2605") to { startMultiview(favs, i, "Favorites") } }
            val near = (0 until channels.size).map { Math.floorMod(index + 1 + it, channels.size) }.filter { seen.add(channels[it].streamId) }.take(16)
            if (near.isNotEmpty()) items += MENU_HEADER + listTitle to {}
            near.forEach { i -> items += "${channels[i].number?.let { "$it  " } ?: ""}${channels[i].name}" to { startMultiview(channels, i, listTitle) } }
            mvPicker = if (items.none { !it.first.startsWith(MENU_HEADER) }) null.also {
                state.showToast("No other channel to add.")
                if (mv == null) mvWarm = false // re-review N5: nothing to pick, so nothing to warm
            } else items
        }
    }

    /** A typed number for the heard tile (tile A: as with one game; tile B: its list, same lease and slot). */
    fun mvTuneNumber(m: MultiviewUi, n: Int, tile: Int) {
        if (tile == 0) { tuneNumber(n); mvTuneEngine(m, 0); return }
        val found = state.channelByNumber(n) ?: run { notice = "No channel $n"; return }
        val (ch, g) = found
        m.b.channels = g.channels; m.b.index = g.channels.indexOf(ch).coerceAtLeast(0); m.b.listTitle = g.category.name.titleCase()
        if (m.b.creds != null) m.b.play(ctx)
        mvTuneEngine(m, 1); m.bump()
    }

    /** Multiview's remote (MultiviewKeys); true when handled. Back is the BackHandler's; OK holds open the tile menu. */
    fun mvKey(m: MultiviewUi, ev: androidx.compose.ui.input.key.KeyEvent): Boolean {
        val k = ev.nativeKeyEvent
        // Key-down time on the uptime clock (a synthetic event may carry 0: then now).
        val at = k.eventTime.takeIf { it > 0 } ?: android.os.SystemClock.uptimeMillis()
        val isOk = ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter
        if (ev.key == Key.Back) return false
        if (isOk) {
            if (ev.type == KeyEventType.KeyDown) { okHold.down(k.downTime, k.eventTime, k.repeatCount, k.isLongPress); return true }
            val press = okHold.up(k.downTime, k.eventTime)
            when (press) {
                me.proctor.shieldplayer.OkHold.Press.HOLD -> mvMenu = true
                me.proctor.shieldplayer.OkHold.Press.SHORT -> when {
                    numberBuffer.isNotEmpty() -> { val n = numberBuffer.toIntOrNull(); numberBuffer = ""; if (n != null) mvTuneNumber(m, n, numberTile) }
                    m.companionOpen -> companion.focusPanel()
                    else -> mvHint = !mvHint
                }
                else -> Unit
            }
            return true
        }
        if (ev.type != KeyEventType.KeyDown) return false
        if (ev.key == Key.Menu) { mvMenu = true; return true }
        digitOf(ev.key)?.let { d ->
            // QA N5: the heard tile's number, either tile, after the same 2.5 s wait (OK tunes at once).
            if (numberBuffer.isEmpty()) numberTile = m.heard
            if (numberBuffer.length < 5) numberBuffer += d; numberToken++
            return true
        }
        val a = me.proctor.shieldplayer.MultiviewKeys.action(k.keyCode, m.companionOpen, state.customConfig?.upDownKeys == "zap_reversed")
        when (a) {
            me.proctor.shieldplayer.MultiviewKeys.Action.SWAP -> mvSwap(m, at)
            me.proctor.shieldplayer.MultiviewKeys.Action.HEAR_LEFT, me.proctor.shieldplayer.MultiviewKeys.Action.HEAR_RIGHT -> {
                m.swapAt = at
                m.model.hearView(if (a == me.proctor.shieldplayer.MultiviewKeys.Action.HEAR_LEFT) 0 else 1)?.let { mvApply(m, it, swapped = true) }
            }
            me.proctor.shieldplayer.MultiviewKeys.Action.ZAP_UP, me.proctor.shieldplayer.MultiviewKeys.Action.NEXT_CH -> if (m.heard == 0) { zap(+1); mvTuneEngine(m, 0) } else mvZapB(m, +1)
            me.proctor.shieldplayer.MultiviewKeys.Action.ZAP_DOWN, me.proctor.shieldplayer.MultiviewKeys.Action.PREV_CH -> if (m.heard == 0) { zap(-1); mvTuneEngine(m, 0) } else mvZapB(m, -1)
            me.proctor.shieldplayer.MultiviewKeys.Action.TO_PANEL -> companion.enterFromVideo(ev.key)
            me.proctor.shieldplayer.MultiviewKeys.Action.GUIDE_REFUSED -> state.showToast("The guide preview needs one game on screen.")
            me.proctor.shieldplayer.MultiviewKeys.Action.OVERLAY -> mvHint = !mvHint
            me.proctor.shieldplayer.MultiviewKeys.Action.NONE -> return false
        }
        return true
    }

    // 1.48: a new tune request while the player is open (a reminder, a game picked from one): one game, the new list and its
    // channel. The channel already playing plays on, and only its list changes.
    LaunchedEffect(p.tune) {
        if (tuned[0] == p.tune) return@LaunchedEffect
        tuned[0] = p.tune
        val i = p.index.coerceIn(0, p.channels.lastIndex)
        val to = p.channels[i]
        val wasTesting = testing != null
        testJob?.takeIf { it.isActive }?.let { it.cancel(); it.join() } // its cleanup stops the player: before the new stream, not after
        mv?.let { m -> endMultiview(if (channels[index].streamId != to.streamId && m.b.channel?.streamId == to.streamId) 1 else 0, null) }
        val same = channels[index].streamId == to.streamId
        if (!same) previous = Triple(channels, index, listTitle)
        channels = p.channels; index = i; listTitle = p.title
        gameOrigin = me.proctor.shieldplayer.game.GameZap.fromGameRow(p.rowId)
        picker = false; liveSub = null; numberPad = false; editing = false; feedsOpen = false; otherGames = false; numberBuffer = ""
        val again = same && me.proctor.shieldplayer.LiveTuneGuard.startAgain(player, broken = wasTesting || error != null || movedBy != null || playCreds == null)
        movedBy = null; movedWaiting = false
        if (again) retryToken++ // it wasn't playing after all
        overlayToken++
    }

    LaunchedEffect(numberToken) {
        if (numberBuffer.isEmpty()) return@LaunchedEffect
        // Living room review #6 (1.17): "2-1-6" at a press a second tuned 1, then 6. Wait 2.5 s after each digit
        // (OK tunes at once); the digits show top right meanwhile.
        delay(NumberEntry.waitMs(numberBuffer.length))
        val n = numberBuffer.toIntOrNull()
        numberBuffer = ""
        if (n != null) { val m = mv; if (m != null) mvTuneNumber(m, n, numberTile) else tuneNumber(n) }
    }

    // 1.23: the live-games ring, once a minute while game switching is on or Other games is open (foreground only).
    LaunchedEffect(gameOrigin, otherGames) {
        if (!gameOrigin && !otherGames) return@LaunchedEffect
        // 1.49: a ring from an earlier visit isn't what's on now: look again rather than offer games that ended.
        if (System.currentTimeMillis() - ringAt[0] > 90_000L) { ring = emptyList(); ringLoaded = false }
        var first = true
        while (true) {
            if (me.proctor.shieldplayer.game.GameData.foreground) me.proctor.shieldplayer.catchingNotCancel {
                // 1.49: the games first; with the row open, the other sports' scoreboards after them.
                val (now, wants) = buildRing(if (!otherGames) AppState.RingFor.CLOSED else if (first) AppState.RingFor.OPENING else AppState.RingFor.OPEN)
                ring = now; ringAt[0] = System.currentTimeMillis()
                if (now.isNotEmpty() || wants.isEmpty()) ringLoaded = true
                if (wants.isNotEmpty()) { withContext(Dispatchers.IO) { state.readBoards(wants) }; ring = buildRing(AppState.RingFor.OPEN).first }
                first = false; ringLoaded = true
            }
            delay(60_000)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focus)
            .onPreviewKeyEvent { ev ->
                // 1.36 (QA S1): every key counts as "still here" and "Still watching both?" is answered before anything
                // else sees the key, so it works with the companion panel focused. OK keeps both; Back closes the
                // other game; any other key also keeps both and then does its usual job (Play/Pause still swaps).
                val m = mv ?: return@onPreviewKeyEvent false
                val wasAsking = m.asking
                m.idle.key(System.currentTimeMillis())
                when (me.proctor.shieldplayer.MultiviewKeys.idleAnswer(ev.nativeKeyEvent.keyCode, wasAsking)) {
                    me.proctor.shieldplayer.MultiviewKeys.IdleAnswer.KEEP -> { if (ev.type == KeyEventType.KeyUp) m.asking = false; true }
                    me.proctor.shieldplayer.MultiviewKeys.IdleAnswer.CLOSE_OTHER -> { if (ev.type == KeyEventType.KeyUp) { m.asking = false; mvEnd[0](m.heard, null) }; true }
                    me.proctor.shieldplayer.MultiviewKeys.IdleAnswer.PASS -> { if (wasAsking) m.asking = false; false }
                }
            }
            .focusable()
            .a11y("Live TV: ${channels[index].name}")
            .onKeyEvent { ev ->
                if (picker || numberPad || editing || feedsOpen || otherGames || mvMenu || mvPicker != null) return@onKeyEvent false // overlays own the D-pad while open
                mv?.let { m -> return@onKeyEvent mvKey(m, ev) } // 1.36: two games on screen
                // 1.18 review LOW 6: with the doctor's card up, channel, number and media keys still work (and close the
                // card, as with the Game Companion); the D-pad, OK and Back stay with the card.
                if (advice != null && !companion.open) {
                    if (!me.proctor.shieldplayer.PlaybackDoctorKeys.passesCard(ev.nativeKeyEvent.keyCode)) return@onKeyEvent false
                    if (ev.type == KeyEventType.KeyDown) advice = null
                }
                // gc-fix: the Game Companion panel keeps the D-pad and OK; channel, media and number keys reach here and still work.
                if (testing != null) return@onKeyEvent ev.key != Key.Back // Back stops a feed test; nothing else zaps mid-test
                // stadium: with the panel open every arrow goes into it (no zap, no guide); channel and media keys still work.
                if (companion.open && ev.type == KeyEventType.KeyDown && companion.enterFromVideo(ev.key)) return@onKeyEvent true
                val isOk = ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter
                // 1.23: on a matched live game tuned from a game row, Up and Down (and the channel keys) step game to game,
                // in the same direction a zap would go (zap_reversed kept). Any other channel zaps as before.
                val upKey = ev.key == Key.DirectionUp || ev.key == Key.ChannelUp
                if (ev.type == KeyEventType.KeyDown && (upKey || ev.key == Key.DirectionDown || ev.key == Key.ChannelDown) &&
                    me.proctor.shieldplayer.game.GameZap.active(gameOrigin, ring, channels[index].streamId)) {
                    val to = me.proctor.shieldplayer.game.GameZap.step(ring, channels[index].streamId,
                        me.proctor.shieldplayer.game.GameZap.delta(upKey, state.customConfig?.upDownKeys == "zap_reversed"))
                    if (to == null) state.showToast("No other live games right now") else tuneStop(ring[to])
                    return@onKeyEvent true
                }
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
                        ev.nativeKeyEvent.let { k -> okHold.down(k.downTime, k.eventTime, k.repeatCount, k.isLongPress) }
                        true
                    }
                    ev.type == KeyEventType.KeyUp && isOk -> {
                        val press = okHold.up(ev.nativeKeyEvent.downTime, ev.nativeKeyEvent.eventTime)
                        // Review 1.19.1 LOW 6: a key-up whose key-down never reached the player (it went to a card or a
                        // menu that has just closed) does nothing.
                        if (press == me.proctor.shieldplayer.OkHold.Press.NONE) return@onKeyEvent true
                        val hold = press == me.proctor.shieldplayer.OkHold.Press.HOLD
                        if (BuildConfig.DEBUG || hold) android.util.Log.i("CatsEye", "OK key-up: " + (if (hold) "hold" else "press")) // a key, nothing else
                        when {
                            numberBuffer.isNotEmpty() && !hold -> { val n = numberBuffer.toIntOrNull(); numberBuffer = ""; if (n != null) tuneNumber(n) } // OK commits the typed number
                            hold -> picker = true // after the key-up
                            error != null -> if (elsewhere) openElsewhere() else { if (error?.first?.retry == me.proctor.shieldplayer.sync.AwayWords.ANYWAY) state.sync.playAnyway(); retryToken++ }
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
                    viewPRef.set(this)
                }
            },
            update = { v -> v.resizeMode = if (mv != null) AspectRatioFrameLayout.RESIZE_MODE_FIT else me.proctor.shieldplayer.PictureSound.resize(pictureMode) },
            // PiP (1.12) shows the whole picture even with the Game Companion (1.9) open; the panel comes back after.
            // 1.36: with two games it's view P (the left tile, or the big video in the L), placed by the layout only.
            modifier = if (me.proctor.shieldplayer.Pip.inPip) Modifier.fillMaxSize() else if (mv != null) Modifier.fillMaxSize().multiviewView(mv, 0, Modifier).probe("mv_view_p") else Modifier.companionVideo(companion),
        )
        // QA S2: the board warmer, from the picker's opening to the last tile closing (foreground only).
        LaunchedEffect(mvWarm || mv != null) {
            while (mvWarm || mv != null) {
                if (me.proctor.shieldplayer.game.GameData.foreground) withContext(Dispatchers.IO) { me.proctor.shieldplayer.catchingNotCancel { warmer.step() } }
                delay(me.proctor.shieldplayer.game.BoardWarmer.PACE_MS)
            }
        }
        mv?.let { m ->
            MultiviewSecondView(m, player)
            MultiviewChrome(m, channels[index].name, mvHint, statusA = error?.first?.title ?: reconnecting, loadingA = !firstFrame && error == null)
            MultiviewPollers(state, m, companion)
            LaunchedEffect(m) {
                // Decoder watch (TileDecoderPolicy), the idle guard, and engine A following tile A's channel.
                var lastDrop = 0; var lastRendered = 0; var windows = 0
                while (mv === m) {
                    delay(me.proctor.shieldplayer.TileDecoderPolicy.WINDOW_MS)
                    // Once a minute, counts only (the soak reads them): slots held, ESPN calls, tile B's decoder and drops.
                    if (++windows % 6 == 0) android.util.Log.i("CatsEyeMv", "minute slots=${me.proctor.shieldplayer.StreamSlot.heldNow()} espn_calls=${me.proctor.shieldplayer.game.GameData.calls} " +
                        "decoder_b=${m.b.decoderName} dropped_b=${m.b.player.videoDecoderCounters?.droppedBufferCount}")
                    val cn = m.b.player.videoDecoderCounters
                    if (cn != null) {
                        cn.ensureUpdated()
                        val d = cn.droppedBufferCount - lastDrop; val r = cn.renderedOutputBufferCount - lastRendered
                        lastDrop = cn.droppedBufferCount; lastRendered = cn.renderedOutputBufferCount
                        if (me.proctor.shieldplayer.TileDecoderPolicy.verdict(m.b.decoderName, d, r) == me.proctor.shieldplayer.TileDecoderPolicy.Verdict.STOP) {
                            me.proctor.shieldplayer.ErrorLog.add("multiview", "tile-b drops")
                            endMultiview(0, me.proctor.shieldplayer.TileDecoderPolicy.MESSAGE); break
                        }
                    }
                    when (m.idle.state(System.currentTimeMillis())) {
                        me.proctor.shieldplayer.IdleGuard.State.ASKING -> m.asking = true
                        me.proctor.shieldplayer.IdleGuard.State.CLOSE_OTHER -> { endMultiview(m.heard, "Closed the other game: nobody answered."); break }
                        me.proctor.shieldplayer.IdleGuard.State.WATCHING -> m.asking = false
                    }
                }
            }
            LaunchedEffect(m, channels[index].streamId, nowNext?.now?.title) { mvTuneEngine(m, 0) }
        }

        // With the Game Companion open, the player's own layers keep to the left three quarters, out of its panel (1.13 QA).
        val overlayArea = Modifier.companionOverlayArea(companion.open && !me.proctor.shieldplayer.Pip.inPip, companion.fullOn, companion.stripOn)
        if (mv == null && !firstFrame && error == null && !me.proctor.shieldplayer.Pip.inPip) LiveLoadingArt(channels[index])
        if (mv == null && buffering && error == null) Box(overlayArea) {
            Box(Modifier.align(Alignment.Center).offset(y = (-96).dp)) { Spinner(64.dp, Color.White) }
        }

        // Sits above the info panel so the two never overlap.
        if (mv == null) error?.let { (f, code) -> Box(overlayArea) { PlaybackErrorCard(f, code, canZap = channels.size > 1, elsewhere = elsewhere, modifier = Modifier.align(Alignment.Center).offset(y = (-30).dp)) } }

        AnimatedVisibility(
            visible = overlayVisible && !me.proctor.shieldplayer.Pip.inPip && mv == null,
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
                badge = state.feeds.version.let { feedId?.let { state.feeds.badge(it) } },
                feeds = state.feeds.groupOf(channel.streamId)?.size ?: 0,
            )
        }
        // 1.19.1 (living room: "when i hold ok to turn game companion off - the menu" is covered up): the Game Companion
        // is drawn before Options and the other menus, so they always sit on top of its panel (it was drawn last).
        if (!me.proctor.shieldplayer.Pip.inPip && mv == null) GameCompanionLayer(state, companion, channels[index], nowNext?.now?.title, listTitle, blocked = picker || numberPad || editing || otherGames, onExitPanel = { runCatching { focus.requestFocus() } })
        mv?.let { m ->
            // 1.36: the L bound to the heard tile's engine; closing it brings the two tiles back.
            MultiviewCompanionLayer(state, companion, m, blocked = mvMenu || mvPicker != null || numberPad,
                onClose = { companion.open = false; mvApply(m, m.model.closeCompanion(), swapped = false); runCatching { focus.requestFocus() } },
                onExitPanel = { runCatching { focus.requestFocus() } })
            if (m.asking) StillWatchingCard()
        }
        if (mvMenu) mv?.let { m ->
            val other = if (m.heard == 0) m.b.channel?.name else channels[index].name
            OptionsSubMenu("Two games", dim = MULTIVIEW_DIM, items = listOf(
                (if (companion.open) "\u2691  Close Game Companion" else "\u2691  Game Companion") to {
                    if (companion.open) { companion.open = false; mvApply(m, m.model.closeCompanion(), false) }
                    else { mvApply(m, m.model.openCompanion(), false); companion.open = true }
                },
                "\u21C4  Swap games" to { mvSwap(m, android.os.SystemClock.uptimeMillis()) },
                "\u2630  Next channel for this game" to { if (m.heard == 0) { zap(+1); mvTuneEngine(m, 0) } else mvZapB(m, +1) },
                "\u2715  Close the other game${other?.let { ": $it" } ?: ""}" to { endMultiview(m.heard, null) },
            )) { mvMenu = false }
        }
        mvPicker?.let { items -> OptionsSubMenu("Watch side by side", items, dim = MULTIVIEW_DIM) { mvPicker = null; if (mv == null) mvWarm = false } }
        if (picker) {
            val ch = channels[index]
            // 1.17 (UX review #6): about seven things at the top; the technical ones under two submenus.
            // Living room review #10 (1.17): a stable order, so the same presses always do the same thing. The fixed
            // items first; the ones only some channels have (Start over, Last channel, Remind me) at the end.
            val extras = ArrayList<Pair<String, () -> Unit>>()
            if (elsewhere) extras += TRY_AGAIN to { retryToken++ }
            val now = nowNext?.now
            extras += (if (companion.open) "\u2691  Close Game Companion" else "\u2691  Game Companion") to {
                // 1.48: closing it is remembered for this game, as opening it is (the next guide update used to open it again).
                if (companion.open) companion.game?.let { companionPrefs.setPerGame(it.id, false) }
                companion.toggle()
            }
            extras += "\u25A6  Other games" to { otherGames = true } // 1.23: always second, so the order stays stable
            extras += "\u25A5  Watch side by side" to { openMvPicker() } // 1.36: third, after the two that keep their places
            extras += (if (state.isFavorite(ch.streamId)) "\u2605  Remove from Favorites" else "\u2606  Add to Favorites") to { state.toggleFavorite(ch) }
            extras += "Picture & sound\u2026" to { liveSub = "ps" }
            extras += "Channel tools\u2026" to { liveSub = "tools" }
            // 1.20 (living room: "i cant hold ok and choose a diff feed"): Feeds is one step from Hold OK, first of the
            // items only some channels have (it was inside Channel tools, two steps down).
            if (ch.archiveDays > 0 && now != null) extras += "\u21BA  Start over" to { state.replay(ch, now.start, now.stop, now.title) }
            previous?.let { pr -> pr.first.getOrNull(pr.second)?.let { pc -> extras += "\u21C4  Last channel${pc.number?.let { " ($it)" } ?: ""}" to { lastChannel() } } }
            // Review 1.20 L1: Feeds after Start over and Last channel, so those keep their places on every channel.
            state.feeds.groupOf(ch.streamId)?.let { g -> extras += "\u2630  Feeds (${g.size})\u2026" to { feedsOpen = true } }
            // Only a programme that hasn't started (one already on can't be reminded).
            nowNext?.next?.takeIf { it.start > System.currentTimeMillis() / 1000 }?.let { nx ->
                val set = ReminderUi.has(ctx, ch.streamId, nx.start)
                extras += (if (set) "\u23F0  Cancel reminder: ${nx.title}" else "\u23F0  Remind me: ${nx.title}") to { state.showToast(ReminderUi.toggle(ctx, ch, nx.title, nx.start, nx.stop)) }
            }
            TrackPicker(state, player, tracksVersion, extras = extras, live = true, onOpenElsewhere = if (canOpenElsewhere()) ({ openElsewhere() }) else null, videoBad = videoBad) { picker = false }
        }
        liveSub?.let { which ->
            val ch = channels[index]
            val items = ArrayList<Pair<String, () -> Unit>>()
            val tools = playerToolExtras(state, ctx, "live:" + ch.streamId, pictureMode, { pictureMode = it }, audioDelay, { audioDelay = it; delayProc.delayMs = it }, episode = false)
            if (which == "ps") {
                // 1.17: this channel's volume, -6 to +6 dB in 3 dB steps, on top of leveling (per profile).
                val cur = me.proctor.shieldplayer.AudioLevel.channelDb(ctx, state.profile?.id, volKey)
                val nx = me.proctor.shieldplayer.AudioLevel.nextStep(cur)
                items += "\u266A  Volume for this channel: ${me.proctor.shieldplayer.AudioLevel.label(cur)} (OK for ${me.proctor.shieldplayer.AudioLevel.label(nx)})" to {
                    me.proctor.shieldplayer.AudioLevel.setChannelDb(ctx, state.profile?.id, volKey, nx); volTick++
                    state.showToast(if (leveler.passthrough) "Not available while sending surround to your receiver" else "Volume for this channel: ${me.proctor.shieldplayer.AudioLevel.label(nx)}")
                }
                items += tools.dropLast(1) // picture, audio later, audio sooner, sleep timer
            } else {
                items += "#  Channel number" to { numberPad = true }
                items += "\u270E  Edit this channel\u2026" to { editing = true }
                items += tools.last() // Report a problem
            }
            OptionsSubMenu(if (which == "ps") "Picture & sound" else "Channel tools", items) { liveSub = null }
        }
        if (mv == null) (reconnecting ?: me.proctor.shieldplayer.sync.AwayWords.CHECKING.takeIf { checkingLogin && error == null })?.let { msg -> Box(overlayArea) {
            // 1.17 (UX review #7): under the clock, never on it; the score chip sits lower still (CHIP_TOP_DP).
            Panel(Modifier.align(Alignment.TopEnd).padding(top = me.proctor.shieldplayer.game.CompanionLayout.STATUS_TOP_DP.dp, end = Dims.gutter), color = theme.overlayPanel, radius = 14.dp) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) { Spinner(22.dp); Spacer(Modifier.width(10.dp)); TvText(msg, color = Color.White) }
            }
        } }
        if (numberPad) {
            ChannelNumberPad(onDone = { n -> numberPad = false; tuneNumber(n) }, onDismiss = { numberPad = false })
        }
        if (!me.proctor.shieldplayer.Pip.inPip && mv == null) {
            @Suppress("UNUSED_EXPRESSION") tick // recompose once a second while stream info is on
            if (infoOn) {
                val lines = me.proctor.shieldplayer.StreamInfo.lines(me.proctor.shieldplayer.StreamInfo.snapshot(
                    player.videoFormat, player.audioFormat, stats, (player.bufferedPosition - player.currentPosition).coerceAtLeast(0), tuning, null))
                StreamInfoPanel(lines, Modifier.align(Alignment.TopStart).padding(start = Dims.gutter, top = 30.dp))
            }
        }
        if (editing) ChannelEditor(state, channels[index].streamId) { editing = false }
        if (feedsOpen) state.feeds.groupOf(channels[index].streamId)?.let { g ->
            FeedPicker(state, g, channels[index].name, feedId,
                onChoose = { id ->
                    state.feeds.setPick(g, id); feedsOpen = false
                    val target = id ?: state.feeds.feedFor(channels[index]).streamId
                    if (target != feedId) retryToken++ // same lease, same connection slot: just a retune
                    state.showToast(if (id == null) "Automatic: best known feed" else "This channel now plays ${g.members.firstOrNull { it.streamId == id }?.name ?: "that feed"}")
                },
                onTest = null, // Test feeds lives in Settings > Advanced (1.17 cuts)
                onDismiss = { feedsOpen = false })
        }
        if (feedsOpen && state.feeds.groupOf(channels[index].streamId) == null) LaunchedEffect(Unit) { feedsOpen = false }
        testing?.let { (step, of, name) -> Box(overlayArea) { FeedTestPanel(step, of, name, Modifier.align(Alignment.TopCenter).padding(top = 30.dp)) } }
        // 1.18 Playback doctor: one line, one button, at the top of the picture (never over the channel panel).
        advice?.let { a ->
            // With the Game Companion open the panel owns the D-pad (stadium): the line waits until it closes.
            if (!picker && !numberPad && !editing && !feedsOpen && testing == null && error == null && movedBy == null && !me.proctor.shieldplayer.Pip.inPip && !companion.open && mv == null)
                Box(overlayArea) { DoctorCard(a, onFix = { applyFix(a) }, onDismiss = { advice = null }, modifier = Modifier.align(Alignment.TopCenter).padding(top = 30.dp),
                    onHold = { advice = null; state.runAfterOkUp { picker = true } }) }
        }
        // Typed digits, then "No channel 123" when it doesn't exist.
        if (numberBuffer.isNotEmpty() || notice != null) Box(overlayArea) {
            // Re-review N6: with two tiles up the digits sit top centre, above both tiles (never over tile B).
            val badgeAt = if (mv != null && !companion.open) Modifier.align(Alignment.TopCenter).padding(top = 40.dp).probe("number_badge")
                else Modifier.align(Alignment.TopEnd).padding(top = 100.dp, end = Dims.gutter).probe("number_badge")
            Panel(badgeAt, color = theme.overlayPanel, radius = 16.dp) {
                Box(Modifier.padding(horizontal = 22.dp, vertical = 12.dp)) {
                    if (numberBuffer.isNotEmpty()) TitleText(numberBuffer + "\u2009_", color = Color.White, size = TvType.hero)
                    else TvText(notice ?: "", color = Color.White, weight = theme.titleWeight)
                }
            }
        }
        // 1.23: Other games, over the companion too (Back closes it and stays on this game).
        if (otherGames) OtherGamesRow(ring, ringLoaded, channels[index].streamId, ::shownScore, { me.proctor.shieldplayer.game.GameZap.nextScoreAt(it, delayMs(it.channel)) },
            onPick = { st -> otherGames = false; tuneStop(st) }, onDismiss = { otherGames = false })
        // The card never takes focus from something else on screen (an error card, the Game Companion, a panel): then
        // the message is the toast it always was, and Options keeps "Open in another player".
        val audioCardBusy = me.proctor.shieldplayer.AudioCardRule.busy(error != null, picker, numberPad, editing, feedsOpen, otherGames,
            testing != null, movedBy != null, me.proctor.shieldplayer.Pip.inPip, companion.open, mv != null, mvMenu, mvPicker != null) // 1.48: never over two games or their menus
        LaunchedEffect(audioCard, audioCardBusy) { val m = audioCard; if (m != null && audioCardBusy) { audioCard = null; state.showToast(m) } }
        if (!audioCardBusy) audioCard?.let { msg -> AudioProblemCard(msg, onOpen = if (canOpenElsewhere()) ({ openElsewhere() }) else null, onDismiss = { audioCard = null; audioCardClosed++ }) }
        // 1.17 (UX review #7): with the info panel up, toasts sit above it instead of on it.
        // Design pass: a toast waits while a multiview menu or the picker is open, then shows.
        val toastHeld = mvMenu || mvPicker != null
        var heldToast by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(state.toast, toastHeld) { if (toastHeld && state.toast != null) heldToast = state.toast }
        LaunchedEffect(toastHeld) { if (!toastHeld) heldToast?.let { heldToast = null; state.showToast(it) } }
        if (!toastHeld) Toast(state.toast, bottom = if (overlayVisible) me.proctor.shieldplayer.game.CompanionLayout.TOAST_OVER_PANEL_DP.dp else 40.dp)
        movedBy?.let { by ->
            StreamMovedScreen(by, state.sync.poolSize(), movedWaiting, onTryAgain = { movedWaiting = true },
                onOk = { movedBy = null; movedWaiting = false; state.closePlayer(p.copy(channels = channels, index = index), channels[index]) })
        }
    }
}

@Composable
private fun Overlay(channel: Channel, listTitle: String, position: String, nowNext: NowNext?, isFavorite: Boolean, canZap: Boolean, badge: String? = null, feeds: Int = 0) {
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
            // 1.20 minimal pass: one line (number, name, what's on and its times, quality, feeds, favorite) plus the
            // programme's progress line. The next programme moved out (the guide, Left, shows it; Hold OK has its
            // reminder); the channel art is smaller.
            Row(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(96.dp, 54.dp).clip(RoundedCornerShape(t.cardRadius))) {
                    ChannelArt(channel, Modifier.fillMaxSize(), monogramSize = 22.sp())
                }
                Spacer(Modifier.width(20.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        channel.number?.let {
                            TitleText("$it", color = t.accent, size = TvType.rowTitle)
                            Spacer(Modifier.width(12.dp))
                        }
                        TitleText(channel.name, Modifier.weight(1f, fill = false), size = TvType.rowTitle)
                        if (isFavorite) { Spacer(Modifier.width(8.dp)); TvText("\u2605", color = t.favorite) }
                        nowNext?.now?.let { now ->
                            TvText("   \u00B7   ${now.title}", modifier = Modifier.weight(1f, fill = false), maxLines = 1)
                            Spacer(Modifier.width(12.dp))
                            TvText("${formatTime(now.start)} \u2013 ${formatTime(now.stop)}", color = t.textMuted, size = TvType.small, maxLines = 1)
                        }
                        badge?.let { Spacer(Modifier.width(12.dp)); QualityBadge(it) }
                        if (feeds > 1) { Spacer(Modifier.width(12.dp)); TvText("$feeds feeds \u00B7 Hold OK", size = TvType.small, color = t.textMuted, maxLines = 1) } // 1.20: the way to them, always shown
                    }
                    nowNext?.now?.let { now ->
                        val total = (now.stop - now.start).coerceAtLeast(1)
                        val done = ((System.currentTimeMillis() / 1000 - now.start).toFloat() / total).coerceIn(0f, 1f)
                        Box(Modifier.padding(top = 10.dp).fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.18f))) {
                            Box(Modifier.fillMaxHeight().fillMaxWidth(done).clip(RoundedCornerShape(3.dp)).background(t.accent))
                        }
                    }
                }
            }
        }
        val hint = buildString {
            if (canZap) append("▲ ▼  Change channel      ")
            append("\u25C0 Guide      \u25B6 Last channel      Hold OK  Options")
        }
        // 1.17: key hints only for the first few starts (Settings > Advanced can keep them on).
        if (LocalHintsVisible.current) TvText(
            hint, size = TvType.small, color = Color.White.copy(alpha = 0.7f),
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 56.dp, bottom = 18.dp),
        )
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


/**
 * 1.18 (living room "black blip"): while a channel starts, the theme's colours with the channel's logo washed across
 * them, dimmed, instead of a black screen; the channel panel and the spinner sit on top as before.
 */
@Composable
private fun LiveLoadingArt(ch: Channel) {
    val t = theme
    val wash = me.proctor.shieldplayer.rememberImage(ch.logo, me.proctor.shieldplayer.ImgSpec.WASH)
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(t.backgroundSolid, t.panel))).probe("live_loading_art")) {
        if (wash != null) androidx.compose.foundation.Image(wash, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            modifier = Modifier.fillMaxSize().alpha(0.35f))
    }
}
