package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.MiniJson
import me.proctor.shieldplayer.cloud.CloudMerge

/**
 * One synced item. [value] is a JSON object as text, or null for a delete (a tombstone, kept so the delete
 * reaches every device). [ts] is the writer's time in ms; [origin] is the writing device's id.
 */
data class Record(val key: String, val value: String?, val ts: Long, val origin: String) {
    val deleted get() = value == null

    /** Last writer wins: the later timestamp, and on a tie the larger origin id, so every replica agrees. */
    fun beats(other: Record): Boolean = ts > other.ts || (ts == other.ts && origin > other.origin)
}

object Merge {
    /** Applies [incoming] to [into]; returns the records that changed it. Lists merge as unions because each entry is its own record. */
    fun apply(into: MutableMap<String, Record>, incoming: Collection<Record>): List<Record> {
        val changed = ArrayList<Record>()
        for (r in incoming) {
            val cur = into[r.key]
            if (cur == null || r.beats(cur)) { into[r.key] = r; changed += r }
        }
        return changed
    }

    /**
     * Clock skew: a device's clock can be off. The hub compares the device's "now" with its own and shifts that
     * device's own timestamps by the difference (when it's over 2 s). Records the device relays from others are
     * left alone. Nothing is accepted with a time in the hub's future.
     */
    fun correctSkew(r: Record, deviceNow: Long, hubNow: Long, deviceId: String? = null): Record {
        if (deviceId != null && r.origin != deviceId) return r.copy(ts = minOf(r.ts, hubNow))
        val offset = hubNow - deviceNow
        val t = if (kotlin.math.abs(offset) > 2_000) r.ts + offset else r.ts
        return r.copy(ts = minOf(t, hubNow))
    }
}

/** A tiny JSON writer (the parser is MiniJson). */
object Json {
    fun str(s: String?): String = if (s == null) "null" else buildString {
        append('"')
        for (c in s) when (c) {
            '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
        append('"')
    }

    fun obj(vararg pairs: Pair<String, Any?>): String = obj(pairs.toList())

    fun obj(pairs: List<Pair<String, Any?>>): String = pairs.joinToString(",", "{", "}") { (k, v) -> str(k) + ":" + value(v) }

    fun value(v: Any?): String = when (v) {
        null -> "null"
        is String -> str(v)
        is Boolean -> v.toString()
        is Int, is Long -> v.toString()
        is Double -> if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
        is Float -> value(v.toDouble())
        is Raw -> v.json
        is Map<*, *> -> v.entries.joinToString(",", "{", "}") { str(it.key.toString()) + ":" + value(it.value) }
        is Collection<*> -> v.joinToString(",", "[", "]") { value(it) }
        else -> str(v.toString())
    }

    /** Already-encoded JSON, written as is. */
    class Raw(val json: String)

    fun parseObj(s: String?): Map<*, *>? = s?.let { runCatching { MiniJson.parse(it) as? Map<*, *> }.getOrNull() }

    /**
     * The "codes" of an episode list. 1.51: on a TV in a household with Google Drive a list has its marks behind the codes, three times
     * as long as the codes themselves, and Home reads every followed show's: they're left unread when they can be.
     */
    fun codes(s: String?): List<String>? {
        if (s != null && s.startsWith(CODES)) {
            val end = s.indexOf(']')
            // A "]" inside a name makes this no list at all, and then the whole is read.
            if (end >= CODES.length && end < s.length - 2) runCatching { MiniJson.parse(s.substring(CODES.length - 1, end + 1)) as? List<*> }.getOrNull()?.let { l -> return l.mapNotNull { it as? String } }
        }
        return (parseObj(s)?.get("codes") as? List<*>)?.mapNotNull { it as? String }
    }
    private const val CODES = "{\"codes\":["

    fun recordToJson(r: Record) = obj("k" to r.key, "v" to r.value, "t" to r.ts, "o" to r.origin)

    fun recordFrom(m: Map<*, *>): Record? {
        val k = m["k"] as? String ?: return null
        val t = (m["t"] as? Number)?.toLong() ?: return null
        val o = m["o"] as? String ?: return null
        val v = m["v"]
        return Record(k, if (v == null) null else v as? String ?: return null, t, o)
    }

    fun recordsFrom(list: Any?): List<Record> = (list as? List<*>)?.mapNotNull { (it as? Map<*, *>)?.let(::recordFrom) }.orEmpty()

    fun s(m: Map<*, *>?, k: String): String? = when (val v = m?.get(k)) { null -> null; is String -> v; is Number -> if (v.toDouble() % 1.0 == 0.0) v.toLong().toString() else v.toString(); else -> v.toString() }
    fun l(m: Map<*, *>?, k: String): Long? = (m?.get(k) as? Number)?.toLong() ?: (m?.get(k) as? String)?.toLongOrNull()
}

/**
 * The device's own copy of every synced record. Works offline: local changes are marked dirty and pushed when the
 * hub is reachable. Saving is incremental: [onChange] only says something changed; the owner calls [drain] off the
 * main thread and appends the delta (see [Journal]), compacting with [toJson] now and then.
 */
class RecordStore(
    val deviceId: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onChange: () -> Unit = {},
) {
    private val map = LinkedHashMap<String, Record>()
    private val dirty = LinkedHashSet<String>()
    /** Sync position per hub (a different hub means a different sequence). */
    private val cursors = LinkedHashMap<String, Long>()
    private val unsaved = LinkedHashSet<String>()
    private var cursorsUnsaved = false
    var version = 0
        private set
    /** 1.50: counts changes to what's kept here. Unlike [version], a sync that brought nothing doesn't count. */
    @Volatile var edits = 0
        private set

    /**
     * 1.51: told what changed, each time it does ([local]: written here just now, not brought by a hub or a file), and also
     * when only an item's time did. Called inside this store's lock, so it may not wait for anything that could want it.
     * Null with Google Drive off. Not told: [load], [gc], [forget], [markAllDirty].
     */
    @Volatile var onChanged: ((records: List<Record>, local: Boolean) -> Unit)? = null

    /** The time everything here is stamped with; anything that stamps an item itself uses this one. */
    fun now(): Long = clock()

    /** 1.51: waits for the hub, unless it's somebody whose PIN this TV doesn't know ("set"): the hub would lose the real one. */
    private fun forHub(r: Record) { if (CloudMerge.locked(r)) dirty -= r.key else dirty += r.key }

    @Synchronized fun get(key: String): Record? = map[key]
    @Synchronized fun value(key: String): Map<*, *>? = map[key]?.value?.let { Json.parseObj(it) }
    @Synchronized fun all(): List<Record> = map.values.toList()
    @Synchronized fun live(prefix: String): List<Record> = map.values.filter { !it.deleted && it.key.startsWith(prefix) }
    @Synchronized fun dirtyRecords(): List<Record> = dirty.mapNotNull { map[it] }
    @Synchronized fun dirtyCount() = dirty.size
    @Synchronized fun cursorFor(hubId: String?): Long = hubId?.let { cursors[it] } ?: 0

    /** A local write: newer than anything this device has seen for the key, even if the clock went backwards. */
    @Synchronized fun put(key: String, value: String?, at: Long = clock()) {
        val prev = map[key]
        val ts = if (prev != null && at <= prev.ts) prev.ts + 1 else at
        val r = Record(key, value, ts, deviceId)
        map[key] = r
        forHub(r); edits++
        touched(key)
        onChanged?.invoke(listOf(r), true)
    }

    fun delete(key: String) { if (get(key)?.deleted == false) put(key, null) }
    /** 1.38: drop a record that never left this device, leaving no tombstone to sync. */
    @Synchronized fun forget(key: String) { if (map.remove(key) != null) { dirty -= key; unsaved += key; edits++; changed() } }

    /** 1.51: [forget] for all of them in one step: an app closed at any moment has all of them, or none. */
    @Synchronized fun forget(keys: Collection<String>) {
        val gone = keys.filter { map.remove(it) != null }
        if (gone.isEmpty()) return
        dirty -= gone.toSet(); unsaved += gone; edits++; changed()
    }

    /** Records from the hub (or an import). */
    @Synchronized fun merge(incoming: Collection<Record>, markDirty: Boolean = false): List<Record> {
        val pins = pins(incoming)
        val c = Merge.apply(map, incoming)
        c.forEach { if (markDirty) forHub(it) else if (CloudMerge.locked(it)) dirty -= it.key; unsaved += it.key }
        if (c.isNotEmpty()) { edits++; changed(); onChanged?.invoke(c, false) }
        keepPins(pins, incoming)
        return c
    }

    /**
     * One sync answer, applied atomically: what we [sent] is acknowledged (even when the hub corrected its time),
     * the hub's copies replace ours unless we changed a key again since sending (that edit stays dirty and goes
     * up next time), and everything else merges last-writer-wins. Returns the keys that changed here.
     */
    @Synchronized fun applySync(hubId: String, sent: List<Record>, back: List<Record>, newCursor: Long): List<Record> {
        val sentByKey = sent.associateBy { it.key }
        val pins = pins(back)
        val taken = ArrayList<Record>() // also the ones that only got another time
        val changed = ArrayList<Record>()
        val acked = HashSet<String>()
        for (r in back) {
            val s = sentByKey[r.key]
            val cur = map[r.key]
            if (s != null && cur == s) {
                // Unchanged since we sent it: the hub's copy is authoritative (a corrected time, or a newer write elsewhere).
                acked += r.key
                if (cur != r) { map[r.key] = r; unsaved += r.key; taken += r; if (cur.value != r.value) changed += r }
            } else if (s != null) {
                // Edited again while the sync was in flight: keep the newer local edit; it stays dirty for next time.
                if (cur == null || (r.beats(cur) && cur.origin != deviceId)) { map[r.key] = r; unsaved += r.key; changed += r; taken += r }
            } else if (cur == null || r.beats(cur)) {
                map[r.key] = r; unsaved += r.key; changed += r; taken += r
            }
        }
        for (s in sent) if (s.key in acked || map[s.key] == s) { dirty -= s.key; unsaved += s.key }
        cursors[hubId] = newCursor; cursorsUnsaved = true
        if (changed.isNotEmpty()) edits++
        changed()
        if (taken.isNotEmpty()) onChanged?.invoke(taken, false)
        keepPins(pins, back)
        return changed
    }

    /** The people here that [incoming] speaks of, as they are now. */
    private fun pins(incoming: Collection<Record>): Map<String, Record> = incoming.mapNotNull { r -> if (r.key.startsWith("profile/")) map[r.key] else null }.associateBy { it.key }

    /** 1.51 ([Pins]): somebody lost a PIN nobody took off, on the way here or by an older change of this TV's own. It's put back, for every TV. */
    private fun keepPins(before: Map<String, Record>, incoming: Collection<Record>) {
        if (before.isEmpty()) return
        for (r in incoming) {
            val was = before[r.key] ?: continue; val now = map[r.key] ?: continue
            Pins.kept(if (now == was) r else was, now)?.let { put(r.key, it); putBack += r.key }
        }
    }
    private val putBack = HashSet<String>()
    /** The people whose PIN was put back since this was last asked: the hub hears at once, not at the next sync. */
    @Synchronized fun takePutBack(): Set<String> = if (putBack.isEmpty()) emptySet() else putBack.toSet().also { putBack.clear() }

    /** First contact with a hub (or a different hub): everything local goes up (seeding), nothing is dropped. */
    @Synchronized fun markAllDirty(hubId: String? = null) { map.values.forEach(::forHub); if (hubId != null) cursors[hubId] = 0 else cursors.clear(); cursorsUnsaved = true; unsaved += map.keys; changed() }

    /**
     * Renames keys (profile merge on pairing or import): old keys become tombstones, new ones carry the data. 1.50: with the time
     * and writer they had. Stamped with now, a resume point from three months ago beat yesterday's on the hub.
     */
    @Synchronized fun rekey(fromPrefix: String, toPrefix: String) {
        val moves = map.values.filter { it.key.startsWith(fromPrefix) && !it.deleted }
        val now = clock()
        val told = ArrayList<Record>()
        for (r in moves) {
            val nk = toPrefix + r.key.removePrefix(fromPrefix)
            val existing = map[nk]
            if (existing == null || r.beats(existing)) map[nk] = r.copy(key = nk).also { told += it }
            map[r.key] = Record(r.key, null, maxOf(now, r.ts + 1), deviceId).also { told += it }
            dirty += nk; dirty += r.key; unsaved += nk; unsaved += r.key
        }
        if (moves.isNotEmpty()) edits++
        changed()
        if (told.isNotEmpty()) onChanged?.invoke(told, true)
    }

    /**
     * 1.51: a join gives [from] the household's id [to]: everything of theirs moves, with its time and writer, in one step, and nothing is left under the old id. Up to 1.50
     * that left a delete mark, dated now, under every old key. Back at the first hub those beat the lists there, which kept their older times, and the person was gone on every TV.
     * What [from] really took off keeps its own mark where it is, or comes along when they go back to an id they had before ([deletes]):
     * only what was taken off on this TV. What another TV there took off is that home's business.
     */
    @Synchronized fun rename(from: String, to: String, deletes: Boolean) {
        val told = ArrayList<Record>(); val old = "p/$from/"
        for (r in map.values.filter { it.key.startsWith(old) && (!it.deleted || deletes && it.origin == deviceId) }) {
            val nk = "p/$to/" + r.key.removePrefix(old)
            val existing = map[nk]
            if (existing == null || r.beats(existing)) { map[nk] = r.copy(key = nk).also { told += it }; dirty += nk; unsaved += nk }
            map.remove(r.key); dirty -= r.key; unsaved += r.key
        }
        if (map.remove("profile/$from") != null) { dirty -= "profile/$from"; unsaved += "profile/$from" }
        edits++
        changed()
        if (told.isNotEmpty()) onChanged?.invoke(told, true)
    }

    /** Drops tombstones older than 30 days that already reached the hub (the hub collects its own the same way). */
    @Synchronized fun gc(now: Long = clock(), ttl: Long = 30 * 86_400_000L): Int {
        val gone = map.values.filter { it.deleted && it.key !in dirty && now - it.ts > ttl }.map { it.key }
        gone.forEach { map.remove(it); unsaved += it }
        if (gone.isNotEmpty()) changed()
        return gone.size
    }

    private fun touched(key: String) { unsaved += key; changed() }
    private fun changed() { version++; onChange() }

    /** What changed since the last drain, as journal lines (one JSON object each). Cheap: only the changed keys. */
    @Synchronized fun drain(): List<String> {
        val out = ArrayList<String>(unsaved.size + 1)
        for (k in unsaved) {
            val r = map[k]
            out += if (r == null) Json.obj("x" to k) else Json.obj("r" to Json.Raw(Json.recordToJson(r)), "d" to (k in dirty))
        }
        unsaved.clear()
        if (cursorsUnsaved) { out += Json.obj("c" to cursors.toMap()); cursorsUnsaved = false }
        return out
    }

    @Synchronized fun toJson(): String {
        unsaved.clear(); cursorsUnsaved = false
        return Json.obj(
            "device" to deviceId, "cursors" to cursors.toMap(),
            "dirty" to dirty.toList(),
            "records" to Json.Raw(map.values.joinToString(",", "[", "]") { Json.recordToJson(it) }),
        )
    }

    /** A snapshot, then the journal lines written after it. A torn last line is skipped. */
    @Synchronized fun load(json: String?, journal: List<String> = emptyList()) {
        map.clear(); dirty.clear(); cursors.clear()
        Json.parseObj(json)?.let { m ->
            Json.recordsFrom(m["records"]).forEach { map[it.key] = it }
            (m["dirty"] as? List<*>)?.forEach { (it as? String)?.let(dirty::add) }
            (m["cursors"] as? Map<*, *>)?.forEach { (k, v) -> (v as? Number)?.let { cursors[k.toString()] = it.toLong() } }
        }
        for (line in journal) {
            val e = Json.parseObj(line) ?: continue
            (e["r"] as? Map<*, *>)?.let(Json::recordFrom)?.let { r -> map[r.key] = r; if (e["d"] == true) dirty += r.key else dirty -= r.key }
            Json.s(e, "x")?.let { map.remove(it); dirty -= it }
            (e["c"] as? Map<*, *>)?.forEach { (k, v) -> (v as? Number)?.let { cursors[k.toString()] = it.toLong() } }
        }
        dirty.removeAll { k -> map[k]?.let(CloudMerge::locked) == true }
        unsaved.clear(); cursorsUnsaved = false
        version++
    }

    /** A content fingerprint: same live records on two stores means the same hash (used to prove a move lost nothing). */
    @Synchronized fun fingerprint(prefixes: List<String> = listOf("profile/", "p/", "cfg/")): Pair<Int, String> = fingerprintOf(map.values, prefixes)

    companion object {
        fun fingerprintOf(records: Collection<Record>, prefixes: List<String> = listOf("profile/", "p/", "cfg/")): Pair<Int, String> {
            val live = records.filter { r -> !r.deleted && prefixes.any { r.key.startsWith(it) } }.sortedBy { it.key }
            val md = java.security.MessageDigest.getInstance("SHA-256")
            live.forEach { md.update((it.key + "\u0000" + it.value + "\u0001").toByteArray()) }
            return live.size to md.digest().take(8).joinToString("") { "%02x".format(it) }
        }
    }
}

/**
 * Incremental saves for a [RecordStore]: deltas are appended to a journal; after [compactEvery] lines the whole
 * store is written once (atomically) and the journal starts over. Runs off the main thread.
 */
class Journal(private val dir: java.io.File, private val compactEvery: Int = 2000) {
    private val snap = java.io.File(dir, "records.json")
    private val log = java.io.File(dir, "records.log")
    private var lines = -1

    fun load(store: RecordStore) {
        val j = if (log.isFile) log.readLines() else emptyList()
        store.load(if (snap.isFile) snap.readText() else null, j)
        lines = j.size
    }

    @Synchronized fun flush(store: RecordStore) {
        if (lines < 0) lines = if (log.isFile) log.readLines().size else 0
        val delta = store.drain()
        if (delta.isEmpty()) return
        if (lines + delta.size > compactEvery) return compact(store)
        java.io.FileOutputStream(log, true).use { out -> delta.forEach { out.write((it + "\n").toByteArray()) }; out.fd.sync() }
        lines += delta.size
    }

    @Synchronized fun compact(store: RecordStore) {
        val tmp = java.io.File(dir, "records.json.tmp")
        // 1.51: on flash before it takes the old one's place. A power cut in between left an empty file where all the lists were.
        java.io.FileOutputStream(tmp).use { it.write(store.toJson().toByteArray()); it.fd.sync() }
        if (tmp.renameTo(snap)) { log.delete(); lines = 0 }
    }
}

/** 1.48: what a TV kept adding under a profile that had been removed (see [SyncManager.adoptLeftovers]). */
object Leftovers {
    private val LISTS = setOf("fav", "movies", "shows", "resume", "recent", "done", "watched", "seen")

    /** This device's own list and history records written after [from] was removed. */
    private fun since(store: RecordStore, deviceId: String, from: String): List<Record> {
        val gone = store.get("profile/$from")
        if (gone?.deleted == false) return emptyList()
        return store.live("p/$from/").filter { it.origin == deviceId && it.ts > (gone?.ts ?: 0) && it.key.removePrefix("p/$from/").substringBefore('/') in LISTS }
    }

    /** How many of them somebody added (a channel, a movie, a show); what was only watched isn't worth a question. */
    fun added(store: RecordStore, deviceId: String, from: String): Int =
        since(store, deviceId, from).count { it.key.removePrefix("p/$from/").substringBefore('/') in setOf("fav", "movies", "shows") }

    /** Moves them to [to], for someone who said yes. Settings stay out of it, and nothing [to] already has is replaced (episode
     *  marks are joined). Returns how many moved. */
    fun adopt(store: RecordStore, deviceId: String, from: String, to: String): Int {
        if (from == to || store.get("profile/$to")?.deleted != false) return 0
        var n = 0
        for (r in since(store, deviceId, from)) {
            val rest = r.key.removePrefix("p/$from/")
            val k = "p/$to/$rest"
            val have = store.get(k)?.takeIf { !it.deleted }
            val value = if (have == null) r.value else codes(have.value, r.value)
            if (value == null) continue // they have their own: this one stays where it is
            if (value != have?.value) store.put(k, value, r.ts)
            store.delete(r.key); n++
        }
        return n
    }

    /** Two lists of episode codes as one; null when either isn't such a list. */
    private fun codes(a: String?, b: String?): String? {
        fun of(v: String?) = (Json.parseObj(v)?.get("codes") as? List<*>)?.mapNotNull { it as? String }
        val x = of(a) ?: return null; val y = of(b) ?: return null
        return Json.obj("codes" to (x + y).distinct().sorted())
    }
}

/** Profiles are matched by name when two devices (or a backup) meet. */
object ProfileMerge {
    data class Profile(val id: String, val name: String)

    /**
     * [mapping]: local id -> remote id (same person). [fresh]: local profiles with no match (they are kept as new
     * profiles). [ambiguous]: local id -> several remote candidates; the viewer is asked.
     */
    data class Plan(val mapping: Map<String, String>, val fresh: List<String>, val ambiguous: Map<String, List<String>>)

    fun norm(name: String) = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "").lowercase().replace(Regex("[^a-z0-9]"), "")

    /** 1.38: when [remote] has profiles, a local one with no same-name match is never "fresh" (silently made in the
     *  household): it's asked, with every household profile as a choice. Only an empty hub is seeded with them. */
    fun plan(local: List<Profile>, remote: List<Profile>): Plan {
        val mapping = LinkedHashMap<String, String>()
        val fresh = ArrayList<String>()
        val ambiguous = LinkedHashMap<String, List<String>>()
        val localNameCount = local.groupingBy { norm(it.name) }.eachCount()
        for (p in local) {
            if (remote.any { it.id == p.id }) continue // already the same profile
            val cands = remote.filter { norm(it.name) == norm(p.name) }
            when {
                cands.isEmpty() && remote.isEmpty() -> fresh += p.id
                cands.isEmpty() -> ambiguous[p.id] = remote.map { it.id }
                cands.size == 1 && localNameCount[norm(p.name)] == 1 -> mapping[p.id] = cands[0].id
                else -> ambiguous[p.id] = cands.map { it.id }
            }
        }
        return Plan(mapping, fresh, ambiguous)
    }

    fun profilesIn(records: Collection<Record>): List<Profile> = records.filter { it.key.startsWith("profile/") && !it.deleted }
        .mapNotNull { r -> Json.parseObj(r.value)?.let { Profile(r.key.removePrefix("profile/"), Json.s(it, "name") ?: "") } }

    /** Applies a decided mapping to a store: the local profile's records move under the remote profile's id. [renamed]: earlier joins' (old id to new). */
    fun applyMapping(store: RecordStore, mapping: Map<String, String>, renamed: Map<String, String> = emptyMap()) {
        for ((from, to) in mapping) if (from != to) store.rename(from, to, deletes = from in later(to, renamed))
    }

    /** The ids [id] was given after it, the first one first. */
    private fun later(id: String, renamed: Map<String, String>): List<String> { val l = ArrayList<String>(); var i = id; while (l.size < 50) { i = renamed[i]?.takeIf { it != id && it !in l } ?: break; l += i }; return l }

    /**
     * 1.51: before a join. [remote], the hub, has a person this TV has only delete marks of. 1.50 left those when it renamed people, here or on another TV of the last hub, and
     * they aren't anybody's deletes: they're dropped. Kept: a person taken off on this very TV, and what they took off themselves before they were renamed.
     * When in doubt a mark goes: something comes back that was taken off, and nothing is lost.
     */
    fun dropRenameMarks(store: RecordStore, remote: Collection<Record>, renamed: Map<String, String>) = synchronized(store) {
        val drop = ArrayList<String>() // the person's own mark with the rest: without theirs it looks like a person taken off here
        for (p in profilesIn(remote)) {
            val mine = store.get("profile/${p.id}"); if (mine?.deleted == false) continue
            val old = "p/${p.id}/"; val all = store.all(); val marks = all.filter { it.deleted && it.key.startsWith(old) }
            val whens = (mine?.ts ?: Long.MAX_VALUE) - RENAME_MS
            if (mine != null && mine.origin == store.deviceId && p.id !in renamed) {
                // 1.50, closed right after a renaming, doesn't remember it. Taking a person off leaves fresh marks too, but a renaming has every one of them under one and the
                // same other person. (Somebody whose few things another person has as well comes back: the safe side.)
                val fresh = marks.filter { it.origin == store.deviceId && it.ts >= whens }.map { it.key.removePrefix(old) }
                val under = HashMap<String, HashSet<String>>()
                for (r in all) if (r.key.startsWith("p/") && !r.key.startsWith(old)) under.getOrPut(r.key.substringAfter('/').substringBefore('/')) { HashSet() } += r.key.substringAfter('/').substringAfter('/')
                if (fresh.isEmpty() || under.values.none { it.containsAll(fresh) }) continue
            }
            val now = later(p.id, renamed)
            for (r in marks) if (r.origin != store.deviceId || r.ts >= whens || now.any { store.get("p/$it/" + r.key.removePrefix(old)) != null }) drop += r.key
            drop += "profile/${p.id}"
        }
        store.forget(drop)
    }
    /** The longest a renaming takes: its marks and the person's own are no further apart. */
    private const val RENAME_MS = 60_000L
}
