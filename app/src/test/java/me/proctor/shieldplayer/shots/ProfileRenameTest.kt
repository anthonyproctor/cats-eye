package me.proctor.shieldplayer.shots

import android.view.KeyEvent
import me.proctor.shieldplayer.PinHash
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.sync.HubCore
import me.proctor.shieldplayer.sync.HubTransport
import me.proctor.shieldplayer.sync.Profiles
import me.proctor.shieldplayer.sync.RecordStore
import me.proctor.shieldplayer.sync.SyncClient
import me.proctor.shieldplayer.ui.UiProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.net.InetAddress

/** 1.47: Rename on "Who's watching?", with the remote: the app's keyboard, the PIN first, blank refused, 24 characters. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class ProfileRenameTest {
    private fun focused(name: String) = UiProbe.focused[name] == true

    @Test fun renameWithTheRemote() {
        val h = ShotHarness(); val s = h.state
        h.dirOverride = java.io.File(java.io.File(System.getProperty("catseye.previews") ?: "build/previews/1.17").parentFile, "1.47")
        val c = android.graphics.Canvas(android.graphics.Bitmap.createBitmap(1920, 1080, android.graphics.Bitmap.Config.ARGB_8888))
        fun run(ms: Long) = repeat((ms / 100).toInt()) { h.settle(100); h.activity.window.decorView.draw(c) }
        fun key(code: Int) { h.press(code); run(300) }
        val ok = KeyEvent.KEYCODE_DPAD_CENTER; val down = KeyEvent.KEYCODE_DPAD_DOWN; val right = KeyEvent.KEYCODE_DPAD_RIGHT
        val me = s.profile!!
        val other = s.addProfile("Second"); Profiles(s.sync.store).setPin(other.id, PinHash.hash("1111", other.id)); s.refreshProfiles()
        s.screen = Screen.Profiles; run(1_000)
        key(KeyEvent.KEYCODE_DPAD_UP); key(down); if (!focused("pillbtn:Rename")) key(right)
        assertTrue("Rename is beside Avatar, under the person", focused("pillbtn:Rename"))
        h.shot("whos_watching", settleMs = 500)
        for (p in s.profiles) { val b = UiProbe.boxes["rename:${p.id}"]!!; assertTrue("Rename is on screen ($b)", b.right <= 1920f && b.bottom <= 1080f && b.width > 100f) }

        // The keyboard opens on the old name. Rubbed out and Done: refused, the name stays.
        key(ok)
        h.shot("rename_keyboard", settleMs = 500)
        fun clearAll() = repeat(26) { h.press(KeyEvent.KEYCODE_DEL) }
        fun done() { repeat(5) { h.press(down) }; repeat(6) { h.press(right) }; key(ok) }
        clearAll(); done()
        assertEquals("a blank name is refused", me.name, s.profile!!.name)
        assertTrue("and the field is still there, on screen", UiProbe.boxes["renamefield"]!!.let { it.bottom <= 1080f && it.height > 60f })
        // OK on the field opens the keyboard again; 26 letters typed, 24 kept.
        key(ok); repeat(26) { h.press(KeyEvent.KEYCODE_A) }; done()
        assertEquals("the name is new at once, 24 letters", "a".repeat(24), s.profile!!.name)
        assertEquals("a".repeat(24), s.profiles.first { it.id == me.id }.name)
        run(300); assertTrue("focus is back on a Rename button", focused("pillbtn:Rename"))

        // The person with a PIN: asked first, and Back changes nothing.
        s.renameProfile(me.id, "Me"); run(500)
        key(right); if (!focused("pillbtn:Rename")) key(right)
        UiProbe.boxes.remove("renamefield")
        key(ok); h.shot("rename_pin", settleMs = 500)
        assertFalse("the name isn't offered before the PIN", UiProbe.boxes.containsKey("renamefield"))
        // A wrong PIN: still no name, still asking. Back closes it and nothing has changed.
        key(right); repeat(4) { key(ok) }; run(300)
        assertFalse("a wrong PIN opens nothing", UiProbe.boxes.containsKey("renamefield"))
        assertTrue("the pad is still there", focused("pillbtn:2"))
        key(KeyEvent.KEYCODE_BACK); run(300)
        assertEquals("Second", s.profiles.first { it.id == other.id }.name)
        assertTrue("Back goes to Rename", focused("pillbtn:Rename")); assertFalse(UiProbe.boxes.containsKey("renamefield"))
        key(ok)
        repeat(4) { key(ok) } // 1 is the pad's first key
        run(500); assertTrue("the right PIN opens it", UiProbe.boxes.containsKey("renamefield")); clearAll(); h.press(KeyEvent.KEYCODE_Z); done()
        assertEquals("z", s.profiles.first { it.id == other.id }.name)
        assertEquals("the other person keeps theirs", "Me", s.profile!!.name)
    }

}

/** A class of its own: a second activity in one JVM may not get the window's focus, and the keys above need it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
class ProfileRenameSyncTest {
    /** The record a rename writes reaches the hub and the next TV, as the setup page's does. */
    @Test fun aRenameSyncsThroughTheHub() {
        val s = ShotHarness().state; val id = s.profile!!.id
        val hub = HubCore("hubA", "Hub", ByteArray(32) { it.toByte() }, System::currentTimeMillis)
        val direct = HubTransport { m, p, b, hd -> hub.handle(m, p, hd.mapKeys { it.key.lowercase() }, b, InetAddress.getByName("192.168.1.20")) }
        val here = SyncClient(s.sync.store, direct, null, System::currentTimeMillis).apply { pair(hub.currentCode(), "One") }
        val den = RecordStore("tv-two"); val there = SyncClient(den, direct, null, System::currentTimeMillis).apply { pair(hub.currentCode(), "Two") }
        here.sync(); there.sync()
        assertFalse(s.renameProfile(id, "   ")); assertFalse(s.renameProfile(id, "\u0007"))
        assertTrue(s.renameProfile(id, "  Robin  "))
        assertEquals("Robin", s.profile!!.name)
        here.sync(); there.sync()
        assertEquals("Robin", Profiles(den).list().first { it.id == id }.name)
    }
}
