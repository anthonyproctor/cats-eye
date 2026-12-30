@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package me.proctor.shieldplayer

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.ui.AspectRatioFrameLayout
import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.MiniHttp
import me.proctor.shieldplayer.sync.SyncManager
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * Audio delay for lip sync: holds PCM back by [delayMs] (0 to 500 ms, 50 ms steps). Media3 has no audio offset,
 * so this audio processor inserts that much time in front of the sound. Delays only (sound later than picture),
 * which is the usual fix when a TV's picture processing lags.
 */
@OptIn(UnstableApi::class)
class DelayAudioProcessor : BaseAudioProcessor() {
    @Volatile var delayMs = 0
    private var pending: ByteArray = ByteArray(0)
    private var activeDelay = -1

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val fmt = inputAudioFormat
        if (activeDelay != delayMs) {
            activeDelay = delayMs
            val bytes = (fmt.sampleRate.toLong() * activeDelay / 1000).toInt() * fmt.channelCount * 2
            pending = ByteArray(bytes) // silence first, then the delayed stream
        }
        val inBytes = ByteArray(inputBuffer.remaining()).also { inputBuffer.get(it) }
        val all = pending + inBytes
        val out = all.copyOfRange(0, inBytes.size)
        pending = all.copyOfRange(inBytes.size, all.size)
        replaceOutputBuffer(out.size).order(ByteOrder.nativeOrder()).put(out).flip()
    }

    override fun onFlush() { activeDelay = -1 }
    override fun onReset() { pending = ByteArray(0); activeDelay = -1 }
}

/**
 * A renderers factory whose audio goes through [delay]. The sink reads the TV's HDMI audio capabilities from
 * [ctx], so AC3, EAC3 and DTS go out as passthrough when the TV or receiver takes them (living room #6); otherwise
 * a decoder on this device decodes, and with neither the player says the format isn't supported (AudioFormats).
 *
 * 1.29 (Wolf of Wall Street played silent: DTS, and neither the Shield nor the TV takes it): Media3's FFmpeg audio
 * renderer (module ffmpeg-decoder: DTS, AC3, EAC3, TrueHD) is on with [EXTENSION_RENDERER_MODE_ON], which puts it
 * AFTER the MediaCodec audio renderer. The track selector takes the first renderer that handles a track, and the
 * MediaCodec renderer handles AC3 or EAC3 whenever the sink takes it as passthrough, so the living room's passthrough
 * is unchanged; FFmpeg decodes only what nothing ahead of it can play. Both renderers share the one sink built here,
 * so decoded PCM goes through [delay] like every other decoded track (Release129Test).
 */
@OptIn(UnstableApi::class)
fun renderersWithDelay(ctx: Context, delay: DelayAudioProcessor, gate: PcmGate.Holder? = null): DefaultRenderersFactory = object : DefaultRenderersFactory(ctx) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink {
        val sink = DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(delay)).build()
        return gate?.let { h -> PcmGate(sink).also { h.gate = it } } ?: sink
    }
}.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

/**
 * 1.36 multiview (design "Audio", second opinion 11): while two games play, both players send PCM only. A bitstream
 * (AC3, E-AC3, DTS) to the receiver ignores the player's volume, so the unheard tile couldn't be muted, and there's
 * one passthrough output. With [pcmOnly] on, this sink says it can't take anything but PCM, so the track selector
 * moves compressed audio to a decoder (MediaCodec or the bundled FFmpeg extension) and the volume works. Turning it
 * back off on one game tells the player the capabilities changed, and passthrough returns with no rebuild.
 */
@OptIn(UnstableApi::class)
class PcmGate(sink: AudioSink) : androidx.media3.exoplayer.audio.ForwardingAudioSink(sink) {
    /** Where the renderers factory hands the gate it built (it's made on the player's own thread). */
    class Holder { @Volatile var gate: PcmGate? = null }

    @Volatile var pcmOnly = false; private set
    @Volatile private var listener: AudioSink.Listener? = null

    override fun setListener(listener: AudioSink.Listener) { this.listener = listener; super.setListener(listener) }

    override fun supportsFormat(format: androidx.media3.common.Format): Boolean = if (pcmOnly && !isPcm(format)) false else super.supportsFormat(format)

    override fun getFormatSupport(format: androidx.media3.common.Format): Int =
        if (pcmOnly && !isPcm(format)) AudioSink.SINK_FORMAT_UNSUPPORTED else super.getFormatSupport(format)

    /** True when it changed; the player then re-selects its audio against the new capabilities. */
    fun set(on: Boolean): Boolean {
        if (on == pcmOnly) return false
        pcmOnly = on
        listener?.let { runCatching { it.onAudioCapabilitiesChanged() } }
        return true
    }

    companion object {
        fun isPcm(f: androidx.media3.common.Format) = f.sampleMimeType == androidx.media3.common.MimeTypes.AUDIO_RAW
    }
}

/**
 * 1.19.1 (living room, Sky Sports had no sound): switching the TV's refresh rate re-syncs HDMI, and for about a second the
 * sink reports no AC3 or EAC3 passthrough. Media3's DefaultAudioSink notices when the capabilities come back and tells
 * the track selector, but DefaultTrackSelector only re-selects on that when
 * `allowInvalidateSelectionsOnRendererCapabilitiesChange` is set, and it's off by default, so the EAC3 track picked
 * as "unsupported" during the re-sync stayed unselected and the channel played silent. Every Cats Eye player that plays
 * a stream with sound uses this selector, so audio comes back on its own when the TV's audio capabilities change.
 */
@OptIn(UnstableApi::class)
fun catsEyeTrackSelector(ctx: Context): androidx.media3.exoplayer.trackselection.DefaultTrackSelector =
    androidx.media3.exoplayer.trackselection.DefaultTrackSelector(ctx,
        androidx.media3.exoplayer.trackselection.DefaultTrackSelector.Parameters.Builder(ctx)
            .setAllowInvalidateSelectionsOnRendererCapabilitiesChange(true).build())

/**
 * How long "Audio format not supported" waits for the audio capabilities to settle (an HDMI re-sync reports none for
 * about a second) before it's shown; a re-selection with a playable track in that time cancels it.
 */
const val AUDIO_SETTLE_MS = 4_000L

/** How long an HDMI re-sync after a display mode switch takes to settle (the TV dark, the audio device back). */
const val HDMI_SETTLE_MS = 2_500L

/**
 * Selects the audio again against the sink's current capabilities: the audio renderer is turned off and on, which
 * makes the track selector look at every audio track afresh. Used once after a display mode switch (1.19.1).
 */
fun reselectAudio(player: androidx.media3.common.Player) {
    val p = player.trackSelectionParameters
    player.trackSelectionParameters = p.buildUpon().setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true).build()
    player.trackSelectionParameters = p.buildUpon().setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, false).build()
}

/** Picture (fit, zoom, stretch) per channel or title, and audio delay; remembered on this device. */
object PictureSound {
    val MODES = listOf("Fit", "Zoom", "Stretch")
    fun mode(ctx: Context, id: String) = ctx.getSharedPreferences("picture", Context.MODE_PRIVATE).getInt("m_$id", 0)
    fun setMode(ctx: Context, id: String, m: Int) = ctx.getSharedPreferences("picture", Context.MODE_PRIVATE).edit().putInt("m_$id", m).apply()
    fun resize(m: Int) = when (m) { 1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM; 2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL; else -> AspectRatioFrameLayout.RESIZE_MODE_FIT }
    fun delay(ctx: Context) = ctx.getSharedPreferences("picture", Context.MODE_PRIVATE).getInt("audio_delay", 0)
    fun setDelay(ctx: Context, ms: Int) = ctx.getSharedPreferences("picture", Context.MODE_PRIVATE).edit().putInt("audio_delay", ms.coerceIn(0, 500)).apply()
}

/** "Report a problem": a redacted report sent to the hub, or offered as a one-time local download. */
object ProblemReport {
    fun build(ctx: Context, state: AppState, where: String): String {
        val dm = ctx.resources.displayMetrics
        return ErrorLog.report(mapOf(
            "app" to "Cats Eye", "version" to BuildConfig.VERSION_NAME, "build" to BuildConfig.VERSION_CODE,
            "device" to "${Build.MANUFACTURER} ${Build.MODEL}", "android" to Build.VERSION.RELEASE, "sdk" to Build.VERSION.SDK_INT,
            "screen" to "${dm.widthPixels}x${dm.heightPixels} @${dm.densityDpi}dpi", "where" to where,
            "performance" to me.proctor.shieldplayer.sync.Perf.label(ctx), "startup" to state.startupInfo,
            "sync" to state.sync.status.value.text, "titles" to state.library.titleCount(),
            "summary" to (ErrorLog.all().lastOrNull()?.let { "${it.where}: ${it.what}" } ?: "No errors recorded"),
        ))
    }

    /** True when the hub took it. */
    fun sendToHub(state: AppState, report: String): Boolean = state.sync.sendReport(report)

    /** No hub: serve the report once on the LAN; returns the URL for the QR, or null. */
    fun serveLocally(report: String, onUrl: (MiniHttp, String) -> Unit) {
        val addr = PhoneSignInServer.lanAddress() ?: return
        val token = java.util.UUID.randomUUID().toString().replace("-", "").take(12)
        val http = MiniHttp(1024) { r ->
            if (!me.proctor.shieldplayer.sync.HubNet.allowed(r.source) || r.path != "/report/$token") MiniHttp.Resp.json(404, "{}")
            else MiniHttp.Resp(200, "application/json", report.toByteArray(), listOf("Content-Disposition" to "attachment; filename=\"cats-eye-report.json\""))
        }
        if (http.start(addr, listOf(8780, 8781, 0))) onUrl(http, "http://${addr.hostAddress}:${http.port}/report/$token")
    }
}

/** In-app updates from GitHub releases, installed only if signed by the same certificate as this app. */
class Updater(private val ctx: Context) {
    private val sp = ctx.getSharedPreferences("updates", Context.MODE_PRIVATE)
    var autoCheck: Boolean
        get() = sp.getBoolean("auto", true)
        set(v) = sp.edit().putBoolean("auto", v).apply()

    /** Debug builds can point at a local test server (a file "update_url" in app storage). */
    private fun testEndpoint(): String? = if (BuildConfig.DEBUG) File(ctx.filesDir, "update_url").takeIf { it.isFile }?.readText()?.trim() else null
    private fun endpoint(): String = testEndpoint() ?: "https://api.github.com/repos/anthonyproctor/cats-eye/releases/latest"

    fun dueForCheck(now: Long = System.currentTimeMillis()) = autoCheck && !me.proctor.shieldplayer.cloud.CloudBuild.on && now - sp.getLong("checked", 0) > 24 * 3_600_000L

    /** 1.48: "nothing newer" and "couldn't ask" are different answers. */
    sealed interface Answer { data class Newer(val release: Updates.Release) : Answer; data object Current : Answer; data object Failed : Answer
        /** 1.50: this build carries the house's Google app ID. The public release doesn't, so installing it would quietly end Google sync. */
        data object OwnBuild : Answer }

    fun check(): Answer {
        if (!me.proctor.shieldplayer.preview.NetGate.allowed("updates")) return Answer.Failed
        if (me.proctor.shieldplayer.cloud.CloudBuild.on) return Answer.OwnBuild
        val c = URL(endpoint()).openConnection() as HttpURLConnection
        return try {
            c.connectTimeout = 8_000; c.readTimeout = 15_000
            c.setRequestProperty("Accept", "application/vnd.github+json"); c.setRequestProperty("User-Agent", "CatsEye")
            if (c.responseCode != 200) { c.discardBody(); return Answer.Failed }
            sp.edit().putLong("checked", System.currentTimeMillis()).apply()
            Updates.parseLatest(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }, allowHttp = testEndpoint() != null).let { r ->
                if (r == null) Answer.Failed else if (Updates.newer(r.version, BuildConfig.VERSION_NAME)) Answer.Newer(r) else Answer.Current }
        } catch (e: Exception) { ErrorLog.add("update", e.javaClass.simpleName); Answer.Failed } finally { c.disconnect() }
    }

    private fun digests(certs: Array<android.content.pm.Signature>?) = certs.orEmpty().map { s ->
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString(":") { "%02x".format(it) }
    }.toSet()

    /**
     * The installed app's current signing certificate(s). With key rotation (APK Signature Scheme v3) a newer
     * release carries a signing history; it's accepted when that history includes this app's current key.
     */
    @SuppressLint("PackageManagerGetSignatures")
    @Suppress("DEPRECATION")
    fun installedSigners(): Set<String> {
        val pm = ctx.packageManager
        return if (Build.VERSION.SDK_INT >= 28) pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo.let { si ->
            digests(if (si?.hasMultipleSigners() == true) si.apkContentsSigners else si?.signingCertificateHistory?.lastOrNull()?.let { arrayOf(it) })
        } else digests(pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES).signatures)
    }

    /** Every certificate the download vouches for: its signers, plus its rotation history. */
    @Suppress("DEPRECATION")
    fun apkSigners(apk: File): Set<String> {
        val pm = ctx.packageManager
        return if (Build.VERSION.SDK_INT >= 28) pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)?.signingInfo.let { si ->
            digests(if (si?.hasMultipleSigners() == true) si.apkContentsSigners else si?.signingCertificateHistory)
        } else digests(pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNATURES)?.signatures)
    }

    @Suppress("DEPRECATION")
    private fun installedVersionCode(): Long = ctx.packageManager.getPackageInfo(ctx.packageName, 0).let { if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else it.versionCode.toLong() }

    private fun updateDir() = File(ctx.cacheDir, "update").apply { mkdirs() }
    private fun apkFile(r: Updates.Release) = File(updateDir(), "cats-eye-${r.version.filter { it.isLetterOrDigit() || it == '.' }.take(20)}.apk")

    /** Null when [f] is this app, newer than what's installed and signed with the same key; otherwise why not. */
    private fun problemWith(f: File): String? {
        @Suppress("DEPRECATION")
        val info = ctx.packageManager.getPackageArchiveInfo(f.path, 0)
        if (info?.packageName != ctx.packageName) return "That file isn't Cats Eye. Not installed."
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        if (!Updates.newerCode(code, installedVersionCode())) return "That file isn't newer than this app. Not installed."
        if (!Updates.sameSigner(installedSigners(), apkSigners(f))) return "That update isn't signed with the same key as this app. Not installed."
        return null
    }

    /** 1.25: the checked download for [r] if one is already waiting in the cache, else null. */
    fun ready(r: Updates.Release): File? = apkFile(r).takeIf { it.isFile && it.length() > 0 && problemWith(it) == null }

    /**
     * 1.25: downloads [r] (at most [Updates.MAX_APK] bytes) and checks the package, version and certificate, keeping the
     * file for [install]. Returns the file, or a message saying why not (the file is then gone). Older downloads are removed.
     */
    fun prepare(r: Updates.Release): Pair<File?, String?> {
        if (!me.proctor.shieldplayer.preview.NetGate.allowed("update-download")) return null to "Updates are off in the preview."
        if (me.proctor.shieldplayer.cloud.CloudBuild.on) return null to OWN_BUILD
        ready(r)?.let { return it to null }
        val f = apkFile(r)
        updateDir().listFiles()?.forEach { it.delete() } // leftovers from an earlier try or an older version
        val tmp = File(f.parentFile, f.name + ".part")
        runCatching {
            (URL(r.apkUrl).openConnection() as HttpURLConnection).run {
                connectTimeout = 10_000; readTimeout = 60_000; instanceFollowRedirects = true
                me.proctor.shieldplayer.AppAgent.on(this) // N6: the app's name and version, never the device model
                try {
                    if (contentLengthLong > Updates.MAX_APK) { discardBody(); throw java.io.IOException("too large") }
                    inputStream.use { i -> tmp.outputStream().use { o ->
                        val buf = ByteArray(64 * 1024); var total = 0L
                        while (true) { val n = i.read(buf); if (n < 0) break; total += n; if (total > Updates.MAX_APK) throw java.io.IOException("too large"); o.write(buf, 0, n) }
                    } }
                } finally { disconnect() }
            }
            if (!tmp.renameTo(f)) throw java.io.IOException("rename")
        }.onFailure { tmp.delete(); f.delete(); return null to "The download didn't finish. Try again later." }
        problemWith(f)?.let { f.delete(); return null to it }
        return f to null
    }

    /** Hands a file from [prepare] to the installer (checked again first). The system shows its own confirm screen. */
    fun install(f: File, version: String): String {
        if (!f.isFile) return "The download is gone. Choose Update again."
        problemWith(f)?.let { f.delete(); return it }
        if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            ctx.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return "Allow Cats Eye to install updates (once), then choose Update again."
        }
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(ctx.packageName) }
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite("base.apk", 0, f.length()).use { o -> f.inputStream().use { it.copyTo(o) }; s.fsync(o) }
            val intent = Intent(ctx, UpdateReceiver::class.java)
            s.commit(PendingIntent.getBroadcast(ctx, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE).intentSender)
        }
        f.delete() // the installer has its own copy now
        return "Installing $version…"
    }

    companion object { const val OWN_BUILD = "This is your own test version. It isn't updated from the public release." }

    /** Downloads (or uses the waiting download), checks it, then hands it to the installer. */
    fun downloadAndInstall(r: Updates.Release): String {
        val (f, why) = prepare(r)
        return if (f == null) why ?: "The download didn't finish. Try again later." else install(f, r.version)
    }
}

/** The installer reports back here; the confirm screen is shown when the system asks for it. */
class UpdateReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -99) == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            (intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        } else if (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -99) != PackageInstaller.STATUS_SUCCESS) {
            ErrorLog.add("update", "install status ${intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -99)}")
        }
    }
}
