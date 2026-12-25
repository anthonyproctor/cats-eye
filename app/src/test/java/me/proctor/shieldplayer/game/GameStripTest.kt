package me.proctor.shieldplayer.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** 1.46: the strip without fantasy, per state and sport. Every name is made up; the summaries are the stadium fixtures. */
class GameStripTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val noon = 1_796_558_400_000L // Sun Dec 6 2026, 12:00 UTC
    private fun t(a: String, score: String? = null, rec: String? = null) = GameTeam(a, a, a, "$a Town", a, score, null, rec)
    private fun game(l: League, state: String, away: String = "DEN", home: String = "KC", id: String = "1", start: Long? = noon, a: String? = "10", h: String? = "17", period: Int? = 3, play: String? = null, tv: String? = "Demo TV",
                     detail: String = "", rec: String? = "7-4", odds: Odds? = null) = Game(id, l, start, "", "", state, detail, "7:41", period, t(home, h, rec), t(away, a, rec), null, null, play, odds, tv)
    private fun lead(cat: String, who: String, stat: String) = Leader(cat, who, null, stat, null, null)
    private fun full(away: List<Leader> = emptyList(), home: List<Leader> = emptyList(), scoring: List<ScoringPlay> = emptyList()) = FullSummary(away, home, emptyList(), emptyList(), emptyList(), emptyList(), scoring, emptyList(), null, null, null, 4)
    private fun sum(f: FullSummary?, plays: List<Play> = emptyList()) = Summary(emptyList(), plays, null, f)
    private val none = GameStrip.OnScreen(); private val all = GameStrip.OnScreen(awayLeaders = true, homeLeaders = true, scoring = true)
    private fun said(s: StripText.Strip?) = listOfNotNull(s?.line1, s?.line2, s?.note)

    @Test fun beforeKickoff() {
        val g = game(League.NFL, "pre", rec = "7-4")
        assertEquals("records, when and where", listOf("DEN Town (7-4) at KC Town (7-4)", "Sun 12:00 PM  \u00B7  On Demo TV"), said(GameStrip.game(g, null, none, null, utc)))
        val f = full(listOf(lead("passingYards", "T. Hale", "2714 YDS"), lead("rushingYards", "R. Cole", "802 YDS")), listOf(lead("passingYards", "J. Doe", "3120 YDS")))
        assertEquals("season leaders when there are some", listOf("DEN: T. Hale 2714 pass  \u00B7  R. Cole 802 rush", "KC: J. Doe 3120 pass", "Sun 12:00 PM  \u00B7  On Demo TV"), said(GameStrip.game(g, sum(f), none, null, utc)))
        assertEquals("not twice", "DEN Town (7-4) at KC Town (7-4)", GameStrip.game(g, sum(f), all, null, utc)!!.line1)
        assertEquals("missing parts are left out", listOf("DEN Town at KC Town", "On Demo TV"), said(GameStrip.game(g.copy(startMs = null, home = t("KC"), away = t("DEN")), null, none, null, utc)))
        assertNull("nothing at all: no strip", GameStrip.game(g.copy(startMs = null, broadcast = null, home = t("KC"), away = t("DEN")), null, none, null, utc))
    }

    @Test fun duringEachSport() {
        val td = ScoringPlay(3, "5:26", "KC", "T.Hale pass to N.Gray for 31 yards, TOUCHDOWN", 10, 17, null)
        val f = full(listOf(lead("receivingYards", "D. Fox", "90 YDS"), lead("passingYards", "T. Hale", "241 YDS"), lead("sacks", "B. Lee", "2 SACKS")), listOf(lead("rushingYards", "R. Cole", "0 YDS")), listOf(td))
        val nfl = game(League.NFL, "in", play = "R.Cole up the middle for 2 yards")
        val s = GameStrip.game(nfl, sum(f), none, null, utc)!!
        assertEquals("Last score (KC, Q3 5:26): T.Hale pass to N.Gray for 31 yards, TOUCHDOWN", s.line1); assertEquals("Last play: R.Cole up the middle for 2 yards", s.line2)
        assertNull("a long play takes two lines, so no third item", s.note)
        assertEquals("the leaders, passing first; a zero isn't one", listOf("DEN: T. Hale 241 pass  \u00B7  D. Fox 90 rec"), GameStrip.leaders(nfl, f, none))
        // Leaders on screen: the last score leads. Scores listed there too: the play nothing else shows, then the league.
        val around = GameStrip.Around(true, listOf("BUF 14 \u00B7 NE 7 Q3"))
        assertEquals(listOf(s.line1, s.line2), said(GameStrip.game(nfl, sum(f), none.copy(awayLeaders = true, homeLeaders = true), around, utc)))
        assertEquals(listOf("Last play: R.Cole up the middle for 2 yards", "Around the league: BUF 14 \u00B7 NE 7 Q3"), said(GameStrip.game(nfl, sum(f), all, around, utc)))
        assertEquals("the same play isn't said twice", 1, said(GameStrip.game(nfl.copy(lastPlay = td.text), sum(f), none.copy(awayLeaders = true), null, utc)).count { it.contains("TOUCHDOWN") })
        val nba = game(League.NBA, "in", play = "A. Bell makes 2-pt shot"); val bf = full(listOf(lead("points", "A. Bell", "31 PTS"), lead("assists", "C. Dunn", "9 AST"), lead("rebounds", "E. Farr", "13 REB")), scoring = listOf(td))
        assertEquals("basketball: the play, not every basket", listOf("Last play: A. Bell makes 2-pt shot", "DEN: A. Bell 31 PTS  \u00B7  E. Farr 13 REB  \u00B7  C. Dunn 9 AST"), said(GameStrip.game(nba, sum(bf), none, null, utc)))
        val nhl = game(League.NHL, "in", period = 2); val hf = full(listOf(lead("goals", "G. Hart", "1 G"), lead("points", "I. Jain", "2 PTS"), lead("saves", "K. Lund", "21 SV")), scoring = listOf(ScoringPlay(2, "8:30", "DEN", "G. Hart Goal (2)", 1, 0, null)))
        assertEquals(listOf("Last score (DEN, P2 8:30): G. Hart Goal (2)", "DEN: I. Jain 2 PTS  \u00B7  G. Hart 1 G  \u00B7  K. Lund 21 SV"), said(GameStrip.game(nhl, sum(hf), none, null, utc)))
        val mlb = game(League.MLB, "in", period = 7); val mf = full(listOf(lead("homeRuns", "M. Nash", "31"), lead("avg", "O. Penn", ".312")), scoring = listOf(ScoringPlay(7, null, "KC", "M. Nash homers to left", 2, 3, null)))
        assertEquals(listOf("Last score (KC, Inn 7): M. Nash homers to left", "DEN: O. Penn .312 AVG  \u00B7  M. Nash 31 HR"), said(GameStrip.game(mlb, sum(mf), none, null, utc)))
        assertNull("in play with nothing known", GameStrip.game(nfl.copy(lastPlay = null), null, none, null, utc))
    }

    @Test fun afterIt() {
        val f = full(listOf(lead("passingYards", "T. Hale", "241 YDS")), listOf(lead("passingYards", "J. Doe", "302 YDS")), listOf(ScoringPlay(4, "0:12", "KC", "K.Ray 42 yard field goal is GOOD", 10, 20, null)))
        for (l in listOf(League.NFL, League.NCAAF)) assertEquals(listOf("DEN: T. Hale 241 pass", "KC: J. Doe 302 pass", "Last score (KC, Q4 0:12): K.Ray 42 yard field goal is GOOD"), said(GameStrip.game(game(l, "post"), sum(f), none, null, utc)))
        assertEquals("only what isn't on screen", listOf("KC: J. Doe 302 pass", "Last score (KC, Q4 0:12): K.Ray 42 yard field goal is GOOD"), said(GameStrip.game(game(League.NFL, "post"), sum(f), none.copy(awayLeaders = true), null, utc)))
        assertTrue("all of it on screen: said again, never an empty bar", said(GameStrip.game(game(League.NFL, "post"), sum(f), all, null, utc)).isNotEmpty())
        assertEquals("Around the league: BUF 14 \u00B7 NE 7 Q3", GameStrip.game(game(League.NBA, "post"), sum(full()), all, GameStrip.Around(true, listOf("BUF 14 \u00B7 NE 7 Q3")), utc)!!.line1)
    }

    @Test fun aroundTheLeague() {
        val g = game(League.NFL, "in")
        val on = listOf(game(League.NFL, "in", "BUF", "NE", "2", a = "14", h = "7"), game(League.NFL, "in", "DAL", "NYG", "3", a = "21", h = "3", period = 5), game(League.NFL, "in", "GB", "CHI", "4", start = noon + 1), game(League.NFL, "pre", "SF", "SEA", "5", start = noon + 4 * 3_600_000L),
            game(League.NFL, "pre", "LV", "LAC", "6", start = noon + 30 * 3_600_000L), game(League.NBA, "in", "BOS", "MIA", "7"), g)
        val a = GameStrip.around(g, on, setOf("4"), { x -> x.takeIf { it.id != "3" } }, noon + 3_600_000L, utc)!!
        assertEquals("the viewer's team first; no score until it's old enough to show; this league only, not this game", listOf("GB 10 \u00B7 CHI 17 Q3", "BUF 14 \u00B7 NE 7 Q3", "DAL at NYG"), a.games); assertTrue(a.live)
        val later = GameStrip.around(g, on.filter { !it.live }, emptySet(), { it }, noon + 3_600_000L, utc)!!
        assertEquals("none on: the rest of today", listOf("SF at SEA 4:00 PM"), later.games); assertEquals("Around the league, later today", later.strip().line1)
        assertNull(GameStrip.around(g, listOf(g), emptySet(), { it }, noon, utc))
        val many = GameStrip.Around(true, (1..12).map { "AAA $it \u00B7 BBB 10 Q3" }).strip()
        assertTrue("whole games only", many.line2!!.length <= GameStrip.LINE_CHARS && many.note!!.endsWith("+8"))
        // The keys: Game, League, then Lines; nothing about bets or fantasy.
        val p = StripPage.pages(Betting.LINES, hub = false, around = true, fantasy = false)
        assertEquals(listOf(StripPage.MATCHUP, StripPage.AROUND, StripPage.LINES), p); assertEquals(StripPage.AROUND, StripPage.MATCHUP.step(1, p)); assertEquals(StripPage.LINES, StripPage.MATCHUP.step(-1, p))
        assertEquals("no lines without betting", listOf(StripPage.MATCHUP, StripPage.AROUND), StripPage.pages(Betting.OFF, hub = false, around = true, fantasy = false))
        assertEquals("with fantasy: today's pages, the league last", listOf(StripPage.MATCHUP, StripPage.BETS, StripPage.LINES, StripPage.AROUND), StripPage.pages(Betting.LINES, around = true))
    }

    @Test fun neverALineOrAHub() {
        val odds = Odds("KC -3.5", "44.5", "-180", "155", "Sample Book")
        for (l in League.entries) for (st in listOf("pre", "in", "post")) {
            val g = game(l, st, play = "A play", odds = odds)
            (said(GameStrip.game(g, sum(full(listOf(lead("points", "A. Bell", "31 PTS")))), none, null, utc)) + GameStrip.compact(g, null, utc)).forEach { assertTrue(it, !Regex("(?i)hub|fantasy|kalshi|-3\\.5|44\\.5|spread").containsMatchIn(it)) }
        }
    }

    @Test fun withoutAStripTheVideoTakesItsRoom() {
        for ((w, h) in listOf(1920f to 1080f, 3840f to 2160f)) {
            val a = FullLayout.compute(w, h, whole = true); val b = FullLayout.compute(w, h, whole = true, strip = false)
            assertEquals(0f, b.strip.h); assertTrue(b.video.w > a.video.w); assertEquals(h, b.video.bottom); assertEquals(16f / 9f, b.video.w / b.video.h, 0.01f); assertTrue(b.blackShare < 0.005f)
            assertTrue("the score still fits its column", b.left.w / (w / 960f) >= 128f)
        }
        val v = FullFocus.S(FullFocus.Zone.VIDEO)
        assertEquals("Down has nowhere to go", FullFocus.Zone.VIDEO, FullFocus.press(v, FullFocus.Key.DOWN, 0, 0, strip = false).first.zone)
    }
}
