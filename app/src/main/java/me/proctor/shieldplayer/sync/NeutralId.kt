package me.proctor.shieldplayer.sync

import java.text.Normalizer

/**
 * Provider-neutral ids, so lists, history and resume survive a change of provider (or login):
 * movies and shows by TMDB id, else IMDb id, else normalized title plus year; episodes by show key plus season and
 * episode; live channels by normalized channel name plus EPG id.
 */
object NeutralId {
    private val yearRe = Regex("""[(\[]\s*(19|20)\d{2}\s*[)\]]""")
    private val bracketTag = Regex("""[(\[{][^)\]}]*[)\]}]""")
    private val countryPrefix = Regex("""^\s*(\|?[A-Za-z]{2,3}\|?\s*[:|\-]\s*|\[[A-Za-z]{2,3}]\s*)""")
    private val qualityTokens = Regex("""\b(fhd|uhd|hd|sd|hq|4k|8k|hevc|h\.?26[45]|1080[pi]?|720p|2160p|50fps|60fps|raw|vip|backup|multi|\+1)\b""", RegexOption.IGNORE_CASE)
    private val marks = Regex("\\p{M}")
    private val nonAlnumRun = Regex("[^a-z0-9]+")
    private val bracketInner = Regex("""[(\[{]([^)\]}]*)[)\]}]""")
    private val nonWord = Regex("\\W+")
    private val nonAlnum = Regex("[^a-z0-9]")
    private val episodeRe = Regex("""S(\d+)\s*:?\s*E(\d+)""", RegexOption.IGNORE_CASE)
    private val feedWords = setOf("east", "west", "pacific", "mountain", "central", "atlantic")

    // Plain ASCII has nothing to decompose or strip, and skipping it saves a regex pass per title at start (garage 1.17).
    private fun fold(s: String) = if (s.all { it.code < 0x80 }) s else Normalizer.normalize(s, Normalizer.Form.NFD).replace(marks, "")
    private fun hasBracket(s: String) = s.any { it == '(' || it == '[' || it == '{' }

    /** "The Matrix (1999) (FR)" -> "matrix". Years and bracket tags go; '&' becomes "and"; a leading "the" goes. */
    fun title(raw: String): String {
        var s = fold(raw).lowercase()
        if (hasBracket(s)) { s = yearRe.replace(s, " "); s = bracketTag.replace(s, " ") }
        s = s.replace("&", " and ")
        s = s.replace(nonAlnumRun, " ").trim()
        s = s.removePrefix("the ").removePrefix("a ").trim()
        return s.replace(" ", "")
    }

    /** "US: ESPN 2 HD (East)" -> "espn2east". Country prefixes and quality tags go; East/West feeds stay distinct. */
    fun channel(raw: String): String {
        var s = fold(raw)
        s = s.replace("ᴴᴰ", " ").replace("ᶠᴴᴰ", " ").replace("ᵁᴴᴰ", " ")
        s = countryPrefix.replace(s, " ")
        // Keep only feed words from bracketed parts ("(East)"), drop the rest ("(Backup)", "[720p]").
        if (hasBracket(s)) s = bracketInner.replace(s) { m ->
            m.groupValues[1].lowercase().split(nonWord).filter { it in feedWords }.joinToString(" ", " ", " ")
        }
        s = qualityTokens.replace(s, " ")
        return s.lowercase().replace(nonAlnum, "")
    }

    fun epg(raw: String?) = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

    fun tmdb(raw: String?) = raw?.trim()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) && it.trimStart('0').isNotEmpty() }?.trimStart('0')
    fun imdb(raw: String?) = raw?.trim()?.lowercase()?.removePrefix("tt")?.trimStart('0')?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }

    /** kind 'm' or 's' (TMDB movie and TV ids are separate number spaces). */
    fun title(kind: Char, tmdbId: String?, imdbId: String?, name: String, year: Int?): String = when {
        tmdb(tmdbId) != null -> "$kind.tmdb.${tmdb(tmdbId)}"
        imdb(imdbId) != null -> "$kind.imdb.${imdb(imdbId)}"
        else -> "$kind.t.${title(name)}.${year ?: ""}"
    }

    fun episode(showKey: String, season: Int, episode: Int) = "$showKey.s%02de%02d".format(season, episode)

    fun live(name: String, epgId: String?) = "c.${channel(name)}.${epg(epgId) ?: ""}"

    /** Parses "S2:E4" style resume labels. */
    fun seasonEpisode(label: String?): Pair<Int, Int>? {
        val m = episodeRe.find(label ?: return null) ?: return null
        return m.groupValues[1].toInt() to m.groupValues[2].toInt()
    }
}

/**
 * Re-matching a stored item against the current provider's catalog. Each stored item keeps every identifier it was
 * saved with (TMDB, IMDb, title and year; or channel name and EPG id), so a new provider with fewer ids still matches.
 */
class TitleIndex<T>(items: List<T>, kind: Char, tmdb: (T) -> String?, imdb: (T) -> String?, name: (T) -> String, year: (T) -> Int?) {
    private val byTmdb = HashMap<String, T>()
    private val byImdb = HashMap<String, T>()
    private val byTitleYear = HashMap<String, T>()
    private val byTitle = HashMap<String, MutableList<T>>()

    init {
        for (it in items) {
            NeutralId.tmdb(tmdb(it))?.let { k -> byTmdb.putIfAbsent(k, it) }
            NeutralId.imdb(imdb(it))?.let { k -> byImdb.putIfAbsent(k, it) }
            val t = NeutralId.title(name(it))
            if (t.isNotEmpty()) {
                byTitleYear.putIfAbsent("$t|${year(it) ?: ""}", it)
                byTitle.getOrPut(t) { ArrayList() } += it
            }
        }
    }

    /** By TMDB, then IMDb, then title and year; a bare title only when exactly one item has it. */
    fun find(tmdbId: String?, imdbId: String?, name: String?, year: Int?): T? {
        NeutralId.tmdb(tmdbId)?.let { byTmdb[it]?.let { m -> return m } }
        NeutralId.imdb(imdbId)?.let { byImdb[it]?.let { m -> return m } }
        val t = name?.let { NeutralId.title(it) }?.takeIf { it.isNotEmpty() } ?: return null
        if (year != null) byTitleYear["$t|$year"]?.let { return it }
        return byTitle[t]?.singleOrNull() ?: byTitleYear["$t|"]
    }
}

class ChannelIndex<T>(items: List<T>, private val name: (T) -> String, private val epg: (T) -> String?) {
    private val byEpg = HashMap<String, T>()
    private val byName = HashMap<String, T>()
    /** 1.45: every channel under a name several share ("NBC (KAAA)" and "NBC (KBBB)" both read as "nbc"). */
    private val shared = HashMap<String, ArrayList<T>>()

    init {
        for (it in items) {
            NeutralId.epg(epg(it))?.let { k -> byEpg.putIfAbsent(k, it) }
            NeutralId.channel(name(it)).takeIf { it.isNotEmpty() }?.let { k ->
                val first = byName.putIfAbsent(k, it)
                if (first != null) shared.getOrPut(k) { ArrayList<T>(2).apply { add(first) } } += it
            }
        }
    }

    /**
     * By normalized name first (EPG ids are shared by feeds on some providers), then by EPG id. 1.45: when several
     * channels share the normalized name: the one with the saved spelling and EPG id, then the EPG id, then the spelling,
     * then the first (all 1.44 did), so a local station picked for Favorites comes back as itself and not as the first station of that network.
     */
    fun find(saved: String?, epgId: String?): T? {
        val n = saved?.let { NeutralId.channel(it) }?.takeIf { it.isNotEmpty() }
        n?.let { byName[it] }?.let { first ->
            val l = shared[n] ?: return first
            val e = NeutralId.epg(epgId)
            return l.firstOrNull { name(it) == saved && NeutralId.epg(epg(it)) == e } ?: l.firstOrNull { e != null && NeutralId.epg(epg(it)) == e }
                ?: l.firstOrNull { name(it) == saved } ?: first
        }
        return NeutralId.epg(epgId)?.let { byEpg[it] }
    }
}
