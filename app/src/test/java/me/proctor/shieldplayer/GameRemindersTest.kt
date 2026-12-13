package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.31 review S2, S6, N7: game reminders (Coming Up and league pages). */
class GameRemindersTest {
    private val now = 1_800_000_000L
    private fun game(start: Long, pending: Boolean = false) =
        Reminder("game:football/nfl:401873112", "CBS", "Broncos at Jets", start, start + 3 * 3600, game = "nfl.den", tune = "77", pending = pending)
    private val show = Reminder("77", "CBS", "News", now + 3600, now + 7200)

    @Test fun hasGameAndRemoveGameByIdWhateverTheStart() {
        val l = ReminderList(listOf(game(now + 600), show))
        assertTrue(l.hasGame("game:football/nfl:401873112"))
        assertFalse(l.hasGame("77")) // a programme reminder isn't a game
        val r = l.removeGame("game:football/nfl:401873112")
        assertFalse(r.hasGame("game:football/nfl:401873112"))
        assertEquals(listOf("77"), r.items.map { it.streamId })
    }

    @Test fun jsonRoundTripKeepsGameTuneAndPending() {
        val l = ReminderList(listOf(game(now + 600), game(now + 9_000, pending = true).copy(streamId = "game:football/nfl:2"), show))
        val back = ReminderList.parse(l.toJson())
        assertEquals(l.items, back.items)
        assertEquals("nfl.den", back.items.first().game); assertEquals("77", back.items.first().tune)
        assertTrue(back.items.first { it.streamId.endsWith(":2") }.pending)
        assertFalse(l.toJson().contains("\"g\":null")) // programme reminders keep their old shape
    }

    @Test fun pendingNeverPromptsOrArmsUntilTheTimeIsKnown() {
        val placeholder = now + 30
        val l = ReminderList(listOf(game(placeholder, pending = true)))
        assertNull(l.due(now))
        assertNull(l.secondsToNext(now))
        assertNull(ReminderAlarm.nextAlarmSec(l, now))
        assertTrue(ReminderAlarm.dueNow(l, now + 30).isEmpty())
        assertEquals(1, l.pruned(now + 20 * 3600).items.size) // kept all that day
        // ESPN posts 6:20 PM: retimed, armed.
        val real = now + 8 * 3600
        val r = l.retimed(mapOf("game:football/nfl:401873112" to (real to true)))
        assertFalse(r.items.single().pending)
        assertEquals(real, r.items.single().start); assertEquals(real + 3 * 3600, r.items.single().stop)
        assertEquals(real - 120, ReminderAlarm.nextAlarmSec(r, now))
    }

    @Test fun retimedFollowsAFlexMoveAndOtherwiseChangesNothing() {
        val l = ReminderList(listOf(game(now + 600), show))
        assertSame(l, l.retimed(mapOf("game:football/nfl:401873112" to ((now + 600) to true))))
        assertSame(l, l.retimed(mapOf("77" to ((now + 1) to true)))) // never a programme reminder
        val moved = l.retimed(mapOf("game:football/nfl:401873112" to ((now + 4 * 3600) to true)))
        assertEquals(now + 4 * 3600, moved.items.first { it.isGame }.start)
    }

    @Test fun gameKeptAndOfferedFifteenMinutesAfterTheStart() {
        val l = ReminderList(listOf(game(now), show.copy(start = now, stop = now + 60)))
        val later = now + 10 * 60
        assertEquals(listOf("game:football/nfl:401873112"), l.pruned(later).items.map { it.streamId }) // the programme's 2 min are up
        assertEquals("game:football/nfl:401873112", l.pruned(later).due(later)?.streamId)
        assertEquals(1, ReminderAlarm.dueNow(l, later).size)
        assertTrue(l.pruned(now + 16 * 60).items.isEmpty())
        // The guide's "off by an hour" shift moves programme reminders, never ESPN's game times.
        assertEquals(now, l.shifted(3600).items.first { it.isGame }.start)
    }

    @Test fun reminderNamesItsGameForSportsNowsMatch() {
        val f = GameReminders.fixture(game(now))!!
        assertEquals("401873112", f.id); assertEquals("football/nfl", f.path)
        assertEquals("Jets", f.home.name); assertEquals("Broncos", f.away.name)
        assertNull(GameReminders.fixture(show))
        assertNull(GameReminders.fixture(game(now).copy(streamId = "game:f1:Bahrain GP:Race")))
    }
}
