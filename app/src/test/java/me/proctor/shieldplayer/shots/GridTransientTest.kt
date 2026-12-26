package me.proctor.shieldplayer.shots

import android.os.Looper
import android.view.KeyEvent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import me.proctor.shieldplayer.LookId
import me.proctor.shieldplayer.PinHash
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.Tile
import me.proctor.shieldplayer.ViewOptions
import me.proctor.shieldplayer.sync.Profiles
import me.proctor.shieldplayer.ui.UiProbe
import me.proctor.shieldplayer.ui.spoken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf

/**
 * 1.48 (seen on a Shield, Android 11): as a menu, a panel or a page goes away with the focus in it, Android gives focus to the
 * first card, or to the tabs, before the app puts it back. The JVM's Android doesn't, so it's done here by hand, at every
 * moment from the closing press until focus is back. No key was pressed, so focus still goes back to its card.
 */
abstract class GridTransient(look: LookId, protected val mode: String) : GridLeave(look) {
    protected val ok = KeyEvent.KEYCODE_DPAD_CENTER
    protected val back = KeyEvent.KEYCODE_BACK
    private fun nodes(): List<SemanticsNode> {
        fun find(v: android.view.View): RootForTest? = v as? RootForTest ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val out = ArrayList<SemanticsNode>()
        fun add(n: SemanticsNode) { out += n; n.children.forEach(::add) }
        add(find(harness.activity.window.decorView)!!.semanticsOwner.unmergedRootSemanticsNode)
        return out.filter { it.config.getOrNull(SemanticsActions.RequestFocus) != null }
    }
    private fun name(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull().orEmpty()
    private fun ask(n: SemanticsNode?) = n?.config?.getOrNull(SemanticsActions.RequestFocus)?.action?.invoke()
    /** What Android does: focus on the first card in view, or on the tabs, with no key pressed. True when it landed. */
    protected fun strays(tabs: Boolean, tab: Tab): Boolean {
        val page = UiProbe.boxes[mode] ?: return false
        if (tabs) ask(nodes().firstOrNull { name(it).startsWith(tab.name, ignoreCase = true) && (it.boundsInRoot.top < page.top || it.boundsInRoot.left < page.left) })
        else { val titles = harness.state.rowsCached(tab).flatMap { r -> r.tiles.map { t -> when (t) { is Tile.Live -> t.channel.name; is Tile.Film -> t.movie.title; is Tile.Series -> t.show.title } } }
            ask(nodes().filter { it.boundsInRoot.top >= page.top && it.boundsInRoot.left >= page.left && titles.any { t -> spoken(t) in name(it) } }.minWithOrNull(compareBy({ it.boundsInRoot.top }, { it.boundsInRoot.left }))) }
        return if (tabs) UiProbe.values["bar-has"] == "true" else UiProbe.values["grid-has"] == "true"
    }
    /** Onto a card that isn't the first in view: some lines down and to the right. */
    protected fun onACard(tab: Tab): String {
        val h = harness
        h.state.setViewOptions("browse:${tab.name}", ViewOptions(mode = mode)); h.state.go(tab); h.run(1_200)
        enter(); repeat(3) { h.key(down) }; if (mode == "grid") repeat(2) { h.key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        return focus()!!.also { assertEquals(it, list(tab).focusKey) }
    }
    /** [open] something over the card, then close it with [close] and let focus stray at each step on its way back. */
    protected fun comesBack(what: String, tab: Tab, moments: IntProgression = 1..13 step 2, /** After a frame that's drawn: a page that opens has no cards before that. */ drawn: Boolean = false, open: () -> Unit, close: () -> Unit = { tap(back) }) {
        val key = onACard(tab)
        for (tabs in listOf(false, true)) {
            var landed = 0; var seen = ""
            for (steps in moments) {
                open(); close(); if (drawn) frames(1); repeat(steps) { shadowOf(Looper.getMainLooper()).runOneTask() }
                if (UiProbe.values["grid-has"] == "true") { harness.run(900); assertTrue("some moments were before that", steps > moments.first); break } // focus is back by now
                if (strays(tabs, tab)) landed++
                seen += "$steps: grid=${UiProbe.values["grid-has"]} bar=${UiProbe.values["bar-has"]} ${nodes().size} nodes, ${nodes().take(3).map(::name)}; "
                harness.run(900)
                val at = "$look $mode, $what, focus strayed to ${if (tabs) "the tabs" else "the first card"} $steps steps after closing"
                assertTrue("$at: focus is in the page", inPage()); assertEquals(at, key, focus()); assertEquals(at, key, list(tab).focusKey)
            }
            assertTrue("$look $mode, $what: focus did stray (${if (tabs) "tabs" else "card"}), $seen", landed > 0)
        }
        // And the viewer's own way to the tabs still is final.
        open(); close(); harness.run(900); tap(back); stays("$what, then Back")
    }
}

abstract class GridTransientMenu(look: LookId, mode: String) : GridTransient(look, mode) {
    @Test fun holdOkMenuAndViewPanel() {
        val h = harness; h.state.chooseLook(look); h.run(500)
        comesBack("Hold OK", Tab.SHOWS, open = { h.holdOk(); assertTrue("the menu has focus", UiProbe.values["grid-has"] != "true") })
        comesBack("View panel", Tab.SHOWS, open = { h.state.viewOptionsAsk = true; h.run(400) })
    }
}

abstract class GridTransientPages(look: LookId, mode: String) : GridTransient(look, mode) {
    @Test fun titlePagePlayerAndPin() {
        val h = harness; h.state.chooseLook(look); h.run(500)
        comesBack("title page", Tab.MOVIES, moments = 0..8, drawn = true, open = { h.key(ok); h.run(900); assertTrue("${h.state.screen}", h.state.screen is Screen.MovieDetail) },
            close = { var n = 0; while (h.state.screen !is Screen.Browse && n++ < 3) tap(back) })
        comesBack("player", Tab.LIVE, moments = 0..8, drawn = true, open = { h.key(ok); h.run(900); assertTrue("${h.state.screen}", h.state.screen is Screen.Player) },
            close = { var n = 0; while (h.state.screen !is Screen.Browse && n++ < 4) { tap(back); if (h.state.screen !is Screen.Browse) h.run(300) } })
        val p = h.state.addProfile("Alex"); Profiles(h.state.sync.store).setPin(p.id, PinHash.hash("1234", p.id)); h.state.renameProfile(p.id, "Alex"); h.run(500)
        comesBack("PIN pad", Tab.MOVIES, moments = 1..13 step 4, open = {
            h.state.profileSwitcher = true; h.run(400); h.key(down); h.key(ok); h.run(300)
            h.key(back); assertTrue("Back closes the PIN pad only", h.state.profileSwitcher)
            assertTrue("focus is in the menu under it, not on the page", UiProbe.values["grid-has"] != "true" && UiProbe.values["bar-has"] != "true")
        })
    }
}

/** The card focus was put back on earlier (the first one, as the page opened, or after a menu) is as strange as any other once the viewer has moved on. */
abstract class GridTransientOldPlace(mode: String) : GridTransient(LookId.CINEMATIC, mode) {
    @Test fun strayFocusOnAnOldPlace() {
        val h = harness; h.state.chooseLook(look); h.run(500)
        h.state.setViewOptions("browse:SHOWS", ViewOptions(mode = mode)); h.state.go(Tab.SHOWS); h.run(1_200); enter()
        val next = if (mode == "grid") KeyEvent.KEYCODE_DPAD_RIGHT else down
        val prev = if (mode == "grid") KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_UP
        val first = focus()!!
        for (what in listOf("the page opened", "an earlier menu")) {
            var landed = 0
            for (steps in 1..9 step 2) {
                if (what == "an earlier menu") { h.holdOk(); h.key(back); h.run(900); assertEquals("put back on the first card", first, focus()) }
                h.key(next); val key = focus()!!; assertTrue("one card on", key != first)
                h.holdOk(); tap(back); repeat(steps) { shadowOf(Looper.getMainLooper()).runOneTask() }
                val before = UiProbe.values["grid-has"] != "true"
                if (before && strays(false, Tab.SHOWS)) landed++
                h.run(900)
                val at = "$mode, after $what, focus strayed to the first card $steps steps after closing"
                assertEquals(at, key, focus()); assertEquals(at, key, list(Tab.SHOWS).focusKey); assertTrue(at, inPage())
                h.key(prev); assertEquals(first, focus())
                if (!before) break
            }
            assertTrue("$mode, after $what: focus did stray", landed > 0)
        }
    }
}

class GridTransientOldPlaceGridTest : GridTransientOldPlace("grid")
class GridTransientOldPlaceListTest : GridTransientOldPlace("list")
class GridTransientMenuGridTest : GridTransientMenu(LookId.CINEMATIC, "grid")
class GridTransientMenuListTest : GridTransientMenu(LookId.CINEMATIC, "list")
class GridTransientMenuRailTest : GridTransientMenu(LookId.RAIL, "grid")
class GridTransientMenuPillsTest : GridTransientMenu(LookId.PILLS, "grid")
class GridTransientPagesGridTest : GridTransientPages(LookId.CINEMATIC, "grid")
class GridTransientPagesListTest : GridTransientPages(LookId.CINEMATIC, "list")
