package me.proctor.shieldplayer.guide

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile

/** How XMLTV channel ids and epg_channel_id values are compared: trimmed, case-insensitive. */
object EpgKey {
    fun of(id: String?): String? = id?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
}

/** One channel's programmes as parallel primitive arrays (about 32 bytes per programme). */
class ProgList(capacity: Int = 16) {
    var size = 0
        private set
    var starts = LongArray(capacity); private set
    var stops = LongArray(capacity); private set
    var titles = IntArray(capacity); private set
    var descOff = LongArray(capacity); private set
    var descLen = IntArray(capacity); private set

    fun add(start: Long, stop: Long, title: Int, off: Long, len: Int) {
        if (size == starts.size) {
            val n = size * 2
            starts = starts.copyOf(n); stops = stops.copyOf(n); titles = titles.copyOf(n)
            descOff = descOff.copyOf(n); descLen = descLen.copyOf(n)
        }
        starts[size] = start; stops[size] = stop; titles[size] = title; descOff[size] = off; descLen[size] = len
        size++
    }

    /** Sorts by start, fills missing stops from the next start, trims overlaps, drops duplicates. */
    fun finish() {
        if (size == 0) return
        var sorted = true
        for (i in 1 until size) if (starts[i] < starts[i - 1]) { sorted = false; break }
        if (!sorted) {
            val order = (0 until size).sortedBy { starts[it] }
            starts = LongArray(size) { starts[order[it]] }.also { stops = LongArray(size) { i -> stops[order[i]] } }
            titles = IntArray(size) { titles[order[it]] }
            descOff = LongArray(size) { descOff[order[it]] }
            descLen = IntArray(size) { descLen[order[it]] }
        }
        var w = 0
        for (r in 0 until size) {
            if (w > 0 && starts[r] == starts[w - 1]) continue // same start twice: keep the first
            starts[w] = starts[r]; stops[w] = stops[r]; titles[w] = titles[r]; descOff[w] = descOff[r]; descLen[w] = descLen[r]
            w++
        }
        size = w
        for (i in 0 until size) {
            val next = if (i + 1 < size) starts[i + 1] else Long.MAX_VALUE
            if (stops[i] <= starts[i]) stops[i] = if (next != Long.MAX_VALUE) next else starts[i] + 1800
            if (stops[i] > next) stops[i] = next
        }
    }

    /** Index of the programme airing at [t], or -1. */
    fun indexAt(t: Long): Int {
        val i = lastStartAtOrBefore(t)
        return if (i >= 0 && t < stops[i]) i else -1
    }

    /** Index of the last programme starting at or before [t], or -1. */
    fun lastStartAtOrBefore(t: Long): Int {
        var lo = 0
        var hi = size - 1
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (starts[mid] <= t) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }

    /** First index whose programme ends after [t] (the one airing at t, or the next one). */
    fun firstEndingAfter(t: Long): Int {
        val i = lastStartAtOrBefore(t)
        if (i >= 0 && stops[i] > t) return i
        return if (i + 1 < size) i + 1 else size
    }

    internal fun loadFrom(n: Int, s: LongArray, e: LongArray, ti: IntArray, o: LongArray, l: IntArray) {
        size = n; starts = s; stops = e; titles = ti; descOff = o; descLen = l
    }
}

/** The whole guide in memory. Descriptions stay on disk and are read one at a time. */
class GuideData(
    val fetchedAt: Long,      // epoch ms
    val from: Long,           // epoch s, earliest kept programme time
    val to: Long,             // epoch s, latest kept programme time
    val titles: Array<String>,
    val channels: Map<String, ProgList>,
    val descFile: File?,
) {
    val programmeCount: Int get() = channels.values.sumOf { it.size }

    fun list(epgId: String?): ProgList? = EpgKey.of(epgId)?.let { channels[it] }

    fun title(list: ProgList, i: Int): String = titles[list.titles[i]]

    fun description(list: ProgList, i: Int): String? {
        val f = descFile ?: return null
        val len = list.descLen[i]
        if (len <= 0) return null
        return try {
            RandomAccessFile(f, "r").use { raf ->
                val bytes = ByteArray(len)
                raf.seek(list.descOff[i])
                raf.readFully(bytes)
                String(bytes, Charsets.UTF_8)
            }
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * Collects programmes while the XMLTV streams in. Only [wanted] channels and the [from]..[to] window
 * are kept; descriptions go straight to [descOut] so they never pile up in memory.
 */
class GuideBuilder(
    private val wanted: Set<String>?,
    private val from: Long,
    private val to: Long,
    private val descOut: OutputStream?,
) : XmltvSink {
    private val titleIndex = HashMap<String, Int>()
    private val titleList = ArrayList<String>()
    private val lists = HashMap<String, ProgList>()
    private var descPos = 0L
    var kept = 0
        private set

    override fun programme(channel: String, start: Long, stop: Long, title: String, desc: String?) {
        val key = EpgKey.of(channel) ?: return
        if (wanted != null && key !in wanted) return
        if (start >= to) return
        if (stop in 1..from) return
        val t = titleIndex.getOrPut(title) { titleList.add(title); titleList.size - 1 }
        var off = 0L
        var len = 0
        if (!desc.isNullOrEmpty() && descOut != null) {
            val bytes = desc.toByteArray(Charsets.UTF_8)
            descOut.write(bytes)
            off = descPos
            len = bytes.size
            descPos += len
        }
        lists.getOrPut(key) { ProgList() }.add(start, stop, t, off, len)
        kept++
    }

    fun build(fetchedAtMs: Long, descFile: File?): GuideData {
        lists.values.forEach { it.finish() }
        return GuideData(fetchedAtMs, from, to, titleList.toTypedArray(), lists, descFile)
    }
}

/** Disk cache: guide.idx (titles + programme arrays) and guide.desc (description bytes). */
object GuideCache {
    const val MAX_AGE_MS = 12L * 3600 * 1000
    const val MIN_AHEAD_S = 6L * 3600
    private const val MAGIC = 0x53504731 // "SPG1"

    /** Stale if older than 12 h, from the future (clock change), or covering less than 6 h ahead. */
    fun isStale(data: GuideData?, nowMs: Long): Boolean {
        if (data == null) return true
        if (nowMs - data.fetchedAt > MAX_AGE_MS) return true
        if (data.fetchedAt - nowMs > 3600_000) return true
        return data.to < nowMs / 1000 + MIN_AHEAD_S
    }

    fun idxFile(dir: File) = File(dir, "guide.idx")
    fun descFile(dir: File) = File(dir, "guide.desc")

    fun write(dir: File, data: GuideData) {
        dir.mkdirs()
        val tmp = File(dir, "guide.idx.tmp")
        DataOutputStream(BufferedOutputStream(tmp.outputStream(), 64 * 1024)).use { out ->
            out.writeInt(MAGIC)
            out.writeLong(data.fetchedAt)
            out.writeLong(data.from)
            out.writeLong(data.to)
            out.writeInt(data.titles.size)
            data.titles.forEach { out.writeUTF(if (it.length > 2000) it.substring(0, 2000) else it) }
            out.writeInt(data.channels.size)
            for ((id, l) in data.channels) {
                out.writeUTF(id)
                out.writeInt(l.size)
                for (i in 0 until l.size) {
                    out.writeLong(l.starts[i]); out.writeLong(l.stops[i]); out.writeInt(l.titles[i])
                    out.writeLong(l.descOff[i]); out.writeInt(l.descLen[i])
                }
            }
        }
        val idx = idxFile(dir)
        idx.delete()
        if (!tmp.renameTo(idx)) throw java.io.IOException("cache rename failed")
    }

    fun read(dir: File): GuideData? {
        val idx = idxFile(dir)
        if (!idx.exists()) return null
        return try {
            DataInputStream(BufferedInputStream(idx.inputStream(), 64 * 1024)).use { inp ->
                if (inp.readInt() != MAGIC) return null
                val fetched = inp.readLong()
                val from = inp.readLong()
                val to = inp.readLong()
                val titles = Array(inp.readInt()) { inp.readUTF() }
                val nCh = inp.readInt()
                val map = HashMap<String, ProgList>(nCh * 2)
                repeat(nCh) {
                    val id = inp.readUTF()
                    val n = inp.readInt()
                    val s = LongArray(n); val e = LongArray(n); val ti = IntArray(n); val o = LongArray(n); val l = IntArray(n)
                    for (i in 0 until n) { s[i] = inp.readLong(); e[i] = inp.readLong(); ti[i] = inp.readInt(); o[i] = inp.readLong(); l[i] = inp.readInt() }
                    map[id] = ProgList(0).also { it.loadFrom(n, s, e, ti, o, l) }
                }
                val desc = descFile(dir).takeIf { it.exists() }
                GuideData(fetched, from, to, titles, map, desc)
            }
        } catch (e: Exception) {
            null
        }
    }
}
