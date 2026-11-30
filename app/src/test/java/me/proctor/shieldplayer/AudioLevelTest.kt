package me.proctor.shieldplayer

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** 1.17 volume leveling: the gain math, the settings and the passthrough rule. */
@RunWith(RobolectricTestRunner::class)
class AudioLevelTest {
    @Test fun levelingRaisesBehindACompressorAndALimiter() {
        val p = AudioLevel.plan(leveling = true, boost = AudioLevel.Boost.NORMAL, channelDb = 0)
        assertEquals(6f, p.makeupDb); assertEquals(0f, p.inputDb)
        assertTrue(p.compress && p.limit && p.active)
        assertEquals(9f, AudioLevel.plan(true, AudioLevel.Boost.LOUD, 0).makeupDb)
        assertEquals(0f, AudioLevel.plan(true, AudioLevel.Boost.OFF, 0).makeupDb)
        assertEquals(-1f, AudioLevel.LIMIT_DB) // nothing clips
        // The fallback (LoudnessEnhancer) gets the total rise in millibels; a cut goes to the player's volume.
        assertEquals(900, AudioLevel.plan(true, AudioLevel.Boost.NORMAL, 3).enhancerMb)
        assertEquals(0, AudioLevel.plan(false, AudioLevel.Boost.NORMAL, -6).enhancerMb)
        assertEquals(0.501f, AudioLevel.plan(false, AudioLevel.Boost.NORMAL, -6).playerVolume, 0.01f)
    }

    @Test fun channelVolumeStacksAndStaysInRange() {
        assertEquals(3f, AudioLevel.plan(true, AudioLevel.Boost.NORMAL, 3).inputDb)
        assertEquals(6f, AudioLevel.plan(true, AudioLevel.Boost.NORMAL, 12).inputDb)
        // Leveling off: nothing at all at 0 dB; a raised channel keeps the limiter.
        assertFalse(AudioLevel.plan(false, AudioLevel.Boost.LOUD, 0).active)
        assertTrue(AudioLevel.plan(false, AudioLevel.Boost.LOUD, 3).limit)
        assertEquals(listOf(-3, 0, 3, 6, -6), listOf(-6, -3, 0, 3, 6).map { AudioLevel.nextStep(it) })
        assertEquals(3, AudioLevel.nextStep(5)) // an odd stored value restarts from 0
        assertEquals("+3 dB", AudioLevel.label(3)); assertEquals("-6 dB", AudioLevel.label(-6)); assertEquals("0 dB", AudioLevel.label(0))
    }

    @Test fun settingsPersistPerProfileAndChannelGroup() {
        val ctx = RuntimeEnvironment.getApplication()
        assertTrue(AudioLevel.leveling(ctx)) // on by default
        assertEquals(AudioLevel.Boost.NORMAL, AudioLevel.boost(ctx))
        AudioLevel.setLeveling(ctx, false); AudioLevel.setBoost(ctx, AudioLevel.Boost.LOUD)
        assertFalse(AudioLevel.leveling(ctx)); assertEquals(AudioLevel.Boost.LOUD, AudioLevel.boost(ctx))
        AudioLevel.setChannelDb(ctx, "p1", "l:ch-9", 6)
        assertEquals(6, AudioLevel.channelDb(ctx, "p1", "l:ch-9"))
        assertEquals(0, AudioLevel.channelDb(ctx, "p2", "l:ch-9")) // another profile
        assertEquals(0, AudioLevel.channelDb(ctx, "p1", "l:ch-8")) // another channel group
        AudioLevel.setChannelDb(ctx, "p1", "l:ch-9", 0)
        assertEquals(0, AudioLevel.channelDb(ctx, "p1", "l:ch-9"))
    }

    @Test fun bitstreamToAReceiverIsPassthrough() {
        listOf(C.ENCODING_AC3, C.ENCODING_E_AC3, C.ENCODING_DTS, C.ENCODING_DTS_HD, C.ENCODING_DOLBY_TRUEHD, C.ENCODING_E_AC3_JOC).forEach { assertTrue(AudioLevel.isPassthrough(it)) }
        listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_24BIT, C.ENCODING_INVALID).forEach { assertFalse(AudioLevel.isPassthrough(it)) }
    }
}
