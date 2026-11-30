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

    /** "AR - Movies" -> "AR"; null when the name has no country or language prefix. */
    fun of(name: String): String? {
        val m = RE.find(name.take(200)) ?: return null
        val tok = m.groupValues[1].uppercase()
        return tok.takeIf { it !in NOT_A_PLACE }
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
            .filter { it.total >= minSections }
            .sortedWith(compareByDescending<Info> { it.total }.thenBy { it.prefix })
    }
}

/** One hidden thing, for Settings > Hidden. */
data class HiddenItem(val kind: Kind, val key: String, val label: String, val detail: String) {
    enum class Kind { SECTION, PREFIX, OLD_CATEGORY, CHANNEL }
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
