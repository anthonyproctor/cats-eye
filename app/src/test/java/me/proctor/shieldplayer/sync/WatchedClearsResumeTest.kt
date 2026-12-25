package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.Movie
import me.proctor.shieldplayer.ResumePoint
import me.proctor.shieldplayer.Show
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.18 (review C3): marking watched clears resume points in the library itself, whichever screen did it, so a
 * progress bar or a stale "Resume" never outranks a checkmark.
 */
class WatchedClearsResumeTest {
    private val movies = listOf(Movie("5", "Paper Harbor (2026)", null, null, "c", 0, "mkv", tmdb = "777"))
    private val shows = listOf(Show("8", "Comet Season (2024)", null, null, null, null, null, "c", 0))
    private fun lib(store: RecordStore, pid: String, provider: String = "acct") =
        ProfileLibrary(store, pid, CatalogView(emptyList<Channel>(), movies, shows), provider)

    @Test fun markingEpisodesWatchedClearsTheirBars() {
        val store = RecordStore("dev"); val pid = Profiles(store).add("Me").id
        val l = lib(store, pid)
        l.saveResume(ResumePoint('e', "e1", "8", 300_000, 2_400_000, 1_000, "S1:E1"))
        l.saveResume(ResumePoint('e', "e2", "8", 600_000, 2_400_000, 2_000, "S1:E2"))
        l.saveResume(ResumePoint('e', "e5", "8", 600_000, 2_400_000, 3_000, "S2:E1"))
        // "Mark watched up to here" on S1:E2 sends S1:E1 and S1:E2.
        l.setWatched(shows[0], listOf("s01e01", "s01e02"), true)
        assertNull(l.resumeFor('e', "e1"))
        assertNull(l.resumeFor('e', "e2"))
        // Later episodes keep theirs.
        assertNotNull(l.resumeFor('e', "e5"))
        assertEquals(setOf("s01e01", "s01e02"), l.watchedCodes(shows[0]))
    }

    @Test fun markingUnwatchedLeavesResumePointsAlone() {
        val store = RecordStore("dev"); val pid = Profiles(store).add("Me").id
        val l = lib(store, pid)
        l.saveResume(ResumePoint('e', "e1", "8", 300_000, 2_400_000, 1_000, "S1:E1"))
        l.setWatched(shows[0], listOf("s01e01"), false)
        assertNotNull(l.resumeFor('e', "e1"))
    }

    @Test fun anEpisodeStartedOnAnotherProviderIsClearedToo() {
        // The old screen-level fix looked up resume points by this provider's episode id, which another login's
        // episode doesn't have; the library clears by show and episode number.
        val store = RecordStore("dev"); val pid = Profiles(store).add("Me").id
        lib(store, pid, provider = "other").saveResume(ResumePoint('e', "x1", "8", 300_000, 2_400_000, 1_000, "S1:E3"))
        val l = lib(store, pid)
        assertEquals(1, l.all().size)
        l.setWatched(shows[0], listOf("s01e03"), true)
        assertTrue(l.all().isEmpty())
        assertTrue(l.continueWatching().isEmpty())
    }

    @Test fun markingAMovieWatchedClearsItsBar() {
        val store = RecordStore("dev"); val pid = Profiles(store).add("Me").id
        val l = lib(store, pid)
        l.saveResume(ResumePoint('m', "5", null, 600_000, 6_000_000, 1_000))
        l.setMovieWatched(movies[0], true)
        assertNull(l.resumeFor('m', "5"))
        assertTrue(l.movieWatched(movies[0]))
    }

    @Test fun oddCodesAreSkipped() {
        val store = RecordStore("dev"); val pid = Profiles(store).add("Me").id
        val l = lib(store, pid)
        l.saveResume(ResumePoint('e', "e1", "8", 300_000, 2_400_000, 1_000, "S1:E1"))
        l.setWatched(shows[0], listOf("special", ""), true)
        assertNotNull(l.resumeFor('e', "e1"))
    }

    @Test fun aWatchedShowInMyListLosesItsCheckWhenAnEpisodeDrops() {
        val store = RecordStore("dev"); val pid = Profiles(store).add("Me").id
        val l = lib(store, pid); val show = shows[0]; val s1 = listOf("s01e01", "s01e02")
        l.saveEpisodeList(show, s1); l.toggleShow(show); l.setWatched(show, s1, true); l.saveLatest(show, s1, 0)
        assertTrue(l.showFullyWatched(show)); assertTrue(l.newCodes(show).isEmpty())
        // A special doesn't count; the next episode does, and the ones watched stay watched.
        l.saveLatest(show, s1 + "s00e01", 0); assertTrue(l.showFullyWatched(show))
        l.saveLatest(show, s1 + "s01e03", 0)
        assertEquals(false, l.showFullyWatched(show)); assertEquals(listOf("s01e03"), l.newCodes(show)); assertEquals(s1.toSet(), l.watchedCodes(show))
        l.setWatched(show, listOf("s01e03"), true); assertTrue(l.showFullyWatched(show))
    }

    @Test fun aShowNotInMyListGoesByItsPage() {
        val store = RecordStore("dev"); val pid = Profiles(store).add("Me").id
        val l = lib(store, pid); val show = shows[0]
        l.saveEpisodeList(show, listOf("s01e01")); l.setWatched(show, listOf("s01e01"), true); l.saveLatest(show, listOf("s01e01", "s01e02"), 0)
        assertTrue(l.showFullyWatched(show))
        l.saveEpisodeList(show, listOf("s01e01", "s01e02")); assertEquals(false, l.showFullyWatched(show))
    }
}
