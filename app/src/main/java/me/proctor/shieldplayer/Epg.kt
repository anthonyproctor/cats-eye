package me.proctor.shieldplayer

import java.io.ByteArrayOutputStream

data class EpgEntry(val title: String, val start: Long, val stop: Long) // epoch seconds

data class NowNext(val now: EpgEntry?, val next: EpgEntry?) {
    val isEmpty get() = now == null && next == null
}

/** Parses Xtream get_short_epg replies. Never throws; bad data means "no guide". */
object Epg {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    /** Tolerant base64 (standard or URL-safe, padding optional). Returns null if it isn't base64. */
    fun decodeBase64(input: String): String? {
        val out = ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (raw in input) {
            if (raw.isWhitespace() || raw == '=') continue
            val c = when (raw) { '-' -> '+'; '_' -> '/'; else -> raw }
            val v = ALPHABET.indexOf(c)
            if (v < 0) return null
            buffer = (buffer shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buffer shr bits) and 0xFF)
                buffer = buffer and ((1 shl bits) - 1)
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun looksLikeText(s: String) =
        s.isNotBlank() && s.none { it == '\uFFFD' || (Character.isISOControl(it) && it != '\n') }

    private fun long(v: Any?): Long? = when (v) {
        is Long -> v
        is Double -> v.toLong()
        is String -> v.trim().toLongOrNull()
        else -> null
    }

    fun parseShortEpg(json: String?): List<EpgEntry> {
        if (json.isNullOrBlank()) return emptyList()
        val root = try { MiniJson.parse(json) } catch (e: Exception) { return emptyList() }
        val list = (root as? Map<*, *>)?.get("epg_listings") as? List<*> ?: return emptyList()
        return list.mapNotNull { item ->
            val m = item as? Map<*, *> ?: return@mapNotNull null
            val rawTitle = m["title"] as? String ?: return@mapNotNull null
            val title = (decodeBase64(rawTitle)?.takeIf { looksLikeText(it) } ?: rawTitle).trim()
            val start = long(m["start_timestamp"]) ?: return@mapNotNull null
            val stop = long(m["stop_timestamp"]) ?: long(m["end_timestamp"]) ?: return@mapNotNull null
            if (title.isEmpty() || stop <= start) null else EpgEntry(title, start, stop)
        }.sortedBy { it.start }
    }

    fun nowNext(entries: List<EpgEntry>, nowSec: Long): NowNext {
        val now = entries.firstOrNull { it.start <= nowSec && nowSec < it.stop }
        val after = now?.stop ?: nowSec
        val next = entries.firstOrNull { it !== now && it.start >= after }
        return NowNext(now, next)
    }
}
