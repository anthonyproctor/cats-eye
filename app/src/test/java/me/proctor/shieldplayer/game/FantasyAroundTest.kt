package me.proctor.shieldplayer.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/**
 * 1.40: Around the league and the season's end on the TV. Fixtures: the hub's goldens (around_golden.json is a real
 * week 15 league answer, playoff quarterfinals and consolation games, scrubbed to fake names).
 */
class FantasyAroundTest {
    private fun golden(name: String) = FantasyParseTest.golden(name)
    private fun copy(x: Any?): Any? = FantasyParseTest.copy(x)

    @Suppress("UNCHECKED_CAST")
    private fun answer(edit: (MutableMap<String, Any?>) -> Unit = {}, around: Any? = "golden", stale: Boolean = false): Map<*, *> {
        val ar = if (around == "golden") (copy(golden("around_golden.json")) as MutableMap<String, Any?>).also(edit) else around
        return mapOf("stale" to stale, "data" to mapOf("rows" to emptyList<Any>(), "matchup" to null, "league" to golden("league_bye_golden.json"), "around" to ar))
    }

    private fun league(edit: (MutableMap<String, Any?>) -> Unit = {}, around: Any? = "golden") = FantasyParse.fromFeed(answer(edit, around))!!

    @Test fun parsesTheRealScoreboard() {
        val l = league()
        val a = l.around!!
        assertEquals("playoffs", a.phase)
        assertEquals(5, a.matchups.size)
        assertTrue(a.matchups.none { it.home.id == l.me!!.id || it.away.id == l.me!!.id })
        assertEquals(listOf("Quarterfinal", "Quarterfinal", "Consolation", "Consolation", "Consolation"), a.matchups.map { it.round })
        a.matchups.forEach { m ->
            assertTrue(m.home.name.startsWith("Sample ") && m.away.name.startsWith("Sample "))
            assertNotNull(m.home.score); assertNotNull(m.away.projected)
            assertTrue(m.homeLineup.isNotEmpty() && m.homeLineup.all { it.starter })
        }
        assertTrue(a.ok)
        assertNull(FantasyView.aroundNote(l))
    }

    @Test fun orderLiveFirstThenTheRest() {
        val l = league()
        // Golden: (1v4 live playoff), (7v11 live playoff), (6v3 live consolation), (9v8 pre consolation), (5v10 live consolation).
        assertEquals(listOf(1, 7, 6, 5, 9), FantasyView.aroundList(l).map { it.home.id })
        fun m(id: Int, state: String, tier: String) = FMatchup(id, null, tier, state, null,
            FTeam(id, "T$id", "", 0, 0, 0, null, null, null, null), FTeam(id + 100, "U$id", "", 0, 0, 0, null, null, null, null), emptyList(), emptyList())
        val ms = listOf(m(1, "final", "consolation"), m(2, "pre", "playoff"), m(3, "live", "consolation"), m(4, "final", "playoff"), m(5, "live", "playoff"))
        assertEquals(listOf(3, 5, 2, 1, 4), FantasyView.aroundOrder(ms, playoffsFirst = false).map { it.home.id })
        // Eliminated: the playoff games lead, live first within each group.
        assertEquals(listOf(5, 2, 4, 3, 1), FantasyView.aroundOrder(ms, playoffsFirst = true).map { it.home.id })
    }

    @Test fun eliminatedPutsPlayoffGamesFirstAndSaysSo() {
        val l = league({ it["me_out"] = true })
        assertTrue(FantasyView.eliminated(l))
        assertEquals(listOf("playoff", "playoff", "consolation", "consolation", "consolation"), FantasyView.aroundList(l).map { it.tier })
        val noGame = FantasyParse.fromFeed(mapOf("data" to mapOf("league" to (copy(golden("league_golden.json")) as MutableMap<String, Any?>).also {
            it["week_kind"] = "none"; it["opp"] = null; it["opp_lineup"] = emptyList<Any>()
        }, "around" to (copy(golden("around_golden.json")) as MutableMap<String, Any?>).also { it["me_out"] = true })))!!
        assertEquals("Eliminated", FantasyView.tile(noGame) { LiveLink.Phase.UPCOMING }.line)
        assertFalse(FantasyView.eliminated(league({ it["me_out"] = true; it["phase"] = "regular" })))
    }

    @Test fun stateSelection() {
        assertEquals(FantasyView.Season.PLAYOFFS, FantasyView.season(league()))
        assertEquals(FantasyView.Season.REGULAR, FantasyView.season(league({ it["phase"] = "regular" })))
        assertEquals(FantasyView.Season.DONE, FantasyView.season(league({ it["phase"] = "done" })))
        assertEquals(FantasyView.Season.OFF, FantasyView.season(league({ it["phase"] = "off" })))
        // An older hub (no around): the league's own week kind decides.
        assertEquals(FantasyView.Season.PLAYOFFS, FantasyView.season(league(around = null)))
        val off = FantasyParse.league((copy(golden("league_golden.json")) as MutableMap<String, Any?>).also { it["week_kind"] = "off" })!!
        assertEquals(FantasyView.Season.DONE, FantasyView.season(off))
        // Done and off list no other games (the final card and the draft take the page).
        assertTrue(FantasyView.aroundList(league({ it["phase"] = "done" })).isEmpty())
    }

    @Test fun finalCard() {
        val done = league({
            it["phase"] = "done"; it["champion"] = mapOf("id" to 3, "name" to "Sample Three"); it["my_place"] = 2
            it["places"] = (1..12).map { i -> mapOf("id" to i, "place" to 13 - i) }
        })
        val c = FantasyView.finalCard(done)
        assertEquals("2026 season over", c.title)
        assertEquals("Champion: Sample Three", c.champion)
        assertTrue(c.place, c.place.startsWith("You finished 2nd · "))
        assertTrue(c.points!!.startsWith("Points for "))
        assertEquals(listOf(12, 11, 10), FantasyView.finalStandings(done).take(3).map { it.id })
        assertEquals("Season over · 2nd", FantasyView.tile(done) { LiveLink.Phase.FINAL }.line)
        val mine = league({ it["phase"] = "done"; it["champion"] = mapOf("id" to 12, "name" to "Sample Twelve") })
        assertEquals("Champion: Sample Twelve. That's you.", FantasyView.finalCard(mine).champion)
        assertEquals("Champion not in yet", FantasyView.finalCard(league({ it["phase"] = "done" })).champion)
    }

    @Test fun offSeasonDraftOrSeeYou() {
        val zone = ZoneId.of("America/Denver")
        val now = 1_798_000_000_000L
        val draft = league({ it["phase"] = "off"; it["next_season"] = 2027; it["draft_ms"] = 1_819_929_600_000L })
        assertEquals("Draft: Thu, Sep 2, 6:00 PM", FantasyView.offLine(draft, zone, false, now))
        assertEquals("Draft: Thu, Sep 2, 18:00", FantasyView.offLine(draft, zone, true, now))
        assertEquals("See you next season", FantasyView.offLine(league({ it["phase"] = "off" }), zone, false, now))
        // A draft that's long past is not news.
        assertEquals("See you next season", FantasyView.offLine(draft, zone, false, 1_819_929_600_000L + 7 * 3_600_000L))
        assertEquals("Next draft is set", FantasyView.tile(draft) { LiveLink.Phase.FINAL }.line)
    }

    @Test fun robustness() {
        // No around at all (an older hub or fetcher): his matchup stays, the list says so.
        val none = league(around = null)
        assertNotNull(none.me)
        assertEquals("League scores unavailable", FantasyView.aroundNote(none))
        assertEquals("League scores unavailable", FantasyView.aroundNote(league({ it["error"] = "unavailable"; it["phase"] = null; it["matchups"] = emptyList<Any>() })))
        assertEquals("League scores not updating", FantasyView.aroundNote(league({ it["error"] = "auth" })))
        assertEquals("League scores not updating", FantasyView.aroundNote(FantasyParse.fromFeed(answer(stale = true))!!))
        // Junk in around never costs the league.
        for (junk in listOf<Any?>("x", 5, mapOf("v" to 2), mapOf("v" to 1), listOf(1))) {
            val l = league(around = junk)
            assertNotNull(l.me); assertNull(l.around)
        }
        val bad = league({
            @Suppress("UNCHECKED_CAST") val ms = it["matchups"] as MutableList<Any?>
            ms.add(0, mapOf("home" to mapOf("id" to "x")))
            ms.add(1, "nope")
            (ms[2] as MutableMap<String, Any?>)["state"] = "soon"
            (ms[2] as MutableMap<String, Any?>)["home_lineup"] = listOf(mapOf("player_id" to true))
        })
        assertEquals(5, bad.around!!.matchups.size)
        assertEquals("pre", bad.around!!.matchups[0].state)
        assertTrue(bad.around!!.matchups[0].homeLineup.isEmpty())
    }

    @Test fun rowLine() {
        val ms = league().around!!.matchups
        assertEquals("Quarterfinal · proj 113.4 to 141.5", FantasyView.aroundLine(ms[0]))
        assertEquals("Quarterfinal · Final", FantasyView.aroundLine(ms[0].copy(state = "final")))
        assertEquals("Week 3 · 60% to 40%", FantasyView.aroundLine(ms[0].copy(round = "Week 3", home = ms[0].home.copy(projected = null, winProb = 60), away = ms[0].away.copy(projected = null))))
        assertEquals("Week 3", FantasyView.aroundLine(ms[0].copy(round = "Week 3", home = ms[0].home.copy(projected = null, winProb = null), away = ms[0].away.copy(projected = null))))
    }

    @Test fun openAnotherMatchup() {
        val l = league()
        val m = l.around!!.matchups[0]
        val v = FantasyView.asLeague(l, m)
        assertEquals(m.home, v.me); assertEquals(m.away, v.opp)
        assertEquals("playoff", v.weekKind)
        assertEquals(m.homeLineup.size, FantasyView.rows(v).count { it.mine != null })
        assertTrue(m.homeLineup.all { s -> s.eventId == null || v.gameFor(s) != null })
        assertNull(v.around)
    }

    /** 1.40.1 (Anthony 12/20, seed 1 on a bye): with no opponent Around the league leads, under a header for his team. */
    @Test fun byeWeekPutsAroundTheLeagueFirst() {
        val l = league()
        assertTrue(l.bye); assertNull(l.opp)
        assertTrue(FantasyView.aroundFirst(l))
        assertEquals("Your team (bye week)", FantasyView.yourTeamHeader(l))
        assertNull("no 'below' line when the list is on top", FantasyView.aroundHint(l))
        val none = l.copy(weekKind = "none")
        assertTrue(FantasyView.aroundFirst(none))
        assertEquals("Your team (no game this week)", FantasyView.yourTeamHeader(none))
    }

    /** 1.40.1: with a matchup the list stays below his lineup and a muted line under the band says it's there. */
    @Test fun aMatchupGetsTheBelowLine() {
        val base = league()
        val ms = base.around!!.matchups
        val l = base.copy(weekKind = "playoff", opp = ms[0].away)
        assertFalse(FantasyView.aroundFirst(l))
        val live = FantasyView.aroundList(l).count { it.state == "live" }
        val n = FantasyView.aroundList(l).size
        assertEquals(if (live > 0) "Around the league: $live live" else "Around the league: $n games below", FantasyView.aroundHint(l))
        val allPre = l.copy(around = l.around!!.copy(matchups = ms.map { it.copy(state = "pre") }))
        assertEquals("Around the league: ${ms.size} games below", FantasyView.aroundHint(allPre))
        val twoLive = l.copy(around = l.around!!.copy(matchups = ms.mapIndexed { i, m -> m.copy(state = if (i < 2) "live" else "pre") }))
        assertEquals("Around the league: 2 live", FantasyView.aroundHint(twoLive))
        val one = l.copy(around = l.around!!.copy(matchups = ms.take(1).map { it.copy(state = "final") }))
        assertEquals("Around the league: 1 game below", FantasyView.aroundHint(one))
        // Not updating: still listed (dimmed), so the line counts games but never calls them live.
        val stale = twoLive.copy(around = twoLive.around!!.copy(stale = true))
        assertEquals("Around the league: ${ms.size} games below", FantasyView.aroundHint(stale))
        // Nothing to list, or scores unavailable: no line.
        assertNull(FantasyView.aroundHint(l.copy(around = null)))
        assertNull(FantasyView.aroundHint(l.copy(around = l.around!!.copy(matchups = emptyList()))))
    }
}
