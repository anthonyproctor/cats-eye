package me.proctor.shieldplayer

import me.proctor.shieldplayer.game.GameStop
import me.proctor.shieldplayer.game.GameZap
import me.proctor.shieldplayer.game.OtherEvents
import me.proctor.shieldplayer.ui.splitLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.51, seen on a TV on 12/29/2026: which programmes are a team's, what Your Teams still shows after a night, and what side by side offers. */
class TeamTitlesTest {
    private val nuggets = TeamMatch.words("nba.den", "Nuggets (NBA)"); private val badgers = TeamMatch.words("ncaa.wis", null); private val ravens = TeamMatch.words("nfl.bal", "Ravens (NFL)")
    private fun theirs(title: String, words: List<String>, section: String? = "US| LOCALS", channel: String = "LOCAL 9", guide: String? = null) = TeamMatch.theirs(title, words, guide, section, channel)

    private fun sport(vararg k: String) = k.map { it to TeamMatch.words(it, me.proctor.shieldplayer.sync.Teams.ALL[it]) }.toMap()

    @Test fun aShowThatOnlySharesTheNameIsntTheirs() {
        assertFalse(theirs("Team Nuggets", nuggets, "FR| CANAL+", "CANAL+ KIDS (FR)")); assertFalse("also in a sports section", theirs("Team Nuggets", nuggets, "FR| CANAL+ SPORT", "CANAL+ KIDS (FR)"))
        assertFalse(theirs("Team Nuggets", nuggets, "FR| GENERAL", "CANAL+ 5")); assertFalse(theirs("Team Nuggets", nuggets, "FR| CANAL+ SPORT", "CANAL+ 5", guide = "Enfants")); assertFalse(theirs("Team Nuggets at the Zoo", nuggets, "FR| ENFANTS", "TIJI"))
        assertFalse(theirs("Chicken Nuggets and Fries", nuggets)); assertFalse(theirs("Vikings", listOf("Vikings"), "US| ENTERTAINMENT", "HISTORY", guide = "Drama")); assertFalse(theirs("Dancing with the Stars", listOf("Stars")))
        for (t in listOf("Good Day Wisconsin", "27 News Wake Up Wisconsin", "Wisconsin's Morning News", "Discover Wisconsin", "Around the Corner Wisconsin")) { assertFalse(t, theirs(t, badgers)); assertFalse("$t, on a sports channel", theirs(t, badgers, "US| SPORTS", "SPORTS WISCONSIN")) }
        for (t in listOf("Broncos", "Denver Broncos", "Broncos 360", "Broncos Tonight")) assertFalse("$t, for children", theirs(t, sport("nfl.den").getValue("nfl.den"), "US| KIDS", "NICKELODEON"))
    }

    /** Losing a real game or show is worse than an odd extra: on an ordinary channel the name is enough, however it's written. */
    @Test fun whatIsAboutTheTeamStays() {
        for (t in listOf("Ravens Daily", "Ravens Pregame Live", "Ravens Postgame", "Inside the Ravens", "Ravens Report", "Ravens Wired", "Baltimore Ravens", "Ravens at Steelers", "Ravens Training Camp", "Ravens Country", "Ravens Talk", "Ravens Rundown")) assertTrue(t, theirs(t, ravens))
        for ((k, l) in listOf("nfl.den" to listOf("Broncos/Chiefs", "Chiefs-Broncos", "Chiefs Broncos", "Denver Broncos at Kansas City Chiefs", "Broncos @ Chiefs", "Denver Broncos", "Broncos 360", "Broncos Now", "The Broncos Hour", "Orange & Blue: Broncos", "Broncos Primetime", "Broncos Playbook", "Everything Broncos", "Best of Broncos", "Classic Broncos", "Denver's Broncos"), "nba.den" to listOf("Nuggets", "Nuggets Shootaround"), "nhl.col" to listOf("Avalanche", "Avs Live"),
            "mlb.bos" to listOf("Boston Red Sox", "Red Sox First Pitch"), "nhl.tor" to listOf("Toronto Maple Leafs", "Leafs Nation"), "nhl.det" to listOf("Detroit Red Wings"), "nba.por" to listOf("Portland Trail Blazers"), "ncaa.wis" to listOf("Wisconsin Badgers", "UW Badgers", "Iowa at Wisconsin", "Wisconsin at Iowa", "College Basketball: Wisconsin at Iowa", "Wisconsin Basketball Postgame", "Badgers Weekly")))
            for (t in l) assertTrue("$k: $t", theirs(t, sport(k).getValue(k)))
        // For children only a game: by its words, the guide's category, or the scoreboard.
        for (t in listOf("NBA: Nuggets at Celtics", "Nuggets at Celtics")) assertTrue(t, theirs(t, nuggets, "US| KIDS", "NICKELODEON")); assertFalse(theirs("Iowa at Wisconsin", badgers, "US| KIDS", "NICKELODEON"))
        assertTrue("the guide says so", theirs("Iowa at Wisconsin", badgers, "US| KIDS", "NICKELODEON", guide = "Sports event")); assertTrue("the scoreboard does", TeamMatch.theirs("Iowa at Wisconsin", badgers, null, "US| KIDS", "NICKELODEON") { true }); assertTrue(TeamMatch.theirs("Wisconsin - Iowa", badgers, null, "US| LOCALS", "LOCAL 9") { true })
        assertTrue("whatever stands before it, in a sports section", theirs("Vintage Mile High Broncos", sport("nfl.den").getValue("nfl.den"), "US| SPORTS", "ALTITUDE"))
        assertFalse(theirs("Broncos at Chiefs", nuggets))
    }

    @Test fun whatHasEndedIsNotStillOn() {
        fun item(id: String, stop: Long) = SportsItem(Channel(id, id, "c", null), SportTag.NBA, "Nuggets at Bucks", 100, stop, true, true, null)
        val a = item("a", 1_000); val b = item("b", 5_000)
        val r = AppState.SportsRows(listOf(a.channel to a.title, b.channel to b.title), listOf(a.channel to a.title, b.channel to b.title), listOf(a, b), mapOf("a" to "nba.den", "b" to "nba.den"), mapOf("a" to a, "b" to b))
        assertEquals(r, r.still(999)); r.still(1_000).let { s -> assertEquals(listOf("b"), s.teamsLive.map { it.first.streamId }); assertEquals(listOf("b"), s.teamsSoonOrLive.map { it.first.streamId }); assertEquals(listOf(b), s.now); assertEquals(setOf("b"), s.gameTeams.keys) }
        assertEquals(AppState.SportsRows(), r.still(5_000))
    }

    @Test fun aCupFinalDoesntSayTheGameIsOver() {
        assertEquals("Hibernian v Rangers", OtherEvents.title("Premier Sports Cup: Final: Hibernian v Rangers")); assertEquals("USA v Japan", OtherEvents.title("World Cup: Group A: USA v Japan"))
        assertEquals("Bellator MMA 298: Storley vs. Ward", OtherEvents.title("Bellator MMA: 298: Storley vs. Ward"))
        assertEquals("the channel on its own line, whatever colons there are", "\u25B6  Formula 1: Abu Dhabi Grand Prix" to "UK: SPORTS 2", splitLabel(GameZap.row("Formula 1: Abu Dhabi Grand Prix", "UK: SPORTS 2")))
        assertEquals("\u2605  UK: SPORTS 2" to null, splitLabel(GameZap.row("UK: SPORTS 2", null, "\u2605"))); assertEquals("Buffer" to "Normal", splitLabel("Buffer: Normal"))
    }

    @Test fun sideBySideOffersNoGameThatIsOver() {
        fun stop(id: String, vararg feeds: String) = GameStop(null, Channel(id, id, "c", null), feeds.toSet() + id, false, title = id)
        val all = listOf(stop("here", "other"), stop("over"), stop("on"), stop("on2"))
        assertEquals("not the one they're on, by any of its channels", listOf("on", "on2"), GameZap.second(all, "other", null) { it.channel.streamId == "over" }.map { it.channel.streamId })
    }

    /** A cup tie ESPN doesn't list may well be live (an early round): left alone. One it has as over is a rerun. */
    @Test fun aCupTieNobodyCanSettleIsLeftAlone() {
        val now = java.time.Instant.parse("2026-12-29T15:31:00Z").toEpochMilli(); val soccer = me.proctor.shieldplayer.game.ExtraBoard.SOCCER
        fun said(title: String, board: List<me.proctor.shieldplayer.game.BoardGame> = emptyList()) = OtherEvents.isRerun(SportsItem(Channel("s", "SKY PREMIER SPORTS 2", "c", null), SportTag.OTHER, title, now / 1000 - 1800, now / 1000 + 5400, true, false, "UK| SPORTS"), now, { true }, { if (it == soccer) board else null }) { false }
        for (t in listOf("Premier Sports Cup: Final: Hibernian v Rangers", "Scottish Cup: Brora Rangers v Hibernian", "Carabao Cup: Leeds v Fulham", "Copa del Rey: Getafe v Betis", "Hibernian v Rangers")) assertEquals(t, OtherEvents.Rerun.UNSURE, said(t))
    }
}
