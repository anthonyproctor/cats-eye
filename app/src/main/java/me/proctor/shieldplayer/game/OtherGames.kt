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

    /** RedZone airs on regular season Sundays, 1:00 to 8:30 PM Eastern. The last of them falls between January 4 and 10. */
    fun redZoneTime(nowMs: Long): Boolean {
        val z = java.time.Instant.ofEpochMilli(nowMs).atZone(SchedTime.EASTERN)
        return z.dayOfWeek == java.time.DayOfWeek.SUNDAY && (z.monthValue >= 9 || z.monthValue == 1 && z.dayOfMonth <= 10) &&
            z.hour * 60 + z.minute in 13 * 60 until 20 * 60 + 30
    }

    /**
     * The feeds to offer while [liveNfl] NFL games are on; none otherwise. NFL Network is always on. RedZone goes by its
     * guide: any feed listed as RedZone or NFL is on; a feed whose guide says otherwise is out, and when that's all the
     * guide says, so are the feeds with no guide. With no guide at all it needs two games on at once. Whatever its guide
     * says (some list "NFL RedZone" all week), only when it airs: [redZoneTime].
     */
    fun on(kind: Kind, feeds: List<Feed>, liveNfl: Int, nowMs: Long): List<Feed> {
        if (liveNfl < 1) return emptyList()
        if (kind == Kind.NETWORK) return feeds
        if (!redZoneTime(nowMs)) return emptyList()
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
    /** The words of both names that could tell a team ("sheffield", not "united"). */
    val words = OtherEvents.words((home + away).joinToString(" "), 5)
    private fun names(s: SideTeam) = listOf(s.name, s.short, s.place).map(OtherEvents::fold).filter { it.length >= 3 }.distinct()
}

/**
 * Scores for the sports outside [League], read only while the Other games row, the side by side picker or the Sports list is open and a card
 * needs them. Its own small client, by [GameData]'s rules (single flight, backoff, foreground only, bounded): these boards run
 * past 3 MB, so they're read game by game and only what a card shows is kept. A score waits the channel's delay.
 */
object ExtraScores {
    const val AGE_MS = 60_000L
    /** The Sports list only asks what's still on, so it reads at every other look of its minute tick. */
    const val LIST_AGE_MS = 110_000L
    const val MAX_GAMES = 200
    const val MAX_EVENTS = 600
    /** How long a second caller waits for the read already going (a slow connect and answer). */
    const val WAIT_MS = 15_000L
    const val CAP = 12 * 1024 * 1024
    /** Reads [url] through the parser given; injected in tests. */
    @Volatile var fetch: (String, (java.io.Reader) -> List<Fixture>?) -> List<Fixture>? = { u, parse -> EspnHttp.stream(u, CAP, parse) }
    @Volatile var clock: () -> Long = System::currentTimeMillis
    @Volatile var waitMs = WAIT_MS

    private val boards = java.util.concurrent.ConcurrentHashMap<ExtraBoard, Pair<List<BoardGame>, Long>>()
    private val inFlight = java.util.concurrent.ConcurrentHashMap<ExtraBoard, java.util.concurrent.CountDownLatch>()
    private val backoff = java.util.concurrent.ConcurrentHashMap<ExtraBoard, Backoff>()
    private val failed = java.util.concurrent.ConcurrentHashMap.newKeySet<ExtraBoard>()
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

    /** Nothing to go by yet, and the last try didn't fail: an answer is on its way (the first look, or back after a pause). */
    fun waiting(b: ExtraBoard): Boolean = b !in failed && peek(b) == null

    /**
     * Reads the board again when it's [maxAgeMs] old. Blocks: off the main thread. One read at a time: a second caller (the
     * row closed and opened again) waits for that one, [waitMs] at most, and never starts its own.
     */
    fun refresh(b: ExtraBoard, maxAgeMs: Long = AGE_MS) {
        val now = clock(); val off = backoff.getOrPut(b) { Backoff() }
        fun young() = boards[b]?.let { now - it.second < maxAgeMs } == true
        if (young() || !GameData.foreground || !off.ready(now)) return
        val mine = java.util.concurrent.CountDownLatch(1)
        inFlight.putIfAbsent(b, mine)?.let { it.await(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS); return }
        try {
            if (young()) return // it arrived between the two looks
            fun failed() { off.failed(clock()); failed += b }
            fun read(u: String) = runCatching { fetch(u) { parse(b, it) } }.getOrNull()
            // The day by name: with a game that isn't listed taken for a rerun, it can't be left to ESPN which day "now" is.
            val day = java.time.Instant.ofEpochMilli(now).atZone(SchedTime.EASTERN).toLocalDate().format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
            val today = read(b.url + "&dates=$day") ?: run { failed(); return }
            // After midnight Eastern a late game is only on yesterday's board (as GameData.scoreboard).
            // Without it the board isn't whole, and every late game would look like a rerun: no answer at all.
            val late = EspnScores.lateNightYesterday(now)?.let { d -> read(b.url + "&dates=$d") ?: run { failed(); return } }.orEmpty()
            val ids = today.mapTo(HashSet()) { it.id }; val all = today + late.filter { it.id !in ids }
            // Stamped once it's all here: a slow answer stamped when it was asked for would show its scores early.
            val at = clock()
            boards[b] = all.map(::BoardGame) to at; off.ok(); failed -= b
            synchronized(history) {
                all.forEach { f -> if (f.state == "in" || f.state == "post" && f.key in history) history.getOrPut(f.key) { SpoilerBuffer(maxItems = 6) }.add(at, f) }
                fun trim(any: Boolean) { val it = history.entries.iterator(); while (history.size > MAX_GAMES && it.hasNext()) { val e = it.next(); if (any || e.value.newest()?.state != "in") it.remove() } }
                trim(false); trim(true)
            }
        } finally { inFlight.remove(b, mine); mine.countDown() }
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
        boards.clear(); inFlight.clear(); backoff.clear(); failed.clear(); synchronized(history) { history.clear() }
        fetch = { u, parse -> EspnHttp.stream(u, CAP, parse) }; clock = System::currentTimeMillis; waitMs = WAIT_MS
    }
}

/** Live events on the viewer's channels that matched no game on ESPN's five boards. */
object OtherEvents {
    /** One provider's dozens of event channels never fill the row: at most this many cards, and per sport. */
    const val MAX = 10
    const val PER_SPORT = 4

    private fun re(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private const val SPORT_WORDS = "nfl|nba|wnba|nhl|mlb|mls|ncaa\\w?|college|premier league|football|basketball|hockey|baseball|soccer|boxing|ufc|wwe|tennis|golf|racing|hardwood|espn"
    /** Shown before, by its own words. */
    private val again = re("""\b(replays?|re-?air|encore|rebroadcast|rewind|highlights?|condensed|recap|best of (?!\d|three|five|seven)|greatest|delayed|on demand|24/7)\b|\(r\)""" +
        // "Classic Boxing", "NBA Classics", "College Football Classic" are old games; the Champions Classic isn't, nor "World Baseball Classic: USA v Japan". Nor is a "Top 25" game, unlike "Top 10 Plays".
        """|^\s*classic\b|\bclassics\b|\bclassic (game|match|fight|bout|race|$SPORT_WORDS)\b|\bespn classic\b|\b($SPORT_WORDS) classic\s*$""" +
        """|\btop \d+ (\w+ ){0,2}(plays|moments|goals|games|matches|finishes|knockouts|fights|dunks|catches|touchdowns|saves|hits|races)\b""")
    /** A show about a game, which may well be live. */
    private val about = re("""\b(preview|review|countdown|pre-?game|post-?game|pre-?match|post-?match|weigh-?ins?|press conference|documentary)\b""")
    /** A year, or a season ("2026-27", "2026/2027"). */
    private val year = Regex("\\b(19[3-9]\\d|20\\d\\d)(?:\\s?[-/\u2013]\\s?(\\d{4}|\\d{2})\\b)?")
    private val live = re("""\blive\b|ᴸ""")
    /** Words that name a league or a sport but no event: "College Basketball", "NFL Football", "MLS Soccer". */
    private val plain = re("""\b(nfl|nba|wnba|nhl|mlb|mls|ncaa\w?|cfb|cbb|college|men'?s|women'?s|premier|league|la|liga|laliga|serie|a|bundesliga|ligue|1|football|basketball|hockey|baseball|soccer|softball|volleyball|sports?|game|games|event|live|matchday|the|of|day|week|tonight|hd|4k)\b""")
    private val women = re("""\b(women'?s?|wbb|ncaaw|wcbb|ladies|femenin[oa]|femenil|femminile|f[eé]minin\w*|frauen\w*|damen|dames|girls|wsl|nwsl|u-?\d\d|under[- ]?\d\d|reserves?|youth)\b|\(w\)|\bw(?= (v|vs\.?|at|@) )|\bw$""")
    /** The under 21s' league, by a title only: "PREMIER LEAGUE 2" as a channel's name is its number. */
    private val pl2 = re("""\bpremier league 2\b""")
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
        return about.containsMatchIn(t) || shownBefore(t, nowMs)
    }

    /** The half of [notLive] that is a rerun: it says so, or names a year gone by. */
    fun shownBefore(title: String, nowMs: Long): Boolean {
        val t = title.take(200)
        if (again.containsMatchIn(t)) return true
        val z = java.time.Instant.ofEpochMilli(nowMs).atZone(SchedTime.EASTERN)
        return year.findAll(t).any { m ->
            val y = m.groupValues[1].toInt(); val to = m.groupValues[2].toIntOrNull()
            // A season is over in July of its second year; a single year still reads as last year in January.
            if (to != null && (to == y + 1 || to == (y + 1) % 100)) z.year > y + 1 || z.year == y + 1 && z.monthValue > 7
            else y < (if (z.monthValue == 1) z.year - 1 else z.year)
        }
    }

    /** Every UFC number up to this one had been fought when 1.49.1 was made (ESPN, 2026-12-27). Bellator's ended at 301, in 2023. */
    private const val UFC_FOUGHT = 335
    private const val NOT_AN_HOUR = """(?!\s*[ap]\.?m\b|:\d)"""
    private val bellator = re("""\bbellator\b\D{0,12}\d{1,3}\b$NOT_AN_HOUR""")
    private val ufc = re("""\bufc\s*#?(\d{1,3})\b$NOT_AN_HOUR""")
    private val hlts = re("""\bhlts\b""")
    /** "EFL 24/25: ", "PL: United v Forest 95/96". From 13 up, so never "12/13"; and not "Stage 20/21" or "25/26 Dec". */
    private val season = re("""(\b[a-z]+\s+)?(?<![\d/])(1[3-9]|[2-9]\d)/(\d\d)(?=\s*([|:)\]]|$))""")
    private val counted = re("""^(stage|round|rd|leg|heat|race|day|week|matchday|game|match|part|ep|episode|test|no|jan|feb|mar|apr|may|june?|july?|aug|sept?|oct|nov|dec|january|february|march|april|august|september|october|november|december)$""")

    /** 1.49.1: what a title says about itself with no board to ask: a fight night by its number, a season gone by, "Hlts". */
    fun old(title: String, nowMs: Long): Boolean {
        val t = GameGroups.normalize(title)
        if (hlts.containsMatchIn(t) || bellator.containsMatchIn(t) || ufc.findAll(t).any { it.groupValues[1].toInt() in 1..UFC_FOUGHT }) return true
        val z = java.time.Instant.ofEpochMilli(nowMs).atZone(SchedTime.EASTERN)
        return season.findAll(t).any { m ->
            val y = m.groupValues[2].toInt(); val end = (if (y > 50) 1900 else 2000) + y + 1
            m.groupValues[3].toInt() == (y + 1) % 100 && !counted.containsMatchIn(m.groupValues[1].trim()) && (z.year > end || z.year == end && z.monthValue > 7)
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
        if (!i.event || notLive(t, nowMs) || again.containsMatchIn(i.channel.name.take(200)) || about.containsMatchIn(i.channel.name.take(200)) || SportsDetect.isNewsOrTalk(t)) return false
        if (NflChannels.kind(i.channel.name) != null || GameMatch.isRedZone(t)) return false
        if (i.tag == SportTag.OTHER && named(t) == null && i.section?.let { SportsDetect.categoryTag(it) } == null) return false
        val bare = plain.replace(t, " ").none { it.isLetterOrDigit() }
        if (bare && !live.containsMatchIn(i.title)) return false
        return !proGone(i, loaded) && !(bare && pro(i.tag)?.let(loaded) == true)
    }

    private fun pro(t: SportTag?) = when (t) { SportTag.NFL -> League.NFL; SportTag.NBA -> League.NBA; SportTag.NHL -> League.NHL; SportTag.MLB -> League.MLB; else -> null }
    private fun all(i: SportsItem) = "${i.title.take(200)} | ${i.channel.name.take(200)} | ${i.section.orEmpty().take(200)}"
    /** Competitions whose teams share the US pros' nicknames. */
    private val otherLeague = re("""\b(cricket|big bash|w?bbl|w?nbl|nrl|aflw?|cfl|ufl|xfl|rugby|super league|a-league|summer league|g[ -]?league|wnba|ahl|echl|ohl|whl|qmjhl|minor league|milb|spring league|legends|little league)\b""")
    /** Two teams of one pro league, matched to no game on its board. (College teams share nicknames: "Panthers at Eagles".) */
    private fun proGone(i: SportsItem, loaded: (League) -> Boolean): Boolean =
        i.tag != SportTag.COLLEGE && !otherLeague.containsMatchIn(all(i)) && !elsewhere.containsMatchIn(all(i)) && !SportsDetect.otherCity(GameGroups.normalize(i.title)) && pro(SportsDetect.leagueByTeams(GameGroups.normalize(i.title)))?.let(loaded) == true

    /** What's known of an event that matched no game of the five leagues. [NOT] is a board's word that it's on or about to start; [UNSURE] is anything less. */
    enum class Rerun { YES, NOT, UNSURE }

    /**
     * 1.49.1: the one place that says "this was on before", for Other games and the Sports list alike ([RerunJudge] keeps it steady).
     * [on]: a game is on now in that channel's delayed picture.
     */
    fun isRerun(i: SportsItem, nowMs: Long, loaded: (League) -> Boolean, board: (ExtraBoard) -> List<BoardGame>?, on: (Fixture) -> Boolean): Rerun {
        if (!i.event) return Rerun.UNSURE
        if (shownBefore(GameGroups.normalize(i.title), nowMs) || again.containsMatchIn(i.channel.name.take(200)) || old(i.title, nowMs) || proGone(i, loaded)) return Rerun.YES
        if (!SportsDetect.namesTeams(i.title)) return Rerun.UNSURE
        val read = boards(i).mapNotNull { b -> board(b)?.let { b to it } }; val text = fold(GameGroups.normalize(i.title))
        // Both teams, on now: this is it, however long the programme is ("Duke at Kansas" from 2 PM to 2 AM).
        if (read.any { (_, g) -> g.any { on(it.f) && hit(text, it.home) > 0 && hit(text, it.away) > 0 } }) return Rerun.NOT
        read.firstNotNullOfOrNull { (_, g) -> match(i, g) }?.let { return if (it.state == "post" && !on(it)) Rerun.YES else Rerun.NOT }
        if (read.any { (b, g) -> rerun(i, b, g, on) }) return Rerun.YES
        return if (read.any { (_, g) -> val known = names(i); g.any { (on(it.f) && inWindow(i, it.f) || it.f.state == "pre" && startsIn(i, it.f)) && known(it) } }) Rerun.NOT else Rerun.UNSURE
    }

    /** The boards that could know this event. */
    private fun boards(i: SportsItem): List<ExtraBoard> {
        if (pl2.containsMatchIn(i.title) || women.containsMatchIn(i.title) || women.containsMatchIn(i.channel.name) || i.section?.let { women.containsMatchIn(it) } == true) return emptyList()
        val word = named(i.title.take(200))
        return when {
            i.tag == SportTag.SOCCER || i.tag == SportTag.OTHER && word == "Soccer" -> listOf(ExtraBoard.SOCCER)
            word == "Basketball" && (i.tag == SportTag.COLLEGE || i.tag == SportTag.OTHER) -> listOf(ExtraBoard.COLLEGE_BASKETBALL)
            i.tag == SportTag.COLLEGE && word == null -> listOf(ExtraBoard.COLLEGE_BASKETBALL)
            i.tag == SportTag.OTHER && word == null -> listOf(ExtraBoard.COLLEGE_BASKETBALL, ExtraBoard.SOCCER)
            else -> emptyList()
        }
    }

    /** Named like soccer or college basketball, and not on ESPN's boards: other sports' leagues, school and small college games, and leagues it doesn't carry (checked 2026-12-27). */
    private val elsewhere = re("""\b(?<!fifa )world cup\b|\b(one fc|fc \d+|icc|fiba|ipl|t10|t20|odi|futsal|beach soccer|e-?sports?|efootball|ehf|cev|handball|netball|kabaddi|afl|acb|endesa|high school|prep|naia|njcaa|juco|division (ii|iii|2|3)|d-?(ii|iii|2|3)|ekstraklasa|k[ -]?league|swiss super|league of ireland|next pro)\b|""" +
        """\b(indian|bangladesh|caribbean|lanka|pakistan|nepal|egyptian|canadian|cymru|welsh|irish|ghana|kenyan|nigerian|kuwaiti?|bahraini?|iraqi?|kazakhstan|armenian|ukrainian|hong kong|singapore) premier\b""")
    /** "Demo Premier League: Reds v Blues": some other Premier League, in some sport. */
    private val otherPremier = re("""\b(?!(live|the|english|england|uk|barclays|epl|sky|sports?|soccer|football|hd)\b)[a-z]+ premier league\b""")
    /** Words that are soccer's alone. "Bundesliga", "Serie A" and "Champions League" are basketball's and handball's too, so those need one of these, or "football". */
    private val soccer = re("""\b(soccer|f[uú]tbol|epl|premier league|mls|la ?liga|ligue 1|liga mx|uefa|fifa|europa league|fa cup|efl|spfl|eredivisie)\b""")
    private val shared = re("""\b(bundesliga|serie a|champions league)\b""")
    /** Competitions ESPN has every game of, by the title or the channel's name. "Egyptian Premier League" isn't one. */
    private val everyGame = re("""\b(epl|la ?liga|mls|uefa champions league)\b|(^|[|:\-(\[]\s*|\b(uk|us|usa|gb|en|eng|english|the|live|sports?|uefa)\s+)(premier league|europa league|ligue 1)\b""")
    private val cbb = re("""\b(cbb|ncaab|ncaam)\b""")

    /** The board that would have this event if it were on; null when no board can be held to it, which is whenever there's a doubt: hiding a live game costs more than a rerun. */
    private fun home(i: SportsItem): ExtraBoard? {
        val all = all(i)
        if (elsewhere.containsMatchIn(all) || otherPremier.containsMatchIn(GameGroups.normalize(i.title))) return null
        val word = named(i.title.take(200)) ?: named(i.channel.name.take(200)) ?: named(i.section.orEmpty().take(200))
        // The channel's name counts: "Newcastle United v Manchester City" on "UK: PREMIER LEAGUE 3", in a section that only says sports.
        val college = i.tag == SportTag.COLLEGE || i.tag == SportTag.OTHER && SportsDetect.categoryTag(i.channel.name) == SportTag.COLLEGE
        return when {
            college -> if (word == "Basketball" || word == null && cbb.containsMatchIn(all)) ExtraBoard.COLLEGE_BASKETBALL else null
            (word == null || word == "Soccer" || word == "Football") && (soccer.containsMatchIn(all) || word == "Football" && shared.containsMatchIn(all)) -> ExtraBoard.SOCCER
            else -> null
        }
    }

    /**
     * 1.49.1: two named teams that [match] didn't find on a board that has loaded: a rerun, unless
     * - a game that's [on] now, or about to start, has either team or a word of its name: ESPN spells the rest its own way;
     * - no board can be held to it ([home]);
     * - the guide marks it live and ESPN may not have the competition. The mark is no help where ESPN has every game
     *   ([everyGame]) or has this one as over.
     */
    private fun rerun(i: SportsItem, b: ExtraBoard, games: List<BoardGame>, on: (Fixture) -> Boolean): Boolean {
        val text = fold(GameGroups.normalize(i.title))
        val known = names(i)
        if (games.any { (on(it.f) || it.f.state == "pre" && startsIn(i, it.f)) && known(it) }) return false
        val sure = home(i) == b
        // Two schools can meet in two sports on one day, so a finished basketball game counts only for basketball.
        if ((sure || b == ExtraBoard.SOCCER) && games.any { it.f.state == "post" && hit(text, it.home) > 0 && hit(text, it.away) > 0 }) return true
        return sure && (!live.containsMatchIn(i.title) || everyGame.containsMatchIn(GameGroups.normalize(i.title)) || everyGame.containsMatchIn(GameGroups.normalize(i.channel.name)))
    }

    /** Whether a title has either team of a game, or a word of its name. */
    private fun names(i: SportsItem): (BoardGame) -> Boolean {
        val text = fold(GameGroups.normalize(i.title)); val said = words(fold(title(i.title)), 4)
        return { g -> hit(text, g.home) > 0 || hit(text, g.away) > 0 || g.words.any { w -> said.any(w::startsWith) } }
    }

    private val marks = Regex("\\p{Mn}+|[.'\u2018\u2019\u02BC\u02BB`]"); private val utd = Regex("\\butd\\b")
    /** Names a guide uses and ESPN doesn't, or the other way round, brought to one; an entry that maps to itself keeps a shorter one off it. */
    private val aliases: Map<String, String> = HashMap<String, String>().apply {
        fun to(name: String, vararg said: String) = said.forEach { put(it, name) }
        fun itself(vararg said: String) = said.forEach { put(it, it) }
        to("st", "saint"); to("psg", "paris saint-germain", "paris saint germain", "paris st-germain", "paris st germain", "paris sg")
        to("manchester united", "man united"); to("manchester city", "man city"); to("sheffield", "sheff"); to("sheffield wednesday", "sheff wed", "sheff weds", "sheffield wed", "sheffield weds")
        to("nottingham forest", "nottm forest", "n forest", "notts forest"); to("peterborough", "pboro"); to("middlesbrough", "mboro"); to("bournemouth", "bmouth"); to("tottenham", "spurs"); to("wolverhampton", "wolves")
        to("barcelona", "barca"); to("atletico madrid", "atl madrid", "atletico de madrid"); to("western sydney wanderers", "wsw"); to("united states", "usa"); to("south korea", "korea republic"); to("ivory coast", "cote divoire")
        to("uconn", "connecticut"); itself("central connecticut"); to("usc", "southern california", "southern cal"); to("south carolina upstate", "usc upstate")
        to("ole miss", "mississippi"); to("southern miss", "southern mississippi"); itself("mississippi state", "mississippi st", "mississippi valley")
        to("byu", "brigham young"); to("smu", "southern methodist"); to("ucf", "central florida"); to("tcu", "texas christian"); to("lsu", "louisiana state"); to("vcu", "virginia commonwealth")
        to("unlv", "nevada-las vegas"); to("fiu", "florida international"); to("umass", "massachusetts"); to("penn", "pennsylvania"); to("pittsburgh", "pitt"); to("middle tennessee", "middle tennessee state")
        to("nc state", "north carolina state", "north carolina st"); to("north carolina", "unc"); itself("unc asheville", "unc greensboro", "unc wilmington")
        to("california", "cal"); itself("cal poly", "cal state", "cal st", "cal baptist"); to("miami", "miami (fl)", "miami fl"); to("st johns", "st johns (ny)")
    }
    private val aliased = Regex(aliases.keys.sortedByDescending { it.length }.joinToString("|", "(?<![a-z0-9])(", ")(?![a-z0-9])") { Regex.escape(it) })
    /** Lower case, no accents, dots or apostrophes, "Utd" in full, and one name for a team with two: how both the guide's names and ESPN's are compared. */
    internal fun fold(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(marks, "").lowercase().replace(utd, "united").replace(aliased) { aliases.getValue(it.value) }

    private val word = Regex("[a-z]+")
    /** Words too many teams (or titles) share to tell one by. */
    private val common = ("united city state county town athletic atletico wanderers rovers sporting deportivo racing real club sport north south east west northern southern eastern western central " +
        "university college women international christian olympic union independiente nacional dynamo dinamo rangers albion carolina michigan texas florida georgia tennessee kentucky illinois virginia washington dakota " +
        "alabama louisiana mississippi missouri arizona colorado california indiana kansas oklahoma arkansas tigers bulldogs eagles wildcats bears panthers cougars hawks lions spartans warriors " +
        "premier league live basketball soccer football").split(" ").toSet()
    internal fun words(folded: String, min: Int): Set<String> = word.findAll(folded).map { it.value }.filter { it.length >= min && it !in common }.toSet()
    private val before = setOf("north", "south", "east", "west", "northern", "southern", "eastern", "western", "central", "middle", "old")
    private val after = setOf("state", "st", "a", "tech", "southern", "poly", "international", "upstate", "women")

    /** "Miami (OH)" isn't Miami and "Duke (W)" isn't the men; "Duke (5)" and "Man City (ENG)" are who they say. */
    private val bracket = Regex("^\\(([a-z]|a[klrz]|c[aot]|d[ce]|fl|ga|hi|i[adln]|k[sy]|la|m[adeinost]|n[cdehjmvy]|o[hkr]|pa|ri|s[cd]|t[nx]|ut|v[at]|w[aivy])\\)")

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
            if (prev in before || rest.takeWhile { it.isLetter() } in after || bracket.containsMatchIn(rest)) continue
            best = n.length
        }
        best
    } ?: 0

    /** A programme shows a game that starts from [EARLY_MS] before it (it joins late) to [LEAD_MS] into it (a long pregame). */
    private const val EARLY_MS = 60 * 60_000L
    private const val LEAD_MS = 2 * 3600_000L

    private fun inWindow(i: SportsItem, f: Fixture) = f.startMs - i.start * 1000 in -EARLY_MS..LEAD_MS && f.startMs < i.stop * 1000

    /** Kickoff falls inside the programme, or up to an hour before it. */
    private fun startsIn(i: SportsItem, f: Fixture) = f.startMs >= i.start * 1000 - EARLY_MS && f.startMs < i.stop * 1000

    /** The one game both of whose teams the programme names, starting when it does; null for none or a tie. */
    fun match(i: SportsItem, games: List<BoardGame>): Fixture? {
        val text = fold(GameGroups.normalize(i.channel.name) + " | " + GameGroups.normalize(i.title))
        val hits = games.filter { inWindow(i, it.f) }
            .mapNotNull { g -> val h = hit(text, g.home); val a = if (h > 0) hit(text, g.away) else 0; if (a > 0) g.f to h + a else null }
        val top = hits.maxOfOrNull { it.second } ?: return null
        return hits.filter { it.second == top }.map { it.first }.distinctBy { it.key }.singleOrNull()
    }

    private val number = Regex("^#?\\d{1,4}\\s*[:|\u2013-]")
    /** "Premier League: Arsenal v Chelsea" to "Arsenal v Chelsea"; "LIVE: UFC 330" to "UFC 330"; "Bellator MMA: 298: Storley vs. Ward" keeps whose 298 it is. */
    fun title(raw: String): String {
        val t = GameGroups.normalize(raw).replace(re("""^\s*live\s*[:|-]\s*"""), "").replace(re("""\s*[(\[]live[)\]]\s*$"""), "").trim()
        val rest = t.substringAfter(": ", "").trim()
        // 1.51: "Premier Sports Cup: Final: Hibernian v Rangers" is a cup's final, not a game that's over: every such word before the two sides goes.
        if (": " in rest && !number.containsMatchIn(rest) && SportsDetect.namesTeams(rest.substringAfter(": "))) return title(rest)
        return if (rest.isEmpty() || !SportsDetect.namesTeams(rest)) t else if (number.containsMatchIn(rest)) t.substringBefore(": ") + " " + rest else rest
    }

    /** The boards that could give these cards a score. */
    fun wants(cards: List<SportsCard>, nowMs: Long, loaded: (League) -> Boolean): Set<ExtraBoard> =
        cards.filter { it.game == null && SportsDetect.namesTeams(it.best.title) && !old(it.best.title, nowMs) && real(it.best, nowMs, loaded) }.flatMapTo(HashSet()) { boards(it.best) }

    /**
     * The other sports' cards, one per event: theirs first, then [watching]'s sport, then games with a score, then the
     * first to start; [MAX] in all, [PER_SPORT] a sport. The channel on now ([currentId]) is never left out.
     * [board]: what's known of an extra board (null: not read yet; while [wait] says it's on its way, events it might know are left for later).
     * [stillOn]: a game ESPN calls over is still on in that channel's delayed picture. [onlyCurrent]: just the channel on now.
     */
    fun stops(cards: List<SportsCard>, pick: (SportsCard) -> Channel, nowMs: Long, currentId: String? = null, watching: String? = null,
              loaded: (League) -> Boolean = { true }, board: (ExtraBoard) -> List<BoardGame>? = { null }, wait: (ExtraBoard) -> Boolean = { false },
              stillOn: (Fixture, Channel) -> Boolean = { _, _ -> false }, onlyCurrent: Boolean = false, judge: RerunJudge = RerunJudge()): List<GameStop> {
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
                if (found == null && !here && asked.any { board(it) == null && wait(it) }) continue
                val ch = pick(c); val state = found?.second?.state
                // A board that didn't load says nothing: the event is offered with no score, as a pro game is.
                if (!here && judge.isRerun(i, nowMs, loaded, board) { it.state == "in" || it.state == "post" && stillOn(it, ch) }) continue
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

/**
 * [OtherEvents.isRerun] with a memory, one for the whole app ([me.proctor.shieldplayer.AppState.reruns]): the Other games row and the Sports
 * list say the same of the same programme, and what was a rerun stays one when a board goes quiet or its club's real game comes
 * on. Only a board that has this very game on, or about to start, takes it back.
 */
class RerunJudge {
    private val known = LinkedHashSet<String>()
    companion object {
        const val MAX = 400
        fun id(i: SportsItem) = "${i.channel.streamId}|${i.start}|${i.title}"
    }

    fun isRerun(i: SportsItem, nowMs: Long, loaded: (League) -> Boolean, board: (ExtraBoard) -> List<BoardGame>?, on: (Fixture) -> Boolean): Boolean {
        val said = OtherEvents.isRerun(i, nowMs, loaded, board, on); val id = id(i)
        return synchronized(known) {
            when (said) {
                OtherEvents.Rerun.NOT -> { known -= id; false }
                OtherEvents.Rerun.UNSURE -> id in known
                OtherEvents.Rerun.YES -> { remember(id); true }
            }
        }
    }
    /** These programmes' game is on a pro league's board: [over], so it stays a rerun when the board goes quiet, or not, which takes a rerun back. */
    fun game(feeds: List<SportsItem>, over: Boolean) = synchronized(known) { for (i in feeds) if (over) remember(id(i)) else known -= id(i) }
    /** Remembered as a rerun: nothing is looked up. */
    fun knows(i: SportsItem) = synchronized(known) { id(i) in known }
    private fun remember(id: String) { known -= id; known += id; if (known.size > MAX) known.iterator().let { it.next(); it.remove() } }
    internal fun size() = synchronized(known) { known.size }
    fun clear() = synchronized(known) { known.clear() }
}
