package me.proctor.shieldplayer.shots

import me.proctor.shieldplayer.sync.HubCore
import me.proctor.shieldplayer.sync.HubTransport
import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.Profiles
import me.proctor.shieldplayer.sync.RecordStore
import me.proctor.shieldplayer.sync.SyncClient
import me.proctor.shieldplayer.sync.SyncManager
import java.net.InetAddress

/** 1.48 tests: a household hub in memory, with a made-up demo login and the people named (joined from another TV). */
class TestHouse(vararg people: String) {
    val url = "http://192.168.1.80:8765"
    val hub = HubCore("hubH", "Cats Eye hub", ByteArray(32) { 7 }).apply {
        writeSecrets(Json.obj("logins" to listOf(mapOf("id" to "L1", "label" to "Main", "server" to "demo-public", "username" to "demo", "password" to "made-up"))))
    }
    /** The paths this TV called, in order. */
    val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val transport = HubTransport { m, p, b, hd -> asked += p; hub.handle(m, p, hd.mapKeys { it.key.lowercase() }, b, InetAddress.getByName("192.168.1.9")) }
    private val den = RecordStore("tv-den")
    private val other = SyncClient(den, transport, null, System::currentTimeMillis).apply { pair(hub.currentCode(), "Den") }
    val ids: Map<String, String> = people.associateWith { Profiles(den).add(it).id }

    init { other.sync() }

    fun attach(sync: SyncManager) { sync.transportFor = { u -> if (u == url) transport else HubTransport { _, _, _, _ -> throw java.net.ConnectException("no route") } } }
}

// ---- 1.48 tests: a frame is laid out and drawn between steps, as on a TV (positions and focus need it), and popups are windows of their own.

private val canvas by lazy { android.graphics.Canvas(android.graphics.Bitmap.createBitmap(1920, 1080, android.graphics.Bitmap.Config.ARGB_8888)) }

/** Every window on screen, the top one last. */
fun windows(): List<android.view.View> {
    val g = Class.forName("android.view.WindowManagerGlobal"); val wm = g.getMethod("getInstance").invoke(null)
    return (g.getDeclaredField("mViews").apply { isAccessible = true }.get(wm) as List<*>).filterIsInstance<android.view.View>()
}

fun ShotHarness.step(ms: Long = 400, done: () -> Boolean = { false }) {
    val end = System.currentTimeMillis() + ms // by the wall clock: one pass over a busy screen can take seconds here
    do { settle(100); windows().forEach { it.draw(canvas) } } while (!done() && System.currentTimeMillis() < end)
}

/** A pretend decoder for the demo clip, before the harness starts, so live TV plays here instead of "can't play this video". */
fun pretendDecoders() {
    fun add(name: String, f: android.media.MediaFormat, p: android.media.MediaCodecInfo.CodecProfileLevel?) {
        val c = org.robolectric.shadows.MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder().setMediaFormat(f).setIsEncoder(false)
        if (p != null) c.setProfileLevels(arrayOf(p)).setColorFormats(intArrayOf(android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible))
        org.robolectric.shadows.ShadowMediaCodecList.addCodec(org.robolectric.shadows.MediaCodecInfoBuilder.newBuilder().setName(name).setCapabilities(c.build()).build())
    }
    add("test.video.avc", android.media.MediaFormat.createVideoFormat("video/avc", 1920, 1080), android.media.MediaCodecInfo.CodecProfileLevel().apply {
        profile = android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh; level = android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel51 })
    add("test.audio.aac", android.media.MediaFormat.createAudioFormat("audio/mp4a-latm", 48_000, 2), null)
    // Silence, a whole AAC frame of it (1,024 samples, 16-bit stereo) for each one in: the stand-in's copied bytes aren't sound the player can take.
    org.robolectric.shadows.ShadowMediaCodec.addDecoder("test.audio.aac", org.robolectric.shadows.ShadowMediaCodec.CodecConfig(16_384, 16_384) { input, out -> input.position(input.limit()); out.put(ByteArray(4_096)) })
}

fun ShotHarness.key(code: Int) { press(code); step(300) }

/** A press for the window on top: the activity never sees a popup's. */
fun ShotHarness.keyTop(code: Int) {
    for (a in listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP)) windows().last().dispatchKeyEvent(android.view.KeyEvent(a, code))
    step(300)
}

fun ShotHarness.holdOk() {
    leaveTouchMode()
    val t0 = android.os.SystemClock.uptimeMillis(); val code = android.view.KeyEvent.KEYCODE_DPAD_CENTER
    fun send(at: Long, action: Int, repeat: Int, flags: Int = 0) = activity.dispatchKeyEvent(android.view.KeyEvent(t0, t0 + at, action, code, repeat, 0, -1, 0, flags))
    send(0, android.view.KeyEvent.ACTION_DOWN, 0); send(500, android.view.KeyEvent.ACTION_DOWN, 1, android.view.KeyEvent.FLAG_LONG_PRESS)
    send(550, android.view.KeyEvent.ACTION_DOWN, 2); send(650, android.view.KeyEvent.ACTION_UP, 0)
    step(1_600)
}

/** All the windows in one picture, popups included. */
fun ShotHarness.shotAll(name: String) {
    step(500)
    val b = android.graphics.Bitmap.createBitmap(1920, 1080, android.graphics.Bitmap.Config.ARGB_8888); val c = android.graphics.Canvas(b)
    windows().forEach { it.draw(c) }
    val dir = java.io.File(java.io.File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile, "1.48").apply { mkdirs() }
    java.io.File(dir, "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
}
