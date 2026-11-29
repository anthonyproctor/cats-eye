package me.proctor.shieldplayer.sync

import me.proctor.shieldplayer.SeriesInfo

/**
 * New episodes for followed shows. A show's episodes are kept as codes ("s02e05"). What a profile has seen is a set
 * of codes, so the difference handles season rollovers and re-ordering. Specials (season 0) are often added to old
 * shows after the fact, so they never count as new.
 */
object NewEpisodes {
    fun code(season: Int, episode: Int) = "s%02de%02d".format(season, episode)

    fun parse(code: String): Pair<Int, Int>? = Regex("""s(\d+)e(\d+)""").matchEntire(code)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }

    fun codes(info: SeriesInfo): List<String> = info.episodes.flatMap { (s, eps) -> eps.map { code(s, it.number) } }.distinct().sortedWith(order)

    private val order = compareBy<String>({ parse(it)?.first ?: 0 }, { parse(it)?.second ?: 0 })

    /** Codes in [latest] the profile hasn't seen, oldest first. Null [seen] means "just followed": nothing is new. */
    fun newCodes(latest: List<String>, seen: Set<String>?): List<String> {
        if (seen == null) return emptyList()
        return latest.filter { it !in seen && (parse(it)?.first ?: 0) > 0 }.sortedWith(order)
    }

    /** The highest regular episode, for "S3:E4" labels. */
    fun latest(latest: List<String>): String? = latest.filter { (parse(it)?.first ?: 0) > 0 }.maxWithOrNull(order)

    /** Due for a check: never checked, or older than [everyMs] (about 6 hours). */
    fun due(checkedAt: Long?, now: Long, everyMs: Long = 6 * 3_600_000L) = checkedAt == null || now - checkedAt >= everyMs

    /** Spread checks out: one show every [gapMs], at most [max] per pass, oldest checks first. */
    fun plan(shows: Map<String, Long?>, now: Long, max: Int = 12): List<String> =
        shows.filter { due(it.value, now) }.entries.sortedBy { it.value ?: 0 }.take(max).map { it.key }
}
