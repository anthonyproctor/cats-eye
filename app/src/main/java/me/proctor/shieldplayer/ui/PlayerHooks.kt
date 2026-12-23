@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package me.proctor.shieldplayer.ui

import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import me.proctor.shieldplayer.ProblemLog

/**
 * 1.22 problem log, the players' side: what plays (title or channel name, formats) and what goes wrong with it
 * (rebuffers, audio sink and codec errors such as AudioTrack -32 at an HDMI re-sync, video decoder errors, player
 * errors), each to [ProblemLog]. Names only, never a stream address. [title] is the title or channel name shown.
 */
@OptIn(UnstableApi::class)
@Composable
fun ProblemLogHook(player: ExoPlayer, title: String, live: Boolean) {
    DisposableEffect(player, title) {
        ProblemLog.Now.title = title
        val watch = RebufferWatch()
        val l = object : AnalyticsListener {
            override fun onTracksChanged(t: AnalyticsListener.EventTime, tracks: androidx.media3.common.Tracks) { ProblemLog.Now.format = formatLabel(player) }
            override fun onVideoInputFormatChanged(t: AnalyticsListener.EventTime, f: androidx.media3.common.Format, d: androidx.media3.exoplayer.DecoderReuseEvaluation?) { ProblemLog.Now.format = formatLabel(player) }
            override fun onAudioInputFormatChanged(t: AnalyticsListener.EventTime, f: androidx.media3.common.Format, d: androidx.media3.exoplayer.DecoderReuseEvaluation?) { ProblemLog.Now.format = formatLabel(player) }
            override fun onAudioSinkError(t: AnalyticsListener.EventTime, e: Exception) { ProblemLog.add(ProblemLog.Kind.AUDIO, "Audio output error: " + audioErr(e)) }
            override fun onAudioCodecError(t: AnalyticsListener.EventTime, e: Exception) { ProblemLog.add(ProblemLog.Kind.AUDIO, "Audio decoder error: " + e.javaClass.simpleName) }
            override fun onVideoCodecError(t: AnalyticsListener.EventTime, e: Exception) { ProblemLog.add(ProblemLog.Kind.VIDEO, "Video decoder error: " + e.javaClass.simpleName) }
            override fun onPlayerError(t: AnalyticsListener.EventTime, e: PlaybackException) {
                val kind = if (me.proctor.shieldplayer.VideoSupport.isDecoderError(e.errorCode)) ProblemLog.Kind.VIDEO else ProblemLog.Kind.PLAYER
                ProblemLog.add(kind, (if (live) "Live: " else "") + e.errorCodeName)
            }
            override fun onPlaybackStateChanged(t: AnalyticsListener.EventTime, st: Int) {
                when (watch.state(st, player.playWhenReady, System.currentTimeMillis())) {
                    RebufferWatch.Event.REBUFFER -> ProblemLog.add(ProblemLog.Kind.REBUFFER, if (live) "Live stream rebuffering" else "Rebuffering")
                    null -> {}
                }
            }
            override fun onMediaItemTransition(t: AnalyticsListener.EventTime, item: androidx.media3.common.MediaItem?, reason: Int) { watch.reset() }
            override fun onTimelineChanged(t: AnalyticsListener.EventTime, reason: Int) { if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) watch.reset() }
            override fun onPositionDiscontinuity(t: AnalyticsListener.EventTime, o: Player.PositionInfo, n: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) watch.seeked()
            }
        }
        player.addAnalyticsListener(l)
        onDispose { player.removeAnalyticsListener(l) }
    }
}

/** "AudioTrack error -32" (the Android error number only). */
private fun audioErr(e: Exception): String {
    val code = (e as? androidx.media3.exoplayer.audio.AudioSink.WriteException)?.errorCode
        ?: (e as? androidx.media3.exoplayer.audio.AudioSink.InitializationException)?.audioTrackState
    return e.javaClass.simpleName + (code?.let { " $it" } ?: "")
}

/**
 * Tells a rebuffer (buffering again after playing, not after a seek or at the start) from the rest. Pure, tested in
 * ProblemLogTest.
 */
class RebufferWatch {
    enum class Event { REBUFFER }
    private var played = false
    private var seekAt = 0L

    fun seeked(now: Long = System.currentTimeMillis()) { seekAt = now }
    /** A new stream (a feed switch keeps the title): its first buffering is a start, not a rebuffer. */
    fun reset() { played = false }

    fun state(st: Int, playWhenReady: Boolean, now: Long): Event? {
        if (st == Player.STATE_READY) { played = true; return null }
        if (st == Player.STATE_IDLE || st == Player.STATE_ENDED) { played = false; return null }
        if (st == Player.STATE_BUFFERING && played && playWhenReady && now - seekAt > 1_500) return Event.REBUFFER
        return null
    }
}

/**
 * 1.22 item 7c: leaving a player must not wait on the player's release (which blocks the main thread while the
 * decoders and the audio output close). The player is stopped at once (no more sound or network), and released
 * just after the next screen's first frame. The two times go to the log ("Player exit").
 */
@OptIn(UnstableApi::class)
fun releaseAfterFrame(player: ExoPlayer, what: String) {
    val closedAt = android.os.SystemClock.uptimeMillis()
    runCatching { player.playWhenReady = false; player.stop() }
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    val once = java.util.concurrent.atomic.AtomicBoolean(false)
    // Review 1.22 #7: with no frame coming (the display off), it's released after a second anyway; exactly once.
    main.postDelayed({ if (once.compareAndSet(false, true)) runCatching { player.release() } }, 1_000)
    android.view.Choreographer.getInstance().postFrameCallback {
        val frameAt = android.os.SystemClock.uptimeMillis()
        main.post {
            if (!once.compareAndSet(false, true)) return@post
            val t = android.os.SystemClock.uptimeMillis()
            runCatching { player.release() }
            val rel = android.os.SystemClock.uptimeMillis() - t
            val back = ExitTiming.backAt.takeIf { it in 1..closedAt }?.let { frameAt - it }
            android.util.Log.i("CatsEye", "Player exit ($what): next screen's first frame ${frameAt - closedAt} ms after close" +
                (back?.let { ", $it ms after Back" } ?: "") + "; release took $rel ms (after that frame)")
            ExitTiming.backAt = 0L
        }
    }
}

/** When Back was pressed in a player (uptime ms), for the exit timing in the log. */
object ExitTiming { @Volatile var backAt = 0L }
