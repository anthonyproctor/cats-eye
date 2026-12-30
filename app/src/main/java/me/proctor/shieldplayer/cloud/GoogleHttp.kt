package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.AppAgent
import me.proctor.shieldplayer.discardBody
import me.proctor.shieldplayer.preview.NetGate
import me.proctor.shieldplayer.sync.Json
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/** One answer from Google, read whole. */
class GoogleAnswer(val status: Int, val body: ByteArray, val type: String, val retryAfterMs: Long) {
    val ok get() = status in 200..299
    /** The answer as JSON, or null when it's anything else (a hotel's sign-in page, say). */
    val json: Map<*, *>? by lazy { Json.parseObj(String(body, Charsets.UTF_8)) }
    val webPage get() = type.startsWith("text/html", ignoreCase = true)
}

/**
 * The only way to Google: two hosts, https, no redirects, every answer capped, [NetGate] first. Nothing here is ever
 * logged. [onTime] gets the time in a good answer, and how long that answer took (both in ms); [seen] gets a call's name and status (the proof
 * and the tests count with it).
 */
class GoogleHttp internal constructor(
    private val signInHost: String,
    private val driveHost: String,
    private val onTime: (time: Long, took: Long) -> Unit = { _, _ -> },
    private val seen: (what: String, status: Int) -> Unit = { _, _ -> },
) {
    constructor(onTime: (Long, Long) -> Unit = { _, _ -> }, seen: (String, Int) -> Unit = { _, _ -> }) : this(SIGN_IN, DRIVE, onTime, seen)

    fun signIn(what: String, path: String, form: List<Pair<String, String>>): GoogleAnswer =
        send(what, "POST", signInHost + path, null, form.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }.toByteArray(), "application/x-www-form-urlencoded", SMALL)

    fun drive(what: String, method: String, path: String, token: String, body: ByteArray? = null, type: String? = null, max: Int = SMALL): GoogleAnswer =
        send(what, method, driveHost + path, token, body, type, max)

    private fun send(what: String, method: String, url: String, token: String?, body: ByteArray?, type: String?, max: Int): GoogleAnswer {
        var c: HttpURLConnection? = null
        var answered = false
        val from = System.nanoTime()
        try {
            NetGate.check("cloud")
            c = URL(url).openConnection() as HttpURLConnection
            // Tests talk to this machine; anything else must be https, whatever the address says.
            if (c !is HttpsURLConnection && c.url.host != "127.0.0.1") throw IOException("https only")
            c.instanceFollowRedirects = false
            c.connectTimeout = CONNECT_MS; c.readTimeout = READ_MS
            c.useCaches = false
            // Java's own connection refuses PATCH; Google takes it as a POST that names it.
            try { c.requestMethod = method } catch (e: ProtocolException) {
                if (method != "PATCH") throw e
                c.requestMethod = "POST"; c.setRequestProperty("X-HTTP-Method-Override", method)
            }
            AppAgent.on(c)
            c.setRequestProperty("Accept", "application/json")
            if (token != null) c.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                c.doOutput = true
                if (type != null) c.setRequestProperty("Content-Type", type)
                c.outputStream.use { it.write(body) }
            }
            val status = c.responseCode
            val took = (System.nanoTime() - from) / 1_000_000
            answered = true
            seen(what, status)
            // A body cut short throws here, so half a file never counts as one.
            val want = c.getHeaderField("Content-Length")?.toLongOrNull()
            val bytes = (if (status < 400) c.inputStream else c.errorStream)?.use { readCapped(it, if (status < 400) max else SMALL) } ?: ByteArray(0)
            if (want != null && c.contentEncoding == null && bytes.size < want) throw IOException("cut short")
            if (status in 200..299) c.date.takeIf { it > 0 }?.let { onTime(it + 500, took) } // whole seconds: the middle of the one it names
            return GoogleAnswer(status, bytes, c.contentType.orEmpty(), (c.getHeaderField("Retry-After")?.trim()?.toLongOrNull() ?: 0).coerceIn(0, 24 * 3600) * 1000)
        } catch (e: CloudError) { throw e
        } catch (e: IOException) { throw CloudError.Offline()
        } finally {
            if (answered) c?.discardBody()
            c?.disconnect()
        }
    }

    private fun readCapped(input: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream(); val buf = ByteArray(16_384)
        while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); if (out.size() > max) throw CloudError.Broken() }
        return out.toByteArray()
    }

    companion object {
        const val SIGN_IN = "https://oauth2.googleapis.com"
        const val DRIVE = "https://www.googleapis.com"
        const val CONNECT_MS = 10_000
        const val READ_MS = 20_000
        /** Any answer that isn't a file: a page of 100 files is about 30 KB. */
        const val SMALL = 512 * 1024
        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    }
}
