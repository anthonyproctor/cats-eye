package me.proctor.shieldplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class XtreamTest {
    private fun fixture(name: String): String =
        javaClass.classLoader!!.getResource(name)!!.readText()

    private val creds = Credentials("http://example.invalid:8080", "fake user", "p@ss/word")

    @Test fun normalizeServer() {
        assertEquals("http://host:8080", Xtream.normalizeServer("host:8080"))
        assertEquals("http://host:8080", Xtream.normalizeServer("  http://host:8080/ "))
        assertEquals("https://host", Xtream.normalizeServer("https://host/"))
        assertEquals("http://host:8080", Xtream.normalizeServer("http://host:8080/player_api.php?username=x"))
        try { Xtream.normalizeServer("   "); fail() } catch (e: XtreamException) {}
    }

    @Test fun apiUrlsEncodeCredentials() {
        assertEquals(
            "http://example.invalid:8080/player_api.php?username=fake+user&password=p%40ss%2Fword",
            Xtream.apiUrl(creds)
        )
        assertEquals(
            "http://example.invalid:8080/player_api.php?username=fake+user&password=p%40ss%2Fword&action=get_live_streams",
            Xtream.apiUrl(creds, "get_live_streams")
        )
    }

    @Test fun streamUrl() {
        assertEquals(
            "http://example.invalid:8080/live/fake%20user/p%40ss%2Fword/1001.ts",
            Xtream.streamUrl(creds, "1001", "ts")
        )
        assertEquals(
            "http://example.invalid:8080/live/a/b/7.m3u8",
            Xtream.streamUrl(Credentials("http://example.invalid:8080", "a", "b"), "7", "m3u8")
        )
    }

    @Test fun authOk() { assertEquals(1, Xtream.checkAuth(fixture("auth_ok.json")).maxConnections) }

    @Test fun authBad() {
        try { Xtream.checkAuth(fixture("auth_bad.json")); fail() } catch (e: XtreamException) {
            assertTrue(e.message!!.contains("Wrong username or password")); assertEquals(ErrorKind.BAD_LOGIN, e.kind)
        }
    }

    @Test fun authExpired() {
        try { Xtream.checkAuth(fixture("auth_expired.json")); fail() } catch (e: XtreamException) {
            assertTrue(e.message!!.contains("expired"))
        }
    }

    @Test fun authNotJson() {
        try { Xtream.checkAuth("<html>nope</html>"); fail() } catch (e: XtreamException) {}
        try { Xtream.checkAuth("[]"); fail() } catch (e: XtreamException) {}
    }

    @Test fun parseCategories() {
        val c = Xtream.parseCategories(fixture("live_categories.json"))
        assertEquals(4, c.size)
        assertEquals(Category("2", "Sports & More"), c[1])
        assertEquals(Category("4", "Kids"), c[3])
    }

    @Test fun parseStreams() {
        val s = Xtream.parseStreams(fixture("live_streams.json"))
        assertEquals(6, s.size) // entry without stream_id dropped
        assertEquals(Channel("1003", "Fake Sports One", "2", 3), s[0])
        assertEquals(Channel("1002", "Fake News 2", "1", 2), s[2])
        assertEquals("http://example.invalid/logo.png", s[1].logo) // stream_icon kept when it's a URL
        assertEquals(null, s[0].logo) // empty stream_icon -> no logo
        assertEquals(Xtream.UNCATEGORIZED_ID, s[5].categoryId)
    }

    @Test fun emptyRepliesAreEmptyLists() {
        assertTrue(Xtream.parseStreams("[]").isEmpty())
        assertTrue(Xtream.parseCategories("{}").isEmpty())
    }

    @Test fun groupInServerOrderSortedByNumber() {
        val g = Xtream.group(
            Xtream.parseCategories(fixture("live_categories.json")),
            Xtream.parseStreams(fixture("live_streams.json"))
        )
        assertEquals(listOf("News", "Sports & More", "Kids", "Other"), g.map { it.category.name })
        assertEquals(listOf("Fake News HD", "Fake News 2"), g[0].channels.map { it.name })
        assertEquals(listOf("1005", "1006"), g[3].channels.map { it.streamId })
    }

    @Test fun epgUrl() {
        assertEquals(
            "http://example.invalid:8080/player_api.php?username=fake+user&password=p%40ss%2Fword&action=get_short_epg&stream_id=1001&limit=2",
            Xtream.epgUrl(creds, "1001")
        )
    }

    @Test fun duplicateIdsAreDropped() {
        val g = Xtream.group(
            listOf(Category("1", "A"), Category("1", "A again")),
            listOf(Channel("9", "X", "1", 1), Channel("9", "X dup", "1", 1))
        )
        assertEquals(1, g.size)
        assertEquals(1, g[0].channels.size)
    }

    @Test fun errorMessagesNeverContainCredentials() {
        for (json in listOf("<html>", "[]", fixture("auth_bad.json"), fixture("auth_expired.json"))) {
            try { Xtream.checkAuth(json); fail() } catch (e: XtreamException) {
                assertFalse(e.message!!.contains("fake"))
                assertFalse((e.detail ?: "").contains("fake"))
            }
        }
    }

    @Test fun redactHidesCredentials() {
        val url = Xtream.streamUrl(creds, "1001", "ts")
        val r = Xtream.redact(url)
        assertEquals("http://example.invalid:8080/<redacted>", r)
        assertFalse(r.contains("fake"))
        assertEquals("http://host/<redacted>", Xtream.redact("http://u:p@host/live/u/p/1.ts"))
        assertEquals("http://host:1/<redacted>", Xtream.redact("http://host:1?username=u&password=p"))
        assertEquals("<redacted>", Xtream.redact("garbage"))
    }

    @Test fun miniJsonBasics() {
        val v = MiniJson.parse("""{"a":[1,2.5,-3,true,false,null,"x\"yé"],"b":{}}""") as Map<*, *>
        assertEquals(listOf(1L, 2.5, -3L, true, false, null, "x\"yé"), v["a"])
        assertEquals(emptyMap<String, Any?>(), v["b"])
    }
}
