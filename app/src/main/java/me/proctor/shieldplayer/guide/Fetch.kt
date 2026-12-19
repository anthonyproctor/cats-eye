package me.proctor.shieldplayer.guide

import java.io.IOException
import java.io.InputStream
import java.io.Reader
import java.net.HttpURLConnection
import me.proctor.shieldplayer.discardBody
import java.net.InetAddress
import java.net.URL

/**
 * Guide downloads with hard limits (threat-1.12 M2): 100 MB as sent, 400 MB after gzip, 5 minutes in total, at
 * most 3 redirects, never https to http and (for the external EPG) never from a public host to a private one.
 * Errors never carry the address (it can hold a login or token).
 */
object Fetch {
    const val MAX_COMPRESSED = 100L shl 20
    const val MAX_DECOMPRESSED = 400L shl 20
    const val DEADLINE_MS = 5 * 60_000L
    const val MAX_REDIRECTS = 3

    class Refused(what: String) : IOException(what)

    /** Counts bytes and time; throws past [max] bytes or after [deadlineAt] (by [clock]). */
    class Capped(private val inner: InputStream, private val max: Long, private val deadlineAt: Long, private val clock: () -> Long) : InputStream() {
        var count = 0L; private set
        private fun check(n: Int) {
            if (n > 0) count += n
            if (count > max) throw Refused("guide too large")
            if (clock() > deadlineAt) throw Refused("guide download took too long")
        }
        override fun read(): Int { val c = inner.read(); check(if (c >= 0) 1 else 0); return c }
        override fun read(b: ByteArray, off: Int, len: Int): Int { val n = inner.read(b, off, len); check(n); return n }
        override fun close() = inner.close()
    }

    /** Raw bytes in, text out: gzip by magic bytes, both layers capped. Null for an empty body. */
    fun reader(raw: InputStream, deadlineAt: Long, clock: () -> Long, maxRaw: Long = MAX_COMPRESSED, maxText: Long = MAX_DECOMPRESSED): Reader? {
        val capped = java.io.BufferedInputStream(Capped(raw, maxRaw, deadlineAt, clock), 64 * 1024)
        capped.mark(4)
        val b0 = capped.read(); val b1 = capped.read()
        capped.reset()
        if (b0 < 0) { capped.close(); return null }
        val text: InputStream = if (b0 == 0x1f && b1 == 0x8b) Capped(java.util.zip.GZIPInputStream(capped, 64 * 1024), maxText, deadlineAt, clock) else capped
        return java.io.InputStreamReader(text, Charsets.UTF_8)
    }

    fun isPrivate(a: InetAddress): Boolean = a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || a.isAnyLocalAddress ||
        (a.address.size == 16 && (a.address[0].toInt() and 0xFE) == 0xFC) || // IPv6 unique local
        (a.address.size == 4 && a.address[0].toInt() and 0xFF == 100 && a.address[1].toInt() and 0xC0 == 64) // 100.64/10: CGNAT, Tailscale (M6)

    /** May a redirect go from [from] to [to]? */
    fun redirectAllowed(from: URL, to: URL, noPublicToPrivate: Boolean, resolve: (String) -> List<InetAddress>): Boolean {
        if (to.protocol != "http" && to.protocol != "https") return false
        if (from.protocol == "https" && to.protocol == "http") return false
        if (!noPublicToPrivate) return true
        val fromPrivate = runCatching { resolve(from.host).any(::isPrivate) }.getOrDefault(false)
        val toPrivate = runCatching { resolve(to.host).any(::isPrivate) }.getOrDefault(true)
        return fromPrivate || !toPrivate
    }

    private val dns: (String) -> List<InetAddress> = { h -> InetAddress.getAllByName(h).toList() }

    /**
     * Opens [address] following at most [MAX_REDIRECTS] checked redirects. Throws on anything but 2xx; returns null
     * for an empty body. The caller closes the reader.
     */
    fun open(address: String, noPublicToPrivate: Boolean, clock: () -> Long = System::currentTimeMillis, resolve: (String) -> List<InetAddress> = dns): Reader? {
        me.proctor.shieldplayer.preview.NetGate.check("extra-guide")
        val deadline = clock() + DEADLINE_MS
        var url = try { URL(address) } catch (e: Exception) { throw Refused("not a web address") }
        if (url.protocol != "http" && url.protocol != "https") throw Refused("not a web address")
        var hops = 0
        while (true) {
            val conn = try { url.openConnection() as HttpURLConnection } catch (e: Exception) { throw IOException(e.javaClass.simpleName) }
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = false
            me.proctor.shieldplayer.AppAgent.on(conn) // N6: the app's name and version, never the device model
            val code = try { conn.responseCode } catch (e: IOException) { conn.disconnect(); throw IOException(e.javaClass.simpleName) }
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location"); conn.discardBody(); conn.disconnect()
                val next = runCatching { URL(url, loc ?: "") }.getOrNull() ?: throw Refused("bad redirect")
                if (++hops > MAX_REDIRECTS || !redirectAllowed(url, next, noPublicToPrivate, resolve)) throw Refused("redirect refused")
                if (clock() > deadline) throw Refused("guide download took too long")
                url = next
                continue
            }
            if (code !in 200..299) { conn.discardBody(); conn.disconnect(); throw IOException("HTTP $code") }
            if (conn.contentLengthLong > MAX_COMPRESSED) { conn.discardBody(); conn.disconnect(); throw Refused("guide too large") }
            val r = reader(conn.inputStream, deadline, clock) ?: run { conn.discardBody(); conn.disconnect(); return null }
            return object : Reader() {
                override fun read(cbuf: CharArray, off: Int, len: Int) = r.read(cbuf, off, len)
                override fun close() { try { r.close() } finally { conn.disconnect() } }
            }
        }
    }

    /** "epg.example.com" from a full address, for Settings. Never the path or query (they can hold a token). */
    fun hostOnly(address: String?): String? = address?.let { runCatching { URL(it).host }.getOrNull() }?.takeIf { it.isNotEmpty() }
}

/** Image fetch rules (threat-1.12 M5, M9). Checked at the fetch, on every hop. */
object ImageRules {
    /** Guide art and filled logos: https, a public-looking DNS name, no IP literals, no local names. */
    fun strictAllowed(url: String): Boolean {
        val u = runCatching { URL(url) }.getOrNull() ?: return false
        if (u.protocol != "https") return false
        val h = u.host.lowercase().trimEnd('.')
        if (h.isEmpty() || !h.contains('.')) return false // single label: "printer", "localhost"
        if (h.startsWith("[") || h.contains(':') || h.all { it.isDigit() || it == '.' }) return false // IP literal
        if (h == "localhost" || listOf(".local", ".lan", ".home", ".internal", ".localdomain", ".home.arpa", ".localhost").any { h.endsWith(it) }) return false
        if (u.userInfo != null) return false
        return true
    }

    /** A redirect hop. Strict: same host and still allowed. Provider art: no https to http, no public to private name. */
    fun hopAllowed(from: String, to: String, strict: Boolean): Boolean {
        val a = runCatching { URL(from) }.getOrNull() ?: return false
        val b = runCatching { URL(to) }.getOrNull() ?: return false
        if (b.protocol != "http" && b.protocol != "https") return false
        if (a.protocol == "https" && b.protocol == "http") return false
        if (strict) return strictAllowed(to) && a.host.equals(b.host, ignoreCase = true)
        val looksPrivate = { h: String -> h == "localhost" || !h.contains('.') || h.endsWith(".local") || h.startsWith("10.") || h.startsWith("192.168.") || h.startsWith("127.") || h.startsWith("169.254.") ||
            Regex("""^172\.(1[6-9]|2\d|3[01])\.""").containsMatchIn(h) || h.startsWith("[") }
        return looksPrivate(a.host.lowercase()) || !looksPrivate(b.host.lowercase())
    }

    const val MAX_SIDE = 4096
    const val MAX_PIXELS = 8_000_000L

    /** Refuse before decoding: a tiny file can claim an enormous canvas. */
    fun boundsOk(w: Int, h: Int) = w in 1..MAX_SIDE && h in 1..MAX_SIDE && w.toLong() * h <= MAX_PIXELS

    /** Marks a URL as guide or filled art, so [me.proctor.shieldplayer.Images] applies [strictAllowed]. */
    const val STRICT = "pub:"
    fun strict(url: String?): String? = url?.let { if (it.startsWith("asset:///")) it else STRICT + it }
}
