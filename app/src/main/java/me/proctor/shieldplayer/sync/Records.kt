package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.MiniJson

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
     * device's timestamps by the difference (when it's over 2 s), and never accepts a time in its own future.
     */
    fun correctSkew(r: Record, deviceNow: Long, hubNow: Long): Record {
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
 * hub is reachable. Persistence is pluggable ([save] gets the whole state as JSON text).
 */
class RecordStore(
    val deviceId: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val save: (String) -> Unit = {},
) {
    private val map = LinkedHashMap<String, Record>()
    private val dirty = LinkedHashSet<String>()
    var cursor: Long = 0
    var version = 0
        private set

    @Synchronized fun get(key: String): Record? = map[key]
    @Synchronized fun value(key: String): Map<*, *>? = map[key]?.value?.let { Json.parseObj(it) }
    @Synchronized fun all(): List<Record> = map.values.toList()
    @Synchronized fun live(prefix: String): List<Record> = map.values.filter { !it.deleted && it.key.startsWith(prefix) }
    @Synchronized fun dirtyRecords(): List<Record> = dirty.mapNotNull { map[it] }
    @Synchronized fun dirtyCount() = dirty.size

    /** A local write: newer than anything this device has seen for the key, even if the clock went backwards. */
    @Synchronized fun put(key: String, value: String?, at: Long = clock()) {
        val prev = map[key]
        val ts = if (prev != null && at <= prev.ts) prev.ts + 1 else at
        map[key] = Record(key, value, ts, deviceId)
        dirty += key
        changed()
    }

    fun delete(key: String) { if (get(key)?.deleted == false) put(key, null) }

    /** Records from the hub (or an import). */
    @Synchronized fun merge(incoming: Collection<Record>, markDirty: Boolean = false): List<Record> {
        val c = Merge.apply(map, incoming)
        if (markDirty) c.forEach { dirty += it.key }
        if (c.isNotEmpty()) changed()
        return c
    }

    /** Replaces local copies with the hub's (same value, corrected timestamp). Not marked dirty. */
    @Synchronized fun adopt(recs: Collection<Record>) { recs.forEach { map[it.key] = it }; if (recs.isNotEmpty()) changed() }

    /** After a successful push: those records reached the hub (unless they changed again meanwhile). */
    @Synchronized fun pushed(sent: List<Record>, newCursor: Long) {
        for (r in sent) if (map[r.key] == r) dirty -= r.key
        cursor = newCursor
        changed()
    }

    /** First contact with a hub: everything local goes up (seeding), nothing is dropped. */
    @Synchronized fun markAllDirty() { dirty += map.keys; cursor = 0; changed() }

    /** Renames keys (profile merge on pairing or import): old keys become tombstones, new ones carry the data. */
    @Synchronized fun rekey(fromPrefix: String, toPrefix: String) {
        val moves = map.values.filter { it.key.startsWith(fromPrefix) && !it.deleted }
        val now = clock()
        for (r in moves) {
            val nk = toPrefix + r.key.removePrefix(fromPrefix)
            val existing = map[nk]
            if (existing == null || existing.deleted || r.ts >= existing.ts) map[nk] = Record(nk, r.value, maxOf(now, r.ts + 1), deviceId)
            map[r.key] = Record(r.key, null, maxOf(now, r.ts + 1), deviceId)
            dirty += nk; dirty += r.key
        }
        changed()
    }

    private fun changed() { version++; save(toJson()) }

    @Synchronized fun toJson(): String = Json.obj(
        "device" to deviceId, "cursor" to cursor,
        "dirty" to dirty.toList(),
        "records" to Json.Raw(map.values.joinToString(",", "[", "]") { Json.recordToJson(it) }),
    )

    @Synchronized fun load(json: String) {
        val m = Json.parseObj(json) ?: return
        map.clear(); dirty.clear()
        Json.recordsFrom(m["records"]).forEach { map[it.key] = it }
        (m["dirty"] as? List<*>)?.forEach { (it as? String)?.let(dirty::add) }
        cursor = Json.l(m, "cursor") ?: 0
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

    fun plan(local: List<Profile>, remote: List<Profile>): Plan {
        val mapping = LinkedHashMap<String, String>()
        val fresh = ArrayList<String>()
        val ambiguous = LinkedHashMap<String, List<String>>()
        val localNameCount = local.groupingBy { norm(it.name) }.eachCount()
        for (p in local) {
            if (remote.any { it.id == p.id }) continue // already the same profile
            val cands = remote.filter { norm(it.name) == norm(p.name) }
            when {
                cands.isEmpty() -> fresh += p.id
                cands.size == 1 && localNameCount[norm(p.name)] == 1 -> mapping[p.id] = cands[0].id
                else -> ambiguous[p.id] = cands.map { it.id }
            }
        }
        return Plan(mapping, fresh, ambiguous)
    }

    fun profilesIn(records: Collection<Record>): List<Profile> = records.filter { it.key.startsWith("profile/") && !it.deleted }
        .mapNotNull { r -> Json.parseObj(r.value)?.let { Profile(r.key.removePrefix("profile/"), Json.s(it, "name") ?: "") } }

    /** Applies a decided mapping to a store: the local profile's records move under the remote profile's id. */
    fun applyMapping(store: RecordStore, mapping: Map<String, String>) {
        for ((from, to) in mapping) {
            store.rekey("p/$from/", "p/$to/")
            store.delete("profile/$from")
        }
    }
}
