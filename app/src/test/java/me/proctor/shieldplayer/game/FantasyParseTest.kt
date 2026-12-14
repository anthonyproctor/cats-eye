package me.proctor.shieldplayer.game

import me.proctor.shieldplayer.MiniJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 1.34: the hub's `league` key read on the TV (spec "1.34"; hub-protocol.md "1.33 league"). Fixtures: the hub's own goldens. */
class FantasyParseTest {
    companion object {
        fun golden(name: String): Map<*, *> {
            val f = listOf(File("../hub/fixtures/fantasy/$name"), File("hub/fixtures/fantasy/$name")).first { it.exists() }
            return MiniJson.parse(f.readText()) as Map<*, *>
        }
        fun live() = FantasyParse.league(golden("league_golden.json"))!!
        fun bye() = FantasyParse.league(golden("league_bye_golden.json"))!!
        /** A deep copy with [edit] applied to the league map. */
        @Suppress("UNCHECKED_CAST")
        fun copy(x: Any?): Any? = when (x) { is Map<*, *> -> LinkedHashMap(x.mapKeys { it.key as String }.mapValues { copy(it.value) }); is List<*> -> x.map { copy(it) }.toMutableList(); else -> x }
        @Suppress("UNCHECKED_CAST")
        fun edited(edit: (MutableMap<String, Any?>) -> Unit): FantasyLeague? = FantasyParse.league((copy(golden("league_golden.json")) as MutableMap<String, Any?>).also(edit))
        @Suppress("UNCHECKED_CAST")
        fun firstSlot(m: MutableMap<String, Any?>) = (m["lineup"] as MutableList<Any?>)[0] as MutableMap<String, Any?>
    }

    @Test fun goldenLiveWeek() {
        val l = live()
        assertEquals("regular", l.weekKind); assertEquals("Week 14", l.round); assertEquals(14, l.week); assertNull(l.error); assertFalse(l.dim)
        assertEquals("Sample Twelve", l.me!!.name); assertEquals(54.86, l.me!!.score!!, 1e-9); assertEquals(120.7, l.me!!.projected!!, 1e-9)
        assertEquals(56, l.me!!.winProb); assertEquals("11-2", l.me!!.record); assertEquals(1, l.me!!.seed)
        assertEquals("Sample Three", l.opp!!.name); assertEquals(61.46, l.opp!!.score!!, 1e-9)
        assertEquals(14, l.lineup.size); assertEquals(15, l.oppLineup.size); assertEquals(12, l.standings.size); assertEquals(17, l.games.size)
        assertEquals(listOf("QB", "RB", "RB", "WR", "WR", "TE", "FLEX", "D/ST", "K"), l.lineup.filter { it.starter }.map { it.slot })
        // Missing points stay null (never 0); a real 0.0 stays 0.0.
        assertNull(l.lineup.first { it.slot == "K" }.actual)
        assertEquals(0.0, l.lineup.first { it.playerId == 9200007L }.actual!!, 0.0)
        assertEquals("OUT", l.lineup.first { it.playerId == 9200015L }.injury)
        assertTrue(l.lineup.first { it.playerId == 9200015L }.out)
        assertEquals("x", l.standings.firstOrNull { it.clinch.isNotEmpty() }?.clinch ?: "x")
    }

    @Test fun goldenByeWeek() {
        val l = bye()
        assertTrue(l.bye); assertNull(l.opp); assertTrue(l.oppLineup.isEmpty()); assertEquals("Semifinal", l.nextRound); assertEquals("Quarterfinal", l.round)
        assertNull(l.me!!.score); assertNull(l.me!!.winProb)
        assertEquals("z", l.standings.first().clinch)
    }

    @Test fun defenseUsesTheTeamLogoAndPlayersTheirHeadshot() {
        val l = live()
        val dst = l.lineup.first { it.slot == "D/ST" }
        assertTrue(dst.dst); assertEquals(-16012L, dst.playerId)
        assertEquals("https://a.espncdn.com/combiner/i?img=/i/teamlogos/nfl/500/kc.png&w=96&h=96", FantasyView.face(dst))
        val qb = l.lineup.first { it.slot == "QB" }
        assertEquals("https://a.espncdn.com/combiner/i?img=/i/headshots/nfl/players/full/9200010.png&w=96&h=96&scale=crop", FantasyView.face(qb))
        // Only 1 to 12 digits ever reach the address; a lowercase or long code gives no logo.
        assertNull(FantasyView.teamLogo("kc")); assertNull(FantasyView.teamLogo("KC/../x")); assertNull(FantasyView.teamLogo(""))
        assertNull(LeadersParse.face(SportLeague.NFL, null, "1234567890123"))
    }

    @Test fun olderHubWithoutLeagueShowsNoTile() {
        assertNull(FantasyParse.fromFeed(mapOf("stale" to false, "data" to mapOf("rows" to emptyList<Any>()))))
        assertNull(FantasyParse.fromFeed(null))
        assertNull(FantasyParse.fromFeed(mapOf("stale" to false)))
        val l = FantasyParse.fromFeed(mapOf("stale" to true, "data" to mapOf("league" to golden("league_golden.json"))))!!
        assertTrue("the hub's stale flag carries", l.stale); assertTrue(l.dim)
    }

    @Test fun shapeAndVersionChecked() {
        assertNull(edited { it["v"] = 2 })
        assertNull(edited { it["v"] = true })
        assertNull(edited { it["week_kind"] = "playoffs!" })
        // The empty shape (error set, data null) is "no data yet": a league with no team.
        val empty = FantasyParse.league(mapOf("v" to 1, "error" to "auth", "stale" to true, "as_of" to null, "week_kind" to null, "me" to null))!!
        assertTrue(empty.auth); assertNull(empty.me); assertTrue(empty.dim)
    }

    @Test fun numbersBoundedFiniteAndNeverBooleans() {
        assertNull(edited { firstSlot(it)["actual"] = Double.NaN }!!.lineup[0].actual)
        assertNull(edited { firstSlot(it)["actual"] = Double.POSITIVE_INFINITY }!!.lineup[0].actual)
        assertNull(edited { firstSlot(it)["actual"] = true }!!.lineup[0].actual)
        assertNull(edited { firstSlot(it)["actual"] = 301.0 }!!.lineup[0].actual)
        assertEquals(-50.0, edited { firstSlot(it)["actual"] = -50.0 }!!.lineup[0].actual!!, 0.0)
        assertNull(edited { firstSlot(it)["projected"] = "12.0" }!!.lineup[0].projected)
        @Suppress("UNCHECKED_CAST")
        assertNull(edited { (it["me"] as MutableMap<String, Any?>)["win_prob"] = 101 }!!.me!!.winProb)
        @Suppress("UNCHECKED_CAST")
        assertEquals(0, edited { (it["me"] as MutableMap<String, Any?>)["wins"] = 1e9 }!!.me!!.wins)
    }

    @Test fun idsAndCodesChecked() {
        assertEquals(13, edited { firstSlot(it)["player_id"] = 0 }!!.lineup.size) // dropped
        assertEquals(13, edited { firstSlot(it)["player_id"] = -15999 }!!.lineup.size)
        assertEquals(13, edited { firstSlot(it)["player_id"] = 2e12 }!!.lineup.size)
        assertEquals(13, edited { firstSlot(it)["player_id"] = 1.5 }!!.lineup.size)
        assertEquals(13, edited { firstSlot(it)["slot"] = "<b>" }!!.lineup.size)
        assertNull(edited { firstSlot(it)["event_id"] = "40187a" }!!.lineup[0].eventId)
        assertNull(edited { firstSlot(it)["event_id"] = "1234567890123456" }!!.lineup[0].eventId)
        assertEquals("", edited { firstSlot(it)["pro_team"] = "sf" }!!.lineup[0].proTeam)
        assertEquals("", edited { firstSlot(it)["pro_team"] = "SFOXX" }!!.lineup[0].proTeam) // refused, never cut to fit
        assertNull(edited { firstSlot(it)["injury"] = "ACTIVE" }!!.lineup[0].injury)
        assertEquals("QUESTIONABLE", edited { firstSlot(it)["injury"] = "questionable" }!!.lineup[0].injury)
        @Suppress("UNCHECKED_CAST")
        assertEquals(16, edited { g -> ((g["games"] as MutableList<Any?>)[0] as MutableMap<String, Any?>)["event_id"] = "x1" }!!.games.size)
    }

    @Test fun textHasNoControlOrBidiCharactersAndIsCapped() {
        val name = edited { firstSlot(it)["name"] = "Sam‮ple\u0007 Player​" + "x".repeat(80) }!!.lineup[0].name
        assertFalse(name.any { it == '‮' || it == '​' || it.code < 0x20 })
        assertTrue(name.startsWith("Sample  Player") || name.startsWith("Sample Player"))
        assertTrue(name.length <= 40)
        assertNull(edited { it["round"] = "Week 14‮" }!!.round?.takeIf { it != "Week 14" })
    }

    @Test fun fieldsOutsideTheSchemaNeverReachTheModel() {
        // The hub strips these (hub-protocol.md "1.33 league"); if one ever slipped through, the TV still drops it.
        val marker = "{PLANTED-SWID-0000}"
        @Suppress("UNCHECKED_CAST")
        val l = edited { m ->
            m["swid"] = marker; m["espn_s2"] = marker; m["members"] = listOf(mapOf("firstName" to marker, "id" to marker))
            (m["me"] as MutableMap<String, Any?>)["logo"] = "https://i.pinimg.com/$marker.png"
            (m["me"] as MutableMap<String, Any?>)["owners"] = listOf(marker)
            firstSlot(m)["headshot"] = "https://evil.example/$marker.png"
            ((m["standings"] as MutableList<Any?>)[0] as MutableMap<String, Any?>)["primaryOwner"] = marker
        }!!
        assertFalse(l.toString().contains("PLANTED"))
        assertFalse(l.toString().contains("http"))
    }

    @Test fun duplicateIdsKeepTheFirstOnly() {
        // Review S3: a duplicate id would crash the keyed Standings list; the TV keeps one row per id.
        @Suppress("UNCHECKED_CAST")
        val l = edited { m ->
            val st = m["standings"] as MutableList<Any?>; st.add(copy(st[0]))
            val lu = m["lineup"] as MutableList<Any?>; lu.add(copy(lu[0]))
        }!!
        assertEquals(12, l.standings.size); assertEquals(12, l.standings.map { it.id }.distinct().size)
        assertEquals(14, l.lineup.size); assertEquals(14, l.lineup.map { it.playerId }.distinct().size)
        assertEquals(15, edited { }!!.oppLineup.size)
    }

    @Test fun unknownSlotNamesKeepThePlayer() {
        // Review N3: ESPN's "Starter" (or a slot added later) never makes a player disappear.
        val l = edited { firstSlot(it)["slot"] = "Starter" }!!
        assertEquals(14, l.lineup.size); assertEquals("Starter", l.lineup[0].slot); assertTrue(l.lineup[0].starter)
        assertEquals("STARTER", FantasyView.rows(l).first().chip)
        assertEquals(14, edited { firstSlot(it)["slot"] = "SUPERFLEX" }!!.lineup.size)
        assertEquals(13, edited { firstSlot(it)["slot"] = "<b>QB</b>" }!!.lineup.size) // the shape is still checked
    }

    @Test fun countsCapped() {
        @Suppress("UNCHECKED_CAST")
        val l = edited { m -> val one = (m["lineup"] as MutableList<Any?>)[0]; m["lineup"] = MutableList(50) { i -> (copy(one) as MutableMap<String, Any?>).also { it["player_id"] = 9300000 + i } }
            m["standings"] = MutableList(50) { i -> (copy((m["standings"] as List<*>)[0]) as MutableMap<String, Any?>).also { it["id"] = 100 + i } } }!!
        assertEquals(20, l.lineup.size); assertEquals(20, l.standings.size)
    }
}
