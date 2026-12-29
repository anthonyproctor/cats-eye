package me.proctor.shieldplayer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections

/** 1.49.1: a movie's re-open answered with HTTP 416, on a local server (the living room TV, 12/27/2026). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RangeRefusedTest {
    private val file = ByteArray(200_000) { (it * 31 % 251).toByte() }
    private val server = RangeServer(file)
    private val waits = mutableListOf<Long>()
    @After fun stop() { server.stop() }

    private fun source(sleep: (Long) -> Unit = { waits += it }): DataSource =
        QuietReopenDataSource(DefaultHttpDataSource.Factory().setConnectTimeoutMs(5_000).setReadTimeoutMs(5_000).createDataSource(), sleep = sleep)
    /** As the movie player makes it. */
    private fun factory() = QuietReopenDataSource.Factory(androidx.media3.datasource.DefaultDataSource.Factory(org.robolectric.RuntimeEnvironment.getApplication(), DefaultHttpDataSource.Factory()))
    private fun spec(pos: Long, url: String = server.url) = DataSpec.Builder().setUri(Uri.parse(url)).setPosition(pos).build()
    private fun DataSource.take(pos: Long, len: Int, url: String = server.url): ByteArray {
        open(spec(pos, url))
        val out = ByteArray(len); var got = 0
        while (got < len) { val n = read(out, got, len - got); if (n == C.RESULT_END_OF_INPUT) break; got += n }
        close()
        return out.copyOf(got)
    }

    @Test fun oneRefusalThenFineIsNeverSeen() {
        val src = source(); src.take(0, 4096)
        server.refuse = { it == 50_000L && server.refused < 1 }
        assertArrayEquals(file.copyOfRange(50_000, 60_000), src.take(50_000, 10_000))
        assertEquals("one short wait", listOf(500L), waits)
        assertEquals("the same byte, twice", listOf(50_000L, 50_000L), server.starts.drop(1))
        assertTrue("not on a kept connection", server.asks.last().contains("connection: close", ignoreCase = true))
        assertEquals("one connection at a time", 1, server.maxOpen)
    }

    @Test fun refusedEveryTimeGivesUpSoon() {
        val src = source(); src.take(0, 4096)
        server.refuse = { it > 0 }
        try { src.take(50_000, 10); fail("refused every time") } catch (e: IOException) { assertEquals(416, QuietReopenDataSource.statusOf(e)) }
        assertEquals("asked three times in all", 3, server.refused)
        assertTrue("under two seconds of waiting: $waits", waits.isNotEmpty() && waits.sum() < 2_000)
    }

    /** The evening's likely order: the connection drops part way, and the ask for the rest is refused once. */
    @Test fun aDropThenARefusalReadsTheWholeFile() {
        var cut = false
        server.cutAfter = { if (!cut) { cut = true; 60_000 } else null }
        server.refuse = { it > 0 && server.refused < 1 }
        val src = source(); val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(4_096); var drops = 0
        while (out.size() < file.size) try {
            src.open(spec(out.size().toLong()))
            while (true) { val n = src.read(buf, 0, buf.size); if (n == C.RESULT_END_OF_INPUT) break; out.write(buf, 0, n) }
        } catch (e: java.net.SocketException) { drops++ } catch (e: androidx.media3.datasource.HttpDataSource.HttpDataSourceException) { if (QuietReopenDataSource.statusOf(e) != null || drops++ > 3) throw e } finally { src.close() }
        assertArrayEquals(file, out.toByteArray()); assertEquals(1, server.refused); assertEquals(1, server.maxOpen)
    }

    /** The connection drops after the last byte, and the server doesn't say how long the file is with its 416. */
    @Test fun refusedAtTheEndIsTheEnd() {
        val src = source(); src.take(0, 4096)
        server.refuse = { it >= file.size }
        assertEquals(0, src.take(file.size.toLong(), 100).size)
        assertEquals("asked once", 1, server.refused); assertTrue("no wait", waits.isEmpty())
        assertArrayEquals("and a seek back still reads", file.copyOfRange(8_192, 9_000), src.take(8_192, 808))
    }

    /** For the problem log: which part, how long the file is, what the refusing server has. Never where it is. */
    @Test fun theLogSaysWhichPart() {
        val src = source(); src.take(0, 4096)
        server.refuse = { it > 0 }; server.saysLength = 1_234
        val e = runCatching { src.take(50_000, 10) }.exceptionOrNull()
        val words = RangeRefused.of(e)!!.words()
        assertEquals("asked for byte 50000 of 200000, server has 1234", words)
        assertEquals("Playback refused: ERROR_CODE_IO_BAD_HTTP_STATUS, HTTP 416, account Active, 0 of 1 streams in use, $words",
            Errors.playbackLog("ERROR_CODE_IO_BAD_HTTP_STATUS", 416, true, AccountCheck(true, true, 1, 0), words))
        assertTrue("no address anywhere in it", generateSequence(e) { it.cause }.none { "127.0.0.1" in it.toString() })
    }

    /** A server that ignores the range and sends a whole, shorter file: no 416, the same trouble. */
    @Test fun aShorterWholeFileCountsToo() {
        val src = source(); src.take(0, 4096)
        server.wholeFile = 40_000
        val e = runCatching { src.take(50_000, 10) }.exceptionOrNull()
        assertEquals("asked for byte 50000 of 200000", RangeRefused.of(e)?.words()); assertEquals(3, server.starts.count { it == 50_000L })
    }

    @Test fun onlyShortLivedRefusalsStartAgain() {
        fun http(code: Int) = androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException(code, null, null, emptyMap(), spec(5), ByteArray(0))
        for (c in listOf(401, 403, 404, 410, 429, 458)) assertTrue("$c", !ShortRefusal.isOne(http(c), wasPlaying = true))
        assertTrue(ShortRefusal.isOne(http(503), wasPlaying = true)); assertTrue("a start says so at once", !ShortRefusal.isOne(http(503), wasPlaying = false))
        val range = RangeRefused.from(http(416), 5, 10)!!
        assertTrue(ShortRefusal.isOne(range, wasPlaying = false))
        assertTrue(ShortRefusal.isEnd(range, 99_000, 100_000)); assertTrue(!ShortRefusal.isEnd(range, 90_000, 100_000)); assertTrue(!ShortRefusal.isEnd(http(503), 99_000, 100_000))
    }

    /** A normal answer from a server whose copy ends early: past the place asked for, before the end of the file. */
    @Test fun aShorterCopyOnceIsAskedAgain() {
        val src = source(); src.take(0, 4096)
        server.copy = { if (it == 50_000L && server.starts.count { s -> s == it } == 1) 150_000 else null }
        assertArrayEquals("all of it, not up to the early end", file.copyOfRange(50_000, 200_000), src.take(50_000, 200_000))
        assertEquals(listOf(0L, 50_000L, 50_000L), server.starts); assertEquals(1, server.maxOpen)
    }

    @Test fun aShorterCopyEveryTimeIsNeverTheEnd() {
        val src = source(); src.take(0, 4096)
        server.copy = { if (it > 0) 150_000 else null }
        val e = runCatching { src.take(50_000, 200_000) }.exceptionOrNull()
        assertEquals("asked for byte 50000 of 200000, server has 150000", RangeRefused.of(e)?.words())
        assertEquals("asked three times in all", 3, server.starts.count { it == 50_000L }); assertEquals(1, server.maxOpen)
    }

    /** "Reconnecting" makes a new source from the same factory: it still knows how long the file is. */
    @Test fun aFreshStartDoesntBelieveTheShorterCopy() {
        val f = factory(); f.createDataSource().take(0, 4096)
        server.copy = { if (server.starts.size == 2) 150_000 else null }
        assertArrayEquals(file, f.createDataSource().take(0, 300_000))
        assertEquals(listOf(0L, 0L, 0L), server.starts)
        // Another player knows nothing: the provider may really have put a shorter file there.
        server.copy = { 150_000 }
        assertArrayEquals(file.copyOf(150_000), factory().createDataSource().take(0, 300_000))
    }

    /** 1.49.2: a copy a hair shorter (a tenth of a percent) plays, but where it stops is never taken for the end of the title. */
    @Test fun aCopyAHairShorterPlaysAndItsEndIsNotTheEnd() {
        val src = source(); src.take(0, 4096)
        server.copy = { if (it > 0) 199_850 else null }
        src.open(spec(50_000)); val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(4_096)
        val e = runCatching { while (true) { val n = src.read(buf, 0, buf.size); if (n == C.RESULT_END_OF_INPUT) break; out.write(buf, 0, n) } }.exceptionOrNull(); src.close()
        assertArrayEquals("all it has", file.copyOfRange(50_000, 199_850), out.toByteArray())
        assertEquals("asked for byte 199850 of 200000, server has 199850", RangeRefused.of(e)?.words())
        assertEquals("the rest is asked for like any part refused", listOf(0L, 50_000L, 199_850L, 199_850L, 199_850L), server.starts); assertEquals(listOf(500L, 1_000L), waits)
        assertEquals("one connection at a time", 1, server.maxOpen)
        // The next server has all of it: read on, unseen.
        server.copy = { if (it == 60_000L) 199_850 else null }
        assertArrayEquals(file.copyOfRange(60_000, 200_000), src.take(60_000, 200_000)); assertEquals(1, server.maxOpen)
        // A little more than that missing is still refused.
        server.copy = { if (it > 0) 199_700 else null }
        assertEquals("asked for byte 50000 of 200000, server has 199700", RangeRefused.of(runCatching { src.take(50_000, 10) }.exceptionOrNull())?.words())
    }

    @Test fun catchUpMayDifferInLength() {
        val f = QuietReopenDataSource.Factory(DefaultHttpDataSource.Factory()) { false }; val src = f.createDataSource(); src.take(0, 4096)
        server.copy = { 150_000 }
        assertArrayEquals(file.copyOfRange(50_000, 150_000), src.take(50_000, 300_000)); assertEquals(listOf(0L, 50_000L), server.starts)
    }

    @Test fun lengthsAreFewAndTheLongest() {
        val l = QuietReopenDataSource.Lengths(); fun u(i: Int) = Uri.parse("http://tv.example/$i")
        l.saw(u(0), 10); l.saw(u(0), 5); assertEquals(10, l.of(u(0)))
        for (i in 1..QuietReopenDataSource.Lengths.MAX) l.saw(u(i), 1)
        assertEquals("the oldest is dropped", -1, l.of(u(0))); assertEquals(1, l.of(u(1)))
    }

    @Test fun ordinaryPlaybackAsksNothingExtra() {
        val f = factory(); val a = f.createDataSource()
        a.take(0, 4096); a.take(199_000, 1_000); a.take(8_192, 4_096); a.take(120_000, 80_000); a.take(30_000, 10)
        val b = f.createDataSource(); b.take(0, 4096); b.take(120_000, 100_000)
        assertEquals(listOf(0L, 199_000L, 8_192L, 120_000L, 30_000L, 0L, 120_000L), server.starts); assertTrue(waits.isEmpty())
    }

    @Test fun aServerThatNeverSaysHowLongPlaysAsBefore() {
        server.silent = true
        val src = source()
        assertArrayEquals(file, src.take(0, 300_000)); assertArrayEquals(file.copyOfRange(50_000, 200_000), src.take(50_000, 300_000))
        assertEquals(listOf(0L, 50_000L), server.starts); assertTrue(waits.isEmpty())
    }

    /** HLS reads many files through one source, and the subtitles beside a movie are a file on this TV that can be written again. */
    @Test fun eachAddressHasItsOwnLength() {
        val src = factory().createDataSource(); src.take(0, 4096)
        server.copy = { 100_000 }
        assertArrayEquals(file.copyOf(100_000), src.take(0, 300_000, server.base + "/movie/2.mkv"))
        assertArrayEquals(file.copyOfRange(90_000, 100_000), src.take(90_000, 300_000, server.base + "/movie/2.mkv"))
        assertEquals(listOf(0L, 0L, 90_000L), server.starts)
        val subs = java.io.File.createTempFile("subs", ".srt").apply { writeText("a longer one") }; val at = Uri.fromFile(subs).toString()
        assertEquals(12, src.take(0, 100, at).size); subs.writeText("short"); assertEquals(5, src.take(0, 100, at).size)
    }

    @Test fun leavingDuringTheWaitAsksNoMore() {
        val waiting = java.util.concurrent.CountDownLatch(1)
        val src = source { waiting.countDown(); Thread.sleep(30_000) }; src.take(0, 4096)
        server.refuse = { it > 0 }
        var got: Throwable? = null
        val loader = Thread { got = runCatching { src.open(spec(50_000)) }.exceptionOrNull() }.apply { start() }
        assertTrue("it waits to try again", waiting.await(5, java.util.concurrent.TimeUnit.SECONDS))
        loader.interrupt(); loader.join(2_000) // what Media3 does when the player closes
        assertTrue("stopped at once", !loader.isAlive && got is java.io.InterruptedIOException)
        assertEquals(1, server.refused)
    }
}

/**
 * One file with Range, over plain sockets. [refuse]: these starts get a 416 (with the length when [saysLength]). [cutAfter]:
 * the connection is reset after this many bytes of the answer. Also answers the account check: active, nothing in use.
 */
class RangeServer(private val body: ByteArray, private val path: String = "/movie/1.mkv") {
    private val socket = ServerSocket(0)
    val base = "http://127.0.0.1:${socket.localPort}"
    val url = base + path
    @Volatile var refuse: (Long) -> Boolean = { false }
    @Volatile var saysLength: Long? = null
    /** Answers a range with 200 and this much of the file from its start. */
    @Volatile var wholeFile: Int? = null
    @Volatile var cutAfter: (Long) -> Int? = { null }
    /** This ask reaches a server whose copy holds only this much, and says so honestly. */
    @Volatile var copy: (Long) -> Int? = { null }
    /** Says no length at all. */
    @Volatile var silent = false
    /** Where each request for the file started, and its whole head. */
    val starts: MutableList<Long> = Collections.synchronizedList(mutableListOf())
    val asks: MutableList<String> = Collections.synchronizedList(mutableListOf())
    @Volatile var refused = 0; private set
    private val open = Collections.synchronizedSet(HashSet<Socket>())
    @Volatile var maxOpen = 0; private set

    init { Thread { while (true) { val s = runCatching { socket.accept() }.getOrNull() ?: break; Thread { runCatching { handle(s) } }.apply { isDaemon = true }.start() } }.apply { isDaemon = true }.start() }
    fun stop() = socket.close()

    private fun handle(s: Socket) = s.use {
        val inp = s.getInputStream(); val out = s.getOutputStream()
        val head = StringBuilder(); while (!head.endsWith("\r\n\r\n")) { val c = inp.read(); if (c < 0) return@use; head.append(c.toChar()) }
        if ("player_api" in head) {
            val j = """{"user_info":{"auth":1,"status":"Active","active_cons":"0","max_connections":"1"},"server_info":{}}"""
            out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${j.length}\r\nConnection: close\r\n\r\n$j".toByteArray()); out.flush(); return@use
        }
        if (!head.startsWith("GET ") || ".mkv" !in head.lines().first()) { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); out.flush(); return@use }
        val range = Regex("(?i)range: bytes=(\\d+)-").find(head)?.groupValues?.get(1)?.toLong()
        val start = range ?: 0L
        val end = System.currentTimeMillis() + 500 // the player's close can reach this server a moment after its next open
        while (open.isNotEmpty() && System.currentTimeMillis() < end) Thread.sleep(5)
        open += s; maxOpen = maxOf(maxOpen, open.size); starts += start; asks += head.toString()
        try {
            if (refuse(start)) {
                refused++
                out.write(("HTTP/1.1 416 Range Not Satisfiable\r\n" + saysLength?.let { "Content-Range: bytes */$it\r\n" }.orEmpty() + "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray()); out.flush(); return@use
            }
            wholeFile?.takeIf { range != null }?.let { n ->
                out.write("HTTP/1.1 200 OK\r\nContent-Length: $n\r\nConnection: close\r\n\r\n".toByteArray()); out.write(body, 0, n); out.flush(); return@use
            }
            val cut = cutAfter(start); val size = copy(start) ?: body.size
            out.write(((if (range != null) "HTTP/1.1 206 Partial Content\r\n" + (if (silent) "" else "Content-Range: bytes $start-${size - 1}/$size\r\n") else "HTTP/1.1 200 OK\r\n") +
                "Content-Type: video/x-matroska\r\nAccept-Ranges: bytes\r\n" + (if (silent) "" else "Content-Length: ${size - start}\r\n") + "Connection: close\r\n\r\n").toByteArray())
            out.write(body, start.toInt(), minOf(cut ?: Int.MAX_VALUE, size - start.toInt())); out.flush()
            if (silent) return@use
            if (cut != null) { Thread.sleep(300); s.setSoLinger(true, 0); return@use } // a reset, not a clean end
            while (inp.read() >= 0) { } // until the player hangs up
        } finally { open -= s }
    }
}
