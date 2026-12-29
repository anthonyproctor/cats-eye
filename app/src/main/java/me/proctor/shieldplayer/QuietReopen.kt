package me.proctor.shieldplayer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpUtil
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.InterruptedIOException

/**
 * 1.34.2: quiet re-opens for movies and episodes. A provider on a one-stream plan keeps counting a connection for a
 * moment after it closes. A seek (an MKV's Cues at the end of the file, a resume, the viewer's own seek) or a reconnect
 * closes the connection and opens a fresh one at once, and the provider refused that one with a 4xx, which reached
 * the player as "in use on another device". Here a re-open (never the first open: a real refusal on a fresh start
 * still reaches the player at once) that gets a 4xx (not 404 or 410; 416 below) or a connection reset closes what it holds
 * and tries the same range again after [WAITS_MS], about 10 s in all. It never holds two connections: an open while
 * one is still open closes that one first. Log lines carry the HTTP status only (no URL, login or token).
 *
 * 1.49.1: a 416 ("that part isn't in the file") is tried again too, [RANGE_TRIES] times: the panel sends each open to any
 * of its servers, and one of them can hold a shorter copy. At the end of the file it is the end. What's left reaches the
 * player as [RangeRefused], with the byte asked for and the lengths. The same for a normal answer from a shorter copy,
 * which Media3 would take for the end of the title ([Lengths]).
 */
@UnstableApi
class QuietReopenDataSource(private val inner: DataSource, private val lengths: Lengths = Lengths(), private val sleep: (Long) -> Unit = { Thread.sleep(it) }) : DataSource {
    private var opens = 0
    private var isOpen = false
    private var atEnd: Uri? = null
    /** 1.49.2: what's open is a copy that ends here, before the file does: from there the rest is asked for, and it's never "that's all". */
    private var rest: DataSpec? = null

    override fun addTransferListener(transferListener: TransferListener) = inner.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        if (isOpen) closeInner()
        atEnd = null; rest = null
        val first = opens++ == 0
        var attempt = 0
        var spec = dataSpec
        var refused: RangeRefused? = null
        val length = lengths.of(dataSpec.uri)
        while (true) {
            try {
                val n = inner.open(spec)
                isOpen = true
                if (n >= 0 && dataSpec.length == C.LENGTH_UNSET.toLong()) {
                    val ends = dataSpec.position + n
                    if (ends < length && lengths.sameFile()) {
                        if (n == 0L || !lengths.mayPlay(dataSpec.uri, ends)) throw RangeRefused(dataSpec.position, length, ends, null)
                        rest = dataSpec.buildUpon().setPosition(ends).build()
                    }
                    lengths.saw(dataSpec.uri, ends)
                }
                refused?.let { ProblemLog.add(ProblemLog.Kind.PLAYER, "Range refused, then fine after $attempt quiet tries: ${it.words()}") }
                if (attempt > 0) runCatching { android.util.Log.i(TAG, "Re-open worked after $attempt quiet retries") }
                return n
            } catch (e: IOException) {
                closeInner() // the provider must see this one gone before the next try
                val code = statusOf(e)
                val range = RangeRefused.from(e, dataSpec.position, length)
                if (range != null) {
                    if (dataSpec.position > 0 && dataSpec.position == length) { atEnd = dataSpec.uri; return 0 }
                    if ((first && range.cause != null) || attempt >= RANGE_TRIES) throw range // a shorter copy is asked again on a fresh start too
                    refused = range
                    // Never on a kept-alive connection to the server that just refused.
                    spec = dataSpec.withAdditionalHeaders(mapOf("Connection" to "close"))
                } else if (first || attempt >= WAITS_MS.size || !(if (code != null) retryable(code) else isReset(e))) throw e
                val wait = WAITS_MS[attempt++]
                runCatching { android.util.Log.i(TAG, "Re-open refused (${code?.let { "HTTP $it" } ?: if (range != null) "a shorter copy" else "connection reset"}), quiet retry $attempt in $wait ms${range?.let { ": " + it.words() }.orEmpty()}") }
                try { sleep(wait) } catch (ie: InterruptedException) { Thread.currentThread().interrupt(); throw InterruptedIOException("cancelled") }
            }
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (atEnd != null) return C.RESULT_END_OF_INPUT
        val n = inner.read(buffer, offset, length)
        if (n != C.RESULT_END_OF_INPUT) return n
        open(rest ?: return n) // another server may have the rest; when none has, this throws ([RangeRefused])
        return read(buffer, offset, length)
    }
    override fun getUri(): Uri? = atEnd ?: inner.uri
    override fun getResponseHeaders(): Map<String, List<String>> = inner.responseHeaders
    override fun close() { atEnd = null; rest = null; closeInner() }

    private fun closeInner() { isOpen = false; try { inner.close() } catch (_: IOException) { } }

    /** [sameFile]: false while what plays can honestly differ in length from one ask to the next (catch-up). */
    class Factory(private val upstream: DataSource.Factory, sameFile: () -> Boolean = { true }) : DataSource.Factory {
        private val lengths = Lengths(sameFile)
        /** 1.49.2: OK on the error card: play what the server has for [uri], whatever length it had before. */
        fun takeAnyLength(uri: Uri) = lengths.takeAny(uri)
        override fun createDataSource(): DataSource = QuietReopenDataSource(upstream.createDataSource(), lengths)
    }

    /**
     * The longest each address has said it is, for one player: a fresh start that lands on a shorter copy first doesn't
     * believe it. In memory only, never logged (the addresses hold the login), the last [MAX] of them, and gone with the
     * player, so a file the provider really replaced plays once the title is opened again. Only http: files on this TV
     * (subtitles) can be written again.
     */
    class Lengths(val sameFile: () -> Boolean = { true }) {
        private val longest = object : LinkedHashMap<Uri, Long>(MAX, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<Uri, Long>) = size > MAX }
        private val any = HashSet<Uri>()
        /**
         * 1.49.2: may a copy that [ends] before the longest play? One short by a tenth of a percent at most, or any once the viewer pressed OK on
         * the error card (until the title is opened again). Either way its end isn't taken for the title's ([rest]).
         */
        @Synchronized fun mayPlay(uri: Uri, ends: Long): Boolean { val l = of(uri); return uri in any || ends >= l - l / 1_000 }
        @Synchronized fun takeAny(uri: Uri) { if (uri in longest) { any.retainAll(longest.keys); any += uri } }
        @Synchronized fun of(uri: Uri): Long = longest[uri] ?: -1L
        @Synchronized fun saw(uri: Uri, length: Long) { if (uri.scheme?.startsWith("http", ignoreCase = true) == true) longest[uri] = maxOf(length, longest[uri] ?: -1L) }
        companion object { const val MAX = 16 }
    }

    companion object {
        const val TAG = "CatsEye"
        val WAITS_MS = listOf(500L, 1_000L, 2_000L, 3_000L, 4_000L)
        /** 1.49.1: quiet tries after a 416 (the first of [WAITS_MS]); the player has [ShortRefusal] after them. */
        const val RANGE_TRIES = 2

        /** Limit-style refusals. 404 and 410 (gone) are real answers and are never retried; 416 has its own rule. */
        fun retryable(code: Int) = code in 400..499 && code != 404 && code != 410 && code != 416

        fun statusOf(e: Throwable): Int? = generateSequence(e) { it.cause }.firstNotNullOfOrNull { (it as? HttpDataSource.InvalidResponseCodeException)?.responseCode }

        fun isReset(e: Throwable): Boolean = generateSequence(e) { it.cause }.any { it is java.net.SocketException && it.message?.contains("reset", ignoreCase = true) == true }
    }
}

/**
 * 1.49.1: the part of the file we asked for isn't there: a 416, a whole-file answer that ended before our place, or (no
 * [cause]) a normal answer from a copy that ends too early.
 * [asked]: the byte asked for. [length]: the file at the longest this player has seen it. [serverLength]: what the refusing server
 * says it has. -1: not known. The words go in the problem log, so never an address here.
 */
@UnstableApi
class RangeRefused(val asked: Long, val length: Long, val serverLength: Long, cause: IOException?) :
    DataSourceException("Range refused", cause, (cause as? DataSourceException)?.reason ?: PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) {
    fun words() = "asked for byte $asked of ${if (length >= 0) "$length" else "unknown"}" + if (serverLength >= 0) ", server has $serverLength" else ""

    companion object {
        fun from(e: IOException, asked: Long, length: Long): RangeRefused? {
            if (e is RangeRefused) return e
            if (QuietReopenDataSource.statusOf(e) != 416 && !DataSourceException.isCausedByPositionOutOfRange(e)) return null
            // The status line comes as a header with no name (null), whatever the type says.
            @Suppress("UNCHECKED_CAST") val heads = generateSequence<Throwable>(e) { it.cause }.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.headerFields as Map<String?, List<String>>?
            val says = heads?.entries?.firstOrNull { "Content-Range".equals(it.key, ignoreCase = true) }?.value?.firstOrNull()
            return RangeRefused(asked, length, HttpUtil.getDocumentSize(says), e)
        }

        fun of(e: Throwable?): RangeRefused? = generateSequence(e) { it.cause }.filterIsInstance<RangeRefused>().firstOrNull()
    }
}

/**
 * 1.49.1: refusals that stop a movie or episode and usually pass: the range refused ([RangeRefused]), or, once it was
 * playing, the server's own trouble (5xx). The player starts the same file again at the same place after each of
 * [WAITS_MS], then shows the error. A wrong login, an account problem or a stream in use elsewhere is never one.
 */
@UnstableApi
object ShortRefusal {
    val WAITS_MS = listOf(2_000L, 5_000L)
    /** A range refused this close to the end of the title is the end. */
    const val END_MS = 2_000L

    fun isOne(e: Throwable, wasPlaying: Boolean) = RangeRefused.of(e) != null || (wasPlaying && QuietReopenDataSource.statusOf(e) in 500..599)
    fun isEnd(e: Throwable, positionMs: Long, durationMs: Long) = RangeRefused.of(e) != null && durationMs > 0 && positionMs >= durationMs - END_MS
}
