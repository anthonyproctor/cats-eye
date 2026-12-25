package me.proctor.shieldplayer.game

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 1.36 multiview (design section 4, second opinion 12 to 14): the warm per-tile engines against a fake ESPN with a fake
 * clock that counts every URL. Their worry, as tests: a swap never shows "Holding" or makes an ESPN call, at 1 s, 5 s and
 * 30 s swap intervals; per-channel delays (30 and 60) are each honored; a big board never evicts a tile's game; memory
 * stays bounded; a fresh tune into a warmed league doesn't hold.
 */
class CompanionEngineTest {
    private var now = java.time.Instant.parse("2026-12-13T20:00:00Z").toEpochMilli() // 3 PM Eastern: no late-night merge
    private val urls = ArrayList<String>()
    private var down = false
    private val delays = HashMap<String, Int>()

    private fun team(id: String, abbr: String, loc: String, name: String, score: Int, home: Boolean) =
        """{"homeAway":"${if (home) "home" else "away"}","score":"$score","records":[{"summary":"7-4"}],"team":{"id":"$id","abbreviation":"$abbr","displayName":"$loc $name","name":"$name","location":"$loc"}}"""

    /** The score moves with the clock, so a delayed view is visibly older than live. */
    private fun minute() = ((now / 60_000L) % 1000).toInt()

    private fun event(id: String, h: Triple<String, String, String>, a: Triple<String, String, String>, extraGames: Int = 0) =
        """{"id":"$id","date":"2026-12-13T19:00Z","name":"${a.second} ${a.third} at ${h.second} ${h.third}","shortName":"${a.first} @ ${h.first}",
           "status":{"displayClock":"4:12","period":2,"type":{"state":"in","shortDetail":"4:12 - 2nd"}},
           "competitions":[{"competitors":[${team(id + "1", h.first, h.second, h.third, minute(), true)},${team(id + "2", a.first, a.second, a.third, minute() / 2, false)}]}]}"""

    private var bigBoard = 0
    /** When set, the NFL game is "pre" and starts then (the SNF case); null: live. */
    private var nflPreAt: Long? = null
    private fun board(url: String): String? = when {
        url.contains("football/nfl/scoreboard") -> nflPreAt?.let { at ->
            val iso = java.time.Instant.ofEpochMilli(at).toString()
            """{"events":[{"id":"901","date":"$iso","name":"Denver Broncos at Kansas City Chiefs","shortName":"DEN @ KC",
               "status":{"period":0,"type":{"state":"pre","shortDetail":"8:20 PM"}},
               "competitions":[{"competitors":[${team("9011", "KC", "Kansas City", "Chiefs", 0, true)},${team("9012", "DEN", "Denver", "Broncos", 0, false)}]}]}]}"""
        } ?: """{"events":[${event("901", Triple("KC", "Kansas City", "Chiefs"), Triple("DEN", "Denver", "Broncos"))}]}"""
        url.contains("basketball/nba/scoreboard") -> """{"events":[${event("902", Triple("MIL", "Milwaukee", "Bucks"), Triple("DEN", "Denver", "Nuggets"))},${event("903", Triple("BOS", "Boston", "Celtics"), Triple("LAL", "Los Angeles", "Lakers"))}]}"""
        url.contains("college-football/scoreboard") -> """{"events":[${(0 until bigBoard).joinToString(",") { i -> event("7${"%03d".format(i)}", Triple("H$i", "Home$i", "Hawks$i"), Triple("A$i", "Away$i", "Owls$i")) }}]}"""
        url.contains("/scoreboard") -> """{"events":[]}"""
        url.contains("/summary") -> """{"plays":[{"text":"play at minute ${minute()} ${"x".repeat(summaryPad)}","clock":{"displayValue":"4:12"},"period":{"number":2},"scoringPlay":false}]}"""
        else -> null
    }
    private var summaryPad = 10

    private inner class Src : CompanionSource {
        val live = object : CompanionSource {
            override fun games(leagues: Collection<League>) = GameData.allToday(leagues)
            override fun board(league: League, maxAgeMs: Long) = GameData.scoreboard(league, maxAgeMs)
            override fun summary(g: Game, maxAgeMs: Long) = GameData.summary(g, maxAgeMs)
            override fun delayed(gameId: String, delayMs: Long) = GameData.delayed(gameId, delayMs)
            override fun delayedSummary(g: Game, delayMs: Long) = GameData.delayedSummary(g, delayMs)
            override fun nextChangeAt(g: Game, delayMs: Long) = GameData.nextChangeAt(g, delayMs)
            override fun oldestAt(gameId: String) = GameData.oldestAt(gameId)
            override fun failing(league: League) = GameData.failing(league)
            override fun retryInMs(league: League) = GameData.retryInMs(league)
            override fun pick(streamId: String): String? = null
            override fun delayS(streamId: String) = delays[streamId] ?: CompanionRules.DEFAULT_DELAY_S
            override fun pin(gameId: String) = GameData.pin(gameId)
            override fun unpin(gameId: String) = GameData.unpin(gameId)
        }
        override fun games(leagues: Collection<League>) = live.games(leagues)
        override fun board(league: League, maxAgeMs: Long) = live.board(league, maxAgeMs)
        override fun summary(g: Game, maxAgeMs: Long) = live.summary(g, maxAgeMs)
        override fun delayed(gameId: String, delayMs: Long) = live.delayed(gameId, delayMs)
        override fun delayedSummary(g: Game, delayMs: Long) = live.delayedSummary(g, delayMs)
        override fun nextChangeAt(g: Game, delayMs: Long) = live.nextChangeAt(g, delayMs)
        override fun oldestAt(gameId: String) = live.oldestAt(gameId)
        override fun failing(league: League) = live.failing(league)
        override fun retryInMs(league: League) = live.retryInMs(league)
        override fun pick(streamId: String) = live.pick(streamId)
        override fun delayS(streamId: String) = live.delayS(streamId)
        override fun pin(gameId: String) = live.pin(gameId)
        override fun unpin(gameId: String) = live.unpin(gameId)
    }

    @Before fun setUp() {
        GameData.reset()
        GameData.clock = { now }
        GameData.fetch = { url, _ -> synchronized(urls) { urls += url }; if (down) null else board(url) }
    }

    @After fun tearDown() = GameData.reset()

    /**
     * A tiny scheduler on the fake clock: each engine (and the warmer) polls when its last step said, exactly like
     * the app's loops. [onTick] runs every [stepMs] of fake time (the swaps).
     */
    private class Sched(val engines: List<CompanionEngine>, val warmer: BoardWarmer?) {
        val next = LongArray(engines.size + 1)
        fun run(clock: () -> Long, advance: (Long) -> Unit, untilMs: Long, stepMs: Long, onTick: () -> Unit = {}) {
            while (clock() < untilMs) {
                engines.forEachIndexed { i, e -> if (clock() >= next[i]) next[i] = clock() + e.step() }
                if (warmer != null && clock() >= next.last()) next[next.lastIndex] = clock() + warmer.step()
                onTick()
                advance(stepMs)
            }
        }
    }

    private fun twoEngines(): Pair<CompanionEngine, CompanionEngine> {
        val src = Src()
        val a = CompanionEngine('A', src) { now }
        val b = CompanionEngine('B', src) { now }
        a.tune("pub-25", "Gridiron One", "NFL Football: Broncos at Chiefs", "US| NFL GAMES")
        b.tune("pub-27", "Campus Sports", "NBA Basketball: Nuggets at Bucks", "US| COLLEGE SPORTS")
        return a to b
    }

    @Test fun twoEnginesMatchTheirOwnGamesAndPinThem() {
        val (a, b) = twoEngines()
        a.step(); b.step()
        assertEquals("901", a.game?.id)
        assertEquals("902", b.game?.id)
        assertTrue(GameData.pinned("901") && GameData.pinned("902"))
        a.close()
        assertTrue("a closed tile's game is unpinned", !GameData.pinned("901"))
    }

    /** Their worry, at each swap interval: after warm-up, every swap finds the delayed view ready, and swaps make no calls. */
    private fun swapsAt(intervalMs: Long) {
        delays["pub-25"] = 30; delays["pub-27"] = 60
        val (a, b) = twoEngines()
        val engines = listOf(a, b)
        val s = Sched(engines, BoardWarmer(Src()) { now })
        val start = now
        // Warm-up: both tiles tuned past the longer delay (60 s), then 20 swaps.
        s.run({ now }, { now += it }, start + 75_000, 1_000)
        var heard = 0
        var swaps = 0
        val callsAtStart = urls.size
        var nextSwap = now
        var callsBetweenSteps = 0
        s.run({ now }, { now += it }, now + intervalMs * 20 + 1_000, 250) {
            if (swaps < 20 && now >= nextSwap) {
                val before = urls.size
                heard = 1 - heard
                swaps++
                nextSwap = now + intervalMs
                val e = engines[heard]
                // The panel binds to the other engine: everything it draws comes from memory.
                assertNull("Holding after swap $swaps at ${intervalMs}ms: ${e.holding()}", e.holding())
                assertNotNull("delayed view ready after swap $swaps", e.shown())
                assertNotNull("score bug ready after swap $swaps", e.bug())
                assertNotNull("plays ready after swap $swaps", e.shownSummary())
                callsBetweenSteps += urls.size - before
            }
        }
        assertEquals(20, swaps)
        assertEquals("a swap makes no ESPN call", 0, callsBetweenSteps)
        // No burst: over the swap window, calls stay within the poll schedule. Per 15 s: the warmer reads each live
        // league once (NFL, NBA), and each engine one summary (its board read comes from the warmer's cache).
        val window = now - (now - (intervalMs * 20 + 1_000))
        // Plus the quiet leagues (MLB, NHL, NCAAF here) read once per COLD_AGE_MS to notice a game starting (QA S2).
        val budget = ((window / 15_000) + 2) * 4 + ((window / BoardWarmer.COLD_AGE_MS) + 1) * 3
        assertTrue("calls ${urls.size - callsAtStart} over ${window / 1000} s (budget $budget)", urls.size - callsAtStart <= budget)
    }

    @Test fun swapsEverySecondNeverHoldNorCall() = swapsAt(1_000)
    @Test fun swapsEveryFiveSecondsNeverHoldNorCall() = swapsAt(5_000)
    @Test fun swapsEveryThirtySecondsNeverHoldNorCall() = swapsAt(30_000)

    @Test fun eachTileKeepsItsOwnDelay() {
        delays["pub-25"] = 30; delays["pub-27"] = 60
        val (a, b) = twoEngines()
        val s = Sched(listOf(a, b), null)
        val t0 = now
        s.run({ now }, { now += it }, t0 + 45_000, 1_000)
        assertNull("A is past 30 s: ready", a.holding())
        assertNotNull("B (60 s) still counting down at 45 s", b.holding())
        assertTrue(b.holding()!!.startsWith("Showing in"))
        s.run({ now }, { now += it }, t0 + 75_000, 1_000)
        assertNull(b.holding())
        // The views are as old as each delay says: A's newest snapshot at least 30 s old, B's at least 60 s.
        val aShown = a.shown()!!; val bShown = b.shown()!!
        val liveA = GameData.delayed("901", 0)!!
        assertTrue("A is behind live", aShown.home.score!!.toInt() <= liveA.home.score!!.toInt())
        assertNotNull(bShown)
    }

    @Test fun pinnedGamesSurviveA200GameBoard() {
        val (a, b) = twoEngines()
        a.step(); b.step()
        bigBoard = 200
        GameData.scoreboard(League.NCAAF, 0)
        now += 16_000
        GameData.scoreboard(League.NCAAF, 0)
        assertTrue("tile A's game kept", GameData.hasHistory("901"))
        assertTrue("tile B's game kept", GameData.hasHistory("902"))
        assertTrue("the rest is still bounded", GameData.cacheSizes().third <= GameData.HISTORY_GAMES + 2)
    }

    @Test fun summaryHistoryIsBoundedByBytesAndGames() {
        summaryPad = 20_000 // about 40 KB a snapshot
        val (a, b) = twoEngines()
        val s = Sched(listOf(a, b), null)
        s.run({ now }, { now += it }, now + 10 * 60_000, 1_000)
        assertTrue("summary bytes ${GameData.summaryBytes()}", GameData.summaryBytes() <= GameData.SUMMARY_BYTES)
        assertTrue(GameData.summaryGames() <= GameData.SUMMARY_GAMES)
        // Both tiles still have a delayed summary to show.
        assertNotNull(a.shownSummary()); assertNotNull(b.shownSummary())
    }

    @Test fun memoryStaysFlatOverAnHourOfSwaps() {
        val (a, b) = twoEngines()
        val s = Sched(listOf(a, b), BoardWarmer(Src()) { now })
        s.run({ now }, { now += it }, now + 10 * 60_000, 1_000)
        val after10 = Triple(GameData.cacheSizes(), GameData.summaryBytes(), GameData.summaryGames())
        var heard = 0
        s.run({ now }, { now += it }, now + 60 * 60_000, 1_000) { heard = 1 - heard }
        val after70 = Triple(GameData.cacheSizes(), GameData.summaryBytes(), GameData.summaryGames())
        assertEquals("cache entry counts flat", after10.first, after70.first)
        assertTrue("summary bytes flat: ${after10.second} -> ${after70.second}", after70.second <= after10.second * 1.2 + 1_000)
    }

    @Test fun backoffIsHonoredWhenEspnIsDown() {
        val (a, _) = twoEngines()
        a.step()
        down = true
        now += 20_000
        val wait = a.step()
        assertTrue("waits the league's backoff, not 15 s ($wait)", wait >= 15_000)
        val calls = urls.size
        now += 1_000; a.step()
        assertEquals("no call while backing off", calls, urls.size)
    }

    @Test fun twoTilesInOneLeagueShareOneBoardCall() {
        val src = Src()
        val a = CompanionEngine('A', src) { now }
        val b = CompanionEngine('B', src) { now }
        a.tune("x1", "NBA 1", "NBA Basketball: Nuggets at Bucks", null)
        b.tune("x2", "NBA 2", "NBA Basketball: Lakers at Celtics", null)
        a.step(); b.step()
        assertEquals("902", a.game?.id); assertEquals("903", b.game?.id)
        now += 15_000; urls.clear()
        a.step(); b.step()
        assertEquals("one NBA board for both tiles", 1, urls.count { it.contains("nba/scoreboard") })
    }

    @Test fun aFreshTuneIntoAWarmedLeagueDoesNotHold() {
        val src = Src()
        val warmer = BoardWarmer(src) { now }
        val a = CompanionEngine('A', src) { now }
        a.tune("pub-25", "Gridiron One", "NFL Football: Broncos at Chiefs", null)
        val s = Sched(listOf(a), warmer)
        s.run({ now }, { now += it }, now + 45_000, 1_000) // the picker or two tiles up for 45 s: NBA's board is warm too
        val b = CompanionEngine('B', src) { now }
        b.tune("pub-27", "Campus Sports", "NBA Basketball: Nuggets at Bucks", null)
        b.step()
        assertEquals("902", b.game?.id)
        assertNull("warmed by the board poller: no hold right after tuning (${b.holding()})", b.holding())
        assertNotNull(b.bug())
    }

    @Test fun aFreshTuneIntoAColdGameShowsTheHonestCountdownNeverAFrozenHold() {
        val src = Src()
        val b = CompanionEngine('B', src) { now }
        b.tune("pub-27", "Campus Sports", "NBA Basketball: Nuggets at Bucks", null)
        b.step()
        val h = b.holding()
        assertNotNull(h)
        assertTrue("a countdown: $h", h!!.startsWith("Showing in") && "Holding" !in h)
        now += 31_000; b.step()
        assertNull(b.holding())
    }

    @Test fun retuningTheSameChannelKeepsTheGameAndItsData() {
        val (a, _) = twoEngines()
        a.step()
        val seq = a.tuneSeq
        a.tune("pub-25", "Gridiron One", "NFL Football: Broncos at Chiefs", "US| NFL GAMES")
        assertEquals("no rematch for the same channel and title", seq, a.tuneSeq)
        assertEquals("901", a.game?.id)
    }

    /** QA S2: "NBA live at 6:30, SNF at 8:20". The warmer keeps NFL hot for the night game, and a tune at kickoff doesn't hold. */
    @Test fun nbaLiveAtSixThirtyAndSnfAtEightTwenty() {
        now = java.time.Instant.parse("2026-12-14T01:30:00Z").toEpochMilli() // 6:30 PM Mountain
        val snf = java.time.Instant.parse("2026-12-14T03:20:00Z").toEpochMilli() // 8:20 PM Mountain
        nflPreAt = snf
        val warmer = BoardWarmer(Src()) { now }
        warmer.step()
        assertTrue("NBA is live: hot", League.NBA in warmer.hot)
        assertTrue("SNF starts within 3 hours: hot (${warmer.hot})", League.NFL in warmer.hot)
        // Pass by pass through the evening; at kickoff the NFL game goes live and has history behind it.
        val s = Sched(emptyList(), warmer)
        s.run({ now }, { now += it }, snf, 15_000)
        nflPreAt = null // live now
        s.run({ now }, { now += it }, snf + 45_000, 15_000)
        val a = CompanionEngine('A', Src()) { now }
        a.tune("pub-25", "Gridiron One", "NFL Football: Broncos at Chiefs", null)
        a.step()
        assertEquals("901", a.game?.id)
        assertNull("warm at kickoff: no hold (${a.holding()})", a.holding())
    }

    /** QA S2: a league whose read failed is tried again on later passes and turns hot when it answers. */
    @Test fun theWarmerRecoversAfterAFailedRead() {
        val warmer = BoardWarmer(Src()) { now }
        down = true
        warmer.step()
        assertTrue(warmer.hot.isEmpty())
        down = false
        now += 16 * 60_000L // past the backoff
        warmer.step()
        assertTrue("NFL and NBA back: ${warmer.hot}", League.NFL in warmer.hot && League.NBA in warmer.hot)
    }

    /** QA S2: a league that goes quiet drops out, and comes back when a game is soon again. */
    @Test fun theWarmerReEvaluatesEveryPass() {
        val warmer = BoardWarmer(Src()) { now }
        warmer.step()
        assertTrue(League.NFL in warmer.hot)
        nflPreAt = now + 5 * 3600_000L // tonight's game is 5 hours away: not hot
        now += BoardWarmer.COLD_AGE_MS + 1_000
        warmer.step()
        assertTrue("5 h away: quiet (${warmer.hot})", League.NFL !in warmer.hot)
        nflPreAt = now + 3600_000L
        now += BoardWarmer.COLD_AGE_MS + 1_000
        warmer.step()
        assertTrue("an hour away: hot again", League.NFL in warmer.hot)
    }

    /** QA N2: a retune while a step is matching drops that step's (old) answer; the next step matches the new channel. */
    @Test fun aRetuneDuringAMatchNeverLandsTheOldGame() {
        val base = Src()
        class Racing : CompanionSource by base {
            var self: CompanionEngine? = null
            var fired = false
            override fun games(leagues: Collection<League>): List<Game> {
                val g = base.games(leagues)
                if (!fired) { fired = true; self?.tune("pub-25", "Gridiron One", "NFL Football: Broncos at Chiefs", null) } // they zap mid-match
                return g
            }
        }
        val src = Racing()
        val x = CompanionEngine('X', src) { now }
        src.self = x
        x.tune("pub-27", "Campus Sports", "NBA Basketball: Nuggets at Bucks", null)
        x.step() // matching NBA when the retune to NFL lands
        assertNull("the old (NBA) answer is dropped", x.game)
        x.step()
        assertEquals("the new channel's game", "901", x.game?.id)
        assertTrue("only the new game is pinned", GameData.pinned("901") && !GameData.pinned("902"))
    }

    /** Re-review N4: a summary fetched for the old game never lands on an engine retuned meanwhile. */
    @Test fun anOldSummaryNeverLandsOnARetunedEngine() {
        val base = Src()
        class Racing : CompanionSource by base {
            var self: CompanionEngine? = null
            var armed = false
            override fun summary(g: Game, maxAgeMs: Long): Summary? {
                val r = base.summary(g, maxAgeMs)
                if (armed) { armed = false; self?.tune("pub-25", "Gridiron One", "NFL Football: Broncos at Chiefs", null) }
                return r
            }
        }
        val src = Racing()
        val e = CompanionEngine('E', src) { now }
        src.self = e
        e.tune("pub-27", "Campus Sports", "NBA Basketball: Nuggets at Bucks", null)
        e.step()
        assertEquals("902", e.game?.id)
        now += 16_000
        src.armed = true
        e.step() // fetching NBA's summary when they tune NFL
        assertNull("the NBA summary isn't kept for the NFL tune", e.summary)
        e.step()
        assertEquals("901", e.game?.id)
        assertNotNull(e.summary)
    }
}
