package me.proctor.shieldplayer

import android.content.Context

/**
 * 1.10 player polish, the pure parts (unit tested in PlayerPolishTest):
 * Skip Intro from the file's own chapter markers, when the next-episode card shows (Credits chapter, else what
 * this show has taught us, else 25 s), and which of a person's titles are in the user's own library.
 * No learning from audio or pictures: intro detection is chapter titles only.
 */

/** One chapter marker from the file. [endMs] is -1 when the file didn't say (filled from the next chapter). */
data class ChapterMark(val startMs: Long, val endMs: Long, val title: String)

object Chapters {
    private val INTRO = Regex("""(?i)\b(intro|introduction|opening|opening credits|opening titles|title sequence|main titles?|theme song)\b""")
    private val INTRO_ABBR = Regex("""\bOP\b""")   // anime style, capitals only ("op" is too common a word)
    private val CREDITS = Regex("""(?i)\b(credits|end credits|closing credits|ending|outro|closing)\b""")
    private val CREDITS_ABBR = Regex("""\bED\b""")

    /** Sorted, each with a real end (the next start, or the duration), zero-length ones dropped. */
    fun normalize(marks: List<ChapterMark>, durationMs: Long): List<ChapterMark> {
        val sorted = marks.filter { it.startMs >= 0 }.sortedBy { it.startMs }
        return sorted.mapIndexed { i, m ->
            val nextStart = sorted.getOrNull(i + 1)?.startMs
            val end = when {
                m.endMs > m.startMs -> m.endMs
                nextStart != null -> nextStart
                durationMs > 0 -> durationMs
                else -> -1
            }
            m.copy(endMs = end)
        }.filter { it.endMs > it.startMs }
    }

    fun isIntroTitle(t: String) = INTRO.containsMatchIn(t) || INTRO_ABBR.containsMatchIn(t)
    fun isCreditsTitle(t: String) = (CREDITS.containsMatchIn(t) || CREDITS_ABBR.containsMatchIn(t)) && !isIntroTitle(t)

    /** The intro: a chapter titled like one, 5 s to 4 min long, starting in the first half. */
    fun intro(marks: List<ChapterMark>, durationMs: Long): ChapterMark? = normalize(marks, durationMs).firstOrNull { m ->
        val len = m.endMs - m.startMs
        isIntroTitle(m.title) && len in 5_000..240_000 && (durationMs <= 0 || m.startMs < durationMs / 2)
    }

    /** The end credits: a chapter titled like credits that starts in the second half (the last such one). */
    fun credits(marks: List<ChapterMark>, durationMs: Long): ChapterMark? = normalize(marks, durationMs).lastOrNull { m ->
        isCreditsTitle(m.title) && m.endMs - m.startMs >= 5_000 && (durationMs <= 0 || m.startMs >= durationMs / 2)
    }

    /** Skip Intro shows from the intro's start until 1.5 s before its end. */
    fun showSkip(intro: ChapterMark?, positionMs: Long) = intro != null && positionMs >= intro.startMs && positionMs < intro.endMs - 1_500
}

/** When the next-episode card shows, as time left in the episode. */
object NextCard {
    const val DEFAULT_MS = 25_000L
    const val MIN_MS = 8_000L
    const val MAX_MS = 6 * 60_000L

    /** Credits chapter first, then what this show has taught us, then 25 s. */
    fun showAtRemaining(durationMs: Long, credits: ChapterMark?, learnedMs: Long?): Long {
        if (credits != null && durationMs > 0) return (durationMs - credits.startMs).coerceIn(MIN_MS, MAX_MS)
        if (learnedMs != null) return learnedMs.coerceIn(MIN_MS, MAX_MS)
        return DEFAULT_MS
    }

    /** A "next" press this close to the end says where this show's credits start. Earlier presses teach nothing. */
    fun teaches(remainingMs: Long) = remainingMs in 5_000..MAX_MS
}

/**
 * Per show: the last few "time left when they moved on" readings; the card uses the median once there are two.
 * Bounded: [PER_SHOW] readings a show, [MAX_SHOWS] shows, least recently taught dropped first. Written only when a
 * reading is added (a user action), never on a timer.
 */
class NextCardLearner(private val kv: KeyValue) {
    companion object {
        const val PER_SHOW = 5
        const val MAX_SHOWS = 200
        private const val KEY = "nextcard_v1"

        fun decode(s: String?): LinkedHashMap<String, List<Long>> {
            val out = LinkedHashMap<String, List<Long>>()
            s?.split(';')?.forEach { e ->
                val id = e.substringBefore('=', "").takeIf { it.isNotEmpty() } ?: return@forEach
                val v = e.substringAfter('=').split(',').mapNotNull { it.toLongOrNull() }.takeLast(PER_SHOW)
                if (v.isNotEmpty()) out[id] = v
            }
            return out
        }

        fun encode(m: Map<String, List<Long>>) = m.entries.joinToString(";") { (k, v) -> k + "=" + v.joinToString(",") }

        /** Adds a reading; the show moves to the newest end; the oldest shows go past [MAX_SHOWS]. */
        fun add(m: LinkedHashMap<String, List<Long>>, showId: String, remainingMs: Long): LinkedHashMap<String, List<Long>> {
            val list = (m.remove(showId).orEmpty() + remainingMs).takeLast(PER_SHOW)
            m[showId] = list
            while (m.size > MAX_SHOWS) m.remove(m.keys.first())
            return m
        }

        fun median(v: List<Long>): Long? {
            if (v.size < 2) return null
            val s = v.sorted()
            return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
        }

        fun forContext(ctx: Context) = NextCardLearner(Prefs.library(ctx))
    }

    /** Show ids are provider ids; keep only safe characters so a key can't break the encoding. */
    private fun clean(id: String) = id.filter { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }.take(64)

    fun learned(showId: String): Long? = median(decode(kv.get(KEY))[clean(showId)].orEmpty())

    fun teach(showId: String, remainingMs: Long) {
        if (!NextCard.teaches(remainingMs)) return
        val id = clean(showId).ifEmpty { return }
        kv.put(KEY, encode(add(decode(kv.get(KEY)), id, remainingMs)))
    }
}

/** A person's titles (from TMDB) that are in the user's own library. */
object CastMatch {
    data class Credit(val tv: Boolean, val tmdbId: String?, val title: String, val year: Int?)
    sealed interface Hit { val title: String
        data class Film(val movie: Movie) : Hit { override val title get() = movie.title }
        data class Series(val show: Show) : Hit { override val title get() = show.title }
    }

    fun norm(s: String) = Vod.cleanTitle(s).lowercase().replace("&", "and").replace(Regex("[^a-z0-9]+"), " ").trim()

    /**
     * TMDB id first (when the provider sends it), else the title with the year within one (or no year on
     * either side). Movies only match movies and shows only shows. Skips [excludeId] (the title playing now).
     */
    fun inLibrary(credits: List<Credit>, movies: List<Movie>, shows: List<Show>, excludeId: String? = null, limit: Int = 30): List<Hit> {
        val byMovieTmdb = movies.filter { it.tmdb != null }.associateBy { it.tmdb }
        val byShowTmdb = shows.filter { it.tmdb != null }.associateBy { it.tmdb }
        val moviesByTitle = movies.groupBy { norm(it.title) }
        val showsByTitle = shows.groupBy { norm(it.title) }
        fun yearOk(a: Int?, b: Int?) = a == null || b == null || kotlin.math.abs(a - b) <= 1
        val out = LinkedHashMap<String, Hit>()
        for (c in credits) {
            if (out.size >= limit) break
            val hit: Hit? = if (c.tv) {
                (c.tmdbId?.let { byShowTmdb[it] } ?: showsByTitle[norm(c.title)]?.firstOrNull { yearOk(it.year, c.year) })?.let { Hit.Series(it) }
            } else {
                (c.tmdbId?.let { byMovieTmdb[it] } ?: moviesByTitle[norm(c.title)]?.firstOrNull { yearOk(it.year, c.year) })?.let { Hit.Film(it) }
            }
            if (hit == null) continue
            val id = when (hit) { is Hit.Film -> "m" + hit.movie.id; is Hit.Series -> "s" + hit.show.id }
            if (excludeId != null && id == excludeId) continue
            out.putIfAbsent(id, hit)
        }
        return out.values.toList()
    }
}

/** 1.17 player bar text and chapter ticks. Pure, so tests pin the wording. */
object PlayerTimes {
    /** "38 min left · Ends 10:42 PM" (24 hour: "Ends 22:42"). Under a minute left: "Ends now". */
    fun leftAndEnds(positionMs: Long, durationMs: Long, nowMs: Long, is24: Boolean, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
        val leftMs = (durationMs - positionMs).coerceAtLeast(0)
        val left = Looks.timeLeft(positionMs, durationMs) ?: return "Ends now"
        val end = java.time.Instant.ofEpochMilli(nowMs + leftMs).atZone(zone)
        val f = java.time.format.DateTimeFormatter.ofPattern(if (is24) "H:mm" else "h:mm a", java.util.Locale.US)
        return "$left · Ends ${end.format(f)}"
    }

    /** Where chapter starts fall on the bar (0..1), skipping the very start and anything in the last 1%. */
    fun chapterTicks(marks: List<ChapterMark>, durationMs: Long): List<Float> {
        if (durationMs <= 0 || marks.size < 2) return emptyList()
        return marks.map { it.startMs.toFloat() / durationMs }.filter { it > 0.005f && it < 0.99f }.distinct().sorted()
    }
}
