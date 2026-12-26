package me.proctor.shieldplayer.subs

import androidx.test.core.app.ApplicationProvider
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/** 1.47 (a real Fire TV Stick, an API key and no login): the first download got a 401, the same pick worked seconds later. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SubtitleDownloadTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val settings = SubtitleSettings(ctx)
    private lateinit var server: HttpServer
    /** What the server answers to each download in turn (the last one repeats), and every request it got. */
    private var codes = listOf(200)
    private var remaining: Int? = 99
    private val asked = CopyOnWriteArrayList<String>()
    private val waits = ArrayList<Long>()
    private val fetcher get() = SubtitleFetcher(ctx, settings) { waits += it }
    private val pick = SubResult(42, "en", "Some.Release", 1, true, false, false, false, false)

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val base = "http://127.0.0.1:${server.address.port}"
        fun answer(ex: com.sun.net.httpserver.HttpExchange, code: Int, body: String) { val b = body.toByteArray(); ex.sendResponseHeaders(code, b.size.toLong()); ex.responseBody.use { it.write(b) } }
        server.createContext("/download") { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            asked += ex.requestMethod + " " + ex.requestURI + "\n" + ex.requestHeaders.toSortedMap().entries.joinToString("\n") + "\n" + body
            val code = codes[minOf(asked.size, codes.size) - 1]
            answer(ex, code, if (code == 200) "{\"link\":\"$base/file.srt\",\"remaining\":$remaining}" else "{\"message\":\"no\"}")
        }
        server.createContext("/login") { ex -> answer(ex, 200, "{\"token\":\"t\"}") }
        server.createContext("/file.srt") { ex -> answer(ex, 200, "1\n00:00:01,000 --> 00:00:02,000\nHello\n") }
        server.start()
        settings.apiKey = "abc"; settings.baseUrl = base
    }
    @After fun stop() = server.stop(0)

    @Test fun refusedOnceWithoutALoginIsAskedAgain() {
        codes = listOf(401, 200)
        val f = fetcher.download(pick, "a.srt")
        assertTrue(f.readText().contains("Hello"))
        assertEquals("one wait", listOf(SubtitleFetcher.RETRY_MS), waits)
        assertEquals(2, asked.size)
        assertEquals("the second request is the first one again: headers, address and body", asked[0], asked[1])
        assertTrue("no login goes with either", asked.none { it.contains("Authorization", true) })
        assertEquals("one download counted, not two", 1, settings.quota.used)
    }

    @Test fun refusedTwiceAsksForTheLogin() {
        codes = listOf(401)
        val p = assertThrows(SubtitleProblem::class.java) { fetcher.download(pick, "b.srt") }
        assertTrue(p.message!!, p.message!!.contains("login") && p.needsSettings)
        assertEquals("asked twice, no more", 2, asked.size)
        assertEquals("nothing counted", 0, settings.quota.used)
    }

    @Test fun otherRefusalsAreFinal() {
        for (code in listOf(403, 406)) {
            asked.clear(); waits.clear(); codes = listOf(code)
            assertThrows(SubtitleProblem::class.java) { fetcher.download(pick, "c$code.srt") }
            assertEquals("$code asked once", 1, asked.size); assertTrue(waits.isEmpty())
        }
        // 406 used up the day: not even one request now.
        asked.clear(); codes = listOf(200)
        assertThrows(SubtitleProblem::class.java) { fetcher.download(pick, "d.srt") }
        assertEquals(0, asked.size)
        assertEquals(0, settings.quota.used)
    }
}
