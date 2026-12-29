package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.game.GameData
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1.49.2: in the Sports list, a filter pressed after coming up from a card keeps the focus; a card that goes away still hands it to its neighbour. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class SportsFilterFocusTest {
    @After fun done() { if (::h.isInitialized) h.close(); GameData.reset() }
    private lateinit var h: ShotHarness
    private fun nodes(): List<SemanticsNode> {
        fun find(v: android.view.View): RootForTest? = v as? RootForTest ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val out = ArrayList<SemanticsNode>(); fun add(n: SemanticsNode) { out += n; n.children.forEach(::add) }
        add(find(h.activity.window.decorView)!!.semanticsOwner.unmergedRootSemanticsNode); return out
    }
    private fun said(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull().orEmpty()
    private fun focused() = nodes().filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.map(::said).filter { it.isNotEmpty() }
    private fun focus(p: (String) -> Boolean) { val n = nodes().first { p(said(it)) && it.config.getOrNull(SemanticsActions.RequestFocus) != null }; n.config[SemanticsActions.RequestFocus].action!!.invoke(); h.step(400) }
    private fun open() { h = ShotHarness(); h.ready(); h.leaveTouchMode(); h.state.go(Tab.SPORTS); h.step(60_000) { h.state.sportsUi.loaded }; h.step(1_500); h.leaveTouchMode() }
    /** A card of the On now row, as TalkBack reads it. */
    private fun card(s: String) = ", on " in s && "starts in" !in s

    @Test fun aFilterKeepsTheFocus() {
        open(); val ui = h.state.sportsUi
        focus(::card); assertTrue("on a card: ${focused()}", focused().any(::card)); val was = UiProbe.values["sports_focus"]
        h.press(KeyEvent.KEYCODE_DPAD_UP); assertTrue("up to the filters: ${focused()}", UiProbe.focused.any { it.value && it.key.startsWith("pillbtn:") })
        focus { it == "Soccer" }; h.press(KeyEvent.KEYCODE_DPAD_CENTER); h.step(1_500)
        assertEquals("the filter is on", me.proctor.shieldplayer.SportTag.SOCCER, ui.chip); assertTrue("they came from a card", was != null)
        assertEquals("focus is still on it", listOf("Soccer, selected"), focused())
    }

    @Test fun aCardThatGoesHandsFocusToItsNeighbour() {
        open(); val ui = h.state.sportsUi
        focus(::card); h.press(KeyEvent.KEYCODE_DPAD_RIGHT); val key = UiProbe.values["sports_focus"]!!; val i = ui.order.indexOf(key); val next = ui.order.getOrNull(i + 1)
        assertTrue("on a card with one after it: $key in ${ui.order}", i >= 0)
        val gone = me.proctor.shieldplayer.GameGroups.group(ui.now, ui.games, ui.idle).first { it.key == key }.feeds.map { it.channel.streamId }.toSet()
        ui.idle = ui.idle.filter { it.first.streamId !in gone }; ui.now = ui.now.filter { it.channel.streamId !in gone }; h.step(1_500)
        assertTrue(key !in ui.order); assertEquals("the card now in its place", next, UiProbe.values["sports_focus"]); assertTrue("${focused()}", focused().any(::card))
    }

    /** Opening the player isn't leaving the card. */
    @Test fun playingACardKeepsItsPlace() {
        open(); val ui = h.state.sportsUi; focus(::card); val was = ui.focusedCard; assertTrue(was != null)
        h.press(KeyEvent.KEYCODE_DPAD_CENTER); h.step(3_000) { h.state.screen is me.proctor.shieldplayer.Screen.Player }; h.step(500)
        assertTrue("${h.state.screen}", h.state.screen is me.proctor.shieldplayer.Screen.Player); assertEquals(was, ui.focusedCard)
        h.state.go(Tab.HOME); h.step(500)
    }
}
