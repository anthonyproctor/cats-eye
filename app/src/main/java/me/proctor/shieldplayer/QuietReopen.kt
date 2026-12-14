package me.proctor.shieldplayer

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.InterruptedIOException

/**
 * 1.34.2: quiet re-opens for movies and episodes. A provider on a one-stream plan keeps counting a connection for a
 * moment after it closes. A seek (an MKV's Cues at the end of the file, a resume, the viewer's own seek) or a reconnect
 * closes the connection and opens a fresh one at once, and the provider refused that one with a 4xx, which reached
 * the player as "in use on another device". Here a re-open (never the first open: a real refusal on a fresh start
 * still reaches the player at once) that gets a 4xx (not 404, 410 or 416) or a connection reset closes what it holds
 * and tries the same range again after [WAITS_MS], about 10 s in all. It never holds two connections: an open while
 * one is still open closes that one first. Log lines carry the HTTP status only (no URL, login or token).
 */
@UnstableApi
class QuietReopenDataSource(private val inner: DataSource, private val sleep: (Long) -> Unit = { Thread.sleep(it) }) : DataSource {
    private var opens = 0
    private var isOpen = false

    override fun addTransferListener(transferListener: TransferListener) = inner.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        if (isOpen) closeInner()
        val first = opens++ == 0
        var attempt = 0
        while (true) {
            try {
                val n = inner.open(dataSpec)
                isOpen = true
                if (attempt > 0) runCatching { android.util.Log.i(TAG, "Re-open worked after $attempt quiet retries") }
                return n
            } catch (e: IOException) {
                closeInner() // the provider must see this one gone before the next try
                val code = statusOf(e)
                if (first || attempt >= WAITS_MS.size || !(if (code != null) retryable(code) else isReset(e))) throw e
                val wait = WAITS_MS[attempt++]
                runCatching { android.util.Log.i(TAG, "Re-open refused (${code?.let { "HTTP $it" } ?: "connection reset"}), quiet retry $attempt in $wait ms") }
                try { sleep(wait) } catch (ie: InterruptedException) { Thread.currentThread().interrupt(); throw InterruptedIOException("cancelled") }
            }
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = inner.read(buffer, offset, length)
    override fun getUri(): Uri? = inner.uri
    override fun getResponseHeaders(): Map<String, List<String>> = inner.responseHeaders
    override fun close() = closeInner()

    private fun closeInner() { isOpen = false; try { inner.close() } catch (_: IOException) { } }

    class Factory(private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = QuietReopenDataSource(upstream.createDataSource())
    }

    companion object {
        const val TAG = "CatsEye"
        val WAITS_MS = listOf(500L, 1_000L, 2_000L, 3_000L, 4_000L)

        /** Limit-style refusals. 404 and 410 (gone) and 416 (bad range) are real answers and are never retried. */
        fun retryable(code: Int) = code in 400..499 && code != 404 && code != 410 && code != 416

        fun statusOf(e: Throwable): Int? = generateSequence(e) { it.cause }.firstNotNullOfOrNull { (it as? HttpDataSource.InvalidResponseCodeException)?.responseCode }

        fun isReset(e: Throwable): Boolean = generateSequence(e) { it.cause }.any { it is java.net.SocketException && it.message?.contains("reset", ignoreCase = true) == true }
    }
}
