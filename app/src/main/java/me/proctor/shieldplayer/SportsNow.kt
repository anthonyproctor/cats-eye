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
    private val filler = re("""\b(paid programming|infomercial|off[ -]air|no information|no program(s|me|mes|ming)?|station sign|sign off|test card)\b""")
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

    /** "Arsenal v Chelsea", "Duke at UNC": a title naming two sides. */
    fun namesTeams(title: String) = versus.containsMatchIn(title.take(200).replace(atTime, " "))

    /** Nothing on: paid programming, off air, a placeholder, or "TBA", unless it's one side of a game ("TBA at Broncos", a playoff game before the other side is known). */
    fun isFiller(title: String) = title.take(200).let { filler.containsMatchIn(it) || placeholder.containsMatchIn(it) || (unknown.containsMatchIn(it) && !namesTeams(it.replace("@", " at "))) } // ("TBA @ 8:30PM" is a time, not a side)
    private val unknown = re("""\b(to be announced|tba)\b""")

    /**
     * 1.49.2: "No EVENT Today", "No games scheduled", "F1 TV: No Event", "Next event: Abu Dhabi": a channel saying nothing is on. Only as the
     * whole title's start, or after a channel's name and a colon, bar or dash, and only with words that say when ("No Limit Wrestling",
     * "UFC 340: No Contest" and "No. 5 Duke at No. 12 Kansas" are sport).
     */
    private val placeholder = re("""(^|[:|\u2013-]\s*)[^\p{L}\p{N}]*(""" +
        """(there (is|are) )?no (live |more |upcoming |scheduled |current )*(events?(?=\s*($|[-:|.,!(\u2013]|today|tonight|scheduled|currently|now|available|airing|at (this|the)|right now|this (week|evening|afternoon|morning)))""" +
        """|(games?|match(es)?|races?|fights?|sessions?)(?=\s+(today|tonight|scheduled|currently|available|airing|at (this|the) (time|moment)|right now|this (week|evening|afternoon|morning))))""" +
        """|(the )?next (live )?(event|game|match|race|fight|session|broadcast)(?=\s*($|[-:|@(\u2013]|is\b|starts?\b|begins?\b|on\b|at\b|in\b|today|tomorrow|tonight|\d)))""")

    // Living room review #11: "Arizona's Family News at 10PM" read as a game ("X at Y"). A time after "at" isn't a team.
    private val atTime = re("""\b(at|@)\s+(\d{1,2}(:\d{2})?\s*([ap]\.?m\.?)?|noon|midnight|night|home)(?![\w])""")
    // Podcasts, news and talk never count as live sports, even on a sports channel, unless the guide makes it a game.
    private val notSports = re("""\b(podcast|news|newscast|newsroom|nightly|talk|talkshow|radio|debate|call-?in|weather|traffic)\b""")

    /** Living room review #11: a title that's a podcast, a newscast or a talk show. */
    fun isNewsOrTalk(title: String) = notSports.containsMatchIn(title.take(200))

    /** A game or match, not a show about sport. */
    fun isEvent(title: String, epgCategory: String?): Boolean {
        val t = title.take(200).replace(atTime, " ")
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

    /** Team nicknames to their leagues, from the Your Teams catalog ("Nuggets" -> NBA; "Kings" -> NBA and NHL). */
    private val teamLeagues: Map<String, Set<SportTag>> by lazy {
        val out = HashMap<String, MutableSet<SportTag>>()
        for ((key, display) in me.proctor.shieldplayer.sync.Teams.ALL) {
            val tag = when (key.substringBefore('.')) { "nfl" -> SportTag.NFL; "nba" -> SportTag.NBA; "nhl" -> SportTag.NHL; "mlb" -> SportTag.MLB; else -> null } ?: continue
            val nick = display.substringBefore(" (").trim()
            if (nick.length >= 3) out.getOrPut(nick.lowercase()) { HashSet() } += tag
        }
        out
    }
    private val nickRe: Regex by lazy { Regex("""(?i)\b(${teamLeagues.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }})\b""") }

    /**
     * Living room review #11: Nuggets at Raptors and Canucks at Bruins were filed under "More sports". A game whose
     * two teams belong to one league names that league ("Kings" alone is ambiguous; with "Bruins" it's the NHL).
     */
    fun leagueByTeams(title: String): SportTag? {
        val t = title.take(200)
        if (!versus.containsMatchIn(t.replace(atTime, " "))) return null
        val hits = nickRe.findAll(t).map { teamLeagues[it.value.lowercase()].orEmpty() }.toList()
        if (hits.size < 2) return null
        val common = hits.drop(1).fold(hits.first()) { acc, l -> acc intersect l }
        return common.singleOrNull()
    }

    /** The last word of every US pro city or region, and the words that come before a bare nickname. */
    private val beforeNick = ("arizona phoenix atlanta baltimore boston england brooklyn buffalo carolina charlotte chicago cincinnati cleveland colorado columbus dallas texas denver detroit edmonton calgary vancouver winnipeg toronto montreal ottawa " +
        "florida miami tampa bay green golden state houston indiana indianapolis jacksonville kansas city vegas angeles la los anaheim memphis milwaukee minnesota nashville tennessee orleans new york ny jersey oakland oklahoma orlando philadelphia pittsburgh " +
        "portland sacramento athletics antonio diego francisco sf jose seattle louis utah washington dc " +
        "at v vs the live and nfl nba nhl mlb football basketball hockey baseball").split(" ").toSet()
    /** 1.49.1: a pro nickname after another town's name ("Brisbane Heat", "Sydney Kings"): not that team. */
    fun otherCity(title: String): Boolean = title.take(200).let { t ->
        nickRe.findAll(t).any { m -> Regex("([\\p{L}]+)\\.?\\s+$").find(t.substring(0, m.range.first))?.let { it.groupValues[1].lowercase() !in beforeNick } == true }
    }

    /** Words of the teams' own names ("Red" Sox, "Trail" Blazers, "Wisconsin" Badgers), and what else may stand before one. */
    private val nameWords by lazy { me.proctor.shieldplayer.sync.Teams.ALL.values.flatMap { it.substringBefore(" (").lowercase().split(' ') }.toSet() + "go uw your our my this inside about with for from on to of everything classic best all".split(" ") }
    /** 1.51: an unknown word right before one of [nicks]: "Team Nuggets", "Sydney Kings". Not a city, nor part of a team's name ("Boston Red Sox", "Chiefs Broncos"). */
    fun oddWordBefore(title: String, nicks: List<String>): Boolean = nicks.any { n -> Regex("(?i)([\\p{L}]+)(?:['’]s|\\.)?\\s+${Regex.escape(n)}\\b").find(title.take(200))?.let { m -> m.groupValues[1].lowercase().let { it !in beforeNick && it !in nameWords } } == true }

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
        // League from the guide (title and category), then the teams it names, then the channel's section; generic
        // sports words last (living room review #11).
        val progTag = best(programmeTag(title, epgCategory), leagueByTeams(title))
        val event = isEvent(title, epgCategory)
        // A podcast, newscast or talk show isn't live sports, even on a sports channel, unless it's a game.
        if (!event && isNewsOrTalk(title)) return null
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

/**
 * The badge on a Sports Now card (living room 1.17 item 11): a game ESPN says is over is a REPLAY, never LIVE; a
 * programme titled as a replay is too; "IN 0 MIN" reads "STARTING NOW".
 */
object SportsBadge {
    /** 1.49.1: not "classic" alone: the Champions Classic is live. An old "Classic" is caught with the other reruns (OtherEvents.isRerun). */
    private val REPLAY = Regex("(?i)\\b(replay|re-?air|encore|rebroadcast|classic (game|match|fight))\\b|^\\s*classic\\b|\\(r\\)")
    enum class Kind { LIVE, ON_NOW, REPLAY, SOON }
    fun of(onNow: Boolean, event: Boolean, title: String, gameFinal: Boolean, startSec: Long, nowSec: Long): Pair<Kind, String> = when {
        onNow && (gameFinal || REPLAY.containsMatchIn(title)) -> Kind.REPLAY to "REPLAY"
        onNow -> if (event) Kind.LIVE to "LIVE" else Kind.ON_NOW to "ON NOW"
        else -> ((startSec - nowSec) / 60).let { m -> Kind.SOON to (if (m <= 0) "STARTING NOW" else "IN $m MIN") }
    }
}

object SportsNowPlan {
    const val SOON_S = 3600L
    const val MAX_ITEMS = 200

    /** Followed teams first, then games in progress by start time, then other sports programming. */
    fun order(items: List<SportsItem>): List<SportsItem> = items
        .distinctBy { it.channel.streamId }
        .sortedWith(compareBy<SportsItem>({ !it.mine }, { !it.event }, { it.start }, { it.channel.number ?: Int.MAX_VALUE }, { it.channel.name.lowercase() }))
        .take(MAX_ITEMS)

    /**
     * 1.49.1: the On now row: what's on, then the replays. While the list is open ([keep]: its cards' keys as shown) every card holds its
     * place, whatever its badge says by now; one that wasn't there goes in after its neighbour.
     */
    fun arrange(cards: List<SportsCard>, keep: List<String>, replay: (SportsCard) -> Boolean): List<SportsCard> {
        val next = cards.partition { !replay(it) }.let { (on, was) -> on + was }
        if (keep.isEmpty()) return next
        val byKey = next.associateBy { it.key }; val held = keep.toHashSet()
        val out = keep.mapNotNullTo(ArrayList()) { byKey[it] }
        next.forEachIndexed { i, c -> if (c.key !in held) out.add(if (i == 0) 0 else out.indexOfFirst { it.key == next[i - 1].key } + 1, c) }
        return out
    }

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
enum class GuideFilter(val label: String, val chip: String) {
    ALL("All channels", "All"), SPORTS("Sports only", "Sports"), FAVORITES("Favorites", "Favorites");

    fun next() = entries[(ordinal + 1) % entries.size]

    companion object {
        fun parse(s: String?) = entries.firstOrNull { it.name == s } ?: ALL

        /**
         * The guide's sections after the filter. [sections] are already free of hidden sections and channels, so the
         * filter can only narrow them. Empty sections drop out.
         */
        fun apply(sections: List<Pair<String, List<Channel>>>, f: GuideFilter, sports: (Channel) -> Boolean, favorites: List<String>,
                  hasGuide: (Channel) -> Boolean = { true }): List<Pair<String, List<Channel>>> = when (f) {
            ALL -> sections
            // Living room 1.17 #10: Sports only jumped to F1 TV with "No guide information". Channels with no guide
            // data are skipped, unless no sports channel has any (then they're all shown, as before).
            SPORTS -> {
                val picked = sections.map { (n, l) -> n to l.filter(sports) }.filter { it.second.isNotEmpty() }
                val withData = picked.map { (n, l) -> n to l.filter(hasGuide) }.filter { it.second.isNotEmpty() }
                withData.ifEmpty { picked }
            }
            // 1.40.1: one "Favorites" section in the profile's order (the Home row's), not split by the provider's sections.
            FAVORITES -> {
                val pos = favorites.withIndex().associate { it.value to it.index }
                val picked = sections.flatMap { it.second }.filter { it.streamId in pos }.distinctBy { it.streamId }.sortedBy { pos[it.streamId] }
                if (picked.isEmpty()) emptyList() else listOf("Favorites" to picked)
            }
        }
    }
}

/** One Sports Now card: a game with every channel showing it (best first), or one programme that matched no game. */
data class SportsCard(val game: me.proctor.shieldplayer.game.Game?, val feeds: List<SportsItem>) {
    val best get() = feeds.first()
    val key get() = game?.let { "g:${it.league.key}:${it.id}" } ?: "c:${best.channel.streamId}"
    val mine get() = feeds.any { it.mine }
}

/**
 * gc-fix (owner: "I filtered to nfl games and I see a handful of the raiders browns game"): Sports Now shows one card
 * per GAME. Best feed keeps numbered event channels apart in channel lists (1.16.2 M2); here each channel's
 * now-playing title, or its own name, is matched to a game on ESPN's scoreboard by BOTH teams, inside the game's
 * time window, so two games between the same teams on different days never merge. A team channel with no guide
 * ("NFL CLEVELAND BROWNS") joins its team's live game. Pure; tested in GameGroupsTest.
 */
object GameGroups {
    /** A programme counts for a game from 2 h before kickoff to 6 h after (overlap). */
    const val BEFORE_MS = 2 * 3600_000L
    const val AFTER_MS = 6 * 3600_000L

    /** Superscripts and modifier letters out ("Browns ᴸᶦᵛᵉ" -> "Browns"), " :" -> ":", spaces squeezed. */
    fun normalize(s: String): String {
        val sb = StringBuilder(minOf(s.length, 240))
        for (ch in s.take(240)) {
            val c = ch.code
            val drop = c in 0x02B0..0x02FF || c in 0x1D2C..0x1DBF || c in 0x2070..0x209F || c == 0xB9 || c == 0xB2 || c == 0xB3 ||
                c in 0xA770..0xA771 || c == 0x2122 || c == 0x00AE
            if (!drop) sb.append(if (ch.isWhitespace()) ' ' else ch)
        }
        return sb.toString().replace(Regex(" +:"), ":").replace(Regex(" {2,}"), " ").trim()
    }

    private fun teamIn(text: String, t: me.proctor.shieldplayer.game.GameTeam, league: me.proctor.shieldplayer.game.League, uniqueCity: Boolean): Boolean =
        me.proctor.shieldplayer.game.GameMatch.mentions(text, t, league) || (uniqueCity && t.location.length >= 4 && me.proctor.shieldplayer.game.GameMatch.words(text, t.location))

    private fun inWindow(g: me.proctor.shieldplayer.game.Game, startS: Long, stopS: Long): Boolean {
        val k = g.startMs ?: return true
        return startS * 1000 < k + AFTER_MS && stopS * 1000 > k - BEFORE_MS
    }

    /** Cities that name exactly one team in their league ("Cleveland" yes, "Los Angeles" no). */
    private fun uniqueCities(games: List<me.proctor.shieldplayer.game.Game>): Set<String> =
        games.flatMap { g -> listOf(g.home, g.away).map { g.league to it } }.distinctBy { it.first to it.second.id }
            .groupBy { it.first to it.second.location.lowercase() }.filter { it.value.size == 1 && it.key.second.isNotBlank() }
            .map { "${it.key.first.key}|${it.key.second}" }.toSet()

    /** The one game both teams of which this channel's name or programme names, inside the window; else null. */
    fun gameFor(item: SportsItem, games: List<me.proctor.shieldplayer.game.Game>, cities: Set<String> = uniqueCities(games)): me.proctor.shieldplayer.game.Game? {
        if (me.proctor.shieldplayer.game.GameMatch.isRedZone(item.channel.name) || me.proctor.shieldplayer.game.GameMatch.isRedZone(item.title)) return null
        val text = normalize(item.channel.name) + " | " + normalize(item.title)
        val hint = me.proctor.shieldplayer.game.GameMatch.leagueHint(text, item.section)
        val pool = games.filter { (hint == null || it.league == hint) && inWindow(it, item.start, item.stop) }
        fun uc(g: me.proctor.shieldplayer.game.Game, t: me.proctor.shieldplayer.game.GameTeam) = "${g.league.key}|${t.location.lowercase()}" in cities
        val hits = pool.filter { g -> teamIn(text, g.home, g.league, uc(g, g.home)) && teamIn(text, g.away, g.league, uc(g, g.away)) }
        hits.singleOrNull()?.let { return it }
        // A doubleheader: the same two teams twice in a day. The one that's on, else the one that starts nearest the programme.
        if (hits.size > 1 && hits.distinctBy { it.league to setOf(it.home.id, it.away.id) }.size == 1)
            return hits.singleOrNull { it.live } ?: hits.minByOrNull { kotlin.math.abs((it.startMs ?: 0) - item.start * 1000) }
        if (hits.isEmpty()) me.proctor.shieldplayer.game.GameMatch.abbrPair(normalize(item.title))?.let { (x, y) ->
            pool.filter { setOf(it.home.abbr, it.away.abbr) == setOf(x, y) }.singleOrNull()?.let { return it }
        }
        return null
    }

    /** A team channel with no programme now ("NFL CLEVELAND BROWNS"): the live game of the one team its name names. */
    fun liveGameForTeamChannel(c: Channel, section: String?, games: List<me.proctor.shieldplayer.game.Game>): me.proctor.shieldplayer.game.Game? {
        if (me.proctor.shieldplayer.game.GameMatch.isRedZone(c.name)) return null
        val n = normalize(c.name)
        val hint = me.proctor.shieldplayer.game.GameMatch.leagueHint(n, section)
        val hits = games.filter { g -> g.live && (hint == null || g.league == hint) && (me.proctor.shieldplayer.game.GameMatch.mentions(n, g.home, g.league) || me.proctor.shieldplayer.game.GameMatch.mentions(n, g.away, g.league)) }
        return hits.singleOrNull()
    }

    /**
     * Cards: games first (followed teams, then live, then kickoff), each with its feeds best first by [rank]; then the
     * programmes that matched no game, in their own order. [idle] are sports channels with no programme now; only
     * team channels whose team is live join, never on their own.
     */
    fun group(items: List<SportsItem>, games: List<me.proctor.shieldplayer.game.Game>, idle: List<Pair<Channel, String?>> = emptyList(),
              rank: (List<Channel>) -> List<Channel> = { it }, rankGame: (List<Channel>) -> List<Channel> = rank): List<SportsCard> {
        val cities = uniqueCities(games)
        val byGame = LinkedHashMap<String, Pair<me.proctor.shieldplayer.game.Game, MutableList<SportsItem>>>()
        val rest = ArrayList<SportsItem>()
        for (it in items) {
            val g = if (games.isEmpty()) null else gameFor(it, games, cities)
            if (g == null) rest += it else byGame.getOrPut("${g.league.key}:${g.id}") { g to ArrayList() }.second += it
        }
        val seen = items.mapTo(HashSet()) { it.channel.streamId }
        for ((c, sec) in idle) {
            if (!seen.add(c.streamId)) continue
            val g = liveGameForTeamChannel(c, sec, games) ?: continue
            val entry = byGame.getOrPut("${g.league.key}:${g.id}") { g to ArrayList() }
            val tag = entry.second.firstOrNull()?.tag ?: SportsDetect.categoryTag(sec ?: "") ?: SportTag.OTHER
            val s = (g.startMs ?: 0) / 1000
            entry.second += SportsItem(c, tag, g.name, s, s + 4 * 3600, true, entry.second.any { it.mine }, sec)
        }
        val gameCards = byGame.values.map { (g, l) ->
            // The ESPN match names the league (living room review #11: NBA games were under "More sports"; 1.44: a college
            // game on a channel named "AHL COLORADO EAGLES" was under NHL).
            val tag = tagOf(g.league)
            val byId = l.associateBy { it.channel.streamId }
            SportsCard(g, rankGame(l.map { it.channel }).mapNotNull { byId[it.streamId]?.let { i -> if (i.tag != tag) i.copy(tag = tag) else i } })
        }.sortedWith(compareBy<SportsCard>({ !it.mine }, { it.game?.live != true }, { it.game?.startMs ?: Long.MAX_VALUE }))
        return gameCards + collapseGeneric(rest, rank)
    }

    fun tagOf(l: me.proctor.shieldplayer.game.League): SportTag = when (l) {
        me.proctor.shieldplayer.game.League.NFL -> SportTag.NFL; me.proctor.shieldplayer.game.League.NBA -> SportTag.NBA
        me.proctor.shieldplayer.game.League.NHL -> SportTag.NHL; me.proctor.shieldplayer.game.League.MLB -> SportTag.MLB
        me.proctor.shieldplayer.game.League.NCAAF -> SportTag.COLLEGE
    }

    /**
     * Living room review #11: four untitled "College Football" cards. Programmes that matched no game but share a
     * title, a time slot and a channel group are one card with several feeds.
     */
    fun collapseGeneric(rest: List<SportsItem>, rank: (List<Channel>) -> List<Channel> = { it }): List<SportsCard> {
        val groups = LinkedHashMap<String, MutableList<SportsItem>>()
        for (i in rest) {
            val k = listOf(normalize(i.title).lowercase(), i.start, i.section?.trim()?.lowercase() ?: "#${i.channel.categoryId}").joinToString("|")
            groups.getOrPut(k) { ArrayList() } += i
        }
        return groups.values.map { l ->
            if (l.size == 1) SportsCard(null, l) else { val byId = l.associateBy { it.channel.streamId }; SportsCard(null, rank(l.map { it.channel }).mapNotNull { byId[it.streamId] }) }
        }
    }

    fun filter(cards: List<SportsCard>, chip: SportTag?) = if (chip == null) cards else cards.filter { c -> c.feeds.any { it.tag == chip } }
}

/**
 * 1.22 item 5: the guide leads with the channels this household actually watches. Favorites first (in their order),
 * then the most recently watched, at most [max], as a "Your channels" section at the top. Those channels leave their
 * usual sections (each channel is listed once), and everything else stays in its place, so the full list is all
 * there below. Nothing watched and no favorites: the guide is as before. Pure (GuideOrderTest).
 */
object GuideOrder {
    const val SECTION = "Your channels"
    const val MAX = 20

    fun yoursFirst(sections: List<Pair<String, List<Channel>>>, favorites: List<String>, recents: List<String>, max: Int = MAX): List<Pair<String, List<Channel>>> =
        withPicks(sections, picks(sections, favorites, recents, max))

    /** The ids "Your channels" holds, in order (review 1.22 B-S6: worked out once per visit to the guide, then kept). */
    fun picks(sections: List<Pair<String, List<Channel>>>, favorites: List<String>, recents: List<String>, max: Int = MAX): List<String> {
        val ids = HashSet<String>()
        sections.forEach { (_, chs) -> chs.forEach { ids += it.streamId } }
        return (favorites + recents).distinct().filter { it in ids }.take(max)
    }

    /** [sections] led by "Your channels" holding [picks] (those leave their sections). */
    fun withPicks(sections: List<Pair<String, List<Channel>>>, picks: List<String>): List<Pair<String, List<Channel>>> {
        val byId = LinkedHashMap<String, Channel>()
        sections.forEach { (_, chs) -> chs.forEach { byId.putIfAbsent(it.streamId, it) } }
        val pick = picks.mapNotNull { byId[it] }
        if (pick.isEmpty()) return sections
        val ids = pick.map { it.streamId }.toHashSet()
        val rest = sections.map { (n, chs) -> n to chs.filter { it.streamId !in ids } }.filter { it.second.isNotEmpty() }
        // (A channel the provider lists in two sections stays in both below, as before this release.)
        return listOf(SECTION to pick) + rest
    }
}
