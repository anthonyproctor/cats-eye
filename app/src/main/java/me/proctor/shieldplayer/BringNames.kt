package me.proctor.shieldplayer

import me.proctor.shieldplayer.sync.NeutralId
import java.text.Normalizer
import kotlin.math.ln

/**
 * 1.45 "Bring your favorites" (spec.md "1.45"): Android won't let one app read another's lists, so people type or paste
 * the names of the channels they watched. Pure Kotlin, no Android: reading the list, cleaning names and matching them
 * against this person's own visible channels. The caller passes only channels the profile can see, so a hidden or
 * PIN-locked channel is simply not found, like any other name.
 */
object BringNames {
    const val MAX_NAMES = 200
    const val MAX_LEN = 60
    /** Characters of pasted text read; the rest is dropped (200 names of 60). */
    const val MAX_TEXT = 12_000

    /** What was read from the text: [names] in order, and whether anything was left out for the limits. */
    data class Read(val names: List<String>, val cut: Boolean)

    private const val BULLETS = "\u2022*\u00B7\u25AA\u25E6\u25CF\u25CB\u25A0\u25A1\u2610\u2611\u2713\u2714\u2705>\u2013\u2014-"

    /** Where a line's name starts, past bullets, "[x]" and list numbers ("1." "2)" "(3)"). One pass, whatever is pasted. */
    private fun nameStart(s: String, numbers: Boolean = true): Int {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.isWhitespace() || c in BULLETS) { i++; continue }
            if (c == '[') {
                val e = if (s.getOrNull(i + 1) == ']') i + 1 else if (s.getOrNull(i + 1)?.let { it in " xX" } == true && s.getOrNull(i + 2) == ']') i + 2 else return i
                i = e + 1; continue
            }
            if (!numbers) return i
            var d = if (c == '(') i + 1 else i
            val first = d
            while (d < s.length && d - first < 4 && s[d] in '0'..'9') d++
            if (d == first || (s.getOrNull(d) != '.' && s.getOrNull(d) != ')')) return i
            val after = s.getOrNull(d + 1)
            if (after != null && !after.isWhitespace() && !after.isLetter()) return i
            i = d + 1
        }
        return i
    }
    private val SPACES = Regex("\\s+")

    /**
     * One per line, or separated by commas or semicolons. Blank lines, bullets, list numbers and repeats don't count.
     * [titles] (1.46): movies and shows, one per line only, with digits enough for a name ("1917") and list numbers left on.
     */
    fun read(text: String, max: Int = MAX_NAMES, maxLen: Int = MAX_LEN, maxText: Int = MAX_TEXT, titles: Boolean = false): Read {
        var cut = text.length > maxText
        val s = StringBuilder(minOf(text.length, maxText))
        for (c in text.take(maxText)) when {
            c == '\n' || c == '\r' || (!titles && (c == ',' || c == ';')) -> s.append('\n')
            c == '\t' -> s.append(' ')
            // Nothing invisible gets through: controls, zero-width and direction marks.
            Character.getType(c).let { it == Character.CONTROL.toInt() || it == Character.FORMAT.toInt() } -> {}
            else -> s.append(c)
        }
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        for (line in s.split('\n')) {
            val n = SPACES.replace(line.substring(nameStart(line, !titles)), " ").trim().take(maxLen).trimEnd { it.isWhitespace() || it.isHighSurrogate() }
            if (n.none { it.isLetter() || (titles && it.isDigit()) } || !seen.add(n.lowercase())) continue
            if (out.size == max) { cut = true; break }
            out += n
        }
        return Read(out, cut)
    }

    /** A channel name taken apart: its [words] (upper case, no accents, no quality tags) and its [country], if named. */
    class Clean(val words: List<String>, val country: String?) { val key: String = words.joinToString("") }

    private val PREFIXES = setOf("VIP", "PRIME", "LIVE")
    private val HOME_DASH = setOf("US", "USA", "UK", "CA")
    private val DIGITS = mapOf("ONE" to "1", "TWO" to "2", "THREE" to "3", "FOUR" to "4", "FIVE" to "5", "SIX" to "6", "SEVEN" to "7", "EIGHT" to "8", "NINE" to "9")
    private val SAME = mapOf("PACIFIC" to "WEST", "WESTERN" to "WEST", "EASTERN" to "EAST", "NETWK" to "NETWORK", "NTWK" to "NETWORK", "NET" to "NETWORK",
        "CHNL" to "CHANNEL", "CHAN" to "CHANNEL", "CH" to "CHANNEL")
    internal val REGIONS = setOf("EAST", "WEST")

    fun country(c: String?): String? = when (c) { "USA" -> "US"; "CAN" -> "CA"; "GB" -> "UK"; "EN" -> null; else -> c }
    /** [FeedNames.COUNTRY] plus GB, which a TV set to the United Kingdom calls itself. */
    private val COUNTRY = FeedNames.COUNTRY + "GB"
    private val LANGUAGE = mapOf("FRENCH" to "FR", "FRANCE" to "FR", "SPANISH" to "ES", "SPAIN" to "ES", "GERMAN" to "DE", "GERMANY" to "DE", "ITALIAN" to "IT", "ITALY" to "IT",
        "PORTUGUESE" to "PT", "PORTUGAL" to "PT", "DUTCH" to "NL", "GREEK" to "GR", "GREECE" to "GR", "TURKISH" to "TR", "TURKEY" to "TR", "POLISH" to "PL", "SWEDISH" to "SE",
        "NORWEGIAN" to "NO", "DANISH" to "DK", "FINNISH" to "FI", "CANADA" to "CA", "CANADIAN" to "CA", "MEXICO" to "MX", "MEXICAN" to "MX", "BRAZIL" to "BR", "BRAZILIAN" to "BR",
        "IRELAND" to "IE", "IRISH" to "IE", "SCOTLAND" to "UK", "SCOTTISH" to "UK", "AUSTRALIA" to "AU", "AUSTRALIAN" to "AU")

    /** The country a section is for: "UK| NEWS", "ENGLISH (UK)", "SPANISH". Null when it doesn't say (or only says English). */
    fun sectionCountry(section: String): String? {
        val c = clean(section.take(200))
        return c.country ?: c.words.firstOrNull { it == "US" || it == "USA" || it == "UK" || it == "GB" }?.let(::country)
            ?: SectionPrefix.of(section)?.let { p -> if (p in COUNTRY) country(p) else if (p == "ENGLISH" || p !in SectionPrefix.LANGUAGE_WORDS) null else LANGUAGE[p] ?: p }
    }

    /** Letters outside plain ASCII: small raised tags ("ᴴᴰ") become their own word, accents go. */
    internal fun fold(raw: String): String {
        if (raw.all { it.code < 0x80 }) return raw
        val sb = StringBuilder(raw.length + 8)
        var raised = false
        for (c in raw) {
            val r = Character.getType(c) == Character.MODIFIER_LETTER.toInt() || c in '\u2070'..'\u209C' || c in "\u00B2\u00B3\u00B9"
            if (r != raised) { sb.append(' '); raised = r }
            sb.append(c)
        }
        val d = Normalizer.normalize(sb, Normalizer.Form.NFKD)
        return buildString(d.length) { for (c in d) if (Character.getType(c) != Character.NON_SPACING_MARK.toInt()) append(c) }
    }

    /**
     * No regex here: this runs once for every channel in the lineup on a slow box.
     * [after]: 2 when a ":" "|" or closing bracket follows the word, 1 for a dash with a space, 0 for nothing.
     */
    fun clean(raw: String): Clean {
        val s = fold(raw)
        val words = ArrayList<String>(6); val after = ArrayList<Int>(6); val inBracket = ArrayList<Boolean>(6)
        val w = StringBuilder()
        var depth = 0
        fun end(sep: Int) {
            if (w.isNotEmpty()) { words += w.toString().uppercase(java.util.Locale.ROOT); after += sep; inBracket += depth > 0; w.setLength(0) }
            else if (after.isNotEmpty() && sep > after.last()) after[after.lastIndex] = sep
        }
        for (i in s.indices) {
            val c = s[i]
            when {
                c.isLetterOrDigit() -> w.append(c)
                c == '\'' || c == '\u2019' || c == '`' -> {}
                c == '.' && w.isNotEmpty() && s.getOrNull(i + 1)?.isLetterOrDigit() == true -> {} // "A.M.C.", "H.265"
                c == '&' -> { end(0); w.append("AND"); end(0) }
                // "AMC+" is AMC Plus, "ITV +1" and "ITV HD+1" the hour-later channel; "FHD+" is only a tag.
                c == '+' -> {
                    end(0)
                    var d = i + 1
                    while (d < s.length && s[d] == ' ') d++
                    if (s.getOrNull(d)?.isDigit() == true || (words.isNotEmpty() && words.last() !in FeedNames.TAGS)) { w.append("PLUS"); end(0) }
                }
                c == ':' || c == '|' -> end(2)
                c == '(' || c == '[' || c == '{' -> { end(0); depth++ }
                c == ')' || c == ']' || c == '}' -> { end(2); if (depth > 0) depth-- }
                c == '-' || c == '\u2013' -> end(if (s.getOrNull(i + 1) == ' ' || s.getOrNull(i - 1) == ' ') 1 else if (w.toString().uppercase(java.util.Locale.ROOT) in HOME_DASH) 1 else 0)
                else -> end(0)
            }
        }
        end(0)
        // "US:", "US |", "[US]", "US - ", "VIP | US:" in front.
        var country: String? = null
        var from = 0
        while (from < words.size - 1 && after[from] > 0) {
            val x = words[from]
            if (x in COUNTRY && country == null) country = country(x) else if (x !in PREFIXES && x !in FeedNames.TAGS && x !in COUNTRY) break
            from++
        }
        val out = ArrayList<String>(words.size - from)
        var i = from
        while (i < words.size) {
            val x = words[i]
            val next = words.getOrNull(i + 1)
            when {
                x in FeedNames.TAGS -> if (x in FeedNames.NUMBERED && next != null && next.length <= 2 && next.all { it.isDigit() }) i++
                inBracket[i] && x in COUNTRY && words.size > 1 -> if (country == null) country = country(x)
                else -> out += (if (out.isNotEmpty()) DIGITS[x] else null) ?: SAME[x] ?: x
            }
            i++
        }
        // A bare country at the end ("ESPN US"), when something with letters is left ("5 USA" stays whole).
        if (country == null && out.size > 1 && out.last() in COUNTRY && out.subList(0, out.size - 1).any { p -> p.any { it.isLetter() } })
            country = country(out.removeAt(out.lastIndex))
        return Clean(if (out.isEmpty()) words else out, country)
    }

    /** Names people use for the same channel, as [Clean.key]s without "Channel", "Network" or "TV". */
    private val ALIAS: Map<String, String> = listOf(
        "FOXSPORTS1 FS1", "ESPNNEWS ESPNEWS", "FOXSPORTS2 FS2", "AANDE AE", "NATIONALGEOGRAPHIC NATGEO", "NATIONALGEOGRAPHICWILD NATGEOWILD", "COMEDYCENTRAL COMEDY",
        "TURNERCLASSICMOVIES TCM", "HOMEANDGARDEN HGTV", "INVESTIGATIONDISCOVERY ID", "SYFY SCIFI", "OPRAHWINFREY OWN", "BIGTEN BTN BIG10", "SEC SECN",
        "ACC ACCN", "CBSSPORTS CBSSN", "NFL NFLN", "NFLREDZONE REDZONE", "MSNBC MSNOW", "NICKELODEON NICK", "GAMESHOW GSN", "WEATHER TWC", "FXMOVIE FXM",
        "FOXBUSINESS FBN", "CARTOON CN", "EENTERTAINMENT E", "HEADLINENEWS HLN", "SHOWTIME SHO", "PARAMOUNTPLUS PPLUS", "TRUTV TRU", "BLACKENTERTAINMENT BET",
        "THECW CW", "AMERICANMOVIECLASSICS AMC",
    ).flatMap { g -> val k = g.split(' '); k.map { it to k[0] } }.toMap()
    private val FILLER = setOf("CHANNEL", "NETWORK", "TV", "HDTV")

    /** The [Clean.key] with "The", "Channel", "Network" and "TV" gone and short forms spelled one way. East and West stay. */
    fun loose(c: Clean): String {
        var ws = if (c.words.size > 1 && c.words[0] == "THE") c.words.drop(1) else c.words
        val region = ws.filter { it in REGIONS }.takeIf { it.size < ws.size }.orEmpty()
        val body = ws.filterIndexed { i, x -> x !in region && (i == 0 || x !in FILLER) }.joinToString("")
        ws = region
        return (ALIAS[body] ?: body) + (if (ws.isEmpty()) "" else "|" + ws.first())
    }

    /** Networks whose name alone could mean any of many local stations. */
    internal val LOCAL_NETWORKS = setOf("ABC", "CBS", "NBC", "FOX", "PBS", "CW", "ION", "UNIVISION", "TELEMUNDO")
    /** Words after a network's name that make it a national channel, not a station. */
    internal val NATIONAL = setOf("SPORTS", "NEWS", "BUSINESS", "DEPORTES", "WEATHER", "SOCCER", "COLLEGE", "MOVIES", "MOVIE", "LIFE", "NOW", "GOLF", "KIDS", "COMEDY",
        "UNIVERSO", "GOLD", "REALITY", "CRIME", "SPORT", "PLUS", "FAMILY", "CLASSICS", "CINEMA", "SERIES", "NATION", "HISTORY", "NATURE", "CRICKET", "LEAGUE", "SPECIAL", "PRESENTS")

    /** Edits (one letter added, dropped, changed or two swapped) between [a] and [b], or more than [max]. */
    fun edits(a: String, b: String, max: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > max) return max + 1
        var p2 = IntArray(b.length + 1); var p1 = IntArray(b.length + 1) { it }; var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            var best = i
            for (j in 1..b.length) {
                val same = a[i - 1] == b[j - 1]
                var v = minOf(p1[j] + 1, cur[j - 1] + 1, p1[j - 1] + if (same) 0 else 1)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) v = minOf(v, p2[j - 2] + 1)
                cur[j] = v
                if (v < best) best = v
            }
            if (best > max) return max + 1
            val t = p2; p2 = p1; p1 = cur; cur = t
        }
        return p1[b.length]
    }
}

/** One channel offered for a typed name: what the screens show, never an address. */
data class BringHit(val id: String, val name: String, val section: String)

/** The answer for one typed name. [found]: sure enough to tick. Else [options] (up to 3) to pick from, or none. */
data class BringMatch(val found: BringHit?, val options: List<BringHit> = emptyList(), val more: Int = 0)

/**
 * The channels one profile can see, ready to be matched. Built once when the step opens, off the main thread, and dropped
 * when it closes. [home]: this TV's country; [city]: from its time zone ("Denver"), only to order the local stations.
 * [record] and [feeds] (how many feeds an entry stands for) pick the best one when a channel is listed more than once.
 */
class BringMatcher(
    channels: List<Pair<Channel, String>>,
    home: String? = "US",
    city: String? = null,
    private val record: (String) -> FeedRecord? = { null },
    private val feeds: (String) -> Int = { 1 },
) {
    private val home = BringNames.country(home?.uppercase(java.util.Locale.ROOT))
    private val city = city?.let { BringNames.clean(it).words }.orEmpty()
    private val items = channels.distinctBy { it.first.streamId }
    private val n = items.size
    private val clean: Array<BringNames.Clean>
    private val country: Array<String?>
    private val byKey = HashMap<String, IntArray>(n * 2)
    private val byLoose = HashMap<String, IntArray>(n * 2)
    private val vocab = HashMap<String, Int>(n)
    private val words: Array<String>
    /** Which channels have a word: `posts[start[w] until start[w+1]]`. */
    private val start: IntArray
    private val posts: IntArray
    private val byLength: Map<Int, List<Int>>
    /** Working space for [close], one score a channel. */
    private val score = FloatArray(n)

    val size get() = n

    init {
        val sections = HashMap<String, String?>()
        clean = Array(n) { BringNames.clean(items[it].first.name) }
        country = Array(n) { i ->
            clean[i].country ?: sections.getOrPut(items[i].second) { BringNames.sectionCountry(items[i].second) }
        }
        fun add(m: HashMap<String, IntArray>, k: String, i: Int) { val a = m[k]; m[k] = if (a == null) intArrayOf(i) else a.copyOf(a.size + 1).also { it[a.size] = i } }
        val ids = arrayOfNulls<IntArray>(n)
        var total = 0
        for (i in 0 until n) {
            val c = clean[i]
            if (c.key.isNotEmpty()) { add(byKey, c.key, i); add(byLoose, BringNames.loose(c), i) }
            val ws = c.words.distinct()
            ids[i] = IntArray(ws.size) { vocab.getOrPut(ws[it]) { vocab.size } }
            total += ws.size
        }
        words = arrayOfNulls<String>(vocab.size).also { a -> vocab.forEach { (w, i) -> a[i] = w } }.requireNoNulls()
        start = IntArray(vocab.size + 1)
        ids.forEach { a -> a!!.forEach { start[it + 1]++ } }
        for (i in 1..vocab.size) start[i] += start[i - 1]
        posts = IntArray(total)
        val at = start.copyOf()
        for (i in 0 until n) ids[i]!!.forEach { posts[at[it]++] = i }
        byLength = words.indices.groupBy { words[it].length }
    }

    private fun hit(i: Int) = BringHit(items[i].first.streamId, items[i].first.name.trim(), items[i].second.trim())
    private fun away(i: Int) = country[i].let { it != null && it != home }
    private val feedKey = HashMap<Int, String>()
    /**
     * The same for two names in one section that differ only by this TV's own country tag or quality words: "AMC", "AMC
     * (USA)" and "US: AMC HD" are one channel, whatever their guide ids say (lead, 2026-12-24: eight such questions in a
     * list of 32 names). East, West, +1 and any other word stay in the name, so those differ. Null, so no twin: a name or
     * section of another country or language, and a broadcast network's ("NBC"), which can be any city's.
     */
    private fun twin(i: Int): String? {
        val ws = clean[i].words
        if (away(i) || ws.take(2) == listOf("MY", "NETWORK")) return null
        if (ws.withIndex().any { (k, w) -> (w in BringNames.LOCAL_NETWORKS || w == "MYTV" || w == "MYNETWORK") && ws.getOrNull(k + 1) !in BringNames.NATIONAL }) return null
        return "t|${items[i].first.categoryId}|${FeedNames.parse(items[i].first.name).base}"
    }

    /** The entry that stands for one channel: spelled as typed, else the [best], by its plain name when it has a [twin] without the country tag. */
    private fun pick(g: List<Int>, typed: String? = null): BringHit {
        g.filter { items[it].first.name.trim().equals(typed?.trim(), true) }.takeIf { it.isNotEmpty() }?.let { return hit(it.minWith(best)) }
        val b = g.minWith(best)
        val t = twin(b) ?: return hit(b)
        return hit(g.filter { twin(it) == t && clean[it].country == null }.ifEmpty { listOf(b) }.minWith(best))
    }

    /**
     * [c] sorted into channels that really are different, in order. The same cleaned name isn't enough: "NBC HD" under New
     * York and under Denver are two stations. Entries are one channel only with the same guide id, as feeds the lists group
     * together ([FeedGrouping.key]: one section, one name), or as [twin]s. Anything else is asked: one more question beats one
     * wrong pick (review 1.45, H1).
     */
    private fun channels(c: List<Int>): List<List<Int>> {
        val out = ArrayList<ArrayList<Int>>()
        val at = HashMap<String, ArrayList<Int>>()
        fun name(i: Int) = clean[i].key + "|" + (country[i]?.takeIf { it != home } ?: "")
        for (i in c.distinct()) {
            val ch = items[i].first
            val keys = listOfNotNull(NeutralId.epg(ch.epgId)?.let { "g|${name(i)}|$it" }, feedKey.getOrPut(i) { FeedGrouping.key(ch.categoryId, FeedNames.parse(ch.name)) ?: "#$i" }, twin(i))
            val into = keys.mapNotNull { at[it] }.distinct()
            val g = into.firstOrNull() ?: ArrayList<Int>().also { out += it }
            into.drop(1).forEach { o -> g += o; out.remove(o); at.entries.forEach { e -> if (e.value === o) e.setValue(g) } }
            g += i
            keys.forEach { at[it] = g }
        }
        return out
    }

    /** Best first: seen to play well, then the entry with the most feeds behind it, then FHD, HD, unknown, SD, 4K. */
    private val best = compareBy<Int> { val r = record(items[it].first.streamId); when { r == null || (!r.measured && r.stalls == 0) -> 1; r.stalls == 0 -> 0; else -> 2 } }
        .thenByDescending { feeds(items[it].first.streamId) }
        .thenByDescending { when (FeedNames.tagHeight(FeedNames.parse(items[it].first.name).tags)) { 1080 -> 4; 720 -> 3; 0 -> 2; 480 -> 1; else -> 0 } }
        .thenBy { it }

    /** Matches a list in order. A name that lands on a channel an earlier name already found is dropped as a repeat. */
    @Synchronized
    fun matchAll(names: List<String>): List<Pair<String, BringMatch>> {
        val seen = HashSet<String>()
        return names.map { it to match(it) }.filter { (_, m) -> m.found == null || seen.add(m.found.id) }
    }

    @Synchronized
    fun match(typed: String): BringMatch {
        if (typed.isBlank() || n == 0) return BringMatch(null)
        val whole = BringNames.clean(typed)
        if (whole.key.none { it.isLetter() }) return BringMatch(null)
        val variants = variants(whole)
        for (v in variants) sure(typed, v)?.let { return it }
        return close(variants.last(), whole.country)
    }

    /** The name as typed; without a bare "US" in front; without a channel number in front or (3 digits or more) behind. */
    private fun variants(c: BringNames.Clean): List<BringNames.Clean> {
        val out = arrayListOf(c)
        fun letters(w: List<String>) = w.any { x -> x.any { it.isLetter() } }
        var ws = c.words
        if (ws.size > 1 && (ws[0] == "US" || ws[0] == "USA" || ws[0] == "UK")) { ws = ws.drop(1); out += BringNames.Clean(ws, c.country ?: BringNames.country(c.words[0])) }
        val cc = out.last().country
        if (ws.size > 2 && ws[0] == "CHANNEL" && ws[1].all { it.isDigit() } && letters(ws.drop(2))) { ws = ws.drop(2); out += BringNames.Clean(ws, cc) }
        if (ws.size > 1 && ws[0].all { it.isDigit() } && letters(ws.drop(1))) { ws = ws.drop(1); out += BringNames.Clean(ws, cc) }
        if (ws.size > 1 && ws.last().length >= 3 && ws.last().all { it.isDigit() }) { ws = ws.dropLast(1); out += BringNames.Clean(ws, cc) }
        return out
    }

    private fun sure(typed: String, v: BringNames.Clean): BringMatch? {
        val loose = BringNames.loose(v)
        val exact = byKey[v.key]
        var c = (exact ?: byLoose[loose])?.toList()
        // East or West missing on one side: the same channel perhaps, so it's asked. Also when only another country has the
        // name as typed ("HBO" is Spanish here, and this country's are HBO East and HBO West).
        val core = loose.substringBefore('|')
        fun near() = (if ('|' in loose) listOf(core) else emptyList()).plus(listOf("$core|EAST", "$core|WEST")).flatMap { byLoose[it]?.toList().orEmpty() }
        // A network, alone or with its channel number ("NBC", "FOX 5"): any city's.
        val net = v.words.dropWhile { it == "THE" }.let { w -> w.firstOrNull { it in BringNames.LOCAL_NETWORKS }?.takeIf { n -> w.all { it == n || it == "TV" || it == "CHANNEL" || it.all(Char::isDigit) } } }
        if (c != null && v.country == null && c.all(::away)) return choice(near().filterNot(::away) + c)
        if (c == null) {
            if (net != null) stations(net, v, emptyList())?.let { return it }
            val near = near()
            return if (near.isEmpty()) null else choice(near.filterNot(::away).ifEmpty { near })
        }
        val asked = v.country
        val ok = c.filter { i -> country[i] == null || country[i] == (asked ?: home) }
        // Only in another country's list: asked first (review 1.45, L8).
        if (ok.isEmpty()) return choice(c)
        c = ok
        if (net != null) stations(net, v, c)?.let { return it }
        val ids = channels(c)
        return if (ids.size == 1) BringMatch(pick(ids[0], typed)) else choice(c)
    }

    /**
     * "NBC" or "FOX 5": with local stations about, never a silent guess. The network's name counts anywhere in the
     * channel's ("KBBB NBC 7 DENVER"), and a number typed has to be there too.
     */
    private fun stations(net: String, v: BringNames.Clean, plain: List<Int>): BringMatch? {
        val w = vocab[net] ?: return null
        val number = v.words.filter { it.all(Char::isDigit) }
        val local = (start[w] until start[w + 1]).map { posts[it] }.filter { i ->
            val ws = clean[i].words
            val next = ws.getOrNull(ws.indexOf(net) + 1)
            i !in plain && !away(i) && next !in BringNames.NATIONAL && next !in BringNames.REGIONS && ws.containsAll(number) && (number.isNotEmpty() || BringNames.loose(clean[i]) != net)
        }
        if (local.isEmpty()) return null
        // This city's first, then the ones that look like stations (a channel number or call letters), then the rest.
        val near = local.sortedBy { i -> val ws = clean[i].words; if (city.isNotEmpty() && ws.containsAll(city)) 0 else if (ws.any { w -> w.all { it.isDigit() } || CALL.matches(w) }) 1 else 2 }
        val nearest = near.takeWhile { city.isNotEmpty() && clean[it].words.containsAll(city) }
        return choice(nearest + plain + near.drop(nearest.size))
    }

    /** Up to three different channels from [c], in its order, each by its best entry; [BringMatch.more] says how many aren't shown. */
    private fun choice(c: List<Int>): BringMatch {
        val g = channels(c)
        return BringMatch(null, g.take(MAX_OPTIONS).map { pick(it) }, (g.size - MAX_OPTIONS).coerceAtLeast(0))
    }

    /** Names that share the telling words, or nearly spell them. Always asked, never ticked. */
    private fun close(q: BringNames.Clean, asked: String?): BringMatch {
        val ask = q.words.filter { it !in COMMON }.distinct().take(8)
        if (ask.isEmpty()) return BringMatch(null)
        val touched = ArrayList<Int>()
        var total = 0f
        for (x in ask) {
            val exact = vocab[x]
            val ids = if (exact != null) listOf(exact) else similar(x)
            val rare = ln(1f + n)
            total += if (ids.isEmpty()) rare else ids.maxOf { ln(1f + n.toFloat() / (start[it + 1] - start[it])) }
            for (id in ids) {
                val gain = ln(1f + n.toFloat() / (start[id + 1] - start[id])) * if (exact != null) 1f else 0.8f
                for (p in start[id] until start[id + 1]) { val i = posts[p]; if (score[i] == 0f) touched += i; score[i] += gain }
            }
        }
        val want = asked ?: home
        val top = touched.filter { score[it] >= total * MIN_SHARE }
            .sortedWith(compareBy<Int> { if (country[it] == null || country[it] == want) 0 else 1 }.thenByDescending { score[it] }.thenBy { clean[it].words.size }.thenBy { it })
        val strength = top.associateWith { score[it] }
        touched.forEach { score[it] = 0f }
        // A foreign one only when nothing at home is close, and nothing much weaker than the closest.
        val near = top.filter { country[it] == null || country[it] == want }.ifEmpty { top }.let { l -> l.filter { strength[it]!! >= strength[l[0]]!! * 0.75f } }
        return if (near.isEmpty()) BringMatch(null) else choice(near.take(60)).copy(more = 0)
    }

    /** Words in this lineup one or two letters off [x] (from 4 letters up). */
    private fun similar(x: String): List<Int> {
        if (x.length < 4 || x.any { it.isDigit() }) return emptyList()
        val max = if (x.length < 7) 1 else 2
        var bestD = max + 1
        val out = ArrayList<Int>()
        for (len in x.length - max..x.length + max) for (id in byLength[len].orEmpty()) {
            val w = words[id]
            if (w[0] != x[0] && w.getOrNull(1) != x[1]) continue
            val d = BringNames.edits(x, w, minOf(max, bestD))
            if (d < bestD) { bestD = d; out.clear() }
            if (d == bestD && d <= max && out.size < 8) out += id
        }
        return out
    }

    companion object {
        const val MAX_OPTIONS = 3
        private val CALL = Regex("[KW][A-Z]{3}")
        private const val MIN_SHARE = 0.55f
        /** Words that say nothing about which channel it is. */
        private val COMMON = setOf("THE", "CHANNEL", "NETWORK", "TV", "AND", "OF", "HDTV", "A")
    }
}
