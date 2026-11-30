package me.proctor.shieldplayer

import java.net.URLEncoder

/**
 * 1.16 "Made by" for movies, second source (the owner chose (b), 2026-11-29: "b is fine"): Wikipedia's
 * "List of <service> original films" pages, read as wikitext through the MediaWiki API on en.wikipedia.org.
 * TMDB's company tags miss most streamer films (Netflix especially), so these lists are unioned with them.
 * Pages used (checked 2026-11-29 with the API's search):
 * - Netflix: every "List of Netflix original films (...)" page, found each week by prefix search (2015–2017, 2018 ... 2025,
 *   "since 2026"); the bare "Lists of Netflix original films" index has no table and isn't used.
 * - Prime Video: List of Amazon Prime Video original films. Disney+: List of Disney+ original films.
 * - Max: List of HBO Max original films. Hulu: List of Hulu original films. Apple TV+: List of Apple TV original films.
 * - Peacock: List of Peacock original films. Paramount+: List of Paramount+ original films.
 * Parsing is defensive and pure (WikiOriginalsTest): tables only, title and year per row, rowspans carried, footnotes,
 * sort and sortname templates handled, everything bounded.
 */
object WikiOriginals {
    const val API = "https://en.wikipedia.org/w/api.php"
    /** Wikipedia asks API clients for a descriptive User-Agent. No person, address or device detail in it. */
    val USER_AGENT = AppAgent.UA + " (Android TV media player; weekly read of streaming originals film lists)"
    const val BODY_CAP = 3 * 1024 * 1024
    const val MAX_PAGES = 16
    const val MAX_FILMS = 3_000
    const val MAX_ROWS_PER_PAGE = 2_000

    data class Source(val service: String, val pages: List<String>, val prefix: String? = null)

    val SOURCES = listOf(
        Source("netflix", emptyList(), prefix = "List of Netflix original films"),
        Source("prime", listOf("List of Amazon Prime Video original films")),
        Source("disney", listOf("List of Disney+ original films")),
        Source("max", listOf("List of HBO Max original films")),
        Source("hulu", listOf("List of Hulu original films")),
        Source("appletv", listOf("List of Apple TV original films")),
        Source("peacock", listOf("List of Peacock original films")),
        Source("paramount", listOf("List of Paramount+ original films")),
    )

    fun spec(service: String) = Services.ListSpec(service, false, Services.Mode.ORIGINALS, "wiki", null)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    fun parseUrl(page: String) = "$API?action=parse&format=json&formatversion=2&prop=wikitext&redirects=1&page=" + enc(page)
    fun prefixUrl(prefix: String) = "$API?action=query&format=json&formatversion=2&list=prefixsearch&psnamespace=0&pslimit=30&pssearch=" + enc(prefix)

    /** Page titles from a prefix search that are exactly "<prefix>" or "<prefix> (<years>)". At most [MAX_PAGES]. */
    fun parsePrefix(body: String, prefix: String): List<String> {
        val m = me.proctor.shieldplayer.sync.Json.parseObj(body) ?: return emptyList()
        val list = ((m["query"] as? Map<*, *>)?.get("prefixsearch") as? List<*>).orEmpty()
        val ok = Regex("^" + Regex.escape(prefix) + "( \\([^()]{1,30}\\))?$")
        return list.mapNotNull { (it as? Map<*, *>)?.let { o -> me.proctor.shieldplayer.sync.Json.s(o, "title") } }.filter { ok.matches(it) }.distinct().take(MAX_PAGES)
    }

    /** The wikitext from an action=parse answer (formatversion 2, or 1's "*"). */
    fun wikitextOf(body: String): String? {
        val p = me.proctor.shieldplayer.sync.Json.parseObj(body)?.get("parse") as? Map<*, *> ?: return null
        return when (val w = p["wikitext"]) { is String -> w; is Map<*, *> -> w["*"] as? String; else -> null }
    }

    data class Film(val title: String, val year: Int?)

    private val yearRe = Regex("""(?<![0-9])(19[2-9][0-9]|20[0-9][0-9])(?![0-9])""")

    /** Every table row's film: the Title column (or the first italic cell), and the year from the date column, row, heading or page. */
    fun parseFilms(wikitext: String, pageTitle: String = ""): List<Film> {
        val pageYear = Regex("""\((\d{4})\)$""").find(pageTitle.trim())?.groupValues?.get(1)?.toIntOrNull()
        val text = stripComments(wikitext)
        val out = ArrayList<Film>()
        var headingYear: Int? = null
        var inTable = false
        var titleCol = -1; var dateCol = -1
        var cells = ArrayList<Pair<String, Boolean>>() // raw cell, is header
        val carry = HashMap<Int, Pair<Int, String>>() // column -> rows left, raw text
        var rows = 0
        fun flush() {
            if (cells.isEmpty()) return
            val row = cells; cells = ArrayList()
            if (row.all { it.second }) { // header row: find the columns
                row.forEachIndexed { i, (c, _) ->
                    val h = clean(splitAttrs(c).second).lowercase()
                    if (titleCol < 0 && "title" in h) titleCol = i
                    if (dateCol < 0 && (Regex("premiere|release|date|year").containsMatchIn(h))) dateCol = i
                }
                return
            }
            // Rowspans from earlier rows slot back into their columns.
            val full = ArrayList<String>()
            var src = 0; var col = 0
            while (src < row.size || carry.keys.any { it >= col }) {
                val held = carry[col]
                if (held != null) { full += held.second; if (held.first <= 1) carry.remove(col) else carry[col] = (held.first - 1) to held.second }
                else if (src < row.size) {
                    val (attrs, body) = splitAttrs(row[src].first); src++
                    Regex("""rowspan\s*=\s*"?(\d{1,3})""").find(attrs)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 1 }?.let { carry[col] = (it - 1) to body }
                    full += body
                } else break
                col++
                if (col > 40) break
            }
            if (++rows > MAX_ROWS_PER_PAGE) return
            val titleRaw = full.getOrNull(titleCol)?.takeIf { titleCol >= 0 } ?: full.firstOrNull { "''" in it } ?: return
            val title = clean(titleRaw).takeIf { it.isNotEmpty() && it.length <= Services.MAX_TITLE && yearRe.matchEntire(it) == null } ?: return
            val year = full.getOrNull(dateCol)?.takeIf { dateCol >= 0 }?.let { yearIn(it) }
                ?: full.filterIndexed { i, _ -> i != titleCol }.firstNotNullOfOrNull { yearIn(it) } ?: headingYear ?: pageYear
            out += Film(title, year)
        }
        for (line0 in text.lineSequence()) {
            if (out.size >= MAX_FILMS) break
            val line = line0.trimEnd()
            val heading = Regex("""^=+\s*(.*?)\s*=+$""").find(line.trim())
            when {
                heading != null && !inTable -> { headingYear = yearIn(heading.groupValues[1]) ?: headingYear }
                line.startsWith("{|") -> { inTable = true; titleCol = -1; dateCol = -1; cells.clear(); carry.clear() }
                !inTable -> {}
                line.startsWith("|}") -> { flush(); inTable = false; carry.clear() }
                line.startsWith("|-") -> flush()
                line.startsWith("|+") -> {}
                line.startsWith("!") -> splitCells(line.substring(1), "!!").forEach { cells += it to true }
                line.startsWith("|") -> splitCells(line.substring(1), "||").forEach { cells += it to false }
                cells.isNotEmpty() -> { val (c, h) = cells.removeAt(cells.size - 1); cells += (c + " " + line) to h } // a cell carried onto the next line
            }
        }
        if (inTable) flush()
        return out.distinctBy { TitleNorm.norm(it.title) to it.year }.take(MAX_FILMS)
    }

    private fun yearIn(s: String): Int? = yearRe.find(stripRefs(s))?.groupValues?.get(1)?.toIntOrNull()

    /** Splits at a separator outside [[ ]] and {{ }}. */
    private fun splitCells(s: String, sep: String): List<String> = topLevelSplit(s, sep)

    /** `attrs | content` -> (attrs, content); a cell with no top-level single pipe is all content. */
    private fun splitAttrs(cell: String): Pair<String, String> {
        val parts = topLevelSplit(cell, "|")
        return if (parts.size >= 2 && Regex("""^\s*([a-z-]+\s*=\s*("[^"]*"|\S+)\s*)+$""", RegexOption.IGNORE_CASE).matches(parts[0])) parts[0] to parts.drop(1).joinToString("|") else "" to cell
    }

    private fun topLevelSplit(s: String, sep: String): List<String> {
        val out = ArrayList<String>(); var depthL = 0; var depthT = 0; var start = 0; var i = 0
        while (i < s.length) {
            when {
                s.startsWith("[[", i) -> { depthL++; i += 2; continue }
                s.startsWith("]]", i) -> { depthL = maxOf(0, depthL - 1); i += 2; continue }
                s.startsWith("{{", i) -> { depthT++; i += 2; continue }
                s.startsWith("}}", i) -> { depthT = maxOf(0, depthT - 1); i += 2; continue }
                depthL == 0 && depthT == 0 && s.startsWith(sep, i) && !(sep == "|" && s.startsWith("||", i)) -> { out += s.substring(start, i); i += sep.length; start = i; continue }
            }
            i++
        }
        out += s.substring(start)
        return out
    }

    private fun stripComments(s: String) = s.replace(Regex("(?s)<!--.*?-->"), "")
    private fun stripRefs(s: String) = s.replace(Regex("(?is)<ref[^>/]*/>"), "").replace(Regex("(?is)<ref[^>]*>.*?</ref>"), "")
        .replace(Regex("""(?i)\{\{\s*(efn|refn|r|sfn|cn|citation needed|ref label|note label|notetag)\b[^{}]*\}\}"""), "")

    /** Wikitext cell -> plain title. */
    fun clean(cell: String): String {
        var s = stripRefs(cell)
        // {{sort|key|display}} -> display; {{sortname|First|Last|link?}} -> "First Last"; {{nowrap|x}} / {{lang|xx|x}} -> x.
        repeat(3) {
            s = s.replace(Regex("""\{\{\s*sortname\s*\|([^|{}]*)\|([^|{}]*)(\|[^{}]*)?\}\}""", RegexOption.IGNORE_CASE)) { m -> m.groupValues[1].trim() + " " + m.groupValues[2].trim() }
            s = s.replace(Regex("""\{\{\s*sort\s*\|[^|{}]*\|([^{}]*)\}\}""", RegexOption.IGNORE_CASE)) { it.groupValues[1] }
            s = s.replace(Regex("""\{\{\s*(?:nowrap|nobr|small|abbr)\s*\|([^|{}]*)(\|[^{}]*)?\}\}""", RegexOption.IGNORE_CASE)) { it.groupValues[1] }
            s = s.replace(Regex("""\{\{\s*(?:lang|transl)\s*\|[^|{}]*\|([^|{}]*)(\|[^{}]*)?\}\}""", RegexOption.IGNORE_CASE)) { it.groupValues[1] }
            s = s.replace(Regex("""\{\{[^{}]*\}\}"""), "") // any other template
        }
        s = s.replace(Regex("""\[\[(?:[^\[\]|]*\|)?([^\[\]|]*)\]\]""")) { it.groupValues[1] }
        s = s.replace(Regex("""\[https?://\S+\s+([^\]]*)\]""")) { it.groupValues[1] }
        s = s.replace(Regex("(?i)<br\\s*/?>"), " ").replace(Regex("<[^>]{0,200}>"), "")
        s = s.replace("'''", "").replace("''", "")
        s = s.replace(Regex("""\[(?:\d{1,3}|[a-z]|note \d+)]"""), "").replace(Regex("[†‡*§¤#]+"), "")
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace(Regex("\\p{Cntrl}"), " ")
        return s.replace(Regex("\\s+"), " ").trim().trim('"').trim().take(Services.MAX_TITLE + 1)
    }

    /** Films as list entries for the matcher. Ids are stable made-up negatives' absolute values so they never collide with real use (coverage reads only "on it now"). */
    fun entries(films: List<Film>): List<Services.Entry> = films.take(MAX_FILMS).map { f ->
        val id = ((TitleNorm.norm(f.title) + "|" + (f.year ?: "")).hashCode().toLong() and 0x7fffffffL) + 10_000_000_000L
        Services.Entry(id, f.title.take(Services.MAX_TITLE), null, f.year)
    }
}
