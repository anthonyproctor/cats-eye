package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.Movie
import me.proctor.shieldplayer.ResumePoint
import me.proctor.shieldplayer.Show
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Owner, 1.17: Hold OK > Remove from Continue Watching takes a movie or a whole show off, until it's played again. */
class ContinueWatchingTest {
    private val movies = listOf(Movie("5", "Paper Harbor (2026)", null, null, "c", 0, "mkv", tmdb = "777"))
    private val shows = listOf(Show("8", "Comet Season (2024)", null, null, null, null, null, "c", 0), Show("9", "Glass Lake (2025)", null, null, null, null, null, "c", 0))
    private fun lib(store: RecordStore, pid: String) = ProfileLibrary(store, pid, CatalogView(emptyList<Channel>(), movies, shows), "acct")

    @Test fun dismissingAShowRemovesTheWholeShowNotJustItsLatestEpisode() {
        val store = RecordStore("dev"); val pid = Profiles(store).add("Me").id
        val l = lib(store, pid)
        l.saveResume(ResumePoint('e', "e1", "8", 300_000, 2_400_000, 1_000, "S1:E1"))
        l.saveResume(ResumePoint('e', "e2", "8", 300_000, 2_400_000, 2_000, "S1:E2")) // the latest episode
        l.saveResume(ResumePoint('e', "e9", "9", 300_000, 2_400_000, 1_500, "S1:E1"))
        assertEquals(listOf("e2", "e9"), l.continueWatching().map { it.id })
        l.dismissContinue(l.continueWatching().first(), now = 3_000)
        // The show is gone: the older episode's resume point doesn't bring it back through the one-per-show rule.
        assertEquals(listOf("e9"), l.continueWatching().map { it.id })
        // The resume points stay (playing resumes), and the other show is untouched.
        assertEquals(setOf("e1", "e2", "e9"), l.all().map { it.id }.toSet())
        // Synced per profile: another TV on the same store sees it gone; another profile doesn't.
        assertEquals(listOf("e9"), lib(store, pid).continueWatching().map { it.id })
        val other = lib(store, Profiles(store).add("Them").id)
        assertTrue(other.continueWatching().isEmpty())
    }

    @Test fun playingTheShowAgainBringsItBack() {
        val store = RecordStore("dev"); val pid = Profiles(store).add("Me").id
        val l = lib(store, pid)
        l.saveResume(ResumePoint('e', "e2", "8", 300_000, 2_400_000, 2_000, "S1:E2"))
        l.dismissContinue(l.continueWatching().single(), now = 3_000)
        assertTrue(l.continueWatching().isEmpty())
        // Played again (any episode, past 30 s): back on Continue Watching, the marker cleared.
        l.saveResume(ResumePoint('e', "e3", "8", 400_000, 2_400_000, 4_000, "S1:E3"))
        assertEquals(listOf("e3"), l.continueWatching().map { it.id })
        assertTrue(store.live("p/$pid/cwhide/").isEmpty())
    }

    @Test fun moviesDismissAndComeBackTheSameWay() {
        val store = RecordStore("dev"); val pid = Profiles(store).add("Me").id
        val l = lib(store, pid)
        l.saveResume(ResumePoint('m', "5", null, 600_000, 6_000_000, 1_000))
        l.dismissContinue(l.continueWatching().single(), now = 2_000)
        assertTrue(l.continueWatching().isEmpty())
        l.saveResume(ResumePoint('m', "5", null, 700_000, 6_000_000, 3_000))
        assertEquals(listOf("5"), l.continueWatching().map { it.id })
    }

    /** Living room review #8: E2, then Next to E3 for a few seconds: the show resumes E3, not E2. */
    @Test fun theEpisodePlayedLastWinsEvenUnderThirtySeconds() {
        val store = RecordStore("dev"); val pid = Profiles(store).add("Me").id
        val l = lib(store, pid)
        l.saveResume(ResumePoint('e', "e2", "8", 1_500_000, 2_400_000, 1_000, "S1:E2"))
        l.saveResume(ResumePoint('e', "e3", "8", 12_000, 2_400_000, 2_000, "S1:E3"))
        assertEquals(listOf("e3"), l.continueWatching().map { it.id })
        assertEquals("S1:E3", l.continueWatching().single().label)
        // A first episode under 30 s with nothing else from the show still doesn't count as started.
        l.saveResume(ResumePoint('e', "e9", "9", 5_000, 2_400_000, 3_000, "S1:E1"))
        assertEquals(listOf("e3"), l.continueWatching().map { it.id })
    }
}
