package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.ProfileMerge
import me.proctor.shieldplayer.sync.Record

/**
 * 1.50: the merge rules (build spec, section 6). Every changed file is read first ([add]), then [plan] says what to do.
 * It only looks: [index] and [store] are asked, never changed. Pure, no Android.
 */
class CloudMerge(
    private val index: CloudIndex,
    private val store: (String) -> Record?,
    private val people: People,
    /** This TV is joined to a hub, or is one: the hub is in charge of who there is. */
    private val hub: Boolean,
    private val now: Long,
    /** The names of the people here. */
    private val names: () -> List<String> = { emptyList() },
) {
    /**
     * What to do. [saw]: remember in the index (the copy's keys). [merge]: put in the store (this TV's keys), after that.
     * [marks]: episode marks to remember; those lists are then written again. [unread]: files to look at again even if they
     * don't change. [waitingFor]: people of the copy whose items wait until this TV has them. [more]: items held back so the
     * hub gets them a few at a time. (Marks aren't held: the lists they change are written a few at a time, by
     * [CloudRun.settle].) [later]: files with something stamped ahead of its time, and when to look at them again.
     */
    class Plan(val saw: List<Record>, val merge: List<Record>, val marks: Map<String, Map<String, Mark>>, val unread: Set<String>, val waitingFor: Set<String>, val more: Boolean,
        val later: Map<String, Long> = emptyMap())

    private class Won(val r: Record, val files: Set<String>)
    private val best = LinkedHashMap<String, Won>()
    private val marks = LinkedHashMap<String, LinkedHashMap<String, Mark>>()
    private val unread = LinkedHashSet<String>()
    private val later = LinkedHashMap<String, Long>()
    private fun later(file: String, t: Long) { later[file] = minOf(later[file] ?: Long.MAX_VALUE, t - AHEAD_MS) }

    /** One file, already checked by [CloudFiles.readTv]. Only what could matter is kept. */
    fun add(file: String, tv: CloudFiles.Tv) {
        for (r in tv.records) {
            if (r.ts > now + AHEAD_MS) { later(file, r.ts); continue } // its time will come; it's never changed here
            if (!matters(r)) continue
            val b = best[r.key]
            best[r.key] = when { b == null || wins(r, b.r) -> Won(r, setOf(file)); b.r == r -> Won(r, b.files + file); else -> b }
        }
        for ((k, m) in tv.marks) for ((c, x) in m) {
            if (x.t > now + AHEAD_MS) { later(file, x.t); continue }
            val into = marks.getOrPut(k) { LinkedHashMap() }
            if (x.beats(into[c])) into[c] = x
        }
    }

    /** Later wins, then the larger origin. The same moment and origin with different contents settles by the contents, so the order of files never matters. */
    private fun wins(a: Record, b: Record) = a.beats(b) || (a.ts == b.ts && a.origin == b.origin && (a.value ?: "") > (b.value ?: ""))

    /** News to the index, or something the index knows that this TV's store lost (a crash between the two, or a hub's older copy). */
    private fun matters(r: Record): Boolean {
        val e = index.get(r.key) ?: return true
        if (e.beatenBy(r)) return true
        if (!e.same(r)) return false
        val have = people.localKey(r.key)?.let(store)
        return if (have == null) !r.deleted else r.beats(have)
    }

    fun plan(room: Int = Int.MAX_VALUE): Plan {
        val saw = ArrayList<Record>(); val merge = ArrayList<Record>(); val waiting = LinkedHashSet<String>()
        var left = room; var more = false

        /** What the copy says of this person: gone, by the files or by what's remembered. */
        fun gone(c: String): Boolean {
            val k = "profile/$c"; val w = best[k]?.r; val e = index.get(k)
            return if (w != null && (e == null || e.beatenBy(w))) w.deleted else e?.dead == true
        }
        val here = HashMap<String, Boolean>()
        fun known(c: String): Boolean = here.getOrPut(c) { people.local(c)?.let { store("profile/$it") }?.deleted == false }
        fun hold(w: Won) { more = true; unread += w.files }

        // People first, so a new person's lists have somewhere to go.
        for ((k, w) in best.filterKeys { CloudKind.of(it) == CloudKind.PROFILE }.toSortedMap()) {
            val c = CloudKind.person(k)!!
            val l = people.local(c) ?: continue // somebody here still has to say who they are
            val have = store("profile/$l")
            if (hub) {
                // The hub decides about people. Only somebody it has never heard of, without a PIN, is brought in. Not a second
                // one by a name that's here already: that's most likely the same person, and only somebody at a TV can say.
                val m = Json.parseObj(w.r.value)
                if (have != null || w.r.deleted || index.get(k)?.dead == true || !Json.s(m, "pin").isNullOrEmpty()) continue
                val name = ProfileMerge.norm(Json.s(m, "name").orEmpty())
                if (names().any { ProfileMerge.norm(it) == name }) continue
                if (left <= 0) { hold(w); continue }
                left--
            }
            saw += w.r
            if (w.r.deleted && have == null) continue
            if (have != null && !w.r.beats(have)) continue
            merge += w.r.copy(key = "profile/$l", value = w.r.value?.let { withPin(it, have?.value) })
            here[c] = !w.r.deleted
            // Somebody removed: their episode lists go too (they travel as marks, so no delete mark of theirs will come).
            if (w.r.deleted) for (e in index.markKeys()) if (CloudKind.person(e) == c) people.localKey(e)?.let { lk -> store(lk)?.takeIf { !it.deleted }?.let { merge += Record(lk, null, maxOf(w.r.ts, it.ts + 1), w.r.origin) } }
        }

        for ((k, w) in best.filterKeys { CloudKind.of(it) == CloudKind.ITEM }.toSortedMap()) {
            val c = CloudKind.person(k)
            val lk = people.localKey(k)
            if (lk == null && c == null) continue // the household's own, while somebody here still has to say who they are
            val have = lk?.let(store)
            // A delete of something this TV doesn't have is remembered and goes no further.
            if (w.r.deleted && (have == null || have.deleted)) { saw += w.r; continue }
            if (c != null && !(lk != null && (known(c) || (w.r.deleted && have != null)))) { if (!gone(c) && c !in people.left) waiting += c; continue }
            if (have != null && !w.r.beats(have)) { saw += w.r; continue }
            if (hub && left <= 0) { hold(w); continue }
            left--
            saw += w.r; merge += w.r.copy(key = lk!!)
        }

        val m = LinkedHashMap<String, Map<String, Mark>>()
        for ((k, x) in marks.toSortedMap()) {
            val c = CloudKind.person(k)!!
            if (known(c)) m[k] = x else if (!gone(c) && c !in people.left) waiting += c
        }
        return Plan(saw, merge, m, unread, waiting, more, later)
    }

    companion object {
        /** Further ahead than this is somebody's wrong clock. */
        const val AHEAD_MS = 5 * 60_000L
        /** The most this TV hands to its hub at once. */
        const val HUB_ROOM = 200

        /** A person from the copy, with this TV's own PIN kept. Without one, "set" locks them until a PIN is made here. */
        internal fun withPin(from: String, have: String?): String {
            val m = Json.parseObj(from).orEmpty()
            val mine = Json.parseObj(have)
            return CloudFiles.person(m, Json.s(mine, "pin").orEmpty().ifEmpty { Json.s(m, "pin").orEmpty() }, Json.l(mine, me.proctor.shieldplayer.sync.Pins.AT))
        }
        /** A person whose PIN this TV doesn't know. Such a record must never reach a hub: it would wipe the real PIN there. */
        fun locked(r: Record): Boolean = r.key.startsWith("profile/") && Json.s(Json.parseObj(r.value), "pin") == CloudFiles.PIN_SET
    }
}
