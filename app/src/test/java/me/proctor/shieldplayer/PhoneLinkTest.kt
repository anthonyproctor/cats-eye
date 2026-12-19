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

    // 1.38 (D9, F21): the short code typed by hand beside the QR.

    @Test fun shortCodeIsSixCrockfordSymbols() {
        val seen = HashSet<String>()
        repeat(2000) {
            val c = link().shortCode
            assertTrue(c, c.matches(Regex("[0-9ABCDEFGHJKMNPQRSTVWXYZ]{6}")))
            seen += c
        }
        assertEquals(32, PhoneLink.SHORT_ALPHABET.toSet().size)
        assertTrue("short codes repeat far too often", seen.size > 1990)
    }

    @Test fun shortCodeOpensTheSameSession() {
        val l = link()
        assertEquals(PhoneLink.Verdict.OK, l.check(lan, "/s/${l.shortCode}"))
        assertEquals(PhoneLink.Verdict.OK, l.check(lan, "/s/${l.shortCode.lowercase()}/"))
        // Crockford look-alikes are forgiven when typed: O reads as 0, I and L as 1.
        val typed = l.shortCode.replace('0', 'O').replace('1', 'L')
        assertEquals(PhoneLink.Verdict.OK, l.check(lan, "/s/$typed"))
        val wrongLast = if (l.shortCode.last() == 'A') 'B' else 'A'
        assertEquals(PhoneLink.Verdict.NOT_FOUND, l.check(lan, "/s/${l.shortCode.dropLast(1)}$wrongLast"))
        assertEquals(PhoneLink.Verdict.NOT_FOUND, l.check(lan, "/s/${l.shortCode.dropLast(1)}"))
        assertFalse(l.shortCodeMatches(null))
    }

    @Test fun shortCodeExpiresWithTheSession() {
        val l = link()
        clock += 4 * 60_000L + 59_000L
        assertEquals(PhoneLink.Verdict.OK, l.check(lan, "/s/${l.shortCode}"))
        clock += 1_000L
        assertEquals(PhoneLink.Verdict.GONE, l.check(lan, "/s/${l.shortCode}"))
    }

    @Test fun shortCodeIsSingleUseAndSpendsTheToken() {
        val l = link()
        assertEquals(PhoneLink.Verdict.OK, l.check(lan, "/s/${l.shortCode}"))
        assertTrue(l.consume())                    // the POST through the short form
        assertEquals(PhoneLink.Verdict.GONE, l.check(lan, "/s/${l.shortCode}"))
        assertEquals(PhoneLink.Verdict.GONE, l.check(lan, "/s/${l.token}"))
        assertFalse(l.consume())
    }

    @Test fun wrongShortCodesCloseTheSessionForBothForms() {
        val l = link()
        var guesses = 0
        for (c in PhoneLink.SHORT_ALPHABET) {
            val g = "$c$c$c$c$c$c"
            if (g == l.shortCode) continue
            assertEquals(PhoneLink.Verdict.NOT_FOUND, l.check(InetAddress.getByName("192.168.1.${60 + guesses}"), "/s/$g"))
            if (++guesses == PhoneLink.MAX_WRONG) break
        }
        assertEquals(PhoneLink.Verdict.GONE, l.check(lan, "/s/${l.shortCode}"))
        assertEquals(PhoneLink.Verdict.GONE, l.check(lan, "/s/${l.token}"))
    }

    @Test fun mixedWrongTriesShareOneBudget() {
        val l = link()
        repeat(PhoneLink.MAX_WRONG / 2) { l.check(lan, "/s/guess$it") }
        repeat(PhoneLink.MAX_WRONG / 2) { l.check(lan, "/s/ZZZZZ$it".take(9)) }
        assertEquals(PhoneLink.Verdict.GONE, l.check(lan, "/s/${l.shortCode}"))
    }

    @Test fun shortCodeCannotBeUsedToGuessTheToken() {
        repeat(200) {
            val l = link()
            // Drawn on its own: never part of the token, never accepted as the token, and the token never as it.
            assertFalse(l.token.uppercase().contains(l.shortCode))
            assertFalse(l.tokenMatches(l.shortCode))
            assertFalse(l.shortCodeMatches(l.token))
            assertFalse(l.shortCodeMatches(l.token.take(PhoneLink.SHORT_LEN)))
            // A token prefix or the short code with token characters appended opens nothing and burns a try.
            assertEquals(PhoneLink.Verdict.NOT_FOUND, l.check(lan, "/s/${l.shortCode}${l.token.drop(PhoneLink.SHORT_LEN)}"))
        }
        // What the short form serves (the form, then a result page) never carries the token: the form posts back
        // to the address it was opened on, with no action attribute.
        val l = link()
        val form = PhoneSignInServer.formPage()
        assertFalse(form.contains(l.token))
        assertFalse(form.contains("action="))
        assertFalse(PhoneSignInServer.subtitlesPage().contains("action="))
    }
}
