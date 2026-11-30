package me.proctor.shieldplayer

import com.sun.net.httpserver.HttpServer
import me.proctor.shieldplayer.guide.ExternalEpg
import me.proctor.shieldplayer.guide.Fetch
import me.proctor.shieldplayer.guide.GuideBuilder
import me.proctor.shieldplayer.guide.GuideCache
import me.proctor.shieldplayer.guide.GuideIcons
import me.proctor.shieldplayer.guide.ImageRules
import me.proctor.shieldplayer.guide.XmlPull
import me.proctor.shieldplayer.guide.Xmltv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.io.Reader
import java.io.StringReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.nio.file.Files

/** threat-1.12 MUST items for the guide parser, downloads and images. Fake feeds and a loopback server only. */
class GuideSafetyTest {
    private val now = 1_800_000_000L
    private fun t(sec: Long): String = java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.ofEpochSecond(sec)) + " +0000"

    /** A reader that produces [prefix], then [n] copies of [unit], then [suffix], without holding them in memory. */
    private class Gen(private val prefix: String, private val unit: String, private var n: Long, private val suffix: String) : Reader() {
        private var buf = prefix; private var pos = 0; private var stage = 0
        override fun read(cbuf: CharArray, off: Int, len: Int): Int {
            while (pos >= buf.length) {
                when {
                    stage == 0 && n > 0 -> { buf = unit.repeat(1024.coerceAtMost(n.toInt().coerceAtLeast(1))); n -= 1024; pos = 0 }
                    stage == 0 -> { stage = 1; buf = suffix; pos = 0 }
                    else -> return -1
                }
            }
            val k = minOf(len, buf.length - pos); buf.toCharArray(cbuf, off, pos, pos + k); pos += k; return k
        }
        override fun close() {}
    }

    private fun drain(r: Reader): Int { val p = XmlPull(r); var n = 0; while (p.next() != XmlPull.Ev.EOF) n++; return n }

    private fun usedMb(): Long { val rt = Runtime.getRuntime(); System.gc(); return (rt.totalMemory() - rt.freeMemory()) shr 20 }

    // ---------------------------------------------------------------- M1

    @Test fun m1HugeAttributeNameAndCountsStayBounded() {
        val before = usedMb()
        drain(Gen("<tv><programme a=\"", "x", 50L shl 20, "\"/></tv>"))
        drain(Gen("<tv><", "n", 1L shl 20, "/></tv>"))
        drain(Gen("<tv><p ", "a=\"1\" ", 10_000, "/></tv>"))
        // Attribute names are distinct here: still at most 32 kept.
        val many = (0 until 10_000).joinToString(" ") { "a$it=\"v\"" }
        val p = XmlPull(StringReader("<p $many/>")); p.next()
        assertTrue(p.attrs.size <= XmlPull.MAX_ATTRS)
        assertTrue("memory grew ${usedMb() - before} MB", usedMb() - before < 64)
    }

    /** H3 (final-1.13): bare attributes (no `=`) used to skip the cap. Every attribute counts toward it. */
    @Test fun m1BareAttributesCountTowardTheCap() {
        val bare = (0 until 10_000).joinToString(" ") { "a$it" }
        val p = XmlPull(StringReader("<tv $bare>")); p.next()
        assertEquals(XmlPull.MAX_ATTRS, p.attrs.size)
        // Mixed bare and valued: still capped, and the earliest ones are kept.
        val mixed = (0 until 100).joinToString(" ") { if (it % 2 == 0) "b$it" else "v$it=\"x\"" }
        val q = XmlPull(StringReader("<p $mixed/>")); q.next()
        assertEquals(XmlPull.MAX_ATTRS, q.attrs.size)
        assertEquals("", q.attrs["b0"]); assertEquals("x", q.attrs["v1"])
    }

    @Test fun m1DeepNestingIsSkippedNotStacked() {
        val deep = "<a>".repeat(10_000) + "</a>".repeat(10_000)
        val p = XmlPull(StringReader("<tv>$deep<programme/></tv>"))
        var starts = 0; var sawProgramme = false
        while (true) { when (p.next()) { XmlPull.Ev.START -> { starts++; if (p.name == "programme") sawProgramme = true }; XmlPull.Ev.EOF -> break; else -> {} } }
        assertTrue(starts <= XmlPull.MAX_DEPTH + 2)
        assertTrue(sawProgramme)
    }

    @Test fun m1NoEntityExpansionOrExternalRead() {
        val secret = Files.createTempFile("x", ".txt").toFile().apply { writeText("SECRET-FILE") }
        val laughs = """<?xml version="1.0"?><!DOCTYPE tv [<!ENTITY lol "lol"><!ENTITY lol2 "&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;">
            <!ENTITY xxe SYSTEM "file://${secret.path}"><!ENTITY net SYSTEM "http://127.0.0.1:1/x">]>
            <tv><programme start="${t(now)}" stop="${t(now + 1800)}" channel="c"><title>&lol2;&xxe;&net;</title></programme></tv>"""
        val titles = ArrayList<String>()
        Xmltv.parse(StringReader(laughs), { _, _, _, title, _ -> titles += title })
        assertEquals(listOf("&lol2;&xxe;&net;"), titles)
        assertFalse(titles[0].contains("SECRET"))
    }

    @Test fun m1BadCharacterReferencesBecomeReplacement() {
        val xml = """<tv><programme start="${t(now)}" stop="${t(now + 1800)}" channel="c"><title>A&#x110000;B&#-1;C&#xD800;D&#99999999;E</title></programme>
            <programme start="${t(now + 1800)}" stop="${t(now + 3600)}" channel="c"><title>Next</title></programme></tv>"""
        val titles = ArrayList<String>()
        Xmltv.parse(StringReader(xml), { _, _, _, title, _ -> titles += title })
        assertEquals(listOf("A�B�C�D�E", "Next"), titles)
    }

    // ---------------------------------------------------------------- M2

    @Test fun m2GzipBombStopsAtTheCap() {
        val gz = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(gz).use { o -> val z = ByteArray(1 shl 20); repeat(401) { o.write(z) } }
        val r = Fetch.reader(gz.toByteArray().inputStream(), Long.MAX_VALUE, { 0L })!!
        val buf = CharArray(1 shl 16); var total = 0L
        try { while (true) { val n = r.read(buf); if (n < 0) break; total += n }; fail("read $total chars") } catch (e: Fetch.Refused) {}
        assertTrue(total <= Fetch.MAX_DECOMPRESSED)
    }

    @Test fun m2DripStopsAtTheDeadline() {
        var clock = 0L
        val drip = object : InputStream() { override fun read() = 'x'.code.also { clock += 1_000 }; override fun read(b: ByteArray, off: Int, len: Int): Int { b[off] = 'x'.code.toByte(); clock += 1_000; return 1 } }
        val r = Fetch.reader(drip, Fetch.DEADLINE_MS, { clock })!!
        try { while (r.read() >= 0) {}; fail() } catch (e: Fetch.Refused) {}
        assertTrue(clock <= Fetch.DEADLINE_MS + 70_000) // the buffer reads ahead a little
    }

    @Test fun m2RedirectRules() {
        val pub = listOf(InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34)))
        val lan = listOf(InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 1)))
        val dns = { h: String -> if (h.endsWith("example.com")) pub else lan }
        assertFalse(Fetch.redirectAllowed(URL("https://epg.example.com/a"), URL("http://epg.example.com/a"), true, dns))
        assertFalse(Fetch.redirectAllowed(URL("https://epg.example.com/a"), URL("https://router.home/a"), true, dns))
        assertTrue(Fetch.redirectAllowed(URL("https://epg.example.com/a"), URL("https://cdn.example.com/a"), true, dns))
        assertTrue(Fetch.redirectAllowed(URL("http://box.lan/a"), URL("http://other.lan/a"), true, dns)) // private to private
        assertFalse(Fetch.redirectAllowed(URL("https://epg.example.com/a"), URL("file:///etc/passwd"), true, dns))
    }

    @Test fun m6ProviderGuideCantRedirectIntoTheLanAndCgnatIsPrivate() { // release check M6
        assertTrue(XtreamClient.XMLTV_NO_PUBLIC_TO_PRIVATE)
        for (ip in listOf("100.64.1.1", "100.100.1.1", "100.127.255.254")) assertTrue(ip, Fetch.isPrivate(InetAddress.getByName(ip)))
        for (ip in listOf("100.63.255.255", "100.128.0.1", "93.184.216.34")) assertFalse(ip, Fetch.isPrivate(InetAddress.getByName(ip)))
        val pub = listOf(InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34)))
        val cgnat = listOf(InetAddress.getByName("100.64.1.1"))
        val dns = { h: String -> if (h.endsWith("example.com")) pub else cgnat }
        assertFalse(Fetch.redirectAllowed(URL("http://iptv.example.com/xmltv.php"), URL("http://box.tailnet/a"), XtreamClient.XMLTV_NO_PUBLIC_TO_PRIVATE, dns))
    }

    @Test fun m2ACutOffGuideNeverReplacesTheGoodOne() { // release check M2
        fun stats(xml: String) = Xmltv.Stats().also { Xmltv.parse(StringReader(xml), object : me.proctor.shieldplayer.guide.XmltvSink {
            override fun programme(channel: String, start: Long, stop: Long, title: String, desc: String?) {} }, it) }
        val cut = stats("<tv generator=\"x\"><programme start=\"20261129120000 +0000\" channel=\"a\"><title>One</title></programme><programme start=\"2026112")
        assertTrue(cut.sawRoot); assertFalse(cut.usable(1)); assertFalse(cut.usable(0))
        val whole = stats("<tv><programme start=\"20261129120000 +0000\" channel=\"a\"><title>One</title></programme></tv>")
        assertTrue(whole.usable(1))
        assertTrue(stats("<tv></tv>").usable(0)) // a real, empty guide
        assertFalse(stats("").usable(0))
    }

    private fun server(handler: (String) -> Triple<Int, String?, ByteArray>): HttpServer =
        HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/") { ex ->
                val (code, loc, body) = handler(ex.requestURI.toString())
                loc?.let { ex.responseHeaders.add("Location", it) }
                ex.sendResponseHeaders(code, if (body.isEmpty()) -1 else body.size.toLong())
                if (body.isNotEmpty()) ex.responseBody.use { it.write(body) } else ex.close()
            }
            start()
        }

    @Test fun m2TooManyRedirectsAndErrorsNeverCarryTheAddress() {
        val s = server { path -> if (path.startsWith("/r")) Triple(302, "/r" + (path.length), ByteArray(0)) else Triple(500, null, ByteArray(0)) }
        try {
            val base = "http://127.0.0.1:${s.address.port}"
            try { Fetch.open("$base/r?token=PLANTED-EPG-TOKEN", false); fail() } catch (e: java.io.IOException) {
                assertFalse(e.message.orEmpty().contains("PLANTED")); assertFalse(e.message.orEmpty().contains("127.0.0.1")) }
            try { Fetch.open("$base/x?token=PLANTED-EPG-TOKEN", false); fail() } catch (e: java.io.IOException) {
                assertEquals("HTTP 500", e.message) }
        } finally { s.stop(0) }
    }

    // ---------------------------------------------------------------- M3

    @Test fun m3ProgrammeCaps() {
        val b = GuideBuilder(null, now - 6 * 3600, now + 30 * 86400, null)
        for (i in 0 until 10_000) b.programme("c", now + i * 60L, now + i * 60L + 60, "P$i", null)
        b.programme("c2", now, now + 25 * 3600, "Too long", null)
        val g = b.build(0, null)
        assertEquals(GuideBuilder.MAX_PER_CHANNEL, g.list("c")!!.size)
        assertNull(g.list("c2"))
        assertTrue(b.trimmed)
        // Over-24-hour programmes are dropped by the parser too.
        var n = 0
        Xmltv.parse(StringReader("""<tv><programme start="${t(now)}" stop="${t(now + 90_000)}" channel="c"><title>Marathon</title></programme></tv>"""), { _, _, _, _, _ -> n++ })
        assertEquals(0, n)
        // Catch-up never asks the provider for more than a day.
        assertEquals(24 * 60, Catchup.durationMinutes(now, now + 10 * 86_400))
        assertEquals(1, Catchup.durationMinutes(now, now - 500))
    }

    @Test fun m3DescriptionFileCapped() {
        val out = java.io.ByteArrayOutputStream()
        val b = GuideBuilder(null, now - 3600, now + 400 * 86400, out)
        val desc = "d".repeat(1_000_000)
        for (i in 0 until 70) b.programme("c$i", now + 60, now + 120, "T", desc)
        assertTrue(out.size() <= GuideBuilder.MAX_DESC_BYTES)
        assertEquals(70, b.kept) // the programmes stay; only their text is dropped
        assertTrue(b.trimmed)
    }

    // ---------------------------------------------------------------- M8

    @Test fun m8BadTimezoneDropsOnlyThatProgramme() {
        assertNull(Xmltv.parseTime("20261128180000 +1801"))
        assertNull(Xmltv.parseTime("20261128180000 -1859"))
        val titles = ArrayList<String>()
        Xmltv.parse(StringReader("""<tv><programme start="20261128180000 +1801" channel="c"><title>Bad</title></programme>
            <programme start="${t(now)}" stop="${t(now + 60)}" channel="c"><title>Good</title></programme></tv>"""), { _, _, _, title, _ -> titles += title })
        assertEquals(listOf("Good"), titles)
    }

    @Test fun m8CrashBeforeTheIndexSwapKeepsTheOldPair() {
        val dir = Files.createTempDirectory("g").toFile()
        fun gen(title: String, desc: String): Pair<GuideBuilder, File> {
            val f = GuideCache.descFile(dir)
            val b = f.outputStream().use { o -> GuideBuilder(null, now - 3600, now + 86400, o).apply { programme("c", now, now + 60, title, desc) } }
            return b to f
        }
        val (b1, f1) = gen("Old", "old description")
        GuideCache.write(dir, b1.build(now * 1000, f1))
        // Second refresh writes its description file, then "crashes" before the index is replaced.
        Thread.sleep(2)
        val (_, f2) = gen("New", "a completely different and longer description")
        assertTrue(f2.exists())
        val g = GuideCache.read(dir)!!
        val l = g.list("c")!!
        assertEquals("Old", g.title(l, 0))
        assertEquals("old description", g.description(l, 0))
        // And a finished refresh cleans up the old pair.
        val (b3, f3) = gen("Newer", "newer")
        GuideCache.write(dir, b3.build(now * 1000, f3))
        assertEquals(setOf("guide.idx", f3.name), dir.listFiles()!!.map { it.name }.toSet())
        assertEquals("newer", GuideCache.read(dir)!!.let { it.description(it.list("c")!!, 0) })
    }

    // ---------------------------------------------------------------- M5, M9

    @Test fun m5StrictImageHosts() {
        listOf("http://img.example.com/a.png", "https://192.168.1.1/a.png", "https://127.0.0.1/a.png", "https://[::1]/a.png", "https://nas.local/a.png",
            "https://printer/a.png", "https://localhost/a.png", "https://router.lan/x", "https://user:pw@img.example.com/a.png", "file:///etc/hosts")
            .forEach { assertFalse(it, ImageRules.strictAllowed(it)) }
        assertTrue(ImageRules.strictAllowed("https://img.example.com/logos/a.png"))
        // Strict redirects: same host only, and still allowed.
        assertFalse(ImageRules.hopAllowed("https://img.example.com/a", "https://other.example.net/a", strict = true))
        assertFalse(ImageRules.hopAllowed("https://img.example.com/a", "https://192.168.1.1/a", strict = true))
        assertTrue(ImageRules.hopAllowed("https://img.example.com/a", "https://img.example.com/b", strict = true))
        // Provider art: no downgrade, no public to private.
        assertFalse(ImageRules.hopAllowed("https://logos.example.com/a", "http://logos.example.com/a", strict = false))
        assertFalse(ImageRules.hopAllowed("http://logos.example.com/a", "http://192.168.1.1/a", strict = false))
        assertTrue(ImageRules.hopAllowed("http://10.0.0.2/a", "http://10.0.0.3/a", strict = false))
    }

    @Test fun m9DescriptionCannotForgeAnIcon() {
        var packed: String? = null
        Xmltv.parse(StringReader("""<tv><programme start="${t(now)}" stop="${t(now + 60)}" channel="c"><title>T</title><desc>&#1;http://192.168.1.1/x&#1;rest</desc></programme></tv>"""),
            { _, _, _, _, d -> packed = d })
        assertNotNull(packed)
        assertNull(GuideIcons.icon(packed))
        assertNull(ImageRules.strict(GuideIcons.icon(packed)))
    }

    @Test fun m9ImageBoundsRefusedBeforeDecode() {
        assertFalse(ImageRules.boundsOk(1, 100_000_000))
        assertFalse(ImageRules.boundsOk(50_000, 2))
        assertFalse(ImageRules.boundsOk(4000, 4000)) // 16 MP
        assertTrue(ImageRules.boundsOk(1920, 1080))
    }

    // ---------------------------------------------------------------- external EPG matching, M4

    @Test fun externalMatchingByIdAndName() {
        val chans = listOf(Channel("1", "US: ESPN HD", "c", 1, null, "espn.us"), Channel("2", "Demo News FHD", "c", 2), Channel("3", "Other", "c", 3, "https://logo.example.com/o.png"))
        val m = ExternalEpg.Matcher(chans)
        m.channel("ESPN.us", listOf("Something"), "https://logos.example.com/espn.png")
        m.channel("news.demo", listOf("Demo News"), "http://insecure.example.com/n.png")
        m.channel("nope", listOf("x".repeat(10_000)), null)
        assertEquals(mapOf("1" to "espn.us", "2" to "news.demo"), m.map)
        assertEquals(mapOf("1" to "https://logos.example.com/espn.png"), m.logos) // http logo refused
        assertEquals("espn", ExternalEpg.normalize("US: ESPN HD"))
    }

    @Test fun m4EpgAddressShownAsHostOnly() {
        val url = "https://epg.example.com/xmltv.php?username=u&password=PLANTED-EPG-TOKEN"
        assertEquals("epg.example.com", Fetch.hostOnly(url))
        assertNull(ExternalEpg.check(url))
        assertNotNull(ExternalEpg.check("ftp://x"))
        // The external guide address is never put into a log line (ErrorLog is the app's only log).
        ErrorLog.add("guide", "failed $url")
        assertFalse(ErrorLog.report(emptyMap()).contains("PLANTED-EPG-TOKEN"))
    }
}
