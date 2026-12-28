package me.proctor.shieldplayer.game

import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.GameGroups
import me.proctor.shieldplayer.SportTag
import me.proctor.shieldplayer.SportsCard
import me.proctor.shieldplayer.SportsDetect
import me.proctor.shieldplayer.SportsItem

/**
 * 1.49 Other games (docs/design/spec.md "1.49"): RedZone and NFL Network, the other sports on now, and scores for soccer
 * and men's college basketball. Those two stay off [League] on purpose: the Game Companion, fantasy and bets all switch on
 * it, and none of them reads these boards. Plain Kotlin, tested in OtherGamesTest.
 */

/** A card's score as the TV may show it: "NE 0 at NYJ 14" and "Q2". */
data class ShownScore(val line: String, val period: String)

object NflChannels {
    enum class Kind(val key: String, val title: String) { REDZONE("redzone", "NFL RedZone"), NETWORK("network", "NFL Network") }

    /** One feed of the channel and what its guide says is on (null: nothing). */
    data class Feed(val channel: Channel, val title: String?)

    private const val END = "(?=(hd|fhd|uhd|sd|4k)?(?![a-z0-9]))"
    private val redZone = Regex("(?i)(?<![a-z0-9])(nfl)?[\\s._-]*red[\\s._-]*zone$END")
    private val network = Regex("(?i)(?<![a-z0-9])(nfl[\\s._-]*net(work)?|nfln)$END")
    private val college = Regex("(?i)\\b(college|ncaa\\w*|cfb)\\b")
    private val anyNfl = Regex("(?i)\\bnfl\\b")
    private val off = Regex("(?i)\\b(off[ -]?(the )?air|returns?|returning|resumes?|sign[ -]?off|no (programming|programme|event|games?)|coming (up|soon)|begins|starts|next|tba|to be announced|paid programming)\\b")

    /** "NFL RED ZONE", "US: NFL RedZone HD", "NFL NETWORK HD"; null for any other channel. */
    fun kind(name: String): Kind? {
        val n = GameGroups.normalize(name)
        return when {
            college.containsMatchIn(n) -> null
            redZone.containsMatchIn(n) -> Kind.REDZONE
            network.containsMatchIn(n) -> Kind.NETWORK
            else -> null
        }
    }

    /**
     * The feeds to offer while [liveNfl] NFL games are on; none otherwise. NFL Network is always on. RedZone goes by its
     * guide: any feed listed as RedZone or NFL is on; a feed whose guide says otherwise is out, and when that's all the
     * guide says, so are the feeds with no guide. With no guide at all it needs two games on at once.
     */
    fun on(kind: Kind, feeds: List<Feed>, liveNfl: Int): List<Feed> {
        if (liveNfl < 1) return emptyList()
        if (kind == Kind.NETWORK) return feeds
        fun says(f: Feed): Boolean? = f.title?.let { GameGroups.normalize(it) }?.takeIf { it.isNotBlank() }?.let { t ->
            !off.containsMatchIn(t) && !OtherEvents.notLive(t) && (redZone.containsMatchIn(t) || anyNfl.containsMatchIn(t))
        }
        val told = feeds.map { it to says(it) }
        return when {
            told.any { it.second == true } -> told.filter { it.second != false }.map { it.first }
            told.any { it.second == false } -> emptyList()
            else -> if (liveNfl >= 2) feeds else emptyList()
        }
    }
}

/** The two extra ESPN scoreboards. Soccer is every competition ESPN covers in one answer (402 games on 2026-10-24). */
enum class ExtraBoard(val key: String, val path: String, val url: String, val label: String, val sport: String) {
    SOCCER("soccer", "soccer/all", "https://site.api.espn.com/apis/site/v2/sports/soccer/all/scoreboard?limit=600", "Soccer", "soccer"),
    COLLEGE_BASKETBALL("mbb", SportLeague.MBB_PATH, "https://site.api.espn.com/apis/site/v2/sports/basketball/mens-college-basketball/scoreboard?groups=50&limit=600", "NCAAM", "basketball"),
}

/** A scoreboard's games one at a time as the answer arrives: only one game's text is ever held. */
object EventReader {
    private const val MAX_EVENT = 256 * 1024

    /** Every object in the top level's "events" list to [take] (one over [MAX_EVENT] is skipped). False when the answer was cut short. */
    fun each(r: java.io.Reader, take: (String) -> Unit): Boolean {
        val chunk = CharArray(8_192); val buf = StringBuilder(); val key = StringBuilder()
        var depth = 0; var str = false; var esc = false; var events = false; var holding = false; var last = ""
        while (true) {
            val n = r.read(chunk); if (n < 0) return false
            for (k in 0 until n) {
                val ch = chunk[k]
                if (holding && buf.length <= MAX_EVENT) buf.append(ch)
                if (str) {
                    when { esc -> esc = false; ch == '\\' -> esc = true; ch == '"' -> { str = false; if (depth == 1) last = key.toString() }; depth == 1 && key.length < 40 -> key.append(ch) }
                    continue
                }
                when (ch) {
                    '"' -> { str = true; key.setLength(0) }
                    '{', '[' -> {
                        if (ch == '[' && depth == 1 && last == "events") events = true
                        if (ch == '{' && depth == 2 && events) { holding = true; buf.setLength(0); buf.append(ch) }
                        if (++depth > GameJson.MAX_DEPTH) return false
                    }
                    '}', ']' -> {
                        depth--
                        if (holding && depth == 2) { holding = false; if (buf.length <= MAX_EVENT) take(buf.toString()) }
                        if (events && depth == 1) return true
                    }
                }
            }
        }
    }
}

/** A game on an extra board, its teams' names ready to look for (worked out once per read, not per channel). */
class BoardGame(val f: Fixture) {
    val home = names(f.home); val away = names(f.away)
    private fun names(s: SideTeam) = listOf(s.name, s.short, s.place).map(OtherEvents::fold).filter { it.length >= 3 }.distinct()
}

/**
 * Scores for the sports outside [League], read only while the Other games row or the side by side picker is open and a card
 * needs them. Its own small client, by [GameData]'s rules (single flight, backoff, foreground only, bounded): these boards run
 * past 3 MB, so they're read game by game and only what a card shows is kept. A score waits the channel's delay.
 */
object ExtraScores {
    const val AGE_MS = 60_000L
    const val MAX_GAMES = 200
    const val MAX_EVENTS = 600
    const val CAP = 12 * 1024 * 1024
    /** Reads [url] through the parser given; injected in tests. */
    @Volatile var fetch: (String, (java.io.Reader) -> List<Fixture>?) -> List<Fixture>? = { u, parse -> EspnHttp.stream(u, CAP, parse) }
    @Volatile var clock: () -> Long = System::currentTimeMillis

    private val boards = java.util.concurrent.ConcurrentHashMap<ExtraBoard, Pair<List<BoardGame>, Long>>()
    private val inFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<ExtraBoard>()
    private val backoff = java.util.concurrent.ConcurrentHashMap<ExtraBoard, Backoff>()
    private val history = LinkedHashMap<String, SpoilerBuffer<Fixture>>(16, 0.75f, true)

    fun parse(b: ExtraBoard, r: java.io.Reader): List<Fixture>? {
        val out = ArrayList<Fixture>()
        val whole = EventReader.each(r) { t ->
            if (out.size < MAX_EVENTS) GameJson.parseObj(t)?.let { e -> runCatching { SchedJson.fixture(b.path, e) }.getOrNull() }
                ?.let { f -> out += f.copy(home = f.home.copy(logo = null), away = f.away.copy(logo = null), network = null, note = null) }
        }
        return out.takeIf { whole }
    }

    /** What was last read, or null: never read, or too long ago to claim anything. Never waits. */
    fun peek(b: ExtraBoard): List<BoardGame>? = boards[b]?.takeIf { clock() - it.second <= GameData.MAX_STALE_MS }?.first

    /** Reads the board again when it's [AGE_MS] old. Blocks: off the main thread. */
    fun refresh(b: ExtraBoard) {
        val now = clock(); val off = backoff.getOrPut(b) { Backoff() }
        if (boards[b]?.let { now - it.second < AGE_MS } == true) return
        if (!GameData.foreground || !off.ready(now) || !inFlight.add(b)) return
        try {
            fun read(u: String) = runCatching { fetch(u) { parse(b, it) } }.getOrNull()
            val today = read(b.url) ?: run { off.failed(clock()); return }
            // After midnight Eastern a late game is only on yesterday's board (as GameData.scoreboard).
            val late = EspnScores.lateNightYesterday(now)?.let { d -> read(b.url + "&dates=$d") }.orEmpty()
            val ids = today.mapTo(HashSet()) { it.id }; val all = today + late.filter { it.id !in ids }
            // Stamped once it's all here: a slow answer stamped when it was asked for would show its scores early.
            val at = clock()
            boards[b] = all.map(::BoardGame) to at; off.ok()
            synchronized(history) {
                all.forEach { f -> if (f.state == "in" || f.state == "post" && f.key in history) history.getOrPut(f.key) { SpoilerBuffer(maxItems = 6) }.add(at, f) }
                fun trim(any: Boolean) { val it = history.entries.iterator(); while (history.size > MAX_GAMES && it.hasNext()) { val e = it.next(); if (any || e.value.newest()?.state != "in") it.remove() } }
                trim(false); trim(true)
            }
        } finally { inFlight.remove(b) }
    }

    fun fresh(key: String, delayMs: Long): Fixture? = synchronized(history) { history[key]?.fresh(clock(), delayMs, GameData.MAX_STALE_MS) }
    fun nextChangeAt(key: String, delayMs: Long): Long? = synchronized(history) { history[key]?.nextChangeAt(clock(), delayMs) }
    fun stillOn(key: String, delayMs: Long): Boolean = synchronized(history) { history[key]?.since(clock() - delayMs, GameData.MAX_STALE_MS) { it.state == "in" } } == true

    /** "38'", "Halftime", "1st half", "OT", "Final". */
    fun period(f: Fixture): String {
        val d = f.detail?.substringAfterLast(" - ")?.trim().orEmpty()
        return when {
            f.state == "post" -> "Final"
            d.equals("HT", true) || d.equals("Half", true) || d.equals("Halftime", true) -> "Halftime"
            d == "1st" || d == "2nd" -> "$d half"
            else -> d.ifEmpty { "Live" }
        }
    }

    internal fun games() = synchronized(history) { history.size }
    fun reset() {
        boards.clear(); inFlight.clear(); backoff.clear(); synchronized(history) { history.clear() }
        fetch = { u, parse -> EspnHttp.stream(u, CAP, parse) }; clock = System::currentTimeMillis
    }
}

/** Live events on the viewer's channels that matched no game on ESPN's five boards. */
object OtherEvents {
    /** One provider's dozens of event channels never fill the row: at most this many cards, and per sport. */
    const val MAX = 10
    const val PER_SPORT = 4

    private fun re(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private const val SPORT_WORDS = "nfl|nba|wnba|nhl|mlb|mls|ncaa\\w?|college|premier league|football|basketball|hockey|baseball|soccer|boxing|ufc|wwe|tennis|golf|racing|hardwood|espn"
    private val replayed = re("""\b(replays?|re-?air|encore|rebroadcast|rewind|highlights?|condensed|recap|preview|review|countdown|pre-?game|post-?game|pre-?match|post-?match|best of (?!\d|three|five|seven)|greatest|weigh-?ins?|press conference|documentary|delayed|on demand|24/7)\b|\(r\)""" +
        // "Classic Boxing", "NBA Classics", "College Football Classic" are old games; the Champions Classic isn't. Nor is a "Top 25" game, unlike "Top 10 Plays".
        """|^\s*classic\b|\bclassics\b|\bclassic (game|match|fight|bout|race|$SPORT_WORDS)\b|\b($SPORT_WORDS) classic\b""" +
        """|\btop \d+ (\w+ ){0,2}(plays|moments|goals|games|matches|finishes|knockouts|fights|dunks|catches|touchdowns|saves|hits|races)\b""")
    /** A year, or a season ("2026-27", "2026/2027"). */
    private val year = Regex("\\b(19[3-9]\\d|20\\d\\d)(?:\\s?[-/\u2013]\\s?(\\d{4}|\\d{2})\\b)?")
    private val live = re("""\blive\b|ᴸ""")
    /** Words that name a league or a sport but no event: "College Basketball", "NFL Football", "MLS Soccer". */
    private val plain = re("""\b(nfl|nba|wnba|nhl|mlb|mls|ncaa\w?|cfb|cbb|college|men'?s|women'?s|premier|league|la|liga|laliga|serie|a|bundesliga|ligue|1|football|basketball|hockey|baseball|soccer|softball|volleyball|sports?|game|games|event|live|matchday|the|of|day|week|tonight|hd|4k)\b""")
    private val women = re("""\b(women'?s?|wbb|ncaaw|wcbb|ladies|femenin[oa]|femenil|wsl|nwsl|u-?\d\d|under[- ]?\d\d|reserves?|youth)\b""")
    /** The sport a title names, and the group it sorts with. First match wins. */
    private val sports: List<Pair<Regex, String>> = listOf(
        re("""\bvolleyball\b""") to "Volleyball", re("""\bsoftball\b""") to "Softball", re("""\blacrosse\b""") to "Lacrosse", re("""\brugby\b""") to "Rugby",
        re("""\bcricket\b""") to "Cricket", re("""\bwrestling\b|\bwwe\b|\baew\b""") to "Wrestling", re("""\bboxing\b""") to "Boxing", re("""\b(ufc|mma|bellator|pfl)\b""") to "MMA",
        re("""\bcurling\b""") to "Curling", re("""\bcycling\b""") to "Cycling", re("""\bdarts\b""") to "Darts", re("""\bsnooker\b""") to "Snooker", re("""\bski(ing)?\b""") to "Skiing",
        re("""\bbasketball\b""") to "Basketball", re("""\bhockey\b""") to "Hockey", re("""\bbaseball\b""") to "Baseball", re("""\bsoccer\b|\bf[uú]tbol\b""") to "Soccer", re("""\bfootball\b""") to "Football",
    )

    /** A replay, a highlights or preview show, or a year gone by ("2019 World Series Game 7"). */
    fun notLive(title: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val t = title.take(200)
        if (replayed.containsMatchIn(t)) return true
        val z = java.time.Instant.ofEpochMilli(nowMs).atZone(SchedTime.EASTERN)
        return year.findAll(t).any { m ->
            val y = m.groupValues[1].toInt(); val to = m.groupValues[2].toIntOrNull()
            // A season is over in July of its second year; a single year still reads as last year in January.
            if (to != null && (to == y + 1 || to == (y + 1) % 100)) z.year > y + 1 || z.year == y + 1 && z.monthValue > 7
            else y < (if (z.monthValue == 1) z.year - 1 else z.year)
        }
    }

    private fun named(text: String) = sports.firstOrNull { it.first.containsMatchIn(text) }?.second

    /** "Soccer", "College basketball", "Tennis": what the card calls it. */
    fun label(i: SportsItem): String {
        val word = named(i.title.take(200)) ?: named(i.section.orEmpty().take(200))
        return when (i.tag) {
            SportTag.COLLEGE -> "College " + (word?.lowercase() ?: "sports")
            SportTag.SOCCER -> "Soccer"; SportTag.GOLF -> "Golf"; SportTag.TENNIS -> "Tennis"; SportTag.MOTOR -> "Motorsport"
            SportTag.FIGHT -> word ?: "Fights"
            SportTag.NFL -> "Football"; SportTag.NBA -> "Basketball"; SportTag.NHL -> "Hockey"; SportTag.MLB -> "Baseball"
            SportTag.OTHER -> word ?: "Live sports"
        }
    }

    /** The group a sport sorts with: "College basketball" and an NBA game are both "basketball". */
    fun group(label: String): String = label.lowercase().removePrefix("college ")

    /** The sport on [streamId] now, so the row can put more of it first; null when it isn't sports. */
    fun watching(cards: List<SportsCard>, streamId: String?, name: String? = null): String? {
        if (name != null && NflChannels.kind(name) != null) return "football"
        val c = cards.firstOrNull { c -> c.feeds.any { it.channel.streamId == streamId } } ?: return null
        return c.game?.league?.sport ?: group(label(c.feeds.first { it.channel.streamId == streamId }))
    }

    /**
     * A live event, by its title: not a talk show, a replay, a bare "College Basketball" (unless the guide marks it live),
     * or a pro game ESPN's board (when [loaded]) doesn't have on now, which is a replay whatever the guide calls it.
     */
    fun real(i: SportsItem, nowMs: Long, loaded: (League) -> Boolean): Boolean {
        val t = GameGroups.normalize(i.title)
        if (!i.event || notLive(t, nowMs) || replayed.containsMatchIn(i.channel.name.take(200)) || SportsDetect.isNewsOrTalk(t)) return false
        if (NflChannels.kind(i.channel.name) != null || GameMatch.isRedZone(t)) return false
        if (i.tag == SportTag.OTHER && named(t) == null && i.section?.let { SportsDetect.categoryTag(it) } == null) return false
        val bare = plain.replace(t, " ").none { it.isLetterOrDigit() }
        if (bare && !live.containsMatchIn(i.title)) return false
        val pro = SportsDetect.leagueByTeams(t) ?: i.tag.takeIf { bare }
        val league = when (pro) { SportTag.NFL -> League.NFL; SportTag.NBA -> League.NBA; SportTag.NHL -> League.NHL; SportTag.MLB -> League.MLB; else -> null }
        return league == null || !loaded(league)
    }

    /** The boards that could know this event. */
    private fun boards(i: SportsItem): List<ExtraBoard> {
        if (women.containsMatchIn(i.title) || women.containsMatchIn(i.channel.name) || i.section?.let { women.containsMatchIn(it) } == true) return emptyList()
        val word = named(i.title.take(200))
        return when {
            i.tag == SportTag.SOCCER || i.tag == SportTag.OTHER && word == "Soccer" -> listOf(ExtraBoard.SOCCER)
            word == "Basketball" && (i.tag == SportTag.COLLEGE || i.tag == SportTag.OTHER) -> listOf(ExtraBoard.COLLEGE_BASKETBALL)
            i.tag == SportTag.COLLEGE && word == null -> listOf(ExtraBoard.COLLEGE_BASKETBALL)
            i.tag == SportTag.OTHER && word == null -> listOf(ExtraBoard.COLLEGE_BASKETBALL, ExtraBoard.SOCCER)
            else -> emptyList()
        }
    }

    private val marks = Regex("\\p{Mn}+"); private val utd = Regex("\\butd\\b")
    /** Lower case, no accents, "Utd" in full: how both the guide's names and ESPN's are compared. */
    internal fun fold(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(marks, "").lowercase().replace(utd, "united")
    private val before = setOf("north", "south", "east", "west", "northern", "southern", "eastern", "western", "central", "middle", "old")
    private val after = setOf("state", "st", "a", "tech", "southern", "poly", "international", "upstate", "women")

    /** The longest of a side's [names] in [text], or 0. "Michigan" isn't in "Michigan State" or "Western Michigan". */
    private fun hit(text: String, names: List<String>): Int = names.maxOfOrNull { n ->
        var from = 0; var best = 0
        while (true) {
            val i = text.indexOf(n, from); if (i < 0) break
            from = i + 1
            val e = i + n.length
            if (i > 0 && text[i - 1].isLetterOrDigit() || e < text.length && text[e].isLetterOrDigit()) continue
            val prev = text.substring(0, i).trimEnd().takeLastWhile { it.isLetter() }
            val rest = text.substring(e).trimStart()
            if (prev in before || rest.takeWhile { it.isLetter() } in after || rest.startsWith("(")) continue
            best = n.length
        }
        best
    } ?: 0

    /** A programme shows a game that starts from [EARLY_MS] before it (it joins late) to [LEAD_MS] into it (a long pregame). */
    private const val EARLY_MS = 60 * 60_000L
    private const val LEAD_MS = 2 * 3600_000L

    /** The one game both of whose teams the programme names, starting when it does; null for none or a tie. */
    fun match(i: SportsItem, games: List<BoardGame>): Fixture? {
        val text = fold(GameGroups.normalize(i.channel.name) + " | " + GameGroups.normalize(i.title))
        val hits = games.filter { g -> val k = g.f.startMs - i.start * 1000; k >= -EARLY_MS && k <= LEAD_MS && g.f.startMs < i.stop * 1000 }
            .mapNotNull { g -> val h = hit(text, g.home); val a = if (h > 0) hit(text, g.away) else 0; if (a > 0) g.f to h + a else null }
        val top = hits.maxOfOrNull { it.second } ?: return null
        return hits.filter { it.second == top }.map { it.first }.distinctBy { it.key }.singleOrNull()
    }

    /** "Premier League: Arsenal v Chelsea" to "Arsenal v Chelsea"; "LIVE: UFC 330" to "UFC 330". */
    fun title(raw: String): String {
        val t = GameGroups.normalize(raw).replace(re("""^\s*live\s*[:|-]\s*"""), "").replace(re("""\s*[(\[]live[)\]]\s*$"""), "").trim()
        val rest = t.substringAfter(": ", "").trim()
        return if (rest.isNotEmpty() && SportsDetect.namesTeams(rest)) rest else t
    }

    /** The boards that could give these cards a score. */
    fun wants(cards: List<SportsCard>, nowMs: Long, loaded: (League) -> Boolean): Set<ExtraBoard> =
        cards.filter { it.game == null && SportsDetect.namesTeams(it.best.title) && real(it.best, nowMs, loaded) }.flatMapTo(HashSet()) { boards(it.best) }

    /**
     * The other sports' cards, one per event: theirs first, then [watching]'s sport, then games with a score, then the
     * first to start; [MAX] in all, [PER_SPORT] a sport. The channel on now ([currentId]) is never left out.
     * [board]: what's known of an extra board (null: not read yet; with [wait], events it might know are left for later).
     * [stillOn]: a game ESPN calls over is still on in that channel's delayed picture. [onlyCurrent]: just the channel on now.
     */
    fun stops(cards: List<SportsCard>, pick: (SportsCard) -> Channel, nowMs: Long, currentId: String? = null, watching: String? = null,
              loaded: (League) -> Boolean = { true }, board: (ExtraBoard) -> List<BoardGame>? = { null }, wait: Boolean = false,
              stillOn: (Fixture, Channel) -> Boolean = { _, _ -> false }, onlyCurrent: Boolean = false): List<GameStop> {
        val out = LinkedHashMap<String, GameStop>(); val ids = HashSet<String>()
        for (whole in cards) {
            if (whole.game != null || !real(whole.best, nowMs, loaded)) continue
            val teams = SportsDetect.namesTeams(whole.best.title)
            // "College Basketball" on four channels is four games, not one; "UFC 330" or two named teams is one event.
            val apart = !teams && whole.best.title.none { it.isDigit() }
            for (c in if (apart) whole.feeds.map { SportsCard(null, listOf(it)) } else listOf(whole)) {
                val i = c.best; val feeds = c.feeds.mapTo(HashSet()) { it.channel.streamId }
                val here = currentId != null && currentId in feeds
                if (onlyCurrent && !here) continue
                val asked = if (teams) boards(i) else emptyList()
                val found = asked.firstNotNullOfOrNull { b -> board(b)?.let { match(i, it) }?.let { b to it } }
                if (found == null && wait && !here && asked.any { board(it) == null }) continue
                val ch = pick(c); val state = found?.second?.state
                if (state != null && !here && state != "in" && !(state == "post" && stillOn(found!!.second, ch))) continue // over (a replay) or not started
                val f = found?.takeIf { state != "pre" }
                val label = f?.first?.label ?: label(i); val name = title(i.title)
                val event = name.lowercase() + if (apart) "|${i.channel.streamId}" else ""
                val same = f?.second?.key ?: event
                val old = out[same]
                if (old != null) { out[same] = old.copy(feeds = old.feeds + feeds, mine = old.mine || c.mine); continue }
                out[same] = GameStop(null, ch, feeds, c.mine, fixture = f?.second, title = name, label = label, sport = f?.first?.sport ?: group(label),
                    startMs = i.start * 1000, eventId = if (ids.add(event)) event else "$event|${i.channel.streamId}")
            }
        }
        val per = HashMap<String, Int>(); var n = 0
        return out.values.sortedWith(compareBy<GameStop>({ !it.mine }, { it.sport != watching }, { it.fixture == null }, { it.startMs })).filter { s ->
            val here = currentId != null && currentId in s.feeds
            val room = n < MAX && (per[s.sport] ?: 0) < PER_SPORT
            if (here || room) { n++; per.merge(s.sport, 1, Int::plus) }
            here || room
        }
    }
}
