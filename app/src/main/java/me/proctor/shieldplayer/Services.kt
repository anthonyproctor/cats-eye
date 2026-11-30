package me.proctor.shieldplayer

import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale

/**
 * 1.16 "Made by" and "On it now": which library titles each streaming service made (its originals) or streams in
 * the household's region right now, plus coverage ("Your library has 1,240 of 3,100 Netflix titles"). The provider's
 * catalog has no network tags or TMDB ids, so TMDB lists are pulled a page at a time, bounded, once a week, and
 * matched here by normalized title plus year. Never one lookup per library title. Everything in this file is pure and
 * unit tested (ServicesTest); the fetching lives in ServiceSync.kt.
 *
 * Accuracy of the movie "made by" signal (TMDB production company), researched 2026-11-29 on TMDB's company pages:
 * - Apple (Apple Studios 194232): the best of the eight. Apple's own films are there, theatrical-first ones included
 *   (Killers of the Flower Moon, Napoleon); acquisitions are missing (CODA).
 * - Amazon (Amazon Studios 20580, Amazon MGM Studios 210099): fair recall, but it also pulls in Amazon's theatrical
 *   releases (Challengers), so precision is lower.
 * - Netflix (178464, 171251, 145174): high precision, LOW recall: about 50 films; Red Notice, The Irishman and Glass
 *   Onion aren't tagged.
 * - Max (HBO Max 158691): a handful of films.
 * - Disney+, Hulu, Peacock, Paramount+: TMDB has no company that means "this streamer's original film", so their
 *   "Made by" covers shows only. Their "On it now" covers movies.
 * TV "made by" uses TMDB networks (one list per network id, since a pipe in with_networks isn't documented) and is
 * reliable: that's the network that commissioned the show. Max counts HBO (49) as well as HBO Max (3186) and Max (6783).
 */
object Services {
    data class Service(
        val id: String, val label: String,
        /** TMDB network ids for its original shows (one list each). */
        val networks: List<Int>,
        /** TMDB production companies for its original films, OR'ed ("a|b"), or null when TMDB has no such signal. */
        val companies: String?,
        /** TMDB watch providers (JustWatch data) for "on it now", OR'ed. */
        val providers: String,
    )

    val ALL = listOf(
        Service("netflix", "Netflix", listOf(213), "178464|171251|145174", "8"),
        Service("prime", "Prime Video", listOf(1024), "20580|210099", "9"),
        Service("disney", "Disney+", listOf(2739), null, "337"),
        Service("max", "Max", listOf(49, 3186, 6783), "158691", "1899|384"),
        Service("hulu", "Hulu", listOf(453), null, "15"),
        Service("appletv", "Apple TV+", listOf(2552), "194232", "350"),
        Service("peacock", "Peacock", listOf(3353), null, "386|387"),
        Service("paramount", "Paramount+", listOf(4330), null, "531|1770"),
    )
    private val byId = ALL.associateBy { it.id }
    fun byId(id: String?) = id?.let { byId[it] }

    enum class Mode { ORIGINALS, ON_NOW }

    // ---------------------------------------------------------------- bounds

    const val PAGE_SIZE = 20
    /** Originals, per list: the 500 most popular (Netflix has ~2,000 original shows; the rest are rarely in a library). */
    const val ORIGINAL_PAGES = 25
    /** On it now, per service and kind: 2,000 titles. Big services carry more; [Fetched.total] keeps the real count. */
    const val ON_NOW_PAGES = 100
    const val MAX_TITLE = 120
    /** Requests in one background run; the rest wait for the next run ("again"). */
    const val RUN_REQUESTS = 120
    const val SPACING_MS = 250L
    const val BODY_CAP = 256 * 1024
    const val DISK_FILES = 120
    const val DISK_BYTES = 4L * 1024 * 1024
    const val WEEK_MS = 7L * 24 * 3_600_000
    const val MISSING_SHOWN = 300

    // ---------------------------------------------------------------- lists to fetch

    /** One TMDB list: a service's originals from one network or its companies, or what it streams now in a region. */
    data class ListSpec(val service: String, val tv: Boolean, val mode: Mode, val source: String, val region: String?) {
        /** File name: only checked characters (service ids, digits, a region code). */
        val name: String get() = listOf(service, if (tv) "t" else "m", if (mode == Mode.ORIGINALS) "o" else "n", source.replace('|', '_'), region ?: "")
            .joinToString("-").filter { it.isLetterOrDigit() || it == '-' || it == '_' }
        val maxPages get() = if (mode == Mode.ORIGINALS) ORIGINAL_PAGES else ON_NOW_PAGES
    }

    fun specs(region: String): List<ListSpec> = ALL.flatMap { s ->
        s.networks.map { ListSpec(s.id, true, Mode.ORIGINALS, it.toString(), null) } +
            listOfNotNull(s.companies?.let { ListSpec(s.id, false, Mode.ORIGINALS, it, null) }) +
            listOf(ListSpec(s.id, true, Mode.ON_NOW, s.providers, region), ListSpec(s.id, false, Mode.ON_NOW, s.providers, region))
    }

    private val idList = Regex("[1-9][0-9]{0,9}(\\|[1-9][0-9]{0,9}){0,7}")

    /** The discover URL for one page, or null if anything in it isn't a checked number or region. No key here. */
    fun url(api: String, spec: ListSpec, page: Int): String? {
        if (page !in 1..spec.maxPages || !idList.matches(spec.source)) return null
        val src = URLEncoder.encode(spec.source, "UTF-8")
        val base = "$api/discover/${if (spec.tv) "tv" else "movie"}?include_adult=false&language=en-US&sort_by=popularity.desc&page=$page"
        return when (spec.mode) {
            Mode.ORIGINALS -> base + (if (spec.tv) "&with_networks=$src" else "&with_companies=$src")
            Mode.ON_NOW -> {
                val r = spec.region?.takeIf { WatchData.validRegion(it) } ?: return null
                "$base&with_watch_providers=$src&watch_region=$r&with_watch_monetization_types=flatrate"
            }
        }
    }

    // ---------------------------------------------------------------- parsing

    data class Entry(val id: Long, val title: String, val alt: String?, val year: Int?)
    data class Page(val total: Int, val pages: Int, val entries: List<Entry>)

    /** One discover page. Odd entries are skipped; null if it isn't JSON at all. At most [PAGE_SIZE] entries. */
    fun parsePage(body: String, tv: Boolean): Page? {
        val m = me.proctor.shieldplayer.sync.Json.parseObj(body) ?: return null
        val total = (m["total_results"] as? Number)?.toLong()?.coerceIn(0, 1_000_000)?.toInt() ?: 0
        val pages = (m["total_pages"] as? Number)?.toLong()?.coerceIn(0, 500)?.toInt() ?: 0
        val entries = (m["results"] as? List<*>).orEmpty().asSequence().take(PAGE_SIZE).mapNotNull { it as? Map<*, *> }.mapNotNull { o ->
            if (o["adult"] == true) return@mapNotNull null
            val id = (o["id"] as? Number)?.toLong()?.takeIf { it in 1..9_999_999_999 } ?: return@mapNotNull null
            val title = clean(me.proctor.shieldplayer.sync.Json.s(o, if (tv) "name" else "title")) ?: return@mapNotNull null
            val alt = clean(me.proctor.shieldplayer.sync.Json.s(o, if (tv) "original_name" else "original_title"))?.takeIf { it != title }
            val year = me.proctor.shieldplayer.sync.Json.s(o, if (tv) "first_air_date" else "release_date")?.take(4)?.toIntOrNull()?.takeIf { it in 1870..2200 }
            Entry(id, title, alt, year)
        }.toList()
        return Page(total, pages, entries)
    }

    private fun clean(s: String?): String? = s?.take(4096)?.replace(Regex("[\\p{Cntrl}\\t]"), " ")?.replace(Regex("\\s+"), " ")?.trim()?.take(MAX_TITLE)?.takeIf { it.isNotEmpty() }

    /** A whole list as fetched: [total] is TMDB's count (may be more than we checked), [entries] in popularity order. */
    data class Fetched(val spec: String, val total: Int, val entries: List<Entry>)

    fun maxEntries(mode: Mode) = (if (mode == Mode.ORIGINALS) ORIGINAL_PAGES else ON_NOW_PAGES) * PAGE_SIZE

    /** Disk form: "v1 total" then one "id year title alt" line per entry (tabs). Bounded on the way back in. */
    fun encode(f: Fetched): String = buildString {
        append("v1\t").append(f.total).append('\n')
        f.entries.forEach { e -> append(e.id).append('\t').append(e.year ?: "").append('\t').append(e.title).append('\t').append(e.alt ?: "").append('\n') }
    }

    fun decode(spec: String, s: String, cap: Int): Fetched? {
        val lines = s.lineSequence().iterator()
        if (!lines.hasNext()) return null
        val head = lines.next().split('\t')
        if (head.size != 2 || head[0] != "v1") return null
        val total = head[1].toIntOrNull()?.coerceIn(0, 1_000_000) ?: return null
        val out = ArrayList<Entry>()
        while (lines.hasNext() && out.size < cap) {
            val p = lines.next().split('\t')
            if (p.size != 4) continue
            val id = p[0].toLongOrNull()?.takeIf { it > 0 } ?: continue
            val title = p[2].take(MAX_TITLE).takeIf { it.isNotBlank() } ?: continue
            out += Entry(id, title, p[3].take(MAX_TITLE).takeIf { it.isNotBlank() }, p[1].toIntOrNull())
        }
        return Fetched(spec, total, out)
    }

    // ---------------------------------------------------------------- matching

    data class Item(val key: String, val tv: Boolean, val title: String, val year: Int?)

    /** Where one list's entries live in the index. */
    private data class Ref(val service: String, val mode: Mode, val tv: Boolean, val listIdx: Int, val entry: Entry)

    data class Result(
        /** service -> mode -> library tile keys ("m:<id>", "s:<id>"). A title can be in several services. */
        val keys: Map<String, Map<Mode, Set<String>>>,
        /** service -> "on it now" coverage over both kinds. */
        val coverage: Map<String, Coverage>,
    ) {
        fun has(service: String) = keys[service]?.values?.any { it.isNotEmpty() } == true
        fun keys(service: String, mode: Mode): Set<String> = keys[service]?.get(mode).orEmpty()
    }

    data class Missing(val tmdbId: Long, val tv: Boolean, val title: String, val year: Int?)
    data class Coverage(val have: Int, val checked: Int, val total: Int, val missing: List<Missing>) {
        val percent: Int get() = if (checked == 0) 0 else Math.round(have * 100.0 / checked).toInt()
    }

    /** "Your library has 1,240 of 3,100 Netflix titles (40%)"; when only the top part was checked it says so. */
    fun coverageText(label: String, c: Coverage): String {
        if (c.checked == 0) return "No $label list yet."
        val n = { x: Int -> "%,d".format(Locale.US, x) }
        return if (c.checked >= c.total) "Your library has ${n(c.have)} of ${n(c.total)} $label titles (${c.percent}%)"
        else "Your library has ${n(c.have)} of the ${n(c.checked)} most popular $label titles (${c.percent}%). $label has ${n(c.total)} in all."
    }

    /**
     * Matches the library against every fetched list: normalized title (or TMDB's original title) plus year within
     * one. A library title with no year matches only when that list has a single title by that name (so a remake
     * can't match by accident). A provider-sent TMDB id, when there is one, wins outright.
     */
    /** How many entries a saved list is read back with: Wikipedia lists are written up to 3,000 (final-1.16.1 M4). */
    fun readCap(spec: ListSpec): Int = if (spec.source == WIKI) WikiOriginals.MAX_FILMS else maxEntries(spec.mode)
    const val WIKI = "wiki"

    fun match(lists: List<Pair<ListSpec, Fetched>>, items: List<Item>, tmdbIds: Map<String, Long> = emptyMap()): Result {
        val index = HashMap<String, MutableList<Ref>>()
        val byId = HashMap<Long, MutableList<Ref>>()
        lists.forEachIndexed { li, (spec, f) ->
            f.entries.forEach { e ->
                val r = Ref(spec.service, spec.mode, spec.tv, li, e)
                val names = listOfNotNull(TitleNorm.norm(e.title), e.alt?.let { TitleNorm.norm(it) }).filter { it.isNotEmpty() }.distinct()
                names.forEach { index.getOrPut(it) { ArrayList(1) } += r }
                byId.getOrPut(e.id) { ArrayList(1) } += r
            }
        }
        val keys = HashMap<String, HashMap<Mode, HashSet<String>>>()
        val hit = HashSet<Pair<Int, Long>>() // (list, tmdb id) that some library title matched
        for (item in items) {
            fun byTitle(): List<Ref> {
                val n = TitleNorm.norm(item.title)
                if (n.isEmpty()) return emptyList()
                val cands = index[n].orEmpty().filter { it.tv == item.tv }
                return if (item.year != null) cands.filter { it.entry.year != null && kotlin.math.abs(it.entry.year - item.year) <= 1 }
                    else cands.groupBy { it.listIdx }.values.filter { g -> g.map { it.entry.id }.distinct().size == 1 }.flatten()
            }
            val idRefs = tmdbIds[item.key]?.let { id -> byId[id]?.filter { it.tv == item.tv } }?.takeIf { it.isNotEmpty() }
            // A provider TMDB id wins for TMDB lists, but Wikipedia's lists have made-up ids, so they are still matched
            // by title and year beside it (final-1.16.1 M5).
            val refs = if (idRefs == null) byTitle() else (idRefs + byTitle().filter { lists[it.listIdx].first.source == WIKI }).distinct()
            for (r in refs) {
                keys.getOrPut(r.service) { HashMap() }.getOrPut(r.mode) { HashSet() } += item.key
                hit += r.listIdx to r.entry.id
            }
        }
        val coverage = HashMap<String, Coverage>()
        ALL.forEach { s ->
            val now = lists.withIndex().filter { (_, p) -> p.first.service == s.id && p.first.mode == Mode.ON_NOW }
            if (now.isEmpty()) return@forEach
            var have = 0; var checked = 0; var total = 0
            val missing = ArrayList<Missing>()
            for ((li, p) in now) {
                val (spec, f) = p
                val ids = f.entries.map { it.id }.distinct()
                checked += ids.size; total += maxOf(f.total, ids.size)
                val seen = HashSet<Long>()
                for (e in f.entries) {
                    if (!seen.add(e.id)) continue
                    if ((li to e.id) in hit) have++ else if (missing.size < MISSING_SHOWN * 2) missing += Missing(e.id, spec.tv, e.title, e.year)
                }
            }
            coverage[s.id] = Coverage(have, checked, total, missing.take(MISSING_SHOWN))
        }
        return Result(keys.mapValues { (_, m) -> m.mapValues { it.value.toSet() } }, coverage)
    }

    // ---------------------------------------------------------------- refresh rules (periodic-work rules 2, 5, 6)

    /** A list is due a week after it was last fetched, when it never was, or when the clock jumped back past it. */
    fun due(fetchedAt: Long?, now: Long): Boolean = fetchedAt == null || fetchedAt <= 0 || now - fetchedAt >= WEEK_MS || fetchedAt - now > 24 * 3_600_000L

    /**
     * Checked at the top of every round of a single-flight download, not only before it starts (1.16.2,
     * final-1.16.1 M3): a trigger during a run (a tab change) asks for one more round, which must not download the
     * 33 MB file again straight after a success, nor retry straight after a failure inside its backoff.
     */
    fun roundDue(due: Boolean, retryAt: Long, now: Long): Boolean = due && now >= retryAt

    /** After [failures] failed runs in a row: 30 s, 1, 2, 4, 8 min, then 10 min at most. */
    fun backoffMs(failures: Int): Long = if (failures <= 0) 0 else minOf(30_000L shl minOf(failures - 1, 10), 10 * 60_000L)

    /** Which of the due lists one run takes: in order, whole lists only, within [budget] requests. At least one. */
    fun plan(due: List<ListSpec>, budget: Int = RUN_REQUESTS): List<ListSpec> {
        val out = ArrayList<ListSpec>(); var used = 0
        for (s in due) { if (out.isNotEmpty() && used + s.maxPages > budget) break; out += s; used += s.maxPages }
        return out
    }

    /** Rule 6: the file is rewritten only when the entries changed; otherwise only its date is touched. */
    fun changed(old: String?, new: String) = old != new
}

/**
 * Single flight for a background job (periodic-work rule 2): a trigger during a run marks "again" instead of starting
 * a second copy. [finish] says whether to go round once more.
 */
class SingleFlight {
    private var running = false
    private var again = false
    @Synchronized fun tryStart(): Boolean { if (running) { again = true; return false }; running = true; again = false; return true }
    @Synchronized fun finish(): Boolean { if (again) { again = false; return true }; running = false; return false }
    @Synchronized fun isRunning() = running
    /** The run died: clear everything so the next trigger can start. */
    @Synchronized fun abort() { running = false; again = false }
}

/** Title normalization for matching across the provider's names and TMDB's. Pure, unit tested. */
object TitleNorm {
    // Provider prefixes like "EN - ", "EN|", "|EN|", "[4K]" or "4K-". Never a colon: "CSI: Miami" keeps its "CSI".
    private val prefix = Regex("""^\s*(?:\[[^\]]{1,12}]|\|[A-Z0-9 ]{1,8}\||[A-Z]{2,3}(?:\s*\|\s*|\s+-\s+)|(?:4K|UHD|FHD|HD|SD)\s*[-|]\s*)+""")
    private val tags = Regex("""(?i)[\[(](?:[^\])]*(?:4k|uhd|1080p|720p|2160p|hdr|multi|sub|dub|vostfr|hevc|x26[45])[^\])]*)[\])]""")
    private val trailingTags = Regex("""(?i)(?:\s+(?:4k|uhd|fhd|hd|1080p|720p|2160p|hdr10?|dv|hevc|multi[- ]?sub|vostfr))+\s*$""")
    private val yearParen = Regex("""[(\[]\s*(?:19|20)\d\d\s*[)\]]""")
    private val trailingYear = Regex("""\s[-–]\s*(?:19|20)\d\d\s*$""")
    private val marks = Regex("\\p{Mn}+")

    fun norm(raw: String): String {
        var s = raw.take(300)
        s = prefix.replace(s, "")
        s = tags.replace(s, " ")
        s = yearParen.replace(s, " ")
        s = trailingYear.replace(s, " ")
        s = trailingTags.replace(s, " ")
        s = Normalizer.normalize(s, Normalizer.Form.NFD).replace(marks, "")
        s = s.lowercase(Locale.ROOT)
        // "Office, The" -> "the office"
        Regex("""^(.*),\s*(the|a|an)\s*$""").find(s.trim())?.let { s = it.groupValues[2] + " " + it.groupValues[1] }
        s = s.replace("&", " and ").replace(Regex("['’`´]"), "").replace(Regex("[^a-z0-9]+"), " ").trim()
        return s.replace(Regex("\\s+"), " ")
    }
}
