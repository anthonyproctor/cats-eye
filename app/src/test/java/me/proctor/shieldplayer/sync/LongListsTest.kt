package me.proctor.shieldplayer.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** 1.50: a TV with more waiting than one request may carry (both hubs refuse over 256 KB) gets all of it to the hub, a slice at a time. */
class LongListsTest {
    private fun fill(s: RecordStore, n: Int) = repeat(n) { s.put("p/x/movies/m.${it.toString().padStart(6, '0')}", Json.obj("title" to "Made-up movie number $it é", "year" to 2020, "tmdb" to "$it", "kind" to "movie", "note" to "x".repeat(150))) }
    private fun bytes(b: String) = b.toByteArray(Charsets.UTF_8).size
    private fun direct(h: HubCore) = HubTransport { m, p, b, hd -> h.handle(m, p, hd.mapKeys { it.key.lowercase() }, b, InetAddress.getByName("192.168.1.9")) }

    /** The TV's own hub, over HTTP, with its limits. */
    @Test fun threeThousandWaitingReachAHub() {
        val h = HubCore("hubL", "Hub", ByteArray(32) { 3 })
        val http = MiniHttp(cap = { _, p, hd -> h.bodyCap(p, hd) }) { r -> h.handle(r.method, r.path, r.headers, r.body, r.source).let { MiniHttp.Resp.json(it.status, it.json, it.sig?.let { s -> listOf("X-CE-Sig" to s) }.orEmpty()) } }
        assertTrue(http.start(InetAddress.getByName("127.0.0.1"), listOf(0)))
        try { reaches("http://127.0.0.1:${http.port}", h.currentCode()) } finally { http.stop() }
    }

    /** The hub that's installed in homes (hub/catseye_hub.py), as its own process. */
    @Test fun threeThousandWaitingReachThePythonHub() {
        val script = listOf(File("../hub/catseye_hub.py"), File("hub/catseye_hub.py")).first { it.isFile }.absolutePath
        val py = listOf("/opt/homebrew/bin/python3", "python3", "/usr/bin/python3").firstOrNull { p -> runCatching { ProcessBuilder(p, "-c", "import cryptography").redirectErrorStream(true).start().waitFor() == 0 }.getOrDefault(false) }
        assumeTrue("no Python with cryptography here", py != null)
        val dir = Files.createTempDirectory("hub").toFile(); val port = ServerSocket(0).use { it.localPort }
        fun cmd(vararg a: String) = ProcessBuilder(listOf(py!!, script) + a + listOf("--db", "$dir/hub.db", "--key-file", "$dir/hub.key", "--port", "$port")).redirectErrorStream(true)
        assertEquals(0, cmd("key-init").start().waitFor())
        val hub = cmd("serve", "--bind", "127.0.0.1").redirectOutput(File(dir, "out")).start()
        try {
            val url = "http://127.0.0.1:$port"; val end = System.currentTimeMillis() + 15_000
            while (runCatching { HttpTransport(url).call("GET", "/v1/hello", "", emptyMap()).status }.getOrNull() != 200 && System.currentTimeMillis() < end) Thread.sleep(100)
            val said = cmd("code").start().inputStream.bufferedReader().readText()
            reaches(url, Regex("\\b\\d{4} ?\\d{4}\\b").find(said)?.value ?: error("no code: $said"))
        } finally { hub.destroy(); hub.waitFor(5, TimeUnit.SECONDS); dir.deleteRecursively() }
    }

    private fun reaches(url: String, code: String) {
        val sizes = ArrayList<Int>(); val http = HttpTransport(url)
        val wire = HubTransport { m, p, b, h -> if (p == "/v1/sync") sizes += bytes(b); http.call(m, p, b, h) }
        val tv = RecordStore("tvA"); val c = SyncClient(tv, wire, null).apply { pair(code, "Office") }
        fill(tv, 3_000)
        c.sync()
        assertEquals("nothing left waiting", 0, tv.dirtyCount())
        assertEquals("all of it is on the hub", 3_000, c.peek().size)
        assertTrue("never near the limit: $sizes", sizes.dropLast(1).all { it <= SyncClient.SLICE_BYTES + 200 } && sizes.size > 6)
    }

    /** Little waiting: one request, the very one 1.49.2 sent. */
    @Test fun aNormalSyncIsAsItWas() {
        val h = HubCore("hubL", "Hub", ByteArray(32) { 3 }, clock = { 1_800_000_000_000 }); val sent = ArrayList<String>()
        val tv = RecordStore("tvA", { 1_800_000_000_000 })
        val c = SyncClient(tv, { m, p, b, hd -> if (p == "/v1/sync") sent += b; direct(h).call(m, p, b, hd) }, null, { 1_800_000_000_000 }).apply { pair(h.currentCode(), "Office") }
        c.sync(); fill(tv, 400)
        val was = Json.obj("now" to 1_800_000_000_000, "cursor" to tv.cursorFor("hubL"), "changes" to Json.Raw(tv.dirtyRecords().joinToString(",", "[", "]") { Json.recordToJson(it) }))
        assertTrue("just under a slice: ${bytes(was)}", bytes(was) in 100_000..SyncClient.SLICE_BYTES)
        c.sync()
        assertEquals(listOf("""{"now":1800000000000,"cursor":0,"changes":[]}""", was), sent)
    }

    /** Cut off half way: what got there is settled, the rest waits; one item too big for any hub doesn't hold up the others. */
    @Test fun aCutOffSyncCarriesOn() {
        val h = HubCore("hubL", "Hub", ByteArray(32) { 3 }); var left = 3
        val tv = RecordStore("tvA")
        val c = SyncClient(tv, { m, p, b, hd -> if (p == "/v1/sync" && left-- == 0) throw java.io.IOException("cut"); direct(h).call(m, p, b, hd) }, null).apply { pair(h.currentCode(), "Office") }
        tv.put("p/x/big", "\"" + "y".repeat(400_000) + "\""); fill(tv, 1_500)
        assertTrue(runCatching { c.sync() }.isFailure)
        assertTrue("some went: ${tv.dirtyCount()}", tv.dirtyCount() in 1..1_400)
        c.sync(); assertEquals(0, tv.dirtyCount())
        assertEquals(1_500, c.peek().size)
    }

    /** A refused size is said as what it is, not as a stranger at the hub's address. */
    @Test fun tooBigIsNotAStranger() {
        val c = SyncClient(RecordStore("tvA"), { _, _, _, _ -> HubResponse(413, "{\"error\":\"too_large\"}") }, DeviceCreds("d", "00".repeat(32), "h"))
        val e = runCatching { c.sync() }.exceptionOrNull()
        assertTrue("$e", e is HubRefused && e.status == 413)
    }
}
