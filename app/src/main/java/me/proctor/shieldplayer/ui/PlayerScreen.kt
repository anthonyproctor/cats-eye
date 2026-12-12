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
import androidx.compose.ui.draw.alpha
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

    // Keyed by the tune request: a reminder that switches an open player starts the new channel (M4).
    var channels by remember(p.tune) { mutableStateOf(p.channels) }
    var listTitle by remember(p.tune) { mutableStateOf(p.title) }
    var index by remember(p.tune) { mutableIntStateOf(p.index.coerceIn(0, p.channels.lastIndex)) }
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
    val okHold = remember { me.proctor.shieldplayer.OkHold() } // 1.19.1: Hold OK by repeat, flag or time
    val companion = rememberCompanion() // 1.9 Game Companion
    var picker by remember { mutableStateOf(false) }
    companion.onHoldOk = { atUp -> if (atUp) picker = true else state.runAfterOkUp { picker = true } } // 1.19.1: Hold OK in the panel
    // 1.23 game switching: opened from a game row (Sports Now, Your Teams, Other games), Up and Down step live games.
    var gameOrigin by remember(p.tune) { mutableStateOf(me.proctor.shieldplayer.game.GameZap.fromGameRow(p.rowId)) }
    var ring by remember { mutableStateOf<List<me.proctor.shieldplayer.game.GameStop>>(emptyList()) }
    var ringLoaded by remember { mutableStateOf(false) }
    var otherGames by remember { mutableStateOf(false) }
    val companionPrefs = remember { me.proctor.shieldplayer.game.CompanionPrefs(ctx) }
    companion.onOtherGames = { otherGames = true }
    var liveSub by remember { mutableStateOf<String?>(null) } // 1.17: "ps" or "tools" submenu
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
    val player = remember {
        val renderers = me.proctor.shieldplayer.renderersWithDelay(ctx, delayProc).apply { setMediaCodecSelector(tuning.codecSelector); setEnableDecoderFallback(true) }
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
    var readyIndex by remember { mutableIntStateOf(-1) }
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
        if (me.proctor.shieldplayer.BuildConfig.DEBUG) android.util.Log.d("CatsEye", "doctor: stall (ready=${readyIndex == index}, recent=${stalls.recent})")
        if (testing != null || readyIndex != index) return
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
                    readyIndex = index
                }
            }

            override fun onPlayerError(e: PlaybackException) {
                val ch = channels[index]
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
                    scope.launch { error = explainPlayback(state, e, ch.streamId) to e.errorCodeName; overlayToken++ }
                }
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) { tracksVersion++ }
            override fun onRenderedFirstFrame() { firstFrame = true }
        }
        player.addListener(listener)
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(st: Int) { if (st == Player.STATE_READY) { reconnecting = null; budget.ready(System.currentTimeMillis()) } else budget.unhealthy() }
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
    LaunchedEffect(index, retryToken, recoverToken) {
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
    LaunchedEffect(index, retryToken) { budget.reset() }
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
        val gen = testGen
        delay(budget.use())
        // A test started (or the app left the screen) during the backoff: never reconnect beside it (M1).
        if (testGen != gen || testing != null || !guard.mayTune()) { reconnecting = null; return@LaunchedEffect }
        pause.restart() // the reconnect's buffering is the app's own, never a second pause
        player.stop(); player.prepare(); player.seekToDefaultPosition(); player.playWhenReady = true
    }

    // The hub let this TV's lease go (and it couldn't be re-taken): ask again rather than keep streaming on a login someone else may get.
    LaunchedEffect(Unit) {
        state.sync.leaseLost.collect { id -> if (id == leaseId) { slotRef.getAndSet(null)?.release(); leaseId = null; playCreds = null; if (guard.mayTune()) { state.showToast("Getting the stream slot back\u2026"); retryToken++ } } }
    }
    // 1.17: a priority TV took this login. The slot is already released (StreamGate); stop at once and say where it went.
    var movedBy by remember { mutableStateOf<String?>(null) }
    var movedWaiting by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        state.sync.leaseRevoked.collect { r -> if (r.handle == leaseId) {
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
                    movedBy = null; movedWaiting = false; retryToken++
                }
                is me.proctor.shieldplayer.sync.SyncManager.Access.Busy -> delay(StreamWords.RETRY_MS)
            }
        }
    }

    LaunchedEffect(index, retryToken) {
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
                }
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
        // Duplicate feeds (1.15): the viewer's pick, else the best known, else this entry. A test step forces one.
        saveLastStream()
        endWatch()
        val group = state.feeds.groupOf(ch.streamId)
        val feed = forcedFeed?.let { id -> group?.members?.firstOrNull { it.streamId == id } } ?: state.feeds.feedFor(ch)
        feedId = feed.streamId
        if (group != null) watchRef.set(me.proctor.shieldplayer.FeedWatch(feed.streamId))
        buffering = true
        triedHls = false
        readyIndex = -1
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
        player.setMediaItem(item)
        player.prepare()
        if (testing == null) rateMatch.streamStarted(live = true) else rateMatch.fps.reset() // a test step: measure, never switch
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

    LaunchedEffect(picker, numberPad, editing, feedsOpen, otherGames, advice, me.proctor.shieldplayer.FocusNudge.n) { if (!picker && !numberPad && !editing && !feedsOpen && !otherGames && (advice == null || companion.open)) runCatching { focus.requestFocus() } }
    LaunchedEffect(audioCardClosed) { if (audioCardClosed > 0) runCatching { focus.requestFocus() } }
    LaunchedEffect(index) { advice = null } // a new channel: the old channel's advice doesn't apply
    LaunchedEffect(error, testing) { if (error != null || testing != null) advice = null }
    // Stream info: tick once a second.
    LaunchedEffect(infoOn) {
        while (infoOn) { tick = System.currentTimeMillis(); delay(1_000) }
    }
    // Picture-in-picture: offered while something is playing; the stream stops when the app leaves the screen.
    LaunchedEffect(readyIndex, error) {
        // Not for a PIN-locked profile: its picture shouldn't sit over other apps.
        me.proctor.shieldplayer.Pip.liveAspect = if (readyIndex >= 0 && error == null && state.profile?.pin.isNullOrEmpty()) (player.videoSize.width to player.videoSize.height) else null
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            // Off screen (Home, or the picture-in-picture window closed): stop the stream and give the login back.
            // The guard goes first, so a cancelled feed test's cleanup can't retune behind the launcher (H1).
            if (e == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) saveWatchSoFar() // M8: a pause (or PiP) keeps what was seen
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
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
    LaunchedEffect(notice) { if (notice != null) { delay(2500); notice = null } }
    DisposableEffect(Unit) { onDispose { state.lastLive = channels.getOrNull(index) } }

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
    /** 1.29: hands this channel's stream (the URL the player already has) to another app; the player closes first. */
    fun openElsewhere() {
        val ch = channels[index]
        me.proctor.shieldplayer.ExternalPlayer.open(ctx, player.currentMediaItem?.localConfiguration?.uri?.toString(), ch.name) {
            state.closePlayer(p.copy(channels = channels, index = index), ch)
        }?.let { state.showToast(it) }
    }
    fun canOpenElsewhere() = me.proctor.shieldplayer.ExternalPlayer.usable(player.currentMediaItem?.localConfiguration?.uri?.toString())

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

    /** 1.23: the live games, one best feed each, in Anthony's order (GameZap.ring). Off the main thread. */
    suspend fun buildRing(): List<me.proctor.shieldplayer.game.GameStop> {
        val (now, _) = withContext(Dispatchers.Default) { state.sportsNow() }
        val idle = state.sportsIdle
        val leagues = me.proctor.shieldplayer.SportsNowPlan.leagues(now).ifEmpty { if (idle.isNotEmpty()) setOf(me.proctor.shieldplayer.game.League.NFL) else emptySet() }
        val games = if (leagues.isEmpty()) emptyList() else withContext(Dispatchers.IO) { me.proctor.shieldplayer.game.GameData.allToday(leagues) }
        val rank: (List<Channel>) -> List<Channel> = { l -> me.proctor.shieldplayer.FeedRanking.rank(l) { state.feeds.record(it) } }
        val us = state.usRank()
        val cards = withContext(Dispatchers.Default) { me.proctor.shieldplayer.GameGroups.group(now, games, idle, rank) { l -> me.proctor.shieldplayer.FeedRanking.rankUs(l, { state.feeds.record(it) }, us) } }
        val bets = withContext(Dispatchers.IO) { me.proctor.shieldplayer.game.FeedParse.bets(state.sync.feed("bets")) }
        val fan = withContext(Dispatchers.IO) { me.proctor.shieldplayer.game.FeedParse.fantasy(state.sync.feed("fantasy")) }
        return me.proctor.shieldplayer.game.GameZap.ring(cards, { card ->
            val g = card.game!!
            val group = me.proctor.shieldplayer.FeedGroup("game:${g.league.key}:${g.id}", card.feeds.map { it.channel })
            me.proctor.shieldplayer.FeedRanking.chooseUs(group, state.feeds.pick(group), { state.feeds.record(it) }, us)
        }, bets?.rows.orEmpty().filter { me.proctor.shieldplayer.game.BetsPlan.open(it) }.map { it.ticker },
            fan?.rows.orEmpty().filter { !it.opp && it.starter }.map { it.proTeam }.toSet(),
            // Ordered by the scores the TV shows (review B 9): the panel delay of each game's feed, else no score.
            shown = { g -> me.proctor.shieldplayer.game.GameData.delayed(g.id, me.proctor.shieldplayer.game.CompanionRules.DEFAULT_DELAY_S * 1000L) ?: me.proctor.shieldplayer.game.GameZap.hideScore(g) },
            myTeam = { g -> isMyTeamGame(state, g) })
    }

    /** What the TV shows of a game: ESPN's snapshot from the channel's panel delay ago (no spoilers), else nothing. */
    fun shownGame(stop: me.proctor.shieldplayer.game.GameStop) = me.proctor.shieldplayer.game.GameData.delayed(stop.game.id, companionPrefs.delayS(stop.channel.streamId) * 1000L)

    /** Tunes a game on the ring: its best feed, the ring as the channel list, and a small score toast. */
    fun tuneStop(i: Int) {
        val st = ring.getOrNull(i) ?: return
        if (channels.getOrNull(index)?.streamId != st.channel.streamId) {
            companion.keepOpen = companion.open // from the companion: it stays open on the new game
            previous = Triple(channels, index, listTitle)
            channels = ring.map { it.channel }
            listTitle = "Live games"
            index = i
        }
        gameOrigin = true
        overlayToken++
        state.showToast(me.proctor.shieldplayer.game.GameZap.toast(st, shownGame(st)))
    }

    fun zap(delta: Int) {
        if (channels.size < 2) { overlayToken++; return }
        previous = Triple(channels, index, listTitle)
        index = Math.floorMod(index + delta, channels.size)
    }

    LaunchedEffect(numberToken) {
        if (numberBuffer.isEmpty()) return@LaunchedEffect
        // Living room review #6 (1.17): "2-1-6" at a press a second tuned 1, then 6. Wait 2.5 s after each digit
        // (OK tunes at once); the digits show top right meanwhile.
        delay(NumberEntry.waitMs(numberBuffer.length))
        val n = numberBuffer.toIntOrNull()
        numberBuffer = ""
        if (n != null) tuneNumber(n)
    }

    // 1.23: the live-games ring, once a minute while game switching is on or Other games is open (foreground only).
    LaunchedEffect(gameOrigin, otherGames) {
        if (!gameOrigin && !otherGames) return@LaunchedEffect
        while (true) {
            if (me.proctor.shieldplayer.game.GameData.foreground) me.proctor.shieldplayer.catchingNotCancel { ring = buildRing(); ringLoaded = true }
            delay(60_000)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focus)
            .focusable()
            .a11y("Live TV: ${channels[index].name}")
            .onKeyEvent { ev ->
                if (picker || numberPad || editing || feedsOpen || otherGames) return@onKeyEvent false // overlays own the D-pad while open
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
                    if (to == null) state.showToast("No other live games right now") else tuneStop(to)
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
        val overlayArea = Modifier.companionOverlayArea(companion.open && !me.proctor.shieldplayer.Pip.inPip, companion.fullOn)
        if (!firstFrame && error == null && !me.proctor.shieldplayer.Pip.inPip) LiveLoadingArt(channels[index])
        if (buffering && error == null) Box(overlayArea) {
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
                badge = state.feeds.version.let { feedId?.let { state.feeds.badge(it) } },
                feeds = state.feeds.groupOf(channel.streamId)?.size ?: 0,
            )
        }
        // 1.19.1 (living room: "when i hold ok to turn game companion off - the menu" is covered up): the Game Companion
        // is drawn before Options and the other menus, so they always sit on top of its panel (it was drawn last).
        if (!me.proctor.shieldplayer.Pip.inPip) GameCompanionLayer(state, companion, channels[index], nowNext?.now?.title, listTitle, blocked = picker || numberPad || editing || otherGames, onExitPanel = { runCatching { focus.requestFocus() } })
        if (picker) {
            val ch = channels[index]
            // 1.17 (UX review #6): about seven things at the top; the technical ones under two submenus.
            // Living room review #10 (1.17): a stable order, so the same presses always do the same thing. The fixed
            // items first; the ones only some channels have (Start over, Last channel, Remind me) at the end.
            val extras = ArrayList<Pair<String, () -> Unit>>()
            val now = nowNext?.now
            extras += (if (companion.open) "\u2691  Close Game Companion" else "\u2691  Game Companion") to { companion.toggle() }
            extras += "\u25A6  Other games" to { otherGames = true } // 1.23: always second, so the order stays stable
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
            TrackPicker(state, player, tracksVersion, extras = extras, live = true, onOpenElsewhere = if (canOpenElsewhere()) ({ openElsewhere() }) else null) { picker = false }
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
                    state.showToast(if (me.proctor.shieldplayer.AudioLevel.passthroughNow) "Not available while sending surround to your receiver" else "Volume for this channel: ${me.proctor.shieldplayer.AudioLevel.label(nx)}")
                }
                items += tools.dropLast(1) // picture, audio later, audio sooner, sleep timer
            } else {
                items += "#  Channel number" to { numberPad = true }
                items += "\u270E  Edit this channel\u2026" to { editing = true }
                items += tools.last() // Report a problem
            }
            OptionsSubMenu(if (which == "ps") "Picture & sound" else "Channel tools", items) { liveSub = null }
        }
        reconnecting?.let { msg -> Box(overlayArea) {
            // 1.17 (UX review #7): under the clock, never on it; the score chip sits lower still (CHIP_TOP_DP).
            Panel(Modifier.align(Alignment.TopEnd).padding(top = me.proctor.shieldplayer.game.CompanionLayout.STATUS_TOP_DP.dp, end = Dims.gutter), color = theme.overlayPanel, radius = 14.dp) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) { Spinner(22.dp); Spacer(Modifier.width(10.dp)); TvText(msg, color = Color.White) }
            }
        } }
        if (numberPad) {
            ChannelNumberPad(onDone = { n -> numberPad = false; tuneNumber(n) }, onDismiss = { numberPad = false })
        }
        if (!me.proctor.shieldplayer.Pip.inPip) {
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
            if (!picker && !numberPad && !editing && !feedsOpen && testing == null && error == null && movedBy == null && !me.proctor.shieldplayer.Pip.inPip && !companion.open)
                Box(overlayArea) { DoctorCard(a, onFix = { applyFix(a) }, onDismiss = { advice = null }, modifier = Modifier.align(Alignment.TopCenter).padding(top = 30.dp),
                    onHold = { advice = null; state.runAfterOkUp { picker = true } }) }
        }
        // Typed digits, then "No channel 123" when it doesn't exist.
        if (numberBuffer.isNotEmpty() || notice != null) Box(overlayArea) {
            Panel(Modifier.align(Alignment.TopEnd).padding(top = 100.dp, end = Dims.gutter), color = theme.overlayPanel, radius = 16.dp) {
                Box(Modifier.padding(horizontal = 22.dp, vertical = 12.dp)) {
                    if (numberBuffer.isNotEmpty()) TitleText(numberBuffer + "\u2009_", color = Color.White, size = TvType.hero)
                    else TvText(notice ?: "", color = Color.White, weight = theme.titleWeight)
                }
            }
        }
        // 1.23: Other games, over the companion too (Back closes it and stays on this game).
        if (otherGames) OtherGamesRow(ring, ringLoaded, channels[index].streamId, ::shownGame,
            onPick = { i -> otherGames = false; tuneStop(i) }, onDismiss = { otherGames = false })
        // The card never takes focus from something else on screen (an error card, the Game Companion, a panel): then
        // the message is the toast it always was, and Options keeps "Open in another player".
        val audioCardBusy = me.proctor.shieldplayer.AudioCardRule.busy(error != null, picker, numberPad, editing, feedsOpen, otherGames,
            testing != null, movedBy != null, me.proctor.shieldplayer.Pip.inPip, companion.open)
        LaunchedEffect(audioCard, audioCardBusy) { val m = audioCard; if (m != null && audioCardBusy) { audioCard = null; state.showToast(m) } }
        if (!audioCardBusy) audioCard?.let { msg -> AudioProblemCard(msg, onOpen = if (canOpenElsewhere()) ({ openElsewhere() }) else null, onDismiss = { audioCard = null; audioCardClosed++ }) }
        // 1.17 (UX review #7): with the info panel up, toasts sit above it instead of on it.
        Toast(state.toast, bottom = if (overlayVisible) me.proctor.shieldplayer.game.CompanionLayout.TOAST_OVER_PANEL_DP.dp else 40.dp)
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
