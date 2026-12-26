package me.proctor.shieldplayer.shots

import me.proctor.shieldplayer.AccentId
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.CustomSetup
import me.proctor.shieldplayer.HomeLearning
import me.proctor.shieldplayer.HomeLearningStore
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.SettingsMenu
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1.48: Settings > Appearance: Hide on a pinned row, Reset Home, and the accent over a setup file's color. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class HomeSettingsButtons148Test {
    /** With the remote: the buttons on a row, and focus after a press that takes its own button away. */
    @Test fun theButtonsOnARow() {
        val h = ShotHarness(); val s = h.state
        val down = android.view.KeyEvent.KEYCODE_DPAD_DOWN; val right = android.view.KeyEvent.KEYCODE_DPAD_RIGHT; val ok = android.view.KeyEvent.KEYCODE_DPAD_CENTER
        fun on(name: String) = UiProbe.focused[name] == true
        fun line(id: String) = s.homeRowList().indexOfFirst { it.id == id }
        s.pinRow("my_shows", 2); s.pinRow("top_rated", 4); s.pinRow("favorites", 5)
        SettingsMenu.open(s, SettingsMenu.Block.HOME_ROWS, null); h.step(1_500); h.key(right); h.step(500)
        fun to(name: String) { for (i in 0 until 60) { if (on(name)) break; h.key(down) }; assertTrue("reached $name", on(name)) }

        val shows = line("my_shows"); to("homehide:$shows"); h.key(right); assertTrue("Unpin", on("homeunpin:$shows"))
        h.key(ok); h.step(500)
        assertFalse("unpinned", "my_shows" in s.homePins); assertTrue("focus is on its Hide", on("homehide:$shows")); h.shotAll("after_unpin")
        assertTrue("still in Appearance", UiProbe.boxes.containsKey("homerow:my_shows"))
        h.key(ok); h.step(300); assertFalse("that Hide works", s.homeRowList()[shows].visible); assertTrue(on("homehide:$shows"))

        // Unpin on a row that left Home takes its line away. In the middle, the next line comes up into its place.
        fun unpin(id: String): Int { val i = line(id); to("homehide:$i"); h.key(right); assertTrue("Unpin on $id", on("homeunpin:$i")); h.key(ok); h.step(500); assertEquals(-1, line(id)); return i }
        val mid = unpin("top_rated"); assertEquals(mid, line("favorites")); assertTrue("focus is on the line that came up", on("homehide:$mid"))

        // The last line, a pinned row that left Home: Hide takes the whole line away.
        val fav = line("favorites"); assertEquals(s.homeRowList().lastIndex, fav); to("homehide:$fav"); h.key(ok); h.step(500)
        assertEquals(-1, line("favorites")); assertTrue("focus is on the line above", on("homehide:${fav - 1}")); h.shotAll("after_hide_last")

        // The last line again, with Unpin.
        s.pinRow("top_rated", 4); h.step(500); assertEquals(s.homeRowList().lastIndex, line("top_rated"))
        val end = unpin("top_rated"); assertTrue("focus is on the line above", on("homehide:${end - 1}")); assertTrue("still in Appearance", UiProbe.focused["homehide:${end - 1}"] == true && s.screen == Screen.Settings)

        to("homereset"); h.key(ok); h.step(500)
        assertFalse("nothing before the answer", s.homeRowList()[shows].visible)
        h.shotAll("reset_question"); h.keyTop(right); h.keyTop(ok); h.step(500)
        assertTrue("Reset Home: everything shows again", s.homeRowList().all { it.visible }); assertTrue(s.homePins.isEmpty())
    }
}

/** The same settings from the inside: what Hide, Reset Home and an accent leave stored. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class HomeResetAccent148Test {
    private fun home(s: AppState) = s.rows(Tab.HOME).mapNotNull { it.rowKey }

    @Test fun hideResetAndAccent() {
        val h = ShotHarness(); val s = h.state; val pid = s.sync.currentProfile!!
        val standard = home(s)
        assertTrue("$standard", "recent_shows" in standard && "recent_movies" in standard)

        // Hide on a pinned row takes it off Home.
        s.pinRow("recent_shows", 2); assertTrue("recent_shows" in home(s))
        s.showHomeRow("recent_shows", false)
        assertFalse("hidden", "recent_shows" in home(s)); assertEquals("unpinned too", emptyMap<String, Int>(), s.homePins)
        s.showHomeRow("recent_shows", true); assertTrue("and back", "recent_shows" in home(s))

        // Reset Home: order, hides and pins go; custom rows and Your Teams stay.
        HomeLearningStore(s.sync.store, pid).recordFinished(HomeLearning.Finished('l', "g", "A game", null, true, System.currentTimeMillis()))
        s.sync.store.put("p/$pid/home/config", """{"version":1,"home":["recent_movies","continue"],"custom_rows":[{"title":"Everything","type":"movies","match":"."}],"colors":{"accent":"#FF0000"}}""")
        s.refreshProfiles()
        s.showHomeRow("recent_shows", false); s.moveHomeRowUp("my_movies"); s.pinRow("recent_movies", 0)
        s.resetHome()
        assertTrue(s.homePins.isEmpty()); assertTrue(s.customConfig!!.rows.isEmpty())
        assertEquals("the standard order again", standard, home(s).filter { it in standard })
        assertEquals(1, s.customConfig!!.customRows.size)
        assertTrue("Your Teams stays, now and at the next start", s.learned.teamsAllowed && HomeLearningStore(s.sync.store, pid).state().teamsAllowed)

        // The accent picked wins over the file's color.
        assertEquals(0xFFFF0000, s.customConfig!!.accent)
        s.chooseAccent(AccentId.entries.last())
        assertNull(s.customConfig!!.accent)
        assertNull("saved too", CustomSetup.parse(s.sync.store.get("p/$pid/home/config")!!.value!!).config!!.accent)
        assertEquals(AccentId.entries.last(), s.accent)

        SettingsMenu.open(s, SettingsMenu.Block.HOME_ROWS, null); h.step(1_500)
        assertTrue("only rows that can show are listed", UiProbe.boxes.keys.none { it == "homerow:top_rated" } && UiProbe.boxes.containsKey("homerow:my_shows"))
        h.shotAll("settings_home_rows")
    }
}
