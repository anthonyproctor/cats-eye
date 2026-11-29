package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class PhoneLinkTest {
    private var clock = 1_000_000L
    private fun link() = PhoneLink(now = { clock })
    private val lan = InetAddress.getByName("192.168.1.40")

    @Test fun tokenIs128RandomBits() {
        val a = link(); val b = link()
        assertEquals(22, a.token.length)
        assertTrue(a.token.matches(Regex("[A-Za-z0-9_-]{22}")))
        assertNotEquals(a.token, b.token)
    }

    @Test fun rightTokenPassesWrongTokenFails() {
        val l = link()
        assertEquals(PhoneLink.Verdict.OK, l.check(lan, "/s/${l.token}"))
        assertEquals(PhoneLink.Verdict.OK, l.check(lan, "/s/${l.token}/"))
        val wrongLast = if (l.token.last() == 'A') 'B' else 'A'
        assertEquals(PhoneLink.Verdict.NOT_FOUND, l.check(lan, "/s/${l.token.dropLast(1)}$wrongLast"))
        assertEquals(PhoneLink.Verdict.NOT_FOUND, l.check(lan, "/s/"))
        assertEquals(PhoneLink.Verdict.NOT_FOUND, l.check(lan, "/"))
        assertFalse(l.tokenMatches(null))
    }

    @Test fun expiresAfterFiveMinutes() {
        val l = link()
        clock += 4 * 60_000L
        assertEquals(PhoneLink.Verdict.OK, l.check(lan, "/s/${l.token}"))
        clock += 60_000L
        assertTrue(l.expired)
        assertEquals(PhoneLink.Verdict.GONE, l.check(lan, "/s/${l.token}"))
        assertFalse(l.consume())
    }

    @Test fun singleUse() {
        val l = link()
        assertTrue(l.consume())
        assertFalse(l.consume())
        assertEquals(PhoneLink.Verdict.GONE, l.check(lan, "/s/${l.token}"))
    }

    @Test fun tooManyWrongTokensClosesTheSession() {
        val l = link()
        repeat(PhoneLink.MAX_WRONG) { l.check(lan, "/s/guess$it") }
        assertEquals(PhoneLink.Verdict.GONE, l.check(lan, "/s/${l.token}"))
    }

    @Test fun faviconIsNotCountedAsAGuess() {
        val l = link()
        repeat(15) { l.check(InetAddress.getByName("192.168.1.${50 + it}"), "/favicon.ico") }
        assertEquals(PhoneLink.Verdict.OK, l.check(lan, "/s/${l.token}"))
    }

    @Test fun rateLimitedPerAddress() {
        val l = link()
        repeat(PhoneLink.MAX_PER_MINUTE) { assertEquals(PhoneLink.Verdict.OK, l.check(lan, "/s/${l.token}")) }
        assertEquals(PhoneLink.Verdict.TOO_MANY, l.check(lan, "/s/${l.token}"))
        assertEquals(PhoneLink.Verdict.OK, l.check(InetAddress.getByName("192.168.1.41"), "/s/${l.token}"))
        clock += 61_000L
        assertEquals(PhoneLink.Verdict.OK, l.check(lan, "/s/${l.token}"))
    }

    @Test fun privateAddressesOnly() {
        for (ip in listOf("10.0.2.2", "172.16.0.1", "172.31.255.9", "192.168.0.10", "169.254.3.4", "127.0.0.1", "fe80::1", "fd12:3456::1", "::1"))
            assertTrue(ip, PhoneLink.isPrivate(InetAddress.getByName(ip)))
        for (ip in listOf("8.8.8.8", "172.32.0.1", "100.64.0.1", "1.1.1.1", "2001:4860:4860::8888", "192.169.0.1"))
            assertFalse(ip, PhoneLink.isPrivate(InetAddress.getByName(ip)))
        val l = link()
        assertEquals(PhoneLink.Verdict.FORBIDDEN, l.check(InetAddress.getByName("8.8.8.8"), "/s/${l.token}"))
    }

    @Test fun formParsing() {
        val f = PhoneLink.parseForm("server=http%3A%2F%2Fexample.invalid%3A8080&username=x+y&password=x%40%26%3D")!!
        assertEquals("http://example.invalid:8080", f.server)
        assertEquals("x y", f.username)
        assertEquals("x@&=", f.password)
        // first value wins, unknown fields ignored, password kept exactly (spaces included)
        val g = PhoneLink.parseForm("server=demo-public&server=evil&extra=1&username=demo&password=+a+")!!
        assertEquals("demo-public", g.server)
        assertEquals(" a ", g.password)
        assertNull(PhoneLink.parseForm("username=a&password=b"))          // no server
        assertNull(PhoneLink.parseForm("server=%ZZ"))                      // bad escape
        assertNull(PhoneLink.parseForm("server=" + "a".repeat(5000)))      // too long
    }

    @Test fun subtitleFieldsParsing() {
        val keys = setOf("apikey", "os_username", "os_password")
        assertEquals(mapOf("apikey" to "abc", "os_password" to " x "), PhoneLink.parseFields("apikey=+abc+&os_username=&os_password=+x+&evil=1", keys))
        assertNull(PhoneLink.parseFields("apikey=&os_username=", keys))         // nothing filled in
        assertNull(PhoneLink.parseFields("apikey=%ZZ", keys))
        assertTrue(PhoneSignInServer.subtitlesPage().contains("autocomplete=\"current-password\""))
    }

    @Test fun pagesEscapeText() {
        val html = PhoneSignInServer.page("<b>", "a & \"b\"", false)
        assertTrue(html.contains("&lt;b&gt;"))
        assertTrue(html.contains("a &amp; &quot;b&quot;"))
        val form = PhoneSignInServer.formPage()
        assertTrue(form.contains("autocomplete=\"username\""))
        assertTrue(form.contains("autocomplete=\"current-password\""))
        assertTrue(form.contains("home network"))
    }
}
