package me.proctor.shieldplayer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Collections

/** How an image is decoded. Posters and backdrops are opaque (RGB_565, half the memory); logos keep alpha. */
enum class ImgSpec(val targetPx: Int, val opaque: Boolean, val blur: Boolean = false) {
    LOGO(320, false),
    POSTER(300, true),
    BACKDROP(960, true),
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

    private val memory = object : LruCache<String, ImageBitmap>(64 * 1024) { // KB
        override fun sizeOf(key: String, value: ImageBitmap) =
            (value.width * value.height * (if (key.startsWith("LOGO") ) 4 else 2) / 1024).coerceAtLeast(1)
    }
    private val failed: MutableSet<String> = Collections.synchronizedSet(HashSet())
    @Suppress("OPT_IN_USAGE")
    private val io = Dispatchers.IO.limitedParallelism(6)

    private fun key(url: String, spec: ImgSpec) = "${spec.name}|$url"

    fun cached(url: String, spec: ImgSpec): ImageBitmap? = memory.get(key(url, spec))

    suspend fun load(ctx: Context, url: String, spec: ImgSpec): ImageBitmap? {
        val k = key(url, spec)
        memory.get(k)?.let { return it }
        if (url in failed) return null
        return withContext(io) {
            val bmp = try { fetch(ctx, url)?.let { decode(it, spec) } } catch (e: Throwable) { null }
            if (bmp == null) { failed.add(url); null } else bmp.asImageBitmap().also { memory.put(k, it) }
        }
    }

    private fun fetch(ctx: Context, url: String): ByteArray? {
        if (url.startsWith("asset:///")) return ctx.assets.open(url.removePrefix("asset:///")).use { it.readBytes() }
        if (url.startsWith("file://")) return File(url.removePrefix("file://")).takeIf { it.exists() }?.readBytes()
        val file = File(File(ctx.cacheDir, "img").apply { mkdirs() }, sha1(url))
        if (file.exists() && System.currentTimeMillis() - file.lastModified() < DISK_TTL_MS) return file.readBytes()
        val bytes = download(url, 3) ?: return null
        runCatching { file.writeBytes(bytes) }
        return bytes
    }

    private fun download(url: String, hops: Int): ByteArray? {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 12_000
            conn.instanceFollowRedirects = false
            val code = conn.responseCode
            if (code in 300..399 && hops > 0) {
                val loc = conn.getHeaderField("Location") ?: return null
                return download(URL(URL(url), loc).toString(), hops - 1)
            }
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

    private fun decode(bytes: ByteArray, spec: ImgSpec): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        // Light mode decodes at about two thirds of the size (less memory on 1 GB sticks).
        val target = if (light) spec.targetPx * 2 / 3 else spec.targetPx
        while (bounds.outWidth / (sample * 2) >= target) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = if (spec.opaque && !spec.blur) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        if (!spec.blur) return raw
        val w = spec.targetPx
        val h = (raw.height.toFloat() / raw.width * w).toInt().coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(raw, w, h, true)
        if (small !== raw) raw.recycle()
        return boxBlur(small, 3)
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
fun rememberImage(url: String?, spec: ImgSpec): ImageBitmap? {
    val ctx = LocalContext.current.applicationContext
    val state by produceState(initialValue = url?.let { Images.cached(it, spec) }, url, spec) {
        value = url?.let { Images.cached(it, spec) }
        if (url != null && value == null) value = Images.load(ctx, url, spec)
    }
    return state
}

@Composable
fun rememberLogo(url: String?): ImageBitmap? = rememberImage(url, ImgSpec.LOGO)
