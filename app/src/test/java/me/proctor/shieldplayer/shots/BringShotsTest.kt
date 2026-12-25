package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.BringCopy
import me.proctor.shieldplayer.BringState.Mode
import me.proctor.shieldplayer.ChannelEdits
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.ui.BringSizes
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1.45 Bring your favorites on the TV with only the arrows, OK and Back, on the made-up catalog; sizes as in spec.md "1.45". */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class BringShotsTest {
    private val px = 2f
    private fun focused(name: String) = UiProbe.focused[name] == true

    @Test fun listOnTheTvStartToUndo() {
        val h = ShotHarness(); val s = h.state
        val ok = KeyEvent.KEYCODE_DPAD_CENTER
        val names = s.visibleLiveGroups().filter { !ChannelEdits.isCustom(it.category.id) }.flatMap { it.channels }.map { it.name }.distinct()
        assertTrue("the made-up lineup has channels", names.size > 12)
        val before = s.favorites
        s.openBring(); h.settle(1_000)
        assertEquals(Screen.BringFavorites, s.screen)
        assertTrue("the phone leads", focused("pillbtn:${BringCopy.PHONE}"))
        h.shot("start", 500, "bring")
        val b = s.bring!!

        // The list as the phone sends it: names, one nobody has, one repeat.
        val given = listOf(names[7], names[2], names[9], names[4]).filter { it !in s.favorites.mapNotNull { id -> s.visibleLiveGroups().flatMap { g -> g.channels }.firstOrNull { c -> c.streamId == id }?.name } }
        assertTrue(b.addText((given + "Zebra Knitting Channel" + given.first()).joinToString("\n"))); b.mode = Mode.LIST; h.settle(1_000)
        assertEquals(given.size + 1, b.list.rows.size)
        assertTrue("Add has focus", focused("pillbtn:${BringCopy.add(b.list.toAdd.size)}"))
        h.shot("list", 500, "bring") // boxes are measured on a drawn frame
        assertTrue("rows are ${BringSizes.ROW_DP} dp", UiProbe.boxes["bring_row0"]!!.height / px >= BringSizes.ROW_DP - 0.5f)
        // Down to the first row, OK leaves it out, OK again puts it back.
        h.press(KeyEvent.KEYCODE_DPAD_DOWN); h.press(ok); assertFalse(b.list.rows[0].on); h.press(ok); assertTrue(b.list.rows[0].on)
        // The missing one asks: search is first.
        repeat(given.size) { h.press(KeyEvent.KEYCODE_DPAD_DOWN) }; h.press(ok); h.settle(600)
        h.shot("missing", 300, "bring")
        assertNotNull(UiProbe.boxes["bring_which"]); assertTrue(focused("pillbtn:${BringCopy.SEARCH}"))
        h.press(ok); h.settle(800); assertEquals(Mode.SEARCH, b.mode); assertNotNull(b.searchFor)
        b.query = names[11].take(4); h.settle(1_200); h.shot("search_one", 300, "bring")
        h.press(KeyEvent.KEYCODE_BACK); h.settle(500); assertEquals(Mode.LIST, b.mode)

        // Save, in order after what was there; then Undo.
        val want = b.list.toAdd
        repeat(8) { h.press(KeyEvent.KEYCODE_DPAD_UP) }; UiProbe.focused.clear()
        assertTrue(b.save()); h.settle(1_000)
        assertEquals(Mode.SAVED, b.mode); assertEquals(before + want, s.favorites)
        h.shot("saved", 300, "bring")
        assertTrue(b.saved!!.isNotEmpty()); assertTrue(focused("pillbtn:Done"))
        h.press(KeyEvent.KEYCODE_DPAD_DOWN); h.press(ok); h.settle(800)
        assertEquals("undone", before, s.favorites); assertEquals(Mode.LIST, b.mode)

        h.press(KeyEvent.KEYCODE_BACK); h.settle(400); assertEquals(Mode.START, b.mode); h.shot("start_with_list", 300, "bring")
        h.press(KeyEvent.KEYCODE_BACK); h.settle(800)
        assertEquals(Screen.Settings, s.screen); assertNull("nothing is left of it", s.bring)
        assertEquals(before, s.favorites)
        h.shot("settings", 500, "bring")
    }

    /** The code on screen, a question with choices, and what the profile hides never comes back. */
    @Test fun phoneCodeQuestionsAndHidden() {
        val h = ShotHarness(); val s = h.state
        s.openBring(); h.settle(600)
        val b = s.bring!!
        h.press(KeyEvent.KEYCODE_DPAD_CENTER); h.settle(1_500)
        assertEquals(Mode.PHONE, b.mode)
        if (b.url != null) { // this computer has a network
            // A stand-in address: the shot never shows this computer's own.
            val (u, su) = b.url to b.shortUrl
            b.url = "http://192.0.2.10:8765/s/made-up-address-for-shot"; b.shortUrl = "http://192.0.2.10:8765/s/7K2M4Q"; h.shot("phone", 500, "bring")
            assertTrue("QR", UiProbe.boxes["bring_qr"]!!.width / px >= BringSizes.QR_DP - 0.5f)
            assertTrue("one line", UiProbe.boxes["bring_url"]!!.height / px < 30)
            b.phoneOpened = true; h.shot("phone_open", 500, "bring"); b.url = u; b.shortUrl = su
        }
        b.phoneOn = false; h.settle(500); assertNull(b.link); h.shot("phone_gone", 300, "bring"); assertTrue(focused("pillbtn:${BringCopy.NEW_CODE}") || b.noNet)
        // Two that could be meant.
        val hits = s.visibleLiveGroups().flatMap { g -> g.channels.map { me.proctor.shieldplayer.BringHit(it.streamId, it.name, g.category.name) } }.distinctBy { it.id }
        b.change { it.plus(listOf("NBC" to me.proctor.shieldplayer.BringMatch(null, hits.take(3), 14), "Fox" to me.proctor.shieldplayer.BringMatch(null, hits.drop(3).take(2)))) { false } }
        b.mode = Mode.LIST; h.settle(800)
        assertTrue("the questions lead", focused("pillbtn:${BringCopy.pickNext(2)}"))
        h.shot("list_questions", 300, "bring")
        h.press(KeyEvent.KEYCODE_DPAD_CENTER); h.settle(600); h.shot("which", 300, "bring")
        val box = UiProbe.boxes["bring_which"]!!
        assertTrue("the question fits (${box.top / px}..${box.bottom / px})", box.top >= 20 * px && box.bottom <= 520 * px)
        h.press(KeyEvent.KEYCODE_DPAD_CENTER); h.settle(600)
        assertEquals("the next question comes by itself", 1, b.list.open.size)
        h.press(KeyEvent.KEYCODE_DPAD_CENTER); h.settle(600)
        assertEquals(0, b.list.open.size); assertTrue("then Add has focus", focused("pillbtn:${BringCopy.add(b.list.toAdd.size)}"))
        s.closeBring()
        // Hidden: not found, with nothing said about it.
        val c = s.visibleLiveGroups().flatMap { it.channels }.first { x -> s.visibleLiveGroups().flatMap { it.channels }.count { it.name == x.name } == 1 }
        s.openBring(); h.settle(300); s.bring!!.addText(c.name); assertEquals(c.name, s.bring!!.list.rows.single().hit?.name)
        s.closeBring(); s.hideChannel(c); h.settle(500)
        s.openBring(); h.settle(300); s.bring!!.addText(c.name)
        assertTrue("a hidden channel is never offered", s.bring!!.list.rows.single().options.none { it.id == c.streamId || it.name == c.name })
        // Picked before it was hidden: not saved either.
        val had = s.favorites
        s.bring!!.toggle(me.proctor.shieldplayer.BringHit(c.streamId, c.name, "x")); s.bring!!.save(); assertEquals(had, s.favorites)
    }
}
