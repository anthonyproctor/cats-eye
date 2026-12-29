package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.GuideFilter
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.ViewOptions
import me.proctor.shieldplayer.guide.GuideBuilder
import me.proctor.shieldplayer.guide.GuideData
import me.proctor.shieldplayer.guide.GuideRepository
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1.49.2: the guide can refresh with any screen up now, not just Settings: nothing moves, and focus stays. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class GuideRefreshPlaceTest {
    private lateinit var h: ShotHarness
    @After fun done() { if (::h.isInitialized) h.close() }
    private fun open() { h = ShotHarness(); h.ready(); h.leaveTouchMode() }
    private fun refresh() { val was = h.state.guide.data; h.state.guide.update(); h.step(30_000) { h.state.guide.data !== was && !h.state.guide.updating }; assertTrue("a new guide", h.state.guide.data !== was); h.step(1_500) }
    private fun at() = UiProbe.values["guide"]
    private fun id() = at()!!.substringBefore('@')

    @Test fun theGuideScreenKeepsItsPlace() {
        open(); h.state.screen = Screen.Guide(Screen.Browse(Tab.LIVE)); h.step(2_000); val opened = at()
        repeat(3) { h.key(KeyEvent.KEYCODE_DPAD_DOWN) }; h.key(KeyEvent.KEYCODE_DPAD_RIGHT); val was = at(); assertTrue("moved: $opened, $was", was != opened && was != null)
        refresh(); assertEquals("the same channel and time", was, at())
        h.key(KeyEvent.KEYCODE_DPAD_DOWN); assertTrue("and the remote still moves it", at() != was)
    }

    /** Sports only: a channel above it drops out of the new guide. */
    @Test fun sportsOnlyStaysOnItsChannel() {
        open(); val s = h.state; s.guideFilter = GuideFilter.SPORTS; s.screen = Screen.Guide(Screen.Browse(Tab.LIVE)); h.step(20_000) { at() != null }; h.step(2_000)
        repeat(2) { h.key(KeyEvent.KEYCODE_DPAD_DOWN) }; val was = id(); val list = s.guideChannels(GuideFilter.SPORTS).flatMap { it.second }; val i = list.indexOfFirst { it.streamId == was }; assertTrue("$was at $i", i > 0)
        val now = System.currentTimeMillis() / 1000; val b = GuideBuilder(null, now - 6 * 3600, now + 6 * 3600, null)
        list.drop(1).forEach { c: Channel -> c.epgId?.let { b.programme(it, now - 1800, now + 5400, "NFL Football: Reds at Blues", null) } }
        GuideRepository::class.java.getDeclaredMethod("setData", GuideData::class.java).apply { isAccessible = true }.invoke(s.guide, b.build(System.currentTimeMillis(), null)); h.step(3_000)
        assertTrue("the first is gone", s.guideChannels(GuideFilter.SPORTS).flatMap { it.second }.none { it.streamId == list[0].streamId })
        assertEquals("still on its channel", was, id()); s.guideFilter = GuideFilter.ALL
    }

    /** The app's own say in it: something plays, the player closes, the app comes back to the front. */
    @Test fun itWaitsForThePlayer() {
        open(); val s = h.state; val was = s.guide.data; s.guide.clock = { System.currentTimeMillis() + 13 * 3600_000L }
        val c = s.surfLineup().first(); s.play("Test", "test", listOf(c), 0); h.step(1_000); assertTrue(s.screen is Screen.Player)
        s.guide.check(); h.step(2_000); assertTrue("not while it plays", s.guide.data === was && !s.guide.updating)
        s.screen = Screen.Browse(Tab.HOME); h.step(30_000) { s.guide.data !== was }; assertTrue("as it closes", s.guide.data !== was)
        val main = listOf(java.io.File("src/main/java"), java.io.File("app/src/main/java")).first { it.isDirectory }.resolve("me/proctor/shieldplayer/MainActivity.kt").readText()
        assertTrue("and on coming back to the front", main.substringAfter("override fun onResume()").substringBefore("override fun onPause()").contains("state.guide.check()"))
    }

    @Test fun homeAndLiveKeepFocusAndPlace() {
        open()
        for ((tab, mode) in listOf(Tab.HOME to "rows", Tab.LIVE to "rows", Tab.LIVE to "grid")) {
            h.state.setViewOptions("browse:${tab.name}", ViewOptions(mode = mode)); h.state.go(tab); h.step(2_000); val ui = h.state.browseUi(tab)
            var n = 0; while ((ui.focusKey == null || n < 4) && n++ < 9) h.key(KeyEvent.KEYCODE_DPAD_DOWN)
            fun where() = listOf(ui.focusKey, ui.column.firstVisibleItemIndex, ui.column.firstVisibleItemScrollOffset, ui.grid.firstVisibleItemIndex, ui.grid.firstVisibleItemScrollOffset, UiProbe.values["bar-has"])
            h.step(1_500); val was = where(); assertTrue("$tab $mode: on a card, $was", ui.focusKey != null && UiProbe.values["bar-has"] != "true"); refresh(); assertEquals("$tab $mode", was, where())
        }
        h.state.setViewOptions("browse:LIVE", ViewOptions(mode = "rows"))
    }
}
