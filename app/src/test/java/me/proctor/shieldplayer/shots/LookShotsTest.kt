package me.proctor.shieldplayer.shots

import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.DemoMode
import me.proctor.shieldplayer.LookId
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.Tile
import me.proctor.shieldplayer.VodItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 1.17 screenshots of each Look on the JVM, saved under previews/1.17 (git-ignored): Home, the show page and
 * Settings > Appearance for Cinematic, Clean pills and Library rail, and the player's controls. One app session for
 * all of them (the app keeps process-wide singletons, as on the TV), made-up demo catalog and art only.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class LookShotsTest {
    @Test fun looksAndPlayer() {
        val h = ShotHarness()
        val show = h.state.library.shows.first()
        val movie = h.state.library.movies.first { it.title.startsWith("Night of the Living Dead") }
        // Some watched state, so the ✓ Watched badges show: season 1 of the show, and one whole movie.
        val info0 = DemoMode.seriesInfo(show)!!
        h.state.setWatched(show, info0.episodes.getValue(info0.seasons.first()).map { me.proctor.shieldplayer.sync.NewEpisodes.code(it.season, it.number) }, true)
        h.state.library.movies.firstOrNull { it.title.startsWith("Copperline") }?.let { h.state.setMovieWatched(it, true) }
        // Warm the image cache once (the JVM decodes slowly), so every Look's shots show the demo art.
        for (sc in listOf(Screen.Browse(Tab.HOME), Screen.ShowDetail(show, Screen.Browse(Tab.HOME)), Screen.MovieDetail(movie, Screen.Browse(Tab.HOME)))) {
            h.state.screen = sc; h.settle(5_000)
        }
        h.state.screen = Screen.Settings; h.settle(500)
        for ((id, prefix) in listOf(LookId.CINEMATIC to "a_cinematic", LookId.PILLS to "b_pills", LookId.RAIL to "c_rail")) {
            // Clean pills is switched to while Home is up. Opening its Home fresh starts a scroll to the first row
            // that Robolectric's frame clock never finishes, which would hang the capture (not seen with the others).
            if (id == LookId.PILLS) { h.state.go(Tab.HOME); h.settle(800); h.state.chooseLook(id) }
            else { h.state.chooseLook(id); h.state.go(Tab.HOME) }
            assertTrue(h.state.lookActive)
            assertEquals(id, h.state.look)
            assertEquals(id.defaultAccent, h.state.accent)
            // Twice: the first capture lays out rows the JVM hasn't drawn yet (their art loads after it).
            h.shot("${prefix}_home", settleMs = 1_000)
            h.shot("${prefix}_home")
            // Focus on a row tile: Cinematic and Library rail's hero follows it; Clean pills widens the poster.
            val probe = me.proctor.shieldplayer.ui.UiProbe.boxes
            probe.clear()
            h.press(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            if (id == LookId.PILLS) h.press(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
            h.settle(1_500)
            h.shot("${prefix}_home_focus")
            val screenH = 1080f; val px = 2f // 960 x 540 dp at xhdpi
            // 1.22: with focus in the rows the hero stays, pinned ("hero-pinned"), showing the focused title.
            val heroBox = probe["hero"] ?: probe["hero-pinned"]
            heroBox?.let { assertTrue("hero within 55% of the screen (bottom ${it.bottom})", it.bottom <= screenH * me.proctor.shieldplayer.Looks.HERO_MAX_SHARE + 1) }
            if (id != LookId.PILLS) assertTrue("the hero is measured", heroBox != null)
            if (id == LookId.PILLS) {
                val w = probe["widecard"]
                assertTrue("the focused poster widens", w != null)
                assertTrue("widened card at most 2.1x the poster (${w!!.width})", w.width <= me.proctor.shieldplayer.ui.Dims.posterW.value * px * me.proctor.shieldplayer.Looks.WIDE_CARD_MAX + 1)
                assertTrue("and under 35% of the screen", w.width * w.height <= 1920f * 1080f * me.proctor.shieldplayer.Looks.OVERLAY_MAX_SHARE)
            }
            h.state.screen = Screen.ShowDetail(show, Screen.Browse(Tab.HOME))
            h.shot("${prefix}_show")
            h.state.screen = Screen.MovieDetail(movie, Screen.Browse(Tab.HOME))
            h.shot("${prefix}_movie")
            h.state.screen = Screen.Settings
            h.shot("${prefix}_settings_appearance")
            if (id == LookId.CINEMATIC) { // Settings > Audio sits under Appearance
                repeat(3) { h.press(android.view.KeyEvent.KEYCODE_DPAD_DOWN) }
                h.shot("settings_audio")
                assertTrue("the Audio row is on screen", me.proctor.shieldplayer.ui.UiProbe.boxes["audio"] != null)
            }
        }

        // The movie and episode player over the bundled demo clip: controls up, with and without the key hints.
        h.state.chooseLook(LookId.CINEMATIC)
        val info = DemoMode.seriesInfo(show)!!
        val eps = info.episodes.getValue(info.seasons.first())
        h.state.playVod(VodItem.Ep(show, eps, 1), 30_000)
        h.settle(6_000)
        h.press(android.view.KeyEvent.KEYCODE_INFO) // shows the controls (they hide 5 s after the last press)
        h.shot("player_overlay", settleMs = 1_200)
        h.state.hintMode = "off" // what most viewers see after their first few starts
        h.press(android.view.KeyEvent.KEYCODE_INFO)
        h.shot("player_overlay_no_hints", settleMs = 1_200)
        h.state.hintMode = "auto"

        // OK on Continue Watching (and the hero, and New Episodes) plays at once (UX review #3): a show resumes its
        // last episode in the player with no details page in between, a movie plays from where it stopped. Remote
        // focus isn't simulated on the JVM, so this calls the action the hero button and those cards call.
        h.state.screen = Screen.Browse(Tab.HOME)
        h.settle(500)
        val row = h.state.rows(Tab.HOME).first { it.id == AppState.CONTINUE }
        val series = row.tiles.first { it is Tile.Series } as Tile.Series
        h.state.playNow(series, row)
        h.settle(3_000) { h.state.screen is Screen.VodPlayer }
        val s = h.state.screen as Screen.VodPlayer
        val ep = s.item as VodItem.Ep
        assertEquals(series.resume!!.id, ep.episodes[ep.index].id)
        assertEquals(series.resume!!.positionMs, s.startMs)
        h.state.screen = Screen.Browse(Tab.HOME)
        val film = row.tiles.first { it is Tile.Film } as Tile.Film
        h.state.playNow(film, row)
        assertEquals(film.resume!!.positionMs, (h.state.screen as Screen.VodPlayer).startMs)
        h.state.screen = Screen.Browse(Tab.HOME)
        h.settle(500)
    }
}
