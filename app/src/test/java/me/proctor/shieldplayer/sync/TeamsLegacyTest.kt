package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.ui.YourTeams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.18 (2026-11-30): the hub's cfg/teams held display names ("Broncos, Nuggets, ..."), the TV read them as no teams,
 * and an on-then-off toggle in Your Teams saved an empty list over them. Names are read as keys now, and a save never
 * drops what it can't read.
 */
class TeamsLegacyTest {
    private val household = listOf("nfl.den", "nba.den", "nhl.col", "nfl.gb", "nba.mil", "mlb.mil", "ncaa.wis")
    private val asNames = listOf("Broncos", "Nuggets", "Avalanche", "Packers", "Bucks", "Brewers", "Badgers")

    private fun storeWith(entries: List<String>) = RecordStore("dev").apply { put("cfg/teams", Json.obj("teams" to entries)) }

    @Test fun namesAndNamesWithTheLeagueMapToKeys() {
        assertEquals("nfl.den", Teams.keyFor("nfl.den"))
        assertEquals("nfl.den", Teams.keyFor("Broncos"))
        assertEquals("nfl.den", Teams.keyFor("broncos"))
        assertEquals("nfl.den", Teams.keyFor("Broncos (NFL)"))
        assertEquals("mlb.mil", Teams.keyFor("Brewers (MLB)"))
        assertEquals("ncaa.wis", Teams.keyFor("Badgers"))
        assertEquals("ncaa.wis", Teams.keyFor("Wisconsin Badgers"))
        assertEquals("ncaa.wis", Teams.keyFor("Wisconsin Badgers (NCAA)"))
        // A name two leagues share counts only with its league.
        assertNull(Teams.keyFor("Giants"))
        assertEquals("mlb.sf", Teams.keyFor("Giants (MLB)"))
        assertEquals("nfl.nyg", Teams.keyFor("Giants (NFL)"))
        assertNull(Teams.keyFor("Not A Team"))
        assertNull(Teams.keyFor(""))
    }

    @Test fun theHouseholdsNameListReadsAsItsSevenTeams() {
        assertEquals(household, Teams.selected(storeWith(asNames)))
        assertEquals(household, Teams.selected(storeWith(asNames.map { n -> Teams.ALL.getValue(Teams.keyFor(n)!!) })))
        // Nothing saved yet: none on a new install (1.46); a TV set up before 1.46 keeps what it had.
        val was = Teams.starting
        try {
            Teams.starting = emptyList(); assertEquals(emptyList<String>(), Teams.selected(RecordStore("dev")))
            Teams.starting = Teams.BEFORE_146; assertEquals(household, Teams.selected(RecordStore("dev")))
            assertEquals("a saved empty list stays empty", emptyList<String>(), Teams.selected(storeWith(emptyList())))
        } finally { Teams.starting = was }
    }

    @Test fun theIncidentsToggleOnAndOffKeepsTheTeams() {
        val store = storeWith(asNames)
        // Your Teams on the TV: Broncos off, then on again (the toggle the garage Shield did).
        val picked = Teams.selected(store)
        Teams.save(store, YourTeams.toggle(picked, "nfl.den"))
        Teams.save(store, YourTeams.toggle(Teams.selected(store), "nfl.den"))
        assertEquals(household.toSet(), Teams.selected(store).toSet())
        // And the record is keys now (migrated on the first save).
        assertEquals(household.toSet(), Teams.stored(store)!!.toSet())
    }

    @Test fun anEntryNobodyCanReadIsKeptNotDropped() {
        val store = storeWith(listOf("Giants", "Broncos"))
        assertEquals(listOf("nfl.den"), Teams.selected(store))
        Teams.save(store, emptyList()) // the viewer unchecked Broncos
        assertEquals(listOf("Giants"), Teams.stored(store))
        assertTrue("never empty because of what it couldn't read", Teams.stored(store)!!.isNotEmpty())
    }

    @Test fun theSetupPageRefusesNamesThatArentOneTeam() {
        assertNull(Teams.refusal(household))
        assertNull("names that are one team are fine (mapped on save)", Teams.refusal(asNames))
        assertNotNull(Teams.refusal(listOf("nfl.den", "Giants")))
        assertNotNull(Teams.refusal(listOf("drop table")))
        val store = RecordStore("dev")
        Teams.save(store, asNames)
        assertEquals(household, Teams.stored(store))
    }

    @Test fun theGameCompanionAndTeamMatchSeeKeys() {
        val keys = Teams.selected(storeWith(asNames))
        // TeamMatch's words come from the key (its table) or the display name.
        assertEquals(listOf("Broncos"), me.proctor.shieldplayer.TeamMatch.words(keys[0], Teams.ALL[keys[0]]))
        assertTrue(keys.all { me.proctor.shieldplayer.game.League.ofTeamKey(it) != null })
    }
}
