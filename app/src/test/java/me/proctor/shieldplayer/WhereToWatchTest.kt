package me.proctor.shieldplayer

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress

class WhereToWatchTest {
    // Shaped like TMDB's /movie/{id}/watch/providers (trimmed). No real key anywhere in these tests.
    private val providers = """
        {"id":603,"results":{
          "US":{"link":"https://www.themoviedb.org/movie/603-the-matrix/watch?locale=US",
            "flatrate":[{"logo_path":"/a.jpg","provider_id":1899,"provider_name":"Max","display_priority":3},
                        {"logo_path":"/b.jpg","provider_id":8,"provider_name":"Netflix","display_priority":1},
                        {"logo_path":"/c.jpg","provider_id":1825,"provider_name":"HBO Max Amazon Channel","display_priority":40}],
            "ads":[{"provider_id":1796,"provider_name":"Netflix Standard with Ads","display_priority":2}],
            "free":[{"provider_id":73,"provider_name":"Tubi TV","display_priority":20},{"provider_id":"x","provider_name":"Broken"},{"provider_name":"No id"}],
            "rent":[{"provider_id":2,"provider_name":"Apple TV","display_priority":4}],
            "buy":[{"provider_id":3,"provider_name":"Google Play Movies","display_priority":5}]},
          "GB":{"flatrate":[{"provider_id":337,"provider_name":"Disney Plus","display_priority":1}]}}}
    """.trimIndent()

    @Test fun providersKeepStreamingOnlyForTheRegionSortedAndClean() {
        val a = WatchData.parseProviders(providers, "US")!!
        assertEquals(listOf("Netflix", "Netflix Standard with Ads", "Max", "Tubi TV", "HBO Max Amazon Channel"), a.offers.map { it.name })
        assertTrue(a.offers.none { it.kind == "rent" || it.kind == "buy" })
        assertEquals(listOf("Disney Plus"), WatchData.parseProviders(providers, "GB")!!.offers.map { it.name })
        assertTrue(WatchData.parseProviders(providers, "FR")!!.offers.isEmpty())
    }

    @Test fun providersSurviveGarbage() {
        assertNull(WatchData.parseProviders("not json", "US"))
        assertNull(WatchData.parseProviders("[1,2]", "US"))
        assertTrue(WatchData.parseProviders("{}", "US")!!.offers.isEmpty())
        assertTrue(WatchData.parseProviders("""{"results":{"US":{"flatrate":"nope"}}}""", "US")!!.offers.isEmpty())
        assertTrue(WatchData.parseProviders("""{"results":{"US":{"flatrate":[{"provider_id":-4,"provider_name":"X"},{"provider_id":5,"provider_name":"   "}]}}}""", "US")!!.offers.isEmpty())
        // Deep nesting can't take the app down.
        assertNull(WatchData.parseProviders("[".repeat(100_000), "US"))
        // Control characters and huge names are trimmed.
        val n = WatchData.parseProviders("""{"results":{"US":{"flatrate":[{"provider_id":9,"provider_name":"Bad\nName${"x".repeat(500)}"}]}}}""", "US")!!.offers.single().name
        assertFalse(n.contains('\n')); assertTrue(n.length <= 60)
        // At most 50 per kind.
        val many = (1..200).joinToString(",") { """{"provider_id":$it,"provider_name":"P$it"}""" }
        assertEquals(50, WatchData.parseProviders("""{"results":{"US":{"flatrate":[$many]}}}""", "US")!!.offers.size)
    }

    @Test fun diskFormatRoundTripsAndRejectsJunk() {
        val a = WatchData.parseProviders(providers, "US")!!
        assertEquals(a, WatchData.decode(WatchData.encode(a)))
        assertTrue(WatchData.decode("junk\n1\trent\t1\tX\n\t\t\t").offers.isEmpty())
    }

    @Test fun searchKeepsMoviesAndShowsOnlyAndDropsAdultAndOddArt() {
        val body = """{"page":1,"results":[
            {"media_type":"person","id":1,"name":"Keanu Reeves"},
            {"media_type":"movie","id":603,"title":"The Matrix","release_date":"1999-03-31","poster_path":"/f89U3ADr1oiB1s9GkdPOEpXUk5H.jpg"},
            {"media_type":"tv","id":1399,"name":"Game of Thrones","first_air_date":"2011-04-17","poster_path":"https://evil.example/x.jpg"},
            {"media_type":"movie","id":9,"title":"Adult","adult":true},
            {"media_type":"movie","id":"oops","title":"Bad id"},
            {"media_type":"movie","id":10,"title":"","release_date":"nope"},
            {"media_type":"movie","id":11,"title":"No date","poster_path":"/../../etc.jpg"}]}"""
        val hits = WatchData.parseSearch(body)!!
        assertEquals(listOf("The Matrix", "Game of Thrones", "No date"), hits.map { it.title })
        assertEquals(1999, hits[0].year); assertEquals("/f89U3ADr1oiB1s9GkdPOEpXUk5H.jpg", hits[0].poster)
        assertTrue(hits[1].tv); assertNull(hits[1].poster); assertNull(hits[2].poster); assertNull(hits[2].year)
        assertNull(WatchData.parseSearch("garbage"))
        val many = (1..50).joinToString(",") { """{"media_type":"movie","id":$it,"title":"T$it"}""" }
        assertEquals(8, WatchData.parseSearch("""{"results":[$many]}""")!!.size)
    }

    @Test fun providerNamesMapToApps() {
        fun id(n: String) = StreamingApps.forProvider(n)?.id
        assertEquals("netflix", id("Netflix"))
        assertEquals("netflix", id("Netflix Standard with Ads"))
        assertEquals("prime", id("Amazon Prime Video"))
        assertEquals("prime", id("Amazon Prime Video with Ads"))
        assertEquals("prime", id("HBO Max Amazon Channel"))      // channels play inside Prime Video
        assertEquals("prime", id("Crunchyroll Amazon Channel"))
        assertEquals("appletv", id("Paramount Plus Apple TV Channel "))
        assertEquals("appletv", id("Apple TV+"))
        assertEquals("disney", id("Disney Plus"))
        assertEquals("disney", id("Disney+"))
        assertEquals("max", id("Max"))
        assertEquals("max", id("HBO Max"))
        assertEquals("paramount", id("Paramount+ with Showtime"))
        assertEquals("paramount", id("Paramount Plus Essential"))
        assertEquals("youtubetv", id("YouTube TV"))               // longest match, not plain YouTube
        assertEquals("youtube", id("YouTube Premium"))
        assertEquals("peacock", id("Peacock Premium Plus"))
        assertEquals("tubi", id("Tubi TV"))
        assertNull(id("Starz Roku Premium Channel"))
        assertNull(id("Maxdome"))                                 // a word match, not a letter prefix
        assertNull(id("Kanopy"))
        assertNull(id(""))
    }

    @Test fun servicesOnePerAppInstalledFirst() {
        val a = WatchData.parseProviders(providers, "US")!!
        val s = WatchSections.resolve(a) { if (it.id == "max") "com.wbd.stream" else null }
        assertEquals(listOf("HBO Max", "Netflix", "Tubi", "Prime Video"), s.map { it.name })
        assertEquals("com.wbd.stream", s[0].pkg)
        val unknown = WatchSections.resolve(WatchData.Availability(listOf(WatchData.Offer(1, "Kanopy", "free", 1)))) { null }
        assertNull(unknown.single().app)
    }

    @Test fun deepLinksGoSearchThenHome() {
        val netflix = StreamingApps.byId("netflix")!!
        val plan = AppLinks.plan(netflix, "Tom & Jerry: The Movie")
        assertEquals(listOf(AppLinks.Step.Url("https://www.netflix.com/search?q=Tom%20%26%20Jerry%3A%20The%20Movie"), AppLinks.Step.Home), plan)
        // No search link: straight home. Control characters never reach a URL.
        assertEquals(listOf(AppLinks.Step.Home), AppLinks.plan(StreamingApps.byId("pluto")!!, "Anything"))
        val u = (AppLinks.plan(netflix, "a\nb\u0000c#d?e")[0] as AppLinks.Step.Url).url
        assertTrue(u, u.startsWith("https://www.netflix.com/search?q=a%20b%20c%23d%3Fe"))
    }

    @Test fun getTheAppAndElsewhereAreGone() {
        // 1.17 cuts: search shows only "On your apps"; nothing opens an app store.
        val hit = WatchData.Hit("603", false, "The Matrix", 1999, null)
        val a = WatchData.Availability(listOf(WatchData.Offer(8, "Netflix", "flatrate", 1)))
        val notInstalled = WatchSections.build("matrix", allowed = true, listOf(hit), listOf(a)) { null }!!
        assertTrue(notInstalled.onApps.isEmpty()); assertTrue(notInstalled.empty)
        assertFalse("com.android.vending" in StreamingApps.allPackages)
        val ui = listOf(File("src/main/java/me/proctor/shieldplayer/ui/WhereToWatchUi.kt"), File("app/src/main/java/me/proctor/shieldplayer/ui/WhereToWatchUi.kt")).first { it.isFile }.readText()
        assertFalse("Elsewhere" in ui.replace("no \"Elsewhere\"", "")); assertFalse("Get the app" in ui)
    }

    @Test fun tableIsCompleteAndEveryPackageIsDeclaredInTheManifest() {
        val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml")).first { it.isFile }.readText()
        for (a in StreamingApps.ALL) {
            assertTrue(a.id, a.packages.isNotEmpty() && a.tvPackage in a.packages && (a.firePackage == null || a.firePackage in a.packages))
            assertTrue(a.id, a.tmdbNames.isNotEmpty())
            assertTrue(a.id, a.searchLink == null || (a.searchLink.startsWith("https://") && "{q}" in a.searchLink))
        }
        for (p in StreamingApps.allPackages) assertTrue("manifest queries miss $p", "<package android:name=\"$p\" />" in manifest)
        listOf("Netflix", "Prime Video", "Disney+", "HBO Max", "Hulu", "Peacock", "Paramount+", "Apple TV", "YouTube", "Crunchyroll")
            .forEach { n -> assertNotNull(n, StreamingApps.ALL.firstOrNull { it.name == n }) }
        // No link has been tried on a real device yet; flip one only after it has.
        assertTrue(StreamingApps.ALL.none { it.verified })
        assertEquals(16, StreamingApps.ALL.size)
        // Seen installed on the owner's Shield (read-only pm list packages): six packages, five apps.
        assertEquals(setOf("com.netflix.ninja", "com.hulu.livingroomplus", "com.google.android.youtube.tv", "com.peacocktv.peacockandroid",
            "com.amazon.amazonvideo.livingroom", "com.amazon.amazonvideo.livingroom.nvidia"), StreamingApps.ALL.flatMap { it.onShield }.toSet())
        for (a in StreamingApps.ALL) a.onShield.forEach { assertTrue("${a.id}: $it", it in a.packages) }
        assertEquals("package confirmed on Shield; link format unverified", StreamingApps.byId("prime")!!.status)
        assertEquals("unverified", StreamingApps.byId("disney")!!.status)
    }

    @Test fun deepLinkDocListsEveryAppAsUnverified() {
        val doc = listOf(File("../docs/design/where-to-watch.md"), File("docs/design/where-to-watch.md")).first { it.isFile }.readText()
        val rows = doc.lines().filter { it.startsWith("| ") && !it.startsWith("| App |") }
        for (a in StreamingApps.ALL) {
            val row = rows.firstOrNull { it.startsWith("| ${a.name} |") } ?: throw AssertionError("doc table misses ${a.name}")
            a.packages.forEach { p -> assertTrue("${a.name}: $p", p in row) }
            a.searchLink?.let { assertTrue("${a.name} search link", it in row) }
            assertTrue(a.name, row.trimEnd().endsWith("| ${a.status} |"))
        }
    }

    @Test fun regionsAreAFixedList() {
        assertTrue(WatchData.validRegion("US")); assertTrue(WatchData.validRegion("GB"))
        assertFalse(WatchData.validRegion("us")); assertFalse(WatchData.validRegion("USA")); assertFalse(WatchData.validRegion(null))
        assertFalse(WatchData.validRegion("../x"))
    }

    @Test fun memoryCacheHasCountBytesAndAgeBounds() {
        val c = BoundedLru<String, String>(maxCount = 3, maxBytes = 100, ttlMs = 1000) { it.length }
        c.put("a", "x".repeat(10), 0); c.put("b", "x".repeat(10), 0); c.put("c", "x".repeat(10), 0)
        c.get("a", 1)                                     // a is now the most recent
        c.put("d", "x".repeat(10), 2)
        assertNull(c.get("b", 3)); assertNotNull(c.get("a", 3)); assertEquals(3, c.size)
        c.put("e", "x".repeat(90), 4)                     // byte bound pushes older ones out
        assertTrue(c.totalBytes <= 100)
        assertNotNull(c.get("e", 5))
        c.put("big", "x".repeat(101), 6)                  // never stores something over the whole budget
        assertNull(c.get("big", 6))
        assertNull(c.get("e", 2000))                      // too old
    }

    @Test fun diskCacheHasCountBytesAndAgeBounds() {
        val now = 10_000_000L
        val files = (1..10).map { WatchDiskTrim.Entry("f$it", 100, now - (10 - it) * 1000L) } + WatchDiskTrim.Entry("old", 10, now - 90_000_000L)
        val gone = WatchDiskTrim.plan(files, maxCount = 5, maxBytes = 10_000, ttl = 86_400_000L, now = now)
        assertEquals(listOf("old", "f1", "f2", "f3", "f4", "f5"), gone)
        assertEquals(listOf("f1", "f2", "f3", "f4", "f5", "f6", "f7"), WatchDiskTrim.plan(files.dropLast(1), 100, 300, 86_400_000L, now))
    }

    @Test fun callBudgetCapsAMinute() {
        val b = CallBudget(3)
        assertTrue(b.take(0)); assertTrue(b.take(1)); assertTrue(b.take(2)); assertFalse(b.take(3))
        assertTrue(b.take(60_001))
    }

    // ---------------------------------------------------------------- HTTP fixtures on loopback

    private fun server(handler: (com.sun.net.httpserver.HttpExchange) -> Unit): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { createContext("/") { ex -> runCatching { handler(ex) }; ex.close() }; start(); warm(address.port) }

    /**
     * The first connect to a fresh loopback port can stall seconds on a loaded Mac (seen on batch1 and main too),
     * which made the slow-server timing below fail on the host, not on BoundedHttp. One completed connect first.
     */
    private fun warm(port: Int) {
        val end = System.currentTimeMillis() + 30_000
        while (true) {
            try { java.net.Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 2_000) }; return }
            catch (e: java.io.IOException) { if (System.currentTimeMillis() > end) throw e }
        }
    }

    @Test fun httpReturnsBodiesAndHonoursHeaders() {
        var auth: String? = null
        val s = server { ex -> auth = ex.requestHeaders.getFirst("Authorization"); val b = providers.toByteArray(); ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.write(b) }
        try {
            val r = BoundedHttp.get("http://127.0.0.1:${s.address.port}/3/movie/603/watch/providers", mapOf("Authorization" to "Bearer eyJfake.fake.fake"))
            assertEquals(200, r.code); assertEquals(providers, r.body)
            assertEquals("Bearer eyJfake.fake.fake", auth)
            assertNotNull(WatchData.parseProviders(r.body!!, "US"))
        } finally { s.stop(0) }
    }

    @Test fun httpRefusesOversizedBodiesErrorsAndRedirects() {
        val s = server { ex ->
            when (ex.requestURI.path) {
                "/big" -> { ex.sendResponseHeaders(200, 0); val chunk = ByteArray(64 * 1024) { 'a'.code.toByte() }; repeat(20) { ex.responseBody.write(chunk) } }
                "/err" -> ex.sendResponseHeaders(401, -1)
                "/redir" -> { ex.responseHeaders.add("Location", "http://127.0.0.1:1/elsewhere"); ex.sendResponseHeaders(302, -1) }
            }
        }
        try {
            val base = "http://127.0.0.1:${s.address.port}"
            val big = BoundedHttp.get("$base/big", maxBytes = 256 * 1024)
            assertNull(big.body)
            assertEquals(401, BoundedHttp.get("$base/err").code); assertNull(BoundedHttp.get("$base/err").body)
            val r = BoundedHttp.get("$base/redir"); assertEquals(302, r.code); assertNull(r.body)
        } finally { s.stop(0) }
    }

    @Test fun httpGivesUpOnASlowServer() {
        val s = server { ex -> Thread.sleep(3_000); ex.sendResponseHeaders(200, -1) }
        try {
            val t0 = System.currentTimeMillis()
            val r = BoundedHttp.get("http://127.0.0.1:${s.address.port}/slow", readMs = 500)
            assertEquals(-1, r.code); assertNull(r.body)
            assertTrue(System.currentTimeMillis() - t0 < 2_500)
        } finally { s.stop(0) }
    }
}
