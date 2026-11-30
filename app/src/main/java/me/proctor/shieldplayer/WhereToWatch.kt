package me.proctor.shieldplayer

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.proctor.shieldplayer.sync.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * Where to watch (1.11). Which streaming apps are on this TV, which of them carry a title (TMDB watch providers,
 * data from JustWatch), and how to open each app at its search for the title, or at its home screen.
 *
 * Services come only from the apps installed on this device; the list of them stays in memory on this TV and never
 * goes into a log, a report, a synced record or a TMDB request. Every launch comes from the table below, pinned to
 * an explicit package, resolve-checked, and only after the viewer presses OK. Threat check: docs/design/threat-1.11.md.
 */

// ---------------------------------------------------------------- the launch table

/**
 * One streaming app. [packages] are every package name it ships under (TV first); [tvPackage] and [firePackage] are
 * what "Get the app" opens in Google Play and the Amazon Appstore. [searchLink] has `{q}` for the URL-encoded title
 * and is the only template: TMDB gives no per-app title ids, so there is no title-page step.
 * [verified] is true only once someone has tried the links on a real Shield and a real Fire TV. Nothing has been.
 * [onShield] are packages seen installed on the owner's Shield (read-only `pm list packages`, 2026-11-29): the package
 * name is confirmed there, the link format still isn't.
 */
data class StreamingApp(
    val id: String,
    val name: String,
    val packages: List<String>,
    val tvPackage: String,
    val firePackage: String?,
    val searchLink: String?,
    val verified: Boolean,
    /** Normalized TMDB provider names (see [StreamingApps.norm]) that mean this app; matched as whole words. */
    val tmdbNames: List<String>,
    val onShield: List<String> = emptyList(),
) {
    /** What the deep-link table says about this row. */
    val status: String get() = when {
        verified -> "verified on device"
        onShield.isNotEmpty() -> "package confirmed on Shield; link format unverified"
        else -> "unverified"
    }
}

object StreamingApps {
    val ALL: List<StreamingApp> = listOf(
        StreamingApp("netflix", "Netflix", listOf("com.netflix.ninja", "com.netflix.mediaclient"), "com.netflix.ninja", "com.netflix.ninja",
            "https://www.netflix.com/search?q={q}", false, listOf("netflix"), onShield = listOf("com.netflix.ninja")),
        StreamingApp("prime", "Prime Video", listOf("com.amazon.amazonvideo.livingroom", "com.amazon.amazonvideo.livingroom.nvidia", "com.amazon.avod.thirdpartyclient", "com.amazon.avod"),
            "com.amazon.amazonvideo.livingroom", null, // built into Fire TV: nothing to get
            "https://www.amazon.com/gp/video/search?phrase={q}", false, listOf("amazon prime video", "amazon video", "prime video"),
            onShield = listOf("com.amazon.amazonvideo.livingroom", "com.amazon.amazonvideo.livingroom.nvidia")),
        StreamingApp("disney", "Disney+", listOf("com.disney.disneyplus"), "com.disney.disneyplus", "com.disney.disneyplus",
            "https://www.disneyplus.com/search?q={q}", false, listOf("disney plus")),
        StreamingApp("max", "HBO Max", listOf("com.wbd.stream", "com.hbo.hbonow"), "com.wbd.stream", "com.wbd.stream",
            "https://play.hbomax.com/search?q={q}", false, listOf("max", "hbo max")),
        StreamingApp("hulu", "Hulu", listOf("com.hulu.livingroomplus", "com.hulu.plus"), "com.hulu.livingroomplus", "com.hulu.livingroomplus",
            "https://www.hulu.com/search?q={q}", false, listOf("hulu"), onShield = listOf("com.hulu.livingroomplus")),
        StreamingApp("peacock", "Peacock", listOf("com.peacocktv.peacockandroid"), "com.peacocktv.peacockandroid", "com.peacocktv.peacockandroid",
            "https://www.peacocktv.com/search?q={q}", false, listOf("peacock"), onShield = listOf("com.peacocktv.peacockandroid")),
        StreamingApp("paramount", "Paramount+", listOf("com.cbs.ott", "com.cbs.app"), "com.cbs.ott", "com.cbs.ott",
            "https://www.paramountplus.com/search/?q={q}", false, listOf("paramount plus", "paramount")),
        StreamingApp("appletv", "Apple TV", listOf("com.apple.atve.androidtv.appletv", "com.apple.atve.amazon.appletv", "com.apple.atve.android.appletv"),
            "com.apple.atve.androidtv.appletv", "com.apple.atve.amazon.appletv",
            "https://tv.apple.com/search?term={q}", false, listOf("apple tv")),
        StreamingApp("youtubetv", "YouTube TV", listOf("com.google.android.youtube.tvunplugged"), "com.google.android.youtube.tvunplugged", null,
            null, false, listOf("youtube tv")),
        StreamingApp("youtube", "YouTube", listOf("com.google.android.youtube.tv", "com.amazon.firetv.youtube", "com.google.android.youtube"),
            "com.google.android.youtube.tv", "com.amazon.firetv.youtube",
            "https://www.youtube.com/results?search_query={q}", false, listOf("youtube"), onShield = listOf("com.google.android.youtube.tv")),
        StreamingApp("crunchyroll", "Crunchyroll", listOf("com.crunchyroll.crunchyroid"), "com.crunchyroll.crunchyroid", "com.crunchyroll.crunchyroid",
            "https://www.crunchyroll.com/search?q={q}", false, listOf("crunchyroll")),
        StreamingApp("tubi", "Tubi", listOf("com.tubitv"), "com.tubitv", "com.tubitv",
            "https://tubitv.com/search/{q}", false, listOf("tubi")),
        StreamingApp("pluto", "Pluto TV", listOf("tv.pluto.android"), "tv.pluto.android", "tv.pluto.android",
            null, false, listOf("pluto tv")),
        StreamingApp("starz", "Starz", listOf("com.bydeluxe.d3.android.program.starz"), "com.bydeluxe.d3.android.program.starz", "com.bydeluxe.d3.android.program.starz",
            null, false, listOf("starz")),
        StreamingApp("plex", "Plex", listOf("com.plexapp.android"), "com.plexapp.android", "com.plexapp.android",
            null, false, listOf("plex")),
        StreamingApp("sling", "Sling TV", listOf("com.sling"), "com.sling", "com.sling",
            null, false, listOf("sling tv")),
    )

    /** The two app stores "Get the app" opens, pinned by package: Google Play, and the Amazon Appstore on Fire TV. */
    const val PLAY_STORE = "com.android.vending"
    const val AMAZON_APPSTORE = "com.amazon.venezia"
    val STORES = listOf(PLAY_STORE, AMAZON_APPSTORE)

    private val byId = ALL.associateBy { it.id }
    fun byId(id: String) = byId[id]

    /** Every package Cats Eye asks Android 11+ to let it see: the apps and the stores (a test checks the manifest). */
    val allPackages: List<String> get() = (ALL.flatMap { it.packages } + STORES).distinct()

    /** Lowercase, "+" said as "plus", anything else not a letter or digit becomes one space. */
    fun norm(s: String): String = s.lowercase(Locale.ROOT).replace("+", " plus ").replace(Regex("[^a-z0-9]+"), " ").trim()

    /**
     * The app that plays a TMDB provider, by name. "X Amazon Channel" plays in Prime Video, "X Apple TV Channel" in
     * Apple TV, Roku Premium Channels in no app we know (null). Longest match wins, so "YouTube TV" isn't "YouTube".
     */
    fun forProvider(name: String): StreamingApp? {
        val n = norm(name)
        if (n.isEmpty()) return null
        if (n.endsWith(" amazon channel") || n.endsWith(" amazon channels")) return byId("prime")
        if (n.endsWith(" apple tv channel") || n.endsWith(" apple tv channels")) return byId("appletv")
        if (n.contains("roku premium channel")) return null
        var best: StreamingApp? = null; var bestLen = 0
        for (a in ALL) for (t in a.tmdbNames) {
            if ((n == t || n.startsWith("$t ")) && t.length > bestLen) { best = a; bestLen = t.length }
        }
        return best
    }
}

/** The links each app gets: its search with the title, then its home. Built only from the table. */
object AppLinks {
    sealed class Step {
        data class Url(val url: String) : Step()
        object Home : Step()
    }

    /** Titles go into a URL encoded, short, and on one line; nothing else of ours goes into it. */
    fun cleanTitle(title: String): String =
        title.replace(Regex("[\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().take(100)

    fun plan(app: StreamingApp, title: String): List<Step> {
        val out = ArrayList<Step>()
        val q = cleanTitle(title)
        if (app.searchLink != null && q.isNotEmpty()) out += Step.Url(app.searchLink.replace("{q}", URLEncoder.encode(q, "UTF-8").replace("+", "%20")))
        out += Step.Home
        return out
    }

    /** "Get the app": the store app's link and the store package it is pinned to; none when there's nothing to get. */
    fun store(app: StreamingApp, fireTv: Boolean): Pair<String, String>? {
        val pkg = (if (fireTv) app.firePackage else app.tvPackage) ?: return null
        return if (fireTv) "amzn://apps/android?p=$pkg" to StreamingApps.AMAZON_APPSTORE
        else "market://details?id=$pkg" to StreamingApps.PLAY_STORE
    }
}

/** What launching needs from Android, so the rules below run (and are tested) without a device. */
interface LaunchEnv {
    /** The package of the activity a VIEW of [url], pinned to [pkg], resolves to; null if nothing does. */
    fun resolveView(url: String, pkg: String): String?
    /** The package of [pkg]'s launch activity (Leanback first); null if it has none. */
    fun resolveHome(pkg: String): String?
    /** Starts them (explicit package, NEW_TASK only). May throw ActivityNotFound or Security exceptions. */
    fun startView(url: String, pkg: String)
    fun startHome(pkg: String)
}

/**
 * The only way Where to watch opens another app. Callers are OK-press handlers (a test checks the callers).
 * [allowed] is the profile's "Open other apps" setting: off, nothing opens.
 */
object WatchLaunch {
    /** Show a launch action only when this checks out: the package is the table's and its home resolves to it. */
    fun canOpen(env: LaunchEnv, app: StreamingApp, pkg: String): Boolean =
        pkg in app.packages && runCatching { env.resolveHome(pkg) == pkg }.getOrDefault(false)

    fun open(env: LaunchEnv, allowed: Boolean, app: StreamingApp, pkg: String, title: String): Boolean {
        if (!allowed || pkg !in app.packages) return false
        for (step in AppLinks.plan(app, title)) {
            try {
                when (step) {
                    is AppLinks.Step.Url -> if (env.resolveView(step.url, pkg) == pkg) { env.startView(step.url, pkg); return true }
                    AppLinks.Step.Home -> if (env.resolveHome(pkg) == pkg) { env.startHome(pkg); return true }
                }
            } catch (e: Exception) { /* ActivityNotFound, Security: try the next step */ }
        }
        return false
    }

    fun canGet(env: LaunchEnv, app: StreamingApp, fireTv: Boolean): Boolean =
        AppLinks.store(app, fireTv)?.let { (url, store) -> runCatching { env.resolveView(url, store) == store }.getOrDefault(false) } ?: false

    fun getApp(env: LaunchEnv, allowed: Boolean, app: StreamingApp, fireTv: Boolean): Boolean {
        if (!allowed) return false
        val (url, store) = AppLinks.store(app, fireTv) ?: return false
        return try { if (env.resolveView(url, store) == store) { env.startView(url, store); true } else false } catch (e: Exception) { false }
    }
}

/** The per-profile "Open other apps" setting. Default: on, except off for a profile with a PIN (kids lock). */
object WatchPolicy {
    fun allowed(stored: Boolean?, profileHasPin: Boolean) = stored ?: !profileHasPin

    private fun sp(ctx: Context) = ctx.getSharedPreferences("watch", Context.MODE_PRIVATE)
    private fun keyFor(profileId: String?) = "open_apps_" + (profileId?.filter { it.isLetterOrDigit() || it == '-' || it == '_' }?.take(64) ?: "default")
    fun stored(ctx: Context, profileId: String?): Boolean? = sp(ctx).let { p -> keyFor(profileId).let { k -> if (p.contains(k)) p.getBoolean(k, false) else null } }
    fun set(ctx: Context, profileId: String?, on: Boolean) = sp(ctx).edit().putBoolean(keyFor(profileId), on).apply()
}

// ---------------------------------------------------------------- TMDB data (pure parsing, unit tested)

object WatchData {
    /** Only ways to watch with the app you already pay for or for free; rent and buy aren't "on your apps". */
    val KINDS = listOf("flatrate", "free", "ads")
    const val MAX_PER_KIND = 50
    const val MAX_OFFERS = 60
    const val MAX_NAME = 60

    data class Offer(val providerId: Int, val name: String, val kind: String, val priority: Int)
    data class Availability(val offers: List<Offer>)
    data class Hit(val tmdbId: String, val tv: Boolean, val title: String, val year: Int?, val poster: String?)

    val REGIONS = listOf("US", "CA", "GB", "IE", "AU", "NZ", "DE", "AT", "CH", "FR", "BE", "NL", "ES", "IT", "PT", "SE", "NO", "DK", "FI",
        "PL", "MX", "BR", "AR", "IN", "JP", "KR", "ZA", "SG", "PH")
    fun validRegion(r: String?) = r != null && r in REGIONS

    /** A TMDB id goes into a URL, a cache file name or a log line only when it is a plain positive number. */
    fun validId(id: String?) = id != null && Regex("[1-9][0-9]{0,9}").matches(id)

    /** One region's streaming offers from `/movie|tv/{id}/watch/providers`. Anything odd is skipped, never thrown. */
    fun parseProviders(body: String, region: String): Availability? {
        val m = Json.parseObj(body) ?: return null
        val results = m["results"] as? Map<*, *> ?: return Availability(emptyList())
        val r = results[region] as? Map<*, *> ?: return Availability(emptyList())
        val out = ArrayList<Offer>()
        val seen = HashSet<Int>()
        for (kind in KINDS) {
            val list = (r[kind] as? List<*>).orEmpty()
            for (p in list.take(MAX_PER_KIND)) {
                val o = p as? Map<*, *> ?: continue
                val id = (o["provider_id"] as? Number)?.toLong()?.takeIf { it in 1..1_000_000 }?.toInt() ?: continue
                val name = Json.s(o, "provider_name")?.let { clean(it) }?.takeIf { it.isNotEmpty() } ?: continue
                if (!seen.add(id)) continue
                out += Offer(id, name, kind, (o["display_priority"] as? Number)?.toInt()?.coerceIn(0, 10_000) ?: 9_999)
            }
        }
        return Availability(out.sortedBy { it.priority }.take(MAX_OFFERS))
    }

    /** `/search/multi` hits: movies and shows only, no adult titles, at most [cap]. Null: the answer wasn't JSON. */
    fun parseSearch(body: String, cap: Int = 8): List<Hit>? {
        val m = Json.parseObj(body) ?: return null
        return (m["results"] as? List<*>).orEmpty().asSequence().mapNotNull { it as? Map<*, *> }.mapNotNull { o ->
            val type = Json.s(o, "media_type")
            if (type != "movie" && type != "tv") return@mapNotNull null
            if (o["adult"] == true) return@mapNotNull null
            val id = (o["id"] as? Number)?.toLong()?.toString()?.takeIf { validId(it) } ?: return@mapNotNull null
            val tv = type == "tv"
            val title = Json.s(o, if (tv) "name" else "title")?.let { cleanTitle(it) }?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val year = Json.s(o, if (tv) "first_air_date" else "release_date")?.take(4)?.toIntOrNull()?.takeIf { it in 1870..2200 }
            val poster = Json.s(o, "poster_path")?.takeIf { imagePath(it) }
            Hit(id, tv, title, year, poster)
        }.take(cap).toList()
    }

    /** A TMDB image path is "/" then a plain file name; anything else (a host, "..", a query) is dropped. */
    fun imagePath(p: String) = Regex("/[A-Za-z0-9_-]{1,64}\\.(jpg|png)").matches(p)
    /** Posters only ever come from image.tmdb.org over https. */
    fun posterUrl(p: String?): String? = p?.takeIf { imagePath(it) }?.let { "https://image.tmdb.org/t/p/w342$it" }

    private fun clean(s: String) = s.take(4096).replace(Regex("[\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().take(MAX_NAME)
    private fun cleanTitle(s: String) = s.take(4096).replace(Regex("[\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().take(120)

    /** Compact one-region form for the disk cache: one offer per line. */
    fun encode(a: Availability): String = a.offers.joinToString("\n") { "${it.providerId}\t${it.kind}\t${it.priority}\t${it.name.replace('\t', ' ')}" }
    fun decode(s: String): Availability = Availability(s.lineSequence().take(MAX_OFFERS).mapNotNull { line ->
        val p = line.split('\t', limit = 4)
        if (p.size != 4) return@mapNotNull null
        val kind = p[1].takeIf { it in KINDS } ?: return@mapNotNull null
        Offer(p[0].toIntOrNull() ?: return@mapNotNull null, p[3].take(MAX_NAME), kind, p[2].toIntOrNull() ?: 9_999)
    }.toList())

    // ---- request URLs (pure). They carry the query or the id, the region-free path and the key; nothing else.

    fun searchUrl(api: String, query: String): String? {
        val q = AppLinks.cleanTitle(query)
        if (q.length < 2) return null
        return "$api/search/multi?query=" + URLEncoder.encode(q, "UTF-8") + "&include_adult=false&language=en-US&page=1"
    }

    fun providersUrl(api: String, tmdbId: String, tv: Boolean): String? =
        if (!validId(tmdbId)) null else "$api/${if (tv) "tv" else "movie"}/$tmdbId/watch/providers"
}

// ---------------------------------------------------------------- what search shows (pure)

/** One title with the services that stream it; [installed] are the ones this TV can open. */
data class WatchTitle(val hit: WatchData.Hit, val services: List<WatchService>) {
    val installed get() = services.filter { it.pkg != null }
}

/** An offer resolved against this device: the app, and its package if it can be opened here (null: not installed). */
data class WatchService(val app: StreamingApp?, val name: String, val pkg: String?)

/** Search's outside sections. [failed]: TMDB couldn't be checked (network, a bad answer); [noKey]: no key yet. */
data class WatchResults(val query: String, val onApps: List<WatchTitle>, val elsewhere: List<WatchTitle>, val failed: Boolean = false, val noKey: Boolean = false) {
    val empty get() = onApps.isEmpty() && elsewhere.isEmpty() && !failed && !noKey
}

object WatchSections {
    /** One entry per app (several TMDB offers can be one app), openable ones first, unknown providers last. */
    fun resolve(a: WatchData.Availability, openable: (StreamingApp) -> String?): List<WatchService> {
        val out = LinkedHashMap<String, WatchService>()
        for (o in a.offers) {
            val app = StreamingApps.forProvider(o.name)
            val k = app?.id ?: ("?" + StreamingApps.norm(o.name))
            if (k in out) continue
            out[k] = WatchService(app, app?.name ?: o.name, app?.let(openable))
        }
        return out.values.sortedBy { if (it.pkg != null) 0 else if (it.app != null) 1 else 2 }
    }

    /**
     * [hits] null: the search call failed. A null availability: that title's call failed. If every call failed, say
     * "Couldn't check". With "Open other apps" off ([allowed] false) there are no sections at all.
     */
    fun build(query: String, allowed: Boolean, hits: List<WatchData.Hit>?, avail: List<WatchData.Availability?>, openable: (StreamingApp) -> String?): WatchResults? {
        if (!allowed) return null
        if (hits == null) return WatchResults(query, emptyList(), emptyList(), failed = true)
        val titles = hits.zip(avail).mapNotNull { (h, a) -> a?.let { WatchTitle(h, resolve(it, openable)) } }.filter { it.services.isNotEmpty() }
        val failed = hits.isNotEmpty() && avail.take(hits.size).all { it == null }
        return WatchResults(query, titles.filter { it.installed.isNotEmpty() },
            titles.filter { it.installed.isEmpty() && it.services.any { s -> s.app != null } }, failed = failed)
    }
}

// ---------------------------------------------------------------- bounds (pure, unit tested)

/** A small in-memory LRU with a count bound, a byte bound and an age limit. Thread-safe. */
class BoundedLru<K, V>(private val maxCount: Int, private val maxBytes: Long, private val ttlMs: Long, private val sizeOf: (V) -> Int) {
    private class E<V>(val v: V, val bytes: Int, val at: Long)
    private val map = LinkedHashMap<K, E<V>>(16, 0.75f, true)
    private var bytes = 0L

    @Synchronized fun get(k: K, now: Long = System.currentTimeMillis()): V? {
        val e = map[k] ?: return null
        if (now - e.at > ttlMs) { map.remove(k); bytes -= e.bytes; return null }
        return e.v
    }

    @Synchronized fun put(k: K, v: V, now: Long = System.currentTimeMillis()) {
        val b = sizeOf(v).coerceAtLeast(1)
        if (b > maxBytes) return
        map.remove(k)?.let { bytes -= it.bytes }
        map[k] = E(v, b, now); bytes += b
        val it = map.entries.iterator()
        while ((map.size > maxCount || bytes > maxBytes) && it.hasNext()) { val e = it.next(); bytes -= e.value.bytes; it.remove() }
    }

    @get:Synchronized val size get() = map.size
    @get:Synchronized val totalBytes get() = bytes
}

/** Which watch-cache files to delete: expired ones, then the least recently used until under both bounds. Pure. */
object WatchDiskTrim {
    data class Entry(val name: String, val bytes: Long, val usedAt: Long)
    fun plan(files: List<Entry>, maxCount: Int, maxBytes: Long, ttl: Long, now: Long): List<String> {
        val out = ArrayList<String>()
        val keep = ArrayList<Entry>()
        for (f in files) if (now - f.usedAt > ttl) out += f.name else keep += f
        var total = keep.sumOf { it.bytes }; var count = keep.size
        for (f in keep.sortedBy { it.usedAt }) {
            if (count <= maxCount && total <= maxBytes) break
            out += f.name; total -= f.bytes; count--
        }
        return out
    }
    /** A cached answer is used only while it's younger than [ttl]; older ones are fetched again. */
    fun fresh(writtenAt: Long, ttl: Long, now: Long) = now - writtenAt in 0 until ttl
}

/** At most [perMinute] TMDB calls a minute from this feature, so fast typing can't flood the API. */
class CallBudget(private val perMinute: Int) {
    private val times = ArrayDeque<Long>()
    @Synchronized fun take(now: Long = System.currentTimeMillis()): Boolean {
        while (times.isNotEmpty() && now - times.first() >= 60_000) times.removeFirst()
        if (times.size >= perMinute) return false
        times.addLast(now); return true
    }
}

/** Search runs [quietMs] after the last key; a new key cancels the wait (and the lookup) in progress. */
class WatchSearchRunner(private val scope: CoroutineScope, private val quietMs: Long = 700, private val lookup: suspend (String) -> Unit) {
    private var job: Job? = null
    @Synchronized fun submit(query: String) {
        job?.cancel()
        job = scope.launch { delay(quietMs); lookup(query) }
    }
}

// ---------------------------------------------------------------- HTTP with a deadline and a body cap

/**
 * The one User-Agent the app sends to public hosts (1.16.2, final-1.16.1 M2): the app's name and version only.
 * Without it Android sends "Dalvik/2.1.0 (Linux; U; Android <ver>; <model> Build/<id>)", the TV's model.
 */
object AppAgent {
    val UA = "CatsEye/" + BuildConfig.VERSION_NAME
    /** Sets [UA] on a connection (call before connecting). */
    fun on(c: java.net.URLConnection) = c.setRequestProperty("User-Agent", UA)
}

object BoundedHttp {
    class Result(val code: Int, val body: String?)

    /** GET with connect and read timeouts and a hard byte cap (over the cap: no body). Never logs the URL. */
    fun get(url: String, headers: Map<String, String> = emptyMap(), connectMs: Int = 5_000, readMs: Int = 6_000, maxBytes: Int = 512 * 1024): Result {
        val c = URL(url).openConnection() as HttpURLConnection
        return try {
            c.connectTimeout = connectMs; c.readTimeout = readMs
            c.instanceFollowRedirects = false
            AppAgent.on(c) // a caller's own User-Agent (Wikipedia's) replaces it below
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            val code = c.responseCode
            if (code != 200) return Result(code, null)
            if (c.contentLengthLong > maxBytes) return Result(code, null)
            val buf = ByteArrayOutputStream()
            c.inputStream.use { ins ->
                val chunk = ByteArray(8192)
                while (true) {
                    val n = ins.read(chunk); if (n < 0) break
                    buf.write(chunk, 0, n)
                    if (buf.size() > maxBytes) return Result(code, null)
                }
            }
            Result(code, buf.toString("UTF-8"))
        } catch (e: Exception) { Result(-1, null) } finally { c.disconnect() }
    }
}

// ---------------------------------------------------------------- lookups (device side)

object WhereToWatch {
    private const val API = "https://api.themoviedb.org/3"
    private const val PROVIDERS_TTL = 24L * 3_600_000
    const val DISK_COUNT = 500
    const val DISK_BYTES = 1024L * 1024
    /** Search hits are kept in memory only: what someone typed is never written to disk. */
    private val searchMemo = BoundedLru<String, List<WatchData.Hit>>(30, 128 * 1024, 30 * 60_000L) { h -> h.sumOf { 64 + it.title.length * 2 } }
    private val providerMemo = BoundedLru<String, WatchData.Availability>(200, 256 * 1024, PROVIDERS_TTL) { a -> 32 + a.offers.sumOf { 48 + it.name.length * 2 } }
    private val budget = CallBudget(60)
    /** One TMDB call in flight at a time from this feature. */
    private val oneCall = Any()
    @Volatile private var trimmedAt = 0L

    fun region(ctx: Context): String {
        val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("watch_region", null)
        if (WatchData.validRegion(p)) return p!!
        val c = Locale.getDefault().country.uppercase(Locale.ROOT)
        return if (WatchData.validRegion(c)) c else "US"
    }
    fun setRegion(ctx: Context, r: String) {
        if (WatchData.validRegion(r)) ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("watch_region", r).apply()
    }

    private fun key(ctx: Context): String? = Tmdb.key(ctx)?.takeIf { Tmdb.validKeyShape(it) }
    fun hasKey(ctx: Context) = key(ctx) != null

    /** [url] is one of [WatchData]'s builders' output; the key is added here and never logged. */
    private fun call(ctx: Context, url: String, maxBytes: Int): String? {
        val k = key(ctx) ?: return null
        if (!budget.take()) { ErrorLog.add("watch", "call budget"); return null }
        val bearer = k.startsWith("eyJ")
        val full = if (bearer) url else url + (if ('?' in url) "&" else "?") + "api_key=" + URLEncoder.encode(k, "UTF-8")
        val r = synchronized(oneCall) {
            BoundedHttp.get(full, buildMap { put("Accept", "application/json"); if (bearer) put("Authorization", "Bearer $k") }, maxBytes = maxBytes)
        }
        // The path only (an endpoint and a checked numeric id): never the key, the query or anything about this TV.
        Log.i("CatsEyeWatch", "call ${url.removePrefix(API).substringBefore('?')} -> ${r.code}")
        if (r.body == null) ErrorLog.add("watch", if (r.code == -1) "network" else "HTTP ${r.code}")
        return r.body
    }

    /** Movies and shows on TMDB matching what was typed (2 to 100 characters), at most 8. Null: couldn't check. */
    fun search(ctx: Context, query: String): List<WatchData.Hit>? {
        val url = WatchData.searchUrl(API, query) ?: return emptyList()
        if (key(ctx) == null) return emptyList()
        val memo = AppLinks.cleanTitle(query).lowercase(Locale.ROOT)
        searchMemo.get(memo)?.let { return it }
        val body = call(ctx, url, 256 * 1024) ?: return null
        return WatchData.parseSearch(body)?.also { searchMemo.put(memo, it) }
    }

    /** Streaming offers for one title in the chosen region: memory, then disk (a day), then one request. Null: failed. */
    fun providers(ctx: Context, tmdbId: String, tv: Boolean): WatchData.Availability? {
        val url = WatchData.providersUrl(API, tmdbId, tv) ?: return null // not a plain number: no request, no file, no log
        if (key(ctx) == null) return null
        val region = region(ctx)
        val name = "${if (tv) "t" else "m"}$tmdbId-$region"
        providerMemo.get(name)?.let { return it }
        val dir = File(ctx.cacheDir, "watch").apply { mkdirs() }
        val f = File(dir, "$name.txt")
        val now = System.currentTimeMillis()
        if (f.isFile && WatchDiskTrim.fresh(f.lastModified(), PROVIDERS_TTL, now)) {
            runCatching { WatchData.decode(f.readText().take(16 * 1024)) }.getOrNull()?.let { providerMemo.put(name, it); return it }
        }
        val body = call(ctx, url, 512 * 1024) ?: return null
        val a = WatchData.parseProviders(body, region) ?: return null
        providerMemo.put(name, a)
        runCatching { f.writeText(WatchData.encode(a)) }
        trim(dir, now)
        return a
    }

    private fun trim(dir: File, now: Long) {
        if (now - trimmedAt < 60_000) return
        trimmedAt = now
        val files = dir.listFiles().orEmpty().map { WatchDiskTrim.Entry(it.name, it.length(), it.lastModified()) }
        WatchDiskTrim.plan(files, DISK_COUNT, DISK_BYTES, PROVIDERS_TTL, now).forEach { File(dir, it).delete() }
    }
}
