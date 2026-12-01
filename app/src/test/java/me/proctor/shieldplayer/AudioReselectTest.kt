package me.proctor.shieldplayer

import androidx.media3.common.TrackSelectionParameters
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.TrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * 1.19.1 (living room, no sound on an EAC3 channel after the TV's refresh rate switched): when the audio sink reports
 * new capabilities (the HDMI passthrough list coming back after a re-sync), the players' track selector re-selects,
 * so the EAC3 track it skipped during the re-sync plays without the viewer doing anything.
 */
@RunWith(RobolectricTestRunner::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AudioReselectTest {
    private val ctx = RuntimeEnvironment.getApplication()

    private fun renderer(): Renderer = java.lang.reflect.Proxy.newProxyInstance(Renderer::class.java.classLoader, arrayOf(Renderer::class.java)) { _, m, _ ->
        when (m.returnType) { Int::class.javaPrimitiveType -> 1; Boolean::class.javaPrimitiveType -> false; Long::class.javaPrimitiveType -> 0L; else -> null }
    } as Renderer

    private fun invalidations(sel: TrackSelector): MutableList<String> {
        val seen = mutableListOf<String>()
        sel.init(object : TrackSelector.InvalidationListener {
            override fun onTrackSelectionsInvalidated(p: TrackSelectionParameters?) { seen += "all" }
            override fun onRendererCapabilitiesChanged(renderer: Renderer) { seen += "caps" }
        }, DefaultBandwidthMeter.Builder(ctx).build())
        return seen
    }

    @Test fun audioCapabilitiesChangeReselectsTracks() {
        val sel = catsEyeTrackSelector(ctx)
        assertTrue(sel.parameters.allowInvalidateSelectionsOnRendererCapabilitiesChange)
        val seen = invalidations(sel)
        sel.onRendererCapabilitiesChanged(renderer())
        assertEquals(listOf("caps"), seen)
    }

    /** The bug: Media3's default selector ignores the change, so the track stays unselected (silent). */
    @Test fun theDefaultSelectorIgnoresIt() {
        val sel = DefaultTrackSelector(ctx)
        val seen = invalidations(sel)
        sel.onRendererCapabilitiesChanged(renderer())
        assertEquals(emptyList<String>(), seen)
    }

    /** The players later set plain TrackSelectionParameters (language, subtitles): the setting survives that. */
    @Test fun survivesLaterTrackParameterChanges() {
        val sel = catsEyeTrackSelector(ctx)
        sel.setParameters(TrackSelectionParameters.Builder().setPreferredAudioLanguage("en").build())
        assertTrue(sel.parameters.allowInvalidateSelectionsOnRendererCapabilitiesChange)
        sel.setParameters(sel.parameters.buildUpon().setPreferredTextLanguage("fr").build())
        assertTrue(sel.parameters.allowInvalidateSelectionsOnRendererCapabilitiesChange)
    }

    @Test fun theWarningWaitsForCapabilitiesToSettle() {
        assertTrue(AUDIO_SETTLE_MS >= 2_000L) // an HDMI re-sync reports no passthrough for about a second
        // and it waits past the re-selection made once the re-sync has settled, so a re-selection that plays cancels it
        assertTrue(AUDIO_SETTLE_MS > HDMI_SETTLE_MS)
    }

    /** After a display mode switch: audio is selected again, and the player's track settings end as they were. */
    @Test fun reselectAudioLeavesSettingsAsTheyWere() {
        val player = androidx.media3.exoplayer.ExoPlayer.Builder(ctx).setTrackSelector(catsEyeTrackSelector(ctx)).build()
        try {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setPreferredAudioLanguage("en").build()
            val before = player.trackSelectionParameters
            val seen = mutableListOf<Boolean>()
            player.addListener(object : androidx.media3.common.Player.Listener {
                override fun onTrackSelectionParametersChanged(p: TrackSelectionParameters) { seen += androidx.media3.common.C.TRACK_TYPE_AUDIO in p.disabledTrackTypes }
            })
            reselectAudio(player)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            assertEquals(listOf(true, false), seen) // off, then on again: a fresh selection
            assertEquals(before, player.trackSelectionParameters)
            assertTrue((player.trackSelector as DefaultTrackSelector).parameters.allowInvalidateSelectionsOnRendererCapabilitiesChange)
        } finally { player.release() }
    }
}
