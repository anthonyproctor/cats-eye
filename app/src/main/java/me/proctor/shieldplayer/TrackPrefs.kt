package me.proctor.shieldplayer

import java.util.Locale

/** What the player should pick before the viewer chooses anything. */
data class TrackDefaults(val audioLanguage: String, val subtitlesOff: Boolean, val subtitleLanguage: String?)

/**
 * Audio and subtitle preferences: English audio and subtitles off unless the viewer picked something
 * else last time; the last pick is remembered by language (not by track number, which changes per title).
 */
object TrackPrefs {
    const val OFF = "off"

    fun defaults(savedAudio: String?, savedSubtitle: String?): TrackDefaults {
        val audio = savedAudio?.takeIf { it.isNotBlank() } ?: "en"
        val sub = savedSubtitle?.takeIf { it.isNotBlank() && it != OFF }
        return TrackDefaults(audio, sub == null, sub)
    }

    /** "English", "Español (5.1)", "Commentary", or "Track 2" when nothing better is known. */
    fun label(language: String?, label: String?, channels: Int, index: Int): String {
        val base = label?.trim()?.takeIf { it.isNotEmpty() }
            ?: language?.takeIf { it.isNotBlank() && it != "und" }?.let { lang ->
                Locale.forLanguageTag(lang).let { it.getDisplayLanguage(it) }.takeIf { it.isNotBlank() && it != lang }
                    ?.replaceFirstChar { c -> c.titlecase(Locale.ROOT) }
            }
            ?: "Track ${index + 1}"
        val ch = when {
            channels >= 8 -> " (7.1)"
            channels >= 6 -> " (5.1)"
            else -> ""
        }
        return base + ch
    }

    /** Normalised language for storing ("eng" and "en-US" both become "en"). */
    fun normalize(language: String?): String? {
        val raw = language?.trim()?.takeIf { it.isNotBlank() && it != "und" } ?: return null
        val l = Locale.forLanguageTag(raw.replace('_', '-')).language.ifBlank { raw.lowercase(Locale.ROOT) }
        if (l.length != 3) return l
        // ISO 639-2 ("eng", "spa") to ISO 639-1 ("en", "es"); "fre"/"ger" style bibliographic codes too.
        val bib = mapOf("fre" to "fr", "ger" to "de", "dut" to "nl", "chi" to "zh", "cze" to "cs", "gre" to "el", "per" to "fa", "rum" to "ro", "slo" to "sk", "wel" to "cy", "alb" to "sq", "arm" to "hy", "baq" to "eu", "bur" to "my", "geo" to "ka", "ice" to "is", "mac" to "mk", "mao" to "mi", "may" to "ms", "tib" to "bo")
        bib[l]?.let { return it }
        return Locale.getISOLanguages().firstOrNull { runCatching { Locale(it).isO3Language }.getOrNull() == l } ?: l
    }
}

/**
 * Living room 1.17 #8: the player's subtitle list had 36 rows of "Track 1 ... Track 36" before "Find online
 * subtitles" (46 Downs). Tracks are named by language, a track with a language this TV can't name shows
 * "Track N (code)", and tracks that would read the same are collapsed into one row (the first of them).
 */
object SubtitleList {
    /** One embedded text track: its language, label, and whether it's forced or closed captions ([cc] is the CC label). */
    data class In(val language: String?, val label: String?, val forced: Boolean, val cc: String? = null)
    /** A row: what it says, which input (index into the list) it selects, and every input that reads the same. */
    data class Row(val label: String, val index: Int, val members: List<Int>) { val count get() = members.size }

    fun rows(tracks: List<In>): List<Row> {
        val named = tracks.mapIndexed { i, t -> i to name(t, i) }
        val groups = LinkedHashMap<String, MutableList<Int>>()
        named.forEach { (i, label) -> groups.getOrPut(label) { ArrayList() } += i }
        return groups.map { (label, idx) -> Row(if (idx.size > 1 && label.startsWith("Unnamed")) "$label (${idx.size} in this file)" else label, idx.first(), idx.toList()) }
    }

    private fun name(t: In, i: Int): String {
        t.cc?.let { return it }
        val lang = t.language?.trim()?.takeIf { it.isNotEmpty() && !it.equals("und", true) && !it.equals("unknown", true) }
        val base = t.label?.trim()?.takeIf { it.isNotEmpty() && !Regex("(?i)track ?\\d+|subtitle ?\\d*|\\d+").matches(it) }
            ?: lang?.let { l -> TrackPrefs.label(l, null, 0, i).takeIf { !it.startsWith("Track ") } }
            ?: lang?.let { "Track ${i + 1} ($it)" }
            ?: "Unnamed track"
        return if (t.forced) "$base (forced)" else base
    }
}
