package me.proctor.shieldplayer.game

import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.SportTag
import me.proctor.shieldplayer.SportsItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.49.2: a Your Teams card's score, held to its channel's delay. Made-up channels. */
class TeamCardTest {
    private val t0 = java.time.Instant.parse("2026-12-28T04:00:00Z").toEpochMilli()
    private var now = t0
    private var state = "in"
    private var detail = "0:12 - 4th"
    @After fun done() = GameData.reset()

    private fun board(id: String = "1", away: String = "Nuggets", home: String = "Bucks") =
        """{"id":"$id","date":"2026-12-28T02:00Z","status":{"type":{"state":"$state","shortDetail":"$detail"},"displayClock":"0:12","period":4},"competitions":[{"competitors":[{"homeAway":"home","score":"99","team":{"id":"h$id","abbreviation":"HHH","name":"$home","displayName":"Milwaukee $home","location":"Milwaukee"}},{"homeAway":"away","score":"101","team":{"id":"a$id","abbreviation":"AAA","name":"$away","displayName":"Denver $away","location":"Denver"}}]}]}"""
    private fun read(): List<Game> { GameData.clock = { now }; GameData.fetch = { _, _ -> """{"events":[${board()}]}""" }; return GameData.scoreboard(League.NBA, 0)!! }
    private fun item(title: String, event: Boolean = true) = SportsItem(Channel("a", "SPORTS 1", "c", null), SportTag.NBA, title, t0 / 1000 - 7200, t0 / 1000 + 1800, event, true, "US| SPORTS")
    private val game = item("NBA Basketball: Nuggets at Bucks")
    private fun card(i: SportsItem = game, delay: Long = 30_000) = TeamCard.shown(i, "Nuggets", GameData.scoreboardRead(League.NBA), delay)

    @Test fun theEndIsHeldUntilThePictureIsThere() {
        read(); assertNull("no score that old yet", card().line)
        now += 30_000; read(); assertTrue(card().line!!.endsWith("0:12 - 4th")); assertTrue(card().live)
        now += 10_000; state = "post"; detail = "Final"; read()
        card().let { assertFalse(it.over); assertTrue("still the last minute: ${it.line}", it.line!!.endsWith("0:12 - 4th")) }
        now += 30_000; card().let { assertTrue("over now", it.over); assertTrue(it.line!!.endsWith("Final")) }
        assertFalse("a channel set a minute behind isn't there", card(delay = 60_000).over)
    }

    @Test fun anEarlierGamesFinalIsNeverPutOnAnotherProgramme() {
        state = "post"; detail = "Final"; read(); now += 60_000; read(); now += 30_000
        assertTrue(card().over)
        for (t in listOf("Nuggets at Lakers", "Nuggets Postgame Live", "Denver Nuggets")) card(item(t)).let { assertNull(t, it.line); assertFalse(t, it.over) }
    }

    @Test fun aGameToComeShowsAtOnce() {
        state = "pre"; detail = "9:00 PM"; read()
        assertEquals("AAA at HHH  ·  9:00 PM", card().line); assertFalse(card().live || card().over)
    }
}
