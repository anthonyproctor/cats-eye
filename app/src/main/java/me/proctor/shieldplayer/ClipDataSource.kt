package me.proctor.shieldplayer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import me.proctor.shieldplayer.game.GameDetailParse
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * 1.41 (review H2): the highlight player's only way out. GET over https to ESPN's two clip hosts
 * ([GameDetailParse.clipUrl]); redirects are followed by hand, at most [MAX_HOPS], and every hop is checked before it's
 * requested, so a redirect can't send the TV anywhere else. Range requests for seeking; nothing is cached or kept.
 */
@UnstableApi
class ClipDataSource : BaseDataSource(true) {
    class Factory : DataSource.Factory { override fun createDataSource(): DataSource = ClipDataSource() }

    companion object {
        const val MAX_HOPS = 3

        /** The next URL for a redirect's Location (relative ones resolve against [from]), or null when it's refused. */
        fun hop(from: String, location: String?): String? {
            val next = location?.let { runCatching { URI(from).resolve(it.trim()).toString() }.getOrNull() } ?: return null
            return next.takeIf { GameDetailParse.clipUrl(it) }
        }
    }

    private var conn: HttpURLConnection? = null
    private var input: InputStream? = null
    private var uri: Uri? = null
    private var remaining = C.LENGTH_UNSET.toLong()
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        var url = dataSpec.uri.toString()
        if (!GameDetailParse.clipUrl(url)) throw IOException("not a highlight host")
        var c: HttpURLConnection
        var hops = 0
        while (true) {
            c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 10_000; c.readTimeout = 15_000
            AppAgent.on(c)
            if (dataSpec.position > 0 || dataSpec.length != C.LENGTH_UNSET.toLong()) {
                val end = if (dataSpec.length != C.LENGTH_UNSET.toLong()) (dataSpec.position + dataSpec.length - 1).toString() else ""
                c.setRequestProperty("Range", "bytes=${dataSpec.position}-$end")
            }
            val code = c.responseCode
            if (code in 300..399) {
                val next = hop(url, c.getHeaderField("Location"))
                c.discardBody(); c.disconnect()
                if (next == null || ++hops > MAX_HOPS) throw IOException("highlight redirect refused")
                url = next; continue
            }
            if (code != 200 && code != 206) { c.discardBody(); c.disconnect(); throw IOException("highlight answer $code") }
            break
        }
        conn = c
        uri = Uri.parse(url)
        val stream = c.inputStream
        input = stream
        // A server that ignored the range: skip to the position.
        if (c.responseCode == 200 && dataSpec.position > 0) {
            var left = dataSpec.position
            while (left > 0) { val n = stream.skip(left); if (n <= 0) throw IOException("short highlight body"); left -= n }
        }
        val len = c.contentLengthLong
        remaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            len < 0 -> C.LENGTH_UNSET.toLong()
            c.responseCode == 200 -> len - dataSpec.position
            else -> len
        }
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val want = if (remaining == C.LENGTH_UNSET.toLong()) length else minOf(length.toLong(), remaining).toInt()
        val n = input?.read(buffer, offset, want) ?: return C.RESULT_END_OF_INPUT
        if (n < 0) return C.RESULT_END_OF_INPUT
        if (remaining != C.LENGTH_UNSET.toLong()) remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        try { input?.close() } catch (_: IOException) { } finally {
            input = null
            conn?.disconnect(); conn = null
            uri = null
            if (opened) { opened = false; transferEnded() }
        }
    }
}
