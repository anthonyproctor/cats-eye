package me.proctor.shieldplayer.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class SetupAuthTest {
    private var now = 1_000_000L
    private fun auth() = SetupAuth({ now })

    @Test fun codeExpiresAfterFiveMinutes() {
        val a = auth(); val c = a.currentCode()
        now += SetupAuth.CODE_MS + 1
        assertEquals(SetupAuth.Result.Expired, a.tryCode(c))
        assertNotEquals(c, a.currentCode()) // a fresh code is shown
        assertTrue(a.tryCode(a.currentCode()) is SetupAuth.Result.Ok)
    }

    @Test fun codeIsSingleUse() {
        val a = auth(); val c = a.currentCode()
        assertTrue(a.tryCode(SetupAuth.pretty(c)) is SetupAuth.Result.Ok) // "4829 1355" with the space works
        assertEquals(SetupAuth.Result.Wrong, a.tryCode(c))
        assertNotEquals(c, a.currentCode())
    }

    @Test fun tenWrongCodesCloseTheSession() {
        val a = auth(); val c = a.currentCode()
        val wrong = if (c == "000000") "111111" else "000000"
        repeat(9) { assertEquals(SetupAuth.Result.Wrong, a.tryCode(wrong)) }
        assertEquals(SetupAuth.Result.Locked, a.tryCode(wrong))
        assertTrue(a.locked)
        assertEquals(SetupAuth.Result.Locked, a.tryCode(c)) // even the right code
    }

    @Test fun cookieSessionLastsThirtyMinutes() {
        val a = auth()
        val s = (a.tryCode(a.currentCode()) as SetupAuth.Result.Ok).session
        val cookie = "theme=dark; ${SetupAuth.COOKIE}=$s"
        assertTrue(a.sessionValid(cookie))
        assertTrue(a.setCookie(s).contains("HttpOnly") && a.setCookie(s).contains("Max-Age=1800"))
        assertFalse(a.sessionValid("${SetupAuth.COOKIE}=nope")); assertFalse(a.sessionValid(null))
        now += SetupAuth.SESSION_MS - 1; assertTrue(a.sessionValid(cookie))
        now += 2; assertFalse(a.sessionValid(cookie))
    }

    @Test fun mdnsAnswersOnlyForOurName() {
        val ip = InetAddress.getByName("192.168.1.42") as Inet4Address
        fun q(name: String, type: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream(); out.write(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
            name.split('.').forEach { out.write(it.length); out.write(it.toByteArray()) }; out.write(0); out.write(byteArrayOf(0, type.toByte(), 0, 1))
            return out.toByteArray()
        }
        val ans = MiniMdns.respond(q("CatsEye.local", 1), "catseye.local", ip)!!
        assertEquals("catseye.local" to "192.168.1.42", MiniMdns.parseAnswer(ans).let { it!!.first.lowercase() to it.second })
        assertTrue(MiniMdns.respond(q("catseye.local", 255), "catseye.local", ip) != null)
        assertNull(MiniMdns.respond(q("other.local", 1), "catseye.local", ip))
        assertNull(MiniMdns.respond(q("catseye.local", 28), "catseye.local", ip)) // AAAA: not ours
        assertNull(MiniMdns.respond(ans, "catseye.local", ip)) // responses are ignored
        assertEquals("catseye.local", MiniMdns.hostFor("Living Room", isHub = false, otherDevices = 0))
        assertEquals("catseye-living-room.local", MiniMdns.hostFor("Living Room", isHub = false, otherDevices = 2))
        assertEquals("catseye.local", MiniMdns.hostFor("Basement", isHub = true, otherDevices = 2))
    }
}
