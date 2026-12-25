package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.PhoneLink
import me.proctor.shieldplayer.PhoneSignInServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CompletableFuture

/**
 * A browser opens a spare connection and says nothing on it until it needs it. The TV used to answer such a silent connection
 * with "Bad request" after 10 s, and Chrome took that for the answer to its next request (seen on a real Fire TV Stick with
 * 1.45.0, typing a list for more than 10 s). Real sockets, the real 10 s.
 */
class SpareConnectionTest {
    private val here = InetAddress.getByName("127.0.0.1")
    private val close = ArrayList<() -> Unit>()
    @After fun down() = close.forEach { runCatching { it() } }

    private fun phone(kind: PhoneSignInServer.Kind = PhoneSignInServer.Kind.SIGN_IN): Pair<Int, String> {
        val s = PhoneSignInServer(PhoneLink(), kind) { CompletableFuture.completedFuture(null) }
        assertTrue(s.start(here)); close += s::stop
        return java.net.URI(s.url!!).let { it.port to it.path }
    }
    private fun open(port: Int, say: String? = null) = Socket(here, port).also { s -> close += s::close; s.soTimeout = 15_000; say?.let { s.getOutputStream().write(it.toByteArray()); s.getOutputStream().flush() } }
    private fun Socket.all() = getInputStream().readBytes().toString(Charsets.ISO_8859_1)
    private fun get(port: Int, path: String): Pair<String, Long> { val t = System.nanoTime(); return open(port, "GET $path HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n").all() to (System.nanoTime() - t) / 1_000_000 }

    @Test fun aSilentConnectionIsClosedWithoutAWord() {
        val (port, path) = phone(); val (port2, _) = phone(PhoneSignInServer.Kind.SUBTITLES)
        val spare = open(port); val spare2 = open(port2); val half = open(port, "GET $path HTT")
        Thread.sleep(11_000)
        assertEquals("nothing for the browser to mistake for an answer", "", spare.all()); assertEquals("", spare2.all())
        assertTrue("half a request is still a bad one", half.all().startsWith("HTTP/1.1 400"))
        assertTrue("and the page still opens", get(port, path).first.startsWith("HTTP/1.1 200"))
    }

    /** What Chrome does: the spare is used later, for the request itself. */
    @Test fun aSpareConnectionUsedLaterWorks() {
        val (port, path) = phone(); val spare = open(port)
        Thread.sleep(6_000)
        spare.getOutputStream().write("GET $path HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray())
        assertTrue(spare.all().startsWith("HTTP/1.1 200"))
    }

    @Test fun sparesNeverKeepARequestWaiting() {
        val (port, path) = phone()
        repeat(40) { open(port) }; Thread.sleep(300)
        get(port, path).let { (a, ms) -> assertTrue("answered: ${a.take(20)}", a.startsWith("HTTP/1.1 200")); assertTrue("at once ($ms ms)", ms < 2_000) }
        // The setup page and the hub on a TV use the other small server.
        val http = MiniHttp(1024) { MiniHttp.Resp.json(200, "{}") }; assertTrue(http.start(here, listOf(0))); close += http::stop
        val spare = open(http.port); repeat(40) { open(http.port) }; Thread.sleep(300)
        get(http.port, "/x").let { (a, ms) -> assertTrue("answered: ${a.take(20)}", a.startsWith("HTTP/1.1 200")); assertTrue("at once ($ms ms)", ms < 2_000) }
        assertEquals("", spare.all())
    }
}
