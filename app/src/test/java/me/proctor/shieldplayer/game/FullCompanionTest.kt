package me.proctor.shieldplayer.game

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * stadium: Game Companion Full (docs/design/spec.md "stadium"). Fixtures in test/resources/stadium are made up (no real
 * players, ids or numbers) in the shape of ESPN's summary answer.
 */
class FullCompanionTest {
    @After fun reset() = GameData.reset()

    private fun fixture(n: String) = javaClass.getResource("/stadium/summary_$n.json")!!.readText()
    private fun parse(n: String, league: League, away: String, home: String) =
        EspnScores.parseSummary(fixture(n), away, home, league)!!.full!!
    private fun team(abbr: String, score: String? = null) = GameTeam(abbr, abbr, abbr, abbr, abbr, score, null, null)
    private fun game(league: League, away: String, home: String, state: String = "in", detail: String = "7:41 - 3rd") =
        Game("900001", league, null, "", "", state, detail, "7:41", 3, team(home), team(away), null, null, null, null, null)

    @Test fun nflSections() {
        val f = parse("nfl", League.NFL, "DEN", "KC")
        assertEquals(5, f.awayLeaders.size); assertEquals(5, f.homeLeaders.size)
        val qb = f.awayLeaders.first()
        assertEquals("J. Doe", qb.name); assertEquals("QB", qb.position); assertEquals("162 YDS", qb.stat)
        assertEquals("162 YDS · 14/22, 1 TD", qb.statLine)
        assertEquals("https://a.espncdn.com/combiner/i?img=/i/headshots/nfl/players/full/9000001.png&w=96&h=70", qb.headshot)
        assertEquals("W. Kerr", f.homeLeaders.first().name)
        assertEquals(listOf("Total yards", "Passing yards", "Rushing yards", "3rd down", "Turnovers", "Possession"), f.dominance.map { it.label })
        val third = f.dominance.first { it.label == "3rd down" }
        assertEquals("3-9", third.away); assertEquals("5-10", third.home)
        assertEquals((1f / 3f) / (1f / 3f + 0.5f), third.awayShare, 0.001f)
        val top = f.dominance.first { it.label == "Possession" }
        assertEquals(17 * 60 + 2f, top.awayNum, 0.1f)
        assertEquals(listOf("7", "3", "0"), f.awayLine); assertEquals(listOf("3", "7", "7"), f.homeLine)
        assertTrue("win probability thinned to <= 64 (${f.winProb.size})", f.winProb.size in 2..FullParse.WP_POINTS)
        assertEquals(5, f.scoring.size)
        assertEquals("DEN", f.scoring.first().team)
        assertEquals((15 * 60 - 9 * 60 - 4f) / (15 * 60) / 4, f.scoring.first().x!!, 0.0001f)
        assertEquals(10, f.drives.size)
        assertTrue(f.drives.all { it.x1 >= it.x0 })
        assertEquals(true, f.redZone)
        assertNotNull("Broncos orange is bright enough", f.awayColor)
        assertEquals(4, f.regulation)
    }

    @Test fun nbaUsesPointsReboundsAssists() {
        val f = parse("nba", League.NBA, "DEN", "LAL")
        assertEquals(listOf("31 PTS", "9 AST", "13 REB"), f.awayLeaders.map { it.stat })
        assertEquals(listOf("FG %", "3PT %", "Rebounds", "Assists", "Turnovers", "Paint points"), f.dominance.map { it.label })
        assertEquals("scoring plays come from plays[] by scoringPlay", 100, f.scoring.size)
        assertEquals("teams from the header's ids", setOf("DEN", "LAL"), f.scoring.mapNotNull { it.team }.toSet())
        assertEquals(FullParse.WP_POINTS, f.winProb.size)
        assertTrue(f.drives.isEmpty())
        assertNull(f.redZone)
        assertEquals(0xFFFEC524, f.awayColor)
    }

    @Test fun nhlUsesGoalsShotsSaves() {
        val f = parse("nhl", League.NHL, "COL", "DAL")
        assertEquals(listOf("1 G", "2 A", "2 PTS", "18 SV"), f.awayLeaders.map { it.stat })
        assertEquals("the goalie with the most saves", "G. Hale", f.homeLeaders.last().name)
        val d = f.dominance.associateBy { it.label }
        assertEquals("24", d["Shots"]!!.away)
        assertEquals("COL saves = DAL shots 19 - DAL goals 1", "18", d["Saves"]!!.away)
        assertEquals("DAL saves = COL shots 24 - COL goals 2", "22", d["Saves"]!!.home)
        assertEquals("1/3", d["Power play"]!!.away)
        assertTrue("no win probability for hockey: the block hides", f.winProb.isEmpty())
        assertEquals(3, f.regulation)
        assertEquals(3, f.scoring.size)
    }

    @Test fun missingSectionsAreEmptyNotErrors() {
        val f = EspnScores.parseSummary("""{"boxscore":{}}""", "DEN", "KC", League.NFL)!!.full!!
        assertTrue(f.awayLeaders.isEmpty() && f.homeLeaders.isEmpty() && f.dominance.isEmpty() && f.scoring.isEmpty() && f.winProb.isEmpty() && f.drives.isEmpty())
        assertTrue(f.awayLine.isEmpty())
        // One side's box score missing: no half-filled bars.
        val oneSide = """{"boxscore":{"teams":[{"team":{"abbreviation":"DEN"},"statistics":[{"name":"totalYards","displayValue":"200"}]}]}}"""
        assertTrue(EspnScores.parseSummary(oneSide, "DEN", "KC", League.NFL)!!.full!!.dominance.isEmpty())
        // Wrong types everywhere: still nothing, never a crash.
        val junk = """{"leaders":"x","winprobability":[1,"a",{"homeWinPercentage":"y"}],"scoringPlays":{"a":1},"drives":[],"header":7,"situation":{"isRedZone":"yes"}}"""
        val j = EspnScores.parseSummary(junk, "DEN", "KC", League.NFL)!!.full!!
        assertTrue(j.winProb.isEmpty() && j.scoring.isEmpty()); assertNull(j.redZone)
        // Compact's parse is unchanged without a league.
        assertNull(EspnScores.parseSummary(fixture("nfl"), "DEN", "KC")!!.full)
    }

    @Test fun headshotsOnlyFromEspnCdn() {
        assertNull(FullParse.headshot("http://a.espncdn.com/i/headshots/nfl/players/full/1.png"))
        assertNull(FullParse.headshot("https://evil.example/i/headshots/nfl/players/full/1.png"))
        assertNull(FullParse.headshot("https://a.espncdn.com.evil.example/i/headshots/nfl/players/full/1.png"))
        assertNull(FullParse.headshot("https://a.espncdn.com/i/headshots/nfl/players/full/1.png?x=1"))
        assertNull(FullParse.headshot("https://a.espncdn.com/i/headshots/nfl/players/full/../../x.png"))
        assertNull(FullParse.headshot("https://user@a.espncdn.com/i/headshots/nfl/players/full/1.png"))
        assertEquals("https://a.espncdn.com/combiner/i?img=/i/headshots/nhl/players/full/42.png&w=96&h=70",
            FullParse.headshot("https://a.espncdn.com/i/headshots/nhl/players/full/42.png"))
    }

    @Test fun layoutAt1080pAnd4K() {
        for ((w, h) in listOf(1920f to 1080f, 3840f to 2160f)) {
            val L = FullLayout.compute(w, h, whole = true)
            assertTrue("video >= 60% of the width (${L.videoWidthShare})", L.videoWidthShare >= 0.60f)
            assertEquals("16:9", 16f / 9f, L.video.w / L.video.h, 0.002f)
            assertEquals("centered: columns equal", L.left.w, L.right.w, 0.001f)
            assertEquals("centered", w / 2f, L.video.x + L.video.w / 2f, 0.5f)
            assertTrue("top bar <= 20% (${L.topShare})", L.topShare <= 0.2f + 1e-6f)
            assertEquals("video right under the top bar", L.top.bottom, L.video.y, 0.001f)
            assertEquals("strip fills under the video", h, L.strip.bottom, 0.001f)
            assertTrue("strip not negative", L.strip.h >= 0f)
            assertTrue("no black (${L.blackShare})", kotlin.math.abs(L.blackShare) <= 0.0001f)
            assertEquals("whole pixels", L.video.w, kotlin.math.floor(L.video.w), 0f)
        }
        val p = FullLayout.compute(1920f, 1080f, whole = true)
        assertEquals(1228f, p.video.w); assertEquals(691f, p.video.h); assertEquals(346f, p.left.w); assertEquals(216f, p.top.h)
        val k = FullLayout.compute(3840f, 2160f, whole = true)
        assertEquals(2456f, k.video.w); assertEquals(1382f, k.video.h); assertEquals(692f, k.left.w); assertEquals(432f, k.top.h)
        val dp = FullLayout.compute(960f, 540f)
        assertEquals(614.4f, dp.video.w, 0.01f); assertEquals(172.8f, dp.left.w, 0.01f); assertEquals(108f, dp.top.h, 0.01f)
        assertTrue(FullLayout.TEXT_MIN_SP >= 16)
    }

    @Test fun fewerItemsRatherThanSmallerText() {
        val full = FullLayout.fit(540f, 5, 5, 6, 5)
        // The owner's example: 4 leaders instead of 5 so six dominance rows keep 16 sp.
        assertEquals(FullLayout.Fit(4, 6, 3), full)
        assertEquals("with five dominance rows, all 5 leaders", 5, FullLayout.fit(540f, 5, 5, 5, 5).leaders)
        // A shorter column: leaders give way first (down to 3), the same on both sides.
        val shorter = FullLayout.fit(500f, 5, 5, 6, 5)
        assertEquals(3, shorter.leaders); assertEquals(6, shorter.dominance)
        val tiny = FullLayout.fit(380f, 5, 5, 6, 5)
        assertEquals(3, tiny.leaders); assertTrue(tiny.dominance < 6)
        // Nothing to show: nothing fitted, no titles reserved.
        assertEquals(FullLayout.Fit(0, 0, 0), FullLayout.fit(540f, 0, 0, 0, 0))
        // Fewer leaders on one side: the plays use the room.
        assertTrue(FullLayout.fit(540f, 3, 3, 6, 10).plays > full.plays)
        // Every fit stays inside the column.
        for (h in listOf(300f, 380f, 432f, 500f, 540f, 600f)) {
            val f = FullLayout.fit(h, 5, 5, 6, 8)
            val right = 2 * FullLayout.PAD_DP + FullLayout.HEADER_DP + (if (f.leaders > 0) FullLayout.TITLE_DP + f.leaders * FullLayout.LEADER_DP else 0f) +
                (if (f.dominance > 0) FullLayout.TITLE_DP + f.dominance * FullLayout.DOMINANCE_DP else 0f)
            val left = 2 * FullLayout.PAD_DP + FullLayout.HEADER_DP + (if (f.leaders > 0) FullLayout.TITLE_DP + f.leaders * FullLayout.LEADER_DP else 0f) +
                (if (f.plays > 0) FullLayout.TITLE_DP + f.plays * FullLayout.PLAY_DP else 0f)
            assertTrue("right fits at $h ($right)", right <= h); assertTrue("left fits at $h ($left)", left <= h)
        }
    }

    @Test fun refreshRules() {
        assertEquals(15_000L, FullRules.refreshMs("in", "7:41 - 3rd"))
        assertEquals(60_000L, FullRules.refreshMs("in", "Halftime"))
        assertEquals(60_000L, FullRules.refreshMs("in", "End of 1st"))
        assertEquals(60_000L, FullRules.refreshMs("in", "1st Intermission"))
        assertEquals(5 * 60_000L, FullRules.refreshMs("pre", "7:20 PM"))
        assertEquals(10 * 60_000L, FullRules.refreshMs("post", "Final"))
        assertEquals(5 * 60_000L, FullRules.refreshMs(null, null))
    }

    @Test fun fullDataIsFetchedOnlyInForegroundSingleFlightAndDelayed() {
        var now = 1_000_000L; var calls = 0
        GameData.clock = { now }
        GameData.fetch = { url, _ -> calls++; assertTrue(url.startsWith("https://site.api.espn.com/apis/site/v2/sports/football/nfl/summary?event=")); fixture("nfl") }
        val g = game(League.NFL, "DEN", "KC")
        GameData.foreground = false
        assertNull("off screen: no call", GameData.summary(g, 14_000)); assertEquals(0, calls)
        GameData.foreground = true
        assertNotNull(GameData.summary(g, 14_000)!!.full); assertEquals(1, calls)
        now += 10_000; GameData.summary(g, 14_000); assertEquals("cached under the 15 s pace", 1, calls)
        now += 5_000; GameData.summary(g, 14_000); assertEquals(2, calls)
        // Spoiler delay: the Full sections come from the delayed snapshot too.
        assertNotNull(GameData.delayedSummary(g, 10_000)!!.full)
        assertNull(GameData.delayedSummary(g, 60_000))
        // Backoff when ESPN fails: no call until it's due.
        GameData.fetch = { _, _ -> calls++; null }
        now += 15_000; GameData.summary(g, 14_000); val c0 = calls
        now += 1_000; GameData.summary(g, 0); assertEquals("backing off", c0, calls)
    }

    @Test fun redZoneChip() {
        assertTrue(FullParse.redZone(League.NFL, true, null, null))
        assertFalse(FullParse.redZone(League.NFL, false, "1st & 10 at DEN 5", "KC"))
        assertTrue(FullParse.redZone(League.NFL, null, "2nd & 6 at DEN 14", "KC"))
        assertFalse(FullParse.redZone(League.NFL, null, "2nd & 6 at DEN 34", "KC"))
        assertFalse("own side", FullParse.redZone(League.NFL, null, "2nd & 6 at KC 14", "KC"))
        assertFalse("not football", FullParse.redZone(League.NBA, true, null, null))
    }

    @Test fun chartsArePrecomputedAndBounded() {
        val f = parse("nfl", League.NFL, "DEN", "KC")
        val (line, dots) = FullCharts.flow(f.scoring, FullParse.elapsed(League.NFL, 3, "7:41"))
        assertEquals(f.scoring.size, dots.size)
        assertTrue(line.zipWithNext().all { (a, b) -> b.x >= a.x })
        assertTrue(line.all { it.x in 0f..1f && it.y in 0f..1f })
        // 1.23: away is the top edge, home the bottom: home ahead draws BELOW the level line (toward home's edge).
        assertTrue("home ahead draws below the level line: $dots ${f.scoring}", dots.last().y > 0.5f)
        val wp = FullCharts.winProb(f.winProb)
        assertEquals(f.winProb.size, wp.size); assertTrue(wp.all { it.y in 0f..1f })
        assertTrue(FullCharts.winProb(listOf(0.5f)).isEmpty())
        // 1.23: the line moves toward the favourite: home 90% sits near the bottom (home's edge), away favoured near the top.
        assertEquals(listOf(0.9f, 0.2f), FullCharts.winProb(listOf(0.9f, 0.2f)).map { it.y })
        fun sp(t: String?, a: Int, h: Int, x: Float) = ScoringPlay(1, "1:00", t, "", a, h, x)
        val away = FullCharts.flow(listOf(sp("GB", 7, 0, 0.3f)), 0.5f).second.single()
        val home = FullCharts.flow(listOf(sp("NO", 0, 7, 0.3f)), 0.5f).second.single()
        assertTrue("away ahead goes up (toward the away edge)", away.y < 0.5f)
        assertTrue("home ahead goes down (toward the home edge)", home.y > 0.5f)
        assertEquals(0.5f, FullParse.elapsed(League.NFL, 3, "15:00")!!, 0.0001f)
        assertEquals(1f, FullParse.elapsed(League.NBA, 4, "0.0")!!, 0.0001f)
        assertTrue("overtime runs past 1", FullParse.elapsed(League.NHL, 4, "2:00")!! > 1f)
    }

    @Test fun focusModel() {
        val v = FullFocus.S(FullFocus.Zone.VIDEO)
        assertEquals(FullFocus.Zone.LEFT, FullFocus.press(v, FullFocus.Key.LEFT, 2, 0).first.zone)
        assertEquals(FullFocus.Zone.RIGHT, FullFocus.press(v, FullFocus.Key.RIGHT, 2, 0).first.zone)
        assertEquals(FullFocus.Zone.TOP, FullFocus.press(v, FullFocus.Key.UP, 2, 0).first.zone)
        // Down on the video never zaps (living-room #5). 1.23 (Anthony): it focuses the strip; the scoring plays stay on Left.
        assertEquals(FullFocus.Zone.STRIP, FullFocus.press(v, FullFocus.Key.DOWN, 2, 0).first.zone)
        assertEquals(FullFocus.Effect.CLOSE, FullFocus.press(v, FullFocus.Key.BACK, 2, 0).second)
        // Left column scrolls the scoring plays, bounded.
        var s = FullFocus.S(FullFocus.Zone.LEFT)
        repeat(5) { s = FullFocus.press(s, FullFocus.Key.DOWN, 2, 0).first }
        assertEquals(2, s.leftRow)
        repeat(5) { s = FullFocus.press(s, FullFocus.Key.UP, 2, 0).first }
        assertEquals(0, s.leftRow)
        assertEquals(FullFocus.Effect.TO_VIDEO, FullFocus.press(s, FullFocus.Key.RIGHT, 2, 0).second)
        assertEquals(FullFocus.Effect.TO_VIDEO, FullFocus.press(s, FullFocus.Key.BACK, 2, 0).second)
        assertEquals(FullFocus.Effect.TO_VIDEO, FullFocus.press(FullFocus.S(FullFocus.Zone.RIGHT), FullFocus.Key.LEFT, 0, 0).second)
        // Channel keys and media keys stay the player's in every zone.
        for (z in FullFocus.Zone.entries) assertEquals(FullFocus.Effect.PASS, FullFocus.press(FullFocus.S(z), FullFocus.Key.OTHER, 0, 0).second)
        // Top bar: actions, OK, Menu toggles style.
        var t = FullFocus.S(FullFocus.Zone.TOP)
        t = FullFocus.press(t, FullFocus.Key.RIGHT, 0, 0).first
        assertEquals(FullFocus.Action.SLOWER, FullFocus.Action.entries[t.action])
        assertEquals(FullFocus.Effect.ACTIVATE, FullFocus.press(t, FullFocus.Key.OK, 0, 0).second)
        assertEquals(FullFocus.Effect.TOGGLE_STYLE, FullFocus.press(t, FullFocus.Key.MENU, 0, 0).second)
        assertEquals(FullFocus.Zone.VIDEO, FullFocus.press(t, FullFocus.Key.DOWN, 0, 0).first.zone)
    }

    @Test fun styleDefaultsToFullOn4K() {
        assertEquals(CompanionStyle.FULL, CompanionStyle.defaultFor(3840))
        assertEquals(CompanionStyle.COMPACT, CompanionStyle.defaultFor(1920))
        assertEquals(CompanionStyle.COMPACT, CompanionStyle.defaultFor(0))
        assertNull(CompanionStyle.parse("nope"))
    }

    @Test fun fullWeighsIntoTheSummaryCacheBudget() {
        val s = EspnScores.parseSummary(fixture("nba"), "DEN", "LAL", League.NBA)!!
        assertTrue(GameData.weigh(s) > GameData.weigh(s.copy(full = null)))
        assertTrue("an NBA Full summary stays small (${s.full!!.weight})", s.full!!.weight < 64 * 1024)
    }
}
