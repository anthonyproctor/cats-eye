package me.proctor.shieldplayer.subs

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import me.proctor.shieldplayer.discardBody
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Why a fetch didn't give a file, worded for the TV. */
class SubtitleProblem(message: String, val needsSettings: Boolean = false) : Exception(message)

/**
 * Talks to OpenSubtitles: search, optional user login (JWT), download, and the on-disk cache. Blocking: call from
 * an IO dispatcher. Nothing here logs: not the key, the login, the token or any response.
 */
class SubtitleFetcher(private val ctx: Context, private val settings: SubtitleSettings = SubtitleSettings(ctx), private val pause: (Long) -> Unit = { Thread.sleep(it) }) {
    private val dir = File(ctx.filesDir, "subtitles").apply { mkdirs() }

    /**
     * A subtitle already downloaded. 1.19: reuse touches the file, so the 90-day limit counts from last use, not from
     * the download (StoragePlan.subtitlePrune).
     */
    fun cached(name: String): File? = File(dir, name).takeIf { it.isFile && it.length() > 0 }?.also { runCatching { it.setLastModified(System.currentTimeMillis()) } }

    private fun open(url: String, method: String, body: String? = null, auth: Boolean = false): Pair<Int, String> {
        me.proctor.shieldplayer.preview.NetGate.check("subtitles")
        val c = URL(url).openConnection() as HttpURLConnection
        var answered = false
        try {
            c.requestMethod = method
            c.connectTimeout = 12_000; c.readTimeout = 20_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("Api-Key", settings.apiKey)
            c.setRequestProperty("User-Agent", OpenSubtitles.USER_AGENT)
            c.setRequestProperty("Accept", "application/json")
            if (auth) settings.token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            answered = true
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            return code to text
        } catch (e: java.io.IOException) {
            throw SubtitleProblem("Can't reach OpenSubtitles. Check the internet connection.")
        } finally {
            if (answered) c.discardBody() // 1.18: a body a failed read left open is closed first (CloseGuard)
            c.disconnect()
        }
    }

    private fun requireKey() {
        if (!settings.hasKey) throw SubtitleProblem("Add an OpenSubtitles API key in Settings > Subtitles.", needsSettings = true)
    }

    fun search(q: SubQuery): List<SubResult> {
        requireKey()
        val (code, text) = open(OpenSubtitles.searchUrl(q, settings.baseUrl), "GET")
        when (code) {
            200 -> {}
            401, 403 -> throw SubtitleProblem("OpenSubtitles refused the API key. Check it in Settings > Subtitles.", needsSettings = true)
            429 -> throw SubtitleProblem("OpenSubtitles is busy. Try again in a minute.")
            else -> throw SubtitleProblem("OpenSubtitles search failed (error $code).")
        }
        return OpenSubtitles.rank(OpenSubtitles.parseSearch(text, OpenSubtitles.tmdbDigits(q.tmdbId)))
    }

    /** Logs in with the OpenSubtitles username and password, if set. Returns true when a token is available. */
    private fun ensureToken(force: Boolean = false): Boolean {
        if (!force && settings.token != null) return true
        if (!settings.hasLogin) return false
        val body = "{\"username\":${OpenSubtitles.jsonString(settings.username)},\"password\":${OpenSubtitles.jsonString(settings.password)}}"
        val (code, text) = open(OpenSubtitles.BASE + "/login", "POST", body)
        if (code == 401) throw SubtitleProblem("OpenSubtitles didn't accept the username or password.", needsSettings = true)
        if (code !in 200..299) throw SubtitleProblem("OpenSubtitles sign-in failed (error $code).")
        val l = OpenSubtitles.parseLogin(text)
        val token = l.token ?: throw SubtitleProblem("OpenSubtitles sign-in failed.")
        settings.token = token
        l.baseUrl?.let { settings.baseUrl = it }
        return true
    }

    private fun resetWords(utc: String?): String = runCatching {
        DateTimeFormatter.ofPattern("h:mm a", Locale.US).format(Instant.parse(utc).atZone(ZoneId.systemDefault()))
    }.getOrElse {
        // Midnight UTC, in local time.
        val midnight = java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(1).atStartOfDay(java.time.ZoneOffset.UTC)
        DateTimeFormatter.ofPattern("h:mm a", Locale.US).format(midnight.withZoneSameInstant(ZoneId.systemDefault()))
    }

    /**
     * Downloads [r] into the cache as [cacheName] unless it's already there (never fetched twice). Counts against
     * the daily quota only when a download really happens.
     */
    fun download(r: SubResult, cacheName: String): File {
        me.proctor.shieldplayer.preview.NetGate.check("subtitles")
        cached(cacheName)?.let { return it }
        requireKey()
        val quota = settings.quota
        if (!quota.canDownload()) throw SubtitleProblem(quota.exhaustedMessage(resetWords(null)))
        val loggedIn = ensureToken()
        var (code, text) = open(settings.baseUrl + "/download", "POST", "{\"file_id\":${r.fileId}}", auth = loggedIn)
        if (code == 401 && loggedIn) { ensureToken(force = true); val again = open(settings.baseUrl + "/download", "POST", "{\"file_id\":${r.fileId}}", auth = true); code = again.first; text = again.second }
        // 1.47: with only an API key, a real Fire TV Stick's first download got a 401 and the same pick worked seconds later.
        // Both requests are the same, byte for byte (SubtitleDownloadTest), so it's OpenSubtitles' side: ask once more after
        // a moment before saying a login is needed. Only a 401; a refused key or a used-up quota is final.
        if (code == 401 && !loggedIn) {
            pause(RETRY_MS)
            val again = open(settings.baseUrl + "/download", "POST", "{\"file_id\":${r.fileId}}"); code = again.first; text = again.second
        }
        val info = OpenSubtitles.parseDownload(text)
        when {
            code == 401 -> throw SubtitleProblem("Downloads need your OpenSubtitles login. Add it in Settings > Subtitles.", needsSettings = true)
            code == 406 || (code in 200..299 && info.link == null && info.remaining == 0) -> {
                quota.markExhausted()
                throw SubtitleProblem(quota.exhaustedMessage(resetWords(info.resetUtc)))
            }
            code !in 200..299 || info.link == null -> throw SubtitleProblem("OpenSubtitles download failed (error $code).")
        }
        val bytes = runCatching {
            (URL(info.link).openConnection() as HttpURLConnection).run {
                connectTimeout = 12_000; readTimeout = 20_000
                setRequestProperty("User-Agent", OpenSubtitles.USER_AGENT)
                var answered = false
                try { responseCode; answered = true; inputStream.use { it.readBytes() } } finally { if (answered) discardBody(); disconnect() }
            }
        }.getOrElse { throw SubtitleProblem("The subtitle file didn't download. Try another one.") }
        quota.record(info.remaining)
        val text2 = decode(bytes)
        if (Srt.parse(text2).isEmpty()) throw SubtitleProblem("That subtitle file was empty or not SRT. Try another one.")
        return save(cacheName, text2)
    }

    /** 1.19: every save prunes the folder (200 files, 90 days from last use, the size class's bytes; spec). */
    fun save(cacheName: String, srt: String): File = File(dir, cacheName).apply { writeText(srt, Charsets.UTF_8) }
        .also { runCatching { me.proctor.shieldplayer.StorageGuard.refresh(ctx); me.proctor.shieldplayer.StorageGuard.pruneSubtitles(ctx) } } // 1.19 C5: the floor too

    /** A copy moved by [offsetMs], for the sync nudge. Rebuilt from the cached original each time. */
    fun shifted(original: File, offsetMs: Long): File {
        if (offsetMs == 0L) return original
        val out = File(File(ctx.cacheDir, "subtitle-sync").apply { mkdirs() }, original.nameWithoutExtension + ".off$offsetMs.srt")
        if (!out.isFile) {
            out.writeText(Srt.write(Srt.shift(Srt.parse(original.readText()), offsetMs)), Charsets.UTF_8)
            // 1.19: the sync copies are capped too (20 files, 5 when the device is under the floor).
            runCatching { out.parentFile?.listFiles().orEmpty().map { me.proctor.shieldplayer.DiskTrim.Entry(it.name, it.length(), it.lastModified()) }
                .let { me.proctor.shieldplayer.StoragePlan.keepNewest(it, me.proctor.shieldplayer.StorageGuard.caps.subtitleSyncFiles) }
                .forEach { n -> if (n != out.name) File(out.parentFile, n).delete() } }
        }
        return out
    }

    companion object {
        /** The wait before a download refused without a login is asked for again. */
        const val RETRY_MS = 2_500L

        /** UTF-8 when it decodes cleanly, else Windows-1252 (common for older SRT files). */
        fun decode(bytes: ByteArray): String {
            val dec = Charsets.UTF_8.newDecoder()
            return runCatching { dec.decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrElse { String(bytes, charset("windows-1252")) }
        }

        /**
         * OpenSubtitles hash of a remote file with two small range requests (first and last 64 KiB), or null when the
         * server doesn't support ranges. Used for the provider's movie or episode file, so results match the exact release.
         */
        fun remoteHash(url: String): String? = runCatching {
            fun range(spec: String): Pair<ByteArray, Long?> {
                me.proctor.shieldplayer.preview.NetGate.check("subtitles")
                val c = URL(url).openConnection() as HttpURLConnection
                try {
                    c.connectTimeout = 8_000; c.readTimeout = 8_000; c.instanceFollowRedirects = true
                    c.setRequestProperty("Range", "bytes=$spec")
                    if (c.responseCode != 206) { c.discardBody(); return ByteArray(0) to null } // 1.18: closed, never left to CloseGuard
                    val total = c.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull()
                    val buf = java.io.ByteArrayOutputStream()
                    c.inputStream.use { s -> val b = ByteArray(8192); while (buf.size() < OsHash.CHUNK) { val n = s.read(b, 0, minOf(b.size, OsHash.CHUNK - buf.size())); if (n < 0) break; buf.write(b, 0, n) } }
                    return buf.toByteArray() to total
                } finally { c.disconnect() }
            }
            val (head, size) = range("0-${OsHash.CHUNK - 1}")
            if (size == null || size < OsHash.CHUNK) return@runCatching null
            val (tail, _) = range("${size - OsHash.CHUNK}-${size - 1}")
            if (tail.size != OsHash.CHUNK) return@runCatching null
            OsHash.compute(size, head, tail)
        }.getOrNull()
    }
}
