package me.proctor.shieldplayer.subs

import me.proctor.shieldplayer.KeyValue
import me.proctor.shieldplayer.TrackPrefs
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** The household subtitle default. */
enum class SubMode { OFF, ON, FOREIGN }

/** What the viewer chose for one movie or one show, remembered across sessions. */
data class SubMemory(val on: Boolean, val language: String?, val fileId: Long?, val offsetMs: Long)

/** Decides whether subtitles start on, and in which language. */
object SmartDefaults {
    data class Decision(val on: Boolean, val language: String)

    /**
     * A remembered choice for this title or show wins. Otherwise the household mode: ON, OFF, or FOREIGN (on when the
     * audio isn't in the preferred language). Unknown audio language counts as not foreign.
     */
    fun decide(mode: SubMode, audioLanguage: String?, preferred: String, memory: SubMemory?): Decision {
        if (memory != null) return Decision(memory.on, memory.language ?: preferred)
        val audio = TrackPrefs.normalize(audioLanguage)
        val on = when (mode) {
            SubMode.ON -> true
            SubMode.OFF -> false
            SubMode.FOREIGN -> audio != null && audio != preferred
        }
        return Decision(on, preferred)
    }
}

/**
 * Counts subtitle downloads per UTC day (OpenSubtitles resets its quota at midnight UTC). When the server reports
 * how many are left, that number wins over the local count.
 */
class DownloadQuota(private val kv: KeyValue, private val now: () -> Long = System::currentTimeMillis, val limit: Int = OpenSubtitles.DAILY_LIMIT) {
    private fun day(ms: Long) = DateTimeFormatter.ISO_LOCAL_DATE.format(Instant.ofEpochMilli(ms).atOffset(ZoneOffset.UTC))
    private val today get() = day(now())

    val used: Int get() = if (kv.get("os_quota_day") == today) kv.get("os_quota_used")?.toIntOrNull() ?: 0 else 0
    private val serverLeft: Int? get() = if (kv.get("os_quota_day") == today) kv.get("os_quota_left")?.toIntOrNull() else null

    val remaining: Int get() = serverLeft ?: (limit - used).coerceAtLeast(0)
    fun canDownload() = remaining > 0

    /** Call after each successful download; [serverRemaining] is the API's "remaining" field when present. */
    fun record(serverRemaining: Int? = null) {
        val t = today
        val n = (if (kv.get("os_quota_day") == t) kv.get("os_quota_used")?.toIntOrNull() ?: 0 else 0) + 1
        kv.put("os_quota_day", t)
        kv.put("os_quota_used", n.toString())
        kv.put("os_quota_left", serverRemaining?.coerceAtLeast(0)?.toString() ?: "")
    }

    /** The server said the quota is spent (HTTP 406 or remaining 0). */
    fun markExhausted() {
        kv.put("os_quota_day", today)
        kv.put("os_quota_left", "0")
    }

    /** "Today's 100 subtitle downloads are used up. More after 7:00 PM." [resetLocal] is the reset time in local words. */
    fun exhaustedMessage(resetLocal: String) = "Today's $limit subtitle downloads are used up. More after $resetLocal."
}

/** Per-movie and per-show subtitle memory, plus the disk cache naming. */
class SubtitleMemoryStore(private val kv: KeyValue) {
    fun get(titleKey: String): SubMemory? {
        val raw = kv.get("submem_$titleKey") ?: return null
        val p = raw.split('|')
        if (p.size < 4) return null
        return SubMemory(p[0] == "1", p[1].ifEmpty { null }, p[2].toLongOrNull(), p[3].toLongOrNull() ?: 0)
    }

    fun put(titleKey: String, m: SubMemory) {
        kv.put("submem_$titleKey", listOf(if (m.on) "1" else "0", m.language.orEmpty(), m.fileId?.toString().orEmpty(), m.offsetMs.toString()).joinToString("|"))
    }

    fun update(titleKey: String, default: SubMemory, change: (SubMemory) -> SubMemory) = put(titleKey, change(get(titleKey) ?: default))

    companion object {
        /** Movies remember per movie; episodes remember per show, so one choice covers the whole series. */
        fun titleKey(kind: Char, movieOrShowId: String) = "$kind:$movieOrShowId"

        /**
         * Disk cache file name for one downloaded file: per title (movie or episode), language and file id, so a
         * download is never repeated. Ids are sanitised so the name is always a plain file name.
         */
        fun cacheName(kind: Char, itemId: String, language: String, fileId: Long): String {
            fun clean(s: String) = s.map { if (it.isLetterOrDigit() || it == '-') it else '_' }.joinToString("").take(60)
            return "${kind}_${clean(itemId)}_${clean(language)}_$fileId.srt"
        }
    }
}
