package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutsTest {
    @Test fun homePlanShowsFirstTeamsNeverOnTop() {
        val all = HomePlan.DEFAULT_ORDER.toSet()
        val normal = HomePlan.plan(all)
        assertEquals(9, normal.size)
        assertEquals(listOf("featured", "continue", "teams", "new_episodes", "my_shows", "because", "my_movies"), normal.take(7))
        // Without a game on, there's no teams row at all; shows still lead.
        assertEquals(listOf("featured", "continue", "new_episodes", "my_shows"), HomePlan.plan(all - "teams").take(4))
        // Even a custom order can't put Your Teams above Continue Watching.
        assertEquals(listOf("continue", "teams", "my_movies"), HomePlan.plan(setOf("continue", "teams", "my_movies"), order = listOf("teams", "continue", "my_movies")))
        // Empty rows hide; hidden rows hide; a custom order is kept.
        assertEquals(listOf("continue", "my_movies"), HomePlan.plan(setOf("continue", "my_movies", "favorites"), hidden = setOf("favorites")))
        assertEquals(listOf("my_movies", "continue"), HomePlan.plan(setOf("continue", "my_movies"), order = listOf("my_movies", "continue")))
        // Featured: a live team game, else the next episode, else a new episode, else a movie.
        assertEquals(HomePlan.Featured.GAME, HomePlan.featured(true, true, true, true))
        assertEquals(HomePlan.Featured.NEXT_EPISODE, HomePlan.featured(false, true, true, true))
        assertEquals(HomePlan.Featured.NEW_EPISODE, HomePlan.featured(false, false, true, true))
        assertEquals(HomePlan.Featured.NEW_MOVIE, HomePlan.featured(false, false, false, true))
        assertEquals("Drama", HomePlan.genreOfTheDay(listOf("Comedy", "Drama", "Action"), 2))
    }

    @Test fun teamsInProgrammeTitles() {
        val avs = TeamMatch.words("nhl.col", null)
        assertTrue(TeamMatch.mentions("NHL: Avalanche at Stars", avs)); assertTrue(TeamMatch.mentions("Avs Pregame", avs))
        assertFalse(TeamMatch.mentions("Avalanches of the Alps", avs))
        assertTrue(TeamMatch.mentions("Broncos vs Chiefs", TeamMatch.words("nfl.den", null)))
        assertEquals(listOf("Chiefs"), TeamMatch.words("nfl.kc", "Chiefs (NFL)"))
    }

    /** 1.47: the View panel offers only what does something on the page in that view. */
    @Test fun viewPanelOffersWhatWorks() {
        fun on(mode: String, live: Boolean = false, hero: Boolean = false) = ViewOptions(mode = mode).offers(live, hero)
        assertEquals(setOf("size"), on("rows", hero = true))
        assertEquals(setOf("size", "info"), on("rows"))
        assertEquals(setOf("size", "art", "density", "info"), on("grid", hero = true))
        assertEquals("channels have one kind of art", setOf("size", "density", "info"), on("grid", live = true))
        assertEquals("a list has no cards", setOf("density", "info"), on("list", hero = true))
        assertEquals(listOf("default", "az", "recent"), ViewOptions.sorts(live = true))
        assertEquals(ViewOptions.SORTS, ViewOptions.sorts(live = false))
    }

    @Test fun viewOptionsAndSort() {
        val v = ViewOptions(mode = "grid", size = "L", sort = "az")
        assertEquals(v, ViewOptions.parse(v.toJson()))
        assertEquals(ViewOptions(), ViewOptions.parse("""{"mode":"bogus","size":"XXL"}"""))
        data class I(val t: String, val a: Long, val r: Double?)
        val items = listOf(I("b", 2, 5.0), I("a", 1, 9.0), I("c", 3, null))
        assertEquals(listOf("a", "b", "c"), sortItems(items, "az", { it.t }, { it.a }, { it.r }, { null }).map { it.t })
        assertEquals(listOf("c", "b", "a"), sortItems(items, "newest", { it.t }, { it.a }, { it.r }, { null }).map { it.t })
        assertEquals(listOf("a", "b", "c"), sortItems(items, "rating", { it.t }, { it.a }, { it.r }, { null }).map { it.t })
    }

    @Test fun customSetupFileFriendlyErrors() {
        val good = """{"version":1,"layout":"cinema","home":["teams",{"row":"top_rated","visible":false},"Colorado"],
            "custom_rows":[{"title":"Colorado","type":"channels","match":"Avs|Nuggets"}],"hidden_categories":["FR | Cinema"],
            "colors":{"accent":"#FFB020"},"remote":{"right":"info"}}"""
        val r = CustomSetup.parse(good)
        // 1.17 cuts: a classic layout in an old file is read as the Look, with a note that doesn't block the import.
        assertTrue(r.errors.toString(), CustomSetup.blocking(r.errors).isEmpty())
        assertTrue(r.errors.single().startsWith("Note:"))
        val c = r.config!!
        assertEquals(LayoutStyle.LOOK, c.layout); assertEquals("custom:0", c.rows[2].id); assertFalse(c.rows[1].visible)
        assertEquals(0xFFFFB020, c.accent); assertEquals("info", c.rightKey)
        assertEquals(c, CustomSetup.parse(CustomSetup.export(c)).config!!.copy())
        assertNull(CustomSetup.parse("{oops").config)
        val bad = CustomSetup.parse("""{"version":2,"layout":"netflix","home":["sports"],"custom_rows":[{"title":"X"},{"title":"Y","match":"("}],"colors":{"accent":"gold"},"remote":{"right":"jump"},"extra":1}""")
        assertEquals(8, bad.errors.size)
        assertTrue(bad.errors.any { it.contains("\"layout\" must be one of") })
        assertTrue(bad.errors.any { it.contains("needs a \"match\"") })
    }
}

class ProfileLookTest {
    @Test fun colorAndAvatarRoundTripAndDefaults() {
        val store = me.proctor.shieldplayer.sync.RecordStore("dev")
        val ps = me.proctor.shieldplayer.sync.Profiles(store)
        val a = ps.add("Pat"); val b = ps.add("Robin")
        assertEquals(null, ps.list()[0].avatar) // default: the initial
        assertEquals(me.proctor.shieldplayer.sync.Profile.PALETTE[1], ps.list()[1].colorOr(1))
        ps.setAvatar(b.id, "cat.orange"); ps.setColor(b.id, 0xFFE0457B)
        val r = ps.list().first { it.id == b.id }
        assertEquals("cat.orange", r.avatar); assertEquals(0xFFE0457B, r.colorOr(5))
        ps.rename(b.id, "Robyn"); assertEquals("cat.orange", ps.list().first { it.id == b.id }.avatar) // rename keeps the look
        ps.setAvatar(b.id, null); assertEquals(null, ps.list().first { it.id == b.id }.avatar) // back to Initial
        assertEquals("Pat", ps.list().first { it.id == a.id }.name)
    }
}

class CustomSetupBlockingTest {
    @Test fun onlyUnknownSettingsAreNotes() {
        val r = CustomSetup.parse("""{"version":1,"layout":"hub","extra":true}""")
        assertTrue(CustomSetup.blocking(r.errors).isEmpty()); assertEquals(2, r.errors.size) // the unknown setting, and the cut "hub" layout note
        assertEquals(1, CustomSetup.blocking(CustomSetup.parse("""{"layout":"netflix"}""").errors).size)
    }
}

/** 1.26.1: Your Teams keeps a team's US channels and drops its channels abroad (CBC Atlantic showing a Broncos game). */
class TeamsPreferUsTest {
    private data class C(val name: String, val team: String?, val us: Boolean)
    private val us: (C) -> Boolean = { it.us }

    @Test fun abroadIsDroppedWhenAUsChannelHasTheGame() {
        val items = listOf(C("US| FOX 31 Denver", "nfl.den", true), C("CA| CBC Halifax", "nfl.den", false), C("CA| CBC Charlottetown", "nfl.den", false))
        org.junit.Assert.assertEquals(listOf("US| FOX 31 Denver"), TeamMatch.preferUs(items, { it.team }, us).map { it.name })
    }

    @Test fun aGameOnlyAbroadIsKept() {
        val items = listOf(C("US| ALTITUDE", "nfl.den", true), C("CA| TSN 1", "nhl.col", false))
        org.junit.Assert.assertEquals(listOf("US| ALTITUDE", "CA| TSN 1"), TeamMatch.preferUs(items, { it.team }, us).map { it.name })
    }

    @Test fun withTheSettingOffNothingIsDropped() {
        val items = listOf(C("US| FOX", "nfl.den", true), C("CA| CBC Halifax", "nfl.den", false))
        org.junit.Assert.assertEquals(2, TeamMatch.preferUs(items, { it.team }, null).size)
    }
}

