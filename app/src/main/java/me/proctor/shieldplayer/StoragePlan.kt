package me.proctor.shieldplayer

import android.content.Context
import java.io.File

/**
 * 1.19 (spec "storage on small devices"): every file Cats Eye keeps has a hard cap, the caps shrink on a small or
 * nearly full device (a Fire TV Stick has about 5 GB usable), and under the free-space floor every cache is trimmed
 * to the Low caps, oldest first. Pure parts here are unit tested (StoragePlanTest); [StorageGuard] applies them.
 */
object StoragePlan {
    const val MB = 1024L * 1024
    const val GB = 1024L * MB
    /** Total storage under this is a small device. */
    const val SMALL_TOTAL = 16 * GB
    /** Free space under this is a small device too. */
    const val SMALL_FREE = 1 * GB
    /** The floor: under this the class is Low and every cache is trimmed at once. */
    const val FLOOR_FREE = 300 * MB
    const val SUB_MAX_AGE_MS = 90L * 24 * 3_600_000

    enum class Tier { NORMAL, SMALL, LOW }

    fun tier(totalBytes: Long, freeBytes: Long): Tier = when {
        freeBytes < FLOOR_FREE -> Tier.LOW
        totalBytes < SMALL_TOTAL || freeBytes < SMALL_FREE -> Tier.SMALL
        else -> Tier.NORMAL
    }

    data class Caps(
        val imageBytes: Long, val imageBytesLight: Long,
        val tmdbBytes: Long, val tmdbFiles: Int,
        val watchBytes: Long, val watchFiles: Int,
        val servicesBytes: Long, val servicesFiles: Int,
        val guideDescBytes: Long, val guideProgrammes: Int,
        /** Catalog copies kept: this account, plus this many others (most recently used). */
        val otherCatalogs: Int,
        val subtitleFiles: Int, val subtitleBytes: Long,
        val subtitleSyncFiles: Int,
    )

    fun caps(t: Tier): Caps = when (t) {
        Tier.NORMAL -> Caps(160 * MB, 60 * MB, 8 * MB, 600, 1 * MB, 500, 4 * MB, 120, 64 * MB, 400_000, 1, 200, 40 * MB, 20)
        Tier.SMALL -> Caps(40 * MB, 40 * MB, 4 * MB, 300, 1 * MB, 250, 4 * MB, 120, 16 * MB, 150_000, 0, 200, 20 * MB, 20)
        Tier.LOW -> Caps(10 * MB, 10 * MB, 2 * MB, 150, MB / 2, 120, 2 * MB, 60, 8 * MB, 100_000, 0, 100, 10 * MB, 5)
    }

    /**
     * Downloaded subtitles to delete: stray temp files, anything unused for [SUB_MAX_AGE_MS] (the file's modified time
     * is its last use: saving sets it and reuse touches it), then the least recently used past the count or bytes.
     */
    fun subtitlePrune(files: List<DiskTrim.Entry>, now: Long, caps: Caps): List<String> {
        val out = LinkedHashSet<String>()
        files.filter { it.name.endsWith(".tmp") || now - it.usedAt > SUB_MAX_AGE_MS }.forEach { out += it.name }
        var bytes = 0L
        files.filter { it.name !in out }.sortedByDescending { it.usedAt }.forEachIndexed { i, f ->
            bytes += f.bytes
            if (i >= caps.subtitleFiles || bytes > caps.subtitleBytes) out += f.name
        }
        return out.toList()
    }

    /** Oldest first past [maxFiles]: for folders with a plain count cap (sync-nudged copies). */
    fun keepNewest(files: List<DiskTrim.Entry>, maxFiles: Int): List<String> =
        files.sortedByDescending { it.usedAt }.drop(maxFiles).map { it.name }

    /** Catalog copies to delete: every account's but [current], except the [keepOthers] most recently used. */
    fun catalogPrune(files: List<DiskTrim.Entry>, current: String, keepOthers: Int): List<String> =
        files.filter { it.name != "$current.bin" }.sortedByDescending { it.usedAt }.drop(keepOthers).map { it.name }

    /** Index bytes per guide programme (start, stop, title and description offsets, category). */
    const val GUIDE_INDEX_BYTES_PER_PROG = 40L
    /** One ESPN team card (about 4 KB) times the known teams. */
    const val ESPN_BYTES = 150L * 8 * 1024
    const val IMDB_BYTES = 2 * 512L * 1024

    /**
     * The most Cats Eye's caches can hold in class [t], with [catalogBytes] for one catalog copy: every cache at its
     * cap, the main guide and an extra guide, the subtitle folders, and no update APK (deleted at start).
     */
    fun worstCase(t: Tier, catalogBytes: Long, light: Boolean = false): Long {
        val c = caps(t)
        val guide = 2 * (c.guideDescBytes + c.guideProgrammes * GUIDE_INDEX_BYTES_PER_PROG)
        val subtitleSync = c.subtitleSyncFiles * 200L * 1024
        return (if (light) c.imageBytesLight else c.imageBytes) + c.tmdbBytes + c.watchBytes + c.servicesBytes + guide +
            (1 + c.otherCatalogs) * catalogBytes + c.subtitleBytes + subtitleSync + ESPN_BYTES + IMDB_BYTES
    }
}

/**
 * Applies [StoragePlan] on the device: reads the size class (StatFs on the app's data partition) at start and at most
 * every 5 minutes after, and trims every cache to its caps; dropping to Low trims everything at once.
 */
object StorageGuard {
    @Volatile var tier = StoragePlan.Tier.NORMAL
        private set
    @Volatile private var readAt = 0L
    @Volatile var totalBytes = 0L
        private set
    @Volatile var freeBytes = 0L
        private set
    private const val EVERY_MS = 5L * 60_000

    val caps: StoragePlan.Caps get() = StoragePlan.caps(tier)

    /** For tests and the emulator check: pretend the device is this big. */
    @Volatile var override: Pair<Long, Long>? = null

    /** Reads the class again (at most every 5 minutes unless [force]); trims everything when it drops to Low. */
    fun refresh(ctx: Context, force: Boolean = false): StoragePlan.Tier {
        val now = System.currentTimeMillis()
        if (!force && now - readAt < EVERY_MS) return tier
        readAt = now
        val (total, free) = override ?: runCatching {
            val s = android.os.StatFs(ctx.filesDir.path); s.totalBytes to s.availableBytes
        }.getOrDefault(0L to 0L)
        if (total <= 0L) return tier
        totalBytes = total; freeBytes = free
        val was = tier
        tier = StoragePlan.tier(total, free)
        if (tier == StoragePlan.Tier.LOW && was != StoragePlan.Tier.LOW) trimAll(ctx)
        return tier
    }

    private fun entries(dir: File): List<DiskTrim.Entry> =
        dir.listFiles().orEmpty().filter { it.isFile }.map { DiskTrim.Entry(it.name, it.length(), it.lastModified()) }

    /** App start: the class, then stale update APKs and sync copies, then every cache to its caps. Off the main thread. */
    fun startup(ctx: Context) {
        refresh(ctx, force = true)
        // An update APK is handed to the installer and deleted; one left by a crash or power cut goes now.
        runCatching { File(ctx.cacheDir, "update").deleteRecursively() }
        // Sync-nudged subtitle copies are rebuilt from the original on demand (SubtitleFetcher.shifted): gone at start (spec).
        runCatching { File(ctx.cacheDir, "subtitle-sync").deleteRecursively() }
        trimAll(ctx)
    }

    /** Every cache to the current caps, oldest first. */
    fun trimAll(ctx: Context) {
        val now = System.currentTimeMillis()
        val c = caps
        runCatching { Images.trimNow(ctx) }
        runCatching { Tmdb.trimNow(ctx) }
        runCatching { WhereToWatch.trimNow(ctx) }
        runCatching { ServiceSync.trimNow(ctx) }
        runCatching { pruneSubtitles(ctx, now) }
        runCatching {
            val d = File(ctx.cacheDir, "subtitle-sync")
            StoragePlan.keepNewest(entries(d), c.subtitleSyncFiles).forEach { File(d, it).delete() }
        }
    }

    /** Downloaded subtitles: 200 files, 90 days from last use, and the class's bytes (spec 1.19). */
    fun pruneSubtitles(ctx: Context, now: Long = System.currentTimeMillis()) {
        val d = File(ctx.filesDir, "subtitles")
        StoragePlan.subtitlePrune(entries(d), now, caps).forEach { File(d, it).delete() }
    }

    /** Only this account's guide folder, and this account's catalog plus the class's other copies. */
    fun keepAccount(ctx: Context, account: String) {
        runCatching {
            File(ctx.cacheDir, "guide").listFiles().orEmpty().filter { it.isDirectory && it.name != account }.forEach { it.deleteRecursively() }
        }
        runCatching {
            val d = File(ctx.filesDir, "catalog")
            StoragePlan.catalogPrune(entries(d).filter { it.name.endsWith(".bin") }, account, caps.otherCatalogs).forEach { File(d, it).delete() }
        }
    }

    /** "Subtitles: N files, X MB" for Settings > Advanced > Storage. */
    fun subtitleUsage(ctx: Context): Pair<Int, Long> {
        val e = entries(File(ctx.filesDir, "subtitles"))
        return e.size to e.sumOf { it.bytes }
    }
}
