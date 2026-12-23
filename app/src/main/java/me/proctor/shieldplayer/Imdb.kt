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
import java.util.zip.GZIPInputStream

/**
 * 1.16 IMDb ratings ("yes add imdb ratings please"). Each title's IMDb id comes from the TMDB details call the app
 * already makes (movies carry imdb_id; shows get external_ids appended), or the provider's own imdb id, and is kept per
 * library title. Once a week, while the app is idle, IMDb's non-commercial dataset `title.ratings.tsv.gz` is streamed
 * from datasets.imdbws.com, decompressed on the fly, and only the ids this TV knows are kept. The file itself is never
 * stored. The hub has no record type for this, so each TV fetches its own.
 *
 * IMDb's non-commercial licence: personal, non-commercial use only, with the attribution [NOTICE].
 */
object Imdb {
    const val NOTICE = "Information courtesy of IMDb (https://www.imdb.com). Used with permission."
    const val HOST = "datasets.imdbws.com"
    const val URL_ = "https://datasets.imdbws.com/title.ratings.tsv.gz"
    const val GZ_CAP = 24L * 1024 * 1024
    const val TSV_CAP = 96L * 1024 * 1024
    const val TOTAL_MS = 5 * 60_000L
    const val MAX_KNOWN = 5_000
    const val MAX_LINES = 5_000_000
    const val DAY_MS = 24 * 3_600_000L
    /** New ids since the last run that justify an early (daily at most) refresh. */
    const val EARLY_AFTER = 25

    private val idRe = Regex("tt[0-9]{7,10}")
    fun validId(s: String?) = s != null && idRe.matches(s)

    data class Rating(val rating: Double, val votes: Int) {
        val label get() = "%.1f".format(java.util.Locale.US, rating)
    }

    // ---------------------------------------------------------------- pure parts (ImdbTest)

    /** Streams IMDb's ratings TSV and keeps only [known] ids. Bounded by [known]'s size and [MAX_LINES]. */
    fun parse(lines: Sequence<String>, known: Set<String>): Map<String, Rating> {
        val it = lines.iterator()
        if (!it.hasNext()) return emptyMap()
        val head = it.next().trimStart('\uFEFF').split('\t')
        val ci = head.indexOf("tconst"); val ri = head.indexOf("averageRating"); val vi = head.indexOf("numVotes")
        if (ci < 0 || ri < 0 || vi < 0) return emptyMap()
        val need = maxOf(ci, ri, vi)
        val out = HashMap<String, Rating>()
        var n = 0
        while (it.hasNext() && n < MAX_LINES && out.size < known.size) {
            val line = it.next(); n++
            if (line.length > 200) continue
            val p = line.split('\t')
            if (p.size <= need) continue
            val id = p[ci]
            if (id !in known) continue
            val r = p[ri].toDoubleOrNull()?.takeIf { x -> x in 1.0..10.0 } ?: continue
            val v = p[vi].toIntOrNull()?.takeIf { x -> x >= 0 } ?: continue
            out[id] = Rating(r, v)
        }
        return out
    }

    /** Due weekly; or a day after the last run when [EARLY_AFTER] new titles have ids; never with nothing known. */
    fun due(lastRun: Long?, newSince: Int, known: Int, now: Long): Boolean {
        if (known == 0) return false
        if (lastRun == null || lastRun <= 0 || lastRun - now > DAY_MS) return true
        val age = now - lastRun
        return age >= Services.WEEK_MS || (newSince >= EARLY_AFTER && age >= DAY_MS)
    }

    /** Known ids: library key -> tt id, newest last, at most [MAX_KNOWN] (oldest dropped). */
    fun addKnown(known: LinkedHashMap<String, String>, key: String, id: String): Boolean {
        if (!validId(id) || key.length > 64 || known[key] == id) return false
        known.remove(key); known[key] = id
        while (known.size > MAX_KNOWN) known.remove(known.keys.first())
        return true
    }

    fun encodeKnown(k: Map<String, String>) = k.entries.joinToString("") { "${it.key}\t${it.value}\n" }
    fun decodeKnown(s: String): LinkedHashMap<String, String> {
        val m = LinkedHashMap<String, String>()
        s.lineSequence().take(MAX_KNOWN * 2).forEach { l -> val p = l.split('\t'); if (p.size == 2) addKnown(m, p[0], p[1]) }
        return m
    }
    fun encodeRatings(r: Map<String, Rating>) = r.entries.sortedBy { it.key }.joinToString("") { "${it.key}\t${it.value.rating}\t${it.value.votes}\n" }
    fun decodeRatings(s: String): Map<String, Rating> = s.lineSequence().take(MAX_KNOWN).mapNotNull { l ->
        val p = l.split('\t'); if (p.size != 3 || !validId(p[0])) return@mapNotNull null
        p[0] to Rating(p[1].toDoubleOrNull()?.takeIf { it in 1.0..10.0 } ?: return@mapNotNull null, p[2].toIntOrNull() ?: return@mapNotNull null)
    }.toMap()

    /** gzip -> lines, with byte caps before and after decompression, a deadline and a stop check. */
    fun lines(raw: InputStream, deadline: Long, stop: () -> Boolean, now: () -> Long = System::currentTimeMillis): java.io.BufferedReader =
        CappedStream(GZIPInputStream(CappedStream(raw, GZ_CAP, deadline, now, stop), 64 * 1024), TSV_CAP, deadline, now, stop).bufferedReader(Charsets.UTF_8)

    // ---------------------------------------------------------------- store and fetch (on the TV)

    var version by mutableIntStateOf(0); private set
    private val flight = SingleFlight()
    @Volatile private var failures = 0
    @Volatile private var retryAt = 0L
    @Volatile private var known: LinkedHashMap<String, String>? = null
    @Volatile private var ratings: Map<String, Rating>? = null
    @Volatile private var newSince = 0
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> ErrorLog.add("imdb", e.javaClass.simpleName) })

    private fun dir(ctx: Context) = File(ctx.filesDir, "imdb").apply { mkdirs() }
    private fun knownMap(ctx: Context): LinkedHashMap<String, String> = synchronized(lock) {
        known ?: (File(dir(ctx), "known.tsv").takeIf { it.isFile }?.let { runCatching { decodeKnown(it.readText().take(512 * 1024)) }.getOrNull() } ?: LinkedHashMap()).also { known = it }
    }
    private fun ratingMap(ctx: Context): Map<String, Rating> = synchronized(lock) {
        ratings ?: (File(dir(ctx), "ratings.tsv").takeIf { it.isFile }?.let { runCatching { decodeRatings(it.readText().take(512 * 1024)) }.getOrNull() } ?: emptyMap()).also { ratings = it }
    }

    /** Remembers a library title's IMDb id (from TMDB or the provider). Written only when it's new. Call off the main thread. */
    fun learn(ctx: Context, libraryKey: String, imdbId: String?) {
        val id = imdbId?.trim() ?: return
        synchronized(lock) {
            val k = knownMap(ctx)
            if (!addKnown(k, libraryKey, id)) return
            newSince++
            runCatching { File(dir(ctx), "known.tsv").writeText(encodeKnown(k)) }
        }
    }

    fun rating(ctx: Context, libraryKey: String): Rating? {
        val id = synchronized(lock) { knownMap(ctx)[libraryKey] } ?: return null
        return ratingMap(ctx)[id]
    }

    /** Weekly (or early, see [due]) while [idle]; single-flight; backs off after a failure. */
    fun kick(ctx: Context, idle: () -> Boolean) {
        val app = ctx.applicationContext
        val f = File(dir(app), "ratings.tsv")
        val k = knownMap(app)
        if (!due(f.takeIf { it.isFile }?.lastModified(), newSince, k.size, System.currentTimeMillis())) return
        if (System.currentTimeMillis() < retryAt || !idle() || !flight.tryStart()) return
        scope.launch {
            try {
                do {
                    if (!Services.roundDue(due(f.takeIf { it.isFile }?.lastModified(), newSince, knownMap(app).size, System.currentTimeMillis()), retryAt, System.currentTimeMillis())) continue // M3
                    delay(20_000)
                    if (!idle()) continue
                    val ids = synchronized(lock) { knownMap(app).values.toHashSet() }
                    val got = runCatching { fetch(ids, stop = { !idle() }) }.getOrElse { ErrorLog.add("imdb", it.javaClass.simpleName); null }
                    if (got == null) { failures++; retryAt = System.currentTimeMillis() + Services.backoffMs(failures); continue }
                    failures = 0; newSince = 0
                    val text = encodeRatings(got)
                    val old = if (f.isFile) runCatching { f.readText() }.getOrNull() else null
                    if (Services.changed(old, text)) { File(dir(app), "ratings.tmp").apply { writeText(text); renameTo(f) } } else f.setLastModified(System.currentTimeMillis())
                    synchronized(lock) { ratings = got }
                    version++
                } while (flight.finish())
            } catch (e: Throwable) { flight.abort(); throw e }
        }
    }

    private fun fetch(known: Set<String>, stop: () -> Boolean): Map<String, Rating>? {
        if (!me.proctor.shieldplayer.preview.NetGate.allowed("imdb")) return null
        val deadline = System.currentTimeMillis() + TOTAL_MS
        var url = URL(URL_)
        repeat(4) {
            if (url.protocol != "https" || url.host != HOST) return null
            val c = url.openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 8_000; c.readTimeout = 20_000
                c.instanceFollowRedirects = false
                c.requestMethod = "GET"
                AppAgent.on(c) // never the device model (M2)
                val code = c.responseCode
                Log.i("CatsEyeImdb", "ratings -> $code")
                if (code != 200 || c.contentLengthLong > GZ_CAP) c.discardBody()
                when {
                    code in 300..399 -> url = SameHost.target(url.toString(), c.getHeaderField("Location"), HOST) ?: return null
                    code != 200 -> { ErrorLog.add("imdb", "HTTP $code"); return null }
                    c.contentLengthLong > GZ_CAP -> return null
                    else -> lines(c.inputStream, deadline, stop).use { r -> return parse(r.lineSequence(), known) }
                }
            } finally { c.disconnect() }
        }
        return null
    }
}

/** Redirects that stay on one https host (no other host, port, user info or scheme). Pure, tested. */
object SameHost {
    fun target(from: String, location: String?, host: String): URL? {
        if (location.isNullOrBlank() || location.length > 2_048) return null
        val u = runCatching { URL(URL(from), location.trim()) }.getOrNull() ?: return null
        if (u.protocol != "https" || !u.host.equals(host, ignoreCase = true) || (u.port != -1 && u.port != 443) || u.userInfo != null) return null
        return u
    }
}
