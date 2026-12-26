package me.proctor.shieldplayer.shots

import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.Tile
import me.proctor.shieldplayer.ViewOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A focused card whose name scrolls for ever, after a capture (the tests' clock stands still then): the tests go on ([setContent]). */
class EndlessNameTest : GridHarness() {
    @Test fun aLongNameDoesNotHoldTheTests() {
        val h = harness; val s = h.state
        s.setViewOptions("browse:LIVE", ViewOptions(mode = "grid", size = "S")); s.go(Tab.LIVE); h.run(800)
        h.shot("long_name", settleMs = 300)
        val (row, tile) = s.rowsCached(Tab.LIVE).firstNotNullOf { r -> r.tiles.firstOrNull { it is Tile.Live && it.channel.name.length > 40 }?.let { r to it } }
        s.browseUi(Tab.LIVE).focusKey = "${row.id}|${tile.key}"
        fresh(); s.viewOptionsAsk = true; h.run(500)
        val t = System.currentTimeMillis()
        h.key(android.view.KeyEvent.KEYCODE_BACK); h.until { focus() != null }; h.run(1_500)
        assertEquals("the long name has focus", "${row.id}|${tile.key}", focus())
        h.shot("long_name", settleMs = 300)
        h.key(android.view.KeyEvent.KEYCODE_BACK); h.until { onTabs() }
        assertTrue("the screen still answers", onTabs())
        assertNotNull(focus()); assertTrue("in seconds", System.currentTimeMillis() - t < 60_000)
    }
}
