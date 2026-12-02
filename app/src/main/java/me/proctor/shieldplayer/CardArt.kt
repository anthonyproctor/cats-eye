package me.proctor.shieldplayer

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 1.22.2 (reviews B-S5, A-S3, B-S11): which titles have landscape art, so a browse row can pick ONE card design.
 *
 * - The index maps a title ([Tmdb.peekKey]) to its TMDB backdrop path. It learns from every TMDB lookup the app already
 *   makes ([Tmdb.remember]: the hero after the remote rests, title pages) and from [prefetch], which runs only while the
 *   remote is idle, never in Light mode, at most one request every [GAP_MS], for the first [PER_ROW] titles of each row.
 * - A row is landscape when every one of its first [PER_ROW] movies and shows has art (a show's own backdrop counts);
 *   otherwise the whole row stays posters. The decision is taken when a screen opens and kept while it's up, so a card
 *   never changes design under the viewer: a row upgrades between visits.
 * - Lookups are in memory. The index is kept in one small file (at most [MAX] titles), read once off the main thread at
 *   start and written off the main thread only after it changed (periodic rule 6).
 */
object CardArt {
    const val PER_ROW = 10
    const val MAX = 3000
    const val GAP_MS = 500L
    const val IDLE_MS = 4_000L
    private const val FILE = "cardart.tsv"

    private val art = ConcurrentHashMap<String, String>()
    /** Titles TMDB was asked about this run and had no backdrop for (not asked again). */
    private val none = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var dir: File? = null
    @Volatile private var dirty = false
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "cardart").apply { isDaemon = true } }

    fun init(ctx: Context) {
        dir = ctx.filesDir
        io.execute { runCatching { load() } }
    }

    fun key(t: Tile): String? = when (t) {
        is Tile.Film -> Tmdb.peekKey(false, t.movie.tmdb, t.movie.title, t.movie.year)
        is Tile.Series -> Tmdb.peekKey(true, t.show.tmdb, t.show.title, t.show.year)
        is Tile.Live -> null
    }

    /** A show's own backdrop from the provider (movies have none in the list). */
    private fun own(t: Tile): String? = (t as? Tile.Series)?.show?.backdrop?.takeIf { it.isNotBlank() }

    /** The landscape art for a card (a URL), or null: the provider's, else a known TMDB backdrop. */
    fun backdrop(t: Tile, light: Boolean): String? = own(t) ?: key(t)?.let { art[it] }?.let { Tmdb.cardBackdrop(it, light) }

    fun hasArt(t: Tile): Boolean = own(t) != null || key(t)?.let { art.containsKey(it) } == true

    /** Pure decision for one row: landscape when every one of its first [PER_ROW] movies and shows has art. */
    fun rowLandscape(tiles: List<Tile>, has: (Tile) -> Boolean = ::hasArt): Boolean {
        val vod = tiles.asSequence().filter { it !is Tile.Live }.take(PER_ROW).toList()
        return vod.isNotEmpty() && vod.all(has)
    }

    /** Learns [path] (a TMDB backdrop path) for [key]; null means TMDB has none. */
    fun learn(key: String, path: String?) {
        if (path.isNullOrBlank()) { none += key; return }
        if (art.put(key, path) != path) { trim(); dirty = true; scheduleSave() }
    }

    fun size() = art.size

    /**
     * Looks up backdrops for the first [PER_ROW] titles of [rows] that have none known, only while the remote is idle
     * ([idle]: no key for [IDLE_MS] and none held, checked again right before each request), one request every [GAP_MS].
     * Runs until done or cancelled (the screen changed). The caller skips it in Light mode and without a TMDB key.
     */
    suspend fun prefetch(ctx: Context, rows: List<BrowseRow>, idle: () -> Boolean) {
        val todo = rows.flatMap { r -> r.tiles.asSequence().filter { it !is Tile.Live }.take(PER_ROW).toList() }
            .filter { !hasArt(it) && key(it)?.let { k -> k !in none } == true }.distinctBy { it.key }
        for (t in todo) {
            while (!idle()) kotlinx.coroutines.delay(1_000)
            val k = key(t) ?: continue
            if (!idle()) continue
            if (hasArt(t) || k in none) continue
            val d = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { when (t) { is Tile.Film -> Tmdb.movie(ctx, t.movie.tmdb, t.movie.title, t.movie.year); is Tile.Series -> Tmdb.show(ctx, t.show.tmdb, t.show.title, t.show.year); else -> null } }.getOrNull()
            }
            if (d != null) Tmdb.remember(k, d) else none += k
            kotlinx.coroutines.delay(GAP_MS)
        }
    }

    private fun trim() {
        if (art.size <= MAX) return
        art.keys.take(art.size - MAX).forEach { art.remove(it) }
    }

    @Volatile private var saveQueued = false
    private fun scheduleSave() {
        if (saveQueued || dir == null) return
        saveQueued = true
        io.execute { runCatching { Thread.sleep(5_000); saveQueued = false; if (dirty) { dirty = false; save() } } }
    }

    private fun file() = dir?.let { File(it, FILE) }

    private fun load() {
        val f = file()?.takeIf { it.isFile } ?: return
        f.forEachLine { l -> val i = l.indexOf('\t'); if (i > 0 && art.size < MAX) art.putIfAbsent(l.substring(0, i), l.substring(i + 1)) }
    }

    private fun save() {
        val f = file() ?: return
        val tmp = File(f.parentFile, "$FILE.tmp")
        tmp.writeText(art.entries.joinToString("") { (k, v) -> k.replace('\t', ' ').replace('\n', ' ') + "\t" + v.replace('\n', ' ') + "\n" })
        if (!tmp.renameTo(f)) { f.writeText(tmp.readText()); tmp.delete() }
    }
}
