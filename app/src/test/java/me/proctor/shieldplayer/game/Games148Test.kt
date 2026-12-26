package me.proctor.shieldplayer.game

import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.GameReminders
import me.proctor.shieldplayer.Reminder
import me.proctor.shieldplayer.SleepTimer
import me.proctor.shieldplayer.SportTag
import me.proctor.shieldplayer.SportsCard
import me.proctor.shieldplayer.SportsItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.48: nothing live while scores are held back, the companion opens only when it was asked to, and the small sports fixes. */
class Games148Test {
    private fun team(a: String, s: String?) = GameTeam(a, a, a, a, a, s, null, null)
    private val live = Odds("DEN -9.5", "51.5", "-400", "+320", "ESPN"); private val then = Odds("DEN -3.5", "47.5", "-180", "+150", "ESPN")
    private fun game(id: String, state: String, detail: String, start: Long, odds: Odds? = null) =
        Game(id, League.NFL, start, "n", "n", state, detail, null, null, team("KC", "17"), team("DEN", "24"), null, null, null, odds, null)

    @Test fun heldScoresHoldTheLinesToo() {
        val now = game("1", "in", "Q3 4:12", 1, live)
        assertNull("nothing old enough: no lines", BetsPlan.shownOdds(Betting.LINES, now, null, null))
        assertEquals("then the ones from back then", then, BetsPlan.shownOdds(Betting.LINES, now, now.copy(odds = then), null))
        assertEquals(live, BetsPlan.shownOdds(Betting.LINES, now.copy(state = "pre"), null, null))
        assertNull(BetsPlan.shownOdds(Betting.OFF, now, now, null))
        assertEquals(listOf("Showing in 12 s"), BetsPlan.held("Showing in 12 s").map { it.text })
    }

    @Test fun redZoneAndWhichGameGiveNothingAway() {
        val on = game("1", "in", "Q3 4:12", 1); val over = game("2", "post", "Final", 2); val later = game("3", "pre", "8:15 PM", 3)
        assertEquals("DEN at KC", CompanionText.redZoneRow(on, null)); assertEquals("DEN at KC", CompanionText.redZoneRow(over, null))
        assertEquals("DEN 24 · KC 17  Q3 4:12", CompanionText.redZoneRow(over, on))
        assertTrue("before kickoff there's nothing to hold", CompanionText.redZoneRow(later, null).endsWith("8:15 PM"))
        // Over, but the TV still shows its third quarter: it keeps its place among the live ones.
        assertEquals(listOf("2", "1", "3"), CompanionText.redZoneOrder(listOf(later, on.copy(startMs = 9), over)) { if (it.id == "2") on else null }.map { it.id })
        val z = java.util.TimeZone.getTimeZone("America/Denver")
        for (g in listOf(on, over)) assertEquals("DEN at KC", CompanionText.heldPickerLabel(g, null, z))
        assertEquals("DEN at KC  ·  Q3 4:12", CompanionText.heldPickerLabel(over, on, z))
    }

    @Test fun thePanelOpensOnlyWhenAsked() {
        for (m in CompanionMode.entries) for (st in CompanionStyle.entries)
            assertEquals("$m $st", m == CompanionMode.ANY_SPORTS && st != CompanionStyle.CHIP, CompanionRules.redZoneOpens(m, st))
        assertFalse("closed, then the guide updates: still closed", CompanionRules.openAfterMatch(open = false, manual = false, keep = false, same = true, opens = true))
        assertTrue("and open stays open", CompanionRules.openAfterMatch(true, false, false, true, false))
        assertTrue("another game: what the settings say", CompanionRules.openAfterMatch(false, false, false, false, true))
        assertTrue(CompanionRules.openAfterMatch(false, true, false, true, false)); assertTrue(CompanionRules.openAfterMatch(false, false, true, false, false))
    }

    @Test fun sleepTimerGoesAllTheWayRound() {
        val now = 1_800_000_000_000L
        fun cycle(episode: Boolean): List<Int?> { val out = ArrayList<Int?>(); var at: Long? = null; var end = false
            do { val n = SleepTimer.next(at, end, episode, now); out += n; end = n == SleepTimer.EPISODE_END; at = n?.takeIf { !end }?.let { now + it * 60_000L } } while (n != null && out.size < 9)
            return out }
        assertEquals("live TV", listOf(15, 30, 60, 90, null), cycle(false))
        assertEquals("a show", listOf(15, 30, 60, 90, SleepTimer.EPISODE_END, null), cycle(true))
        assertEquals("90 says 90", 90, SleepTimer.minutesLeft(now + 90 * 60_000L, now)); assertEquals(90, SleepTimer.minutesLeft(now + 90 * 60_000L, now + 400))
        assertEquals(1, SleepTimer.minutesLeft(now + 5_000, now))
    }

    @Test fun anF1ReminderFindsItsRace() {
        val r = Reminder("game:f1:Bahrain GP:Race", "ESPN 2", "Bahrain GP Race", 100, 200, game = "f1")
        assertEquals("Bahrain GP", GameReminders.f1Race(r))
        assertNull(GameReminders.f1Race(r.copy(streamId = "game:football/nfl:401"))); assertNull(GameReminders.f1Race(r.copy(game = null)))
        fun card(t: String) = SportsCard(null, listOf(SportsItem(Channel("7", "US: ESPN 2", "", null), SportTag.entries.first(), t, 100, 200, false, false, null)))
        val f1 = card("Formula 1: Bahrain Grand Prix, Race")
        assertEquals(f1, LiveLink.cardForF1(GameReminders.f1Race(r)!!, listOf(card("College Basketball"), f1)))
    }

    @Test fun onlyTheNflHasTheNflsVideos() {
        assertTrue("NFL" in HighlightSearch.where(SportLeague.NFL))
        for (l in SportLeague.entries - SportLeague.NFL) assertFalse("$l", "NFL" in HighlightSearch.where(l))
    }
}
