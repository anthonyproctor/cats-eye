package me.proctor.shieldplayer

import me.proctor.shieldplayer.ui.HdmiSettle
import me.proctor.shieldplayer.ui.RebufferWatch
import me.proctor.shieldplayer.ui.looks.HeroMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.22: problem log, frame rate gate and memory, display hold, hero meta, guide order, hero mode, hub wording. */
class Release122Test {

    // ---------------------------------------------------------------- problem log (item 2)

    @Test fun problemLogKeepsTheNewestInsideBothCaps() {
        val lines = (1..600).map { "line $it" }
        val kept = ProblemLog.keepNewest(lines, 500, 1_000_000)
        assertEquals(500, kept.size)
        assertEquals("line 101", kept.first()); assertEquals("line 600", kept.last())
        val small = ProblemLog.keepNewest(lines, 500, 100) // bytes cap: "line 600\n" is 9 bytes
        assertTrue(small.sumOf { it.length + 1 } <= 100)
        assertEquals("line 600", small.last())
    }

    @Test fun problemLogTrimsTheFileTo90PercentOfItsCaps() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val f = java.io.File(dir, "p.log")
        f.writeText((1..60).joinToString("") { "entry $it\n" })
        val n = ProblemLog.trim(f, maxEntries = 50, maxBytes = 1_000_000)
        assertEquals(45, n)
        assertEquals("entry 60", f.readLines().last())
        assertEquals(45, f.readLines().size)
        dir.deleteRecursively()
    }

    @Test fun problemEntriesRoundTripAndCarryNoAddresses() {
        val e = ProblemLog.Entry(1_700_000_000_000, ProblemLog.Kind.AUDIO, ProblemLog.clean("AudioTrack error -32 at http://192.0.2.7:8080/movie/u/p/1.mkv"),
            "Movie player", "Blade Runner 2049", "HEVC 3840x2160 23.976 fps, EAC3", "3840x2160 @ 23.976", "1.22.0")
        assertFalse(e.what.contains("192.0.2.7")); assertFalse(e.what.contains("http"))
        val back = ProblemLog.Entry.decode(e.encode())
        assertEquals(e, back)
        assertTrue(e.line().contains("Blade Runner 2049"))
        assertNull(ProblemLog.Entry.decode("not json"))
    }

    @Test fun crashLineNamesTheClassAndOurFrameNeverTheMessage() {
        val ex = IllegalStateException("secret http://192.0.2.1/x?password=hunter2")
        ex.stackTrace = arrayOf(StackTraceElement("me.proctor.shieldplayer.ui.BrowseKt", "row", "Browse.kt", 42))
        val line = ProblemLog.crashLine(ex, "main")
        assertEquals("IllegalStateException at ui.BrowseKt.row:42 (main)", line)
        assertFalse(line.contains("hunter2"))
    }

    @Test fun rebufferIsBufferingAfterPlayingNotAtStartOrAfterASeek() {
        val w = RebufferWatch()
        assertNull(w.state(androidx.media3.common.Player.STATE_BUFFERING, true, 1_000)) // the start
        assertNull(w.state(androidx.media3.common.Player.STATE_READY, true, 2_000))
        assertEquals(RebufferWatch.Event.REBUFFER, w.state(androidx.media3.common.Player.STATE_BUFFERING, true, 10_000))
        w.state(androidx.media3.common.Player.STATE_READY, true, 11_000)
        w.seeked(20_000)
        assertNull(w.state(androidx.media3.common.Player.STATE_BUFFERING, true, 20_500)) // a seek
        assertNull(w.state(androidx.media3.common.Player.STATE_BUFFERING, false, 30_000)) // paused
    }

    @Test fun hdmiCapsAreNamed() {
        assertEquals("AC3, EAC3, PCM", AudioCaps.names(intArrayOf(5, 6, 2)))
        assertEquals("none", AudioCaps.names(IntArray(0)))
    }

    // ---------------------------------------------------------------- frame rate before the sound (items 6, 7)

    @Test fun hdmiSettleWaitsForTheDropAndTheReturn() {
        val sw = 10_000L
        // The living room log: caps dropped 1.4 s after the switch and came back 80 ms later.
        assertFalse(HdmiSettle.settled(sw + 1_000, sw, 0, 0))
        assertFalse(HdmiSettle.settled(sw + 1_460, sw, sw + 1_400, 0))           // dropped, not back
        assertFalse(HdmiSettle.settled(sw + 1_600, sw, sw + 1_400, sw + 1_530))  // back, settling
        assertTrue(HdmiSettle.settled(sw + 1_900, sw, sw + 1_400, sw + 1_530))
        assertFalse(HdmiSettle.settled(sw + 1_500, sw, 0, 0))                     // 1.22.1: 1.5 s was too short
        assertTrue(HdmiSettle.settled(sw + 3_000, sw, 0, 0))                      // no drop in 3 s, carry on
        // A slow sound system (review A-S3): the caps drop and stay away for seconds; it waits, up to 6 s from the request.
        assertFalse(HdmiSettle.settled(sw + 3_500, sw, sw + 1_400, 0))
        assertFalse(HdmiSettle.settled(sw + 5_900, sw, sw + 1_400, 0))
        assertTrue(HdmiSettle.settled(sw + 5_400, sw, sw + 1_400, sw + 5_000))
        assertTrue(HdmiSettle.settled(sw + 6_000, sw, sw + 1_400, 0))             // never longer than 6 s
        assertTrue(HdmiSettle.settled(sw + 3_000, sw, 5_000, 6_000))              // an old drop doesn't count
    }

    @Test fun rateMemoryPrefersTheEpisodeThenTheSeriesAndStaysCapped() {
        val m = RateMemory(max = 3)
        m.put("s:7", 23.976f)
        assertEquals(23.976f, m.get("e:1", "s:7"))
        m.put("e:1", 24f)
        assertEquals(24f, m.get("e:1", "s:7"))
        assertNull(m.get("e:9", "s:8"))
        m.put("m:1", 25f); m.put("m:2", 50f)
        assertEquals(3, m.size())
        assertNull(m.get("s:7", null)) // least recently used went first
        assertTrue(m.put("x".repeat(RateMemory.MAX_KEY + 1), 24f).isEmpty())
    }

    @Test fun aSeriesRateIsKnownAsTheSeriesOwnRatesAsOwn() { // review A-S2: the series fallback is checked, an episode's own is trusted
        val m = RateMemory()
        m.put("s:p/7", 23.976f)
        assertEquals(RateMemory.Hit(23.976f, false), m.hit("e:p/1", "s:p/7"))
        m.put("e:p/1", 25f)
        assertEquals(RateMemory.Hit(25f, true), m.hit("e:p/1", "s:p/7"))
        assertNull(m.hit(null, null))
    }

    @Test fun rateKeysCarryTheProvider() { // review 1.22 #3
        val a = me.proctor.shieldplayer.ui.rateKeys(VodItem.Film(Movie("12", "Arrival (2016)", null, null, "c", 0, "mkv")), "one.example")
        val b = me.proctor.shieldplayer.ui.rateKeys(VodItem.Film(Movie("12", "Arrival (2016)", null, null, "c", 0, "mkv")), "two.example")
        assertTrue(a.single().startsWith("m:")); assertFalse(a == b)
    }

    @Test fun theMatchedModeIsHeldOnTheTitleAndRestoredAtNavigation() {
        assertTrue(DisplayHold.keeps(DisplayHold.placeOf(Screen.ShowDetail(Show("1", "S", null, null, null, null, null, "c", 0), Screen.Browse(Tab.SHOWS)))))
        assertTrue(DisplayHold.keeps(DisplayHold.Place.VOD_PLAYER))
        assertFalse(DisplayHold.keeps(DisplayHold.placeOf(Screen.Browse(Tab.HOME))))
        assertFalse(DisplayHold.keeps(DisplayHold.placeOf(Screen.Guide(Screen.Browse(Tab.LIVE)))))
        assertFalse(DisplayHold.keeps(DisplayHold.Place.LIVE_PLAYER))
        assertFalse(DisplayHold.keeps(DisplayHold.placeOf(Screen.Search)))
        assertEquals("Browse Movies", DisplayHold.name(Screen.Browse(Tab.MOVIES)))
    }

    // ---------------------------------------------------------------- review 1.22 A-B1: subtitles after the gate

    @Test fun aFrenchTitleGetsSubtitlesInTheDefaultModeOnceTheGateOpens() {
        val mode = me.proctor.shieldplayer.subs.SubMode.FOREIGN // the default
        // While gated no audio track is selected: the language reads as unknown, and deciding then left them off.
        assertFalse(me.proctor.shieldplayer.subs.SmartDefaults.decide(mode, null, "en", null).on)
        assertFalse(me.proctor.shieldplayer.ui.SubtitleStart.mayDecide(decided = false, hasMemory = true, gated = true))
        // The gate opens, the French audio is selected, and the decision runs then: subtitles on.
        assertTrue(me.proctor.shieldplayer.ui.SubtitleStart.mayDecide(decided = false, hasMemory = true, gated = false))
        assertTrue(me.proctor.shieldplayer.subs.SmartDefaults.decide(mode, "fr", "en", null).on)
        assertFalse(me.proctor.shieldplayer.ui.SubtitleStart.mayDecide(decided = true, hasMemory = true, gated = false))
        // Right after the gate the audio is being selected again: wait for it, unless none of it can play here.
        assertFalse(me.proctor.shieldplayer.ui.SubtitleStart.audioSettled(listOf(false to true)))
        assertTrue(me.proctor.shieldplayer.ui.SubtitleStart.audioSettled(listOf(true to true)))
        assertTrue(me.proctor.shieldplayer.ui.SubtitleStart.audioSettled(listOf(false to false)))
        assertTrue(me.proctor.shieldplayer.ui.SubtitleStart.audioSettled(emptyList()))
    }

    // ---------------------------------------------------------------- review 1.22 B-S7: pictures retry

    @Test fun failedPicturesRetryWithABackoffAndPermanentOnesWait() {
        val p = me.proctor.shieldplayer.FailPolicy
        assertEquals(listOf(15_000L, 30_000L, 60_000L, 120_000L, 240_000L, 300_000L, 300_000L), (1..7).map { p.backoffMs(it) })
        val t1 = p.next(null, 1_000, transient = true)
        val t2 = p.next(t1, 20_000, transient = true)
        assertEquals(2, t2.count)
        assertTrue(p.blocked(t2, 20_000 + 29_000)); assertFalse(p.blocked(t2, 20_000 + 30_000))
        assertEquals(10_000L, p.retryIn(t2, 40_000))
        val perm = p.next(t2, 60_000, transient = false)
        assertEquals(1, perm.count); assertNull(p.retryIn(perm, 60_000))
        assertTrue(p.blocked(perm, 60_000 + 9 * 60_000)); assertFalse(p.blocked(perm, 60_000 + 10 * 60_000))
        assertTrue(p.transientHttp(503)); assertTrue(p.transientHttp(429)); assertTrue(p.transientHttp(408)); assertFalse(p.transientHttp(404))
    }

    // ---------------------------------------------------------------- review 1.22 B-B1 / B-B2: the hero's TMDB details

    @Test fun tmdbPeekRemembersTitlesAlreadyLookedUpAndStaysCapped() {
        val a = Tmdb.peekKey(false, null, "Arrival", 2016)
        assertFalse(a == Tmdb.peekKey(false, null, "Arrival", 2017)); assertFalse(a == Tmdb.peekKey(true, null, "Arrival", 2016))
        val d = Tmdb.Details("1", "logoA", null, null, "Linguist", 2016, 116, "PG-13", listOf("Drama"), emptyList(), emptyList(), null, "tt2543164")
        Tmdb.remember(a, d)
        assertEquals(d, Tmdb.peek(a))
        repeat(Tmdb.PEEK_MAX + 10) { Tmdb.remember("k$it", d) }
        assertTrue(Tmdb.peekSize() <= Tmdb.PEEK_MAX)
    }

    @Test fun onlyARestedTitleTeachesItsImdbId() {
        val skim = me.proctor.shieldplayer.ui.looks.TileArt(null, null, null, null, "tt0000001", null, rested = false)
        assertNull(me.proctor.shieldplayer.ui.looks.heroImdbToLearn(skim))
        assertEquals("tt0000001", me.proctor.shieldplayer.ui.looks.heroImdbToLearn(skim.copy(rested = true)))
    }

    @Test fun compactHeroKeepsTheEpisode() { // review B-S4
        assertEquals(listOf("Series", "Drama", "S1:E3"), HeroMeta.compact(HeroMeta.show("Drama", 2022, 3, "S1:E3"), "S1:E3"))
        assertEquals(listOf("Series", "Drama", "2022"), HeroMeta.compact(HeroMeta.show("Drama", 2022, 3, null), null))
        assertEquals(listOf("Movie", "Science Fiction", "2017"), HeroMeta.compact(HeroMeta.movie(listOf("Science Fiction", "Drama"), 2017, 164, "R"), null))
        assertEquals(listOf("Series", "2022"), HeroMeta.compact(HeroMeta.show(null, 2022, null, null), null))
    }

    // ---------------------------------------------------------------- review 1.22 A-S5, A-N6, A-N7: the log

    @Test fun theLogIsPrintedOnlyWhenAskedForByName() {
        assertEquals("catseye-problems", ProblemLogProvider.DUMP_ARG)
    }

    @Test fun redactionCatchesLoginsHostPortsAndIpv6() {
        val r = ErrorLog.redact("open user:secret@media.example.net then media.example.net:8080/live/u/p/1.ts and 2001:db8:0:0:0:0:0:1 at 10:49:40")
        assertFalse(r.contains("secret")); assertFalse(r.contains("/live/u/p")); assertFalse(r.contains("2001:db8"))
        assertTrue(r.contains("10:49:40")) // a time is not an address
    }

    @Test fun aRepeatWithinSecondsIsWrittenOnce() {
        fun e(at: Long, what: String = "HDMI audio caps dropped (none)") = ProblemLog.Entry(at, ProblemLog.Kind.AUDIO, what)
        assertTrue(ProblemLog.Repeats.fresh(e(1_000_000)))
        assertFalse(ProblemLog.Repeats.fresh(e(1_002_000)))
        assertTrue(ProblemLog.Repeats.fresh(e(1_002_500, "HDMI audio caps back: PCM")))
        assertTrue(ProblemLog.Repeats.fresh(e(1_020_000, "HDMI audio caps back: PCM")))
    }

    // ---------------------------------------------------------------- review 1.22 B-S1, S3: hub pacing

    @Test fun aFirstMissIsCheckedAgainQuicklyAndTheBadgeDoesNotOutstayTheHub() {
        val p = me.proctor.shieldplayer.sync.SyncPacing
        assertEquals(5_000L, p.nextDelay(true, 1, 0, ioFails = 1))
        assertEquals(10 * 60_000L, p.nextDelay(true, 9, 0, ioFails = 9))
        assertEquals(2 * 60_000L, p.nextDelay(true, 9, 0, ioFails = 9, hubDown = true))
        assertEquals(60_000L, p.nextDelay(true, 0, 0))
    }

    // ---------------------------------------------------------------- the pinned hero (item 1)

    @Test fun heroMetaAlwaysSaysWhatItIs() {
        assertEquals(listOf("Movie", "Science Fiction, Drama", "2017", "2h 44m", "R"), HeroMeta.movie(listOf("Science Fiction", "Drama", "Mystery"), 2017, 164, "R"))
        assertEquals(listOf("Movie"), HeroMeta.movie(emptyList(), null, null, null))
        assertEquals(listOf("Series", "Drama", "2022", "3 seasons"), HeroMeta.show("Drama", 2022, 3, null))
        assertEquals(listOf("Series", "Drama", "2022", "S1:E2"), HeroMeta.show("Drama", 2022, 3, "S1:E2"))
        assertEquals(listOf("Series", "1 season"), HeroMeta.show(null, null, 1, null))
        assertEquals(listOf("Live", "NFL", "Broncos at Chiefs", "6:15 PM – 9:30 PM"), HeroMeta.live("NFL", "Broncos at Chiefs", "6:15 PM – 9:30 PM"))
        assertEquals("48m", HeroMeta.runtime(48)); assertEquals("2h", HeroMeta.runtime(120))
    }

    @Test fun heroDescriptionFallsBackToGenreAndCast() {
        assertEquals("A plot.", HeroMeta.description(" A plot. ", "Drama", listOf("A"), "X"))
        assertEquals("Drama. With Harrison Ford and Ryan Gosling.", HeroMeta.description(null, "Drama", listOf("Harrison Ford", "Ryan Gosling", "Ana de Armas"), "X"))
        assertEquals("With Harrison Ford.", HeroMeta.description("", null, listOf("Harrison Ford"), null))
        assertEquals("Staff picks", HeroMeta.description(null, null, emptyList(), "STAFF PICKS"))
        assertNull(HeroMeta.description(null, null, emptyList(), null))
    }

    @Test fun heroNoteIsTheOneMostUsefulFact() {
        assertEquals("Resume · 38 min left", HeroMeta.note("38 min left", 2, 3, true, false))
        assertEquals("2 new episodes", HeroMeta.note(null, 2, 3, true, false))
        assertEquals("#3 in the Top 10 on Netflix this week", HeroMeta.note(null, null, 3, true, false))
        assertEquals("✓ In My List", HeroMeta.note(null, null, null, true, false))
        assertNull(HeroMeta.note(null, null, null, false, false))
    }

    @Test fun heroModeIsPinnedByDefaultAndStoredWithTheLook() {
        assertEquals(HeroMode.PINNED, Looks.parse("""{"look":"CINEMATIC","size":"COMPACT"}""")!!.hero) // a 1.21 record
        val p = LookPrefs(hero = HeroMode.SLIDES)
        assertEquals(HeroMode.SLIDES, Looks.parse(p.toJson())!!.hero)
        assertEquals(UiSize.COMPACT, Looks.parse(p.toJson())!!.size)
    }

    // ---------------------------------------------------------------- the guide (item 5)

    private fun ch(id: String) = Channel(id, "Ch $id", "c", null)

    @Test fun guideLeadsWithYourChannelsAndKeepsEveryChannelOnce() {
        val sections = listOf("News" to listOf(ch("1"), ch("2")), "Sports" to listOf(ch("3"), ch("4")), "Kids" to listOf(ch("5")))
        val out = GuideOrder.yoursFirst(sections, favorites = listOf("4"), recents = listOf("2", "4", "99"))
        assertEquals(GuideOrder.SECTION, out.first().first)
        assertEquals(listOf("4", "2"), out.first().second.map { it.streamId })
        assertEquals(listOf("1", "2", "3", "4", "5").sorted(), out.flatMap { it.second }.map { it.streamId }.sorted())
        assertEquals(listOf("News", "Sports", "Kids"), out.drop(1).map { it.first })
        assertEquals(sections, GuideOrder.yoursFirst(sections, emptyList(), emptyList()))
        assertEquals(2, GuideOrder.yoursFirst(sections, listOf("1", "2", "3"), emptyList(), max = 2).first().second.size)
        // Review B-S6: the picks are worked out once and kept: a new recent doesn't move a channel while you're in the guide.
        val picks = GuideOrder.picks(sections, listOf("4"), listOf("2"))
        assertEquals(GuideOrder.withPicks(sections, picks), GuideOrder.withPicks(sections, picks))
        assertEquals(listOf("4", "2"), GuideOrder.withPicks(sections, picks).first().second.map { it.streamId })
        // A section emptied by the move goes.
        assertEquals(listOf(GuideOrder.SECTION, "News", "Sports"), GuideOrder.yoursFirst(sections, listOf("5"), emptyList()).map { it.first })
    }

    // ---------------------------------------------------------------- hub wording (item 3)

    @Test fun hubDownWordingLeadsWithOnePhrase() {
        val all = listOf(me.proctor.shieldplayer.sync.HubWords.ROWS_SAVED, me.proctor.shieldplayer.sync.HubWords.ROWS_EMPTY,
            me.proctor.shieldplayer.sync.HubWords.RETRY_FAILED, me.proctor.shieldplayer.sync.LeasePolicy.HUB_DOWN, me.proctor.shieldplayer.sync.LeasePolicy.pinMessage("unreachable"))
        all.forEach { assertTrue(it, it.startsWith(me.proctor.shieldplayer.sync.HubWords.DOWN)) }
    }
}
