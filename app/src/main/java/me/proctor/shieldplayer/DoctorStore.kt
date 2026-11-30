package me.proctor.shieldplayer

import android.content.Context
import android.content.pm.PackageManager
import java.io.File
import java.net.NetworkInterface

/**
 * 1.18 Playback doctor, the Android side: reading the network link, and this TV's doctor memory (which channels get
 * the bigger buffer, and what the last stream showed). All on this TV only, in app-private storage.
 */
object NetLinkReader {
    /**
     * Wired first (Android routes over Ethernet when both are up), then Wi-Fi with its band, signal and link speed.
     * Wi-Fi details need ACCESS_WIFI_STATE (an install-time permission, no prompt); without it, or when Android
     * won't say, the link is still named when an interface shows it, just without details. Never throws.
     */
    fun read(ctx: Context): NetLink = runCatching {
        val ifaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }.getOrDefault(emptyList())
        fun up(prefixes: List<String>) = ifaces.any { i ->
            prefixes.any { i.name.startsWith(it) } && runCatching { i.isUp && !i.isLoopback }.getOrDefault(false) &&
                i.inetAddresses.toList().any { a -> !a.isLinkLocalAddress && !a.isLoopbackAddress }
        }
        if (up(listOf("eth", "en"))) return NetLink(NetLink.Kind.ETHERNET)
        val wifi = wifiDetails(ctx)
        when {
            wifi != null -> wifi
            up(listOf("wlan")) -> NetLink(NetLink.Kind.WIFI)
            ifaces.isEmpty() -> NetLink.UNKNOWN
            else -> NetLink(NetLink.Kind.NONE)
        }
    }.getOrDefault(NetLink.UNKNOWN)

    @Suppress("DEPRECATION") // connectionInfo still answers RSSI, frequency and link speed without location access
    private fun wifiDetails(ctx: Context): NetLink? {
        if (ctx.checkSelfPermission(android.Manifest.permission.ACCESS_WIFI_STATE) != PackageManager.PERMISSION_GRANTED) return null
        val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager ?: return null
        if (!runCatching { wm.isWifiEnabled }.getOrDefault(false)) return null
        val info = runCatching { wm.connectionInfo }.getOrNull() ?: return null
        val rssi = info.rssi.takeIf { it in -126..-1 }
        val band = NetLink.bandOf(info.frequency)
        if (info.networkId == -1 && rssi == null && band == null) return null // not associated
        return NetLink(NetLink.Kind.WIFI, band, rssi, info.linkSpeed.takeIf { it > 0 })
    }
}

/** The doctor's memory on this TV: per-channel buffers ([BufferMemory]) and the last stream's numbers. */
class DoctorStore private constructor(ctx: Context) {
    private val sp = ctx.getSharedPreferences("doctor", Context.MODE_PRIVATE)
    private val mem = BufferMemory()

    init {
        val entries = HashMap<String, BufferMemory.Entry>()
        sp.all.forEach { (k, v) -> if (k.startsWith("b/")) BufferMemory.Entry.decode(v as? String)?.let { entries[k.substring(2)] = it } }
        val gone = mem.load(entries, nowSec())
        val stray = sp.all.keys.filter { it.startsWith("b/") && it.substring(2) !in entries }
        if (gone.isNotEmpty() || stray.isNotEmpty()) sp.edit().apply { (gone.map { "b/$it" } + stray).forEach { remove(it) } }.apply()
    }

    private fun nowSec() = System.currentTimeMillis() / 1000

    @Synchronized fun raised(id: String) = mem.raised(id, nowSec())
    @Synchronized fun raisedCount() = mem.raisedCount(nowSec())

    /** The threshold was crossed on [id]. True when this raised its buffer just now. Writes only this key. */
    @Synchronized fun episode(id: String): Boolean {
        if (id.length > BufferMemory.MAX_KEY) return false
        val (raisedNow, gone) = mem.episode(id, nowSec())
        write(id, gone)
        return raisedNow
    }

    @Synchronized fun raise(id: String) {
        if (id.length > BufferMemory.MAX_KEY) return
        write(id, mem.raise(id, nowSec()))
    }

    /** A buffer picked by hand in Player tools: the doctor forgets this channel, so the viewer's choice is what plays. */
    @Synchronized fun forget(id: String) { if (mem.forget(id)) sp.edit().remove("b/$id").apply() }

    /** "Reset" on the doctor page: every channel back to the normal buffer. */
    @Synchronized fun reset() {
        val ids = mem.clear()
        if (ids.isNotEmpty()) sp.edit().apply { ids.forEach { remove("b/$it") } }.apply()
    }

    private fun write(id: String, gone: List<String>) {
        sp.edit().apply { mem.get(id)?.let { putString("b/$id", it.encode()) }; gone.forEach { remove("b/$it") } }.apply()
    }

    @Volatile var last: LastStream? = LastStream.decode(sp.getString("last", null)); private set

    /** Saved when a live stream ends (never on a timer), and only when it changed. */
    fun saveLast(l: LastStream) {
        if (l.arrivingBps <= 0 && l.neededBps <= 0) return
        last = l
        val s = l.encode()
        if (sp.getString("last", null) != s) sp.edit().putString("last", s).apply()
    }

    companion object {
        @Volatile private var one: DoctorStore? = null
        fun of(ctx: Context): DoctorStore = one ?: synchronized(this) { one ?: DoctorStore(ctx.applicationContext).also { one = it } }
    }
}

/**
 * Settings > Advanced > Clear cache (1.18). Deletes only caches: images, guide downloads, TMDB, ESPN and where-to-watch
 * details, update downloads (everything in the app's cache folder), plus the catalog copy, IMDb ratings and service
 * lists, which are fetched again. It never touches logins, profiles, watch history, settings or hub pairing: those
 * live in shared preferences, the sync records, the no-backup folder (keys) and the files listed in [keepNames],
 * and anything inside a kept place is skipped even if a target ever pointed there. CacheCleanerTest proves both.
 */
object CacheCleaner {
    /** Folders under the app's files folder that are caches (fetched again when needed). */
    val clearNames = listOf("catalog", "imdb", "services")
    /** Folders under the files folder that hold the viewer's own data. Never deleted. */
    val keepNames = listOf("sync", "hub", "subtitles", "whatsnew", "demo")

    data class Dirs(val cache: File, val files: File, val noBackup: File, val data: File)

    fun dirs(ctx: Context) = Dirs(ctx.cacheDir, ctx.filesDir, ctx.noBackupFilesDir, ctx.filesDir.parentFile ?: ctx.filesDir)

    fun targets(d: Dirs): List<File> = d.cache.listFiles().orEmpty().toList() + clearNames.map { File(d.files, it) }.filter { it.exists() }

    fun keepRoots(d: Dirs): List<File> = keepNames.map { File(d.files, it) } +
        listOf(d.noBackup, File(d.data, "shared_prefs"), File(d.data, "databases"))

    private fun inside(f: File, root: File): Boolean {
        val a = runCatching { f.canonicalPath }.getOrNull() ?: return true // can't tell: treat as kept
        val r = runCatching { root.canonicalPath }.getOrNull() ?: return true
        return a == r || a.startsWith(r + File.separator) || r.startsWith(a + File.separator) // a target holding a kept place is kept too
    }

    fun size(f: File): Long = if (f.isDirectory) f.listFiles().orEmpty().sumOf { size(it) } else f.length()

    /** Bytes the caches use now, and everything the app stores (for "N MB of M MB"). */
    fun usage(d: Dirs): Pair<Long, Long> = targets(d).sumOf { size(it) } to (size(d.data).takeIf { it > 0 } ?: size(d.files) + size(d.cache))

    /** Deletes the caches; returns the bytes freed. Off the main thread. */
    fun clear(d: Dirs): Long {
        val keep = keepRoots(d)
        var freed = 0L
        for (t in targets(d)) {
            if (keep.any { inside(t, it) }) continue
            val n = size(t)
            if (t.deleteRecursively()) freed += n
        }
        return freed
    }

    fun clear(ctx: Context): Long = clear(dirs(ctx))
}
