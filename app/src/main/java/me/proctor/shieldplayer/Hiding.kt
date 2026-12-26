package me.proctor.shieldplayer

/**
 * 1.14 Hide and show: country or language prefixes on provider section names ("US| News", "UK | Sport",
 * "AR - Movies", "FR: Films", "|EN| Drama", "[DE] Kino"). Pure, so the rules are unit tested.
 */
object SectionPrefix {
    /** Tokens that sit in front of a separator but aren't a country or language. */
    private val NOT_A_PLACE = setOf(
        "NFL", "NBA", "NHL", "MLB", "MLS", "UFC", "PPV", "VOD", "VIP", "HD", "FHD", "UHD", "SD", "HDR", "NEW", "TOP", "ALL",
        "THE", "EPL", "WWE", "MMA", "TV", "TNT", "BBC", "ITV", "CBS", "NBC", "ABC", "FOX", "HBO", "AMC", "CNN", "BT", "SKY",
        "OLD", "HOT", "BEST", "RAW", "MY", "PRO", "LIVE",
    )

    // Optional opening "|", "[" or "(", two or three letters, then "|", ":", "]", ")" or a dash that has a space beside
    // it (so "Sci-Fi" and "X-Men" are not prefixes), then the rest of the name.
    private val RE = Regex("""^\s*[|\[(]?\s*([A-Za-z]{2,3})(?:\s*[|:\])]|\s+[-–—]|[-–—]\s)\s*\S""")

    /**
     * Living room review #17 (1.17): providers that name sections "ENGLISH", "ENGLISH (UK)", "FRENCH" or "Movies Spanish"
     * have no "XX |" prefix, and Settings said their names "don't start with a country or language" right above them.
     * A language or country word anywhere in the name (as a whole word) now counts too; the first one wins.
     */
    val LANGUAGE_WORDS = setOf(
        "ENGLISH", "FRENCH", "SPANISH", "GERMAN", "ITALIAN", "PORTUGUESE", "DUTCH", "GREEK", "TURKISH", "ARABIC", "PERSIAN",
        "FARSI", "KURDISH", "HEBREW", "RUSSIAN", "UKRAINIAN", "POLISH", "CZECH", "SLOVAK", "HUNGARIAN", "ROMANIAN", "BULGARIAN",
        "SERBIAN", "CROATIAN", "BOSNIAN", "ALBANIAN", "MACEDONIAN", "SLOVENIAN", "SWEDISH", "NORWEGIAN", "DANISH", "FINNISH",
        "ICELANDIC", "CHINESE", "MANDARIN", "CANTONESE", "JAPANESE", "KOREAN", "VIETNAMESE", "THAI", "FILIPINO", "TAGALOG",
        "INDONESIAN", "MALAY", "HINDI", "PUNJABI", "URDU", "BENGALI", "TAMIL", "TELUGU", "MALAYALAM", "KANNADA", "MARATHI",
        "GUJARATI", "AFRIKAANS", "SWAHILI", "SOMALI", "AMHARIC", "LATINO", "CARIBBEAN", "AFRICAN", "INDIAN", "PAKISTANI",
        "CANADA", "CANADIAN", "MEXICO", "MEXICAN", "BRAZIL", "BRAZILIAN", "FRANCE", "GERMANY", "ITALY", "SPAIN", "PORTUGAL",
        "IRELAND", "IRISH", "SCOTLAND", "SCOTTISH", "AUSTRALIA", "AUSTRALIAN", "INDIA", "PAKISTAN", "TURKEY", "GREECE",
    )
    private val WORD = Regex("""[A-Za-z]+""")

    /** "AR - Movies" -> "AR"; "ENGLISH (UK)" -> "ENGLISH"; null when the name has no country or language in it. */
    fun of(name: String): String? {
        val n = name.take(200)
        RE.find(n)?.let { m -> m.groupValues[1].uppercase().takeIf { it !in NOT_A_PLACE }?.let { return it } }
        return WORD.findAll(n).map { it.value.uppercase() }.firstOrNull { it in LANGUAGE_WORDS }
    }

    data class Info(val prefix: String, val live: Int, val movies: Int, val shows: Int, val samples: List<String>) {
        val total get() = live + movies + shows
    }

    /**
     * The prefixes actually present in this lineup, most sections first. A prefix needs [minSections] sections in
     * all (a lone "CSI: Miami" style name isn't a country); one section can still be hidden on its own.
     */
    fun detect(live: List<String>, movies: List<String>, shows: List<String>, minSections: Int = 2): List<Info> {
        val counts = LinkedHashMap<String, IntArray>()
        val samples = HashMap<String, MutableList<String>>()
        fun add(names: List<String>, slot: Int) = names.distinct().forEach { n ->
            val p = of(n) ?: return@forEach
            counts.getOrPut(p) { IntArray(3) }[slot]++
            samples.getOrPut(p) { ArrayList() }.let { if (it.size < 3) it += n.trim() }
        }
        add(live, 0); add(movies, 1); add(shows, 2)
        return counts.entries.map { (p, c) -> Info(p, c[0], c[1], c[2], samples[p].orEmpty()) }
            .filter { it.total >= minSections || it.prefix in LANGUAGE_WORDS } // a lone "FRENCH" is plainly a language
            .sortedWith(compareByDescending<Info> { it.total }.thenBy { it.prefix })
    }
}

/** One hidden thing, for Settings > Hidden. */
data class HiddenItem(val kind: Kind, val key: String, val label: String, val detail: String) {
    enum class Kind { SECTION, PREFIX, OLD_CATEGORY, CHANNEL, /** 1.48: a whole language rule. */ ONLY, LANGUAGE }
}

object HiddenList {
    /**
     * Hidden channels with each grouped channel's feeds folded into one entry (1.16.2 M3): keyed by the first hidden
     * feed, named without the quality tags. [groupOf] gives the feeds grouped with an id (itself when none).
     */
    fun collapseFeeds(hidden: Map<String, String>, groupOf: (String) -> List<String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val done = HashSet<String>()
        hidden.forEach { (id, name) ->
            if (id in done) return@forEach
            val members = groupOf(id).filter { it in hidden }.ifEmpty { listOf(id) }
            done += members
            out[id] = if (members.size > 1) FeedNames.parse(name).display else name
        }
        return out
    }

    private fun kindName(k: Char) = when (k) { 'l' -> "Live"; 'm' -> "Movies"; 's' -> "Shows"; else -> "" }

    /**
     * Everything this profile hides, for showing again. [names]: section key ("l:us| news") to the provider's own
     * spelling, when the section is still in the lineup. [channelNames]: hidden channel ids to names.
     */
    fun of(rules: Lineup.Rules, names: Map<String, String>, hiddenChannels: Map<String, String>): List<HiddenItem> {
        val out = ArrayList<HiddenItem>()
        // 1.48: the language rules too (Hidden could say "Nothing is hidden" with English only on).
        rules.keepOnly?.let { out += HiddenItem(HiddenItem.Kind.ONLY, it, "Everything not in ${TrackPrefs.label(it, null, 0, 0)}", "Only ${TrackPrefs.label(it, null, 0, 0)} (Settings \u203A Live TV and guide \u203A Lineup)") }
        rules.hiddenLanguages.sorted().forEach { out += HiddenItem(HiddenItem.Kind.LANGUAGE, it, "Everything in ${TrackPrefs.label(it, null, 0, 0)}", "Language, all sections, new ones too") }
        rules.hiddenPrefixes.sorted().forEach { out += HiddenItem(HiddenItem.Kind.PREFIX, it, "Everything under $it", "Country or language, all sections, new ones too") }
        rules.hiddenSections.sorted().forEach { k ->
            val kind = k.firstOrNull() ?: return@forEach
            out += HiddenItem(HiddenItem.Kind.SECTION, k, names[k] ?: k.substringAfter(':'), "${kindName(kind)} section")
        }
        rules.hiddenCategories.sorted().forEach { out += HiddenItem(HiddenItem.Kind.OLD_CATEGORY, it, it, "Hidden by name (lineup)") }
        hiddenChannels.entries.sortedBy { it.value.lowercase() }.forEach { (id, n) -> out += HiddenItem(HiddenItem.Kind.CHANNEL, id, n, "Channel (this TV)") }
        return out
    }
}

/** Living room review #17: the checklist's words, kept pure for tests. */
object HiddenWords {
    /** "Hidden: French and English (Uk). Settings › Hidden brings them back." Names, not a count, up to three. */
    fun confirm(names: List<String>, hide: Boolean): String {
        val shown = names.map { it.trim().titleCase() }.distinct()
        val list = when {
            shown.size <= 2 -> shown.joinToString(" and ")
            shown.size == 3 -> "${shown[0]}, ${shown[1]} and ${shown[2]}"
            else -> "${shown[0]}, ${shown[1]} and ${shown.size - 2} more"
        }
        return if (hide) "Hidden: $list. Show brings ${if (shown.size == 1) "it" else "them"} back."
        else "Showing again: $list"
    }

    /** The line under "Hide by country or language". */
    fun prefixIntro(found: Int): String =
        if (found == 0) "No country or language shows up in your section names. Tick sections below to hide them."
        else "These countries and languages appear in your section names. Hiding one hides every section with it, including ones added later."

    /** Which bulk actions make sense for what's ticked: (hide, show). Show only when a ticked one is hidden. */
    fun actions(picked: Collection<Pair<Char, String>>, hiddenNow: (Pair<Char, String>) -> Boolean): Pair<Int, Int> =
        picked.count { !hiddenNow(it) } to picked.count { hiddenNow(it) }
}
