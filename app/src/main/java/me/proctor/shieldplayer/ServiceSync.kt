package me.proctor.shieldplayer

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Fetching for [Services] and [NetflixTop10], on the TV (the hub has no TMDB key or records for this; running it
 * there would mean a new hub egress, so it stays here). The periodic-work rules from CLAUDE.md:
 * 1. Only due lists are touched, never the library store; files are per list.
 * 2. Single flight: a trigger during a run marks "again".
 * 3. One CoroutineExceptionHandler on the scope; each list is caught on its own.
 * 4. Runs only when triggered by the app being used (Movies or Shows opened, or Home with the Top 10 row on).
 * 5. Back off 30 s doubling to 10 minutes after a failed run.
 * 6. A list whose entries didn't change only gets its date touched.
 * 7. The folder is bounded by count and bytes (oldest first), tested through [Services.DISK_FILES]/[Services.DISK_BYTES].
 * 8. Every request has a timeout and a body cap; TMDB key never logged (paths only).
 * Runs in small batches: at most [Services.RUN_REQUESTS] requests a run, a quarter second apart, then a pause.
 */
object ServiceSync {
    private const val API = "https://api.themoviedb.org/3"
    /** Bumped when lists change on disk, so screens re-match. Read from Compose. */
    var version by mutableIntStateOf(0); private set
    private val flight = SingleFlight()
    @Volatile private var failures = 0
    @Volatile private var retryAt = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> ErrorLog.add("services", e.javaClass.simpleName) })
    private val memo = HashMap<String, Pair<Long, Services.Fetched>>()

    private fun dir(ctx: Context) = File(ctx.filesDir, "services").apply { mkdirs() }

    /** Every list for the current region that's on disk (memoized by file date). */
    fun lists(ctx: Context): List<Pair<Services.ListSpec, Services.Fetched>> {
        val region = WhereToWatch.region(ctx)
        val d = dir(ctx)
        return (Services.specs(region) + WikiOriginals.SOURCES.map { WikiOriginals.spec(it.service) }).mapNotNull { spec ->
            val f = File(d, spec.name + ".tsv")
            if (!f.isFile) return@mapNotNull null
            val at = f.lastModified()
            synchronized(memo) { memo[spec.name]?.takeIf { it.first == at }?.let { return@mapNotNull spec to it.second } }
            val fetched = runCatching { Services.decode(spec.name, f.readText().take(Services.DISK_BYTES.toInt()), Services.readCap(spec)) }.getOrNull() ?: return@mapNotNull null
            synchronized(memo) { memo[spec.name] = at to fetched }
            spec to fetched
        }
    }

    /** Starts a background run if anything is due. Cheap to call often. */
    fun kick(ctx: Context) {
        val app = ctx.applicationContext
        kickWiki(app)
        if (Tmdb.key(app)?.let { Tmdb.validKeyShape(it) } != true) return
        if (System.currentTimeMillis() < retryAt) return
        if (!flight.tryStart()) return
        scope.launch {
            try {
                var rounds = 0
                do {
                    if (System.currentTimeMillis() < retryAt) continue // a queued round waits out the backoff (M3)
                    var more = runOnce(app)
                    while (more && rounds < 30) { rounds++; delay(30_000); more = runOnce(app) }
                } while (flight.finish())
            } catch (e: Throwable) {
                flight.abort(); throw e
            }
        }
    }

    /** One batch. True when lists are still due after it (and nothing failed). */
    private suspend fun runOnce(ctx: Context): Boolean {
        val now = System.currentTimeMillis()
        val d = dir(ctx)
        val due = Services.specs(WhereToWatch.region(ctx)).filter { s -> Services.due(File(d, s.name + ".tsv").takeIf { it.isFile }?.lastModified(), now) }
        if (due.isEmpty()) return false
        var changed = false
        for (spec in Services.plan(due)) {
            val ok = runCatching { fetchList(ctx, d, spec) }.getOrElse { ErrorLog.add("services", it.javaClass.simpleName); null }
            if (ok == null) { failures++; retryAt = System.currentTimeMillis() + Services.backoffMs(failures); if (changed) version++; return false }
            changed = changed || ok
            delay(1_500)
        }
        failures = 0
        trim(d)
        if (changed) version++
        return due.size > Services.plan(due).size
    }

    /** Fetches every page of one list. True when the file changed, false when only its date moved, null on failure. */
    private suspend fun fetchList(ctx: Context, d: File, spec: Services.ListSpec): Boolean? {
        val entries = ArrayList<Services.Entry>()
        var total = 0
        var page = 1
        var pages = 1
        while (page <= minOf(pages, spec.maxPages)) {
            val url = Services.url(API, spec, page) ?: return null
            val body = call(ctx, url) ?: return null
            val p = Services.parsePage(body, spec.tv) ?: return null
            if (page == 1) { total = p.total; pages = p.pages }
            entries += p.entries
            page++
            delay(Services.SPACING_MS)
        }
        val text = Services.encode(Services.Fetched(spec.name, total, entries.distinctBy { it.id }.take(Services.maxEntries(spec.mode))))
        val f = File(d, spec.name + ".tsv")
        val old = if (f.isFile) runCatching { f.readText() }.getOrNull() else null
        return if (Services.changed(old, text)) {
            val tmp = File(d, spec.name + ".tmp"); tmp.writeText(text); tmp.renameTo(f); true
        } else { f.setLastModified(System.currentTimeMillis()); false }
    }

    private fun call(ctx: Context, url: String): String? {
        val k = Tmdb.key(ctx)?.takeIf { Tmdb.validKeyShape(it) } ?: return null
        val bearer = k.startsWith("eyJ")
        val full = if (bearer) url else "$url&api_key=" + URLEncoder.encode(k, "UTF-8")
        val r = BoundedHttp.get(full, buildMap { put("Accept", "application/json"); if (bearer) put("Authorization", "Bearer $k") }, maxBytes = Services.BODY_CAP)
        Log.i("CatsEyeServices", "call ${url.removePrefix(API).substringBefore('?')} -> ${r.code}") // the path only
        if (r.body == null) ErrorLog.add("services", if (r.code == -1) "network" else "HTTP ${r.code}")
        return r.body
    }

    // ---------------------------------------------------------------- Wikipedia originals (movies, unioned with TMDB)

    private val wikiFlight = SingleFlight()
    @Volatile private var wikiFailures = 0
    @Volatile private var wikiRetryAt = 0L

    /**
     * en.wikipedia.org (MediaWiki API, originals lists only), approved by the owner 2026-11-29 ("b is fine"). https,
     * GET, no redirects, a 3 MB body cap and timeouts per page, a second between requests, weekly per service,
     * single-flight. The pages read are kept beside each list ("<name>.pages").
     */
    fun kickWiki(ctx: Context) {
        val app = ctx.applicationContext
        if (System.currentTimeMillis() < wikiRetryAt || !wikiFlight.tryStart()) return
        scope.launch {
            try {
                do {
                    if (System.currentTimeMillis() < wikiRetryAt) continue // a queued round waits out the backoff (M3)
                    val d = dir(app)
                    var changed = false
                    for (src in WikiOriginals.SOURCES) {
                        val spec = WikiOriginals.spec(src.service)
                        val f = File(d, spec.name + ".tsv")
                        if (!Services.due(f.takeIf { it.isFile }?.lastModified(), System.currentTimeMillis())) continue
                        val r = runCatching { fetchWiki(src) }.getOrElse { ErrorLog.add("wiki", it.javaClass.simpleName); null }
                        if (r == null) { wikiFailures++; wikiRetryAt = System.currentTimeMillis() + Services.backoffMs(wikiFailures); break }
                        wikiFailures = 0
                        val (pages, films) = r
                        val text = Services.encode(Services.Fetched(spec.name, films.size, WikiOriginals.entries(films)))
                        val old = if (f.isFile) runCatching { f.readText() }.getOrNull() else null
                        if (Services.changed(old, text)) { File(d, spec.name + ".tmp").apply { writeText(text); renameTo(f) }; changed = true }
                        else f.setLastModified(System.currentTimeMillis())
                        val pf = File(d, spec.name + ".pages"); val pt = pages.joinToString("\n")
                        if (Services.changed(if (pf.isFile) runCatching { pf.readText() }.getOrNull() else null, pt)) pf.writeText(pt)
                        delay(1_000)
                    }
                    if (changed) version++
                } while (wikiFlight.finish())
            } catch (e: Throwable) { wikiFlight.abort(); throw e }
        }
    }

    private suspend fun fetchWiki(src: WikiOriginals.Source): Pair<List<String>, List<WikiOriginals.Film>>? {
        val pages = src.prefix?.let { p -> wikiGet(WikiOriginals.prefixUrl(p))?.let { WikiOriginals.parsePrefix(it, p) } ?: return null } ?: src.pages
        val films = ArrayList<WikiOriginals.Film>()
        val used = ArrayList<String>()
        for (page in pages.take(WikiOriginals.MAX_PAGES)) {
            delay(1_000)
            val body = wikiGet(WikiOriginals.parseUrl(page)) ?: continue // a missing page is skipped, not a failure
            val wt = WikiOriginals.wikitextOf(body) ?: continue
            val got = WikiOriginals.parseFilms(wt, page)
            if (got.isNotEmpty()) used += page
            films += got
            if (films.size >= WikiOriginals.MAX_FILMS) break
        }
        if (used.isEmpty()) return null
        return used to films.distinctBy { TitleNorm.norm(it.title) to it.year }.take(WikiOriginals.MAX_FILMS)
    }

    private fun wikiGet(url: String): String? {
        val r = BoundedHttp.get(url, mapOf("Accept" to "application/json", "User-Agent" to WikiOriginals.USER_AGENT), connectMs = 8_000, readMs = 20_000, maxBytes = WikiOriginals.BODY_CAP)
        Log.i("CatsEyeWiki", "wiki -> ${r.code}")
        if (r.body == null) ErrorLog.add("wiki", if (r.code == -1) "network" else "HTTP ${r.code}")
        return r.body
    }

    /** 1.19: to the current caps now (StorageGuard). */
    fun trimNow(ctx: Context) = trim(dir(ctx))

    private fun trim(d: File) {
        val files = d.listFiles().orEmpty().filter { it.isFile && it.name != TOP10_FILE }
        trimPlan(files.map { DiskTrim.Entry(it.name, it.length(), it.lastModified()) }).forEach { File(d, it).delete() }
    }

    /** Pure: stray temp files, then oldest first past [Services.DISK_FILES] files or [Services.DISK_BYTES] bytes. */
    fun trimPlan(files: List<DiskTrim.Entry>, maxFiles: Int = minOf(Services.DISK_FILES, StorageGuard.caps.servicesFiles),
                 maxBytes: Long = minOf(Services.DISK_BYTES, StorageGuard.caps.servicesBytes)): List<String> {
        val out = files.filter { it.name.endsWith(".tmp") }.map { it.name }.toMutableList()
        val keep = files.filter { it.name !in out }.sortedByDescending { it.usedAt }
        var bytes = 0L
        keep.forEachIndexed { i, f -> bytes += f.bytes; if (i >= maxFiles || bytes > maxBytes) out += f.name }
        return out
    }

    // ---------------------------------------------------------------- Netflix Top 10

    /**
     * Netflix's own weekly Top 10 country file on www.netflix.com (public Top 10 file only), approved by the owner
     * 2026-11-29 ("yes approve netflix.com"). https only, GET only; redirects only to https on www.netflix.com itself
     * (at most [Top10Fetch.MAX_REDIRECTS]); a ~60 MB byte cap and a total time limit. Streamed line by line: only the US
     * newest week (at most 20 rows) is ever held, never the file, in memory or on disk. Weekly, single-flight, and only
     * while the app is idle (on a browse screen, nothing playing). Each TV fetches its own: the hub has no record type
     * for this, and adding one isn't simple.
     */
    const val TOP10_FILE = "top10.txt"
    const val TOP10_COUNTRY = "US"
    private val top10Flight = SingleFlight()
    @Volatile private var top10RetryAt = 0L
    @Volatile private var top10Failures = 0
    var top10Version by mutableIntStateOf(0); private set

    fun top10(ctx: Context): NetflixTop10.Week? {
        val f = File(dir(ctx), TOP10_FILE).takeIf { it.isFile } ?: return null
        return runCatching { decodeTop10(f.readText().take(16 * 1024)) }.getOrNull()
    }

    /** [idle]: true while nothing plays (checked before starting and all through the download, which stops if not). */
    fun kickTop10(ctx: Context, idle: () -> Boolean) {
        val app = ctx.applicationContext
        val f = File(dir(app), TOP10_FILE)
        if (!Services.due(f.takeIf { it.isFile }?.lastModified(), System.currentTimeMillis())) return
        if (System.currentTimeMillis() < top10RetryAt || !idle() || !top10Flight.tryStart()) return
        scope.launch {
            try {
                do {
                    if (!Services.roundDue(Services.due(f.takeIf { it.isFile }?.lastModified(), System.currentTimeMillis()), top10RetryAt, System.currentTimeMillis())) continue // M3
                    delay(Top10Fetch.IDLE_WAIT_MS) // let the screen settle; skip if a player started meanwhile
                    if (!idle()) continue
                    val week = runCatching { Top10Fetch.fetch(TOP10_COUNTRY, stop = { !idle() }) }.getOrElse { ErrorLog.add("top10", it.javaClass.simpleName); null }
                    if (week == null) { top10Failures++; top10RetryAt = System.currentTimeMillis() + Services.backoffMs(top10Failures) }
                    else {
                        top10Failures = 0
                        val text = encodeTop10(week)
                        val old = if (f.isFile) runCatching { f.readText() }.getOrNull() else null
                        if (Services.changed(old, text)) { f.writeText(text); top10Version++ } else f.setLastModified(System.currentTimeMillis())
                    }
                } while (top10Flight.finish())
            } catch (e: Throwable) { top10Flight.abort(); throw e }
        }
    }

    fun encodeTop10(w: NetflixTop10.Week) = "v1\t${w.week}\n" + w.entries.joinToString("") { "${if (it.tv) "t" else "m"}\t${it.rank}\t${it.title.replace('\t', ' ')}\n" }

    fun decodeTop10(s: String): NetflixTop10.Week? {
        val lines = s.lines()
        val head = lines.firstOrNull()?.split('\t') ?: return null
        if (head.size != 2 || head[0] != "v1") return null
        val e = lines.drop(1).take(20).mapNotNull { l ->
            val p = l.split('\t'); if (p.size != 3) return@mapNotNull null
            NetflixTop10.Entry(p[0] == "t", p[1].toIntOrNull()?.takeIf { it in 1..10 } ?: return@mapNotNull null, p[2].take(NetflixTop10.MAX_TITLE))
        }
        return NetflixTop10.Week(head[1], e)
    }
}

/** An InputStream that stops (with an exception) past [cap] bytes, past [deadline] (wall clock ms), or when [stop] says so. */
class CappedStream(private val inner: InputStream, private val cap: Long, private val deadline: Long, private val clock: () -> Long = System::currentTimeMillis,
                   private val stop: () -> Boolean = { false }) : InputStream() {
    var read = 0L; private set
    private var checks = 0
    private fun check(n: Int) {
        if (n > 0) read += n
        if (read > cap) throw java.io.IOException("over the size cap")
        if (clock() > deadline) throw java.io.IOException("past the deadline")
        if (checks++ % 64 == 0 && stop()) throw java.io.IOException("stopped: not idle")
    }
    override fun read(): Int { val b = inner.read(); if (b >= 0) check(1) else check(0); return b }
    override fun read(b: ByteArray, off: Int, len: Int): Int { val n = inner.read(b, off, len); check(n); return n }
    override fun close() = inner.close()
}

/** The Netflix Top 10 download: the URL, the redirect rule and the caps. The rule is pure and unit tested. */
object Top10Fetch {
    const val HOST = "www.netflix.com"
    const val URL_ = "https://www.netflix.com/tudum/top10/data/all-weeks-countries.tsv"
    const val CAP = 60L * 1024 * 1024
    const val TOTAL_MS = 5 * 60_000L
    const val MAX_REDIRECTS = 3
    const val IDLE_WAIT_MS = 20_000L

    /** Where a redirect may go: https on www.netflix.com only (no other host, port, user info or scheme). Else null. */
    fun redirectTarget(from: String, location: String?): URL? = SameHost.target(from, location, HOST)

    /** GET with same-host redirects; streams and parses as it reads. Null on any refusal or failure. */
    fun fetch(country: String, stop: () -> Boolean, now: () -> Long = System::currentTimeMillis): NetflixTop10.Week? {
        if (!me.proctor.shieldplayer.preview.NetGate.allowed("top10")) return null
        val deadline = now() + TOTAL_MS
        var url = URL(URL_)
        repeat(MAX_REDIRECTS + 1) {
            if (url.protocol != "https" || url.host != HOST) return null
            val c = url.openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 8_000; c.readTimeout = 20_000
                c.instanceFollowRedirects = false
                c.requestMethod = "GET"
                c.setRequestProperty("Accept", "text/tab-separated-values, text/plain")
                AppAgent.on(c) // never the device model (M2)
                val code = c.responseCode
                Log.i("CatsEyeTop10", "top10 -> $code") // never the URL's query, nothing about the TV
                if (code != 200 || c.contentLengthLong > CAP) c.discardBody()
                when {
                    code in 300..399 -> { url = redirectTarget(url.toString(), c.getHeaderField("Location")) ?: run { ErrorLog.add("top10", "redirect refused"); return null } }
                    code != 200 -> { ErrorLog.add("top10", "HTTP $code"); return null }
                    c.contentLengthLong > CAP -> return null
                    else -> CappedStream(c.inputStream, CAP, deadline, now, stop).bufferedReader(Charsets.UTF_8).use { r ->
                        return NetflixTop10.parse(r.lineSequence(), country)
                    }
                }
            } finally { c.disconnect() }
        }
        return null
    }
}
