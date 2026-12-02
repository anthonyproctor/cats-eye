package me.proctor.shieldplayer

import me.proctor.shieldplayer.AudioWatchdog.Action
import me.proctor.shieldplayer.ui.HdmiSettle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * 1.22.1 hotfix: the living room's silent Blade Runner 2099 S1:E1 on 1.22.0 (HEVC, EAC3 over HDMI to a sound system).
 * Times below are the log's, relative to the switch request at 20:50:11.594.
 */
@RunWith(RobolectricTestRunner::class)
class Release1221Test {
    private val sw = 100_000L

    // ------------------------------------------------------------ settling

    /** The gate gave up at 1.584 s ("no HDMI audio drop seen"); the drop came at 1.66 s. It waits for it now. */
    @Test fun aDropAt1660msAfterTheOldWindowIsWaitedFor() {
        assertFalse(HdmiSettle.settled(sw + 1_584, sw, 0, 0))                      // 1.22.0 carried on here
        // AudioPolicy's device disconnect at 1.623 s (device callback), the caps broadcast's drop after it
        assertFalse(HdmiSettle.settled(sw + 1_700, sw, 0, 0, goneAt = sw + 1_623))
        assertFalse(HdmiSettle.settled(sw + 1_800, sw, sw + 1_660, 0, goneAt = sw + 1_623))
        // device back at 1.74 s, codecs back and the caps broadcast at 1.892 s
        assertFalse(HdmiSettle.settled(sw + 1_850, sw, sw + 1_660, 0, sw + 1_623, sw + 1_740))
        assertFalse(HdmiSettle.settled(sw + 2_100, sw, sw + 1_660, sw + 1_892, sw + 1_623, sw + 1_740))
        assertTrue(HdmiSettle.settled(sw + 2_192, sw, sw + 1_660, sw + 1_892, sw + 1_623, sw + 1_740))   // back + 300 ms quiet
        assertTrue(HdmiSettle.dropped(sw, sw + 1_660, 0))
        assertTrue(HdmiSettle.dropped(sw, 0, sw + 1_623))
    }

    @Test fun noDropMeansAtLeast3sAndNeverPast6s() {
        assertTrue(HdmiSettle.NO_DROP_MS >= 3_000)
        assertFalse(HdmiSettle.settled(sw + 2_999, sw, 0, 0))
        assertTrue(HdmiSettle.settled(sw + 3_000, sw, 0, 0))
        assertFalse(HdmiSettle.settled(sw + 5_999, sw, 0, 0, goneAt = sw + 2_000))    // the device left and never came back
        assertTrue(HdmiSettle.settled(sw + 6_000, sw, 0, 0, goneAt = sw + 2_000))     // overall cap from the request
    }

    /** Only the device callback saw the return (no caps broadcast): back counts 700 ms after it, then 300 ms of quiet. */
    @Test fun deviceBackWithoutABroadcastStillSettles() {
        assertFalse(HdmiSettle.settled(sw + 2_500, sw, 0, 0, sw + 1_500, sw + 1_600))
        assertTrue(HdmiSettle.settled(sw + 2_600, sw, 0, 0, sw + 1_500, sw + 1_600))
    }

    /** A second drop after the caps came back is not quiet: it waits again. */
    @Test fun aSecondDropIsNotQuiet() {
        assertFalse(HdmiSettle.settled(sw + 2_500, sw, sw + 2_300, sw + 1_900))
        assertTrue(HdmiSettle.settled(sw + 2_800, sw, sw + 2_300, sw + 2_450))
    }

    // ------------------------------------------------------------ re-select when the caps come back

    @Test fun capsBackBeforeFirstAudioLeavesItToTheGate() {
        // Gated: the gate turns the audio on after the settle and that selects afresh; nothing extra.
        assertFalse(AudioGuard.reselectOnCapsBack(live = false, gated = true, loaded = true, needs = true))
    }

    @Test fun capsBackAfterFirstAudioReselects() {
        // The drop after the sound started (the living room case): EAC3 marked unsupported, nothing selected.
        val afterDrop = listOf(false to listOf(false))
        assertTrue(AudioGuard.needsReselect(afterDrop))
        assertTrue(AudioGuard.reselectOnCapsBack(live = false, gated = false, loaded = true, needs = AudioGuard.needsReselect(afterDrop)))
        // EAC3 + AAC: AAC picked during the drop, EAC3 left flagged unsupported: re-select so EAC3 is picked again.
        assertTrue(AudioGuard.needsReselect(listOf(false to listOf(false), true to listOf(true))))
        // Healthy: all playable and one selected; left alone (no needless gap).
        assertFalse(AudioGuard.needsReselect(listOf(true to listOf(true))))
        assertFalse(AudioGuard.reselectOnCapsBack(live = false, gated = false, loaded = true, needs = false))
        // No audio at all, a stopped player, or live TV: nothing.
        assertFalse(AudioGuard.needsReselect(emptyList()))
        assertFalse(AudioGuard.reselectOnCapsBack(live = false, gated = false, loaded = false, needs = true))
        assertFalse(AudioGuard.reselectOnCapsBack(live = true, gated = false, loaded = true, needs = true))
    }

    // ------------------------------------------------------------ watchdog

    private val eac3Sink = intArrayOf(5, 6, 2) // the living room: AC3, EAC3, PCM

    @Test fun watchdogReselectSucceeds() {
        val w = AudioWatchdog(sw)
        val takes = AudioGuard.sinkTakes(listOf("audio/eac3"), eac3Sink)
        assertTrue(takes)
        assertEquals(Action.NONE, w.step(sw + 1_000, problem = false, sinkErrorAt = 0, quiet = false, sinkTakes = takes))
        assertEquals(Action.NONE, w.step(sw + 1_700, true, 0, quiet = false, sinkTakes = takes))   // mid-drop: wait
        assertTrue(w.triggered)
        assertEquals(Action.RESELECT, w.step(sw + 2_200, true, 0, true, takes))
        assertEquals(Action.NONE, w.step(sw + 2_450, true, 0, true, takes))                        // 1 s apart
        assertEquals(Action.RECOVERED, w.step(sw + 2_700, false, 0, true, takes))
        assertTrue(w.done)
        assertEquals(1, w.reselects)
        assertEquals(Action.NONE, w.step(sw + 3_000, true, 0, true, takes))
    }

    @Test fun watchdogRestoresTheTvModeWhenReselectsFail() {
        val w = AudioWatchdog(sw)
        val takes = AudioGuard.sinkTakes(listOf("audio/eac3"), eac3Sink)
        assertEquals(Action.RESELECT, w.step(sw + 5_700, true, 0, true, takes))   // "not supported" at 5.77 s (17.363 less 4 s wait)
        assertEquals(Action.NONE, w.step(sw + 6_000, true, 0, true, takes))
        assertEquals(Action.RESELECT, w.step(sw + 6_700, true, 0, true, takes))
        assertEquals(Action.NONE, w.step(sw + 7_500, true, 0, true, takes))
        assertEquals(Action.RESTORE, w.step(sw + 7_700, true, 0, true, takes))
        assertEquals(2, w.reselects)
        assertTrue(w.done)
    }

    @Test fun watchdogTriggersOnASinkErrorToo() {
        val w = AudioWatchdog(sw)
        assertEquals(Action.RESELECT, w.step(sw + 3_000, false, sinkErrorAt = sw + 2_900, quiet = true, sinkTakes = true))
        // no new error after the re-select: recovered
        assertEquals(Action.RECOVERED, w.step(sw + 4_000, false, sw + 2_900, true, true))
        // an error from before the switch doesn't count
        val w2 = AudioWatchdog(sw)
        assertEquals(Action.NONE, w2.step(sw + 3_000, false, sw - 10, true, true))
    }

    /** The garage TV: no EAC3 sink at any rate. It tries, then leaves matching alone (not the switch's fault). */
    @Test fun watchdogDoesNotBlameTheSwitchWhenTheSinkNeverTookIt() {
        val garage = intArrayOf(2) // PCM only
        val takes = AudioGuard.sinkTakes(listOf("audio/eac3"), garage)
        assertFalse(takes)
        val w = AudioWatchdog(sw)
        assertEquals(Action.RESELECT, w.step(sw + 4_000, true, 0, true, takes))
        assertEquals(Action.RESELECT, w.step(sw + 5_000, true, 0, true, takes))
        assertEquals(Action.GIVE_UP, w.step(sw + 6_000, true, 0, true, takes))
    }

    @Test fun watchdogOnlyWithin10sOfTheSwitch() {
        val w = AudioWatchdog(sw)
        assertEquals(Action.NONE, w.step(sw + 10_001, true, 0, true, true))
        assertTrue(w.done)
        assertFalse(w.triggered)
    }

    @Test fun sinkTakesMapsFormats() {
        assertTrue(AudioGuard.sinkTakes(listOf("audio/ac3"), intArrayOf(5)))
        assertTrue(AudioGuard.sinkTakes(listOf("audio/eac3-joc"), intArrayOf(6)))
        assertFalse(AudioGuard.sinkTakes(listOf("audio/vnd.dts"), intArrayOf(5, 6)))
        assertFalse(AudioGuard.sinkTakes(listOf("audio/mp4a-latm"), intArrayOf(2)))
        assertTrue(AudioGuard.sinkTakes(listOf("audio/eac3"), null)) // never said: err on the side of sound
        assertTrue(HdmiOut.isHdmi(9) && HdmiOut.isHdmi(10) && HdmiOut.isHdmi(29))
        assertFalse(HdmiOut.isHdmi(2)) // the built-in speaker
    }

    // ------------------------------------------------------------ don't match this title again

    @Test fun noMatchMemoryIsCapped() {
        val m = NoMatchMemory(max = 2)
        m.add("e:1", 1); m.add("e:2", 2); assertTrue(m.has("e:1"))
        assertEquals(listOf("e:2"), m.add("e:3", 3))
        assertFalse(m.has("e:2")); assertTrue(m.has("e:3")); assertFalse(m.has(null))
        assertTrue(m.add("x".repeat(RateMemory.MAX_KEY + 1), 4).isEmpty())
        assertEquals(2, m.size())
    }

    @Test fun noMatchStoreSurvivesARestart() {
        val ctx = RuntimeEnvironment.getApplication()
        assertFalse(NoMatchStore.has(ctx, "e:42#ab12"))
        NoMatchStore.add(ctx, "e:42#ab12")
        assertTrue(NoMatchStore.has(ctx, "e:42#ab12"))
        val f = NoMatchStore::class.java.getDeclaredField("one"); f.isAccessible = true; f.set(NoMatchStore, null)
        assertTrue(NoMatchStore.has(ctx, "e:42#ab12"))
    }

    // ------------------------------------------------------------ default

    @Test fun matchingIsOffByDefaultAndSavedChoicesStay() {
        assertEquals(RateMatch.OFF, RateMatch.DEFAULT)
        assertEquals(RateMatch.VOD_ONLY, RateMatch.parse("VOD_ONLY"))
        val ctx = RuntimeEnvironment.getApplication()
        assertEquals(RateMatch.OFF, PicturePrefs.rateMatch(ctx))
        PicturePrefs.setRateMatch(ctx, RateMatch.VOD_ONLY)
        assertEquals(RateMatch.VOD_ONLY, PicturePrefs.rateMatch(ctx))
    }
}
