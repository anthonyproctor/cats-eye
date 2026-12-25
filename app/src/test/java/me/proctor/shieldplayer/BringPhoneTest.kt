package me.proctor.shieldplayer

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder

/** 1.45: the phone's side of Bring your favorites over the real server on loopback: the flow, its limits and what it never shows. */
class BringPhoneTest {
    private var clock = 1_000_000L
    private val lan = InetAddress.getByName("192.168.1.40"); private val lan2 = InetAddress.getByName("192.168.1.41")
    private val added = ArrayList<List<String>>(); private val addedTitles = ArrayList<List<String>>()
    private val chans = listOf("US: ESPN HD", "US: CNN HD", "NBC 4 SPRINGFIELD", "NBC 7 DENVER", "US: A&E <b>HD</b>").mapIndexed { i, n -> Channel("98765$i", n, "c", null, epgId = "epg-PLANTED.$i") }
    private val b = BringState({ BringMatcher(chans.map { it to "US| ALL" }, "US", "Denver") }, { false }, { ids -> added += ids; me.proctor.shieldplayer.sync.ProfileLibrary.Added(ids.map { "k$it" }, emptyList()) }, {}, { it() },
        titleSource = { TitleMatcher(listOf(Movie("4242", "Copper Valley (2026)", null, null, "c", 0, "mp4"), Movie("4243", "Nightjar (2018)", null, null, "c", 0, "mp4")).map { it to "MOVIES" }, listOf(Show("4244", "Nightjar (2018)", null, null, null, null, null, "c", 0) to "SERIES")) },
        titleSaver = { ids -> addedTitles += ids; ids.map { "p/x/$it" } })
    private var srv: PhoneSignInServer? = null

    @After fun stop() { srv?.stop() }

    private fun serve(kind: PhoneSignInServer.Kind = PhoneSignInServer.Kind.FAVORITES): PhoneSignInServer {
        b.startPhone()
        val link = PhoneLink(stayMs = PhoneLink.STAY_MS)
        b.link = link
        return PhoneSignInServer(link, kind, b) { java.util.concurrent.CompletableFuture.completedFuture(null) }.also { srv = it; assertTrue(it.start(InetAddress.getByName("127.0.0.1"))) }
    }

    private class R(val code: Int, val body: String, val location: String?, val headers: Map<String, List<String>>)
    private fun http(url: String, vararg form: Pair<String, String>, raw: String? = null): R {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false; c.connectTimeout = 5_000; c.readTimeout = 10_000
        val body = raw ?: form.takeIf { it.isNotEmpty() }?.joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }
        if (body != null) { c.doOutput = true; c.requestMethod = "POST"; c.outputStream.use { it.write(body.toByteArray()) } }
        val code = c.responseCode
        return R(code, (if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty(), c.getHeaderField("Location"), c.headerFields.filterKeys { it != null })
    }
    private fun v() = "v" to b.version.toString()

    @Test fun fromTheCodeToSaved() {
        val s = serve(); val u = s.url!!
        val ask = http(u)
        assertEquals(200, ask.code); assertTrue(ask.body.contains("Bring your favorites")); assertTrue("the TV knows the phone is there", b.phoneOpened)
        assertTrue(http(u, "act" to "send", "names" to "  \n").body.contains("Type at least one channel"))
        val sent = http(u, "act" to "send", "names" to "espn\nNBC\nZebra <script>\nCNN\n")
        assertEquals(303, sent.code); assertTrue("back to the same address: ${sent.location}", u.endsWith(sent.location!!))
        assertEquals("the TV shows the list", BringState.Mode.LIST, b.mode)
        val check = http(u).body
        assertTrue(check, check.contains("2 found. 1 to pick. 1 not found."))
        assertTrue(check.contains("NBC 7 DENVER")); assertTrue(check.contains("Zebra &lt;script&gt;")); assertFalse(check.contains("<script"))
        // Another name for the missing one, one more channel, and looked at before it's added.
        val again = http(u, v(), "act" to "save", "c2" to "0", "k1" to "1", "k4" to "1", "f3" to "A&E", "names" to "")
        assertTrue(again.body.contains("Check the new ones")); assertTrue(added.isEmpty())
        assertTrue(again.body.contains("A&amp;E &lt;b&gt;HD&lt;/b&gt;"))
        val done = http(u, v(), "act" to "save", "c2" to "0", "k1" to "1", "c3" to "0") // CNN unticked; one close match is still a question
        assertTrue(done.body, done.body.contains("Added 3 channels to your favorites."))
        assertEquals(listOf(listOf("987650", "987653", "987654")), added)
        assertEquals(BringState.Mode.SAVED, b.mode)
        val after = http(u)
        assertEquals(410, after.code); assertTrue(after.body.contains("All done here"))
        assertEquals("once only", 410, http(u, v(), "act" to "save", "k1" to "1").code); assertEquals(1, added.size)
        // No ids, guide ids, script or outside address in any page.
        listOf(ask, again, done, after).map { it.body }.plus(check).forEach { p ->
            listOf("98765", "PLANTED", "<script", "javascript:", "http://", "https://", "src=", "action=").forEach { assertFalse("$it in a page", p.contains(it)) }
        }
        assertTrue(ask.headers["Content-Security-Policy"]!!.single().startsWith("default-src 'none'")); assertEquals("no-store", ask.headers["Cache-Control"]!!.single())
    }

    /** 1.46: both boxes at once, titles only, a question about one, and one save for all. */
    @Test fun moviesAndShowsInTheSecondBox() {
        val u = serve().url!!
        assertTrue(http(u).body.let { it.contains("Movies and shows (optional)") && it.contains("name=\"titles\"") })
        assertEquals(303, http(u, "act" to "send", "names" to "", "titles" to "copper valley (2026)\nNightjar\nZebra <b>Orchard</b>").code)
        assertEquals(0, b.list.rows.size); assertEquals(3, b.titles.rows.size)
        http(u, v(), "act" to "again", "k1001" to "1", "names" to "espn")
        val check = http(u).body
        assertTrue(check, check.contains("2 found. 1 to pick. 1 not found.")); assertTrue(check.contains("Zebra &lt;b&gt;Orchard")); assertFalse("no ids", check.contains("424"))
        val rows = b.titles.rows.map { it.id }
        // A page from before the titles changed on the TV is shown again.
        val old = v(); b.keep(rows[0], false); assertTrue(http(u, old, "act" to "save", "k1" to "1").body.contains("changed on the TV")); b.keep(rows[0], true)
        val done = http(u, v(), "act" to "save", "k1" to "1", "k${rows[0]}" to "1", "c${rows[1]}" to "1")
        assertTrue(done.body, done.body.contains("Added 1 channel and 2 titles."))
        assertEquals(listOf(listOf("987650")), added); assertEquals(listOf(listOf("m:4242", "s:4244")), addedTitles)
    }

    @Test fun aListChangedOnTheTvIsShownAgain() {
        val u = serve().url!!
        http(u, "act" to "send", "names" to "espn, cnn")
        val old = v()
        b.change { it.keep(1, false) }
        assertTrue(http(u, old, "act" to "save", "k1" to "1", "k2" to "1").body.contains("Your list changed on the TV")); assertTrue(added.isEmpty())
        assertTrue(http(u, v(), "act" to "save").body.contains("Nothing is picked yet")); assertTrue(added.isEmpty())
        // Junk answers change nothing and never fail.
        http(u, "act" to "send", "names" to "NBC")
        listOf("99", "-5", "x", "").forEach { http(u, v(), "act" to "again", "c3" to it, "c999" to "0", "f999" to "ESPN", "k1" to "1") }
        assertEquals(1, b.list.open.size); assertEquals(3, b.list.rows.size)
    }

    @Test fun limits() {
        val s = serve(); val u = s.url!!
        assertEquals("a wrong code", 404, http(u.dropLast(3) + "xyz").code)
        assertEquals("over the cap, before it's read", 413, http(u, raw = "names=" + "a".repeat(PhoneLink.MAX_LIST_BODY)).code)
        assertNull(PhoneLink.parseList("names=%ZZ")); assertNull(PhoneLink.parseList((0..2_000).joinToString("&") { "k$it=1" }))
        assertEquals(mapOf("act" to "x", "k12" to "1"), PhoneLink.parseList("act=x&k12=1&password=p&k123456=1&__proto__=1&act=y"))
        s.stop()
        val signIn = PhoneSignInServer(PhoneLink()) { java.util.concurrent.CompletableFuture.completedFuture(null) }.also { srv = it; it.start(InetAddress.getByName("127.0.0.1")) }
        assertEquals("the sign-in page keeps its own small cap", 413, http(signIn.url!!, raw = "server=" + "a".repeat(PhoneLink.MAX_BODY)).code)
    }

    @Test fun onlyAPhoneThatOpenedItInTimeStays() {
        val l = PhoneLink(now = { clock }, stayMs = PhoneLink.STAY_MS)
        assertEquals(PhoneLink.Verdict.OK, l.check(lan, "/s/${l.shortCode}")); assertTrue(l.opened)
        clock += 5 * 60_000L
        assertFalse(l.expired)
        assertEquals("still typing", PhoneLink.Verdict.OK, l.check(lan, "/s/${l.token}"))
        assertEquals("nobody new after five minutes", PhoneLink.Verdict.GONE, l.check(lan2, "/s/${l.token}"))
        clock += 25 * 60_000L
        assertTrue(l.expired); assertEquals(PhoneLink.Verdict.GONE, l.check(lan, "/s/${l.token}"))
        // A wrong code never counts as opening it, and sign-in pages have no stay at all.
        val w = PhoneLink(now = { clock }, stayMs = PhoneLink.STAY_MS); w.check(lan, "/s/nope"); assertFalse(w.opened)
        val login = PhoneLink(now = { clock }); login.check(lan, "/s/${login.token}"); clock += 5 * 60_000L
        assertTrue(login.expired); assertEquals(PhoneLink.Verdict.GONE, login.check(lan, "/s/${login.token}"))
    }

    @Test fun pagesArePlain() {
        val pages = listOf(BringPages.ask(), BringPages.check(BringList().plus(BringMatcher(chans.map { it to "S" }).matchAll(listOf("espn", "nbc", "zzz zzz"))) { true }), BringPages.saved(3), BringPages.closed(true), BringPages.closed(false))
        pages.forEach { p ->
            val words = p.substringAfter("</style>").replace(Regex("<[^>]+>"), " ")
            assertFalse(words.contains('\u2013') || words.contains('\u2014')); assertFalse(words, Regex("(?i)\\b(import|feed|sync)").containsMatchIn(words))
        }
    }
}
