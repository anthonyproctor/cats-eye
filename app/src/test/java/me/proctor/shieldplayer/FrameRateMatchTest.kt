package me.proctor.shieldplayer

import me.proctor.shieldplayer.FrameRates.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.15 frame rate matching: rate-to-mode choice, tolerances, interlace, and measuring a rate from frame times. */
class FrameRateMatchTest {

    // The 2017 Shield at 4K (and the same set at 1080p), as Display.getSupportedModes() reports them.
    private val rates = listOf(23.976f, 24f, 25f, 29.97f, 30f, 50f, 59.94f, 60f)
    private val shield = rates.mapIndexed { i, r -> Mode(i + 1, 3840, 2160, r) } + rates.mapIndexed { i, r -> Mode(i + 101, 1920, 1080, r) }
    private val uhd60 = shield.first { it.width == 3840 && it.refresh == 60f }
    private val fhd60 = shield.first { it.width == 1920 && it.refresh == 60f }

    private fun pick(fps: Float, interlaced: Boolean = false, cur: Mode = uhd60) = FrameRates.choose(shield, cur, fps, interlaced)

    @Test fun filmsGetTheirExactRateAtTheSameResolution() {
        assertEquals(23.976f, pick(23.976f)!!.refresh)
        assertEquals(24f, pick(24f)!!.refresh)
        assertEquals(3840, pick(23.976f)!!.width)
        assertEquals(1920, pick(23.976f, cur = fhd60)!!.width)
    }

    @Test fun nearRatesSnapToTheRightStandardAndNeverCross() {
        // Declared rates come in slightly off (23.98, 23.976025); 24.0 must not land on 23.976 or the other way round.
        assertEquals(23.976f, pick(23.98f)!!.refresh)
        assertEquals(23.976f, pick(23.976025f)!!.refresh)
        assertEquals(24f, pick(24.0f)!!.refresh)
        assertEquals(24f, pick(23.999f)!!.refresh)
        assertEquals(29.97f, pick(29.97003f)!!.refresh)
        assertEquals(30f, pick(30.0f)!!.refresh)
        assertEquals(59.94f, pick(59.94006f)!!.refresh)
        assertEquals(60f, pick(60f, cur = shield.first { it.refresh == 50f })!!.refresh)
    }

    @Test fun europeanAndUsTvRates() {
        assertEquals(25f, pick(25f)!!.refresh)
        assertEquals(50f, pick(50f)!!.refresh)
        assertEquals(59.94f, pick(59.94f)!!.refresh)
    }

    @Test fun alreadyMatchingMeansNoSwitch() {
        assertNull(pick(60f))
        assertNull(pick(59.94f, cur = shield.first { it.width == 3840 && it.refresh == 59.94f }))
        // 30 fps on a 60 Hz display (an even multiple) when no 30 Hz mode exists: leave it.
        val no30 = shield.filter { it.refresh != 30f }
        assertNull(FrameRates.choose(no30, uhd60, 30f, false))
    }

    @Test fun interlacedDoublesToTheFieldRate() {
        assertEquals(59.94f, pick(29.97f, interlaced = true)!!.refresh) // 1080i at 29.97
        assertEquals(50f, pick(25f, interlaced = true)!!.refresh)       // 1080i50
        assertEquals(60f, pick(30f, interlaced = true, cur = shield.first { it.refresh == 50f })!!.refresh)
        // Already at the field rate: nothing to do. Films never double.
        assertNull(pick(29.97f, interlaced = true, cur = shield.first { it.width == 3840 && it.refresh == 59.94f }))
        assertEquals(23.976f, pick(23.976f, interlaced = true)!!.refresh)
    }

    @Test fun presumedInterlacedOnlyForLiveBroadcastShapes() {
        assertTrue(FrameRates.presumedInterlaced(live = true, height = 1080, fps = 29.97f))
        assertTrue(FrameRates.presumedInterlaced(live = true, height = 1088, fps = 25f))
        assertTrue(FrameRates.presumedInterlaced(live = true, height = 576, fps = 25f))
        assertFalse(FrameRates.presumedInterlaced(live = false, height = 1080, fps = 29.97f))
        assertFalse(FrameRates.presumedInterlaced(live = true, height = 720, fps = 29.97f))
        assertFalse(FrameRates.presumedInterlaced(live = true, height = 1080, fps = 59.94f))
        assertFalse(FrameRates.presumedInterlaced(live = true, height = 1080, fps = 23.976f))
    }

    @Test fun fallsBackToAnExactMultipleNeverANearMiss() {
        val only50and60 = shield.filter { it.refresh == 50f || it.refresh == 60f || it.refresh == 59.94f }
        assertEquals(50f, FrameRates.choose(only50and60, uhd60, 25f, false)!!.refresh)
        assertEquals(59.94f, FrameRates.choose(only50and60, uhd60, 29.97f, false)!!.refresh)
        // 23.976 has no multiple in 50/59.94/60, and 24 is no match for 23.976: stay put.
        assertNull(FrameRates.choose(only50and60, uhd60, 23.976f, false))
        assertNull(FrameRates.choose(shield.filter { it.refresh != 23.976f }, uhd60, 23.976f, false))
    }

    @Test fun neverChangesResolutionAndIgnoresJunkRates() {
        val fhdOnly24 = listOf(Mode(1, 1920, 1080, 24f), Mode(2, 3840, 2160, 60f))
        assertNull(FrameRates.choose(fhdOnly24, Mode(2, 3840, 2160, 60f), 24f, false))
        assertNull(pick(-1f))
        assertNull(pick(Float.NaN))
        assertNull(pick(17.3f))
        assertNull(pick(0f))
    }

    @Test fun labels() {
        assertEquals("23.976 Hz", FrameRates.label(23.976025f))
        assertEquals("50 Hz", FrameRates.label(50f))
        assertEquals("59.94 Hz", FrameRates.label(59.94f))
    }

    // ---------------------------------------------------------------- measuring a live stream

    private fun times(intervalUs: Double, n: Int, start: Long = 1_000_000L) = LongArray(n) { (start + it * intervalUs).toLong() }

    @Test fun measuresCommonRatesFromFrameTimes() {
        assertEquals(29.97f, FpsEstimator.estimate(times(1_001_000.0 / 30, 41)))
        assertEquals(25f, FpsEstimator.estimate(times(40_000.0, 41)))
        assertEquals(59.94f, FpsEstimator.estimate(times(1_001_000.0 / 60, 41)))
        assertEquals(23.976f, FpsEstimator.estimate(times(1_001_000.0 / 24, 41)))
        assertEquals(24f, FpsEstimator.estimate(times(1_000_000.0 / 24, 41)))
    }

    @Test fun droppedFramesDontSkewTheMeasurement() {
        val t = times(40_000.0, 50).toMutableList()
        t.removeAt(10); t.removeAt(20); t.removeAt(30) // three dropped frames
        assertEquals(25f, FpsEstimator.estimate(t.toLongArray()))
    }

    @Test fun estimatorRestartsOnADiscontinuityAndStopsOnceKnown() {
        val e = FpsEstimator(frames = 20)
        times(40_000.0, 10).forEach { e.onFrame(it) }
        assertNull(e.result)
        times(1_001_000.0 / 60, 21, start = 0).forEach { e.onFrame(it) } // went backwards: starts over here
        assertEquals(59.94f, e.result)
        assertEquals(59.94f, e.onFrame(99_000_000))
        e.reset(); assertNull(e.result)
    }

    @Test fun settingParsesAndAppliesPerKind() {
        // 1.22.1 (owner): no switch by default at all (each switch blacks the screen out at the start and the stop);
        // saved choices stay, Movies and shows only included.
        assertEquals(RateMatch.OFF, RateMatch.DEFAULT)
        assertEquals(RateMatch.OFF, RateMatch.parse(null))
        assertEquals(RateMatch.OFF, RateMatch.parse("garbage"))
        assertEquals(RateMatch.ON, RateMatch.parse("ON"))
        assertEquals(RateMatch.OFF, RateMatch.parse("OFF"))
        assertEquals(RateMatch.VOD_ONLY, RateMatch.parse("VOD_ONLY"))
        assertTrue(RateMatch.ON.applies(live = true))
        assertFalse(RateMatch.VOD_ONLY.applies(live = true))
        assertTrue(RateMatch.VOD_ONLY.applies(live = false))
        assertFalse(RateMatch.OFF.applies(live = false))
    }

    /** Review M9: a restore that failed on a finishing activity left the old id, so a reopened app skipped the switch. */
    @Test fun aNewWindowAlwaysGetsItsMode() {
        val m = AppliedMode()
        val first = Any(); val reopened = Any()
        assertTrue(m.needsSwitch(5, first))
        m.set(5, first)
        assertFalse(m.needsSwitch(5, first)) // same window, same rate: no re-switch on a channel change
        assertTrue(m.needsSwitch(5, reopened)) // 1.16.1 compared only the id and returned early here
        m.clear()
        assertEquals(0, m.id)
        assertTrue(m.needsSwitch(5, first))
    }

    @Test fun declaredRateDecidesBeforeTheFirstFrame() {
        // Living room 1.17 #25: a declared rate is used at once; none (Format.NO_VALUE is -1) means measure.
        org.junit.Assert.assertEquals(23.976f, FrameRates.declared(23.976f)!!, 0.01f)
        org.junit.Assert.assertNull(FrameRates.declared(-1f))
        org.junit.Assert.assertNull(FrameRates.declared(Float.NaN))
    }
}
