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
    /** 1.14: the programme's first XMLTV <category>, as an index into the same string pool as titles (-1 = none). */
    var cats = IntArray(capacity); private set

    fun add(start: Long, stop: Long, title: Int, off: Long, len: Int, cat: Int = -1) {
        if (size == starts.size) {
            val n = maxOf(1, size * 2)
            starts = starts.copyOf(n); stops = stops.copyOf(n); titles = titles.copyOf(n)
            descOff = descOff.copyOf(n); descLen = descLen.copyOf(n); cats = cats.copyOf(n)
        }
        starts[size] = start; stops[size] = stop; titles[size] = title; descOff[size] = off; descLen[size] = len; cats[size] = cat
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
            cats = IntArray(size) { cats[order[it]] }
        }
        var w = 0
        for (r in 0 until size) {
            if (w > 0 && starts[r] == starts[w - 1]) continue // same start twice: keep the first
            starts[w] = starts[r]; stops[w] = stops[r]; titles[w] = titles[r]; descOff[w] = descOff[r]; descLen[w] = descLen[r]; cats[w] = cats[r]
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

    internal fun loadFrom(n: Int, s: LongArray, e: LongArray, ti: IntArray, o: LongArray, l: IntArray, c: IntArray = IntArray(n) { -1 }) {
        size = n; starts = s; stops = e; titles = ti; descOff = o; descLen = l; cats = c
    }
}

/** The whole guide in memory. Descriptions stay on disk and are read one at a time. */
class GuideData(
    val fetchedAt: Long,      // epoch ms
    val from: Long,           // epoch s, earliest kept programme time
    val to: Long,             // epoch s, where the kept window ends (not where the provider's listings do: [runsOut])
    val titles: Array<String>,
    val channels: Map<String, ProgList>,
    val descFile: File?,
) {
    val programmeCount: Int get() = channels.values.sumOf { it.size }

    /** 1.49.2: when half of the channels have nothing left to show (epoch s): many providers send a day, not three. 0 for an empty guide. */
    val runsOut: Long by lazy { channels.values.filter { it.size > 0 }.map { it.stops[it.size - 1] }.sorted().let { if (it.isEmpty()) 0L else it[it.size / 2] } }
    /** When the last channel has nothing left to show; 0 for an empty guide. */
    val ends: Long by lazy { channels.values.maxOfOrNull { if (it.size > 0) it.stops[it.size - 1] else 0L } ?: 0L }

    fun list(epgId: String?): ProgList? = EpgKey.of(epgId)?.let { channels[it] }

    fun title(list: ProgList, i: Int): String = titles[list.titles[i]]

    /** The programme's XMLTV category (1.14), or null. */
    fun category(list: ProgList, i: Int): String? = list.cats.getOrNull(i)?.takeIf { it in titles.indices }?.let { titles[it] }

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
    /** A cap was hit (threat-1.12 M3): what was parsed is kept, and Settings says "Guide trimmed". */
    var trimmed = false
        private set
    // 1.19: the size class's caps (spec "storage on small devices"): 400,000 programmes and 64 MB of descriptions on
    // the Shield, 150,000 and 16 MB on a small device. Never above the 1.12 caps.
    private val maxTotal = minOf(MAX_TOTAL, me.proctor.shieldplayer.StorageGuard.caps.guideProgrammes)
    private val maxDesc = minOf(MAX_DESC_BYTES, me.proctor.shieldplayer.StorageGuard.caps.guideDescBytes)

    override fun programme(channel: String, start: Long, stop: Long, title: String, desc: String?) = programme(channel, start, stop, title, desc, null)

    override fun programme(channel: String, start: Long, stop: Long, title: String, desc: String?, category: String?) {
        val key = EpgKey.of(channel) ?: return
        if (wanted != null && key !in wanted) return
        if (start >= to || start < from - 24 * 3600) return
        if (stop in 1..from) return
        if (stop > 0 && (stop - start > Xmltv.MAX_PROGRAMME_S || stop < start)) return
        if (kept >= maxTotal || (lists[key]?.size ?: 0) >= MAX_PER_CHANNEL) { trimmed = true; return }
        val t = titleIndex.getOrPut(title) { titleList.add(title); titleList.size - 1 }
        val c = category?.takeIf { it.isNotEmpty() }?.let { k -> titleIndex.getOrPut(k) { titleList.add(k); titleList.size - 1 } } ?: -1
        var off = 0L
        var len = 0
        if (!desc.isNullOrEmpty() && descOut != null) {
            val bytes = desc.toByteArray(Charsets.UTF_8)
            if (descPos + bytes.size > maxDesc) { trimmed = true; lists.getOrPut(key) { ProgList() }.add(start, stop, t, 0, 0, c); kept++; return }
            descOut.write(bytes)
            off = descPos
            len = bytes.size
            descPos += len
        }
        lists.getOrPut(key) { ProgList() }.add(start, stop, t, off, len, c)
        kept++
    }

    fun build(fetchedAtMs: Long, descFile: File?): GuideData {
        lists.values.forEach { it.finish() }
        return GuideData(fetchedAtMs, from, to, titleList.toTypedArray(), lists, descFile)
    }

    companion object {
        const val MAX_PER_CHANNEL = 2_000
        const val MAX_TOTAL = 400_000
        const val MAX_DESC_BYTES = 64L shl 20
    }
}

/** Disk cache: guide.idx (titles + programme arrays) and guide.desc (description bytes). */
object GuideCache {
    const val MAX_AGE_MS = 12L * 3600 * 1000
    const val MIN_AHEAD_S = 6L * 3600
    private const val MAGIC = 0x53504733 // "SPG3": SPG2 plus a category per programme (1.14); an older index is re-fetched

    /** Stale if older than 12 h, from the future (clock change), or covering less than 6 h ahead. */
    fun isStale(data: GuideData?, nowMs: Long): Boolean {
        if (data == null) return true
        if (nowMs - data.fetchedAt > MAX_AGE_MS) return true
        if (data.fetchedAt - nowMs > 3600_000) return true
        return data.to < nowMs / 1000 + MIN_AHEAD_S
    }

    /** What's playing: a [TITLE] is a movie, an episode or a replay. */
    enum class Playing { NOTHING, LIVE, TITLE }

    /** With less than this left, a refresh doesn't wait for the viewer to leave a live channel. */
    const val URGENT_S = 2L * 3600
    /** A provider that never sends 6 h ahead is stale as it lands: not asked again by itself sooner than this. */
    const val MIN_GAP_MS = 2L * 3600 * 1000
    const val LIVE_GAP_MS = 6L * 3600 * 1000
    fun urgent(data: GuideData?, nowMs: Long) = data == null || minOf(data.to, data.runsOut) < nowMs / 1000 + URGENT_S

    /**
     * 1.49.2: refresh now, with nobody asking? Never while a movie or an episode plays (its end asks again). While a channel does, only when the guide
     * is about to run out, and only if it had more than that when it came: from a provider that never sends more, a download every
     * two hours would run beside the channel all day. 1.50: or once the last one is [LIVE_GAP_MS] old. Listings that end at midnight,
     * fetched again at 10 PM, had two hours left; with the channel left on all night there was no guide in the morning.
     */
    fun isDue(data: GuideData?, nowMs: Long, playing: Playing): Boolean =
        (isStale(data, nowMs) || data!!.runsOut < nowMs / 1000 + MIN_AHEAD_S) && (data == null || nowMs - data.fetchedAt !in 0 until MIN_GAP_MS) && when (playing) {
                Playing.NOTHING -> true; Playing.TITLE -> false
                Playing.LIVE -> data != null && urgent(data, nowMs) && (minOf(data.to, data.runsOut) > data.fetchedAt / 1000 + URGENT_S || nowMs - data.fetchedAt >= LIVE_GAP_MS)
            }

    fun idxFile(dir: File) = File(dir, "guide.idx")

    /**
     * A fresh description file for the next write (threat-1.12 M8). The old one stays until the new index (which
     * names this file) has replaced the old index in one rename, so a crash at any step leaves a matching pair.
     */
    fun descFile(dir: File) = File(dir, "guide.${System.nanoTime().toString(36)}.desc")

    fun write(dir: File, data: GuideData) {
        dir.mkdirs()
        val tmp = File(dir, "guide.idx.tmp")
        DataOutputStream(BufferedOutputStream(tmp.outputStream(), 64 * 1024)).use { out ->
            out.writeInt(MAGIC)
            out.writeUTF(data.descFile?.name ?: "")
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
                    out.writeLong(l.descOff[i]); out.writeInt(l.descLen[i]); out.writeInt(l.cats[i])
                }
            }
        }
        val idx = idxFile(dir)
        // rename over the old index is atomic on Linux; only then do older description files go.
        if (!tmp.renameTo(idx)) { tmp.delete(); throw java.io.IOException("cache rename failed") }
        val keep = data.descFile?.name
        dir.listFiles()?.forEach { f -> if (f.name.endsWith(".desc") && f.name != keep || f.name.endsWith(".desc.tmp")) f.delete() }
    }

    fun read(dir: File): GuideData? {
        val idx = idxFile(dir)
        if (!idx.exists()) return null
        return try {
            DataInputStream(BufferedInputStream(idx.inputStream(), 64 * 1024)).use { inp ->
                if (inp.readInt() != MAGIC) return null
                val descName = inp.readUTF()
                val fetched = inp.readLong()
                val from = inp.readLong()
                val to = inp.readLong()
                val titles = Array(inp.readInt()) { inp.readUTF() }
                val nCh = inp.readInt()
                val map = HashMap<String, ProgList>(nCh * 2)
                repeat(nCh) {
                    val id = inp.readUTF()
                    val n = inp.readInt()
                    val s = LongArray(n); val e = LongArray(n); val ti = IntArray(n); val o = LongArray(n); val l = IntArray(n); val c = IntArray(n)
                    for (i in 0 until n) { s[i] = inp.readLong(); e[i] = inp.readLong(); ti[i] = inp.readInt(); o[i] = inp.readLong(); l[i] = inp.readInt(); c[i] = inp.readInt() }
                    map[id] = ProgList(0).also { it.loadFrom(n, s, e, ti, o, l, c) }
                }
                val desc = descName.takeIf { it.isNotEmpty() && !it.contains('/') }?.let { File(dir, it) }?.takeIf { it.exists() }
                GuideData(fetched, from, to, titles, map, desc)
            }
        } catch (e: Exception) {
            null
        }
    }
}
