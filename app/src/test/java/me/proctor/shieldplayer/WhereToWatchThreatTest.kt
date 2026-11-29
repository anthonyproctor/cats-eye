package me.proctor.shieldplayer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** One test (or more) per MUST in docs/design/threat-1.11.md. */
class WhereToWatchThreatTest {
    /** A pretend device: [installed] packages resolve to themselves unless [hijack] says another package answers. */
    private class FakeEnv(val installed: Set<String>, val viewOk: Boolean = true, val hijack: Map<String, String> = emptyMap(), val throwOnStart: Boolean = false) : LaunchEnv {
        val started = ArrayList<Pair<String, String>>() // (url or "home", package)
        override fun resolveView(url: String, pkg: String) = if (pkg in installed && viewOk) hijack[pkg] ?: pkg else null
        override fun resolveHome(pkg: String) = if (pkg in installed) hijack[pkg] ?: pkg else null
        override fun startView(url: String, pkg: String) { if (throwOnStart) throw SecurityException("no"); started += url to pkg }
        override fun startHome(pkg: String) { started += "home" to pkg }
    }

    private val hostile = listOf("intent://x#Intent;component=evil/.A;end", "javascript:alert(1)", "tel:911", "android-app://evil")
    private val netflix = StreamingApps.byId("netflix")!!

    // M1: launches come only from the table; nothing TMDB sent is ever launched.
    @Test fun m1HostileTmdbDataNeverReachesAnIntent() {
        val body = """{"results":{"US":{"link":"${hostile[0]}","flatrate":[
            {"provider_id":8,"provider_name":"Netflix","logo_path":"${hostile[1]}"},
            {"provider_id":9,"provider_name":"${hostile[0]}","logo_path":"https://evil.example/x.png"},
            {"provider_id":10,"provider_name":"${hostile[2]}"}]}}}"""
        val a = WatchData.parseProviders(body, "US")!!
        val services = WatchSections.resolve(a) { app -> app.packages.first() }
        assertEquals(listOf("netflix"), services.mapNotNull { it.app?.id }) // hostile names map to no app, so no action
        val env = FakeEnv(StreamingApps.allPackages.toSet())
        for (app in StreamingApps.ALL) for (h in hostile) {
            assertTrue(WatchLaunch.open(env, true, app, app.packages.first(), "Title $h"))
            WatchLaunch.getApp(env, true, app, fireTv = false); WatchLaunch.getApp(env, true, app, fireTv = true)
        }
        assertTrue(env.started.isNotEmpty())
        for ((url, pkg) in env.started) {
            assertTrue(pkg, pkg in StreamingApps.allPackages)
            for (h in hostile) assertFalse(url, url.contains(h))
            assertTrue(url, url == "home" || url.startsWith("https://") || url.startsWith("market://details?id=") || url.startsWith("amzn://apps/android?p="))
        }
    }

    // M2: resolve before launch; a different package answering means that step is skipped.
    @Test fun m2ResolveCheckSkipsAHijackedStep() {
        val env = FakeEnv(setOf("com.netflix.ninja"), hijack = mapOf("com.netflix.ninja" to "com.evil"))
        assertFalse(WatchLaunch.canOpen(env, netflix, "com.netflix.ninja"))
        assertFalse(WatchLaunch.open(env, true, netflix, "com.netflix.ninja", "X"))
        assertTrue(env.started.isEmpty())
        // The search step doesn't resolve: home is tried next.
        val env2 = FakeEnv(setOf("com.netflix.ninja"), viewOk = false)
        assertTrue(WatchLaunch.open(env2, true, netflix, "com.netflix.ninja", "X"))
        assertEquals(listOf("home" to "com.netflix.ninja"), env2.started)
        // Starting throws (SecurityException): fall back one step.
        val env3 = FakeEnv(setOf("com.netflix.ninja"), throwOnStart = true)
        assertTrue(WatchLaunch.open(env3, true, netflix, "com.netflix.ninja", "X"))
        assertEquals(listOf("home" to "com.netflix.ninja"), env3.started)
        // A package that isn't the table's is refused outright.
        assertFalse(WatchLaunch.open(FakeEnv(setOf("com.evil")), true, netflix, "com.evil", "X"))
        // Get the app: only through the pinned store.
        val noStore = FakeEnv(emptySet())
        assertFalse(WatchLaunch.canGet(noStore, netflix, false)); assertFalse(WatchLaunch.getApp(noStore, true, netflix, false))
        val play = FakeEnv(setOf("com.android.vending"))
        assertTrue(WatchLaunch.getApp(play, true, netflix, false))
        assertEquals(listOf("market://details?id=com.netflix.ninja" to "com.android.vending"), play.started)
    }

    private fun mainSources(): List<File> {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        return root.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.toList()
    }

    // M3: no launch without a key press. Launch calls live only in OK handlers; the search intent path has none.
    @Test fun m3OnlyOkHandlersLaunch() {
        val callers = mainSources().filter { f -> f.readText().let { "WatchLaunch.open(" in it || "WatchLaunch.getApp(" in it } }
        assertEquals(listOf("WhereToWatchUi.kt"), callers.map { it.name })
        val lines = callers.single().readLines()
        lines.forEachIndexed { i, l ->
            if ("WatchLaunch.open(" in l || "WatchLaunch.getApp(" in l) {
                val ctx = lines.subList(maxOf(0, i - 3), i + 1).joinToString("\n")
                assertTrue("line ${i + 1} isn't in an OK handler", "onClick" in ctx || "fun openFirst" in ctx)
            }
        }
        // openFirst runs only from a card's OK (the search row callback).
        val openFirstUsers = mainSources().filter { "openFirst(" in it.readText() }.map { it.name }.toSet()
        assertEquals(setOf("WhereToWatchUi.kt", "SearchScreen.kt"), openFirstUsers)
        val search = mainSources().first { it.name == "SearchScreen.kt" }.readText()
        assertTrue(Regex("""whereToWatchItems\(watch, watchUi\) \{ w -> openFirst\(ctx, state, w\) \}""").containsMatchIn(search))
        // The exported activity's search intent only fills the query.
        val main = mainSources().first { it.name == "MainActivity.kt" }.readText()
        for (s in listOf("WatchLaunch", "openFirst", "AndroidLaunchEnv", "WhereToWatch", "setPackage")) assertFalse(s, s in main)
    }

    // M4: the profile's "Open other apps".
    @Test fun m4ProfileSettingHidesSectionsAndRefusesLaunches() {
        assertTrue(WatchPolicy.allowed(null, profileHasPin = false))
        assertFalse(WatchPolicy.allowed(null, profileHasPin = true))     // a PIN profile starts off
        assertTrue(WatchPolicy.allowed(true, profileHasPin = true))
        assertFalse(WatchPolicy.allowed(false, profileHasPin = false))
        val hit = WatchData.Hit("603", false, "The Matrix", 1999, null)
        val a = WatchData.Availability(listOf(WatchData.Offer(8, "Netflix", "flatrate", 1)))
        assertNull(WatchSections.build("matrix", allowed = false, listOf(hit), listOf(a)) { it.packages.first() })
        val env = FakeEnv(setOf("com.netflix.ninja"))
        assertFalse(WatchLaunch.open(env, allowed = false, netflix, "com.netflix.ninja", "X"))
        assertFalse(WatchLaunch.getApp(FakeEnv(setOf("com.android.vending")), allowed = false, netflix, false))
        assertTrue(env.started.isEmpty())
        // An ordinary profile (adult categories hidden, the default) still gets them, and TMDB is asked for no adult titles.
        val r = WatchSections.build("matrix", allowed = true, listOf(hit), listOf(a)) { it.packages.first() }!!
        assertEquals(1, r.onApps.size)
        assertTrue(WatchData.searchUrl("https://api.themoviedb.org/3", "matrix")!!.contains("include_adult=false"))
    }

    // M5: bounded parsing, and a clear "couldn't check" instead of a crash.
    @Test fun m5HostileBodiesAreSurvived() {
        val fiveMb = "a".repeat(5 * 1024 * 1024)
        assertNull(WatchData.parseProviders(fiveMb, "US")); assertNull(WatchData.parseSearch(fiveMb))
        val deep = "[".repeat(10_000) + "]".repeat(10_000)
        assertNull(WatchData.parseProviders(deep, "US")); assertNull(WatchData.parseSearch(deep))
        assertNull(runCatching { MiniJson.parse("{\"a\":" + deep + "}") }.getOrNull())
        val tenK = (1..10_000).joinToString(",") { """{"provider_id":$it,"provider_name":"P$it"}""" }
        assertEquals(50, WatchData.parseProviders("""{"results":{"US":{"flatrate":[$tenK]}}}""", "US")!!.offers.size) // 50 per kind
        val other = (20_001..30_000).joinToString(",") { """{"provider_id":$it,"provider_name":"Q$it"}""" }
        assertEquals(WatchData.MAX_OFFERS, WatchData.parseProviders("""{"results":{"US":{"flatrate":[$tenK],"free":[$other]}}}""", "US")!!.offers.size)
        val name = WatchData.parseProviders("""{"results":{"US":{"flatrate":[{"provider_id":1,"provider_name":"${"n".repeat(1024 * 1024)}"}]}}}""", "US")!!.offers.single().name
        assertEquals(WatchData.MAX_NAME, name.length)
        // Ordinary JSON just under the depth cap still parses.
        assertNotNull(MiniJson.parse("[".repeat(MiniJson.MAX_DEPTH) + "]".repeat(MiniJson.MAX_DEPTH)))
        // The section says it couldn't check: search failed, or every title's call failed.
        assertTrue(WatchSections.build("q", true, null, emptyList()) { null }!!.failed)
        val hit = WatchData.Hit("1", false, "T", null, null)
        assertTrue(WatchSections.build("q", true, listOf(hit, hit.copy(tmdbId = "2")), listOf(null, null)) { null }!!.failed)
        assertFalse(WatchSections.build("q", true, emptyList(), emptyList()) { null }!!.failed)
    }

    // M6: logos and posters only from image.tmdb.org, only plain file names.
    @Test fun m6ImagePathsAreCheckedBeforeAnyFetch() {
        for (bad in listOf("https://evil.example/x.jpg", "/../x.jpg", "/a/../b.jpg", "/x.jpg?y=1", "//evil.example/x.jpg", "/x.gif", "x.jpg", "/x.jpg#a"))
            assertNull(bad, WatchData.posterUrl(bad))
        assertEquals("https://image.tmdb.org/t/p/w342/abc_D-1.jpg", WatchData.posterUrl("/abc_D-1.jpg"))
        // Provider logos aren't read at all.
        val a = WatchData.parseProviders("""{"results":{"US":{"flatrate":[{"provider_id":8,"provider_name":"Netflix","logo_path":"https://evil.example/l.png"}]}}}""", "US")!!
        assertFalse(a.toString().contains("evil"))
    }

    // M7: the installed-app list stays on this TV.
    @Test fun m7InstalledAppsNeverLeave() {
        val planted = StreamingApps.allPackages
        val env = FakeEnv(planted.toSet())
        val hit = WatchData.Hit("603", false, "The Matrix", 1999, null)
        val a = WatchData.Availability(StreamingApps.ALL.mapIndexed { i, app -> WatchData.Offer(i + 1, app.name, "flatrate", i) })
        WatchSections.build("matrix", true, listOf(hit), listOf(a)) { app -> app.packages.firstOrNull { WatchLaunch.canOpen(env, app, it) } }
        val urls = listOf(WatchData.searchUrl("https://api.themoviedb.org/3", "matrix")!!, WatchData.providersUrl("https://api.themoviedb.org/3", "603", false)!!)
        val report = ErrorLog.report(emptyMap())
        for (p in planted) {
            urls.forEach { assertFalse("$p in $it", it.contains(p)) }
            assertFalse("$p in report", report.contains(p))
        }
        // Nothing that syncs, reports or serves status knows about it.
        for (f in mainSources().filter { it.path.contains("/sync/") || it.name in setOf("Features.kt", "PlayerTools.kt") })
            for (s in listOf("WatchSections", "WatchService", "StreamingApps", "WhereToWatch", "AndroidLaunchEnv")) assertFalse("${f.name} uses $s", s in f.readText())
        // Log lines in the feature never name a package.
        for (f in mainSources().filter { it.name.startsWith("WhereToWatch") }) f.readLines().filter { "Log." in it || "ErrorLog.add" in it }
            .forEach { assertFalse(it, Regex("pkg|packages|installed|openable").containsMatchIn(it)) }
    }

    // M8: the disk cache keeps 500 files, 1 MB, and a day.
    @Test fun m8CacheBounds() {
        val now = 1_000_000_000L
        val files = (1..600).map { WatchDiskTrim.Entry("m$it-US.txt", 200, now - (600 - it) * 1000L) }
        val gone = WatchDiskTrim.plan(files, WhereToWatch.DISK_COUNT, WhereToWatch.DISK_BYTES, 86_400_000L, now)
        assertEquals(100, gone.size); assertEquals("m1-US.txt", gone.first())
        val fat = (1..600).map { WatchDiskTrim.Entry("f$it", 4096, now - (600 - it) * 1000L) }
        val keep = fat.size - WatchDiskTrim.plan(fat, WhereToWatch.DISK_COUNT, WhereToWatch.DISK_BYTES, 86_400_000L, now).size
        assertTrue(keep * 4096L <= WhereToWatch.DISK_BYTES)
        assertTrue(WatchDiskTrim.fresh(now - 3_600_000L, 86_400_000L, now))
        assertFalse(WatchDiskTrim.fresh(now - 86_400_001L, 86_400_000L, now))  // older than a day: fetch again
        assertFalse(WatchDiskTrim.fresh(now + 60_000L, 86_400_000L, now))      // from the future: fetch again
    }

    // M9: the manifest asks to see packages only, all from the launch table, and adds no permission.
    @Test fun m9ManifestQueriesArePackagesFromTheTable() {
        val m = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml")).first { it.isFile }.readText()
        assertFalse(m.contains("QUERY_ALL_PACKAGES"))
        val queries = m.substringAfter("<queries>").substringBefore("</queries>")
        val pkgs = Regex("""<package android:name="([^"]+)" />""").findAll(queries).map { it.groupValues[1] }.toList()
        for (p in pkgs) assertTrue("$p isn't in the launch table", p in StreamingApps.allPackages)
        // The intent queries are the three from before 1.11 (speech, https links for trailers, vnd.youtube).
        assertEquals(3, Regex("<intent>").findAll(queries).count())
        assertEquals(setOf("android.speech.action.RECOGNIZE_SPEECH", "android.intent.action.VIEW"), Regex("""<action android:name="([^"]+)" />""").findAll(queries).map { it.groupValues[1] }.toSet())
        assertEquals(setOf("https", "vnd.youtube"), Regex("""<data android:scheme="([^"]+)" />""").findAll(queries).map { it.groupValues[1] }.toSet())
        val perms = Regex("""<uses-permission android:name="([^"]+)" />""").findAll(m).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("android.permission.INTERNET", "android.permission.WAKE_LOCK", "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_SPECIAL_USE", "android.permission.CHANGE_WIFI_MULTICAST_STATE", "android.permission.REQUEST_INSTALL_PACKAGES",
            // Not from 1.11: the 1.12 reminders permission, approved by the owner 2026-11-29 (threat-1.12 M13, LiveExtrasTest).
            // Still an exact set, so Where to watch adding any permission fails here.
            "android.permission.POST_NOTIFICATIONS"), perms)
    }

    // M10: TMDB ids are plain numbers before they touch a URL, a file name or a log line.
    @Test fun m10TmdbIdsAreChecked() {
        val api = "https://api.themoviedb.org/3"
        for (bad in listOf("603?x=1", "603/../1", "603#a", "MARKER-zz9", "", "0", "0603", "-1", "12345678901", "60 3", "603\n"))
            { assertFalse(bad, WatchData.validId(bad)); assertNull(bad, WatchData.providersUrl(api, bad, false)); assertNull(WatchData.providersUrl(api, bad, true)) }
        assertEquals("$api/movie/603/watch/providers", WatchData.providersUrl(api, "603", false))
        assertEquals("$api/tv/1399/watch/providers", WatchData.providersUrl(api, "1399", true))
        // Search hits with odd ids are dropped at parse time.
        assertTrue(WatchData.parseSearch("""{"results":[{"media_type":"movie","id":0,"title":"Z"},{"media_type":"movie","id":99999999999,"title":"Big"}]}""")!!.isEmpty())
        // The artwork path (provider-sent ids) uses the same check before building /movie/{id} or /tv/{id}.
        val art = mainSources().first { it.name == "Artwork.kt" }.readText()
        assertEquals(2, Regex("""tmdbId\?\.takeIf \{ WatchData\.validId\(it\) \}""").findAll(art).count())
    }

    // M11: typing ten characters quickly makes one lookup, for the whole word.
    @Test fun m11SearchIsDebounced() = runBlocking {
        val calls = AtomicInteger(); var last = ""
        val scope = CoroutineScope(Dispatchers.Default)
        val r = WatchSearchRunner(scope, quietMs = 150) { q -> calls.incrementAndGet(); last = q }
        val word = "terminator"
        for (i in 1..word.length) { r.submit(word.take(i)); delay(20) }
        delay(600)
        assertEquals(1, calls.get()); assertEquals(word, last)
    }
}
