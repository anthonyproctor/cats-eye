package me.proctor.shieldplayer

import java.security.MessageDigest

interface KeyValue {
    fun get(key: String): String?
    fun put(key: String, value: String)
}

/** Favorites and recently watched, per account, as lists of stream ids. */
class LibraryStore(private val kv: KeyValue, account: String) {
    private val favKey = "fav_$account"
    private val recentKey = "recent_$account"

    fun favorites(): List<String> = decode(kv.get(favKey))

    fun isFavorite(id: String) = id in favorites()

    /** Returns true if the channel is now a favorite. */
    fun toggleFavorite(id: String): Boolean {
        val current = favorites()
        val nowFav = id !in current
        kv.put(favKey, encode(if (nowFav) current + id else current - id))
        return nowFav
    }

    fun recents(): List<String> = decode(kv.get(recentKey))

    private val myListKey = "mylist_$account"

    /** My List for movies and shows: keys like "m:123" or "s:45", newest first. Separate from live favorites. */
    fun myList(): List<String> = decode(kv.get(myListKey))

    fun inMyList(key: String) = key in myList()

    /** Returns true if the title is now on My List. */
    fun toggleMyList(key: String): Boolean {
        val cur = myList()
        val now = key !in cur
        kv.put(myListKey, encode(if (now) listOf(key) + cur else cur - key))
        return now
    }

    fun addRecent(id: String) {
        kv.put(recentKey, encode((listOf(id) + recents().filter { it != id }).take(MAX_RECENTS)))
    }

    companion object {
        const val MAX_RECENTS = 10

        /** Stable, non-reversible key for an account so two logins don't share lists. */
        fun accountKey(server: String, username: String): String {
            val d = MessageDigest.getInstance("SHA-256").digest("$server|$username".toByteArray())
            return d.take(8).joinToString("") { "%02x".format(it) }
        }

        private fun encode(ids: List<String>) = ids.joinToString("\n")
        private fun decode(s: String?) = s?.split('\n')?.filter { it.isNotBlank() }?.distinct() ?: emptyList()
    }
}

/** Where you stopped in a movie ('m') or episode ('e'). */
data class ResumePoint(
    val kind: Char,
    val id: String,
    val seriesId: String?,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
    val label: String? = null, // e.g. "S2:E4" for episodes
) {
    val progress: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    /**
     * 1.25.2 (owner: "lets make the distinction"): the next episode of a show whose last-played episode was finished,
     * from the start. An episode at 0 with no length; a played one always has a length, so it can't be confused.
     */
    val isUpNext: Boolean get() = kind == 'e' && positionMs == 0L && durationMs == 0L

    companion object {
        fun upNext(episodeId: String, seriesId: String, label: String, at: Long) = ResumePoint('e', episodeId, seriesId, 0L, 0L, at, label)
    }
}

/** Resume positions per account, newest first, capped. */
class ResumeStore(private val kv: KeyValue, account: String) {
    private val key = "resume_$account"

    fun all(): List<ResumePoint> = kv.get(key)?.split('\n')?.mapNotNull(::decode)?.sortedByDescending { it.updatedAt } ?: emptyList()

    fun get(kind: Char, id: String): ResumePoint? = all().firstOrNull { it.kind == kind && it.id == id }

    /** Positions under 30 s or past 95% clear the entry (not started, or finished). */
    fun save(p: ResumePoint) {
        val old = get(p.kind, p.id)
        // 1.25.2: an up-next entry stays when its episode is opened and left within 30 s.
        if (old?.isUpNext == true && p.positionMs < MIN_MS && (p.durationMs <= 0 || p.progress < DONE)) return
        val rest = all().filterNot { it.kind == p.kind && it.id == p.id }
        val keep = p.isUpNext || (p.positionMs >= MIN_MS && (p.durationMs <= 0 || p.progress < DONE))
        kv.put(key, ((if (keep) listOf(p) else emptyList()) + rest).take(MAX).joinToString("\n", transform = ::encode))
    }

    fun remove(kind: Char, id: String) {
        kv.put(key, all().filterNot { it.kind == kind && it.id == id }.joinToString("\n", transform = ::encode))
    }

    /** Continue Watching: newest first, one entry per series (its latest episode). */
    fun continueWatching(): List<ResumePoint> {
        val seen = HashSet<String>()
        return all().filter { p -> p.kind == 'm' || seen.add(p.seriesId ?: p.id) }
    }

    companion object {
        const val MAX = 60
        const val MIN_MS = 30_000L
        const val DONE = 0.95f

        private fun encode(p: ResumePoint) =
            listOf(p.kind, p.id, p.seriesId ?: "", p.positionMs, p.durationMs, p.updatedAt, (p.label ?: "").replace("|", " ")).joinToString("|")

        private fun decode(line: String): ResumePoint? {
            val f = line.split('|')
            if (f.size !in 6..7 || f[0].length != 1) return null
            return ResumePoint(
                f[0][0], f[1], f[2].ifEmpty { null }, f[3].toLongOrNull() ?: return null, f[4].toLongOrNull() ?: 0,
                f[5].toLongOrNull() ?: 0, f.getOrNull(6)?.ifEmpty { null },
            )
        }
    }
}

/** Salted SHA-256 for the adult-content PIN. Only the hash is stored. */
object PinHash {
    fun hash(pin: String, salt: String): String =
        MessageDigest.getInstance("SHA-256").digest("$salt:$pin".toByteArray()).joinToString("") { "%02x".format(it) }

    fun isValidPin(pin: String) = pin.length == 4 && pin.all { it.isDigit() }
}
