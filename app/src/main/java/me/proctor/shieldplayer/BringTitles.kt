package me.proctor.shieldplayer

import kotlin.math.ln

/**
 * 1.46: movies and shows for "Bring your favorites" (spec.md "1.46"). Pure Kotlin: a title and its year taken apart, and
 * matched against the movies and shows this profile can see. A title is ticked only when it can mean one thing here;
 * anything else is a question or "not found", never a guess.
 */
object BringTitles {
    const val MAX_TITLES = 300
    const val MAX_LEN = 120
    /** Characters of pasted text read (300 titles of about 53). */
    const val MAX_TEXT = 16_000
    /** Row numbers of titles start here, so one page and one list of questions can hold both kinds. */
    const val ROW_BASE = 1_000

    /** "(2024)", "[2024]", "(2019-2023)", "(2019 - )". */
    private val YEAR = Regex("""[(\[]\s*((?:19|20)\d\d)\s*(?:[-\u2013]\s*(?:\d{4})?\s*)?[)\]]""")
    /** A year cut off by the other app: "(20...", "(2024...". */
    private val CUT_YEAR = Regex("""[(\[]\s*\d{1,4}$""")
    private val DASH_YEAR = Regex("""\s[-\u2013|]\s*((?:19|20)\d\d)$""")
    private val DOTS = Regex("""\s*(?:\u2026|\.{2,})\s*$""")
    private val LIST_NUMBER = Regex("""^\(?\d{1,4}[.)]\s*""")
    private val VERSION_TAGS = setOf("MULTI", "SUB", "SUBS", "SUBBED", "DUB", "DUBBED", "VOST", "VOSTFR", "LATINO", "ENG", "ENGLISH", "DV", "ATMOS")

    private fun tag(w: String) = w in FeedNames.TAGS || w in VERSION_TAGS || w == "GB" || w in FeedNames.COUNTRY

    /**
     * [keys]: spellings that are this title for certain (as written; without a "US |" or "4K -" in front and "(FR)" or "[HD]"
     * behind). [weak]: spellings that may be another title ("The" and "and" dropped, a bracket dropped). [cut]: it ended in
     * "...". [foreign]: a country named by such a tag.
     */
    class Parsed(val words: List<String>, val year: Int?, val cut: Boolean, val keys: List<String>, val weak: List<String>, val foreign: String?)

    fun parse(raw: String, known: Int? = null): Parsed {
        var s = raw.trim()
        var cut = false
        fun dots() { val t = DOTS.replace(s, ""); if (t != s) { s = t; cut = true } }
        dots()
        if (cut) CUT_YEAR.find(s)?.let { s = s.removeRange(it.range).trim(); cut = false } // the title itself was whole
        var year = known
        if (s.indexOf('(') >= 0 || s.indexOf('[') >= 0) YEAR.findAll(s).lastOrNull()?.let { m -> if (m.range.first > 0) { year = year ?: m.groupValues[1].toInt(); s = s.removeRange(m.range).trim(); dots() } }
        if (year == null && s.length > 7 && s.last().isDigit()) DASH_YEAR.find(s)?.let { m -> if (m.range.first > 0) { year = m.groupValues[1].toInt(); s = s.removeRange(m.range).trim() } }
        val f = BringNames.fold(s)
        val words = ArrayList<String>(8); val after = ArrayList<Boolean>(8); val inBracket = ArrayList<Boolean>(8)
        val w = StringBuilder(); var depth = 0
        fun end(sep: Boolean = false) {
            if (w.isNotEmpty()) { words += w.toString().uppercase(java.util.Locale.ROOT); after += sep; inBracket += depth > 0; w.setLength(0) }
            else if (sep && after.isNotEmpty()) after[after.lastIndex] = true
        }
        for (i in f.indices) {
            val c = f[i]
            when {
                c.isLetterOrDigit() -> w.append(c)
                c == '\'' || c == '\u2019' || c == '\u2018' || c == '`' -> {}
                c == '&' -> { end(); w.append("AND"); end() }
                c == '(' || c == '[' || c == '{' -> { end(); depth++ }
                c == ')' || c == ']' || c == '}' -> { end(true); if (depth > 0) depth-- }
                c == ':' || c == '|' -> end(true)
                c == '-' || c == '\u2013' -> end(f.getOrNull(i + 1) == ' ' || f.getOrNull(i - 1) == ' ')
                else -> end()
            }
        }
        end()
        fun key(l: List<String>) = l.joinToString("")
        val keys = LinkedHashSet<String>(); val weak = LinkedHashSet<String>()
        keys += key(words)
        var foreign: String? = null
        // "US | Title", "4K: Title". "IT: Chapter Two" stays findable as written: both spellings count.
        var from = 0
        while (from < words.size - 1 && after[from] && tag(words[from])) { if (words[from] !in FeedNames.TAGS && words[from] !in VERSION_TAGS) foreign = foreign ?: BringNames.country(words[from]); from++ }
        var plain = words.indices.filter { it >= from && !(inBracket[it] && tag(words[it])) }
        words.indices.firstOrNull { it >= from && inBracket[it] && (words[it] == "GB" || words[it] in FeedNames.COUNTRY) }?.let { foreign = foreign ?: BringNames.country(words[it]) }
        if (plain.isEmpty()) plain = words.indices.toList()
        val main = plain.map { words[it] }
        keys += key(main)
        val outside = plain.filter { !inBracket[it] }.map { words[it] }
        for (v in listOf(main, outside)) if (v.isNotEmpty()) {
            weak += key(v)
            val bare = v.filterIndexed { i, x -> x != "AND" && !(i == 0 && v.size > 1 && x in ARTICLES) }
            if (bare.isNotEmpty()) weak += key(bare)
        }
        keys.remove(""); weak -= keys; weak.remove("")
        return Parsed(main, year, cut, keys.toList(), weak.toList(), foreign)
    }
    private val ARTICLES = setOf("THE", "A", "AN")
    internal val COMMON = setOf("THE", "A", "AN", "OF", "AND", "IN", "ON", "TO", "FOR", "AT", "IS", "MY", "WITH", "FROM", "PART", "VOL")

    /** One title a line. Commas and semicolons stay: titles have them ([TitleMatcher.resolve] tells a list on one line apart). */
    fun read(text: String): BringNames.Read = BringNames.read(text, MAX_TITLES, MAX_LEN, MAX_TEXT, titles = true)

    internal fun withoutNumber(line: String): String? = LIST_NUMBER.replace(line, "").trim().takeIf { it.isNotEmpty() && it != line }

    fun label(title: String, year: Int?) = if (year == null) title else "$title ($year)"
}

/**
 * The movies and shows one profile can see. Built once, off the main thread, only when a title is first asked for, and
 * dropped with the screen. Each pair is the item and its section's name.
 */
class TitleMatcher(movies: List<Pair<Movie, String>>, shows: List<Pair<Show, String>>, home: String? = "US") {
    private class Item(val id: String, val title: String, val year: Int?, val tmdb: String?, val show: Boolean, val away: Boolean, val dots: Boolean, val words: List<String>, val section: String,
        /** The whole spelling, when a country in the title is what makes it [away]: typed just so ("IT: Below", "Bureau Nine UK"), it's the one meant. */
        val written: String?,
        /** The country the title itself names ("(UK)", "US |"), and the whole spelling. */
        val country: String?, val raw: String)
    private val home = BringNames.country(home?.uppercase(java.util.Locale.ROOT))
    private val items: Array<Item>
    /** Spelling to item numbers. One number is kept as itself (most titles are listed once), more as a list. */
    private val sure = HashMap<String, Any>(); private val weak = HashMap<String, Any>()
    private val order: Array<String>
    private val vocab = HashMap<String, IntArray>()
    private val byShape = HashMap<Int, List<String>>()

    init {
        val sections = HashMap<String, Boolean>()
        fun away(section: String) = sections.getOrPut(section) { BringNames.sectionCountry(section)?.let { it != this.home } ?: false }
        val out = ArrayList<Item>(movies.size + shows.size)
        val words = HashMap<String, ArrayList<Int>>()
        fun put(m: HashMap<String, Any>, k: String, i: Int) { when (val v = m[k]) { null -> m[k] = i; is Int -> if (v != i) m[k] = arrayListOf(v, i); else -> @Suppress("UNCHECKED_CAST") (v as ArrayList<Int>).let { if (it.last() != i) it += i } } }
        fun add(id: String, title: String, year: Int?, tmdb: String?, show: Boolean, section: String) {
            val p = BringTitles.parse(title, year)
            if (p.keys.isEmpty()) return
            val i = out.size
            out += Item(id, title.trim(), p.year, me.proctor.shieldplayer.sync.NeutralId.tmdb(tmdb), show, p.foreign?.let { it != this.home } ?: away(section), title.trimEnd().let { it.endsWith("...") || it.endsWith("\u2026") }, p.words, section.trim(), p.keys[0].takeIf { p.foreign != null && !away(section) }, p.foreign, p.keys[0])
            p.keys.forEach { put(sure, it, i) }; p.weak.forEach { put(weak, it, i) }
            p.words.toSet().forEach { if (it !in BringTitles.COMMON) words.getOrPut(it) { ArrayList(2) } += i }
        }
        movies.forEach { (m, s) -> add("m:" + m.id, m.title, m.year, m.tmdb, false, s) }
        shows.forEach { (m, s) -> add("s:" + m.id, m.title, m.year, m.tmdb, true, s) }
        items = out.toTypedArray()
        order = sure.keys.toTypedArray().also { it.sort() }
        words.forEach { (k, v) -> vocab[k] = v.toIntArray() }
        vocab.keys.filter { it.length >= 4 && it.none(Char::isDigit) }.groupBy { shape(it[0], it.length) }.forEach { (k, v) -> byShape[k] = v }
    }
    val size get() = items.size

    private fun shape(c: Char, len: Int) = c.code * 64 + len.coerceAtMost(63)
    private fun of(m: Map<String, Any>, k: String): List<Int> = when (val v = m[k]) { null -> emptyList(); is Int -> listOf(v); else -> @Suppress("UNCHECKED_CAST") (v as List<Int>) }

    /**
     * What one line means: usually itself. A list number in front goes when the title isn't written that way ("(500) Days"
     * is, "12. Moana" isn't), and "Moana, Barbie, Dune" on one line is three when that finds more than the line as one.
     */
    fun resolve(line: String): List<Pair<String, BringMatch>> {
        exact(line)?.let { return listOf(line to it) }
        val bare = BringTitles.withoutNumber(line)
        if (bare != null) exact(bare)?.let { return listOf(bare to it) }
        val whole = bare ?: line
        if (whole.any { it == ',' || it == ';' }) {
            val parts = whole.split(',', ';').map { it.trim() }.filter { p -> p.any(Char::isLetterOrDigit) }
            val m = parts.map { it to exact(it) }
            if (parts.size > 1 && m.count { it.second != null } * 2 > parts.size) return m.map { (p, x) -> p to (x ?: near(p)) }
        }
        return listOf(whole to near(whole))
    }

    fun match(line: String): BringMatch = resolve(line).let { r -> if (r.size == 1) r[0].second else near(line) }

    /** By spelling: ticked when it's one title for certain, a question when it's several, null when nothing is spelled so. */
    private fun exact(typed: String): BringMatch? {
        val p = BringTitles.parse(typed)
        if (p.keys.isEmpty()) return BringMatch(null)
        val y = p.year
        val c = p.keys.flatMap { of(sure, it) }.distinct()
        if (c.isNotEmpty()) {
            // Cut short, the words that are left may be the start of a longer title; only one that really ends in dots is itself.
            if (p.cut) {
                val longer = starting(p)
                val all = groups((c + longer).distinct(), p)
                if (y != null) only(all, y)?.let { return BringMatch(it.hit()) }
                if (y == null && all.size == 1 && c.any { items[it].dots }) only(all, null)?.let { return BringMatch(it.hit()) }
                return ask(all, y)
            }
            val g = groups(c, p)
            only(g, y)?.let { return BringMatch(it.hit()) }
            return ask((if (y == null) g else g.filter { it.year == y }).ifEmpty { g }, y)
        }
        if (p.cut) starting(p).takeIf { it.isNotEmpty() }?.let { l ->
            val g = groups(l, p)
            if (y != null) only(g, y)?.let { return BringMatch(it.hit()) }
            return ask(g, y)
        }
        // "2024" at the end with no brackets: a year, unless a title is spelled that way (checked above).
        if (y == null && !p.cut && p.words.size > 1) p.words.last().takeIf { it.length == 4 && (it.startsWith("19") || it.startsWith("20")) && it.all(Char::isDigit) }?.let { d ->
            val t = typed.trim().removeSuffix(d).trim()
            if (t.length < typed.trim().length) exact("$t ($d)")?.let { return it }
        }
        // "The" or "and" missing, or a bracket: the year has to agree too, else it's asked ("Batman" isn't "The Batman").
        val w = (p.weak + p.keys).flatMap { of(weak, it) + of(sure, it) }.distinct()
        if (w.isEmpty()) return null
        val g = groups(w, p)
        if (y != null) only(g, y)?.let { return BringMatch(it.hit()) }
        return ask(g, y)
    }

    /** The one title it can be: of the year given, and of the country given (one that names another, or none, is asked). */
    private fun only(g: List<Group>, y: Int?): Group? = g.filter { (y == null || it.year == y) && it.named }.singleOrNull()?.takeIf { !it.away }

    private fun starting(p: BringTitles.Parsed): List<Int> {
        val out = LinkedHashSet<Int>()
        for (k in p.keys) if (k.length >= 3) {
            var i = order.binarySearch(k).let { if (it < 0) -it - 1 else it }
            while (i < order.size && order[i].startsWith(k) && out.size < 400) { out += of(sure, order[i]); i++ }
        }
        return out.toList()
    }

    /** One title however often it's listed: the same TMDB id, or the same kind and year with no two ids that differ. */
    private inner class Group(val list: ArrayList<Item>, private val typed: BringTitles.Parsed?) {
        /** Of the country typed: the title says the same one, or is spelled exactly so. */
        private fun Item.same() = typed?.foreign != null && (country == typed.foreign || raw == typed.keys[0])
        val named get() = typed?.foreign == null || list.any { it.same() }
        private fun Item.off() = away && !same() && (written == null || typed == null || written !in typed.keys)
        val first get() = list.firstOrNull { it.same() } ?: list.firstOrNull { it.tmdb != null && !it.off() } ?: list.firstOrNull { !it.off() } ?: list[0]
        val year get() = first.year ?: list.firstNotNullOfOrNull { it.year }
        /** Only in another country's list: asked first. */
        val away get() = list.all { it.off() }
        fun hit() = first.let { BringHit(it.id, BringTitles.label(it.title, year), if (it.show) "Show" else "Movie") }
    }

    private fun groups(ids: List<Int>, typed: BringTitles.Parsed? = null): List<Group> {
        val out = ArrayList<Group>()
        val byId = HashMap<String, Group>()
        val (with, without) = ids.map { items[it] }.partition { it.tmdb != null }
        for (it in with) byId.getOrPut((if (it.show) "s" else "m") + it.tmdb) { Group(ArrayList(2), typed).also { g -> out += g } }.list += it
        for (it in without) {
            val same = out.filter { g -> g.first.show == it.show && g.year == it.year && g.first.words == it.words && g.list.none { x -> x.country != null && it.country != null && x.country != it.country } }
            if (same.size == 1) same[0].list += it else out += Group(arrayListOf(it), typed)
        }
        return out
    }

    /** What to pick from. Two that read the same also say which section each is in. */
    private fun apart(g: List<Group>): List<BringHit> = g.map { it.hit() }.let { h ->
        h.mapIndexed { i, x -> if (h.count { it.name == x.name && it.section == x.section } > 1 && g[i].first.section.isNotEmpty()) x.copy(section = "${x.section} \u00B7 ${g[i].first.section}") else x }
    }

    /** At most three, the year asked for (or nearest it) first, then this country's, then the newest. */
    private fun ask(g: List<Group>, year: Int?): BringMatch {
        val l = g.sortedWith(compareBy<Group>({ !it.named }, { if (year == null || it.year == null) 0 else kotlin.math.abs(it.year!! - year) }, { it.away }, { it.first.words.size }, { -(it.year ?: 0) }))
        return BringMatch(null, apart(l.take(3)), (l.size - 3).coerceAtLeast(0))
    }

    /** Titles that share the telling words, or nearly spell them. Always asked. */
    private fun near(typed: String): BringMatch {
        val p = BringTitles.parse(typed)
        val q = p.words.filter { it !in BringTitles.COMMON }.distinct().take(8)
        if (q.isEmpty() || items.isEmpty()) return BringMatch(null)
        val score = HashMap<Int, Float>()
        val rare = ln(1f + items.size)
        var total = 0f
        for ((n, x) in q.withIndex()) {
            val own = vocab[x]
            // The last word of a cut title may be half a word.
            val lists = if (own != null) listOf(own to 1f) else if (p.cut && n == q.lastIndex && x.length >= 3) emptyList() else similar(x).map { vocab[it]!! to 0.8f }
            fun gain(l: IntArray) = ln(1f + items.size.toFloat() / l.size)
            if (lists.isEmpty()) { if (!(p.cut && n == q.lastIndex)) total += rare; continue }
            total += lists.maxOf { gain(it.first) }
            val got = HashSet<Int>()
            for ((l, share) in lists) { val v = gain(l) * share; for (i in l) if (got.add(i)) score[i] = (score[i] ?: 0f) + v }
        }
        // The telling words of the listed title count too: one word of a five-word title is not "nearly" it.
        val top = score.entries.filter { (i, s) -> s >= total * 0.6f && items[i].words.count { w -> w !in BringTitles.COMMON } <= q.size + 2 }
            .sortedByDescending { it.value + (if (p.year != null && items[it.key].year == p.year) rare else 0f) }.take(40)
        if (top.isEmpty()) return BringMatch(null)
        val best = top[0].value
        val g = groups(top.filter { it.value >= best * 0.75f }.map { it.key })
        return BringMatch(null, apart(g.take(3)))
    }

    private fun similar(x: String): List<String> {
        if (x.length < 4 || x.any(Char::isDigit)) return emptyList()
        val max = if (x.length < 7) 1 else 2
        var best = max + 1; var out = ArrayList<String>()
        for (len in x.length - max..x.length + max) for (v in byShape[shape(x[0], len)].orEmpty()) {
            val d = BringNames.edits(x, v, max)
            if (d < best) { best = d; out = arrayListOf(v) } else if (d == best && d <= max && out.size < 5) out += v
        }
        return out
    }
}
