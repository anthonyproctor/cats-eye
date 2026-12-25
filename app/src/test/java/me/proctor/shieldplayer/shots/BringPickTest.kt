package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.BringCopy
import me.proctor.shieldplayer.BringState.Mode
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1.45. A class of its own: a second activity in one JVM never gets the window's focus, so its arrows go nowhere. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class BringPickTest {
    private fun focused(name: String) = UiProbe.focused[name] == true

    /** Picking on the TV with keys only, from the first screen: search, tick, count, Done. */
    @Test fun pickOnTheTv() {
        val h = ShotHarness(); val s = h.state
        val ok = KeyEvent.KEYCODE_DPAD_CENTER; val right = KeyEvent.KEYCODE_DPAD_RIGHT
        s.openBring(); h.settle(1_000); val b = s.bring!!
        // A frame is drawn before every arrow: without one there's no layout for the focus to move in.
        h.shot("start", 300, "bring"); h.settle(5_000) { focused("pillbtn:${BringCopy.PHONE}") }
        h.press(KeyEvent.KEYCODE_DPAD_DOWN); h.settle(5_000) { focused("pillbtn:${BringCopy.HERE}") }
        assertTrue("Down goes to picking on this TV", focused("pillbtn:${BringCopy.HERE}"))
        h.press(ok); h.settle(5_000) { b.mode == Mode.SEARCH }; h.settle(500)
        assertEquals(Mode.SEARCH, b.mode)
        val typed = s.visibleLiveGroups().first().channels.first().name.take(3); b.query = typed; h.shot("search_typed", 1_200, "bring")
        repeat(6) { h.press(right) }; h.press(ok); h.settle(400)
        assertEquals("OK in the results ticks", 1, b.list.toAdd.size)
        h.shot("search", 300, "bring")
        h.press(ok); h.settle(300); assertEquals("and OK again takes it out", 0, b.list.toAdd.size); h.press(ok); h.settle(300)
        h.shot("search", 300, "bring"); repeat(12) { h.press(KeyEvent.KEYCODE_DPAD_DOWN) }; h.press(ok); h.settle(300)
        assertEquals("Down on the last result stays in the results", typed, b.query)
        h.press(KeyEvent.KEYCODE_BACK); assertEquals("Back goes to the pad first", Mode.SEARCH, b.mode)
        h.press(KeyEvent.KEYCODE_BACK); h.settle(400); assertEquals(if (b.list.rows.isEmpty()) Mode.START else Mode.LIST, b.mode)
    }
}

/** 1.46: movies and shows on the TV with the arrows and OK, on the made-up catalog: a pasted list, picking, one save, Undo. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class BringTitlesShotsTest {
    private fun focused(name: String) = UiProbe.focused[name] == true

    @Test fun moviesAndShowsIntoTheLists() {
        val h = ShotHarness(); val s = h.state
        val movies = s.visibleMovies.distinctBy { it.title }.filter { !s.inMyList(me.proctor.shieldplayer.Tile.Film(it)) }; val shows = s.visibleShows.distinctBy { it.title }.filter { !s.inMyList(me.proctor.shieldplayer.Tile.Series(it)) }
        val had = s.myMovies.toList() to s.myShows.toList()
        // Settings opens on Profiles and account, which has the button.
        s.screen = me.proctor.shieldplayer.Screen.Settings; h.shot("settings_account", 1_500, "bring"); assertTrue(UiProbe.boxes.containsKey("settings:bring2"))
        s.openBring(); h.settle(1_000)
        val b = s.bring!!
        assertTrue(b.addText(s.visibleLiveGroups().first().channels.first().name))
        val given = listOf(me.proctor.shieldplayer.BringTitles.label(movies[3].title, movies[3].year), shows[1].title.uppercase(), movies[0].title, "Zebra Orchard Umbrella", shows[0].title.take(5) + "...")
        assertTrue(b.addTitles(given.joinToString("\n")))
        assertEquals("a title cut short is never ticked", null, b.titles.rows.last().pick)
        b.mode = me.proctor.shieldplayer.BringState.Mode.LIST; h.settle(1_000)
        h.shot("list_titles", 500, "bring")
        val add = UiProbe.boxes["bring_add_titles"]!!; assertTrue("the buttons fit one row (${add.right / 2})", add.right / 2 <= 960f - 20)
        b.pick(b.titles.rows.last().id, null)
        // Picking on the TV.
        b.search(forTitles = true); h.settle(600); b.query = shows[2].title.take(4); h.settle(1_500); h.shot("search_titles", 300, "bring")
        assertTrue(b.isInMyList("m:nope").not())
        h.press(KeyEvent.KEYCODE_BACK); h.settle(500)
        val want = b.titles.toAdd
        assertTrue(want.size >= 2); assertTrue(b.save()); h.settle(1_000); h.shot("saved_titles", 300, "bring")
        assertEquals("ahead of what was there, in order", want.filter { it.startsWith("m:") }.map { it.drop(2) } + had.first, s.myMovies.toList())
        assertEquals(want.filter { it.startsWith("s:") }.map { it.drop(2) } + had.second, s.myShows.toList())
        b.undo(); h.settle(600)
        assertEquals(had, s.myMovies.toList() to s.myShows.toList())
        s.closeBring()
    }
}
