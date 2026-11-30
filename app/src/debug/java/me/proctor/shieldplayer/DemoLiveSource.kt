package me.proctor.shieldplayer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

/**
 * Debug only. The demo "live" channel is a 6-second clip (res/raw/demo_ts.ts). Read as a live source for pause
 * live TV, it arrived in one burst and then ended; the recorder counted every end as a drop, gave up after six
 * (about a minute later), and every byte of a burst shared one second of wall clock. So a 2-minute pause lost its
 * place and then showed "Reconnecting" (release check, 1.12 notes, 66 and 67). This plays the clip the way a live
 * channel arrives: looped, never ending, at the clip's own bitrate.
 */
@UnstableApi
class DemoLiveSource(
    private val inner: DataSource,
    private val bytesPerSecond: Long,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    /** Opens the clip (from the start) again; replaced in tests, where android.net.Uri is a stub. */
    private val openInner: (DataSource, DataSpec?) -> Unit = { d, s -> d.open(s!!) },
) : DataSource {
    private var spec: DataSpec? = null
    private var startedAt = 0L
    private var delivered = 0L

    override fun addTransferListener(transferListener: TransferListener) = inner.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long = start(dataSpec.buildUpon().setPosition(0).setLength(C.LENGTH_UNSET.toLong()).build())

    internal fun start(dataSpec: DataSpec?): Long {
        spec = dataSpec
        openInner(inner, spec)
        startedAt = clock(); delivered = 0
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        // No faster than real time (a little head start so the player can begin at once).
        val allowed = HEAD_START + (clock() - startedAt) * bytesPerSecond / 1000 - delivered
        if (allowed <= 0) { sleep(PACE_MS); return 0 }
        var n = inner.read(buffer, offset, minOf(length.toLong(), allowed).toInt())
        if (n == C.RESULT_END_OF_INPUT) { // the clip ended: start it again, as a live channel would carry on
            inner.close(); openInner(inner, spec)
            n = inner.read(buffer, offset, minOf(length.toLong(), allowed).toInt())
            if (n == C.RESULT_END_OF_INPUT) return n
        }
        if (n > 0) delivered += n
        return n
    }

    override fun getUri(): Uri? = inner.uri
    override fun close() = inner.close()

    companion object {
        const val HEAD_START = 64L * 1024
        const val PACE_MS = 50L
        /** demo_ts.ts: 119,004 bytes, 6.02 s (ffprobe). */
        const val DEMO_TS_BYTES_PER_SECOND = 119_004L * 1000 / 6_021

        /** The recorder's upstream for [uri]: the bundled demo clip is paced and looped; anything else is unchanged. */
        fun factory(upstream: DataSource.Factory, uri: Uri): DataSource.Factory =
            if (uri.scheme == "android.resource") DataSource.Factory { DemoLiveSource(upstream.createDataSource(), DEMO_TS_BYTES_PER_SECOND) } else upstream
    }
}
