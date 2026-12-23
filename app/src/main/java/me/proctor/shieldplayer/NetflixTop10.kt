package me.proctor.shieldplayer

/**
 * 1.16: "Top 10 on Netflix this week", from Netflix's own weekly Top 10 country file (TSV). Columns, by header name:
 * country_name, country_iso2, week, category ("Films" or "TV"), weekly_rank, show_title, season_title,
 * cumulative_weeks_in_top_10. Only the newest week for one country is kept (at most 10 per category); everything else
 * is read past and dropped, so memory stays tiny however big the file is. Pure and unit tested (NetflixTop10Test).
 */
object NetflixTop10 {
    data class Entry(val tv: Boolean, val rank: Int, val title: String)
    data class Week(val week: String, val entries: List<Entry>)

    const val MIN_SHOWN = 3
    /** A Top 10 film matches a library film at most this many years older than the chart week. */
    const val FILM_YEARS = 3
    const val MAX_LINE = 2_000
    const val MAX_LINES = 2_000_000
    const val MAX_TITLE = 160

    /**
     * Streams [lines] and returns [country]'s newest week, or null when the header is wrong or nothing matched.
     * Bounded: lines past [MAX_LINE] characters are skipped, at most [MAX_LINES] are read.
     */
    fun parse(lines: Sequence<String>, country: String = "US"): Week? {
        val it = lines.iterator()
        if (!it.hasNext()) return null
        val head = it.next().trimStart('\uFEFF').split('\t').map { c -> c.trim().lowercase() }
        val iso = head.indexOf("country_iso2"); val wk = head.indexOf("week"); val cat = head.indexOf("category")
        val rank = head.indexOf("weekly_rank"); val show = head.indexOf("show_title"); val season = head.indexOf("season_title")
        if (listOf(iso, wk, cat, rank, show).any { c -> c < 0 }) return null
        val need = maxOf(iso, wk, cat, rank, show)
        var best: String? = null
        val keep = LinkedHashMap<Pair<Boolean, Int>, Entry>()
        var n = 0
        while (it.hasNext() && n < MAX_LINES) {
            val line = it.next(); n++
            if (line.length > MAX_LINE) continue
            val p = line.split('\t')
            if (p.size <= need || p[iso].trim() != country) continue
            val week = p[wk].trim().takeIf { w -> Regex("\\d{4}-\\d{2}-\\d{2}").matches(w) } ?: continue
            val tv = when (p[cat].trim().lowercase()) { "tv", "tv (english)", "tv (non-english)" -> true; "films", "films (english)", "films (non-english)" -> false; else -> continue }
            val r = p[rank].trim().toIntOrNull()?.takeIf { x -> x in 1..10 } ?: continue
            val raw = p[show].replace(Regex("\\p{Cntrl}"), " ").trim().take(MAX_TITLE).takeIf { s -> s.isNotEmpty() && s != "N/A" }
                ?: p.getOrNull(season)?.trim()?.take(MAX_TITLE)?.takeIf { s -> s.isNotEmpty() && s != "N/A" } ?: continue
            val b = best
            if (b == null || week > b) { best = week; keep.clear() }
            if (week == best) keep.putIfAbsent(tv to r, Entry(tv, r, if (tv) showName(raw) else raw))
        }
        val w = best ?: return null
        return Week(w, keep.values.sortedWith(compareBy({ it.rank }, { if (it.tv) 0 else 1 })))
    }

    private val seasonSuffix = Regex("""(?i)\s*[:\-–]\s*(?:season|series|part|volume|vol\.?|book|chapter|collection)\s+[\w ]{1,20}$|\s*[:\-–]?\s*\(?limited series\)?$|\s*[:\-–]\s*(?:the )?final season$""")

    /** "Wednesday: Season 2" -> "Wednesday"; "Adolescence: Limited Series" -> "Adolescence". */
    fun showName(title: String): String {
        var s = title.trim()
        repeat(2) { s = seasonSuffix.replace(s, "").trim() }
        return s.ifEmpty { title.trim() }
    }

    /**
     * Library tiles for the week's titles, in rank order, with their rank. TV maps to the show; a film to the movie.
     * Same normalizer as the service lists. When two library titles share a name (a remake), the newest wins:
     * a weekly chart is about what's new. Fewer than [MIN_SHOWN] matches: no row.
     */
    fun match(week: Week?, movies: List<Movie>, shows: List<Show>): List<Pair<Tile, Int>> {
        if (week == null) return emptyList()
        val mIdx = movies.groupBy { TitleNorm.norm(it.title) }
        val sIdx = shows.groupBy { TitleNorm.norm(it.title) }
        val out = ArrayList<Pair<Tile, Int>>()
        val seen = HashSet<String>()
        // 1.16.2 (final-1.16.1 M6): the file has no year, so a film only matches a library film from around the
        // chart week (or one with no year to judge by): De Palma's "Obsession" (1976) is not this week's #2.
        val weekYear = week.week.take(4).toIntOrNull()
        fun recent(m: Movie) = weekYear == null || m.year == null || m.year!! >= weekYear - FILM_YEARS
        for (e in week.entries) {
            val n = TitleNorm.norm(e.title); if (n.isEmpty()) continue
            val tile: Tile = if (e.tv) sIdx[n]?.maxByOrNull { it.year ?: 0 }?.let { Tile.Series(it) } ?: continue
                else mIdx[n]?.filter(::recent)?.maxByOrNull { it.year ?: 0 }?.let { Tile.Film(it) } ?: continue
            if (seen.add(tile.key)) out += tile to e.rank
        }
        // Living room review #19: films and TV each have ranks 1 to 10, so the merged row read 1, 1, 2, 2, 3, 3, 4, 6
        // over 11 cards. The row is one list: numbered 1 to 10 in chart order, at most 10.
        return if (out.size < MIN_SHOWN) emptyList() else out.take(10).mapIndexed { i, (t, _) -> t to i + 1 }
    }
}
