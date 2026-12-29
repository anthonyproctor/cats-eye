package me.proctor.shieldplayer.sync

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.Socket

/** Every TV server: thread cap, deadline, body cap, Host rule and JSON only (periodic-work rule 8). */
class ServerLimitsTest {
    private lateinit var http: MiniHttp

    @Before fun up() {
        http = MiniHttp(cap = { _, p, _ -> if (p == "/big") 1024 * 1024 else 1024 }, formPaths = setOf("/login"), deadlineMs = 1500) { r ->
            MiniHttp.Resp.json(200, Json.obj("ok" to true, "n" to r.body.length))
        }
        assertTrue(http.start(InetAddress.getLoopbackAddress(), listOf(0)))
    }

    @After fun down() = http.stop()

    private fun raw(req: String): String = Socket(InetAddress.getLoopbackAddress(), http.port).use { s ->
        s.soTimeout = 5000
        s.getOutputStream().write(req.toByteArray()); s.getOutputStream().flush()
        s.getInputStream().readBytes().toString(Charsets.ISO_8859_1).lineSequence().first()
    }

    @Test fun badLengthsTypesAndHosts() {
        val j = "Content-Type: application/json\r\n"
        assertTrue(raw("POST /x HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: -5\r\n$j\r\n").contains(" 400 "))
        assertTrue(raw("POST /x HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 1.5\r\n$j\r\n").contains(" 400 "))
        assertTrue(raw("POST /x HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 999999\r\n$j\r\n").contains(" 413 "))
        assertTrue(raw("POST /x HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 2\r\nContent-Type: text/plain\r\n\r\n{}").contains(" 415 "))
        assertTrue(raw("POST /login HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 6\r\nContent-Type: application/x-www-form-urlencoded\r\n\r\ncode=1").contains(" 200 "))
        assertTrue(raw("GET /x HTTP/1.1\r\nHost: evil.example.com\r\n\r\n").contains(" 421 "))
        assertTrue(raw("GET /x HTTP/1.1\r\nHost: catseye.local:8770\r\n\r\n").contains(" 200 "))
    }

    @Test fun nothingLargeBeforeSignIn() { // N-H2 / N-M6: the setup page and the in-app hub cap bodies before auth
        assertEquals(SetupServer.PREAUTH_CAP, SetupServer.setupCap("/setup/t/api/backup/import", signedIn = false))
        assertEquals(4 * 1024 * 1024, SetupServer.setupCap("/setup/t/api/backup/import", signedIn = true))
        val c = Clock()
        val h = HubCore("hubA", "Hub", ByteArray(32), c::now)
        assertEquals(HubCore.PREAUTH_CAP, h.bodyCap("/v1/admin/export", emptyMap()))
        assertEquals(HubCore.PREAUTH_CAP, h.bodyCap("/v1/sync", mapOf("x-ce-device" to "nobody", "x-ce-ts" to c.t.toString())))
        val (id, _) = h.mintDevice("TV")
        assertEquals(256 * 1024, h.bodyCap("/v1/sync", mapOf("x-ce-device" to id, "x-ce-ts" to c.t.toString())))
        assertEquals(HubCore.PREAUTH_CAP, h.bodyCap("/v1/sync", mapOf("x-ce-device" to id, "x-ce-ts" to (c.t - HubCore.SIG_WINDOW - 1).toString())))
        assertEquals(HubCore.PREAUTH_CAP, h.bodyCap("/v1/logins/add", mapOf("x-ce-device" to id, "x-ce-ts" to c.t.toString())))
        assertTrue(HubCore.PREAUTH_CAP <= 64 * 1024)
    }

    private class Clock(var t: Long = 1_800_000_000_000L) { fun now() = t }

    @Test fun slowAndIdleClientsDontStarveOthersAndAreCut() {
        // 4 workers and 16 places behind them, and 16 more not yet let in: whoever comes past that is cut at once, which can reach a client still
        // connecting or writing as a reset. More are sent until 20 got through, so the server really is full.
        val idle = ArrayList<Socket>(); var tries = 0
        fun one() = try { Socket(InetAddress.getLoopbackAddress(), http.port).also { s -> idle += s; s.getOutputStream().write("GET /x HTTP/1.1\r\n".toByteArray()) }; true } catch (e: java.net.SocketException) { false }
        try {
            var through = 0; while (through < 20 && tries++ < 200) if (one()) through++ else Thread.sleep(5)
            assertEquals("20 idle clients got in", 20, through); repeat(10) { one() }
            Thread.sleep(2000) // past the deadline: the pool's idle connections were dropped
            val t = System.currentTimeMillis()
            assertTrue(raw("GET /x HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n").contains(" 200 "))
            assertTrue(System.currentTimeMillis() - t < 3000)
        } finally { idle.forEach { runCatching { it.close() } } }
    }
}
