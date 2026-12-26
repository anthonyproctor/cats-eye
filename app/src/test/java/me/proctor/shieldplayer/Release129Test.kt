package me.proctor.shieldplayer

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.DecoderAudioRenderer
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.TrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.video.VideoRendererEventListener

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 1.29: software DTS (and AC3, EAC3, TrueHD) through Media3's FFmpeg renderer, with passthrough still first; every
 * audio track in the picker; and "Open in another player" when nothing can play the sound.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Release129Test {
    private val ctx: Context get() = org.robolectric.RuntimeEnvironment.getApplication()

    private fun renderers(): Array<Renderer> = renderersWithDelay(ctx, DelayAudioProcessor()).createRenderers(
        Handler(Looper.getMainLooper()), object : VideoRendererEventListener {}, object : AudioRendererEventListener {}, { }, { })

    // ---------------------------------------------------------------- renderer order (passthrough first)

    @Test fun mediaCodecAudioComesBeforeFfmpeg() {
        val audio = renderers().filter { it.trackType == C.TRACK_TYPE_AUDIO }
        val mc = audio.indexOfFirst { it is MediaCodecAudioRenderer }
        val ff = audio.indexOfFirst { it is FfmpegAudioRenderer }
        assertEquals("the MediaCodec (passthrough) renderer is the first audio renderer", 0, mc)
        assertTrue("the FFmpeg renderer is in the list", ff >= 0)
        assertTrue("FFmpeg comes after MediaCodec (EXTENSION_RENDERER_MODE_ON, never PREFER)", ff > mc)
        assertEquals("one FFmpeg renderer", 1, audio.count { it is FfmpegAudioRenderer })
    }

    @Test fun bothAudioRenderersShareTheDelaySink() {
        val audio = renderers().filter { it.trackType == C.TRACK_TYPE_AUDIO }
        fun sinkOf(r: Renderer, owner: Class<*>) = owner.getDeclaredField("audioSink").apply { isAccessible = true }.get(r)
        val mcSink = sinkOf(audio.first { it is MediaCodecAudioRenderer }, MediaCodecAudioRenderer::class.java)
        val ffSink = sinkOf(audio.first { it is FfmpegAudioRenderer }, DecoderAudioRenderer::class.java)
        assertNotNull(mcSink)
        assertSame("FFmpeg's PCM goes through the same sink, so through the DelayAudioProcessor", mcSink, ffSink)
    }

    @Test fun noVideoExtensionIsAdded() {
        // Only the audio half of the module ships: the video renderers are the stock MediaCodec ones.
        val video = renderers().filter { it.trackType == C.TRACK_TYPE_VIDEO }
        assertTrue(video.isNotEmpty())
        assertTrue(video.all { it.javaClass.name.startsWith("androidx.media3.exoplayer.video.") })
    }

    // ---------------------------------------------------------------- the track selector picks the first that handles it

    /** Stands in for a renderer: handles the MIME types in [handles], nothing else. */
    private class Caps(private val label: String, private val handles: Set<String>) : RendererCapabilities {
        override fun getName() = label
        override fun getTrackType() = C.TRACK_TYPE_AUDIO
        override fun supportsFormat(format: Format): Int = RendererCapabilities.create(
            if (format.sampleMimeType in handles) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_SUBTYPE)
        override fun supportsMixedMimeTypeAdaptation(): Int = RendererCapabilities.ADAPTIVE_NOT_SUPPORTED
    }

    /** Which renderer (index) the selector gives [mime], or -1 for none. Renderer 0 is MediaCodec, 1 is FFmpeg. */
    private fun chosen(mime: String, passthrough: Set<String>, software: Set<String>): Int {
        val sel = DefaultTrackSelector(ctx)
        sel.init(object : TrackSelector.InvalidationListener { override fun onTrackSelectionsInvalidated(p: androidx.media3.common.TrackSelectionParameters?) {} }, DefaultBandwidthMeter.Builder(ctx).build())
        val fmt = Format.Builder().setSampleMimeType(mime).setChannelCount(6).setSampleRate(48_000).setLanguage("en").build()
        val result = sel.selectTracks(arrayOf(Caps("MediaCodecAudioRenderer", passthrough), Caps("FfmpegAudioRenderer", software)),
            TrackGroupArray(TrackGroup(fmt)), MediaSource.MediaPeriodId(Any()), androidx.media3.common.Timeline.EMPTY)
        return (0 until result.length).firstOrNull { result.selections[it] != null } ?: -1
    }

    private val ffmpeg = setOf(MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_TRUEHD)

    @Test fun livingRoomAc3AndEac3StayOnPassthrough() {
        val sink = setOf(MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3) // the sound system takes these
        assertEquals(0, chosen(MimeTypes.AUDIO_AC3, sink, ffmpeg))
        assertEquals(0, chosen(MimeTypes.AUDIO_E_AC3, sink, ffmpeg))
    }

    @Test fun dtsTheSinkCantTakeGoesToFfmpeg() {
        assertEquals(1, chosen(MimeTypes.AUDIO_DTS, setOf(MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3), ffmpeg)) // living room, DTS
        assertEquals(1, chosen(MimeTypes.AUDIO_DTS, emptySet(), ffmpeg)) // garage TV: no passthrough at all
        assertEquals(1, chosen(MimeTypes.AUDIO_E_AC3, emptySet(), ffmpeg)) // garage TV and EAC3, silent before 1.29
    }

    @Test fun dtsTheSinkTakesStaysOnPassthrough() {
        assertEquals(0, chosen(MimeTypes.AUDIO_DTS, setOf(MimeTypes.AUDIO_DTS), ffmpeg))
    }

    @Test fun nothingHandlesItNothingIsSelected() {
        assertEquals("AC4: no passthrough and no decoder, still 'not supported'", -1, chosen(MimeTypes.AUDIO_AC4, emptySet(), ffmpeg))
        assertEquals("Audio format not supported (AC4)", AudioFormats.unsupported(listOf(MimeTypes.AUDIO_AC4 to false)))
        assertNull("the decoder made DTS playable: no message", AudioFormats.unsupported(listOf(MimeTypes.AUDIO_DTS to true)))
    }

    // ---------------------------------------------------------------- the delay still applies to decoded 5.1

    @Test fun delayProcessorTakesSixChannelPcm() {
        val p = DelayAudioProcessor().apply { delayMs = 100 }
        val out = p.configure(AudioProcessor.AudioFormat(48_000, 6, C.ENCODING_PCM_16BIT))
        assertEquals(6, out.channelCount)
        p.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertTrue(p.isActive)
        val frames = 4_800 * 2 // 200 ms of 5.1
        val input = ByteBuffer.allocateDirect(frames * 6 * 2).order(ByteOrder.nativeOrder())
        while (input.hasRemaining()) input.put(1)
        input.flip()
        p.queueInput(input)
        val o = p.output
        val bytes = ByteArray(o.remaining()).also { o.get(it) }
        val silent = 4_800 * 6 * 2 // the first 100 ms are the inserted delay
        assertTrue(bytes.take(silent).all { it == 0.toByte() })
        assertTrue(bytes.drop(silent).all { it == 1.toByte() })
    }

    // ---------------------------------------------------------------- the audio picker lists every track

    @Test fun everyAudioTrackIsListedWithFormatAndChannels() {
        val rows = AudioRows.rows(listOf(
            AudioRows.In("en", null, MimeTypes.AUDIO_DTS, 6, playable = true, selected = true),
            AudioRows.In("en", "Commentary", MimeTypes.AUDIO_AAC, 2, playable = true, selected = false),
            AudioRows.In("de", null, MimeTypes.AUDIO_AC4, 8, playable = false, selected = false),
            AudioRows.In(null, null, null, -1, playable = true, selected = false),
        ))
        assertEquals(listOf("English, DTS 5.1", "Commentary, AAC stereo", "Deutsch, AC4 7.1", "Track 4"), rows.map { it.text })
        assertEquals(listOf(true, true, false, true), rows.map { it.playable })
        assertEquals(listOf(null, null, AudioRows.CANT_PLAY, null), rows.map { it.reason })
        assertEquals(listOf(true, false, false, false), rows.map { it.selected })
    }

    @Test fun anUnplayableTrackIsNeverShownSelected() {
        val r = AudioRows.rows(listOf(AudioRows.In("en", null, MimeTypes.AUDIO_AC4, 6, playable = false, selected = true))).single()
        assertFalse(r.selected); assertFalse(r.playable); assertEquals("can't play here", r.reason)
    }

    @Test fun channelWords() {
        assertEquals("mono", AudioRows.channels(1)); assertEquals("stereo", AudioRows.channels(2))
        assertEquals("5.1", AudioRows.channels(6)); assertEquals("7.1", AudioRows.channels(8))
        assertEquals("3 ch", AudioRows.channels(3)); assertNull(AudioRows.channels(-1))
    }

    @Test fun pickerSourceNoLongerHidesTracksOrSaysOnlyOne() {
        val src = listOf(java.io.File("src/main/java/me/proctor/shieldplayer/ui/PlayerParts.kt"), java.io.File("app/src/main/java/me/proctor/shieldplayer/ui/PlayerParts.kt")).first { it.isFile }.readText()
        assertFalse(src.contains("Only one audio track"))
        assertFalse(src.contains("if (!g.isTrackSupported(i)) continue"))
        // The remembered language is still written on a pick.
        assertTrue(src.substringAfter("private fun audioChoices").substringBefore("fun audioProblem").contains("Prefs.setTrackPrefs(ctx, TrackPrefs.normalize(f.language), null)"))
    }

    // ---------------------------------------------------------------- Open in another player

    private val url = "http://example.test:8080/movie/user/pass/123.mkv"

    @Test fun viewIntentCarriesTheUrlUnchangedAsVideoWithTheTitle() {
        val i = ExternalPlayer.viewIntent(url, "The Wolf of Wall Street")
        assertEquals(Intent.ACTION_VIEW, i.action)
        assertEquals(url, i.dataString)
        assertEquals("video/*", i.type)
        assertEquals("The Wolf of Wall Street", i.getStringExtra(Intent.EXTRA_TITLE))
        assertEquals("The Wolf of Wall Street", i.getStringExtra("title"))
        assertFalse(ExternalPlayer.viewIntent(url, " ").hasExtra("title"))
    }

    @Test fun onlyNetworkStreamsGoOut() {
        assertTrue(ExternalPlayer.usable(url)); assertTrue(ExternalPlayer.usable("HTTPS://x.test/a.m3u8"))
        assertFalse(ExternalPlayer.usable(null)); assertFalse(ExternalPlayer.usable("file:///data/demo.ts"))
        assertFalse(ExternalPlayer.usable("android.resource://me.proctor.shieldplayer/raw/demo_ts"))
        assertEquals(ExternalPlayer.NO_STREAM, ExternalPlayer.open(ctx, "file:///x.ts", "x"))
    }

    @Test fun noOtherPlayerSaysSoPlainlyAndLeavesThePlayerAlone() {
        var before = false
        assertEquals("No other player on this TV can open this stream.", ExternalPlayer.open(ctx, url, "Title") { before = true })
        assertFalse("the player isn't closed when nothing can take the stream", before)
        assertNull(shadowOf(ctx as android.app.Application).nextStartedActivity)
    }

    @Test fun anotherPlayerGetsTheChooserAfterThePlayerLetsGo() {
        val view = ExternalPlayer.viewIntent(url, "Title")
        shadowOf(ctx.packageManager).addResolveInfoForIntent(view, ResolveInfo().apply {
            activityInfo = ActivityInfo().apply { packageName = "org.videolan.vlc"; name = "org.videolan.vlc.Player" }
        })
        val order = ArrayList<String>()
        assertNull(ExternalPlayer.open(ctx, url, "Title") { order += "before" })
        assertEquals(listOf("before"), order)
        val started = shadowOf(ctx as android.app.Application).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, started.action)
        @Suppress("DEPRECATION") val inner = started.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(url, inner.dataString)
        assertEquals("video/*", inner.type)
        assertEquals("Title", inner.getStringExtra("title"))
    }

    @Test fun theTvsMediaStubIsNotAPlayer() {
        // Garage Shield, 2026-12-11: VIEW video/* resolves to the gallery's MovieActivity and the TV's framework stub.
        assertEquals(listOf("com.android.gallery3d"), ExternalPlayer.players(listOf("com.android.gallery3d", ExternalPlayer.TV_STUBS, "me.proctor.shieldplayer"), "me.proctor.shieldplayer"))
        assertTrue(ExternalPlayer.players(listOf(ExternalPlayer.TV_STUBS), "me.proctor.shieldplayer").isEmpty())
    }

    @Test fun audioCardNeverTakesFocusFromSomethingElse() {
        assertFalse("nothing else up: the card shows", AudioCardRule.busy(false, false, false))
        assertTrue("an error card, the Options panel or the Game Companion is up: a toast instead", AudioCardRule.busy(false, true, false))
        assertTrue(AudioCardRule.busy(true))
    }

    @Test fun bothPlayersGateTheCardAndFallBackToTheToast() {
        for (name in listOf("PlayerScreen.kt", "VodPlayerScreen.kt")) {
            val src = listOf(java.io.File("src/main/java/me/proctor/shieldplayer/ui/$name"), java.io.File("app/src/main/java/me/proctor/shieldplayer/ui/$name")).first { it.isFile }.readText()
            assertTrue(name, src.contains("AudioCardRule.busy(error != null, picker"))
            assertTrue(name, src.contains("if (!audioCardBusy) audioCard?.let"))
            assertTrue(name, src.contains("if (m != null && audioCardBusy) { audioCard = null; state.showToast(m) }"))
            assertTrue(name + " offers it in Options", src.contains("onOpenElsewhere = if ("))
        }
        val live = listOf(java.io.File("src/main/java/me/proctor/shieldplayer/ui/PlayerScreen.kt"), java.io.File("app/src/main/java/me/proctor/shieldplayer/ui/PlayerScreen.kt")).first { it.isFile }.readText()
        // 1.48: and so do two games side by side, their menu and the picker.
        assertTrue("the Game Companion and side by side keep their focus", live.contains("Pip.inPip, companion.open, mv != null, mvMenu, mvPicker != null)"))
    }

    @Test fun manifestCanSeeVideoPlayers() {
        val m = listOf(java.io.File("src/main/AndroidManifest.xml"), java.io.File("app/src/main/AndroidManifest.xml")).first { it.isFile }.readText()
        val q = m.substringAfter("<queries>").substringBefore("</queries>")
        assertTrue(q.contains("<data android:mimeType=\"video/*\" />"))
        assertTrue(q.contains("<data android:scheme=\"http\" />"))
        // Android 11 refuses to install an APK whose query intent has more than one scheme (found on the garage Shield).
        for (intent in Regex("<intent>(.*?)</intent>", RegexOption.DOT_MATCHES_ALL).findAll(q)) {
            assertTrue(intent.value, Regex("android:scheme=").findAll(intent.value).count() <= 1)
            assertTrue(intent.value, Regex("android:mimeType=").findAll(intent.value).count() <= 1)
        }
    }
}
