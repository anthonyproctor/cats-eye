package me.proctor.shieldplayer

import me.proctor.shieldplayer.sync.Json

/**
 * 1.14 What's new: which sections (Live, Movies, Shows) and live channels this profile has seen. Diffed once per
 * catalog load, never on a timer. The seen sets are 64-bit hashes (8 bytes each), capped; the new list is capped
 * and expires after 7 days. Pure, so the rules are unit tested (WhatsNewTest).
 */
object WhatsNew {
    const val DAYS_MS = 7L * 24 * 3600 * 1000
    const val MAX_SEEN_SECTIONS = 5_000
    const val MAX_SEEN_CHANNELS = 60_000
    const val MAX_NEW = 400

    /** A new section ("sec", key "l:us| olympics") or channel ("ch", key = stream id). */
    data class Entry(val type: String, val key: String, val name: String, val section: String?, val at: Long)

    data class State(val baseline: Boolean, val sections: LongArray, val channels: LongArray, val entries: List<Entry>) {
        override fun equals(other: Any?) = other is State && baseline == other.baseline && sections.contentEquals(other.sections) &&
            channels.contentEquals(other.channels) && entries == other.entries
        override fun hashCode() = entries.hashCode()
    }

    val EMPTY = State(false, LongArray(0), LongArray(0), emptyList())

    /** FNV-1a 64: stable across runs and devices, no allocations beyond the string. */
    fun hash(s: String): Long {
        var h = -0x340d631b7bdddcdbL
        for (c in s) { h = h xor c.code.toLong(); h *= 0x100000001b3L }
        return h
    }

    data class Catalog(val sections: List<Pair<String, String>>, val channels: List<Triple<String, String, String>>) // (key, name); (id, name, section key)

    /** The sections and channels as this diff sees them. Custom groups (1.12) aren't the provider's, so they're left out. */
    fun catalogOf(lib: LibraryData): Catalog {
        val secs = ArrayList<Pair<String, String>>()
        lib.live.forEach { if (!ChannelEdits.isCustom(it.category.id)) secs += Lineup.sectionKey('l', it.category.name) to it.category.name }
        lib.movieCats.forEach { secs += Lineup.sectionKey('m', it.name) to it.name }
        lib.showCats.forEach { secs += Lineup.sectionKey('s', it.name) to it.name }
        val chans = ArrayList<Triple<String, String, String>>()
        lib.live.forEach { g -> if (!ChannelEdits.isCustom(g.category.id)) g.channels.forEach { chans += Triple(it.streamId, it.name, Lineup.sectionKey('l', g.category.name)) } }
        return Catalog(secs.distinctBy { it.first }, chans.distinctBy { it.first })
    }

    /**
     * One catalog load. The first ever (no baseline) records everything and badges nothing. After that, anything not
     * seen before becomes an entry dated [now]. Entries older than 7 days drop off. A channel that arrived with its
     * new section is listed under the section only (one Olympics section, not forty channel lines).
     */
    fun diff(prev: State, cat: Catalog, now: Long): State {
        val secHashes = cat.sections.asSequence().map { hash(it.first) }.take(MAX_SEEN_SECTIONS).toList().toLongArray().also { it.sort() }
        val chHashes = cat.channels.asSequence().map { hash(it.first) }.take(MAX_SEEN_CHANNELS).toList().toLongArray().also { it.sort() }
        if (!prev.baseline) return State(true, secHashes, chHashes, emptyList())
        val kept = prev.entries.filter { now - it.at in 0 until DAYS_MS }
        val known = kept.mapTo(HashSet()) { it.type + "|" + it.key }
        val fresh = ArrayList<Entry>()
        val newSections = HashSet<String>()
        // Past the caps, the extra ids aren't remembered, so they never count as new either (no badge storms).
        cat.sections.take(MAX_SEEN_SECTIONS).forEach { (k, n) ->
            if (java.util.Arrays.binarySearch(prev.sections, hash(k)) < 0) { newSections += k; if ("sec|$k" !in known) fresh += Entry("sec", k, n.take(120), null, now) }
        }
        cat.channels.take(MAX_SEEN_CHANNELS).forEach { (id, n, sec) ->
            if (sec !in newSections && java.util.Arrays.binarySearch(prev.channels, hash(id)) < 0 && "ch|$id" !in known)
                fresh += Entry("ch", id, n.take(120), sec, now)
        }
        // Keep what was seen before too, so a section that disappears for one refresh doesn't come back as "new".
        val secs = merge(secHashes, prev.sections, MAX_SEEN_SECTIONS)
        val chans = merge(chHashes, prev.channels, MAX_SEEN_CHANNELS)
        val entries = (fresh + kept).sortedByDescending { it.at }.take(MAX_NEW)
        return State(true, secs, chans, entries)
    }

    /** The current catalog's ids first, then older ones while there's room (the oldest leave first). */
    internal fun merge(current: LongArray, old: LongArray, cap: Int): LongArray {
        if (current.size >= cap) return current.copyOf(cap).also { it.sort() }
        val set = java.util.HashSet<Long>(current.size * 2)
        current.forEach { set += it }
        val extra = old.filter { it !in set }.take(cap - current.size)
        return (current.toList() + extra).toLongArray().also { it.sort() }
    }

    fun opened(s: State, type: String, key: String) = s.copy(entries = s.entries.filter { !(it.type == type && it.key == key) })

    /** What still badges: entries from the last 7 days whose section isn't hidden. */
    fun live(s: State, now: Long) = s.entries.filter { now - it.at in 0 until DAYS_MS }

    /**
     * 1.16.2 (review M7): what a profile may see in Recently added. Without the adult filter turned off (behind the
     * PIN), a new adult section and the channels in one are left out entirely, names and all, like everywhere else.
     */
    fun forViewer(entries: List<Entry>, showAdult: Boolean): List<Entry> = if (showAdult) entries else entries.filter { e ->
        val section = if (e.type == "sec") e.key.substringAfter(':') else e.section?.substringAfter(':')
        !me.proctor.shieldplayer.Catalog.isAdult(e.name.takeIf { e.type == "sec" } ?: "") && (section == null || !me.proctor.shieldplayer.Catalog.isAdult(section))
    }

    // ---- storage: entries as JSON, hash sets as packed longs

    fun entriesJson(s: State): String = Json.obj("base" to s.baseline, "e" to s.entries.map { mapOf("t" to it.type, "k" to it.key, "n" to it.name, "s" to it.section, "a" to it.at) })

    fun parseEntries(json: String?): Pair<Boolean, List<Entry>> {
        val m = Json.parseObj(json) ?: return false to emptyList()
        val e = (m["e"] as? List<*>)?.asSequence()?.take(MAX_NEW)?.mapNotNull { x ->
            val o = x as? Map<*, *> ?: return@mapNotNull null
            val t = Json.s(o, "t")?.takeIf { it == "sec" || it == "ch" } ?: return@mapNotNull null
            Entry(t, Json.s(o, "k")?.take(300) ?: return@mapNotNull null, Json.s(o, "n")?.take(120) ?: "", Json.s(o, "s")?.take(300), Json.l(o, "a") ?: 0L)
        }?.toList().orEmpty()
        return (m["base"] == true) to e
    }

    fun pack(a: LongArray): ByteArray = java.nio.ByteBuffer.allocate(a.size * 8).also { b -> a.forEach { b.putLong(it) } }.array()
    fun unpack(b: ByteArray?, cap: Int): LongArray {
        if (b == null) return LongArray(0)
        val n = minOf(b.size / 8, cap)
        val buf = java.nio.ByteBuffer.wrap(b)
        return LongArray(n) { buf.getLong() }.also { it.sort() }
    }
}

/** Where [WhatsNew.State] is kept: this device, per account and profile. Written only when it changed. */
object WhatsNewStore {
    private fun dir(ctx: android.content.Context) = java.io.File(ctx.filesDir, "whatsnew").also { it.mkdirs() }
    private fun name(key: String) = WhatsNew.hash(key).toULong().toString(16)

    fun load(ctx: android.content.Context, key: String): WhatsNew.State {
        val d = dir(ctx); val n = name(key)
        val (base, entries) = WhatsNew.parseEntries(runCatching { java.io.File(d, "$n.json").readText() }.getOrNull())
        if (!base) return WhatsNew.EMPTY
        val s = runCatching { java.io.File(d, "$n.sec").readBytes() }.getOrNull()
        val c = runCatching { java.io.File(d, "$n.ch").readBytes() }.getOrNull()
        return WhatsNew.State(true, WhatsNew.unpack(s, WhatsNew.MAX_SEEN_SECTIONS), WhatsNew.unpack(c, WhatsNew.MAX_SEEN_CHANNELS), entries)
    }

    fun save(ctx: android.content.Context, key: String, before: WhatsNew.State, s: WhatsNew.State) {
        if (before == s) return
        val d = dir(ctx); val n = name(key)
        fun write(f: String, bytes: ByteArray) { val tmp = java.io.File(d, "$f.tmp"); tmp.writeBytes(bytes); tmp.renameTo(java.io.File(d, f)) }
        if (!before.sections.contentEquals(s.sections)) write("$n.sec", WhatsNew.pack(s.sections))
        if (!before.channels.contentEquals(s.channels)) write("$n.ch", WhatsNew.pack(s.channels))
        write("$n.json", WhatsNew.entriesJson(s).toByteArray())
    }
}
