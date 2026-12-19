package me.proctor.shieldplayer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** How an image is decoded. Posters and backdrops are opaque (RGB_565, half the memory); logos keep alpha. */
enum class ImgSpec(val targetPx: Int, val opaque: Boolean, val blur: Boolean = false) {
    LOGO(320, false),
    POSTER(300, true),
    BACKDROP(960, true),
    CARD(440, true),         // 1.22.2: a backdrop on a landscape row card (about 200 to 230 dp wide)
    HERO(1920, true),        // TMDB w1280 backdrops on detail pages (Light mode asks for w780 and decodes smaller)
    CLEARLOGO(640, false),   // TMDB title logos, transparent
    WASH(40, true, blur = true), // tiny, box-blurred, drawn stretched: a cheap frosted backdrop on Android 11
}

/**
 * Image loader for channel logos, posters and backdrops: memory LRU (decoded), 7 day disk cache
 * (raw bytes, shared by all specs), up to 6 downloads at once, cancelled when the tile scrolls away.
 * No third-party library and no logging (image URLs never contain the login, but we log nothing anyway).
 */
object Images {
    private const val MAX_BYTES = 6 * 1024 * 1024
    private const val DISK_TTL_MS = 7L * 24 * 3600 * 1000

    /**
     * 1.21 (cheap boxes): in Light mode or on a low-RAM device the decoded-image cache is sized by the device (a 1 GB
     * Fire TV Stick's memory class is 128 MB or less, and 64 MB of decoded art was half of it); Full mode keeps 64 MB.
     * [MemoryPlan] picks the size.
     */
    private val memory = object : LruCache<String, ImageBitmap>(MemoryPlan.DEFAULT_CACHE_KB) { // KB
        // The real allocation: ARGB_8888 logos, title logos and washes are 4 bytes a pixel, RGB_565 is 2.
        override fun sizeOf(key: String, value: ImageBitmap) =
            (runCatching { value.asAndroidBitmap().allocationByteCount }.getOrDefault(value.width * value.height * 4) / 1024).coerceAtLeast(1)
    }
    /**
     * Review 1.22 B-S7: what failed recently and how ([FailPolicy]): network failures by URL (transient, retried with a
     * backoff), decode failures by spec and URL (permanent for 10 minutes). At most 500 entries.
     */
    private val failed = object : LinkedHashMap<String, FailPolicy.Fail>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, FailPolicy.Fail>?) = size > FailPolicy.MAX_ENTRIES
    }
    private fun failOf(k: String) = synchronized(failed) { failed[k] }
    private fun markFailed(k: String, transient: Boolean) = synchronized(failed) { failed[k] = FailPolicy.next(failed[k], System.currentTimeMillis(), transient) }

    /**
     * Bumped when the network is evidently back (a download worked after transient failures) and when the app comes
     * back to the screen: on-screen cards then ask again at once (rememberImage keys on it).
     */
    var epoch by androidx.compose.runtime.mutableIntStateOf(0)
        private set

    /** The network is back, or the app came back (MainActivity.onStart): transient failures are forgotten, cards retry. */
    fun networkBack() {
        val had = synchronized(failed) { val t = failed.filterValues { it.transient }.keys; t.forEach { failed.remove(it) }; t.isNotEmpty() }
        if (had) runCatching { epoch++ }
    }

    /** In-flight loads, shared: forty cards with one URL make one request. */
    private val inFlight = HashMap<String, kotlinx.coroutines.CompletableDeferred<Loaded>>()

    /** A load's outcome: the picture, or when (ms) a transient failure may be tried again (null: not before something changes). */
    data class Loaded(val image: ImageBitmap?, val retryInMs: Long?)
    /** Disk budget for downloaded artwork; Light mode keeps less. Oldest-used files go first; anything 7 days old goes. */
    // 1.19: the size class's cap (spec "storage on small devices"): 160 MB on the Shield, 40 MB on a small device.
    private fun diskBudget() = StorageGuard.caps.let { if (light) minOf(it.imageBytesLight, it.imageBytes) else it.imageBytes }
    @Volatile private var lastTrim = 0L
    @Suppress("OPT_IN_USAGE")
    private val io = Dispatchers.IO.limitedParallelism(6)

    private fun key(url: String, spec: ImgSpec) = "${spec.name}|$url"

    fun cached(url: String, spec: ImgSpec): ImageBitmap? = memory.get(key(url, spec))

    suspend fun load(ctx: Context, url: String, spec: ImgSpec): ImageBitmap? = loadResult(ctx, url, spec).image

    suspend fun loadResult(ctx: Context, url: String, spec: ImgSpec): Loaded {
        val k = key(url, spec)
        memory.get(k)?.let { return Loaded(it, null) }
        val now = System.currentTimeMillis()
        // A blocked URL (network) or picture (decode) says when it may be tried again.
        listOfNotNull(failOf(url), failOf(k)).firstOrNull { FailPolicy.blocked(it, now) }?.let { return Loaded(null, FailPolicy.retryIn(it, now)) }
        val (mine, d) = synchronized(inFlight) {
            inFlight[k]?.let { false to it } ?: (true to kotlinx.coroutines.CompletableDeferred<Loaded>().also { inFlight[k] = it })
        }
        if (!mine) return d.await()
        var out = Loaded(null, 1_000L) // cancelled: whoever shares this asks again shortly
        try {
            out = withContext(io) { loadNow(ctx, url, spec, k) }
            return out
        } finally {
            synchronized(inFlight) { inFlight.remove(k) }
            d.complete(out)
        }
    }

    private suspend fun loadNow(ctx: Context, url: String, spec: ImgSpec, k: String): Loaded {
        // One more try after a moment for a network failure (a stale pooled connection), before it counts.
        var got = fetchResult(ctx, url)
        if (got is Fetched.Transient) { kotlinx.coroutines.delay(500); got = fetchResult(ctx, url, fresh = true) }
        return when (got) {
            is Fetched.Bytes -> {
                if (synchronized(failed) { failed.values.any { it.transient } }) networkBack() // it worked: the network is back
                val bmp = try { decode(got.bytes, spec) } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    runCatching { decode(got.bytes, spec) }.getOrNull()
                }
                if (bmp == null) { note("not a picture (${got.bytes.size} bytes)"); markFailed(k, transient = false); Loaded(null, null) } else Loaded(bmp.asImageBitmap().also { memory.put(k, it) }, null)
            }
            Fetched.Transient -> { markFailed(url, transient = true); Loaded(null, failOf(url)?.let { FailPolicy.retryIn(it, System.currentTimeMillis()) }) }
            Fetched.Permanent -> { markFailed(url, transient = false); Loaded(null, null) }
        }
    }

    /** Review 1.22 B-S7: what a fetch came to. */
    private sealed interface Fetched {
        class Bytes(val bytes: ByteArray) : Fetched
        data object Transient : Fetched
        data object Permanent : Fetched
    }

    private fun fetchResult(ctx: Context, url: String, fresh: Boolean = false): Fetched = try {
        fetch(ctx, url, fresh)?.let { Fetched.Bytes(it) } ?: Fetched.Permanent.also { note("no image (refused, missing or not an answer)") }
    } catch (e: java.io.IOException) { note(e.javaClass.simpleName); Fetched.Transient
    } catch (e: TransientHttp) { note("HTTP busy or unavailable"); Fetched.Transient }

    /** Garage pass 1.22: why pictures fail, in a few words (never the address), at most 5 lines a minute in logcat. */
    @Volatile private var notedAt = 0L
    @Volatile private var noted = 0
    private fun note(why: String) {
        val now = System.currentTimeMillis()
        if (now - notedAt > 60_000) { notedAt = now; noted = 0 }
        if (noted++ < 5) runCatching { android.util.Log.i("CatsEye", "Picture failed: $why") }
    }

    /** An HTTP answer worth asking again later (408, 429, 5xx). */
    private class TransientHttp : Exception()

    private fun fetch(ctx: Context, marked: String, fresh: Boolean = false): ByteArray? {
        // Guide art and filled logos carry ImageRules.STRICT: https public names only, checked on every hop.
        val strict = marked.startsWith(me.proctor.shieldplayer.guide.ImageRules.STRICT)
        val url = marked.removePrefix(me.proctor.shieldplayer.guide.ImageRules.STRICT)
        if (strict && !me.proctor.shieldplayer.guide.ImageRules.strictAllowed(url)) return null
        when (val src = ArtSource.resolve(url, listOf(ctx.cacheDir, ctx.filesDir))) {
            is ArtSource.Src.Refused -> return null
            is ArtSource.Src.Asset -> return ctx.assets.open(src.path).use { input ->
                val out = ByteArrayOutputStream(); val buf = ByteArray(16 * 1024)
                while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); if (out.size() > MAX_BYTES) return null }
                out.toByteArray()
            }
            is ArtSource.Src.Local -> return ArtSource.readCapped(src.file, MAX_BYTES)
            is ArtSource.Src.Remote -> {}
        }
        appCtx = ctx.applicationContext
        val dir = File(ctx.cacheDir, "img").apply { mkdirs() }
        val file = File(dir, sha1(url))
        val age = System.currentTimeMillis() - file.lastModified()
        if (file.exists() && age < DISK_TTL_MS) {
            // Reads count as use (LRU), at most once an hour per file so browsing doesn't write the clock constantly.
            if (age > 3_600_000L) runCatching { file.setLastModified(System.currentTimeMillis()) }
            return file.readBytes()
        }
        val bytes = download(url, 3, strict, fresh) ?: return null
        runCatching { val tmp = File(dir, file.name + ".tmp"); tmp.writeBytes(bytes); tmp.renameTo(file) }
        trimSoon(dir)
        return bytes
    }

    private fun trimSoon(dir: File) {
        val now = System.currentTimeMillis()
        if (now - lastTrim < 5 * 60_000L) return
        lastTrim = now
        appCtx?.let { StorageGuard.refresh(it) } // the floor is checked with each trim (at most every 5 minutes)
        trimDir(dir, now)
    }

    /** 1.19: trims to the current caps now (StorageGuard at start and when the device drops under the floor). */
    fun trimNow(ctx: Context) { appCtx = ctx.applicationContext; trimDir(File(ctx.cacheDir, "img"), System.currentTimeMillis()) }
    @Volatile private var appCtx: Context? = null

    private fun trimDir(dir: File, now: Long) {
        val files = dir.listFiles().orEmpty().map { DiskTrim.Entry(it.name, it.length(), it.lastModified()) }
        DiskTrim.plan(files, diskBudget(), DISK_TTL_MS, now).forEach { File(dir, it).delete() }
    }

    private fun download(url: String, hops: Int, strict: Boolean, fresh: Boolean = false): ByteArray? {
        me.proctor.shieldplayer.preview.NetGate.check("images")
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 12_000
            conn.instanceFollowRedirects = false
            AppAgent.on(conn)
            if (fresh) conn.setRequestProperty("Connection", "close") // review 1.22 B-S7: not a stale pooled socket
            val code = conn.responseCode
            if (code !in 200..299) conn.discardBody()
            if (code in 300..399 && hops > 0) {
                val loc = conn.getHeaderField("Location") ?: return null
                val next = URL(URL(url), loc).toString()
                if (!me.proctor.shieldplayer.guide.ImageRules.hopAllowed(url, next, strict)) return null
                return download(next, hops - 1, strict, fresh)
            }
            if (FailPolicy.transientHttp(code)) throw TransientHttp()
            if (code !in 200..299) return null
            val out = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) return null
                }
            }
            return out.toByteArray()
        } finally {
            conn.disconnect()
        }
    }

    /** Set from Light mode. */
    @Volatile var light = false

    /** Until this time decodes are smaller, as in Light mode: the system said memory is short (onTrimMemory). */
    @Volatile private var lowMemoryUntil = 0L
    private val small get() = light || System.currentTimeMillis() < lowMemoryUntil

    /** 1.21: sizes the decoded-image cache for this device (at start, and when Light mode is switched). */
    fun configure(ctx: Context) {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager ?: return
        runCatching { memory.resize(MemoryPlan.cacheKb(am.memoryClass, am.isLowRamDevice, light)) }
    }

    /** The decoded-image cache's size and use, in KB (for Settings > Advanced and the memory check). */
    fun memoryUse(): Pair<Int, Int> = memory.size() to memory.maxSize()

    /**
     * 1.21: the system's memory warnings (ComponentCallbacks2). Hidden: keep half the decoded art. Running low or
     * critical (Android 13 and older deliver these): keep a quarter and decode smaller (as in Light mode) for 5
     * minutes. In the background or told to: drop it all (it comes back from the disk cache).
     */
    fun onTrimMemory(level: Int) {
        when (MemoryPlan.trim(level)) {
            MemoryPlan.Trim.NONE -> {}
            MemoryPlan.Trim.HALF -> memory.trimToSize(memory.maxSize() / 2)
            MemoryPlan.Trim.QUARTER -> { memory.trimToSize(memory.maxSize() / 4); lowMemoryUntil = System.currentTimeMillis() + 5 * 60_000L }
            // Review 1.21-b N2: in the background is not "running low", so later decodes stay full size.
            MemoryPlan.Trim.ALL -> memory.evictAll()
        }
    }

    /** Power-of-two downsampling by the larger side, so a tall image can't decode huge. Pure. */
    fun sampleFor(w: Int, h: Int, target: Int): Int {
        var s = 1
        while (maxOf(w, h) / (s * 2) >= target && minOf(w, h) / (s * 2) >= 1) s *= 2
        return s
    }

    const val WASH_MAX_ASPECT = 4

    /**
     * Size of the tiny blurred wash for a [w] x [h] image (final-1.13 H4). Never upscales, and the aspect ratio is
     * clamped to [WASH_MAX_ASPECT] either way, so both sides stay within target x 4 whatever the image claims. Pure.
     */
    fun washSize(w: Int, h: Int, target: Int): Pair<Int, Int> {
        val sw = w.coerceAtLeast(1); val sh = h.coerceAtLeast(1)
        val ww = minOf(target, sw)
        val hh = (sh.toDouble() / sw * ww).toInt().coerceIn(1, minOf(sh, ww * WASH_MAX_ASPECT, target * WASH_MAX_ASPECT))
        return ww to hh
    }

    private fun decode(bytes: ByteArray, spec: ImgSpec): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        // A small file can claim a huge canvas (threat-1.12 M9): refuse before decoding.
        if (!me.proctor.shieldplayer.guide.ImageRules.boundsOk(bounds.outWidth, bounds.outHeight)) return null
        // Light mode (and a low-memory warning) decodes at about two thirds of the size (less memory on 1 GB sticks).
        val target = if (small) spec.targetPx * 2 / 3 else spec.targetPx
        val sample = sampleFor(bounds.outWidth, bounds.outHeight, target)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = if (spec.opaque && !spec.blur) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
            // 1.21, Light mode and low-memory only: decode at the target size, not the next power of two above it (a
            // 500 x 750 poster decoded at 250 x 375 for a 200 px target). The decoder scales while decoding; no second
            // bitmap. Full mode keeps 1.20's sizes (review 1.21 S3: the targets are under the drawn size on the Shield).
            if (small) MemoryPlan.scaleTo(bounds.outWidth / sample, bounds.outHeight / sample, target)?.let { (from, to) -> inScaled = true; inDensity = from; inTargetDensity = to }
        }
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        if (!spec.blur) return raw
        val (w, h) = washSize(raw.width, raw.height, spec.targetPx)
        if (w.toLong() * h > spec.targetPx.toLong() * spec.targetPx * WASH_MAX_ASPECT) { raw.recycle(); return null }
        val scaled = Bitmap.createScaledBitmap(raw, w, h, true)
        if (scaled !== raw) raw.recycle()
        return boxBlur(scaled, 3)
    }

    /** Three passes of a 3x3 box blur on a tiny bitmap: soft enough to read as frosted when stretched. */
    private fun boxBlur(src: Bitmap, passes: Int): Bitmap {
        val w = src.width
        val h = src.height
        var px = IntArray(w * h).also { src.getPixels(it, 0, w, 0, 0, w, h) }
        repeat(passes) {
            val out = IntArray(w * h)
            for (y in 0 until h) for (x in 0 until w) {
                var r = 0; var g = 0; var b = 0; var n = 0
                for (dy in -1..1) for (dx in -1..1) {
                    val xx = x + dx; val yy = y + dy
                    if (xx in 0 until w && yy in 0 until h) {
                        val c = px[yy * w + xx]
                        r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF; n++
                    }
                }
                out[y * w + x] = (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
            }
            px = out
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}

/** The image for [url], or null while loading, when missing, or when it failed. Resets on every URL change. */
@Composable
fun rememberImage(url: String?, spec: ImgSpec): ImageBitmap? = rememberImageResult(url, spec).image

/** 1.24.1: an image and whether it is gone for good ([gone]: no address, or it failed with no retry due), so a card can use other art. */
data class ImageResult(val image: ImageBitmap?, val gone: Boolean)

@Composable
fun rememberImageResult(url: String?, spec: ImgSpec): ImageResult {
    val ctx = LocalContext.current.applicationContext
    // Review 1.22 B-S7: a card on screen asks again after a transient failure's backoff, and at once when the network is
    // evidently back or the app returns (Images.epoch). Off-screen cards are disposed, so they never retry.
    val epoch = Images.epoch
    val blank = url.isNullOrBlank()
    val state by produceState(initialValue = ImageResult(url?.let { Images.cached(it, spec) }, blank), url, spec, epoch) {
        value = ImageResult(url?.let { Images.cached(it, spec) }, blank)
        while (!blank && value.image == null) {
            val r = Images.loadResult(ctx, url!!, spec)
            value = ImageResult(r.image, r.image == null && r.retryInMs == null)
            if (r.image != null) break
            kotlinx.coroutines.delay((r.retryInMs ?: break).coerceAtLeast(1_000L))
        }
    }
    return state
}

/**
 * Review 1.22 B-S7: how a failed picture is retried. Transient (no network, a timeout, 408, 429, 5xx): after 15 s, 30 s,
 * 60 s ... at most 5 minutes. Permanent (refused, 404, undecodable): 10 minutes. Pure (Release122Test).
 */
object FailPolicy {
    data class Fail(val at: Long, val transient: Boolean, val count: Int)
    const val PERMANENT_MS = 10 * 60_000L
    const val FIRST_MS = 15_000L
    const val MAX_MS = 5 * 60_000L
    const val MAX_ENTRIES = 500

    fun transientHttp(code: Int) = code == 408 || code == 429 || code in 500..599
    fun backoffMs(count: Int): Long = minOf(MAX_MS, FIRST_MS shl (count - 1).coerceIn(0, 6))
    fun waitMs(f: Fail) = if (f.transient) backoffMs(f.count) else PERMANENT_MS
    fun blocked(f: Fail?, now: Long) = f != null && now - f.at < waitMs(f)
    /** How long until [f] may be tried again: a transient failure says when; a permanent one waits for a change (null). */
    fun retryIn(f: Fail, now: Long): Long? = if (f.transient) (f.at + waitMs(f) - now).coerceAtLeast(0) else null
    fun next(prev: Fail?, now: Long, transient: Boolean) = Fail(now, transient, if (prev != null && prev.transient == transient) prev.count + 1 else 1)
}

@Composable
fun rememberLogo(url: String?): ImageBitmap? = rememberImage(url, ImgSpec.LOGO)

/**
 * Where an image URL may be read from (recheck-1.8.1 N-M7). Provider data (logos, posters, guide icons) is remote
 * data, so: http and https go to the network; `asset:///` reads bundled art only; `file://` only inside the app's own
 * cache or files folders, after resolving `..` and links, and never more than [Images] allows. Anything else is refused.
 */
object ArtSource {
    sealed interface Src {
        data class Remote(val url: String) : Src
        data class Asset(val path: String) : Src
        data class Local(val file: File) : Src
        data object Refused : Src
    }

    fun resolve(url: String, roots: List<File>): Src {
        if (url.length > 2_000 || url.any { it.code < 0x20 }) return Src.Refused
        if (url.startsWith("https://") || url.startsWith("http://")) return Src.Remote(url)
        if (url.startsWith("asset:///")) {
            val path = url.removePrefix("asset:///")
            val parts = path.split('/')
            if (path.isEmpty() || '\\' in path || '%' in path || parts.any { it.isEmpty() || it == "." || it == ".." }) return Src.Refused
            return Src.Asset(path)
        }
        if (url.startsWith("file://")) {
            val path = url.removePrefix("file://")
            // An absolute path, no "..", no escapes to decode: anything clever is refused rather than interpreted.
            if (!path.startsWith("/") || '%' in path || '\\' in path || path.split('/').any { it == ".." || it == "." }) return Src.Refused
            val f = runCatching { File(path).canonicalFile }.getOrNull() ?: return Src.Refused // resolves links too
            val inside = roots.any { r ->
                val root = runCatching { r.canonicalFile }.getOrNull() ?: return@any false
                f.path.startsWith(root.path + File.separator)
            }
            return if (inside && f.isFile) Src.Local(f) else Src.Refused
        }
        return Src.Refused
    }

    /** At most [cap] bytes, or null: never trusts the length (a device file says 0 and never ends). */
    fun readCapped(file: File, cap: Int): ByteArray? {
        if (file.length() > cap) return null
        val out = ByteArrayOutputStream()
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > cap) return null
            }
        }
        return out.toByteArray()
    }
}

/** Which cached files to delete: anything past [ttl], then the least recently used until under [budget]. Pure. */
object DiskTrim {
    data class Entry(val name: String, val bytes: Long, val usedAt: Long)

    fun plan(files: List<Entry>, budget: Long, ttl: Long, now: Long): List<String> {
        val out = ArrayList<String>()
        val keep = ArrayList<Entry>()
        for (f in files) if (now - f.usedAt > ttl || f.name.endsWith(".tmp") && now - f.usedAt > 60_000) out += f.name else keep += f
        var total = keep.sumOf { it.bytes }
        for (f in keep.sortedBy { it.usedAt }) { if (total <= budget) break; out += f.name; total -= f.bytes }
        return out
    }
}
