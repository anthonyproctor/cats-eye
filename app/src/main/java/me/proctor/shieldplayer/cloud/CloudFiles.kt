package me.proctor.shieldplayer.cloud

import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.Record
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Whether one episode is watched (or seen), and since when. Later wins; at the same moment, watched wins. */
data class Mark(val t: Long, val on: Boolean) {
    fun beats(o: Mark?) = o == null || t > o.t || (t == o.t && on && !o.on)
}

/** Which of this TV's items may be in the household's copy, and how each is merged. Anything else is neither sent nor taken. */
enum class CloudKind {
    PROFILE, ITEM, MARKS;

    companion object {
        private const val ID = "[A-Za-z0-9_-]{1,64}"
        private val PROFILE_KEY = Regex("profile/$ID")
        private val MARKS_KEY = Regex("p/$ID/(watched|seen)/.+")
        private val ITEM_KEY = Regex("p/$ID/((fav|movies|shows|resume|recent|done|cwhide|home/hist|view)/.+|favorder/list|home/(pins|learned|config)|lineup/(rules|hide|show)|cfg/(look|layout|sportsnow|guidefilter))")

        fun of(key: String): CloudKind? = when {
            key.length > CloudFiles.MAX_KEY || key.any { it < ' ' } -> null
            key == "cfg/teams" || ITEM_KEY.matches(key) -> ITEM
            MARKS_KEY.matches(key) -> MARKS
            PROFILE_KEY.matches(key) -> PROFILE
            else -> null
        }

        /** History that trims itself: nobody deletes these by hand, and nobody misses the oldest. */
        fun isHistory(key: String) = key.startsWith("p/") && key.substringAfter('/').substringAfter('/').let { it.startsWith("recent/") || it.startsWith("home/hist/") }

        /** The person a key belongs to; null for the household's own. */
        fun person(key: String): String? = when {
            key.startsWith("profile/") -> key.removePrefix("profile/")
            key.startsWith("p/") -> key.removePrefix("p/").substringBefore('/')
            else -> null
        }
        fun withPerson(key: String, id: String): String =
            if (key.startsWith("profile/")) "profile/$id" else if (key.startsWith("p/")) "p/$id/" + key.removePrefix("p/").substringAfter('/') else key
    }
}

/** 1.50: the files in the household's copy (build spec, section 3). What's read is data from outside: checked whole before any of it is used. */
object CloudFiles {
    const val VERSION = 1
    const val MAX_PACKED = 1024 * 1024
    const val MAX_OPEN = 6 * 1024 * 1024
    const val MAX_RECORDS = 20_000
    const val MAX_MARKS = 100_000
    const val MAX_KEY = 512
    const val MAX_VALUE = 16_384
    const val MAX_FILES = 40
    const val HOME = "home.json"
    /** The word that stands where a PIN's hash was. No typed PIN matches it. */
    const val PIN_SET = "set"

    class Home(val home: String, val on: Boolean, val at: Long, val hub: String?)
    class Tv(val home: String, val slot: String, val gen: Long, val at: Long, val app: String, val records: List<Record>, val marks: Map<String, Map<String, Mark>>)

    sealed interface Read<out T> {
        class Ok<T>(val value: T) : Read<T>
        /** Not used. [why] is a fixed word for the log. */
        class Skip(val why: String) : Read<Nothing>
        /** Written by a newer Cats Eye, in a way this one can't read. */
        data object TooNew : Read<Nothing>
    }

    private val HEX16 = Regex("[0-9a-f]{16}")
    private val NAME = Regex("tv-([0-9a-f]{16})-(full|new)\\.json\\.gz")
    private val ORIGIN = Regex("[A-Za-z0-9_-]{1,64}")
    /** An episode's code. Anything else in a list stays on its TV. */
    private val CODE = Regex("[A-Za-z0-9._:-]{1,32}")
    fun markable(code: String) = CODE.matches(code)

    fun name(slot: String, full: Boolean) = "tv-$slot-${if (full) "full" else "new"}.json.gz"
    fun slotIn(name: String): String? = NAME.matchEntire(name)?.groupValues?.get(1)
    /** What names a hub in the copy: enough to tell two apart, nothing a stranger could use. */
    fun hubMark(hubId: String?): String? = hubId?.let { sha(it).take(16) }
    internal fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    // ---------------------------------------------------------------- one item

    /**
     * An item as it's written in the copy, or null when it doesn't belong there. The same check runs on the way out and on
     * the way in. A person's PIN becomes "set" or nothing, and only the parts of a person the app knows go along.
     */
    fun clean(r: Record): Record? {
        val kind = CloudKind.of(r.key) ?: return null
        if (kind == CloudKind.MARKS || r.ts <= 0 || !ORIGIN.matches(r.origin)) return null
        val v = r.value ?: return r
        if (v.length > MAX_VALUE) return null
        val m = Json.parseObj(v) ?: return null
        return if (kind == CloudKind.PROFILE) r.copy(value = person(m, if (Json.s(m, "pin").isNullOrEmpty()) "" else PIN_SET)) else r
    }

    /** A person's record from its parts, the way [me.proctor.shieldplayer.sync.Profiles.save] writes it. */
    internal fun person(m: Map<*, *>, pin: String, pinAt: Long? = null): String = Json.obj(listOfNotNull(
        "name" to me.proctor.shieldplayer.sync.HubCore.clean(Json.s(m, "name"), 24).ifBlank { "Profile" }, "pin" to pin,
        "order" to Json.l(m, "order"), "color" to Json.l(m, "color"), "avatar" to Json.s(m, "avatar")?.take(64), pinAt?.let { me.proctor.shieldplayer.sync.Pins.AT to it }))

    // ---------------------------------------------------------------- writing

    fun home(h: Home): ByteArray = Json.obj("f" to "catseye-home", "v" to VERSION, "home" to h.home, "state" to if (h.on) "on" else "stopped", "at" to h.at, "hub" to h.hub).toByteArray()

    /** The file, or null when it's more than another TV would accept. */
    fun tv(t: Tv): ByteArray? {
        if (t.records.size > MAX_RECORDS || t.marks.values.sumOf { it.size } > MAX_MARKS) return null
        val marks = t.marks.entries.joinToString(",", "[", "]") { (k, c) -> Json.obj("k" to k, "c" to c.entries.associate { (code, m) -> code to listOf(m.t, if (m.on) 1 else 0) }) }
        val text = Json.obj("f" to "catseye-tv", "v" to VERSION, "min" to VERSION, "app" to t.app, "home" to t.home, "slot" to t.slot, "gen" to t.gen, "at" to t.at,
            "records" to Json.Raw(t.records.joinToString(",", "[", "]") { Json.recordToJson(it) }), "marks" to Json.Raw(marks)).toByteArray()
        if (text.size > MAX_OPEN) return null
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(text) }
        return out.toByteArray().takeIf { it.size <= MAX_PACKED }
    }

    // ---------------------------------------------------------------- reading

    fun readHome(b: ByteArray): Read<Home> {
        val m = Json.parseObj(String(b)) ?: return Read.Skip("damaged")
        if (m["f"] != "catseye-home") return Read.Skip("not ours")
        // An old app can still tell "stopped" from "on": those two words are for good.
        val state = Json.s(m, "state"); val home = Json.s(m, "home")
        if (home == null || !HEX16.matches(home) || state !in setOf("on", "stopped")) return if ((Json.l(m, "v") ?: 0) > VERSION) Read.TooNew else Read.Skip("damaged")
        return Read.Ok(Home(home, state == "on", Json.l(m, "at") ?: 0, Json.s(m, "hub")))
    }

    fun readTv(b: ByteArray): Read<Tv> {
        if (b.size > MAX_PACKED) return Read.Skip("too big")
        val text = try { open(b) } catch (e: java.io.IOException) { return Read.Skip("damaged") } ?: return Read.Skip("too big")
        if (crowded(text)) return Read.Skip("too many")
        val m = Json.parseObj(text) ?: return Read.Skip("damaged")
        if (m["f"] != "catseye-tv") return Read.Skip("not ours")
        val min = Json.l(m, "min") ?: return Read.Skip("damaged")
        if (min > VERSION) return Read.TooNew
        val home = Json.s(m, "home")?.takeIf { HEX16.matches(it) } ?: return Read.Skip("damaged")
        val slot = Json.s(m, "slot")?.takeIf { HEX16.matches(it) } ?: return Read.Skip("damaged")
        val records = m["records"] as? List<*> ?: return Read.Skip("damaged")
        val marks = m["marks"] as? List<*> ?: emptyList<Any>()
        if (records.size > MAX_RECORDS) return Read.Skip("too many")
        var n = 0
        val got = LinkedHashMap<String, Map<String, Mark>>()
        for (x in marks) {
            val e = x as? Map<*, *> ?: continue
            val c = e["c"] as? Map<*, *> ?: continue
            n += c.size
            if (n > MAX_MARKS) return Read.Skip("too many")
            val k = Json.s(e, "k")?.takeIf { CloudKind.of(it) == CloudKind.MARKS } ?: continue
            val codes = marks(c)
            if (codes.isNotEmpty()) got[k] = codes
        }
        return Read.Ok(Tv(home, slot, Json.l(m, "gen") ?: 0, Json.l(m, "at") ?: 0, Json.s(m, "app").orEmpty().take(20),
            records.mapNotNull { (it as? Map<*, *>)?.let(Json::recordFrom)?.let(::clean) }, got))
    }

    /**
     * More things than any real file holds, counted without building one of them: 6 MB of empty brackets would otherwise be
     * two million objects in a small TV's memory.
     */
    private fun crowded(s: String): Boolean {
        var i = 0; var depth = 0; var boxes = 0; var commas = 0; var items = 0
        while (i < s.length) {
            when (s[i]) {
                '"' -> { i++; while (i < s.length && s[i] != '"') i += if (s[i] == '\\') 2 else 1 }
                '{', '[' -> { depth++; if (++boxes > MAX_BOXES) return true; if (depth == 2) items = 0 }
                '}', ']' -> depth--
                ',' -> { if (++commas > MAX_COMMAS) return true; if (depth == 2 && ++items >= MAX_RECORDS) return true }
            }
            i++
        }
        return false
    }
    // The most records, each an object of four; the most marks, each a list of two; and the lists they're in.
    private const val MAX_BOXES = MAX_RECORDS + MAX_MARKS + 2 * MAX_RECORDS + 100
    private const val MAX_COMMAS = 4 * MAX_RECORDS + 2 * MAX_MARKS + 3 * MAX_RECORDS + 100

    /** Episodes and their marks, as they stand in a file and beside a list. Anything odd is left out. */
    fun marks(c: Map<*, *>?): Map<String, Mark> {
        val codes = LinkedHashMap<String, Mark>()
        for ((code, v) in c.orEmpty()) {
            val a = v as? List<*> ?: continue
            val t = (a.getOrNull(0) as? Number)?.toLong() ?: continue
            val on = when ((a.getOrNull(1) as? Number)?.toInt()) { 1 -> true; 0 -> false; else -> continue }
            if (code is String && markable(code) && t > 0) codes[code] = Mark(t, on)
        }
        return codes
    }

    /** Unpacked, or null past the limit (it stops there, however big the rest is). */
    private fun open(b: ByteArray): String? {
        val out = ByteArrayOutputStream(); val buf = ByteArray(16_384)
        GZIPInputStream(ByteArrayInputStream(b)).use { z -> while (true) { val n = z.read(buf); if (n < 0) break; out.write(buf, 0, n); if (out.size() > MAX_OPEN) return null } }
        return out.toString("UTF-8")
    }
}
