package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.Record
import java.io.File
import java.io.FileOutputStream

/**
 * 1.50: one small entry for each item the household's copy has seen (when, by whom, a short hash, whether it's a delete),
 * never the value. Also the episode marks, and what this TV still has to send. Keys are the copy's own (see [People]).
 *
 * An item is to be sent only when this TV's record beats the entry. Reading a file never makes anything to send, which is
 * what stops two TVs answering each other for ever.
 */
class CloudIndex {
    data class Entry(val t: Long, val o: String, val h: String, val dead: Boolean) {
        constructor(r: Record) : this(r.ts, r.origin, hash(r), r.deleted)
        fun beatenBy(r: Record) = r.ts > t || (r.ts == t && r.origin > o)
        fun same(r: Record) = r.ts == t && r.origin == o
    }
    /** One list of episodes as this TV knows it. [last]: as it stood in the store ([lastT] its time). [base]: as the hub last had it. */
    private class Episodes { val marks = LinkedHashMap<String, Mark>(); var last: Set<String> = emptySet(); var lastT = 0L; var base: Set<String> = emptySet(); val unsent = LinkedHashSet<String>(); val since = LinkedHashSet<String>(); val waits = LinkedHashMap<String, Shown>()
        /** A mark was made or learned that the other TVs may want to know: the list is written with its marks (see [render]). */
        var tell = false
        /** Pressed here while nobody knew the time ([waiting]: the list after the last of them). Stamped once it's known, also when two undid each other. */
        val pressed = LinkedHashMap<String, Boolean>(); var waiting: Set<String>? = null }
    /**
     * An episode shown as the hub's list has it ([on]), though the marks don't say so: that list, written at [t] by a TV
     * without Google, may be the later word or may just not know. A TV that saw it happen knows, and its mark is waited for.
     */
    private class Shown(val on: Boolean, val t: Long, val seen: Long)

    enum class Noted { NEW, SAME, LOSES }

    private val entries = LinkedHashMap<String, Entry>()
    private val outbox = LinkedHashSet<String>()
    /** Changed since the last full file. */
    private val since = LinkedHashSet<String>()
    private val lists = LinkedHashMap<String, Episodes>()
    private val unsaved = LinkedHashSet<String>()

    @Synchronized fun get(key: String): Entry? = entries[key]
    @Synchronized fun keys(): List<String> = entries.keys.toList()
    @Synchronized fun size() = entries.size
    @Synchronized fun markKeys(): List<String> = lists.keys.toList()
    @Synchronized fun marks(key: String): Map<String, Mark> = lists[key]?.marks?.toMap().orEmpty()
    @Synchronized fun waiting(): Int = outbox.size + lists.values.sumOf { it.unsent.size }
    @Synchronized fun sinceFull(): Int = since.size + lists.values.sumOf { it.since.size }

    /**
     * This TV's store holds [r] (already [CloudFiles.clean], under the copy's key). [mine]: this TV wrote it. When the hub
     * hands this TV's own item back with an earlier time, that time is the right one: the entry takes it, or a change made
     * in another room in between would lose to a moment that never was. Anybody else's item keeps the time it has.
     */
    @Synchronized fun noted(r: Record, mine: Boolean = false): Noted {
        val e = entries[r.key]
        val putRight = mine && e != null && e.o == r.origin && r.ts < e.t && e.h == hash(r)
        if (e == null || e.beatenBy(r) || putRight) {
            entries[r.key] = Entry(r); outbox += r.key; since += r.key; unsaved += r.key
            return Noted.NEW
        }
        return if (e.h == hash(r) || e.same(r)) Noted.SAME else Noted.LOSES
    }

    /** A file held [r]. Remembered, never sent on for that. */
    @Synchronized fun saw(r: Record) {
        val e = entries[r.key]
        if (e == null || e.beatenBy(r)) { entries[r.key] = Entry(r); outbox -= r.key; since -= r.key; unsaved += r.key }
    }

    // ---------------------------------------------------------------- episode marks

    private fun Episodes.set(key: String, code: String, on: Boolean, t: Long, news: Boolean = false) {
        val old = marks[code]
        val w = waits[code]
        if (w?.on == on) return // written again as it's shown: nobody pressed anything
        // Somebody's own press counts even when the marks say so already but the screen didn't.
        // No mark at all is as good as "not watched": writing a list without it is nobody's press either. At the hub it's
        // [news]: the episode was there, and somebody took it away.
        if (waits.remove(code) == null && (if (news) old?.on else old?.on ?: false) == on) return
        if (lastT != 0L || base.isNotEmpty() || old != null) tell = true // not the first look at an old list: its own time says it all
        marks[code] = Mark(if (old == null) t else maxOf(t, old.t + 1), on)
        unsent += code; since += code; unsaved += key
    }

    /** Somebody here changed the list to [codes], and its time isn't known yet: which episodes, for [listHere] later. */
    @Synchronized fun pressed(key: String, codes: Set<String>) {
        val l = lists.getOrPut(key) { Episodes() }
        val now = markable(codes); val was = l.waiting ?: l.last
        for (c in now - was) l.pressed[c] = true
        for (c in was - now) l.pressed[c] = false
        l.waiting = now; unsaved += key
    }

    /**
     * This TV's list [key] is now [codes], written at [t] by somebody here. What came or went since last time is stamped.
     * True when the store's list isn't what the marks say, and should be written again.
     */
    @Synchronized fun listHere(key: String, codes: Set<String>, t: Long): Boolean {
        val l = lists.getOrPut(key) { Episodes() }
        val now = markable(codes)
        for ((c, on) in l.pressed) if ((c in now) == on) {
            l.waits -= c; l.marks[c] = Mark(maxOf(t, (l.marks[c]?.t ?: 0) + 1), on); l.unsent += c; l.since += c; l.tell = true; unsaved += key
        }
        l.pressed.clear(); l.waiting = null
        for (c in now - l.last) l.set(key, c, true, t)
        // A store older than what's remembered (a crash before it was saved) takes nothing back.
        if (t >= l.lastT) for (c in l.last - now) l.set(key, c, false, t)
        if (l.last != now || l.lastT != t) unsaved += key
        l.last = now; l.lastT = t
        return wanted(key, codes) != codes || l.tell
    }

    /**
     * The hub's list [key] is [codes], written at [t]. [taken]: this TV's store has it now; if not, the hub was only asked,
     * before this TV's own changed list goes there. The hub keeps one whole list, the later one, so what others did has to
     * be in this TV's list first, or it's lost.
     *
     * Written by a TV on Google it brings its marks ([told]; [all] when that's every one it has), and nothing needs guessing.
     *
     * Written by any other TV, or before the marks were added, the list is all there is. What came or went since the hub's
     * last one is stamped with its time. Anything else in it is only what that TV went on with: an episode the hub never had
     * wasn't taken back, and one it had all along wasn't watched again. When this TV can't tell which came last (it hasn't
     * heard from the hub since that mark was made, [heard], or the hub may have had the mark by now), the list is shown and
     * the mark of a TV that was at home all along is waited for.
     *
     * True when the store's list should be written again.
     */
    @Synchronized fun listAtHub(key: String, codes: Set<String>, told: Map<String, Mark>, all: Boolean, t: Long, taken: Boolean, at: Long, heard: Long): Boolean {
        val l = lists.getOrPut(key) { Episodes() }
        val now = markable(codes)
        if (taken && now == l.last && t == l.lastT) return wanted(key, codes) != codes // nothing new
        for ((c, x) in told) {
            if (x.beats(l.marks[c])) { l.marks[c] = x; l.unsent += c; l.since += c }
            l.waits -= c
        }
        if (told.isNotEmpty()) {
            val oldest = told.values.minOf { it.t }
            for (c in now + l.last + l.marks.keys) if (c !in told) {
                val m = l.marks[c]; val there = c in now
                if (m == null) { if (there) l.waits[c] = Shown(true, t, at) else l.waits -= c }
                else if (m.on == there || all || m.t >= oldest) l.waits -= c // it would have said so
                else l.waits[c] = Shown(there, t, at)
            }
        } else {
            for ((c, m) in l.marks) if ((c in now) == (c in l.base) && m.on != (c in now)) { if (m.t < t) l.waits[c] = Shown(c in now, t, at) else l.waits -= c }
            for (c in (now - l.base) + (l.base - now)) {
                val m = l.marks[c]; val there = c in now
                l.waits -= c
                if (m != null && m.on != there && m.t > heard) l.waits[c] = Shown(there, t, at)
                // A list older than this TV's own mark says nothing about it: a hub restored from an old copy hands those out.
                else if (m == null || m.on == there || m.t <= t) l.set(key, c, there, t, news = true)
            }
        }
        l.base = now; unsaved += key
        if (taken) { l.last = now; l.lastT = t; l.pressed.clear(); l.waiting = null }
        return wanted(key, codes) != codes || l.tell
    }

    /**
     * What the store's list [key] should be instead of [have], which holds the marks [told]; null when it's right. A list
     * carries the marks of its episodes, the newest first and as many as fit in [max] characters ([there]: the store has a list at all), so another TV on Google
     * needn't guess at them, even when Google itself is out of reach. TVs without Google read the list and skip the rest.
     */
    @Synchronized fun render(key: String, have: Set<String>, told: Map<String, Mark>, haveT: Long, max: Int, there: Boolean): Rendered? {
        val l = lists[key] ?: return null
        val want = wanted(key, have)
        if (want == have && !l.tell) return null
        l.tell = false; unsaved += key
        if (want == have && l.marks.none { (c, m) -> m.beats(told[c]) }) return null
        if (want.isEmpty() && !there) return null // deleted, or never made: nothing to write about nothing
        // Following a show without knowing its episodes yet is a "seen" list that isn't there, which isn't the same as an empty one.
        if (want.isEmpty() && "/seen/" in key) return Rendered(null, changedAt(key, have), gone = true)
        val list = "\"codes\":" + Json.value(want.sorted())
        if (list.length + 2 > max) return Rendered(null, 0)
        val room = StringBuilder(); var n = 0
        for ((c, m) in l.marks.entries.sortedByDescending { it.value.t }) {
            val one = (if (n == 0) "" else ",") + Json.str(c) + ":[${m.t},${if (m.on) 1 else 0}]"
            if (list.length + room.length + one.length + 30 > max) break
            room.append(one); n++
        }
        val value = "{" + list + (if (n > 0) ",\"marks\":{$room}" + (if (n == l.marks.size) ",\"all\":1" else "") else "") + "}"
        return Rendered(value, if (want == have) haveT else changedAt(key, have))
    }
    /** [value] null: too long for a hub to take, or [gone], a list that's to be deleted. */
    class Rendered(val value: String?, val at: Long, val gone: Boolean = false)

    private fun markable(codes: Set<String>) = codes.filterTo(LinkedHashSet()) { CloudFiles.markable(it) }

    /**
     * What's been waited for since before [before] isn't coming: no TV that saw it is on Google. So the marks stand, and a
     * watched episode nobody has a mark for gets one. Lists to write again.
     */
    @Synchronized fun stopWaiting(before: Long): List<String> {
        val out = ArrayList<String>()
        for ((k, l) in lists) {
            val late = l.waits.filterValues { it.seen < before }
            if (late.isEmpty()) continue
            for ((c, s) in late) { l.waits -= c; if (s.on && c !in l.marks) l.set(k, c, true, s.t) }
            unsaved += k; out += k
        }
        return out
    }

    /** The hub has [codes]: it said so, or it took them from this TV. */
    @Synchronized fun hubHas(key: String, codes: Set<String>) { val l = lists[key] ?: return; if (l.base != codes) { l.base = codes; unsaved += key } }

    /**
     * The store lost what it had ([has]: what it still holds, in the copy's keys). An item that never got to the copy is forgotten, so what the copy has of it, older, is
     * taken; and no list is measured against what it held before, or everything not in it would count as taken back.
     */
    @Synchronized fun storeLost(has: Set<String>) {
        for (k in outbox.toList()) if (k !in has && entries[k]?.dead == false) { entries -= k; outbox -= k; since -= k; unsaved += k }
        for ((k, l) in lists) if (l.last.isNotEmpty()) { l.last = emptySet(); unsaved += k }
    }
    /** A list this TV was showing, by its last look. */
    @Synchronized fun showed(key: String): Boolean = lists[key]?.last?.isNotEmpty() == true

    /** Marks from a file. True when any was news. */
    @Synchronized fun sawMarks(key: String, m: Map<String, Mark>): Boolean {
        val news = m.filter { (c, x) -> x.beats(lists[key]?.marks?.get(c)) }
        if (news.isEmpty()) return false
        val l = lists.getOrPut(key) { Episodes() }
        for ((c, x) in news) {
            l.marks[c] = x; l.unsent -= c; l.since -= c
            l.waits[c]?.let { if (x.on == it.on || x.t > it.t) l.waits -= c }
        }
        l.tell = true
        unsaved += key
        return true
    }

    /** When the newest mark was made that [have] doesn't show yet: the time for the list that will. */
    @Synchronized fun changedAt(key: String, have: Set<String>): Long = lists[key]?.let { l -> l.marks.filter { (c, m) -> c !in l.waits && m.on != (c in have) }.values.maxOfOrNull { it.t } ?: l.waits.values.maxOfOrNull { it.t } } ?: 0

    /** What the list should hold: every episode marked watched, and any oddly named one [have] already holds. */
    @Synchronized fun wanted(key: String, have: Set<String>): Set<String> {
        val l = lists[key] ?: return have
        return l.marks.filter { (c, m) -> m.on && c !in l.waits }.keys + l.waits.filterValues { it.on }.keys + have.filterNot { CloudFiles.markable(it) }
    }

    // ---------------------------------------------------------------- sending

    /** What a file is about to say, to be crossed off once it's safely there. */
    class Batch(val entries: Map<String, Entry>, val marks: Map<String, Map<String, Mark>>)

    @Synchronized fun batch(everything: Boolean): Batch = if (everything) Batch(LinkedHashMap(entries), lists.filterValues { it.marks.isNotEmpty() }.mapValues { it.value.marks.toMap() })
        else Batch(since.mapNotNull { k -> entries[k]?.let { k to it } }.toMap(), lists.filterValues { it.since.isNotEmpty() }.mapValues { (_, l) -> l.since.mapNotNull { c -> l.marks[c]?.let { c to it } }.toMap() })

    /** [b] is in the copy. Anything changed again meanwhile still waits. [full]: it was the full file, so "since" starts over too. */
    @Synchronized fun sent(b: Batch, full: Boolean) {
        for ((k, e) in b.entries) if (entries[k] == e) { if (outbox.remove(k)) unsaved += k; if (full && since.remove(k)) unsaved += k }
        for ((k, m) in b.marks) lists[k]?.let { l -> for ((c, x) in m) if (l.marks[c] == x) { if (l.unsent.remove(c)) unsaved += k; if (full && l.since.remove(c)) unsaved += k } }
    }

    /** A new home, or files made again: everything is to be sent. */
    @Synchronized fun sendAll() { for (k in entries.keys) { outbox += k; since += k; unsaved += k }; for ((k, l) in lists) { l.unsent += l.marks.keys; l.since += l.marks.keys; unsaved += k } }

    /**
     * Delete marks go after 400 days, and never sooner: a TV that still has the item would bring it back. Only the delete
     * marks of history that trims itself (recent channels, what was finished) go once every file that could hold the item is
     * ignored anyway.
     */
    @Synchronized fun gc(now: Long): Int {
        val old = entries.filter { (k, e) -> e.dead && k !in outbox && now - e.t > if (CloudKind.isHistory(k)) HISTORY_MS else KEEP_MS }.keys
        for (k in old) { entries -= k; since -= k; unsaved += k }
        for ((k, l) in lists) { val gone = l.marks.filter { (c, m) -> !m.on && c !in l.unsent && now - m.t > KEEP_MS }.keys.toList(); if (gone.isNotEmpty()) { l.marks -= gone.toSet(); l.since -= gone.toSet(); unsaved += k } }
        return old.size
    }

    // ---------------------------------------------------------------- saving

    private fun line(k: String): String = Json.obj(buildList {
        add("k" to k)
        entries[k]?.let { add("e" to listOf(it.t, it.o, it.h, if (it.dead) 1 else 0)); if (k in outbox) add("q" to 1); if (k in since) add("s" to 1) }
        lists[k]?.let { l ->
            add("m" to l.marks.mapValues { (_, m) -> listOf(m.t, if (m.on) 1 else 0) }); add("l" to l.last); add("lt" to l.lastT); add("b" to l.base); add("mq" to l.unsent); add("ms" to l.since)
            l.waiting?.let { add("pw" to it); add("p" to l.pressed.mapValues { (_, on) -> if (on) 1 else 0 }) }
            if (l.tell) add("tl" to 1)
            if (l.waits.isNotEmpty()) add("w" to l.waits.mapValues { (_, s) -> listOf(if (s.on) 1 else 0, s.t, s.seen) })
        }
    })

    /** What changed since the last drain, a line each. A line replaces everything known about its key. */
    @Synchronized fun drain(): List<String> = unsaved.map(::line).also { unsaved.clear() }
    @Synchronized fun snapshot(): List<String> { unsaved.clear(); return (entries.keys + lists.keys).distinct().map(::line) }

    @Synchronized fun load(lines: Sequence<String>) {
        entries.clear(); outbox.clear(); since.clear(); lists.clear(); unsaved.clear()
        for (s in lines) {
            val m = Json.parseObj(s) ?: continue // a torn last line
            val k = Json.s(m, "k") ?: continue
            entries -= k; outbox -= k; since -= k; lists -= k
            (m["e"] as? List<*>)?.let { e ->
                entries[k] = Entry((e[0] as Number).toLong(), e[1] as String, e[2] as String, (e[3] as Number).toInt() == 1)
                if (m["q"] != null) outbox += k; if (m["s"] != null) since += k
            }
            (m["m"] as? Map<*, *>)?.let { x ->
                fun set(n: String) = (m[n] as? List<*>)?.mapNotNull { it as? String }.orEmpty()
                lists[k] = Episodes().apply {
                    x.forEach { (c, v) -> (v as List<*>).let { marks[c as String] = Mark((it[0] as Number).toLong(), (it[1] as Number).toInt() == 1) } }
                    last = set("l").toSet(); lastT = Json.l(m, "lt") ?: 0; base = set("b").toSet(); unsent += set("mq"); since += set("ms")
                    if (m["pw"] != null) { waiting = set("pw").toSet(); (m["p"] as? Map<*, *>)?.forEach { (c, v) -> pressed[c as String] = (v as Number).toInt() == 1 } }
                    tell = m["tl"] != null
                    (m["w"] as? Map<*, *>)?.forEach { (c, v) -> val n = (v as List<*>).map { (it as Number).toLong() }; waits[c as String] = Shown(n[0] == 1L, n[1], n[2]) }
                }
            }
        }
    }

    companion object {
        const val KEEP_MS = 400 * 86_400_000L
        const val HISTORY_MS = 190 * 86_400_000L
        /** A person's PIN mark isn't part of it: each TV has its own, and the rest is still the same record. */
        internal fun hash(r: Record) = CloudFiles.sha(r.value?.let { if (CloudKind.of(r.key) == CloudKind.PROFILE) CloudFiles.person(Json.parseObj(it).orEmpty(), "") else it } ?: "\u0000").take(16)
    }
}

/** The index on flash: a snapshot, and a journal of what changed since, as the app's own store is kept. */
class CloudIndexFile(private val dir: File, private val compactEvery: Int = 2000) {
    private val snap = File(dir, "index.json")
    private val log = File(dir, "index.log")
    private var lines = 0

    @Synchronized fun load(x: CloudIndex) {
        val j = if (log.isFile) log.readLines() else emptyList()
        x.load((if (snap.isFile) snap.readLines() else emptyList()).asSequence() + j.asSequence())
        lines = j.size
        // A last line cut off by a power cut mustn't swallow the next one written after it.
        if (j.isNotEmpty() && log.length() > 0 && java.io.RandomAccessFile(log, "r").use { it.seek(it.length() - 1); it.read() } != '\n'.code) log.appendText("\n")
    }

    @Synchronized fun flush(x: CloudIndex) {
        val d = x.drain()
        if (d.isEmpty()) return
        dir.mkdirs()
        if (lines + d.size > compactEvery) {
            val tmp = File(dir, "index.json.tmp")
            FileOutputStream(tmp).use { o -> x.snapshot().forEach { o.write((it + "\n").toByteArray()) }; o.fd.sync() }
            if (tmp.renameTo(snap)) { log.delete(); lines = 0 }
            return
        }
        FileOutputStream(log, true).use { o -> d.forEach { o.write((it + "\n").toByteArray()) }; o.fd.sync() }
        lines += d.size
    }

    @Synchronized fun clear() { snap.delete(); log.delete(); lines = 0 }
}

/**
 * Who is who: this TV's people beside the copy's. The ids stay as they are on both sides, and keys are translated on the
 * way out and in, times untouched. Somebody not in [same] is the same person as their own id in the copy, unless they're
 * [undecided]: then nothing of theirs is sent until somebody at the TV has said who they are. [left]: ids that joining a
 * hub left behind, here or in the copy. Nothing is sent or taken under those: they were renamed, not deleted.
 */
class People(val same: Map<String, String> = emptyMap(), val undecided: Set<String> = emptySet(), val left: Set<String> = emptySet()) {
    private val back = same.entries.associate { (l, c) -> c to l }
    init { require(back.size == same.size) { "two people here can't be one person in the copy" } }

    fun cloud(local: String): String? = if (local in left) null else same[local] ?: local.takeIf { it !in undecided && it !in back }
    fun local(cloud: String): String? = back[cloud] ?: cloud.takeIf { it !in undecided && it !in same && it !in left }

    /**
     * Joining a hub gives this TV's people the household's ids ([moved]: old to new). They stay who they were in the copy,
     * unless the copy knows the household's person too ([known]): then this TV goes on with that one, and the old one in
     * the copy is left as it is for the TVs that still use it.
     */
    fun moved(moved: Map<String, String>, known: (String) -> Boolean): People {
        var p = this
        for ((from, to) in moved) {
            if (from == to) continue
            val c = p.cloud(from)
            val rest = People(p.same - from, p.undecided - from, p.left)
            val theirs = rest.cloud(to)
            p = when {
                c == null || theirs == c -> People(rest.same, rest.undecided, rest.left + from)
                to in rest.same || theirs == null || known(theirs) -> People(rest.same, rest.undecided, rest.left + from + c)
                else -> People(rest.same + (to to c), rest.undecided, if (from == c) rest.left else rest.left + from)
            }
        }
        return p
    }

    /** What belongs to nobody in particular (the teams) waits as well while somebody is [undecided]: it may be another household's copy. */
    fun cloudKey(key: String): String? { val p = CloudKind.person(key) ?: return key.takeIf { undecided.isEmpty() }; return cloud(p)?.let { CloudKind.withPerson(key, it) } }
    fun localKey(key: String): String? { val p = CloudKind.person(key) ?: return key.takeIf { undecided.isEmpty() }; return local(p)?.let { CloudKind.withPerson(key, it) } }
}
