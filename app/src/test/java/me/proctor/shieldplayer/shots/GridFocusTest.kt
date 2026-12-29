package me.proctor.shieldplayer.shots

import android.os.Looper
import android.view.KeyEvent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.ResumePoint
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.ViewOptions
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf

/**
 * Review of 1.47: rows rebuilt behind the page (no rowsVersion bump, as after the player) move the focused title to another
 * line, or take it away. Focus follows, and is never pulled from the tabs or a panel. Rows arriving above show.
 */
abstract class GridRows : GridHarness() {
    private fun <T> put(name: String, v: List<T>) = AppState::class.java.getDeclaredMethod(name, List::class.java).apply { isAccessible = true }.invoke(harness.state, v)
    protected fun recents(ids: List<String>) = put("setRecents", ids)
    protected fun resume(p: List<ResumePoint>) = put("setResume", p)
    protected fun list(tab: Tab) = harness.state.browseUi(tab)
    protected val down = KeyEvent.KEYCODE_DPAD_DOWN
    protected val ids by lazy { harness.state.guideChannels().flatMap { it.second }.map { it.streamId }.distinct().take(12) }
    /** Live in [mode], with [n] recents, and focus on the one at [at]. */
    protected fun live(mode: String, n: Int, at: Int): String {
        val h = harness
        h.state.setViewOptions("browse:LIVE", ViewOptions(mode = mode, size = "L"))
        recents(ids.take(n)); h.state.go(Tab.LIVE); h.run(1_500)
        val row = h.state.rowsCached(Tab.LIVE).first { r -> r.tiles.map { it.key }.let { k -> k.size >= n && ids.take(n).all { id -> k.any { it.endsWith(id) } } } }
        list(Tab.LIVE).focusKey = "${row.id}|${row.tiles[at].key}"
        h.state.viewOptionsAsk = true; h.run(600); h.key(KeyEvent.KEYCODE_BACK); h.run(800) // the panel closing puts focus there
        assertEquals("focus is on the title to move", list(Tab.LIVE).focusKey, focus())
        return focus()!!
    }
    /** Something in the page has focus: a press of Down or Up moves from it, by one line. */
    protected fun held(what: String, key: String) {
        assertEquals("$what: focus followed", key, focus()); assertTrue(what, !onTabs())
        assertTrue("$what: and the page has it", UiProbe.values["grid-has"] == "true")
    }
}

class GridFocusListTest : GridRows() {
    @Test fun aTitleMovesOrGoes() {
        val h = harness; val key = live("list", 6, 2)
        val v = h.state.rowsVersion
        fresh(); recents(listOf(ids[2]) + ids.take(6).minus(ids[2])); h.run(2_000)
        assertEquals("no rowsVersion bump, as after the player", v, h.state.rowsVersion)
        held("moved to the first line", key); onScreen("list")
        // Gone from the row: the title now in its place.
        fresh(); recents(ids.take(6).minus(ids[2])); h.run(2_000)
        assertNotNull(focus()); held("gone", key.substringBefore('|') + "|" + h.state.rowsCached(Tab.LIVE).first { it.id == key.substringBefore('|') }.tiles[0].key)
    }
}

class GridFocusTwiceTest : GridRows() {
    private fun after(key: String, place: Int) = key.substringBefore('|') + "|" + harness.state.rowsCached(Tab.LIVE).first { it.id == key.substringBefore('|') }.tiles[place].key
    /** The rows change again while focus is on its way back (a full run, 12/28): the title's place is the one it moved to, not the one it had. */
    @Test fun rowsThatChangeAgainAtOnce() {
        val h = harness
        for (gap in 0..9) {
            val key = live("list", 6, 2); val moved = listOf(ids[2]) + ids.take(6).minus(ids[2])
            recents(moved); repeat(gap) { h.settle(16); h.activity.window.decorView.draw(canvas) }; recents(moved + ids[7]); h.run(2_000)
            held("$gap frames apart", key)
            recents(moved.minus(ids[2]) + ids[7]); h.run(2_000); held("$gap frames apart, then gone", after(key, 0))
        }
    }
    /** A title that moves along its own line keeps the focus; when it goes, focus goes to what's in its place now. */
    @Test fun aTitleThatMovedAlongItsLine() {
        val h = harness; val key = live("grid", 9, 7)
        recents(ids.take(6) + ids[7] + ids[6] + ids[8]); h.run(2_000); assertEquals(key, focus())
        recents(ids.take(6) + ids[6] + ids[8]); h.run(2_000); held("gone", after(key, 6))
    }
    /** Focus lands on the moved title by itself, before it's put back there (as Android does): its place is still the one it moved to. */
    @Test fun focusThatGotThereByItself() {
        val h = harness; var landed = 0
        for (steps in 1..12) {
            val key = live("list", 6, 2); val name = h.state.surfLineup().first { it.streamId == ids[2] }.name; val moved = listOf(ids[2]) + ids.take(6).minus(ids[2])
            fresh(); recents(moved); h.activity.window.decorView.draw(canvas); repeat(steps) { shadowOf(Looper.getMainLooper()).runOneTask() }
            if (UiProbe.values["grid-has"] != "true") { ask(name); if (UiProbe.values["grid-has"] == "true") landed++ }
            h.run(2_000); held("moved, $steps steps", key)
            recents(moved.minus(ids[2])); h.run(2_000); held("then gone, $steps steps", after(key, 0))
        }
        println("focus got there by itself $landed times"); assertTrue("focus got there by itself", landed > 0)
    }
    private fun ask(name: String) {
        fun find(v: android.view.View): RootForTest? = v as? RootForTest ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val out = ArrayList<SemanticsNode>(); fun add(n: SemanticsNode) { out += n; n.children.forEach(::add) }
        add(find(harness.activity.window.decorView)!!.semanticsOwner.rootSemanticsNode)
        out.filter { n -> n.config.getOrNull(SemanticsActions.RequestFocus) != null && (n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).any { name in it } }
            .minByOrNull { it.boundsInRoot.top }?.config?.get(SemanticsActions.RequestFocus)?.action?.invoke()
    }
    private val canvas = android.graphics.Canvas(android.graphics.Bitmap.createBitmap(1920, 1080, android.graphics.Bitmap.Config.ARGB_8888))
}

class GridFocusGridTest : GridRows() {
    @Test fun aTitleCrossesLinesAndTheTabsKeepTheirs() {
        val h = harness; val key = live("grid", 9, 7)
        fresh(); recents(listOf(ids[7]) + ids.take(9).minus(ids[7])); h.run(2_000)
        held("moved up a line", key)
        // With focus on the tabs the same change leaves it there.
        h.key(KeyEvent.KEYCODE_BACK); h.run(400); assertTrue("on the tabs", onTabs())
        fresh(); recents(ids.take(9)); h.run(2_000)
        assertTrue("the tabs keep focus", onTabs()); assertEquals(null, focus())
        // And with the View panel open.
        h.key(down); h.key(down); h.state.viewOptionsAsk = true; h.run(800)
        fresh(); recents(ids.take(9).reversed()); h.run(2_000)
        assertEquals("the panel keeps focus", null, focus()); assertTrue(UiProbe.values["grid-has"] != "true")
    }
}

class GridLateRowsTest : GridRows() {
    /** Continue Watching arrives a moment after Home, above everything: the page goes back to its top, focus stays put. */
    @Test fun rowsArrivingAboveShow() {
        val h = harness; val s = h.state
        val points = s.resume; assertTrue("the demo has things to continue", points.isNotEmpty())
        for (mode in listOf("grid", "list")) {
            s.setViewOptions("browse:HOME", ViewOptions(mode = mode)); resume(emptyList()); s.go(Tab.HOME); h.run(2_000)
            val before = focus(); assertNotNull(before)
            val first = s.rowsCached(Tab.HOME).first { it.tiles.isNotEmpty() }.id
            resume(points); h.run(2_500)
            assertTrue("$mode: a new first row", s.rowsCached(Tab.HOME).any { it.id == AppState.CONTINUE } && first != AppState.CONTINUE)
            assertEquals("$mode: it shows", 0, list(Tab.HOME).grid.firstVisibleItemIndex)
            assertEquals("$mode: focus stays on its card", before, focus()); onScreen(mode)
        }
    }
}

/** The looks of Grid the first review of 1.47 hadn't seen on screen. */
class GridLooksShotsTest : GridHarness() {
    @Test fun shots() {
        val h = harness
        h.state.go(Tab.MOVIES); h.run(800)
        for ((name, v) in listOf("wide" to ViewOptions(mode = "grid", art = "wide"), "s" to ViewOptions(mode = "grid", size = "S"), "l" to ViewOptions(mode = "grid", size = "L"),
            "compact" to ViewOptions(mode = "grid", density = "compact"), "noinfo" to ViewOptions(mode = "grid", info = false))) {
            fresh(); h.state.setViewOptions("browse:MOVIES", v); h.run(1_000); h.shot("movies_grid_$name", settleMs = 1_500)
            onScreen(name)
        }
    }
}
