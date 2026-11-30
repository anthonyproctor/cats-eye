package me.proctor.shieldplayer

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.13 QA: Next episode across a season boundary (review M9), how Next is reached mid-episode, and the episode row's focus (item 6). */
class EpisodeQueueTest {
    private fun ep(s: Int, n: Int) = Episode("s${s}e$n", s, n, "Ep $n", "mkv", null, null, null)
    private val info = SeriesInfo(
        seasons = listOf(2, 1, 0),
        episodes = mapOf(1 to listOf(ep(1, 1), ep(1, 2)), 2 to listOf(ep(2, 2), ep(2, 1)), 0 to listOf(ep(0, 1))),
        plot = null, backdrop = null,
    )

    @Test fun theLastEpisodeOfASeasonHasANext() {
        val (queue, i) = EpisodeQueue.forEpisode(info, ep(1, 2))
        assertEquals("s1e2", queue[i].id)
        assertEquals("s2e1", queue[i + 1].id) // season 2 starts after season 1 ends
        assertEquals(listOf("s1e1", "s1e2", "s2e1", "s2e2"), queue.map { it.id })
        // The first of season 2 has season 1's last as its previous.
        val (q2, j) = EpisodeQueue.forEpisode(info, ep(2, 1))
        assertEquals("s1e2", q2[j - 1].id)
    }

    @Test fun specialsStayOnTheirOwn() {
        // Season 0 (specials) never joins the main run; playing one keeps the old one-season queue.
        val (main, _) = EpisodeQueue.forEpisode(info, ep(2, 2))
        assertTrue(main.none { it.season == 0 })
        val (sp, k) = EpisodeQueue.forEpisode(info, ep(0, 1))
        assertEquals(listOf("s0e1"), sp.map { it.id }); assertEquals(0, k)
    }

    @Test fun missingInfoFallsBackToTheSeason() {
        val season = listOf(ep(3, 1), ep(3, 2))
        val (q, i) = EpisodeQueue.forEpisode(null, ep(3, 2), season)
        assertEquals(season, q); assertEquals(1, i)
    }

    @Test fun nextIsOneKeyAway() {
        // Down from the scrub bar lands on Next episode when there is one.
        assertEquals(EpisodeQueue.Button.NEXT, EpisodeQueue.firstFocus(hasPrevious = true, hasNext = true))
        assertEquals(EpisodeQueue.Button.NEXT, EpisodeQueue.firstFocus(hasPrevious = false, hasNext = true))
        // Living room review #15: the last episode lands on Episodes (the hint's button), never Previous episode.
        assertEquals(EpisodeQueue.Button.EPISODES, EpisodeQueue.firstFocus(hasPrevious = true, hasNext = false))
        for (p in listOf(true, false)) for (n in listOf(true, false))
            assertEquals(EpisodeQueue.downHint(p, n), when (EpisodeQueue.firstFocus(p, n)) { EpisodeQueue.Button.NEXT -> "Next episode"; EpisodeQueue.Button.EPISODES -> "Episodes"; else -> "Previous episode" })
        assertEquals(EpisodeQueue.Button.EPISODES, EpisodeQueue.firstFocus(hasPrevious = false, hasNext = false))
        // Remote and keyboard skip keys jump episodes from anywhere in the player.
        assertEquals(1, EpisodeQueue.jumpFor(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertEquals(1, EpisodeQueue.jumpFor(KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD))
        assertEquals(1, EpisodeQueue.jumpFor(KeyEvent.KEYCODE_CHANNEL_UP))
        assertEquals(-1, EpisodeQueue.jumpFor(KeyEvent.KEYCODE_MEDIA_PREVIOUS))
        assertEquals(-1, EpisodeQueue.jumpFor(KeyEvent.KEYCODE_CHANNEL_DOWN))
        assertNull(EpisodeQueue.jumpFor(KeyEvent.KEYCODE_DPAD_CENTER))
    }

    @Test fun theEpisodeRowIsLeftOnlyWhenItsFocusReallyGoes() {
        // Attaching reports "no focus yet": that isn't leaving (it used to clear the row while a button kept focus).
        assertFalse(EpisodeQueue.leftRow(active = true, hadFocus = false, hasFocus = false, trayOrPicker = false))
        assertTrue(EpisodeQueue.leftRow(active = true, hadFocus = true, hasFocus = false, trayOrPicker = false))
        assertFalse(EpisodeQueue.leftRow(active = true, hadFocus = true, hasFocus = false, trayOrPicker = true))
        // The controls' timeout never hides the row while it's open, and hiding them sends focus back to the player.
        assertFalse(EpisodeQueue.controlsMayHide(playing = true, scrubbing = false, rowActive = true))
        assertTrue(EpisodeQueue.controlsMayHide(playing = true, scrubbing = false, rowActive = false))
        assertFalse(EpisodeQueue.controlsMayHide(playing = false, scrubbing = false, rowActive = false))
    }
}
