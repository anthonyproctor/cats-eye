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

/**
 * 1.28 (owner 12/7: "build option 1"): Skip Intro learned per show when the file has no intro chapter (most IPTV
 * streams). The viewer's own skip ahead near the start of an episode teaches it: from a spot in the first
 * [LATEST_START_MS], forward [MIN_JUMP_MS] to [MAX_JUMP_MS] (two bursts a few seconds apart count as one). The next
 * episodes offer "Skip intro" from a little before that spot to where the viewer landed. Rewinding right after a
 * learned skip forgets it (it skipped too far). Kept on this TV, newest skip wins, at most [MAX_SHOWS] shows.
 */
object IntroLearn {
    const val LATEST_START_MS = 8 * 60_000L      // cold opens can run several minutes before the titles
    const val MIN_JUMP_MS = 15_000L
    const val MAX_JUMP_MS = 150_000L             // longer than ~2.5 min isn't an intro
    const val LEAD_MS = 5_000L                   // the button shows a little before the spot the viewer skipped from
    const val MERGE_MS = 4_000L                  // a second burst starting this close to where the first landed joins it
    const val UNDO_WINDOW_MS = 20_000L
    const val UNDO_REWIND_MS = 10_000L

    fun looksLikeIntroSkip(fromMs: Long, toMs: Long) = fromMs in 0..LATEST_START_MS && (toMs - fromMs) in MIN_JUMP_MS..MAX_JUMP_MS

    /** Joins a jump to the one before it when it starts where that one landed; otherwise it stands alone. */
    fun merge(last: Pair<Long, Long>?, fromMs: Long, toMs: Long): Pair<Long, Long> =
        if (last != null && toMs > fromMs && kotlin.math.abs(fromMs - last.second) <= MERGE_MS) last.first to toMs else fromMs to toMs

    /** A rewind this soon and this far after a learned skip means it skipped too much. */
    fun undoes(sinceSkipMs: Long, fromMs: Long, toMs: Long) = sinceSkipMs in 0..UNDO_WINDOW_MS && fromMs - toMs >= UNDO_REWIND_MS

    fun chapter(startMs: Long, endMs: Long) = ChapterMark((startMs - LEAD_MS).coerceAtLeast(0), endMs, "Intro")
}

class IntroLearner(private val kv: KeyValue) {
    companion object {
        const val MAX_SHOWS = 200
        private const val KEY = "intro_learned_v1"

        fun decode(s: String?): LinkedHashMap<String, Pair<Long, Long>> {
            val out = LinkedHashMap<String, Pair<Long, Long>>()
            s?.split(';')?.forEach { e ->
                val id = e.substringBefore('=', "").takeIf { it.isNotEmpty() } ?: return@forEach
                val v = e.substringAfter('=').split(',').mapNotNull { it.toLongOrNull() }
                if (v.size == 2 && IntroLearn.looksLikeIntroSkip(v[0], v[1])) out[id] = v[0] to v[1]
            }
            return out
        }

        fun encode(m: Map<String, Pair<Long, Long>>) = m.entries.joinToString(";") { (k, v) -> "$k=${v.first},${v.second}" }
        fun forContext(ctx: Context) = IntroLearner(Prefs.library(ctx))
    }

    private fun clean(id: String) = id.filter { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }.take(64)

    /** The learned intro as a chapter (with the lead), or null. */
    fun learned(showId: String): ChapterMark? = decode(kv.get(KEY))[clean(showId)]?.let { IntroLearn.chapter(it.first, it.second) }

    fun teach(showId: String, fromMs: Long, toMs: Long) {
        if (!IntroLearn.looksLikeIntroSkip(fromMs, toMs)) return
        val id = clean(showId).ifEmpty { return }
        val m = decode(kv.get(KEY)); m.remove(id); m[id] = fromMs to toMs
        while (m.size > MAX_SHOWS) m.remove(m.keys.first())
        kv.put(KEY, encode(m))
    }

    fun forget(showId: String) {
        val m = decode(kv.get(KEY)); if (m.remove(clean(showId)) != null) kv.put(KEY, encode(m))
    }
}

/**
 * 1.30: intros the household hub matched by audio (hub/catseye_intro_job.py). The hub writes one record per episode,
 * `intro/<episode key>` = {"start", "end", "src": "match"} in ms, synced like any other record. The player prefers
 * the file's own chapter markers, then these, then what it learned from the viewer's skips (IntroLearn).
 */
object IntroMatched {
    const val LATEST_START_MS = 10 * 60_000L     // the hub only scans the first 10 minutes
    const val MIN_MS = 10_000L
    const val MAX_MS = 180_000L

    fun key(showKey: String, season: Int, episode: Int) = "intro/" + me.proctor.shieldplayer.sync.NeutralId.episode(showKey, season, episode)

    /** The matched intro as a chapter, or null for a missing, deleted or implausible record. [durationMs] (when known)
     *  must cover the intro's end. */
    fun parse(value: String?, durationMs: Long = 0): ChapterMark? {
        val m = me.proctor.shieldplayer.sync.Json.parseObj(value ?: return null) ?: return null
        val start = me.proctor.shieldplayer.sync.Json.l(m, "start") ?: return null
        val end = me.proctor.shieldplayer.sync.Json.l(m, "end") ?: return null
        if (start < 0 || start > LATEST_START_MS || end - start !in MIN_MS..MAX_MS) return null
        if (durationMs > 0 && end >= durationMs) return null
        return ChapterMark(start, end, "Intro")
    }

    enum class Source { CHAPTER, MATCHED, LEARNED, NONE }

    /** The Skip Intro to offer: the file's chapter markers, then the hub's audio match, then the viewer's learned skip. */
    fun pick(chapter: ChapterMark?, matched: ChapterMark?, learned: ChapterMark?): Pair<ChapterMark?, Source> = when {
        chapter != null -> chapter to Source.CHAPTER
        matched != null -> matched to Source.MATCHED
        learned != null -> learned to Source.LEARNED
        else -> null to Source.NONE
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
