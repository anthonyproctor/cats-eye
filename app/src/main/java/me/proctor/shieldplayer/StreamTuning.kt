@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package me.proctor.shieldplayer

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator

/**
 * Per-channel buffer and decoder settings for the live player (1.12). One player serves every channel, so the
 * load control and codec selector switch underneath it; a switch takes effect at the next prepare (each channel
 * change, or a retune after the setting changes).
 */
@OptIn(UnstableApi::class)
class StreamTuning {
    @Volatile var buffer = BufferPreset.NORMAL; private set
    @Volatile var decoder = DecoderPref.AUTO; private set

    /** Call right before preparing a channel. */
    fun use(b: BufferPreset, d: DecoderPref) { buffer = b; decoder = d; loadControl.active = b }

    val loadControl = SwitchableLoadControl()

    val codecSelector = MediaCodecSelector { mime, secure, tunneling ->
        val all = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
        if (decoder == DecoderPref.SOFTWARE && MimeTypes.isVideo(mime)) softwareFirst(all) { it.softwareOnly } else all
    }

    companion object {
        /** Software decoders first, keeping each group's own order. */
        fun <T> softwareFirst(list: List<T>, isSoftware: (T) -> Boolean): List<T> = list.partition(isSoftware).let { it.first + it.second }
    }
}

/**
 * A [LoadControl] that hands decisions to the preset in use. Every preset sees every lifecycle call (so each
 * knows the player), and each has its own allocator, so switching between prepares never mixes their memory.
 */
@OptIn(UnstableApi::class)
class SwitchableLoadControl : LoadControl {
    private val controls: Map<BufferPreset, DefaultLoadControl> = BufferPreset.entries.associateWith { b ->
        DefaultLoadControl.Builder().setBufferDurationsMs(b.minMs, b.maxMs, b.startMs, b.rebufferMs).build()
    }
    @Volatile var active = BufferPreset.NORMAL
    private val cur get() = controls.getValue(active)

    override fun onPrepared(playerId: PlayerId) = controls.values.forEach { it.onPrepared(playerId) }
    override fun onTracksSelected(parameters: LoadControl.Parameters, trackGroups: TrackGroupArray, trackSelections: Array<out ExoTrackSelection?>) =
        controls.values.forEach { it.onTracksSelected(parameters, trackGroups, trackSelections) }
    override fun onStopped(playerId: PlayerId) = controls.values.forEach { it.onStopped(playerId) }
    override fun onReleased(playerId: PlayerId) = controls.values.forEach { it.onReleased(playerId) }
    override fun getAllocator(playerId: PlayerId): Allocator = cur.getAllocator(playerId)
    override fun getBackBufferDurationUs(playerId: PlayerId) = cur.getBackBufferDurationUs(playerId)
    override fun retainBackBufferFromKeyframe(playerId: PlayerId) = cur.retainBackBufferFromKeyframe(playerId)
    override fun shouldContinueLoading(parameters: LoadControl.Parameters) = cur.shouldContinueLoading(parameters)
    override fun shouldStartPlayback(parameters: LoadControl.Parameters) = cur.shouldStartPlayback(parameters)
}

/**
 * 1.18 Playback doctor: counts the bytes the stream's HTTP reads bring in (no addresses, no contents), so the player
 * can tell how fast the stream arrives against what it needs ([RateWindow]).
 */
@OptIn(UnstableApi::class)
class ByteMeter : androidx.media3.datasource.TransferListener {
    @Volatile var total = 0L; private set
    override fun onTransferInitializing(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
    override fun onTransferStart(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
    override fun onBytesTransferred(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
        if (isNetwork && bytesTransferred > 0) total += bytesTransferred
    }
    override fun onTransferEnd(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
}

/** Live numbers the player reports (decoder name, measured bitrate, dropped frames) for the stream info panel. */
@OptIn(UnstableApi::class)
class StreamStats : AnalyticsListener {
    @Volatile var videoDecoder: String? = null
    @Volatile var audioDecoder: String? = null
    @Volatile var measuredBps: Long = 0
    @Volatile var dropped: Int = 0

    fun reset() { videoDecoder = null; audioDecoder = null; measuredBps = 0; dropped = 0 }

    override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) { videoDecoder = decoderName }
    override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) { audioDecoder = decoderName }
    override fun onBandwidthEstimate(eventTime: AnalyticsListener.EventTime, totalLoadTimeMs: Int, totalBytesLoaded: Long, bitrateEstimate: Long) { measuredBps = bitrateEstimate }
    override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) { dropped += droppedFrames }
}

/**
 * What the stream info panel shows. Built only from formats and counters: it has no way to reach the stream
 * address, which carries the login, and [lines] never prints anything that looks like one.
 */
object StreamInfo {
    data class Snapshot(
        val width: Int = 0, val height: Int = 0, val fps: Float = -1f,
        val videoMime: String? = null, val videoCodecs: String? = null, val videoBitrate: Int = -1,
        val audioMime: String? = null, val audioCodecs: String? = null, val channels: Int = -1, val sampleRate: Int = -1,
        val audioBitrate: Int = -1, val audioLanguage: String? = null,
        val videoDecoder: String? = null, val audioDecoder: String? = null,
        val measuredBps: Long = 0, val dropped: Int = 0, val bufferedMs: Long = 0,
        val buffer: BufferPreset = BufferPreset.NORMAL, val decoderPref: DecoderPref = DecoderPref.AUTO,
        val behindLiveMs: Long? = null,
    )

    @OptIn(UnstableApi::class)
    fun snapshot(video: Format?, audio: Format?, stats: StreamStats, bufferedMs: Long, tuning: StreamTuning, behindLiveMs: Long?) = Snapshot(
        width = video?.width ?: 0, height = video?.height ?: 0, fps = video?.frameRate ?: -1f,
        videoMime = video?.sampleMimeType, videoCodecs = video?.codecs, videoBitrate = video?.bitrate ?: -1,
        audioMime = audio?.sampleMimeType, audioCodecs = audio?.codecs, channels = audio?.channelCount ?: -1,
        sampleRate = audio?.sampleRate ?: -1, audioBitrate = audio?.bitrate ?: -1, audioLanguage = audio?.language,
        videoDecoder = stats.videoDecoder, audioDecoder = stats.audioDecoder, measuredBps = stats.measuredBps,
        dropped = stats.dropped, bufferedMs = bufferedMs, buffer = tuning.buffer, decoderPref = tuning.decoder,
        behindLiveMs = behindLiveMs,
    )

    fun lines(s: Snapshot): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        out += "Resolution" to if (s.width > 0 && s.height > 0) "${s.width} × ${s.height}${quality(s.height)}" + (if (s.fps > 0) " at ${fps(s.fps)} fps" else "") else "Waiting for video"
        out += "Video" to (codecName(s.videoMime, s.videoCodecs) ?: "None")
        out += "Audio" to (codecName(s.audioMime, s.audioCodecs)?.let { a ->
            a + (if (s.channels > 0) ", ${channelWords(s.channels)}" else "") + (if (s.sampleRate > 0) ", ${s.sampleRate / 1000.0} kHz".replace(".0 kHz", " kHz") else "") +
                (s.audioLanguage?.takeIf { it.isNotBlank() && it != "und" }?.let { ", $it" } ?: "")
        } ?: "None")
        val declared = listOf(s.videoBitrate, s.audioBitrate).filter { it > 0 }.sum()
        out += "Bitrate" to when {
            s.measuredBps > 0 && declared > 0 -> "${mbps(s.measuredBps)} measured (stream says ${mbps(declared.toLong())})"
            s.measuredBps > 0 -> "${mbps(s.measuredBps)} measured"
            declared > 0 -> mbps(declared.toLong())
            else -> "Measuring…"
        }
        out += "Decoder" to (listOfNotNull(s.videoDecoder, s.audioDecoder).joinToString(", ").ifEmpty { "Starting…" }) + "  ·  ${s.decoderPref.label}"
        out += "Buffer" to "${"%.1f".format(s.bufferedMs / 1000.0)} s ahead  ·  ${s.buffer.label}"
        if (s.dropped > 0) out += "Dropped frames" to "${s.dropped}"
        s.behindLiveMs?.let { out += "Live" to if (it < 3_000) "At live" else "${clock(it)} behind live" }
        // Belt and braces: nothing here should ever look like an address or carry a login.
        return out.map { (k, v) -> k to scrub(v) }
    }

    fun scrub(v: String): String = if (v.contains("://") || v.contains('/') && v.contains('@')) "Hidden" else v

    fun quality(h: Int) = when { h >= 2000 -> " (4K)"; h >= 1000 -> " (1080)"; h >= 700 -> " (720)"; h >= 560 -> " (576)"; h >= 470 -> " (480)"; else -> "" }
    private fun fps(f: Float) = if (f % 1f == 0f) f.toInt().toString() else "%.2f".format(f).trimEnd('0').trimEnd('.')
    fun mbps(bps: Long) = if (bps >= 1_000_000) "%.1f Mbps".format(bps / 1_000_000.0) else "${bps / 1000} kbps"
    fun clock(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
    private fun channelWords(n: Int) = when (n) { 1 -> "mono"; 2 -> "stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> "$n channels" }

    fun codecName(mime: String?, codecs: String?): String? = when (mime) {
        null -> null
        MimeTypes.VIDEO_H264 -> "H.264 (AVC)"
        MimeTypes.VIDEO_H265 -> "H.265 (HEVC)"
        MimeTypes.VIDEO_MPEG2 -> "MPEG-2"
        MimeTypes.VIDEO_AV1 -> "AV1"
        MimeTypes.VIDEO_VP9 -> "VP9"
        MimeTypes.AUDIO_AAC -> "AAC"
        MimeTypes.AUDIO_AC3 -> "Dolby Digital (AC-3)"
        MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Digital Plus (E-AC-3)"
        MimeTypes.AUDIO_MPEG, MimeTypes.AUDIO_MPEG_L2 -> "MPEG audio"
        MimeTypes.AUDIO_OPUS -> "Opus"
        MimeTypes.AUDIO_DTS -> "DTS"
        else -> mime.substringAfter('/').uppercase()
    }?.let { n -> codecs?.takeIf { it.isNotBlank() && it.length <= 40 && !it.contains('/') }?.let { "$n · $it" } ?: n }
}
