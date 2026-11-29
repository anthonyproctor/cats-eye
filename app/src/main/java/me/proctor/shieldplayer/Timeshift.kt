package me.proctor.shieldplayer

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.withLock

/**
 * Pause and rewind for live TV (1.12). While a channel plays, one connection pulls the stream into a local
 * buffer and the player reads from that buffer, so pausing never holds a provider connection open and rewinding
 * never opens a second one. The buffer is a ring of files with a hard byte cap: when a write would pass the cap,
 * the oldest file is deleted. Everything is thrown away when the channel changes or the player closes.
 */
class TimeshiftBuffer(
    private val dir: File,
    capBytes: Long,
    private val chunkBytes: Int = 4 shl 20,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val capBytes: Long = capBytes.coerceAtLeast(chunkBytes * 2L)

    private class Chunk(val start: Long, val file: File, val raf: RandomAccessFile) { var length = 0L }

    private val lock = java.util.concurrent.locks.ReentrantLock()
    private val cond = lock.newCondition()
    private val chunks = ArrayDeque<Chunk>()
    private var writeHead = 0L
    private var nextFile = 0
    private var closed = false
    private var failure: IOException? = null
    /** (wall clock ms, byte position) about once a second, oldest first. */
    private val marks = ArrayDeque<LongArray>()

    init { dir.mkdirs() }

    /** First byte still on disk. */
    val start: Long get() = lock.withLock { chunks.firstOrNull()?.start ?: writeHead }
    /** One past the last byte written. */
    val end: Long get() = lock.withLock { writeHead }
    val bytesOnDisk: Long get() = lock.withLock { chunks.sumOf { it.length } }
    val fileCount: Int get() = lock.withLock { chunks.size }
    val isClosed: Boolean get() = lock.withLock { closed }

    fun append(b: ByteArray, off: Int, len: Int) {
        var o = off
        var n = len
        lock.withLock {
            if (closed) return
            while (n > 0) {
                var c = chunks.lastOrNull()
                if (c == null || c.length >= chunkBytes) c = newChunk()
                val k = minOf((chunkBytes - c.length).toInt(), n)
                c.raf.seek(c.length)
                c.raf.write(b, o, k)
                c.length += k; writeHead += k; o += k; n -= k
                evict()
            }
            val now = clock()
            if (marks.isEmpty() || now - marks.last()[0] >= 1000) marks.addLast(longArrayOf(now, writeHead))
            cond.signalAll()
        }
    }

    /** After a reconnect: pad to a 188-byte boundary so MPEG-TS packets line up again. */
    fun alignToPacket() {
        val pad = ((PACKET - writeHead % PACKET) % PACKET).toInt()
        if (pad > 0) append(ByteArray(pad) { 0xFF.toByte() }, 0, pad)
    }

    private fun newChunk(): Chunk {
        val f = File(dir, "ts-${nextFile++}.bin")
        return Chunk(writeHead, f, RandomAccessFile(f, "rw")).also { chunks.addLast(it) }
    }

    private fun evict() {
        while (chunks.size > 1 && chunks.sumOf { it.length } > capBytes) {
            val old = chunks.removeFirst()
            runCatching { old.raf.close() }
            old.file.delete()
            val s = chunks.first().start
            while (marks.size > 1 && marks[1][1] <= s) marks.removeFirst()
        }
    }

    /**
     * Reads up to [len] bytes at absolute [pos]. Returns the count, 0 when [pos] is at the live edge (wait and try
     * again), or -1 when the buffer is closed. Throws [Evicted] when [pos] has already been deleted.
     */
    fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int = lock.withLock {
        if (closed) return -1
        val first = chunks.firstOrNull() ?: return if (failure != null) throw failure!! else 0
        if (pos < first.start) throw Evicted()
        if (pos >= writeHead) { failure?.let { throw it }; return 0 }
        val c = chunks.last { it.start <= pos }
        val within = pos - c.start
        val k = minOf(len.toLong(), c.length - within).toInt()
        c.raf.seek(within)
        c.raf.readFully(buf, off, k)
        k
    }

    /** Waits until there is data at [pos], the buffer closes or fails, or [timeoutMs] passes. */
    fun await(pos: Long, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        lock.withLock {
            while (pos >= writeHead && !closed && failure == null) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) return false
                cond.await(left, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            return true
        }
    }

    /** The recorder gave up: readers at the live edge get [e] (it carries the real cause, for the error message). */
    fun fail(e: IOException) = lock.withLock { failure = e; cond.signalAll() }
    val failed: IOException? get() = lock.withLock { failure }

    /** Wall clock time a byte was received (to the second), or null before anything arrived. */
    fun timeAt(pos: Long): Long? = lock.withLock {
        if (marks.isEmpty()) return null
        var best = marks.first()
        for (m in marks) if (m[1] <= pos) best = m else break
        best[0]
    }

    /** The packet-aligned byte position received at (or just before) [wallMs], never before [start]. */
    fun posAt(wallMs: Long): Long = lock.withLock {
        val s = chunks.firstOrNull()?.start ?: writeHead
        var best = s
        for (m in marks) if (m[0] <= wallMs) best = m[1] else break
        val p = maxOf(best, s)
        val aligned = p - p % PACKET
        if (aligned < s) aligned + PACKET else aligned
    }

    /** Oldest wall clock time still in the buffer. */
    val oldestTime: Long? get() = lock.withLock { marks.firstOrNull { it[1] >= (chunks.firstOrNull()?.start ?: 0) }?.get(0) ?: marks.firstOrNull()?.get(0) }

    fun close() {
        lock.withLock {
            if (closed) return
            closed = true
            chunks.forEach { runCatching { it.raf.close() }; it.file.delete() }
            chunks.clear()
            marks.clear()
            cond.signalAll()
        }
        dir.delete()
    }

    class Evicted : IOException("timeshift position no longer buffered")

    companion object { const val PACKET = 188L }
}

/**
 * When the timeshift recorder reconnects (H5, final-1.13). Every drop counts, a clean end of stream included: live
 * streams aren't meant to end, and one that does (a provider answering 200 with a short body, or the demo clip read
 * at disk speed) used to be reopened at once, in a tight loop, filling the buffer cap in seconds.
 * Waits are 1, 2, 4, 8, 16, then 30 s; [maxTries] reconnects in a row without a healthy minute between them, or
 * [totalCap] in one session, and it gives up (the player then plays the channel directly).
 */
class RecorderBackoff(private val maxTries: Int = MAX_TRIES, private val totalCap: Int = TOTAL_CAP) {
    var tries = 0; private set
    var total = 0; private set

    /**
     * A connection ended after [connectedMs]. Returns how long to wait before reconnecting, or null to give up.
     * A stream that never sent a byte gives up at once, so the player can show its usual message (or try HLS).
     */
    fun onDrop(everGotData: Boolean, connectedMs: Long): Long? {
        if (!everGotData) return null
        if (connectedMs >= HEALTHY_MS) tries = 0
        if (tries >= maxTries || total >= totalCap) return null
        val wait = minOf(1_000L shl tries.coerceAtMost(5), MAX_WAIT_MS)
        tries++; total++
        return wait
    }

    companion object {
        const val MAX_TRIES = 6
        const val TOTAL_CAP = 30
        const val HEALTHY_MS = 60_000L
        const val MAX_WAIT_MS = 30_000L
    }
}

/**
 * Pulls one live stream into a [TimeshiftBuffer] on its own thread. Every drop, end of stream included, reconnects
 * after a growing wait ([RecorderBackoff]) and stops at its limit; the buffer then fails, and the player drops back
 * to direct play. Never logs the address.
 */
@OptIn(UnstableApi::class)
class TimeshiftRecorder internal constructor(
    private val create: () -> DataSource,
    private val open: (DataSource) -> Unit,
    private val buffer: TimeshiftBuffer,
    private val backoff: RecorderBackoff = RecorderBackoff(),
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    constructor(upstream: DataSource.Factory, uri: Uri, buffer: TimeshiftBuffer) :
        this(create = { upstream.createDataSource() }, open = { it.open(DataSpec(uri)) }, buffer = buffer)

    @Volatile private var running = true
    @Volatile private var current: DataSource? = null
    private val thread = Thread({ run() }, "timeshift-recorder").apply { isDaemon = true }

    fun start() = thread.start()

    /** Runs the loop on the calling thread (tests, with a fake source and a sleep that doesn't wait). */
    internal fun runForTest() = run()

    fun stop() {
        running = false
        runCatching { current?.close() }
        thread.interrupt()
    }

    private fun run() {
        val buf = ByteArray(64 * 1024)
        var everGotData = false
        while (running) {
            val ds = create()
            current = ds
            var connectedAt = clock()
            var cause: IOException
            try {
                open(ds)
                connectedAt = clock()
                if (everGotData) buffer.alignToPacket()
                while (running) {
                    val n = ds.read(buf, 0, buf.size)
                    if (n == C.RESULT_END_OF_INPUT) break
                    if (n > 0) { buffer.append(buf, 0, n); everGotData = true }
                }
                // End of input: live streams aren't meant to end. Count it like any other drop.
                cause = IOException("live stream ended")
            } catch (e: IOException) {
                cause = e
            } finally {
                runCatching { ds.close() }
                current = null
            }
            if (!running) break
            val wait = backoff.onDrop(everGotData, clock() - connectedAt)
            if (wait == null) { buffer.fail(cause); break }
            ErrorLog.add("timeshift", cause.javaClass.simpleName)
            try { sleep(wait) } catch (ie: InterruptedException) { break }
        }
    }
}

/** Live buffers by session, so a [TimeshiftDataSource] can find its buffer from the media item's address. */
object TimeshiftRegistry {
    private val buffers = ConcurrentHashMap<String, TimeshiftBuffer>()
    fun put(id: String, b: TimeshiftBuffer) { buffers[id] = b }
    fun get(id: String): TimeshiftBuffer? = buffers[id]
    fun remove(id: String) { buffers.remove(id) }

    const val SCHEME = "catseye-ts"
    fun uri(id: String, pos: Long): Uri = Uri.parse("$SCHEME://$id/$pos")
}

/** Reads a timeshift buffer from a start position. Unknown length; blocks at the live edge like a live stream. */
@OptIn(UnstableApi::class)
class TimeshiftDataSource : BaseDataSource(true) {
    private var buffer: TimeshiftBuffer? = null
    private var pos = 0L
    private var uri: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        val u = dataSpec.uri
        val b = TimeshiftRegistry.get(u.host ?: "") ?: throw IOException("timeshift session ended")
        val base = u.lastPathSegment?.toLongOrNull() ?: 0L
        transferInitializing(dataSpec)
        buffer = b; uri = u
        pos = base + dataSpec.position
        if (pos < b.start) throw TimeshiftBuffer.Evicted()
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val b = buffer ?: return C.RESULT_END_OF_INPUT
        while (true) {
            val n = b.read(pos, target, offset, length)
            if (n > 0) { pos += n; bytesTransferred(n); return n }
            if (n < 0) return C.RESULT_END_OF_INPUT
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            // At the live edge: wait for the recorder. A stream silent this long is treated as a drop.
            if (!b.await(pos, 20_000)) b.failed?.let { throw it } ?: throw java.net.SocketTimeoutException("no live data")
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        if (buffer != null) { buffer = null; transferEnded() }
        uri = null
    }

    /** Hands timeshift addresses to this source and everything else to [fallback]. */
    class Factory(private val fallback: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = Switch(fallback.createDataSource())
    }

    private class Switch(private val other: DataSource) : DataSource {
        private var active: DataSource? = null
        private val ts = TimeshiftDataSource()
        override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
            other.addTransferListener(transferListener); ts.addTransferListener(transferListener)
        }
        override fun open(dataSpec: DataSpec): Long {
            val d = if (dataSpec.uri.scheme == TimeshiftRegistry.SCHEME) ts else other
            active = d
            return d.open(dataSpec)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int) = active?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT
        override fun getUri(): Uri? = active?.uri
        override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders ?: emptyMap()
        override fun close() { try { active?.close() } finally { active = null } }
    }
}

/**
 * One channel's timeshift session as the live player uses it: where playback started in the buffer, and the
 * moves (pause, back, ahead, go live) expressed as "start reading at this byte".
 */
@OptIn(UnstableApi::class)
class TimeshiftSession(root: File, capBytes: Long, upstream: DataSource.Factory, uri: Uri, private val clock: () -> Long = System::currentTimeMillis) {
    val id = "s" + java.lang.Long.toHexString(System.nanoTime()) + java.lang.Long.toHexString((Math.random() * 1e12).toLong())
    val buffer = TimeshiftBuffer(File(root, id), capBytes, clock = clock)
    private val recorder = TimeshiftRecorder(upstream, uri, buffer)
    /** Byte where the current media item starts, and when that byte arrived. */
    var basePos = 0L; private set
    private var baseWall: Long? = null

    init { TimeshiftRegistry.put(id, buffer); recorder.start() }

    fun item(pos: Long): MediaItem {
        basePos = pos
        baseWall = buffer.timeAt(pos)
        return MediaItem.Builder().setUri(TimeshiftRegistry.uri(id, pos)).setMimeType(MimeTypes.VIDEO_MP2T).build()
    }

    /** How far behind live the picture is, given the player's position in the current item. */
    fun behindMs(playerPosMs: Long): Long {
        val w = baseWall ?: buffer.timeAt(basePos) ?: return 0
        baseWall = w
        return (clock() - (w + playerPosMs)).coerceAtLeast(0)
    }

    /** The byte to restart from to move by [deltaMs]; null means "go live". */
    fun target(playerPosMs: Long, deltaMs: Long): Long? {
        val now = clock()
        val want = now - behindMs(playerPosMs) + deltaMs
        if (want >= now - LIVE_SLACK_MS) return null
        val oldest = buffer.oldestTime ?: return null
        return buffer.posAt(maxOf(want, oldest + 1_000))
    }

    /** Where "live" is: a second or two back from the newest byte, so the player has something to start on. */
    fun livePos(): Long = buffer.posAt(clock() - 1_500)

    /** How much can be rewound right now. */
    fun availableMs(): Long = buffer.oldestTime?.let { (clock() - it).coerceAtLeast(0) } ?: 0

    /** True when the picture is about to fall out of the buffer (paused too long): restart at the oldest point. */
    fun nearlyEvicted(playerPosMs: Long): Boolean {
        val oldest = buffer.oldestTime ?: return false
        val shown = clock() - behindMs(playerPosMs)
        return shown - oldest < 5_000 && buffer.bytesOnDisk >= buffer.capBytes - (8L shl 20)
    }

    fun oldestPos(): Long = buffer.oldestTime?.let { buffer.posAt(it + 3_000) } ?: buffer.start

    fun close() {
        recorder.stop()
        TimeshiftRegistry.remove(id)
        buffer.close()
    }

    companion object {
        const val LIVE_SLACK_MS = 4_000L

        const val MIN_CAP = 64L shl 20

        /** The byte cap: the setting, but never more than a quarter of the free space. Null (no timeshift) under 64 MB. */
        fun capFor(settingMb: Int, usableBytes: Long): Long? = minOf(settingMb.toLong() shl 20, usableBytes / 4).takeIf { it >= MIN_CAP }

        /** Removes buffers left by a crash or a force stop. */
        fun clearAll(root: File) { root.listFiles()?.forEach { it.deleteRecursively() } }
    }
}
