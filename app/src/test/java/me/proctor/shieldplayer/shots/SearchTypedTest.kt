package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.SearchIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.48 (Shield): "espn 2" typed a letter at a time ranked ESPN 2 first and showed ESPN+ 20, 21, 22: the row had kept its old first card. */
class SearchTypedTest : GridHarness() {
    @Test fun theBestMatchShowsAsItsTyped() {
        val h = harness; val s = h.state
        val names = (1..40).map { "ESPN+ $it" } + listOf("ESPN", "ESPN 2", "ESPN News", "ESPN U", "CNN International", "CNN")
        val index = SearchIndex(names.mapIndexed { i, n -> Channel("t$i", n, "1", i + 1) }, emptyList(), emptyList())
        me.proctor.shieldplayer.AppState::class.java.getDeclaredField("searchIndex").apply { isAccessible = true }.set(s, index)
        s.searchQuery = ""; s.searchOpenKeyboard = true; s.screen = Screen.Search; h.run(1_000); h.leaveTouchMode()
        val row by lazy { s.searchUi.rows["search:live"]!! }
        fun first() = s.searchRowsFast(s.searchQuery).first().tiles.first().key
        /** The card at the row's left edge, as laid out. */
        fun shown() = row.layoutInfo.visibleItemsInfo.first { it.offset >= 0 }.key
        fun type(code: Int) { h.press(code); h.run(600) }
        val keys = "espn".map { KeyEvent.KEYCODE_A + (it - 'a') } + KeyEvent.KEYCODE_SPACE + KeyEvent.KEYCODE_2
        for (k in keys) {
            type(k)
            assertEquals("\"${s.searchQuery}\": the first result is the one at the left edge", first(), shown())
            assertEquals("\"${s.searchQuery}\": and the row is at its start", 0 to 0, row.firstVisibleItemIndex to row.firstVisibleItemScrollOffset)
        }
        assertEquals("espn 2", s.searchQuery); assertEquals("l:t41", shown())
        // Deleting too.
        type(KeyEvent.KEYCODE_DEL); assertEquals("after deleting", first(), shown())
        // With focus in the row, typing leaves it where the viewer is.
        repeat(6) { if (s.searchUi.focusRow != "search:live") h.key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        repeat(5) { h.key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        assertEquals("focus is in the row", "search:live", s.searchUi.focusRow); assertTrue("and it has scrolled", row.firstVisibleItemIndex > 0)
        val at = shown()
        type(KeyEvent.KEYCODE_DEL); type(KeyEvent.KEYCODE_DEL); assertEquals("esp", s.searchQuery)
        assertEquals("focus keeps the row", "search:live", s.searchUi.focusRow); assertEquals("and its place", at, shown())
    }
}
