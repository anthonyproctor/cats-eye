@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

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
import androidx.compose.runtime.mutableStateOf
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
import kotlinx.coroutines.launch
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.DisplayModeMatcher
import me.proctor.shieldplayer.FeedGroup
import me.proctor.shieldplayer.FpsEstimator
import me.proctor.shieldplayer.FrameRates
import me.proctor.shieldplayer.PicturePrefs
import me.proctor.shieldplayer.ProblemLog
import me.proctor.shieldplayer.RateMemoryStore
import me.proctor.shieldplayer.RateMatch
import me.proctor.shieldplayer.StreamInfo

// ------------------------------------------------------------------ frame rate matching

/** One player's frame rate matching. Call [streamStarted] each time a new stream is prepared. */
class RateMatchHandle(val setting: RateMatch) {
    internal var token by mutableIntStateOf(0)
    internal var live = true
    internal val fps = FpsEstimator()
    /**
     * 1.22 item 6: a movie or show is held back (no sound, a black screen) until the TV's mode and the HDMI audio have
     * settled. The movie player draws black over the video while this is true.
     */
    var gated by mutableStateOf(false)
        internal set
    internal var gateStartMs = 0L
    /** Review 1.22 #1: each start's gate has its own number; an older gate never ungates a newer start. */
    internal var gen = 0
    /** Where this start resumes; while [gated] it is the place to save (review 1.22 #6: nothing was heard yet). */
    var startPos = 0L
        internal set
    internal var keys: List<String> = emptyList()
    /** HDMI audio caps events (uptime ms), from the plug broadcast. */
    @Volatile internal var capsDropAt = 0L
    @Volatile internal var capsBackAt = 0L
    /** 1.22.1: the HDMI audio output device removed and added (AudioDeviceCallback), uptime ms. */
    @Volatile internal var devGoneAt = 0L
    @Volatile internal var devBackAt = 0L
    /** 1.22.1: the HDMI sink's encodings as it last reported them (the sticky broadcast included); null: never said. */
    @Volatile internal var sinkEnc: IntArray? = null
    /** 1.22.1: the last audio sink error (uptime ms). */
    @Volatile internal var sinkErrorAt = 0L
    /** 1.22.1: matching is off for this title on this TV (it lost its sound after a switch here once). */
    internal var noMatch = false
    /** 1.22.1: the audio watchdog is working on the sound; the "not supported" message waits for it. */
    var audioRepairing by mutableStateOf(false)
        internal set
    fun streamStarted(live: Boolean) { this.live = live; fps.reset(); DisplayModeMatcher.hold(); token++ }

    /**
     * 1.22 item 6: call before `prepare()` for a movie or show. When frame rate matching applies, the audio renderer is
     * turned off and the player must not play yet ([gated]); a rate remembered for this title (item 7a) switches the TV
     * now, before anything is prepared. Returns true when gated (the caller leaves playWhenReady false).
     */
    fun beforePrepare(activity: android.app.Activity?, player: ExoPlayer, keys: List<String>, startPos: Long): Boolean {
        this.live = false; fps.reset(); DisplayModeMatcher.hold()
        this.keys = keys; this.startPos = startPos
        gen++
        gateStartMs = android.os.SystemClock.uptimeMillis()
        // 1.22.1: a title that lost its sound after a switch on this TV plays at the TV's own rate.
        noMatch = activity != null && setting.applies(false) && me.proctor.shieldplayer.NoMatchStore.has(activity, keys.firstOrNull())
        if (noMatch) {
            ProblemLog.add(ProblemLog.Kind.DISPLAY, "Frame rate matching skipped: this title lost its sound after a switch on this TV")
            DisplayModeMatcher.restore(activity!!, now = true, why = "this title plays at the TV's own rate")
        }
        val on = activity != null && setting.applies(false) && !noMatch
        if (on) {
            gated = true
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
            val known = RateMemoryStore.of(activity!!).get(keys.firstOrNull(), keys.getOrNull(1))
            if (known != null) DisplayModeMatcher.match(activity, known, false, why = "remembered for this title", title = true)
        } else gated = false
        token++
        return on
    }
}

/** The pure part of the 1.22 gate: when the HDMI audio has settled after a switch at [switchAt] (uptime ms). */
object HdmiSettle {
    /**
     * No drop seen this long after the switch: the sink didn't re-sync its audio (or doesn't report it). Review A-S3
     * had 1.5 s; 1.22.1 (living room, a sound system on HDMI): the drop came 1.66 s after the switch, 75 ms after the
     * gate stopped waiting, and the movie played silent. At least 3 s now.
     */
    const val NO_DROP_MS = 3_000L
    /** After the caps come back, a moment of quiet (no further drop or return) for the sink to finish. */
    const val AFTER_BACK_MS = 300L
    /**
     * 1.22.1: the audio device came back (AudioDeviceCallback) but no caps broadcast followed: count it as back this
     * long after the device returned (the living room's caps followed the device by about 150 ms).
     */
    const val DEVICE_ONLY_MS = 700L
    /**
     * Never wait longer than this after the switch request. Review 1.22 A-S3: an AVR or soundbar can take several
     * seconds to report its passthrough caps again after the TV's re-sync, so a drop that was seen gets up to 6 s.
     */
    const val MAX_MS = 6_000L

    /**
     * [dropAt] / [backAt]: the HDMI audio plug broadcast saying no caps / caps again. [goneAt] / [devBackAt] (1.22.1):
     * the HDMI audio output device removed and added (AudioDeviceCallback: AudioPolicy's device disconnect, which can
     * come before the broadcast). Events before the switch don't count.
     */
    fun settled(now: Long, switchAt: Long, dropAt: Long, backAt: Long, goneAt: Long = 0L, devBackAt: Long = 0L): Boolean {
        val since = now - switchAt
        if (since >= MAX_MS) return true
        val drop = maxOf(if (dropAt >= switchAt) dropAt else -1L, if (goneAt >= switchAt) goneAt else -1L)
        if (drop < 0) return since >= NO_DROP_MS
        val back = when {
            backAt >= drop -> backAt
            devBackAt >= drop -> devBackAt + DEVICE_ONLY_MS
            else -> return false
        }
        return now - back >= AFTER_BACK_MS
    }

    /** A drop was seen after [switchAt] (by the broadcast or the device callback). */
    fun dropped(switchAt: Long, dropAt: Long, goneAt: Long) = dropAt >= switchAt || goneAt >= switchAt
}

/** 1.22 item 6: how long the gate may measure an undeclared frame rate before starting without a switch. */
const val GATE_MEASURE_MS = 3_000L

internal fun android.content.Context.activity(): android.app.Activity? {
    var c: android.content.Context? = this
    while (c is android.content.ContextWrapper) { if (c is android.app.Activity) return c; c = c.baseContext }
    return null
}

/** "HEVC 3840x2160 23.976 fps, EAC3": the playing formats, plain (no addresses). */
fun formatLabel(player: ExoPlayer): String {
    val v = player.videoFormat
    val a = player.audioFormat
    val vs = v?.let { listOfNotNull(me.proctor.shieldplayer.AudioFormats.name(it.sampleMimeType).takeIf { n -> n != "unknown" }, if (it.width > 0) "${it.width}x${it.height}" else null,
        it.frameRate.takeIf { r -> r > 1f }?.let { r -> "%.3f fps".format(r) }).joinToString(" ") }
    val au = a?.let { me.proctor.shieldplayer.AudioFormats.name(it.sampleMimeType) }
    return listOfNotNull(vs?.takeIf { it.isNotBlank() }, au).joinToString(", ")
}

/**
 * Frame rate matching for [player] (1.15). Live TV decides once per stream, after it starts: the declared rate when
 * the stream has one, else a second of rendered frames measured. Movies and shows (1.22 item 6) decide BEFORE the
 * viewer hears anything: see [RateMatchHandle.beforePrepare] and [runGate]. Live TV goes back to the TV's own mode
 * when the player closes (after a short grace); a movie or show keeps it until the viewer navigates away (item 7b).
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
        // 1.22: the HDMI audio caps dropping and coming back (a mode switch re-syncs HDMI), for the gate and the log.
        // 1.22.1: when they come back while a movie or show is playing or about to, its audio is selected again (once
        // they've been quiet a moment), so EAC3 or AC3 passthrough is picked again; this also covers a drop that comes
        // after the first sound.
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val recheck = Runnable {
            if (me.proctor.shieldplayer.AudioGuard.reselectOnCapsBack(h.live, h.gated, player.mediaItemCount > 0 && player.playbackState != Player.STATE_IDLE, audioNeedsReselect(player))) {
                ProblemLog.add(ProblemLog.Kind.AUDIO, "Audio re-selected: HDMI audio came back", format = formatLabel(player))
                me.proctor.shieldplayer.reselectAudio(player)
            }
        }
        fun audioBack(afterMs: Long) { main.removeCallbacks(recheck); main.postDelayed(recheck, afterMs) }
        val rx = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context?, i: android.content.Intent?) {
                if (i == null) return
                val plugged = i.getIntExtra(android.media.AudioManager.EXTRA_AUDIO_PLUG_STATE, 0) == 1
                val enc = i.getIntArrayExtra(android.media.AudioManager.EXTRA_ENCODINGS) ?: IntArray(0)
                if (plugged && enc.isNotEmpty()) h.sinkEnc = enc
                if (isInitialStickyBroadcast) return
                val now = android.os.SystemClock.uptimeMillis()
                if (!plugged || enc.isEmpty()) { h.capsDropAt = now; main.removeCallbacks(recheck); ProblemLog.add(ProblemLog.Kind.AUDIO, "HDMI audio caps dropped (none)") }
                else { h.capsBackAt = now; ProblemLog.add(ProblemLog.Kind.AUDIO, "HDMI audio caps back: " + me.proctor.shieldplayer.AudioCaps.names(enc)); audioBack(HdmiSettle.AFTER_BACK_MS) }
            }
        }
        runCatching { ctx.registerReceiver(rx, android.content.IntentFilter(android.media.AudioManager.ACTION_HDMI_AUDIO_PLUG)) }
        // 1.22.1: the HDMI audio output device itself going away and coming back (AudioPolicy's disconnect: in the
        // living room it came before the caps broadcast). Only HDMI outputs count.
        val am = ctx.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager
        val dev = object : android.media.AudioDeviceCallback() {
            private fun hdmi(d: Array<out android.media.AudioDeviceInfo>?) = d.orEmpty().any { it.isSink && me.proctor.shieldplayer.HdmiOut.isHdmi(it.type) }
            override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>?) {
                if (!hdmi(removed)) return
                h.devGoneAt = android.os.SystemClock.uptimeMillis(); main.removeCallbacks(recheck)
                ProblemLog.add(ProblemLog.Kind.AUDIO, "HDMI audio device disconnected")
            }
            override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>?) {
                // The first call lists the devices already there: only a return after a removal counts.
                if (!hdmi(added) || h.devGoneAt == 0L || h.devBackAt > h.devGoneAt) return
                h.devBackAt = android.os.SystemClock.uptimeMillis()
                ProblemLog.add(ProblemLog.Kind.AUDIO, "HDMI audio device back")
                audioBack(HdmiSettle.DEVICE_ONLY_MS + HdmiSettle.AFTER_BACK_MS)
            }
        }
        runCatching { am?.registerAudioDeviceCallback(dev, main) }
        // 1.22.1: audio sink errors, for the watchdog.
        val an = object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onAudioSinkError(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, audioSinkError: Exception) {
                h.sinkErrorAt = android.os.SystemClock.uptimeMillis()
                if (h.sinkErrorAt - DisplayModeMatcher.lastSwitchAt < me.proctor.shieldplayer.AudioWatchdog.WINDOW_MS)
                    ProblemLog.add(ProblemLog.Kind.AUDIO, "Audio output error after a display mode switch: " + audioSinkError.javaClass.simpleName)
            }
        }
        player.addAnalyticsListener(an)
        onDispose {
            main.removeCallbacks(recheck)
            runCatching { ctx.unregisterReceiver(rx) }
            runCatching { am?.unregisterAudioDeviceCallback(dev) }
            runCatching { player.removeAnalyticsListener(an) }
            runCatching { player.clearVideoFrameMetadataListener(l) }
            // 1.19.1 put the TV back at once when a movie or show closed; 1.22 item 7b holds it while the viewer stays
            // on the title's page (going back in at the same rate is then no switch at all) and restores at the next
            // navigation away (DisplayHold), on background, or after 10 minutes. Live TV keeps the grace.
            activity?.let { if (h.live) DisplayModeMatcher.restore(it, why = "live player closed") else DisplayModeMatcher.holdAfterPlayback(it) }
        }
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) activity?.let { DisplayModeMatcher.restore(it, now = true, why = "app went to the background") }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(h.token) {
        if (h.token == 0 || activity == null) return@LaunchedEffect
        if (!h.live) {
            val g = h.gen
            kotlinx.coroutines.coroutineScope {
                // 1.22.1: the audio watchdog runs beside the gate and takes over once the sound is on.
                launch { try { audioWatch(h, player, activity, g) } finally { if (h.gen == g) h.audioRepairing = false } }
                try { runGate(h, player, activity, lifecycle, g) } finally { if (h.gated && h.gen == g) ungate(h, player, seekBack = false) }
            }
            return@LaunchedEffect
        }
        if (!h.setting.applies(h.live)) { DisplayModeMatcher.restore(activity, why = "live TV doesn't switch"); return@LaunchedEffect }
        // Living room 1.17 #25: the switch came after the picture started. The stream's declared frame rate is known
        // as soon as its tracks are (before the first frame), so the mode is chosen then. Only when the stream
        // declares none does it wait for the picture and measure, and either way it switches once per stream.
        var waited = 0
        while (waited < 15_000 && declared(player)?.frameRate?.takeIf { it > 1f } == null && !(player.playbackState == Player.STATE_READY && player.videoFormat != null)) { delay(50); waited += 50 }
        val f = declared(player) ?: player.videoFormat ?: return@LaunchedEffect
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
        DisplayModeMatcher.match(activity, rate, FrameRates.presumedInterlaced(h.live, f.height, rate), why = "live, " + FrameRates.label(rate))?.let { state.showToast(it) }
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

private fun declared(player: ExoPlayer): androidx.media3.common.Format? = player.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
    ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } } ?: player.videoFormat

/**
 * 1.22 item 6 (living room, EAC3 on 1.21: the sound started, cut out for a moment at the switch, then came back): a
 * movie or show starts the way Netflix and Prime Video do. Black screen and no sound while the rate is decided and the
 * TV switches; then it plays from the resume point with sound.
 * 1. A rate remembered for this title already switched in [RateMatchHandle.beforePrepare].
 * 2. Else the declared rate, as soon as the tracks are known (the player is prepared but paused, audio off).
 * 3. Else the picture plays silently under the black screen and the rate is measured, for at most [GATE_MEASURE_MS];
 *    not measured by then: it starts without switching (as 1.21 did when it couldn't tell).
 * 4. After a switch it waits for the HDMI audio caps to drop and come back ([HdmiSettle]: no drop in 3 s, carry on;
 *    a drop (the caps broadcast or the audio device leaving), wait for it to come back plus 300 ms of quiet; at most
 *    6 s from the switch request). 1.22.1: [audioWatch] then makes sure the sound plays.
 * 5. Back to the resume point (exact; nothing was heard), audio on, play.
 */
@OptIn(UnstableApi::class)
private suspend fun runGate(h: RateMatchHandle, player: ExoPlayer, activity: android.app.Activity, lifecycle: androidx.lifecycle.Lifecycle, g: Int) {
    if (!h.gated || h.gen != g) return
    val t0 = h.gateStartMs
    fun now() = android.os.SystemClock.uptimeMillis()
    // Review 1.22 A-S1: wait until the tracks are known (not for a video track): a title with no video starts at once.
    suspend fun tracksKnown(capMs: Int) {
        var waited = 0
        while (waited < capMs && player.currentTracks.groups.isEmpty() && player.playbackState != Player.STATE_READY && player.playbackState != Player.STATE_IDLE) { delay(50); waited += 50 }
    }
    fun hasVideo() = player.currentTracks.groups.any { it.type == C.TRACK_TYPE_VIDEO }
    var rate: Float? = null
    val hit = RateMemoryStore.of(activity).hit(h.keys.firstOrNull(), h.keys.getOrNull(1))
    // Review 1.22 #3: a remembered rate already switched the TV; the stream's declared rate (when it has one) still has
    // the last word once its tracks are known. Review A-S2: a rate known only from the series (no rate of this episode's
    // own) is checked by measuring during playback and corrected for the episode (CheckAfterStart below).
    var fromMemory = false
    var checkSeries = false
    if (hit != null) {
        rate = hit.rate; fromMemory = true; checkSeries = !hit.own
        ProblemLog.add(ProblemLog.Kind.START, "Frame rate remembered: ${FrameRates.label(hit.rate).removeSuffix(" Hz")} fps" + if (hit.own) "" else " (from the series)")
        tracksKnown(3_000)
        if (h.gen != g) return
        declared(player)?.frameRate?.let { FrameRates.declared(it) }?.let { d ->
            checkSeries = false
            if (!FrameRates.same(d, hit.rate)) { ProblemLog.add(ProblemLog.Kind.START, "Frame rate declared ${FrameRates.label(d).removeSuffix(" Hz")} fps, not the remembered one"); rate = d; fromMemory = false }
            else if (!hit.own) fromMemory = false // declared and the same: this episode gets its own entry
        }
    } else {
        // Tracks first (a declared rate). Network time to the first tracks isn't the gate's: up to 15 s, as before.
        tracksKnown(15_000)
        if (h.gen != g) return
        rate = declared(player)?.frameRate?.let { FrameRates.declared(it) }
        if (rate != null) ProblemLog.add(ProblemLog.Kind.START, "Frame rate declared: ${FrameRates.label(rate).removeSuffix(" Hz")} fps")
        else if (!hasVideo()) ProblemLog.add(ProblemLog.Kind.START, "No video track: started at once")
        else {
            // Measure: the picture plays silently under the title's art.
            android.util.Log.i("CatsEye", "Frame rate: not declared, measuring (sound held)")
            player.playWhenReady = true
            var w = 0
            while (w < 15_000 && player.playbackState == Player.STATE_BUFFERING) { delay(50); w += 50 }
            val m0 = now()
            while (h.fps.result == null && now() - m0 < GATE_MEASURE_MS && player.playbackState != Player.STATE_IDLE) delay(50)
            if (h.gen != g) return
            player.playWhenReady = false
            rate = h.fps.result
            ProblemLog.add(ProblemLog.Kind.START, rate?.let { "Frame rate measured: ${FrameRates.label(it).removeSuffix(" Hz")} fps in ${now() - m0} ms" }
                ?: "Frame rate not measured in ${GATE_MEASURE_MS / 1000} s: started without a switch")
        }
    }
    if (h.gen != g) return
    // Only a declared or measured rate is written (never one read back from memory, which would spread a wrong one).
    if (rate != null && !fromMemory && h.keys.isNotEmpty()) RateMemoryStore.remember(activity, h.keys, rate!!)
    if (rate != null && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
        val before = DisplayModeMatcher.switches
        if (!fromMemory || checkSeries) DisplayModeMatcher.match(activity, rate!!, false, why = "before playback", title = true)
        // Review 1.22 #4: any switch or restore in the settle window (a restore at navigation counts) waits for the HDMI audio.
        val switched = DisplayModeMatcher.switches != before || now() - DisplayModeMatcher.lastSwitchAt < HdmiSettle.MAX_MS
        android.util.Log.i("CatsEye", "Display mode switch: " + if (switched) "yes, before the sound" else "no (already right, no such mode, or already applied)")
        if (switched) {
            val at = DisplayModeMatcher.lastSwitchAt
            while (!HdmiSettle.settled(now(), at, h.capsDropAt, h.capsBackAt, h.devGoneAt, h.devBackAt)) { delay(50); if (h.gen != g) return }
            ProblemLog.add(ProblemLog.Kind.DISPLAY, "Settled ${now() - at} ms after the switch" +
                if (HdmiSettle.dropped(at, h.capsDropAt, h.devGoneAt)) (if (h.capsBackAt >= maxOf(h.capsDropAt, h.devGoneAt) || h.devBackAt >= maxOf(h.capsDropAt, h.devGoneAt)) " (HDMI audio dropped and came back)" else " (HDMI audio still away)")
                else " (no HDMI audio drop seen in ${HdmiSettle.NO_DROP_MS} ms)")
        }
    }
    if (h.gen != g) return
    if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) { ungate(h, player, seekBack = true, play = false); return }
    ungate(h, player, seekBack = true)
    // Time to first sound: from the press (the gate's start) to the player playing with audio on.
    var w = 0
    while (!player.isPlaying && w < 10_000) { delay(20); w += 20; if (h.gen != g) return }
    val ms = now() - t0
    android.util.Log.i("CatsEye", "Time to first audio: $ms ms")
    ProblemLog.add(ProblemLog.Kind.START, "Time to first audio: $ms ms" + (rate?.let { " at ${FrameRates.label(it)}" } ?: ""), format = formatLabel(player))
    // Review 1.22 A-S2: a series rate used for this episode is checked against the playing picture (frames keep coming
    // into the estimator), and the episode gets its own entry: the measured rate, which the next play uses. No switch
    // mid-play.
    if (checkSeries && hit != null) {
        h.fps.reset()
        var m = 0
        while (h.fps.result == null && m < 20_000) { delay(100); m += 100; if (h.gen != g) return }
        val measured = h.fps.result ?: return
        h.keys.firstOrNull()?.let { RateMemoryStore.remember(activity, listOf(it), measured) }
        if (!FrameRates.same(measured, hit.rate)) ProblemLog.add(ProblemLog.Kind.START,
            "Series rate ${FrameRates.label(hit.rate).removeSuffix(" Hz")} fps was wrong for this episode: measured ${FrameRates.label(measured).removeSuffix(" Hz")} fps, used next time")
    }
}

/** 1.22.1: the stream's audio needs selecting again (see [me.proctor.shieldplayer.AudioGuard.needsReselect]). */
fun audioNeedsReselect(player: Player): Boolean = me.proctor.shieldplayer.AudioGuard.needsReselect(
    player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.map { g -> g.isSelected to (0 until g.length).map { g.isTrackSupported(it) } })

/**
 * 1.22.1: a movie must never end up silent because of frame rate matching. Once the gate has turned the sound on, for
 * [me.proctor.shieldplayer.AudioWatchdog.WINDOW_MS] after a display mode switch: "Audio format not supported" or an
 * audio sink error gets the audio re-selected up to twice, 1 s apart; still nothing playable while the TV's sink
 * does take the format, the TV goes back to its own mode, audio is re-selected once that has settled, and this title
 * isn't matched again on this TV ([me.proctor.shieldplayer.NoMatchStore]). Each step goes to the problem log.
 */
private suspend fun audioWatch(h: RateMatchHandle, player: ExoPlayer, activity: android.app.Activity, g: Int) {
    fun now() = android.os.SystemClock.uptimeMillis()
    // The sound isn't on while gated; the watch starts when it is.
    while (h.gated) { delay(50); if (h.gen != g) return }
    if (h.gen != g) return
    val switchAt = DisplayModeMatcher.lastSwitchAt
    if (switchAt == 0L || now() - switchAt > me.proctor.shieldplayer.AudioWatchdog.WINDOW_MS) return
    val wd = me.proctor.shieldplayer.AudioWatchdog(switchAt)
    fun mimes() = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.flatMap { gr -> (0 until gr.length).map { gr.getTrackFormat(it).sampleMimeType } }
    while (!wd.done) {
        delay(me.proctor.shieldplayer.AudioWatchdog.TICK_MS)
        if (h.gen != g) return
        val t = now()
        val quiet = HdmiSettle.settled(t, switchAt, h.capsDropAt, h.capsBackAt, h.devGoneAt, h.devBackAt)
        val problem = audioProblem(player)
        val act = wd.step(t, problem != null, h.sinkErrorAt, quiet, me.proctor.shieldplayer.AudioGuard.sinkTakes(mimes(), h.sinkEnc ?: directEncodings()))
        h.audioRepairing = wd.triggered && !wd.done || act == me.proctor.shieldplayer.AudioWatchdog.Action.RESTORE
        when (act) {
            me.proctor.shieldplayer.AudioWatchdog.Action.NONE -> Unit
            me.proctor.shieldplayer.AudioWatchdog.Action.RESELECT -> {
                ProblemLog.add(ProblemLog.Kind.AUDIO, "Audio watchdog: " + (problem ?: "audio output error") + " ${t - switchAt} ms after the switch; re-selecting audio (try ${wd.reselects} of ${me.proctor.shieldplayer.AudioWatchdog.MAX_RESELECTS})", format = formatLabel(player))
                me.proctor.shieldplayer.reselectAudio(player)
            }
            me.proctor.shieldplayer.AudioWatchdog.Action.RECOVERED ->
                ProblemLog.add(ProblemLog.Kind.AUDIO, "Audio watchdog: sound playable after ${wd.reselects} re-select" + (if (wd.reselects == 1) "" else "s"), format = formatLabel(player))
            me.proctor.shieldplayer.AudioWatchdog.Action.GIVE_UP ->
                ProblemLog.add(ProblemLog.Kind.AUDIO, "Audio watchdog: " + (problem ?: "audio output error") + " and this TV's audio doesn't take it at any rate; the switch isn't to blame, matching kept")
            me.proctor.shieldplayer.AudioWatchdog.Action.RESTORE -> {
                ProblemLog.add(ProblemLog.Kind.DISPLAY, "Audio watchdog: " + (problem ?: "audio output error") + " after ${wd.reselects} re-selects; putting the TV back to its own mode and not matching this title on this TV again", format = formatLabel(player))
                h.keys.firstOrNull()?.let { me.proctor.shieldplayer.NoMatchStore.add(activity, it) }
                h.noMatch = true
                val at0 = DisplayModeMatcher.lastSwitchAt
                DisplayModeMatcher.restore(activity, now = true, why = "no sound after the switch")
                val at = DisplayModeMatcher.lastSwitchAt
                if (at != at0) while (!HdmiSettle.settled(now(), at, h.capsDropAt, h.capsBackAt, h.devGoneAt, h.devBackAt)) { delay(50); if (h.gen != g) return }
                me.proctor.shieldplayer.reselectAudio(player)
                delay(500)
                if (h.gen != g) return
                ProblemLog.add(ProblemLog.Kind.AUDIO, "Audio re-selected at the TV's own mode" + (if (at != at0) " (settled ${now() - at} ms after the restore)" else " (no mode to restore)") + ": " +
                    (audioProblem(player)?.let { "still $it" } ?: "sound playable"), format = formatLabel(player))
            }
        }
    }
}

/**
 * 1.22.1 (garage pass): a sink that sent no HDMI plug broadcast (the garage Shield) is asked directly which passthrough
 * encodings it takes now (what Media3 asks too), so an EAC3 title on a TV without EAC3 isn't blamed on the switch.
 */
private fun directEncodings(): IntArray? = if (android.os.Build.VERSION.SDK_INT < 29) null else runCatching {
    val attrs = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA)
        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE).build()
    intArrayOf(5, 6, 18, 7, 8, 14, 17).filter { e ->
        android.media.AudioTrack.isDirectPlaybackSupported(android.media.AudioFormat.Builder().setEncoding(e).setSampleRate(48_000)
            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_STEREO).build(), attrs)
    }.toIntArray()
}.getOrNull()

private fun ungate(h: RateMatchHandle, player: ExoPlayer, seekBack: Boolean, play: Boolean = true) {
    if (!h.gated) return
    if (seekBack && kotlin.math.abs(player.currentPosition - h.startPos) > 40) player.seekTo(h.startPos)
    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false).build()
    h.gated = false
    if (play) player.playWhenReady = true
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
                RateMatch.OFF -> "Match frame rate is off: the TV stays at its own refresh rate, with no black screen."
                RateMatch.ON -> "Match frame rate is on: the TV switches to each video's rate (23.976 for films, 50 or 59.94 for TV). The screen goes black for a moment when a movie or channel starts and when it stops."
                RateMatch.VOD_ONLY -> "Match frame rate is on for movies and shows: the screen goes black for a moment when one starts and when it stops. Live TV stays at the TV's own rate."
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
                if (onTest != null) {
                    PillButton("▶  Test feeds (a few seconds each)", onClick = onTest, modifier = Modifier.fillMaxWidth())
                    TvText("Plays each feed in turn on this stream, one at a time.", size = TvType.small, color = t.textMuted, maxLines = 2, modifier = Modifier.probe("feeds_test_note"))
                }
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
