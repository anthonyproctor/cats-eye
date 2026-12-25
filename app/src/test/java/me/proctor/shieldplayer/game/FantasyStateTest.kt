package me.proctor.shieldplayer.game

import me.proctor.shieldplayer.game.FantasyParseTest.Companion.bye
import me.proctor.shieldplayer.game.FantasyParseTest.Companion.live
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** 1.34: what the tile, the top panel and the page say in each state, and what OK does (spec "1.34"). */
class FantasyStateTest {
    private val up: (FGame) -> LiveLink.Phase = { LiveLink.Phase.UPCOMING }
    private val fin: (FGame) -> LiveLink.Phase = { LiveLink.Phase.FINAL }
    /** The Sunday 11 AM games are on (the golden's mid-game moment); Thursday's are over; the rest to come. */
    private val mid: (FGame) -> LiveLink.Phase = { g -> when { g.final -> LiveLink.Phase.FINAL; g.kickoffMs == 1797184800000L -> LiveLink.Phase.LIVE; else -> LiveLink.Phase.UPCOMING } }

    private fun team(abbr: String, score: String?) = GameTeam(abbr, abbr, abbr, abbr, "", score, null, null)
    private fun board(state: String, away: Pair<String, String?>, home: Pair<String, String?>, period: Int? = 2, clock: String? = "7:12") =
        Game("401873112", League.NFL, 0L, "", "", state, "$clock - 2nd", clock, period, team(home.first, home.second), team(away.first, away.second), null, null, null, null, null)

    @Test fun tableRowsPairSlotsThenBench() {
        val rows = FantasyView.rows(live())
        assertEquals(listOf("QB", "RB", "RB", "WR", "WR", "TE", "FLEX", "D/ST", "K"), rows.filter { !it.bench }.map { it.chip })
        val bench = rows.filter { it.bench }
        assertEquals(6, bench.size) // your 5 bench against their 5 bench and an IR
        assertEquals("BN", bench.first().chip)
        assertNull(bench.last().mine); assertEquals("IR", bench.last().chip); assertEquals("IR", bench.last().theirs!!.slot)
        // A bye: their lineup only.
        assertTrue(FantasyView.rows(bye()).all { it.theirs == null })
    }

    @Test fun tileBeforeDuringAndAfterGames() {
        val l = live()
        val during = FantasyView.tile(l, mid)
        assertEquals("Sample Twelve", during.title); assertEquals("54.9 to 61.5", during.line); assertTrue(during.live); assertFalse(during.dim); assertEquals("Fantasy", during.under)
        assertEquals("Final · 54.9 to 61.5", FantasyView.tile(l, fin).line)
        val zero = l.copy(me = l.me!!.copy(score = 0.0), opp = l.opp!!.copy(score = null))
        assertEquals("Week 14 · vs Sample Three", FantasyView.tile(zero, up).line)
        // Scores but nothing on right now (between windows): the score, no LIVE tag.
        val between = FantasyView.tile(l, up)
        assertEquals("54.9 to 61.5", between.line); assertFalse(between.live)
    }

    @Test fun tileByeNoMatchupStaleAndAuth() {
        assertEquals("Bye week · Semifinal next", FantasyView.tile(bye(), up).line)
        assertFalse(FantasyView.tile(bye(), mid).live)
        assertEquals("No game this week", FantasyView.tile(live().copy(weekKind = "none", opp = null), up).line)
        val auth = FantasyView.tile(live().copy(error = "auth", stale = true), mid)
        assertTrue(auth.dim); assertEquals("ESPN login needed", auth.under); assertEquals("54.9 to 61.5", auth.line)
        val stale = FantasyView.tile(live().copy(stale = true), mid)
        assertTrue(stale.dim); assertEquals("Not updating", stale.under)
        val empty = FantasyView.tile(FantasyParse.league(mapOf("v" to 1, "error" to "auth"))!!, up)
        assertEquals("Fantasy", empty.title); assertEquals("ESPN login needed", empty.line)
    }

    @Test fun neverBlankOffSeasonAndNoGame() {
        val off = live().copy(weekKind = "off", round = "Off-season", opp = null, oppLineup = emptyList())
        assertEquals("Season over", FantasyView.tile(off, up).line); assertFalse(FantasyView.tile(off, up).live)
        assertEquals("Season over. Final standings are on the page.", FantasyView.panel(off, null).third)
        val none = live().copy(weekKind = "none", opp = null, oppLineup = emptyList())
        assertEquals("No game this week", FantasyView.tile(none, mid).line)
        assertEquals("No game this week", FantasyView.panel(none, null).third)
        // No team at all yet: still words, never an empty tile.
        fun bare(kind: String?) = FantasyParse.league(mapOf("v" to 1, "error" to null, "week_kind" to kind))!!
        assertEquals("Season over", FantasyView.tile(bare("off"), up).line)
        assertEquals("No game this week", FantasyView.tile(bare("none"), up).line)
        assertEquals("No scores yet", FantasyView.tile(bare("regular"), up).line)
        for (k in listOf("regular", "playoff", "bye", "none", "off")) assertTrue(FantasyView.tile(bare(k), up).line.isNotBlank())
        // Every demo state, the way the TV reads it, has words on the tile.
        for (m in listOf(null, "bye", "auth", "stale", "off", "noweek")) {
            val l = FantasyParse.fromFeed(me.proctor.shieldplayer.DemoFantasy.answer(m))!!
            assertTrue("demo $m", FantasyView.tile(l, mid).line.isNotBlank())
        }
        // 1.40: the demo "off" is the championship decided, with their final place.
        assertEquals("Season over · 2nd", FantasyView.tile(FantasyParse.fromFeed(me.proctor.shieldplayer.DemoFantasy.answer("off"))!!, up).line)
        assertEquals("No game this week", FantasyView.tile(FantasyParse.fromFeed(me.proctor.shieldplayer.DemoFantasy.answer("noweek"))!!, up).line)
    }

    @Test fun settingsLineSaysOutageNotNotSetUp() {
        // Review N7: the hub not answering is an outage, not "not set up".
        assertEquals("Fantasy football: can't reach the hub right now.", FantasyView.settingsLine(null, hub = true, hubDown = true))
        assertEquals("Fantasy football: can't reach the hub right now.", FantasyView.settingsLine(live(), hub = true, hubDown = true))
        assertNull(FantasyView.settingsLine(null, hub = false, hubDown = true))
    }

    @Test fun staleOrAuthTileHasNoLiveTag() {
        // Review D2: the last data is not now.
        assertFalse(FantasyView.tile(live().copy(error = "auth", stale = true), mid).live)
        assertFalse(FantasyView.tile(live().copy(stale = true), mid).live)
        assertEquals("54.9 to 61.5", FantasyView.tile(live().copy(stale = true), mid).line)
        assertTrue(FantasyView.tile(live(), mid).live)
    }

    @Test fun settingsLineOnlyWithAHub() {
        assertNull(FantasyView.settingsLine(null, hub = false))
        assertNull(FantasyView.settingsLine(live(), hub = false))
        assertTrue(FantasyView.settingsLine(null, hub = true)!!.startsWith("Fantasy football: not set up."))
        assertTrue(FantasyView.settingsLine(null, hub = true)!!.contains("catseye-feeds"))
        assertEquals("Fantasy football: needs a fresh ESPN login on the hub.", FantasyView.settingsLine(live().copy(error = "auth"), hub = true))
        assertTrue(FantasyView.settingsLine(live(), hub = true)!!.startsWith("Fantasy football: on."))
    }

    @Test fun panelAndBanner() {
        val l = live()
        assertEquals(Triple("FANTASY", "Sample Twelve vs Sample Three", "Projected 120.7 to 109.3 · 56% to win"), FantasyView.panel(l, "4:12 PM"))
        assertEquals("Needs a fresh ESPN login on the hub", FantasyView.panel(l.copy(error = "auth"), "4:12 PM").third)
        assertEquals("Couldn't update, last updated 4:12 PM", FantasyView.panel(l.copy(stale = true), "4:12 PM").third)
        assertEquals(Triple("FANTASY", "Sample Twelve, bye week", "Next: Semifinal"), FantasyView.panel(bye(), null))
        assertNull(FantasyView.banner(l))
        assertEquals("Needs a fresh ESPN login on the hub. Showing the last scores.", FantasyView.banner(l.copy(error = "auth", stale = true)))
        assertEquals("Not updating. Showing the last scores.", FantasyView.banner(l.copy(stale = true)))
    }

    @Test fun gameStateLines() {
        val l = live()
        val z = ZoneId.of("America/Denver")
        val flex = l.lineup.first { it.slot == "FLEX" } // NYJ, home to DEN
        val g = l.gameFor(flex)!!
        assertEquals("Q2 7:12 · NYJ 3-7", FantasyView.gameState(flex, g, LiveLink.Phase.LIVE, board("in", "DEN" to "7", "NYJ" to "3"), 0L, z, false))
        assertEquals("Live now", FantasyView.gameState(flex, g, LiveLink.Phase.LIVE, null, 0L, z, false))
        assertEquals("Final · W 24-17", FantasyView.gameState(flex, g, LiveLink.Phase.FINAL, board("post", "DEN" to "17", "NYJ" to "24"), 0L, z, false))
        assertEquals("Final · L 17-24", FantasyView.gameState(flex, g, LiveLink.Phase.FINAL, board("post", "DEN" to "24", "NYJ" to "17"), 0L, z, false))
        assertEquals("Final", FantasyView.gameState(flex, g, LiveLink.Phase.FINAL, null, 0L, z, false))
        val ir = l.oppLineup.first { it.slot == "IR" }
        assertEquals("Bye", FantasyView.gameState(ir, l.gameFor(ir), null, null, 0L, z, false))
        // Upcoming: the day and time, short ("Sun 11:00 AM"), never "Tomorrow".
        assertEquals("Sun 11:00 AM", FantasyView.gameState(flex, g, LiveLink.Phase.UPCOMING, null, g.kickoffMs - 20 * 3600_000L, z, false))
        assertEquals("Sun 11:00", FantasyView.gameState(flex, g, LiveLink.Phase.UPCOMING, null, 0L, z, true))
        // The meta line: while live, the game alone (the score names the team, the chip the position).
        assertEquals("RB · NYJ · Sun 11:00 AM", FantasyView.meta(flex, "Sun 11:00 AM", false))
        assertEquals("Q2 7:12 · NYJ 3-7", FantasyView.meta(flex, "Q2 7:12 · NYJ 3-7", true))
        // Review D5: beside the LIVE tag, never "Live now" or the position again: just their team.
        assertEquals("NYJ", FantasyView.meta(flex, "Live now", true))
        // Review D2: stale or auth, the past tense.
        // Re-review N7: ESPN's live board is current even when the fantasy data isn't: no "Last seen".
        assertEquals("Q2 7:12 · NYJ 3-7", FantasyView.meta(flex, "Q2 7:12 · NYJ 3-7", true, frozen = true))
        assertEquals("NYJ", FantasyView.meta(flex, "Live now", true, frozen = true))
        assertEquals("RB · NYJ · Sun 11:00 AM", FantasyView.meta(flex, "Sun 11:00 AM", false, frozen = true))
        // Review D10: before their game, "-" and never 0.0; once it's on, the real 0.0.
        val zero = flex.copy(actual = 0.0)
        assertEquals("-", FantasyView.points(zero, LiveLink.Phase.UPCOMING))
        assertEquals("-", FantasyView.points(zero.copy(actual = null), LiveLink.Phase.UPCOMING))
        assertEquals("0.0", FantasyView.points(zero, LiveLink.Phase.LIVE))
        assertEquals("14.4", FantasyView.points(flex, LiveLink.Phase.LIVE))
    }

    @Test fun okTunesOnlyLiveGamesOnceEachInLineupOrder() {
        val l = live()
        val got = FantasyView.tuneList(l, mid) { it.eventId }
        val liveEvents = (l.lineup + l.oppLineup).filter { it.starter }.mapNotNull { l.gameFor(it) }.filter { mid(it) == LiveLink.Phase.LIVE }.map { it.eventId }.distinct()
        assertEquals(liveEvents, got)
        assertEquals(got.distinct(), got)
        assertTrue(got.isNotEmpty())
        // Bench players' games don't join the list (Cleveland is only on the opponent's bench).
        val cle = l.games.first { it.proTeam == "CLE" }.eventId
        assertFalse(cle in FantasyView.tuneList(l, { LiveLink.Phase.LIVE }) { it.eventId })
        // A game not on their channels has no card and is skipped.
        assertTrue(FantasyView.tuneList(l, mid) { null as String? }.isEmpty())
        assertTrue(FantasyView.tuneList(l, up) { it.eventId }.isEmpty())
        // The OK action for each phase is 1.31's.
        assertEquals(LiveLink.Action.TUNE, LiveLink.action(LiveLink.Phase.LIVE, true))
        assertEquals(LiveLink.Action.NOT_ON_CHANNELS, LiveLink.action(LiveLink.Phase.LIVE, false))
        assertEquals(LiveLink.Action.REMIND, LiveLink.action(LiveLink.Phase.UPCOMING, false))
        assertEquals(LiveLink.Action.NOTHING, LiveLink.action(LiveLink.Phase.FINAL, true))
    }

    @Test fun phaseFromTheScoreboardCopyWithoutItAndFinal() {
        val l = live()
        val g = l.games.first { it.proTeam == "NYJ" }
        val f = g.fixture()
        assertEquals("football/nfl:401873112", f.key); assertEquals("DEN at NYJ", g.title)
        assertEquals(LiveLink.Phase.UPCOMING, LiveLink.phase(f, g.kickoffMs - 60_000L))
        assertEquals(LiveLink.Phase.LIVE, LiveLink.phase(f, g.kickoffMs + 60_000L))
        assertEquals(LiveLink.Phase.UPCOMING, LiveLink.phase(f, g.kickoffMs + 60_000L, board("pre", "DEN" to null, "NYJ" to null))) // a late start
        assertEquals(LiveLink.Phase.FINAL, LiveLink.phase(f, g.kickoffMs + 60_000L, board("post", "DEN" to "1", "NYJ" to "2")))
        val thu = l.games.first { it.final }
        assertEquals(LiveLink.Phase.FINAL, LiveLink.phase(thu.fixture(), thu.kickoffMs + 60_000L))
        // The reminder's title reads back to the same game for Tune in.
        val r = me.proctor.shieldplayer.Reminder("game:" + f.key, "", g.title, g.kickoffMs / 1000, g.kickoffMs / 1000 + 3 * 3600, game = "nfl")
        assertEquals("401873112", me.proctor.shieldplayer.GameReminders.fixture(r)!!.id)
    }

    @Test fun lastAnswerKeptDimmedFifteenMinutesThenGone() {
        val l = live()
        val ok = FantasyFeed.Outcome.OK; val down = FantasyFeed.Outcome.DOWN; val no = FantasyFeed.Outcome.REFUSED
        assertEquals(l to 1000L, FantasyFeed.next(null, l, ok, 1000L))
        // Off-season is kept (the tile says "Season over"), never dropped.
        assertEquals("off", FantasyFeed.next(l to 0L, l.copy(weekKind = "off"), ok, 1000L)!!.first.weekKind)
        val kept = FantasyFeed.next(l to 0L, null, down, FantasyFeed.KEEP_MS - 1)!!
        assertTrue(kept.first.stale); assertEquals(0L, kept.second)
        assertNull(FantasyFeed.next(l to 0L, null, down, FantasyFeed.KEEP_MS))
        assertNull(FantasyFeed.next(null, null, down, 0L))
        // Review N1: the hub saying no (403, 404, no hub) drops the tile at once, even a minute after a good answer.
        assertNull(FantasyFeed.next(l to 0L, null, no, 60_000L))
        // An answer with no league (an older hub) is no tile either.
        assertNull(FantasyFeed.next(l to 0L, null, ok, 60_000L))
    }

    @Test fun onlyASignedNoMeansNoTile() {
        // Re-review N4: a signed 403 or 404 is the hub saying no; an unsigned 429, a 401 replay or a 5xx is the hub down.
        assertEquals(FantasyFeed.Outcome.REFUSED, FantasyFeed.refusal(403, signed = true))
        assertEquals(FantasyFeed.Outcome.REFUSED, FantasyFeed.refusal(404, signed = true))
        assertEquals(FantasyFeed.Outcome.DOWN, FantasyFeed.refusal(403, signed = false))
        assertEquals(FantasyFeed.Outcome.DOWN, FantasyFeed.refusal(429, signed = false))
        assertEquals(FantasyFeed.Outcome.DOWN, FantasyFeed.refusal(401, signed = false))
        assertEquals(FantasyFeed.Outcome.DOWN, FantasyFeed.refusal(503, signed = true))
        // and DOWN keeps the dimmed tile
        assertTrue(FantasyFeed.next(live() to 0L, null, FantasyFeed.refusal(429, false), 60_000L)!!.first.stale)
    }

    @Test fun backoffWhileTheHubIsDown() {
        // Review N2 (periodic-work rule 5): 30 s doubling to a 10 minute cap; nothing after a good answer.
        assertEquals(listOf(0L, 30_000L, 60_000L, 120_000L, 240_000L, 480_000L, 600_000L, 600_000L),
            listOf(0, 1, 2, 3, 4, 5, 6, 40).map { FantasyFeed.backoffMs(it) })
    }

    @Test fun seasonOverSaysWhereHeFinished() {
        assertEquals("Regular season 1st · 11-2", FantasyView.finished(live()))
        val l = live()
        assertEquals("Regular season 2nd · 11-2", FantasyView.finished(l.copy(standings = listOf(l.standings[1], l.standings[0]))))
        assertNull(FantasyView.finished(l.copy(standings = emptyList())))
    }

    @Test fun injuryTags() {
        fun s(inj: String?, slot: String = "WR") = FSlot(slot, 1, "A B", "WR", "DEN", null, null, inj, null)
        assertEquals("Q", FantasyView.injuryTag(s("QUESTIONABLE"))); assertEquals("O", FantasyView.injuryTag(s("OUT"))); assertEquals("D", FantasyView.injuryTag(s("DOUBTFUL")))
        assertEquals("IR", FantasyView.injuryTag(s(null, "IR"))); assertNull(FantasyView.injuryTag(s(null)))
        assertEquals("-", FantasyView.pts(null)); assertEquals("0.0", FantasyView.pts(0.0))
    }

    @Test fun demoAnswerIsMadeUpAndMidGame() {
        val a = me.proctor.shieldplayer.DemoFantasy.answer(null)!!
        val l = FantasyParse.fromFeed(a)!!
        assertTrue(l.games.any { it.eventId == "900001" && it.proTeam == "KC" })
        assertTrue(l.lineup.filterNot { it.dst }.all { it.name.startsWith("Sample Player") })
        assertTrue(FantasyParse.fromFeed(me.proctor.shieldplayer.DemoFantasy.answer("auth"))!!.auth)
        assertTrue(FantasyParse.fromFeed(me.proctor.shieldplayer.DemoFantasy.answer("bye"))!!.bye)
        assertNull(me.proctor.shieldplayer.DemoFantasy.answer("none"))
    }
}
