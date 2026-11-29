package me.proctor.shieldplayer

import me.proctor.shieldplayer.HomeLearning.DAY
import me.proctor.shieldplayer.HomeLearning.Finished
import me.proctor.shieldplayer.sync.RecordStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeLearningTest {
    private val t0 = 1_800_000_000_000L
    private fun show(title: String, genre: String, ep: Int, day: Int) = Finished('s', "$title-e$ep", title, genre, false, t0 + day * DAY)
    private fun movie(title: String, genre: String, day: Int) = Finished('m', title, title, genre, false, t0 + day * DAY)

    @Test fun genreThresholdCountsTitlesNotEpisodes() {
        // Ten episodes of one crime show is one crime title: no genre row yet.
        val oneShow = (1..10).map { show("Harbor", "Crime", it, it) }
        assertFalse(HomeLearning.signals(oneShow, t0 + 11 * DAY).any { it.id == "genre:crime:s" })
        // Three crime shows finished this month: "Crime Shows" with its reason.
        val three = oneShow + show("Alder", "Crime, Drama", 1, 12) + show("Ledger", "Crime", 1, 13)
        val g = HomeLearning.signals(three, t0 + 14 * DAY).first { it.id == "genre:crime:s" }
        assertEquals("Because you've watched 3 crime shows this month", g.why)
        // Older than 30 days doesn't count.
        assertFalse(HomeLearning.signals(three, t0 + 50 * DAY).any { it.id.startsWith("genre:") })
        // Because: the most-finished title, from finished watches.
        assertEquals("Harbor", HomeLearning.signals(three, t0 + 14 * DAY).first { it.id == "because" }.param)
        // Mix: mostly movies.
        val movies = (1..4).map { movie("M$it", "Action", it) } + show("S", "Drama", 1, 5)
        assertTrue(HomeLearning.signals(movies, t0 + 6 * DAY).any { it.id == "mix:movies" })
        assertFalse(HomeLearning.signals(movies.take(3), t0 + 6 * DAY).any { it.id == "mix:movies" }) // too few to judge
    }

    @Test fun signalMustHoldSevenDaysAndChangesAreRateLimited() {
        // 30 days: a busy viewer who finishes something new every day, across many genres, opening the app daily.
        val genres = listOf("Crime", "Comedy", "Sci-Fi", "Drama", "Western", "Horror")
        val history = ArrayList<Finished>()
        var s = HomeLearning.State()
        val changes = ArrayList<Long>()
        for (day in 0 until 30) {
            history += show("Show$day", genres[day % genres.size], 1, day)
            history += movie("Movie$day", genres[(day + 2) % genres.size], day)
            val now = t0 + day * DAY + 3_600_000
            val before = s.rows.map { it.id }
            s = HomeLearning.update(s, history, now, pinned = emptySet())
            if (s.rows.map { it.id } != before) changes += now
            // Nothing appears before its signal has held for 7 days.
            s.rows.forEach { r -> assertTrue("${r.id} added at day $day", r.since - (t0) >= 7 * DAY) }
        }
        assertTrue("some learning happened", changes.isNotEmpty())
        // At most one structural change in any 7-day window.
        for (i in 1 until changes.size) assertTrue("changes ${changes[i - 1]} and ${changes[i]}", changes[i] - changes[i - 1] >= 7 * DAY)
        assertTrue(s.rows.size <= HomeLearning.MAX_LEARNED)
    }

    @Test fun aClockJumpBackChangesNothingAndBecauseWaitsForTheWeeklyGate() {
        val first = (1..3).map { show("Harbor", "Crime", it, it) }
        var s = HomeLearning.State()
        for (d in 4..12) s = HomeLearning.update(s, first, t0 + d * DAY, emptySet())
        val because = s.rows.first { it.id == "because" }
        assertEquals("Harbor", because.param)
        // The clock goes back a month: no change at all.
        val back = HomeLearning.update(s, first, t0 - 30 * DAY, emptySet())
        assertEquals(s.rows, back.rows); assertEquals(s.lastChange, back.lastChange)
        // A new favorite title right after a change: "Because You Watched" keeps its subject until the gap is over.
        val more = first + (1..5).map { show("Alder", "Drama", it, 12 + it) }
        val soon = HomeLearning.update(s, more, s.lastChange + 2 * DAY, emptySet())
        assertEquals("Harbor", soon.rows.first { it.id == "because" }.param)
        val later = HomeLearning.update(soon, more, s.lastChange + (HomeLearning.CHANGE_GAP_DAYS + 1) * DAY, emptySet())
        assertEquals("Alder", later.rows.first { it.id == "because" }.param)
        assertEquals(s.rows.size, later.rows.size) // the subject change used this week's one change
    }

    @Test fun pinnedRowsNeverMoveOrDisappear() {
        // A learned row whose signal is gone for 7+ days is removed, unless it's pinned.
        val learned = HomeLearning.State(rows = listOf(HomeLearning.Learned("genre:crime:s", "Crime", "why", t0)), lastChange = t0)
        val gone = HomeLearning.update(learned, emptyList(), t0 + 8 * DAY, emptySet())
        val later = HomeLearning.update(gone, emptyList(), t0 + 16 * DAY, emptySet())
        assertTrue(later.rows.isEmpty())
        val pinned = HomeLearning.update(HomeLearning.update(learned, emptyList(), t0 + 8 * DAY, setOf("genre:crime:s")), emptyList(), t0 + 16 * DAY, setOf("genre:crime:s"))
        assertEquals(listOf("genre:crime:s"), pinned.rows.map { it.id })
        // Pinned positions hold whatever the plan says.
        val plan = listOf("featured", "continue", "my_shows", "top_rated", "genre")
        assertEquals(listOf("featured", "continue", "genre", "my_shows", "top_rated"), HomeLearning.applyPins(plan, mapOf("genre" to 2), plan.toSet()))
        // Pins persist (synced records) and round-trip.
        val store = RecordStore("dev")
        HomeLearningStore(store, "pA").pin("genre", 2)
        assertEquals(mapOf("genre" to 2), HomeLearningStore(store, "pA").pins())
        HomeLearningStore(store, "pA").reset(keepPins = true)
        assertEquals(mapOf("genre" to 2), HomeLearningStore(store, "pA").pins())
        HomeLearningStore(store, "pA").reset(keepPins = false)
        assertTrue(HomeLearningStore(store, "pA").pins().isEmpty())
    }

    @Test fun perProfileSplitAndTeamsGate() {
        val store = RecordStore("dev")
        val a = HomeLearningStore(store, "pA"); val b = HomeLearningStore(store, "pB")
        a.recordFinished(show("Harbor", "Crime", 1, 1)); a.recordFinished(Finished('l', "c.espn", "NHL: Avalanche at Stars", null, true, t0 + DAY))
        b.recordFinished(movie("Ember", "Drama", 1))
        val now = t0 + 2 * DAY
        assertEquals(listOf("Harbor", "NHL: Avalanche at Stars"), a.history(now).map { it.title }.sorted())
        assertEquals(listOf("Ember"), b.history(now).map { it.title })
        assertTrue(HomeLearning.hasTeamHistory(a.history(now), now)); assertFalse(HomeLearning.hasTeamHistory(b.history(now), now))
        a.saveState(HomeLearning.State(lastChange = 5)); assertEquals(5, a.state().lastChange); assertEquals(0, b.state().lastChange)
        // Learned rows go after My Shows; mostly-movies puts movie rows first.
        assertEquals(listOf("featured", "continue", "my_movies", "my_shows", "genre:crime:s", "recent_movies", "recent_shows"),
            HomeLearning.withLearned(listOf("featured", "continue", "my_shows", "my_movies", "recent_shows", "recent_movies"), listOf("genre:crime:s", "mix:movies"), moviesFirst = true))
    }
}
