package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.18 Playback doctor: the stall counter, the speed window, the diagnosis, the buffer memory and the page's verdicts. */
class PlaybackDoctorTest {
    // ---------------------------------------------------------------- stall counter

    @Test fun threeStallsInTwoMinutesFireOnce() {
        val c = StallCounter()
        c.tuned(0)
        assertFalse(c.stall(10_000))
        assertFalse(c.stall(50_000))
        assertTrue(c.stall(90_000)) // third inside 120 s
        assertFalse("fires once per tune", c.stall(95_000))
        c.tuned(100_000)
        assertFalse(c.fired)
    }

    @Test fun spreadOutStallsNeverAddUp() {
        val c = StallCounter()
        c.tuned(0)
        // One every 61 s: never three inside two minutes.
        for (t in listOf(10_000L, 71_000L, 132_000L, 193_000L, 254_000L)) assertFalse("at $t", c.stall(t))
    }

    @Test fun theStartOfAChannelIsNotAStall() {
        val c = StallCounter()
        c.tuned(0)
        assertFalse(c.stall(1_000)); assertFalse(c.stall(2_000)); assertFalse(c.stall(4_900)) // settling: not counted
        assertEquals(0, c.recent)
        assertFalse(c.stall(6_000)); assertFalse(c.stall(7_000))
        assertTrue(c.stall(8_000))
    }

    @Test fun aNewChannelStartsTheCountOver() {
        val c = StallCounter()
        c.tuned(0); c.stall(10_000); c.stall(20_000)
        c.tuned(30_000)
        assertFalse(c.stall(40_000))
        assertEquals(1, c.recent)
    }

    // ---------------------------------------------------------------- speed

    @Test fun keepingUpReadsTheSameBothWays() {
        val w = RateWindow()
        // 6 Mbps stream arriving at 6 Mbps: 750 KB a second, a second of picture each second.
        for (i in 0..10) w.sample(i * 1_000L, i * 750_000L, i * 1_000L)
        assertEquals(6_000_000L, w.arrivingBps)
        assertEquals(6_000_000L, w.neededBps)
        assertFalse(Doctor.short(w.arrivingBps, w.neededBps))
    }

    @Test fun fallingBehindShowsAsArrivingUnderNeeded() {
        val w = RateWindow()
        // An 8 Mbps stream (1 MB per second of picture) that arrives at only 4 Mbps (half a second of picture a second).
        for (i in 0..10) w.sample(i * 1_000L, i * 500_000L, i * 500L)
        assertEquals(4_000_000L, w.arrivingBps)
        assertEquals(8_000_000L, w.neededBps)
        assertTrue(Doctor.short(w.arrivingBps, w.neededBps))
    }

    @Test fun aReconnectStartsTheWindowOver() {
        val w = RateWindow()
        for (i in 0..10) w.sample(i * 1_000L, i * 750_000L, i * 1_000L)
        w.sample(11_000, 8_000_000, 0) // the media position went back to 0: a reconnect
        assertEquals("one sample isn't enough to say", 0L, w.arrivingBps)
        assertEquals("the last good figure stays", 6_000_000L, w.neededBps)
    }

    @Test fun tooLittleToSayIsZero() {
        val w = RateWindow()
        w.sample(0, 0, 0); w.sample(1_000, 100_000, 1_000)
        assertEquals(0L, w.arrivingBps)
        assertEquals(0L, w.neededBps)
        assertFalse(Doctor.short(0, 8_000_000))
    }

    // ---------------------------------------------------------------- diagnosis

    private val wifi5Good = NetLink(NetLink.Kind.WIFI, NetLink.Band.GHZ_5, -55, 433)
    private val wifiWeak = NetLink(NetLink.Kind.WIFI, NetLink.Band.GHZ_5, -78, 58)
    private val wifi24 = NetLink(NetLink.Kind.WIFI, NetLink.Band.GHZ_2_4, -60, 72)
    private val cable = NetLink(NetLink.Kind.ETHERNET)

    @Test fun shortWithALighterFeedOffersTheLighterFeed() {
        val a = Doctor.advise(wifi24, 3_000_000, 8_000_000, BufferPreset.NORMAL, "2" to "ESPN HD")
        assertEquals(DoctorFix.LIGHTER_FEED, a.fix)
        assertEquals("2", a.feedId)
        assertEquals("This TV is on 2.4 GHz Wi-Fi, which is slower, so this channel can't keep up.", a.line)
        assertEquals("Use a lighter feed", a.button)
        val b = Doctor.advise(cable, 3_000_000, 8_000_000, BufferPreset.NORMAL, "2" to "ESPN HD")
        assertEquals("Your connection can't keep up with this channel.", b.line)
    }

    @Test fun keepingUpButPausingGetsABiggerBuffer() {
        val a = Doctor.advise(wifi5Good, 6_000_000, 6_000_000, BufferPreset.NORMAL, "2" to "ESPN HD")
        assertEquals(DoctorFix.BIGGER_BUFFER, a.fix)
        assertEquals("This channel keeps pausing. A bigger buffer should help.", a.line)
    }

    @Test fun weakWifiIsNamedAsTheCause() {
        val a = Doctor.advise(wifiWeak, 0, 0, BufferPreset.NORMAL, null)
        assertEquals("Your Wi-Fi signal is weak. A bigger buffer should help.", a.line)
        assertEquals(DoctorFix.BIGGER_BUFFER, a.fix)
    }

    @Test fun shortWithNoLighterFeedStillGetsABuffer() {
        val a = Doctor.advise(cable, 3_000_000, 8_000_000, BufferPreset.NORMAL, null)
        assertEquals(DoctorFix.BIGGER_BUFFER, a.fix)
        assertEquals("Your connection is barely keeping up. A bigger buffer should help.", a.line)
    }

    @Test fun aBigBufferAlreadyMeansTheLighterFeedOrAReconnect() {
        assertEquals(DoctorFix.LIGHTER_FEED, Doctor.advise(cable, 6_000_000, 6_000_000, BufferPreset.STEADY, "2" to "ESPN HD").fix)
        val r = Doctor.advise(cable, 6_000_000, 6_000_000, BufferPreset.STEADY, null)
        assertEquals(DoctorFix.RECONNECT, r.fix)
        assertEquals("This channel keeps pausing. The provider may be having trouble.", r.line)
    }

    @Test fun anAutomaticRaiseSaysSoAndAppliesNow() {
        val a = Doctor.advise(cable, 6_000_000, 6_000_000, BufferPreset.NORMAL, null, autoRaised = true)
        assertEquals(DoctorFix.BIGGER_BUFFER, a.fix)
        assertEquals("Apply it now", a.button)
    }

    @Test fun noAdviceHasADashAndEveryLineIsShort() {
        val links = listOf(wifi5Good, wifiWeak, wifi24, cable, NetLink.UNKNOWN, NetLink(NetLink.Kind.NONE))
        for (l in links) for (rates in listOf(0L to 0L, 3_000_000L to 8_000_000L, 6_000_000L to 6_000_000L))
            for (b in BufferPreset.entries) for (lighter in listOf(null, "2" to "ESPN HD")) for (auto in listOf(false, true)) {
                val a = Doctor.advise(l, rates.first, rates.second, b, lighter, auto)
                for (text in listOf(a.line, a.button)) {
                    assertFalse("dash in '$text'", text.contains('—') || text.contains('–') || text.contains(" - "))
                    assertTrue("too long: '$text'", text.length <= 90)
                }
            }
    }

    // ---------------------------------------------------------------- lighter feed (the existing best-feed logic)

    private val espn = FeedGroup("c|ESPN", listOf(
        Channel("1", "ESPN FHD", "c", 1), Channel("2", "ESPN HD", "c", 2), Channel("3", "ESPN SD", "c", 3), Channel("4", "ESPN 4K", "c", 4),
    ))

    @Test fun theLighterFeedIsTheSharpestOneBelowTheCurrent() {
        assertEquals("2", Doctor.lighterFeed(espn, "1") { null }?.streamId)
        assertEquals("1", Doctor.lighterFeed(espn, "4") { null }?.streamId)
        assertNull("nothing lighter than SD", Doctor.lighterFeed(espn, "3") { null })
        assertNull(Doctor.lighterFeed(null, "1") { null })
    }

    @Test fun measuredHeightsWinOverNamesAndStallsCount() {
        // "ESPN HD" really plays at 1080 and stalled; SD is clean.
        val recs = mapOf("2" to FeedRecord(height = 1080, stalls = 4, watchSec = 600), "3" to FeedRecord(height = 576, watchSec = 600))
        val l = Doctor.lighterFeed(espn, "4") { recs[it] }
        assertEquals("FHD has no record but its name says 1080, and it hasn't stalled", "1", l?.streamId)
        assertEquals("3", Doctor.lighterFeed(espn, "1") { recs[it] }?.streamId)
    }

    // ---------------------------------------------------------------- buffer memory

    @Test fun aChannelThatPausesOnTwoViewingsGetsTheBiggerBuffer() {
        val m = BufferMemory()
        val day = 86_400L
        assertFalse(m.episode("7", 0).first)
        assertFalse(m.raised("7", 1))
        assertTrue(m.episode("7", 2 * day).first)
        assertTrue(m.raised("7", 2 * day))
        assertFalse("raised once, not again", m.episode("7", 3 * day).first)
        assertEquals(1, m.raisedCount(3 * day))
        assertEquals(BufferPreset.STEADY, effectiveBuffer(BufferPreset.NORMAL, m.raised("7", 3 * day)))
        assertEquals("the viewer's own choice wins", BufferPreset.FAST, effectiveBuffer(BufferPreset.FAST, true))
    }

    @Test fun episodesAWeekApartDontAddUp() {
        val m = BufferMemory()
        m.episode("7", 0)
        assertFalse(m.episode("7", BufferMemory.WEEK_SEC + 1).first)
    }

    @Test fun itsForgottenAfterAMonthWithoutPauses() {
        val m = BufferMemory()
        m.raise("7", 0)
        assertTrue(m.raised("7", BufferMemory.FORGET_SEC))
        assertFalse(m.raised("7", BufferMemory.FORGET_SEC + 1))
        assertEquals(0, m.raisedCount(BufferMemory.FORGET_SEC + 1))
        // And stored entries that old are dropped on load.
        val gone = BufferMemory().load(mapOf("7" to BufferMemory.Entry(2, 0, true)), BufferMemory.FORGET_SEC + 1)
        assertEquals(listOf("7"), gone)
    }

    @Test fun itsBoundedAndResettable() {
        val m = BufferMemory(max = 3)
        val gone = (1..5).flatMap { m.raise("$it", it.toLong()) }
        assertEquals(listOf("1", "2"), gone) // least recently paused go first
        assertEquals(3, m.size)
        assertTrue(m.raised("5", 5))
        assertEquals(setOf("3", "4", "5"), m.clear().toSet())
        assertEquals(0, m.size)
        assertFalse(m.raised("5", 5))
    }

    @Test fun entriesRoundTripAndBadOnesAreDropped() {
        val e = BufferMemory.Entry(2, 1_700_000_000, true)
        assertEquals(e, BufferMemory.Entry.decode(e.encode()))
        assertNull(BufferMemory.Entry.decode("x"))
        assertNull(BufferMemory.Entry.decode(null))
        val m = BufferMemory()
        assertEquals("an oversize key is refused", listOf("k".repeat(200)), m.load(mapOf("k".repeat(200) to e), 1_700_000_000))
    }

    // ---------------------------------------------------------------- the page's verdicts

    @Test fun wifiVerdicts() {
        assertEquals(true, Doctor.wifiVerdict(cable).ok)
        assertEquals("Wi-Fi, 5 GHz, signal strong (-55 dBm), link 433 Mbps", Doctor.wifiVerdict(wifi5Good).value)
        assertEquals(true, Doctor.wifiVerdict(wifi5Good).ok)
        assertEquals(false, Doctor.wifiVerdict(wifiWeak).ok)
        assertEquals(false, Doctor.wifiVerdict(wifi24).ok)
        assertEquals("Cats Eye can't read the Wi-Fi details on this TV.", Doctor.wifiVerdict(NetLink.UNKNOWN).verdict)
        // Wi-Fi with no details (no permission): named, not judged.
        assertEquals(null, Doctor.wifiVerdict(NetLink(NetLink.Kind.WIFI)).ok)
        assertEquals(NetLink.Band.GHZ_2_4, NetLink.bandOf(2437))
        assertEquals(NetLink.Band.GHZ_5, NetLink.bandOf(5180))
        assertEquals(NetLink.Band.GHZ_6, NetLink.bandOf(5975))
        assertNull(NetLink.bandOf(-1))
    }

    @Test fun speedAndBufferVerdicts() {
        assertEquals(null, Doctor.speedVerdict(null).ok)
        val ok = Doctor.speedVerdict(LastStream("ESPN", 6_100_000, 6_000_000, 0))
        assertEquals("6.1 Mbps arriving, the stream needed 6.0 Mbps (ESPN)", ok.value)
        assertEquals(true, ok.ok)
        assertEquals(false, Doctor.speedVerdict(LastStream("ESPN", 3_000_000, 8_000_000, 0)).ok)
        // Measured on the garage Shield on a channel that never paused: about even, not falling behind.
        val even = Doctor.speedVerdict(LastStream("FOX", 5_100_000, 5_700_000, 0))
        assertEquals(true, even.ok)
        assertEquals("About even. Fine unless it keeps pausing.", even.verdict)
        assertFalse(Doctor.short(5_100_000, 5_700_000))
        assertEquals("Normal for every channel", Doctor.bufferVerdict(0).value)
        assertEquals("Bigger on 2 channels", Doctor.bufferVerdict(2).value)
        val l = LastStream("Fox: Sports\nTwo", 1, 2, 3)
        assertEquals(LastStream("Fox: Sports Two", 1, 2, 3), LastStream.decode(l.encode()))
        assertNull(LastStream.decode("junk"))
    }

    @Test fun pageWordsHaveNoDashes() {
        val v = listOf(cable, wifi5Good, wifiWeak, wifi24, NetLink.UNKNOWN, NetLink(NetLink.Kind.NONE), NetLink(NetLink.Kind.WIFI)).map { Doctor.wifiVerdict(it) } +
            listOf(null, LastStream("A", 1, 0, 0), LastStream("A", 0, 1, 0), LastStream("A", 3, 8, 0), LastStream("A", 8, 8, 0)).map { Doctor.speedVerdict(it) } +
            listOf(0, 1, 5).map { Doctor.bufferVerdict(it) }
        for (x in v) for (t in listOf(x.label, x.verdict)) assertFalse("dash in '$t'", t.contains('—') || t.contains('–') || t.contains(" - "))
        for (h in -3..3) assertFalse(LivePrefs.guideShiftWords(h).contains('—'))
    }
}
