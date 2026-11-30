package me.proctor.shieldplayer

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

/**
 * Garage 1.17 (CloseGuard "A resource failed to call end"): a response body we don't read (an error, a redirect)
 * is closed before disconnect, so the gzip Inflater behind it is ended. Closing must not ask the server again.
 */
class DiscardBodyTest {
    @Test fun closesErrorAndRedirectBodiesWithoutAskingAgain() {
        val hits = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            hits.incrementAndGet()
            val code = if (ex.requestURI.path == "/moved") 302 else 404
            if (code == 302) ex.responseHeaders.add("Location", "/elsewhere")
            val body = "x".repeat(4096).toByteArray()
            ex.sendResponseHeaders(code, body.size.toLong()); ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            for (path in listOf("/missing", "/moved")) {
                hits.set(0)
                val c = URL("http://127.0.0.1:${server.address.port}$path").openConnection() as HttpURLConnection
                c.instanceFollowRedirects = false
                val code = c.responseCode
                c.discardBody()
                c.disconnect()
                assertEquals(if (path == "/moved") 302 else 404, code)
                assertEquals("one request for $path", 1, hits.get())
            }
        } finally { server.stop(0) }
    }
}
