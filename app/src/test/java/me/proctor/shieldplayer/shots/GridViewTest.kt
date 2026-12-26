package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.LookId
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 1.47 (owner: hold OK on Shows, "Jump to a row, view…", Show as: Grid did nothing): Grid and List draw on Home, Movies,
 * Shows and Live in every Look, with focus on a card on screen, Up into the tabs, Back as on the rows, and the same
 * spot after a title's page.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
abstract class GridHarness {
    protected val harness by lazy { boot("demo-public") }
    protected fun boot(server: String) = ShotHarness(server).also { it.leaveTouchMode() }.also { it.dirOverride = java.io.File(java.io.File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile, "1.47") }
    protected fun set(tab: Tab, mode: String, h: ShotHarness = harness) = with(h.state) { setViewOptions("browse:${tab.name}", viewOptions("browse:${tab.name}").copy(mode = mode)) }
    protected fun focus() = UiProbe.values["grid-focus"]
    protected fun onScreen(what: String) {
        val b = UiProbe.boxes["focusedcard"]
        assertNotNull("$what: nothing has focus", b)
        assertTrue("$what: the focused card is on screen ($b)", b!!.top >= 0f && b.bottom <= 1080f && b.left >= 0f && b.right <= 1920f && b.height > 40f)
    }
    /** Time passes, and the screen is drawn: the harness lays out what's new only when something draws it. */
    protected fun ShotHarness.run(ms: Long) {
        val c = android.graphics.Canvas(android.graphics.Bitmap.createBitmap(1920, 1080, android.graphics.Bitmap.Config.ARGB_8888))
        repeat((ms / 100).toInt()) { settle(100); activity.window.decorView.draw(c) }
        settle(100)
    }
    protected fun ShotHarness.key(code: Int) { press(code); run(200) }
    protected fun onTabs() = UiProbe.values["hero-away"]?.contains("bar=true") == true
    /** Draws until [done], at most [ms]: how many frames fit in a second depends on how busy the Mac is. */
    protected fun ShotHarness.until(ms: Long = 20_000, done: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!done() && System.currentTimeMillis() < end) run(100) }
    protected fun fresh() { UiProbe.boxes.clear(); UiProbe.values.remove("grid-focus") }

}

class GridViewTest : GridHarness() {
    /** The report itself, through the View panel: Rows, then Grid, then List. */
    @Test fun showAsGridFromTheViewPanel() {
        val h = harness
        h.state.go(Tab.SHOWS); h.run(2_500)
        h.shot("shows_rows", settleMs = 1_500)
        h.state.viewOptionsAsk = true; h.run(800)
        h.key(KeyEvent.KEYCODE_DPAD_UP) // the harness gets its focus on the first press; the panel's first item keeps it
        h.key(KeyEvent.KEYCODE_DPAD_DOWN) // Show as
        fresh()
        h.key(KeyEvent.KEYCODE_DPAD_CENTER); h.run(1_200)
        assertEquals("grid", h.state.viewOptions("browse:SHOWS").mode)
        assertNotNull("the page draws a grid", UiProbe.boxes["grid"])
        h.shot("shows_view_panel", settleMs = 800)
        h.key(KeyEvent.KEYCODE_BACK); h.run(1_200)
        assertNotNull("focus is on a card after the panel", focus()); onScreen("grid")
        repeat(2) { h.key(KeyEvent.KEYCODE_DPAD_RIGHT) }; h.key(KeyEvent.KEYCODE_DPAD_DOWN)
        onScreen("grid, moved")
        h.shot("shows_grid", settleMs = 3_000)
        // OK opens the title, Back comes back to it.
        val at = focus()
        h.key(KeyEvent.KEYCODE_DPAD_CENTER); h.run(2_000)
        assertTrue("a title's page (${h.state.screen})", h.state.screen !is Screen.Browse)
        fresh()
        h.key(KeyEvent.KEYCODE_BACK); h.run(2_000)
        assertEquals("back on the same title", at, focus()); onScreen("grid, back")
        // List, from the same spot.
        fresh(); set(Tab.SHOWS, "list"); h.run(1_500)
        assertNotNull(UiProbe.boxes["list"]); assertEquals("the same title in the list", at, focus()); onScreen("list")
        h.shot("shows_list", settleMs = 1_500)
        // And Rows again: the hero and the rows are back.
        fresh(); set(Tab.SHOWS, "rows"); h.run(1_500)
        assertNotNull("rows again", UiProbe.boxes["rows"]); assertTrue(UiProbe.boxes["list"] == null && UiProbe.boxes["grid"] == null)
    }

    /** Hold OK on a card or a name opens the rows' menu (Grid and List had empty handlers). */
    @Test fun holdOkOpensTheMenu() {
        val h = harness
        h.state.go(Tab.SHOWS); h.run(1_500)
        for (mode in listOf("grid", "list")) {
            fresh(); set(Tab.SHOWS, mode); h.run(1_500)
            assertNotNull(focus())
            h.leaveTouchMode()
            val t = android.os.SystemClock.uptimeMillis()
            for (r in 0..1) h.activity.dispatchKeyEvent(KeyEvent(t, t + r * 500L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, r))
            h.activity.dispatchKeyEvent(KeyEvent(t, t + 600L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
            h.run(1_800) // the harness has no key-up hook: the menu's own 1.2 s fallback opens it
            assertNotNull("$mode: Hold OK opens the menu", UiProbe.boxes["holdok"])
            val at = focus(); UiProbe.values.remove("grid-focus")
            h.key(KeyEvent.KEYCODE_BACK); h.run(1_000)
            assertEquals("$mode: and Back is on the same title", at, focus())
        }
    }

    /** Only the lines on screen exist: a page of thousands of titles draws a handful of them. */
    @Test fun theGridIsLazy() {
        val h = boot("demo-large")
        h.state.go(Tab.MOVIES); h.run(1_500)
        fresh(); set(Tab.MOVIES, "grid", h); h.run(1_500)
        h.shot("movies_large_grid", settleMs = 500)
        val lines = UiProbe.boxes.keys.count { it.startsWith("gridline:") }
        assertTrue("$lines lines built", lines in 1..8)
    }
}

/** Every page in one Look: Grid (and List) is drawn, has focus, moves, and Back and Up reach the tabs. */
abstract class GridInALook(private val look: LookId, private val tab: Tab, private vararg val modes: String) : GridHarness() {
    @Test fun page() {
        val h = harness
        h.state.chooseLook(look); h.run(600)
        for (mode in modes) {
            val what = "$look $tab $mode"
            h.state.go(tab); h.run(400)
            fresh(); set(tab, mode); h.until { UiProbe.boxes[mode] != null && h.state.browseUi(tab).focusKey != null && !onTabs() }; h.run(300)
            assertNotNull("$what is drawn", UiProbe.boxes[mode])
            // Live opens on Coming Up or Leagues, whose cards aren't titles: the page's own focus key covers both.
            fun at() = h.state.browseUi(tab).focusKey
            assertNotNull("$what: something has focus", at())
            assertTrue("$what: focus is in the page", !onTabs())
            val start = at()
            repeat(4) { h.key(KeyEvent.KEYCODE_DPAD_DOWN) }
            assertTrue("$what: Down moves", at() != start && !onTabs())
            if (tab != Tab.LIVE || mode == "list") onScreen(what) // a channel card isn't measured by that name
            if (mode == "grid") h.shot("${look.name.lowercase()}_${tab.name.lowercase()}_grid", settleMs = 600)
            h.key(KeyEvent.KEYCODE_BACK); h.until { onTabs() && h.state.browseUi(tab).grid.firstVisibleItemIndex == 0 }; h.run(300)
            assertTrue("$what: Back goes to the tabs", onTabs())
            assertEquals("$what: at the top", 0, h.state.browseUi(tab).grid.firstVisibleItemIndex)
            h.key(if (look == LookId.RAIL) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_DOWN)
            if (look != LookId.RAIL && onTabs()) h.key(KeyEvent.KEYCODE_DPAD_DOWN)
            assertTrue("$what: back into the page", !onTabs())
            var n = 0; while (!onTabs() && n < 4) { h.key(if (look == LookId.RAIL) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_UP); n++ }
            assertTrue("$what: the tabs are reached from the top", onTabs())
            set(tab, "rows")
        }
    }
}

// A class a page (it was one test for all four): seconds each, and a second activity in one JVM may not get the window's focus.
class GridCinematicHomeTest : GridInALook(LookId.CINEMATIC, Tab.HOME, "grid")
class GridCinematicMoviesTest : GridInALook(LookId.CINEMATIC, Tab.MOVIES, "grid")
class GridCinematicShowsTest : GridInALook(LookId.CINEMATIC, Tab.SHOWS, "grid", "list")
class GridCinematicLiveTest : GridInALook(LookId.CINEMATIC, Tab.LIVE, "grid", "list")
class GridPillsHomeTest : GridInALook(LookId.PILLS, Tab.HOME, "grid")
class GridPillsMoviesTest : GridInALook(LookId.PILLS, Tab.MOVIES, "grid")
class GridPillsShowsTest : GridInALook(LookId.PILLS, Tab.SHOWS, "grid", "list")
class GridPillsLiveTest : GridInALook(LookId.PILLS, Tab.LIVE, "grid", "list")
class GridRailHomeTest : GridInALook(LookId.RAIL, Tab.HOME, "grid")
class GridRailMoviesTest : GridInALook(LookId.RAIL, Tab.MOVIES, "grid")
class GridRailShowsTest : GridInALook(LookId.RAIL, Tab.SHOWS, "grid", "list")
class GridRailLiveTest : GridInALook(LookId.RAIL, Tab.LIVE, "grid", "list")
