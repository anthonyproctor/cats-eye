package me.proctor.shieldplayer.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import me.proctor.shieldplayer.shots.setContent
import androidx.compose.runtime.mutableStateOf
import me.proctor.shieldplayer.Tmdb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Review 1.22 B-B1: while the remote skims a row (not rested), the hero's TMDB details are the focused title's own (from
 * what this run already looked up) or none, never the last rested title's logo, overview, runtime or IMDb id.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HeroSkimTest {
    private fun details(id: String, logo: String, imdb: String) =
        Tmdb.Details(id, logo, null, null, "overview $id", 2020, 100, "PG", listOf("Drama"), emptyList(), emptyList(), null, imdb)

    @Test fun skimmingNeverShowsThePreviousTitlesDetails() {
        val a = details("1", "logoA", "tt0000001")
        val b = details("2", "logoB", "tt0000002")
        Tmdb.remember(Tmdb.peekKey(false, null, "Title A", 2001), a)
        val title = mutableStateOf("Title A")
        val ready = mutableStateOf(true)
        var seen: Tmdb.Details? = null
        val act = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        act.setContent { seen = rememberTmdb(false, null, title.value, if (title.value == "Title A") 2001 else 2002, ready = ready.value) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("logoA", seen?.logo) // rested on A (already looked up)

        // Skim to B, never looked up: nothing, not A's.
        ready.value = false; title.value = "Title B"
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(seen)

        // B was looked up earlier in this run: its own details at once, while still skimming.
        Tmdb.remember(Tmdb.peekKey(false, null, "Title B", 2002), b)
        title.value = "Title A"; shadowOf(Looper.getMainLooper()).idle()
        assertEquals("tt0000001", seen?.imdbId)
        title.value = "Title B"; shadowOf(Looper.getMainLooper()).idle()
        assertEquals("logoB", seen?.logo)
        assertEquals("tt0000002", seen?.imdbId)
    }
}
