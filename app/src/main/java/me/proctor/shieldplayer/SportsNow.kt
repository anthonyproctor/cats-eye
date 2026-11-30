package me.proctor.shieldplayer

/**
 * 1.14 Sports Now: what sports are on right now across the live lineup, in one place. Pure detection and ordering
 * (tested in SportsNowTest); AppState feeds it the guide's now-playing programmes and the screen adds ESPN scores.
 */
enum class SportTag(val label: String) {
    NFL("NFL"), NBA("NBA"), NHL("NHL"), MLB("MLB"), COLLEGE("College"), SOCCER("Soccer"), FIGHT("UFC & Boxing"),
    MOTOR("Motorsport"), GOLF("Golf"), TENNIS("Tennis"), OTHER("More sports");
}

object SportsDetect {
    private fun re(s: String) = Regex(s, RegexOption.IGNORE_CASE)

    // Order matters: the first match names the sport. College before the pro leagues ("NCAA Football" isn't NFL).
    private val tags: List<Pair<SportTag, Regex>> = listOf(
        SportTag.COLLEGE to re("""\b(ncaa[fb]?|college|cfb|cbb|big ten|big 12|sec network|acc network|pac-?12|march madness|bowl game)\b"""),
        // "AFC"/"NFC" with a playoff word is the NFL (1.16.2 L2); a bare "AFC" is no longer read as soccer.
        SportTag.NFL to re("""\b(nfl|red ?zone|sunday ticket|thursday night football|monday night football|sunday night football|[an]fc (championship|wild ?card|divisional|playoffs?|title game|north|south|east|west))\b"""),
        SportTag.NBA to re("""\b(nba|wnba|g league)\b"""),
        SportTag.NHL to re("""\b(nhl|ahl|ohl|whl|qmjhl|hockey)\b"""),
        SportTag.MLB to re("""\b(mlb|baseball|world series)\b"""),
        SportTag.SOCCER to re("""\b(soccer|epl|premier league|mls|la ?liga|serie a|bundesliga|ligue 1|liga mx|uefa|champions league|europa league|fa cup|efl|eredivisie|world cup|futbol|f[uú]tbol|fc|cf)\b"""),
        SportTag.FIGHT to re("""\b(ufc|mma|boxing|bellator|pfl|fight night|wwe|aew|wrestling)\b"""),
        SportTag.MOTOR to re("""\b(f1|formula ?1|formula one|nascar|indycar|motogp|grand prix|motorsports?|racing|supercross)\b"""),
        SportTag.GOLF to re("""\b(golf|pga|lpga|liv golf|masters|ryder cup)\b"""),
        SportTag.TENNIS to re("""\b(tennis|atp|wta|wimbledon|us open tennis|roland garros)\b"""),
    )
    // Sports words that don't name one sport. Football and basketball alone are ambiguous across leagues.
    private val generic = re("""\b(sports?|sport|espn\w*|fox sports|bein|dazn|tsn|sportsnet|sky sports|bt sport|tnt sports|cbs sports|nbc sports|game ?pass|ppv|peacock|fight pass|olympics?|olympic|football|basketball|rugby|cricket|volleyball|lacrosse|athletics|cycling|darts|snooker|skiing|curling|ski)\b""")
    // XMLTV categories (DVB genre names and the common free text ones) that mean sports.
    private val epgSports = re("""\b(sports?|sport|football|soccer|basketball|baseball|hockey|ice hockey|golf|tennis|boxing|martial arts|mma|wrestling|motor ?sports?|racing|rugby|cricket|athletics|olympics|team sports|equestrian|winter sports|water sport|cycling)\b""")
    // A game: "Broncos at Chiefs", "Arsenal v Chelsea", "DEN @ PIT", "Nuggets vs. Bucks".
    private val versus = re("""\S\s+(at|vs\.?|v\.?|@)\s+\S""")
    // Not a game: shows about sport.
    private val talk = re("""\b(talk|tonight|highlights?|center|centre|report|show|countdown|pre-?game|post-?game|preview|review|magazine|news|classic|replay|rewind|encore|recap|analysis|live from|weigh-in|press conference|draft|fantasy|insider|podcast|debate|daily)\b""")
    // Filler that never counts as sports, even on a sports channel.
    private val filler = re("""\b(paid programming|infomercial|off air|no information|no programme|to be announced|tba|station sign|sign off|test card)\b""")
    // A sport word right before the event marker: "NFL Football", "College Basketball", "MLB Baseball", "UFC 310".
    private val eventName = re("""\b(nfl|nba|nhl|mlb|wnba|ncaa[fb]?|college|mls|premier league|serie a|la ?liga|bundesliga|ligue 1)\s+(football|basketball|hockey|baseball|soccer|game)\b|\bufc\s+\d+|\bgrand prix\b|\bfight night\b|\bmain card\b|\bmatchday\b""")

    /** A provider section name ("US| NFL GAMES", "UK | Sky Sports", "ESPN+") as sports, or null when it isn't. */
    fun categoryTag(name: String): SportTag? {
        val n = name.take(200)
        if (Catalog.isAdult(n)) return null
        tags.firstOrNull { it.second.containsMatchIn(n) }?.let { return it.first }
        return if (generic.containsMatchIn(n)) SportTag.OTHER else null
    }

    /** True when an XMLTV category names a sport. */
    fun epgIsSports(epgCategory: String?): Boolean = epgCategory != null && epgSports.containsMatchIn(epgCategory.take(80))

    fun isFiller(title: String) = filler.containsMatchIn(title.take(200))

    /** A game or match, not a show about sport. */
    fun isEvent(title: String, epgCategory: String?): Boolean {
        val t = title.take(200)
        if (isFiller(t)) return false
        val named = eventName.containsMatchIn(t)
        val vs = versus.containsMatchIn(t)
        if (talk.containsMatchIn(t) && !vs) return false
        if (vs || named) return true
        // "Sports event" / "Live" categories some guides use for games.
        return epgCategory != null && Regex("(?i)\\b(sports? event|live sport|match|game)\\b").containsMatchIn(epgCategory.take(80))
    }

    /** The sport the programme names, from its title and guide category, or null. */
    fun programmeTag(title: String, epgCategory: String?): SportTag? {
        val both = title.take(200) + " | " + (epgCategory?.take(80) ?: "")
        tags.firstOrNull { it.second.containsMatchIn(both) }?.let { return it.first }
        return if (epgIsSports(epgCategory) || generic.containsMatchIn(title.take(200))) SportTag.OTHER else null
    }

    /** The more specific of two tags (anything beats OTHER). */
    fun best(a: SportTag?, b: SportTag?): SportTag? = when {
        a == null -> b; b == null -> a; a == SportTag.OTHER -> b; else -> a
    }

    /**
     * Is this programme sports, and which? [categoryName] is the channel's provider section. A channel outside any
     * sports section counts only for a game ("NFL Football: Broncos at Chiefs" on a local station) or a programme its
     * guide files under sports; a "Sports Tonight" segment on a news channel stays out.
     */
    fun classify(categoryName: String?, title: String?, epgCategory: String?, channelName: String = ""): Pair<SportTag, Boolean>? {
        val catTag = categoryName?.let(::categoryTag) ?: channelName.takeIf { it.isNotEmpty() }?.let { n -> tags.firstOrNull { it.second.containsMatchIn(n.take(200)) }?.first }
        if (title == null) return null
        if (isFiller(title)) return null
        // A guide that files it as something else (News, Movie) wins over a sports section, unless it's a game.
        val epgSaysOther = epgCategory != null && !epgIsSports(epgCategory)
        val progTag = programmeTag(title, epgCategory)
        val event = isEvent(title, epgCategory)
        return when {
            catTag != null && epgSaysOther && !event && progTag == null -> null
            catTag != null -> (best(progTag, catTag) ?: SportTag.OTHER) to event
            progTag != null && (event && progTag != SportTag.OTHER || epgIsSports(epgCategory)) -> progTag to event
            else -> null
        }
    }

    /** Cheap pre-check for a guide title (one pass over the title pool per guide load, never per tick). */
    fun titleLooksSporty(title: String): Boolean {
        val t = title.take(200)
        if (isFiller(t)) return false
        return eventName.containsMatchIn(t) || (tags.any { it.second.containsMatchIn(t) } && versus.containsMatchIn(t))
    }
}

/** One card on Sports Now. */
data class SportsItem(
    val channel: Channel, val tag: SportTag, val title: String, val start: Long, val stop: Long,
    val event: Boolean, val mine: Boolean, val section: String?,
)

object SportsNowPlan {
    const val SOON_S = 3600L
    const val MAX_ITEMS = 200

    /** Followed teams first, then games in progress by start time, then other sports programming. */
    fun order(items: List<SportsItem>): List<SportsItem> = items
        .distinctBy { it.channel.streamId }
        .sortedWith(compareBy<SportsItem>({ !it.mine }, { !it.event }, { it.start }, { it.channel.number ?: Int.MAX_VALUE }, { it.channel.name.lowercase() }))
        .take(MAX_ITEMS)

    /** Starting in the next hour: games only, soonest first, followed teams first. */
    fun soon(items: List<SportsItem>): List<SportsItem> = items
        .filter { it.event }
        .distinctBy { it.channel.streamId }
        .sortedWith(compareBy<SportsItem>({ !it.mine }, { it.start }, { it.channel.name.lowercase() }))
        .take(MAX_ITEMS)

    /** The filter chips: All, then each sport present, in a fixed order. */
    fun chips(items: List<SportsItem>): List<SportTag?> = listOf<SportTag?>(null) + SportTag.entries.filter { t -> items.any { it.tag == t } }

    fun filter(items: List<SportsItem>, chip: SportTag?) = if (chip == null) items else items.filter { it.tag == chip }

    /** ESPN scoreboards that could match these cards (only for sports ESPN's scoreboard covers). */
    fun leagues(items: List<SportsItem>): Set<me.proctor.shieldplayer.game.League> = items.filter { it.event }.mapNotNull {
        when (it.tag) {
            SportTag.NFL -> me.proctor.shieldplayer.game.League.NFL; SportTag.NBA -> me.proctor.shieldplayer.game.League.NBA
            SportTag.NHL -> me.proctor.shieldplayer.game.League.NHL; SportTag.MLB -> me.proctor.shieldplayer.game.League.MLB
            SportTag.COLLEGE -> me.proctor.shieldplayer.game.League.NCAAF; else -> null
        }
    }.toSet()
}

/** 1.14 guide filter: All channels, Sports only (Sports Now's own detection), or Favorites. Per profile. */
enum class GuideFilter(val label: String) {
    ALL("All channels"), SPORTS("Sports only"), FAVORITES("Favorites");

    fun next() = entries[(ordinal + 1) % entries.size]

    companion object {
        fun parse(s: String?) = entries.firstOrNull { it.name == s } ?: ALL

        /**
         * The guide's sections after the filter. [sections] are already free of hidden sections and channels, so the
         * filter can only narrow them. Empty sections drop out.
         */
        fun apply(sections: List<Pair<String, List<Channel>>>, f: GuideFilter, sports: (Channel) -> Boolean, favorites: Set<String>): List<Pair<String, List<Channel>>> = when (f) {
            ALL -> sections
            SPORTS -> sections.map { (n, l) -> n to l.filter(sports) }.filter { it.second.isNotEmpty() }
            FAVORITES -> sections.map { (n, l) -> n to l.filter { it.streamId in favorites } }.filter { it.second.isNotEmpty() }
        }
    }
}
