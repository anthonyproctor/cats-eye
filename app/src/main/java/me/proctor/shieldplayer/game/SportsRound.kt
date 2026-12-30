package me.proctor.shieldplayer.game

import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.SportsCard

/**
 * 1.23 sports round (docs/design/spec.md "1.23"): the fantasy matchup in the Full strip, the whole lineup on the
 * Fantasy tab, the Bets tab back, and game-to-game switching. Plain Kotlin, so all of it runs in JVM tests.
 */

/** Breaks in plain words: "Halftime", "End of the 1st", never ESPN's raw "END QUARTER 2". */
object PeriodWords {
    private val END = Regex("(?i)^\\s*end\\s+(?:of\\s+)?(?:the\\s+)?(?:quarter|qtr|period|q)?\\s*(\\d{1,2})\\s*(?:st|nd|rd|th)?\\s*(?:quarter|qtr|period|inning)?\\s*$")
    private val INTERMISSION = Regex("(?i)^\\s*(?:end\\s+of\\s+)?(\\d)(?:st|nd|rd|th)\\s+(?:intermission|break)\\s*$")
    private val HALF = Regex("(?i)^\\s*(half\\s*-?\\s*time|half|end\\s+of\\s+(?:the\\s+)?(?:1st|first)\\s+half)\\s*$")

    fun ordinal(n: Int) = when {
        n % 100 in 11..13 -> "${n}th"
        n % 10 == 1 -> "${n}st"; n % 10 == 2 -> "${n}nd"; n % 10 == 3 -> "${n}rd"
        else -> "${n}th"
    }

    /** "Halftime", "End of the 1st", "End of overtime"; null when [detail] isn't a break between periods. */
    fun breakWords(league: League, detail: String?): String? {
        val d = detail?.trim()?.takeIf { it.isNotEmpty() && it.length <= 40 } ?: return null
        if (HALF.matches(d)) return "Halftime"
        val n = (END.find(d) ?: INTERMISSION.find(d))?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val halves = league == League.NFL || league == League.NCAAF || league == League.NBA
        return when {
            n <= 0 -> null
            halves && n == 2 -> "Halftime"
            league != League.MLB && n > league.periods() -> "End of overtime"
            else -> "End of the ${ordinal(n)}"
        }
    }

    /** ESPN's status line, with a break said in plain words. */
    fun detail(league: League, detail: String): String = breakWords(league, detail) ?: detail

    /** "DEN 14 \u00B7 KC 10 \u00B7 Halftime"; "MIA at DEN \u00B7 4:05 PM" before the start; "\u00B7 Final" after. */
    fun gameLine(g: Game): String = when {
        g.state == "pre" -> "${g.away.abbr} at ${g.home.abbr}" + g.detail.trim().takeIf { it.isNotEmpty() }?.let { "  \u00B7  $it" }.orEmpty()
        g.final -> "${g.scoreLine}  \u00B7  Final"
        else -> "${g.scoreLine}" + detail(g.league, g.detail).trim().takeIf { it.isNotEmpty() }?.let { "  \u00B7  $it" }.orEmpty()
    }
}

/** Where a fantasy starter's NFL game is this week. */
enum class PlayState(val label: String) { PLAYING("Playing now"), YET("Yet to play"), DONE("Done"), BYE("On bye") }

data class LineupEntry(val row: FantasyRow, val state: PlayState, val onScreen: Boolean, val game: Game?) {
    /** Out for the week (ESPN's status), so it scores nothing. */
    val out get() = row.status in Lineup.OUT
    val muted get() = state == PlayState.BYE || out
}

object Lineup {
    val OUT = setOf("OUT", "INJURY_RESERVE", "SUSPENSION")
    /** ESPN's fantasy feed and its scoreboard spell a couple of teams differently. */
    private val ALIASES = mapOf("WAS" to "WSH", "JAC" to "JAX", "LA" to "LAR")

    private fun same(a: String, b: String) = a.equals(b, true) || ALIASES[a.uppercase()] == b.uppercase() || ALIASES[b.uppercase()] == a.uppercase()

    /** This team's game in [week] (ESPN's NFL board holds the whole week, Thursday to Monday). */
    fun gameOf(proTeam: String, week: List<Game>): Game? =
        if (proTeam.isBlank()) null else week.filter { it.league == League.NFL && (same(it.home.abbr, proTeam) || same(it.away.abbr, proTeam)) }
            .let { gs -> gs.firstOrNull { it.live } ?: gs.firstOrNull { it.state == "pre" } ?: gs.lastOrNull() }

    /**
     * Where the team stands this week. A team with no game on a board that has games is on bye; with no board at all
     * nothing is claimed (yet to play).
     */
    fun stateOf(proTeam: String, week: List<Game>): Pair<PlayState, Game?> {
        val g = gameOf(proTeam, week) ?: return (if (week.any { it.league == League.NFL }) PlayState.BYE else PlayState.YET) to null
        return when { g.live -> PlayState.PLAYING; g.final -> PlayState.DONE; else -> PlayState.YET } to g
    }

    /**
     * Their starters (never the bench, never the opponent's): playing now (most points first), then yet to play (soonest
     * kickoff first), then done (most points first). Bye and out players are muted and sit at the end of their group;
     * players in [current] are on screen.
     */
    fun group(rows: List<FantasyRow>, week: List<Game>, current: Game?): List<LineupEntry> {
        val entries = rows.filter { !it.opp && it.starter }.map { r ->
            val (st, g) = stateOf(r.proTeam, week)
            LineupEntry(r, st, current != null && current.league == League.NFL && (same(current.home.abbr, r.proTeam) || same(current.away.abbr, r.proTeam)), g)
        }
        val order = listOf(PlayState.PLAYING, PlayState.YET, PlayState.DONE, PlayState.BYE)
        return entries.sortedWith(compareBy<LineupEntry>({ order.indexOf(it.state) }, { it.muted },
            { if (it.state == PlayState.YET) (it.game?.startMs ?: Long.MAX_VALUE).toDouble() else -(it.row.actual ?: 0.0) }))
    }

    /** "You're projected to win by 29.3", "Their side is projected to win by 3.1", "Projected even"; null without projections. */
    fun projectedWinner(mu: Matchup): String? {
        val a = mu.projected ?: return null
        if (mu.oppName.isEmpty() && mu.oppScore == null) return null
        val b = mu.oppProjected ?: return null
        val d = a - b
        fun f(v: Double) = "%.1f".format(java.util.Locale.US, kotlin.math.abs(v))
        return when {
            kotlin.math.abs(d) < 0.05 -> "Projected even"
            d > 0 -> "You're projected to win by ${f(d)}"
            else -> "${mu.oppName.ifEmpty { "They" }} projected to win by ${f(d)}"
        }
    }

    /** "You're projected to win by 29.3 \u00B7 138.8 to 109.5": who's projected to win first, so a cut never hides it. */
    fun projectionLine(mu: Matchup): String? {
        val w = projectedWinner(mu) ?: return null
        fun f(v: Double?) = v?.let { "%.1f".format(java.util.Locale.US, it) } ?: "0.0"
        // 1.24 (owner, 2026-12-06: "would love to see the chance to win percentage"): the chance leads, the totals stay.
        val c = mu.winProb ?: winChance(mu) ?: return "$w  \u00B7  ${f(mu.projected)} to ${f(mu.oppProjected)}"
        return "$c% to win  \u00B7  proj ${f(mu.projected)} to ${f(mu.oppProjected)}"
    }

    /**
     * 1.24: our own estimate of your chance to win, used only when the hub doesn't send ESPN's (Matchup.winProb). The projected
     * margin over the spread still possible: points left to score on both sides, with a typical spread of about 2.3 per
     * square root of a point left (a full week, about 230 points between the two teams, gives a margin spread near 35,
     * in line with how far real weekly scores land from projections). 1 to 99 while points are left; null with no opponent.
     */
    fun winChance(mu: Matchup): Int? {
        val me = mu.projected ?: return null; val them = mu.oppProjected ?: return null
        if (mu.oppName.isEmpty()) return null
        val left = maxOf(0.0, me - (mu.score ?: 0.0)) + maxOf(0.0, them - (mu.oppScore ?: 0.0))
        val margin = me - them
        if (left < 0.5) return when { margin > 0 -> 100; margin < 0 -> 0; else -> 50 }
        val p = phi(margin / (SPREAD * kotlin.math.sqrt(left)))
        return Math.round(p * 100).toInt().coerceIn(1, 99)
    }
    const val SPREAD = 2.3

    /** The standard normal CDF (Abramowitz and Stegun 7.1.26, error under 1e-7). */
    private fun phi(z: Double): Double {
        val x = kotlin.math.abs(z) / kotlin.math.sqrt(2.0)
        val t = 1.0 / (1.0 + 0.3275911 * x)
        val erf = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * kotlin.math.exp(-x * x)
        return if (z >= 0) 0.5 * (1.0 + erf) else 0.5 * (1.0 - erf)
    }

    /** "You 65.6 vs Sorry Opp 48.4" (a bye: "You 65.6, no opponent this week"). */
    fun scoreLine(mu: Matchup): String = FeedParse.matchupLine(mu).substringBefore("  \u00B7  proj")

    /** "12.4 pts" or "-" before a snap. */
    fun pts(v: Double?) = v?.let { "%.1f".format(java.util.Locale.US, it) } ?: "-"
}

/** A fantasy scoring play, worked out from two snapshots of the matchup. */
data class ScoreEvent(val points: Double, val who: String, val mine: Boolean, val at: Long)

object FantasyDiff {
    /** A jump this big in one snapshot is a score (a touchdown, a field goal, a turnover for a defense), not a few yards. */
    const val MIN_POINTS = 3.0
    /** A scoring play interrupts the strip this long (owner, 2026-12-06: about 30 s), then the page comes back. */
    const val HOLD_MS = 30_000L

    /** "J. Doe"; team defenses and one-word names as they are. */
    fun shortName(full: String, position: String = ""): String {
        val parts = full.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (position == "D/ST" || "D/ST" in full || parts.size < 2) return full.trim()
        val suffix = setOf("JR", "JR.", "SR", "SR.", "II", "III", "IV", "V")
        val last = parts.drop(1).filterNot { it.uppercase() in suffix }.lastOrNull() ?: parts.last()
        return "${parts.first().first()}. $last"
    }

    /**
     * The biggest scoring jump between [prev] and [next]: a starter on either side up [MIN_POINTS] or more. When the
     * feed has no opponent players, the opponent's total stands in (named by their team). Null for none.
     */
    fun event(prev: FeedView<FantasyRow>?, next: FeedView<FantasyRow>?, now: Long): ScoreEvent? = events(prev, next, now).maxByOrNull { it.points }

    /** Every scoring jump between the two snapshots, biggest first (the strip queues them all; none is dropped). */
    fun events(prev: FeedView<FantasyRow>?, next: FeedView<FantasyRow>?, now: Long): List<ScoreEvent> {
        if (prev == null || next == null || prev.needsLogin || next.needsLogin) return emptyList()
        val before = prev.rows.filter { it.starter }.associateBy { it.opp to it.player }
        val players = next.rows.filter { it.starter }.mapNotNull { r ->
            val b = before[r.opp to r.player] ?: return@mapNotNull null
            val d = (r.actual ?: 0.0) - (b.actual ?: 0.0)
            if (d >= MIN_POINTS - 1e-9) ScoreEvent(d, shortName(r.player, r.position), !r.opp, now) else null
        }
        val out = players.sortedByDescending { it.points }.toMutableList()
        val p = prev.matchup; val n = next.matchup
        if (next.rows.none { it.opp } && p != null && n != null && p.period == n.period) {
            val d = (n.oppScore ?: 0.0) - (p.oppScore ?: 0.0)
            if (d >= MIN_POINTS - 1e-9) out += ScoreEvent(d, n.oppName.ifEmpty { "Opponent" }, false, now)
        }
        return out
    }

    /** "+6.0 J. Doe, yours" or "+6.0 J. Smith, theirs": the strip's event line. */
    fun line(e: ScoreEvent): String = "+%.1f %s, %s".format(java.util.Locale.US, e.points, e.who, if (e.mine) "yours" else "theirs")

    /** "Your J. Doe +6.0" or "Their J. Smith +6.0" while it's fresh, else null (the line goes quiet). */
    fun text(e: ScoreEvent?, now: Long): String? {
        if (e == null || now - e.at > HOLD_MS || now < e.at) return null
        val pts = "+%.1f".format(java.util.Locale.US, e.points)
        return if (e.mine) "Your ${e.who} $pts" else "Their ${e.who} $pts"
    }
}

/** The Full view's strip under the video (1.23: the fantasy matchup instead of down and distance and the last play). */
object StripText {
    /** [line1] bold; [line2] the projection; [line3] the scoring play (accent) or a break in plain words (muted); [note] quiet. */
    data class Strip(val line1: String, val line2: String?, val line3: String?, val line3Accent: Boolean, val note: String?)

    /** Why there's no fantasy line on a TV that has fantasy; null when there is one, and on a TV that has none. */
    fun noFantasyReason(g: Game, v: FeedView<FantasyRow>?): String? = when {
        v == null -> null // 1.46: no hub, or a hub without fantasy: it's never mentioned
        g.league != League.NFL -> "Fantasy shows during NFL games"
        v.needsLogin -> "Fantasy needs a fresh login on the Pi"
        v.matchup == null -> NO_MATCHUP
        else -> null
    }

    const val NO_MATCHUP = "No fantasy matchup this week"

    /** 1.23 pages (owner, 2026-12-06): Matchup by default; Bets and Lines by Left and Right with the strip focused. */
    fun page(p: StripPage, g: Game, v: FeedView<FantasyRow>?, bets: FeedView<BetRow>?, odds: Odds?, liveGames: List<Game>): Strip = when (p) {
        StripPage.MATCHUP, StripPage.AROUND -> of(g, v, null) // (the panel draws the league page itself, GameStrip)
        StripPage.BETS -> {
            val usable = bets?.takeIf { !it.needsLogin }
            val open = usable?.rows.orEmpty().filter { BetsPlan.open(it) }
            val here = open.filter { FeedParse.isThisGame(it.ticker, g) }
            val others = liveGames.filter { it.id != g.id && it.live }.sumOf { x -> open.count { FeedParse.isThisGame(it.ticker, x) } }
            val note = when { bets == null -> "Kalshi needs your Pi hub"; bets.needsLogin -> "Kalshi needs a fresh key on the Pi"; else -> null }
            val l1 = note ?: here.firstOrNull()?.let { "Your bet: " + BetsPlan.position(it, usable) } ?: "No open bets on this game"
            val l2 = listOfNotNull((here.size - 1).takeIf { it > 0 }?.let { "+$it more on this game" },
                others.takeIf { it > 0 }?.let { "$it on other live ${if (it == 1) "game" else "games"}" }).joinToString("  \u00B7  ").ifEmpty { null }
            Strip(l1, l2, null, false, null)
        }
        // Garage 1.23: one line held spread, O/U and moneyline and cut the moneyline. Now: spread and O/U, then the
        // moneyline and Kalshi's win price, in the short labels the top bar uses.
        StripPage.LINES -> {
            val top = listOfNotNull(odds?.details?.let { "${CompanionText.lineLabel(g.league)} $it" }, odds?.overUnder?.let { "O/U $it" }).joinToString("  \u00B7  ")
            val ml = if (odds?.awayMoneyline != null || odds?.homeMoneyline != null)
                "ML ${g.away.abbr} ${BetsPlan.signed(odds?.awayMoneyline) ?: "-"} ${g.home.abbr} ${BetsPlan.signed(odds?.homeMoneyline) ?: "-"}" else null
            val kx = BetsPlan.winPrices(bets?.takeIf { !it.needsLogin }, g)?.let { (a, h) -> "Kalshi ${g.away.abbr} ${FeedParse.cents(a)} ${g.home.abbr} ${FeedParse.cents(h)}" }
            val second = listOfNotNull(ml, kx).joinToString("  \u00B7  ").ifEmpty { null }
            when {
                top.isEmpty() && second == null -> Strip("No lines for this game", null, null, false, null)
                top.isEmpty() -> Strip(second!!, null, null, false, null)
                else -> Strip(top, second, null, false, null)
            }
        }
    }

    fun of(g: Game, v: FeedView<FantasyRow>?, event: String?): Strip {
        val brk = if (g.live) PeriodWords.breakWords(g.league, g.detail) else null
        val reason = noFantasyReason(g, v)
        val mu = v?.matchup
        // 1.40 (owner 2026-12-19): no active matchup (a bye, eliminated with no game, the season over) hides the
        // fantasy part of the strip during NFL games: the plain game line, with no "No fantasy matchup" note.
        if (reason != null || mu == null) return Strip(PeriodWords.gameLine(g), null, null, false, reason?.takeUnless { it == NO_MATCHUP })
        return Strip(Lineup.scoreLine(mu), Lineup.projectionLine(mu), event ?: inThisGame(g, v) ?: brk, event != null, if (v.stale) "Fantasy is a few minutes old" else null)
    }

    /**
     * 1.24 (owner, 2026-12-06, PIT at HOU: Metcalf caught a pass and the strip never named the player): your starters in the
     * game on screen, with their points, always shown and quiet. "In game: D. Metcalf 8.7" (garage 1.24: the longer
     * "In this game: your ..." was cut off beside the projection line). Null when none.
     */
    fun inThisGame(g: Game, v: FeedView<FantasyRow>): String? {
        if (g.league != League.NFL || g.state == "pre") return null
        val mine = FeedParse.fantasyFor(v, g).filter { it.starter }.sortedByDescending { it.actual ?: 0.0 }
        // 1.26 (owner: "do the cats eye fantasy opponent players next"): theirs too, after yours, so the strip says who
        // in this game is scoring against you. Two each when both sides have players here, three when one side does.
        val theirs = FeedParse.opponentFor(v, g).sortedByDescending { it.actual ?: 0.0 }
        if (mine.isEmpty() && theirs.isEmpty()) return null
        val n = if (mine.isNotEmpty() && theirs.isNotEmpty()) 2 else 3
        fun list(rows: List<FantasyRow>) = rows.take(n).joinToString(", ") { "${FantasyDiff.shortName(it.player, it.position)} ${Lineup.pts(it.actual)}" }
        return when {
            theirs.isEmpty() -> "In game: " + list(mine)
            mine.isEmpty() -> "In game, theirs: " + list(theirs)
            else -> "In game: " + list(mine) + "  \u00B7  Theirs: " + list(theirs)
        }
    }
}

/** One line on the Bets tab. [section]: 1 this game's bets, 2 bets on other live games, 3 this game's lines. */
data class BetLine(val key: String, val text: String, val section: Int, val header: Boolean = false, val muted: Boolean = false)

/** The Bets tab, display only: no order path, no prompts. The owner's order (2026-12-06): one list, top to bottom. */
object BetsPlan {
    private fun team(ticker: String) = ticker.substringAfterLast('-', "").takeIf { it.matches(Regex("[A-Z0-9]{1,8}")) }

    /** The league a Kalshi game ticker belongs to ("KXNFLGAME-..." is the NFL); null for other markets. */
    fun leagueOf(ticker: String): League? = when (ticker.substringBefore('-')) {
        "KXNFLGAME" -> League.NFL; "KXNBAGAME" -> League.NBA; "KXNHLGAME" -> League.NHL; "KXMLBGAME" -> League.MLB; "KXNCAAFGAME" -> League.NCAAF
        else -> null
    }

    /**
     * 1.48: the lines that go with what's on screen: ESPN's from the panel delay ago ([shown], [summary]), never the live ones
     * (they move with the game). Null while scores are held back, or with betting off.
     */
    fun shownOdds(betting: Betting, g: Game, shown: Game?, summary: Summary?): Odds? =
        if (!betting.lines || (shown == null && g.state != "pre")) null else summary?.odds ?: (shown ?: g).odds
    /** The Bets list while scores are held back. */
    fun held(text: String): List<BetLine> = listOf(BetLine("b-held", text, 3, muted = true))

    /** An open position (not a price row, not settled). */
    fun open(r: BetRow) = r.count > 0 && r.status != "quote" && r.status != "settled"

    /** Kalshi's yes price for this game's two teams (away, home), from the hub's price rows; null when it has none. */
    fun winPrices(v: FeedView<BetRow>?, g: Game): Pair<Int?, Int?>? {
        val q = v?.rows.orEmpty().filter { it.status == "quote" && FeedParse.isThisGame(it.ticker, g) }
        fun of(abbr: String) = q.firstOrNull { r -> team(r.ticker)?.let { FeedParse.sameTeam(it, abbr) } == true }?.lastPrice
        val a = of(g.away.abbr); val h = of(g.home.abbr)
        return if (a == null && h == null) null else a to h
    }

    /** "Yes DEN \u00B7 10 at 58¢ \u00B7 now 61¢" (a No side's price is 100 less the yes price). */
    fun position(r: BetRow, v: FeedView<BetRow>?): String {
        val fresh = v?.rows?.firstOrNull { it.status == "quote" && it.ticker == r.ticker }?.lastPrice ?: r.lastPrice
        val now = fresh?.let { if (r.side == "no") 100 - it else it }
        val who = team(r.ticker) ?: r.title.ifEmpty { r.ticker }
        return listOfNotNull("${r.side.replaceFirstChar { it.uppercase() }} $who", "${r.count}" + (r.avgPrice?.let { " at ${FeedParse.cents(it)}" } ?: ""),
            now?.let { "now ${FeedParse.cents(it)}" }).joinToString("  \u00B7  ")
    }

    /** [hub]: this TV is on a home hub; without one Kalshi is never mentioned (1.46). */
    fun lines(g: Game, odds: Odds?, v: FeedView<BetRow>?, liveGames: List<Game>, hub: Boolean = true): List<BetLine> {
        val out = ArrayList<BetLine>()
        val usable = v?.takeIf { !it.needsLogin }
        val mine = usable?.rows.orEmpty().filter { open(it) }
        // 1. Their open bets on this game.
        val here = mine.filter { FeedParse.isThisGame(it.ticker, g) }
        if (here.isNotEmpty()) {
            out += BetLine("b1-h", "Your bets on this game", 1, header = true)
            here.forEach { out += BetLine("b1-${it.ticker}-${it.side}", position(it, usable), 1) }
        }
        // 2. Their open bets on other games that are live right now.
        val others = liveGames.filter { it.id != g.id && it.live }.flatMap { x -> mine.filter { FeedParse.isThisGame(it.ticker, x) }.map { x to it } }
        if (others.isNotEmpty()) {
            out += BetLine("b2-h", "Your bets on other live games", 2, header = true)
            others.forEach { (x, r) -> out += BetLine("b2-${r.ticker}-${r.side}", "${x.scoreLine}  \u00B7  ${position(r, usable)}", 2) }
        }
        // 3. This game's lines, always last.
        out += BetLine("b3-h", "This game's lines", 3, header = true)
        val before = out.size
        odds?.details?.let { out += BetLine("b3-line", "${CompanionText.lineLabel(g.league)}  $it", 3) }
        odds?.overUnder?.let { out += BetLine("b3-ou", "Over/under  $it", 3) }
        if (odds?.awayMoneyline != null || odds?.homeMoneyline != null)
            out += BetLine("b3-ml", "Moneyline  ${g.away.abbr} ${signed(odds?.awayMoneyline) ?: "-"}  \u00B7  ${g.home.abbr} ${signed(odds?.homeMoneyline) ?: "-"}", 3)
        winPrices(usable, g)?.let { (a, h) -> out += BetLine("b3-kx", "Kalshi to win  ${g.away.abbr} ${FeedParse.cents(a)}  \u00B7  ${g.home.abbr} ${FeedParse.cents(h)}", 3) }
        if (out.size == before) out += BetLine("b3-none", "No lines for this game", 3, muted = true)
        val note = when {
            v == null -> if (hub) "Kalshi needs your Pi hub" else null
            v.needsLogin -> "Kalshi needs a fresh key on the Pi"
            v.stale -> "Kalshi prices are a few minutes old"
            else -> null
        }
        note?.let { out += BetLine("b3-note", it, 3, muted = true) }
        out += BetLine("b3-src", "From ESPN" + (if (odds?.provider != null) " (${odds.provider})" else "") + (if (hub) " and Kalshi" else "") + ". For information only.", 3, muted = true)
        return out
    }

    /** ESPN sends moneylines as plain numbers: 155 reads as "+155". */
    fun signed(v: String?) = v?.let { if (it.firstOrNull()?.isDigit() == true && it != "0") "+$it" else it }
}

/**
 * One stop on the game-to-game ring: its best feed, and every channel showing it. 1.49: a game on one of ESPN's five
 * boards ([game]), one on the extra boards ([fixture]), RedZone or NFL Network ([nfl]), or an event known only by its [title].
 */
data class GameStop(val game: Game?, val channel: Channel, val feeds: Set<String>, val mine: Boolean, val fixture: Fixture? = null,
                    val nfl: NflChannels.Kind? = null, val title: String? = null, val label: String = game?.league?.label.orEmpty(),
                    val sport: String = game?.league?.sport.orEmpty(), val startMs: Long = game?.startMs ?: 0L, val eventId: String? = title?.lowercase()) {
    /** The same whether or not an event's score has been found yet, so finding it never swaps the card. */
    val key: String get() = game?.let { "${it.league.key}:${it.id}" } ?: nfl?.let { "nfl:${it.key}" } ?: "e:$eventId"
    /** What it is, with no score: "NE at NYJ", "NFL RedZone", "Sinner v Alcaraz". */
    val name: String get() = game?.let { "${it.away.abbr} at ${it.home.abbr}" } ?: fixture?.let { "${it.away.abbr} at ${it.home.abbr}" } ?: title.orEmpty()
    val scored get() = game != null || fixture != null
    /** Up and Down stop here: the five leagues' games, and RedZone. (Soccer and college basketball are only looked up while the row is open.) */
    val steps get() = game != null || nfl == NflChannels.Kind.REDZONE
}

/**
 * 1.23 game switching (owner: "do what you think is best for switching games and i will take a look"). On a matched
 * live game tuned from Sports Now or Your Teams (or from Other games), Up and Down step game to game, one best feed per
 * live game; on any other channel they zap as before.
 */
object GameZap {
    /** The list Other games and game stepping tune into. */
    const val ROW = "games:live"
    private val ORIGINS = setOf("home:teams", "live:teams", "home:sports", "live:sports")

    /** The player was opened from a game row (Sports Now, Your Teams, Sports on Now, or Other games). */
    fun fromGameRow(rowId: String): Boolean = rowId.startsWith("sports:") || rowId == ROW || rowId.substringBefore('#') in ORIGINS

    /**
     * The live game cards, one stop per game, in the owner's order (2026-12-06): their teams, then games they have an open bet
     * on, then games with their fantasy starters, then the rest; inside each, the closest score first, then the latest in
     * the game. [betTickers]: their open Kalshi positions; [fantasyTeams]: their starters' NFL teams.
     */
    fun ring(cards: List<SportsCard>, pick: (SportsCard) -> Channel, betTickers: List<String> = emptyList(), fantasyTeams: Set<String> = emptySet(),
             shown: (GameStop) -> Game = { it.game!! }, myTeam: (Game) -> Boolean = { false }, others: List<GameStop> = emptyList(), watching: String? = null,
             keep: (SportsCard) -> Boolean = { false }): List<GameStop> =
        // [keep] (1.49): a game that just ended, while the picture is behind it.
        order(cards.filter { it.game != null && (it.game.live || it.game.final && keep(it)) }.distinctBy { it.game!!.league to it.game.id }
            // Garage 1.23: a card is their team's also when the game itself has one of their teams (a team channel with no
            // guide entry never marked the card as theirs, so that game sat in the middle).
            .map { c -> GameStop(c.game!!, pick(c), c.feeds.mapTo(HashSet()) { it.channel.streamId }, c.mine || myTeam(c.game)) } + others, betTickers, fantasyTeams, shown, watching)

    /** Review B 9: a game with no snapshot old enough to show is ordered as level, so the order never hints at a score (1.49: nor at overtime). */
    fun hideScore(g: Game) = g.copy(home = g.home.copy(score = null), away = g.away.copy(score = null), period = null, clock = null)

    private const val REST = 4
    fun tier(s: GameStop, betTickers: List<String>, fantasyTeams: Set<String>): Int = when {
        s.mine -> 0
        s.nfl != null -> 1 // 1.49: in view beside their own games, never past every other one
        s.game == null -> REST
        betTickers.any { FeedParse.isThisGame(it, s.game) } -> 2
        s.game.league == League.NFL && fantasyTeams.any { t -> FeedParse.sameTeam(t, s.game.home.abbr) || FeedParse.sameTeam(t, s.game.away.abbr) } -> 3
        else -> REST
    }

    /** [watching] (1.49): the sport on now; among the rest, more of it comes before other sports. */
    fun order(stops: List<GameStop>, betTickers: List<String>, fantasyTeams: Set<String>, shown: (GameStop) -> Game = { it.game!! }, watching: String? = null): List<GameStop> {
        val view = stops.filter { it.game != null }.associate { it.key to shown(it) }
        return stops.sortedWith(compareBy<GameStop>(
            { tier(it, betTickers, fantasyTeams) },
            { tier(it, betTickers, fantasyTeams) == REST && it.sport != watching },
            { it.nfl?.ordinal ?: 0 },
            { if (it.game != null) 0 else if (it.fixture != null) 1 else 2 },
            { view[it.key]?.let { g -> kotlin.math.abs((g.away.score?.toIntOrNull() ?: 0) - (g.home.score?.toIntOrNull() ?: 0)) } ?: 0 },
            { view[it.key]?.let { g -> -(FullParse.elapsed(g.league, g.period, g.clock) ?: 0f) } ?: 0f },
            { it.startMs }, { if (it.game != null) it.key else "" }))
    }

    /**
     * 1.49: the row as it opens, where focus lands on the game playing now: that game sits right after RedZone and NFL Network,
     * so they're in view beside it however far down the order it is. Only the row: the order Up and Down step in stays put.
     */
    fun opened(ring: List<GameStop>, streamId: String): List<GameStop> {
        val last = ring.indexOfLast { it.nfl != null }; val here = indexOf(ring, streamId)
        if (last < 0 || here <= last) return ring
        return ring.toMutableList().apply { add(last + 1, removeAt(here)) }
    }

    /** 1.49: the channel list and place to tune [st] with: the ring as it is now, and [st] first when it has left it. */
    fun tuneList(ring: List<GameStop>, st: GameStop): Pair<List<Channel>, Int> {
        val i = ring.indexOfFirst { it.key == st.key }
        return if (i >= 0) ring.map { if (it.key == st.key) st.channel else it.channel } to i else (listOf(st.channel) + ring.map { it.channel }) to 0
    }

    /**
     * 1.51: the games side by side can add: not the one that's on already ([here], on any of its channels; [game], its id), and none that's [over] in its own
     * picture. (The ring keeps the finished game they're on, for its own card.)
     */
    fun second(stops: List<GameStop>, here: String, game: String?, over: (GameStop) -> Boolean): List<GameStop> =
        stops.filter { here !in it.feeds && (it.game == null || it.game.id != game) && !over(it) }
    fun over(s: GameStop, delayMs: Long): Boolean = s.game?.let { it.final && !GameData.stillOn(it.id, delayMs) } ?: s.fixture?.let { it.state == "post" && !ExtraScores.stillOn(it.key, delayMs) } ?: false
    /** One line of that list: what's on, and its channel under it. */
    fun row(what: String, channel: String?, mark: String = "\u25B6") = "$mark  $what" + me.proctor.shieldplayer.ui.LABEL_SPLIT + channel.orEmpty()

    /** 1.49: a refresh while the row is open keeps the cards where they are: gone ones leave, a new one goes in beside its neighbour. */
    fun hold(shownKeys: List<String>, next: List<GameStop>): List<GameStop> {
        if (shownKeys.isEmpty()) return next
        val byKey = next.associateBy { it.key }
        val out = shownKeys.mapNotNullTo(ArrayList()) { byKey[it] }
        next.forEachIndexed { i, s ->
            if (s.key !in shownKeys) out.add(if (i == 0) 0 else out.indexOfFirst { it.key == next[i - 1].key } + 1, s)
        }
        return out
    }

    fun shownScore(g: Game) = ShownScore("${g.away.abbr} ${g.away.score ?: "0"} at ${g.home.abbr} ${g.home.score ?: "0"}", shortPeriod(g))

    /** What a card may show now: the score from [delayMs] ago, or null while it waits for one. Never a score from before kickoff, or an old one. */
    fun shownScore(s: GameStop, delayMs: Long): ShownScore? = when {
        s.game != null -> GameData.fresh(s.game.id, delayMs)?.takeIf { it.state != "pre" }?.let { shownScore(it) }
        s.fixture != null -> ExtraScores.fresh(s.fixture.key, delayMs)?.let { f -> ShownScore("${f.away.abbr} ${f.awayScore ?: "0"} at ${f.home.abbr} ${f.homeScore ?: "0"}", ExtraScores.period(f)) }
        else -> null
    }

    /** When that next changes on its own; null when nothing is on its way. */
    fun nextScoreAt(s: GameStop, delayMs: Long): Long? =
        s.game?.let { GameData.nextChangeAt(it, delayMs) } ?: s.fixture?.let { ExtraScores.nextChangeAt(it.key, delayMs) }

    /** "Q2", "P3", "OT", "Inn 5", or the break in plain words ("Halftime"). */
    fun shortPeriod(g: Game): String {
        if (g.final) return "Final"
        PeriodWords.breakWords(g.league, g.detail)?.let { return it }
        val p = g.period ?: return g.detail
        return when {
            g.league == League.MLB -> "Inn $p"
            p > g.league.periods() -> "OT"
            g.league == League.NHL -> "P$p"
            else -> "Q$p"
        }
    }

    /** The stop on this channel: the one tuned to it first (NFL Network's own card before a game it also shows). */
    fun indexOf(ring: List<GameStop>, streamId: String): Int =
        ring.indexOfFirst { it.channel.streamId == streamId }.takeIf { it >= 0 } ?: ring.indexOfFirst { streamId in it.feeds }

    /** Up and Down step games: opened from a game row, and the channel on screen is one of the live games (1.49: or RedZone). */
    fun active(fromGames: Boolean, ring: List<GameStop>, streamId: String): Boolean = fromGames && ring.getOrNull(indexOf(ring, streamId))?.steps == true

    /** The same direction as a zap: Up is next (Channel Up) unless the custom setup reverses Up and Down. */
    fun delta(up: Boolean, reversed: Boolean): Int = if (up != reversed) 1 else -1

    /** The next game (or RedZone) in [delta]'s direction, wrapping past cards with no score; null when there's no other. */
    fun step(ring: List<GameStop>, streamId: String, delta: Int): Int? {
        val i = indexOf(ring, streamId)
        if (i < 0) return null
        return (1 until ring.size).map { Math.floorMod(i + it * delta, ring.size) }.firstOrNull { ring[it].steps }
    }

    /** The landing toast, "MIA 7 at DEN 10 · Q2". Spoiler-safe: the score only from a snapshot at least the panel delay old. */
    fun toast(stop: GameStop, delayed: ShownScore?): String =
        delayed?.let { "${it.line}  \u00B7  ${it.period}" } ?: "${stop.name}  \u00B7  Live"
}

/** One line of the Fantasy or Bets list, the same in Compact (its tab) and Full (its right column). */
data class PanelLine(val key: String, val text: String, val sub: String? = null, val kind: Kind = Kind.ROW) {
    enum class Kind { HEAD, LABEL, ROW, ACCENT, MUTED, NOTE }
}

object FantasyLines {
    /**
     * Matchup header (score, projection and who's projected to win, then the latest scoring play while it's fresh),
     * then every starter grouped: playing now, yet to play, done, on bye. Bye and out players are muted; players in the
     * game on screen say so.
     */
    fun of(v: FeedView<FantasyRow>?, week: List<Game>, current: Game?, event: String?, zone: java.util.TimeZone): List<PanelLine> {
        if (v == null) return emptyList()
        if (v.needsLogin) return listOf(PanelLine("fa-login", "Fantasy needs a fresh login on the Pi", kind = PanelLine.Kind.NOTE))
        val out = ArrayList<PanelLine>()
        val mu = v.matchup
        if (mu != null) {
            out += PanelLine("fa-mu", Lineup.scoreLine(mu), kind = PanelLine.Kind.HEAD)
            Lineup.projectionLine(mu)?.let { out += PanelLine("fa-proj", it) }
        } else out += PanelLine("fa-nomu", "No fantasy matchup this week", kind = PanelLine.Kind.NOTE)
        event?.let { out += PanelLine("fa-ev", it, kind = PanelLine.Kind.ACCENT) }
        if (v.stale) out += PanelLine("fa-stale", "Fantasy is a few minutes old", kind = PanelLine.Kind.NOTE)
        val entries = Lineup.group(v.rows, week, current)
        if (entries.isEmpty()) { out += PanelLine("fa-empty", "No starters in the fantasy feed", kind = PanelLine.Kind.NOTE); return out }
        var last: PlayState? = null
        for (e in entries) {
            if (e.state != last) { out += PanelLine("fa-g-${e.state}", e.state.label, kind = PanelLine.Kind.LABEL); last = e.state }
            val r = e.row
            val head = "${r.position} ${FantasyDiff.shortName(r.player, r.position)}  ${Lineup.pts(r.actual)}"
            val parts = ArrayList<String>()
            if (r.proTeam.isNotEmpty()) parts += r.proTeam
            if (e.onScreen) parts += "on screen"
            when {
                e.out -> parts += r.status!!.lowercase().replace('_', ' ')
                e.state == PlayState.BYE -> parts += "bye"
                e.state == PlayState.PLAYING -> e.game?.let { g -> PeriodWords.detail(g.league, g.detail).takeIf { it.isNotBlank() }?.let { parts += it } }
                e.state == PlayState.YET -> e.game?.startMs?.let { parts += CompanionText.localStart(it, zone) }
                else -> {}
            }
            if (e.state != PlayState.DONE && !e.muted) r.projected?.let { parts += "proj ${Lineup.pts(it)}" }
            if (!e.out && r.status != null && r.status != "ACTIVE") parts += r.status.lowercase().replace('_', ' ')
            out += PanelLine("fa-${r.position}-${r.player}", head, parts.joinToString("  \u00B7  ").ifEmpty { null },
                when { e.muted -> PanelLine.Kind.MUTED; e.onScreen -> PanelLine.Kind.ACCENT; else -> PanelLine.Kind.ROW })
        }
        // 1.26: the opponent's starters in the game on screen, after yours.
        val theirs = current?.let { FeedParse.opponentFor(v, it) }.orEmpty().sortedByDescending { it.actual ?: 0.0 }
        if (theirs.isNotEmpty()) {
            out += PanelLine("fa-opp", (mu?.oppName?.ifEmpty { null } ?: "Opponent") + " in this game", kind = PanelLine.Kind.LABEL)
            for (r in theirs) out += PanelLine("fa-opp-${r.position}-${r.player}", "${r.position} ${FantasyDiff.shortName(r.player, r.position)}  ${Lineup.pts(r.actual)}",
                listOfNotNull(r.proTeam, r.projected?.let { "proj ${Lineup.pts(it)}" }).joinToString("  \u00B7  "), PanelLine.Kind.ROW)
        }
        return out
    }
}

/** Bets lines as panel lines. */
fun BetLine.panel() = PanelLine(key, text, kind = when { header -> PanelLine.Kind.LABEL; muted -> PanelLine.Kind.NOTE; else -> PanelLine.Kind.ROW })

/** The strip's pages (Left and Right with the strip focused); the choice is kept per TV (CompanionPrefs). */
enum class StripPage(val label: String) {
    MATCHUP("Matchup"), BETS("Bets"), LINES("Lines"), AROUND("League");

    /** The next of [pages], [d] away. */
    fun step(d: Int, pages: List<StripPage>): StripPage = if (pages.isEmpty()) this else pages[Math.floorMod(maxOf(0, pages.indexOf(this)) + d, pages.size)]

    /** This page, or the first there is when it isn't there now (the kept choice comes back when it is). */
    fun on(pages: List<StripPage>): StripPage = if (this in pages) this else pages.firstOrNull() ?: MATCHUP

    companion object {
        /** The first page is the fantasy matchup, or the game itself without fantasy. Bets are the hub's, so without one there's no page for them. */
        fun pages(betting: Betting, hub: Boolean = true, first: Boolean = true, lines: Boolean = true, around: Boolean = false, fantasy: Boolean = true): List<StripPage> =
            (if (fantasy) entries.toList() else listOf(MATCHUP, AROUND, LINES, BETS)).filter { when (it) { MATCHUP -> first; BETS -> hub && betting.householdBets; LINES -> lines && betting.lines; AROUND -> around } }
        fun parse(s: String?) = entries.firstOrNull { it.name == s } ?: MATCHUP
    }
}

/**
 * The strip's interruptions: each event shows [showMs] (about 30 s), one after another, in the order they came; none is
 * skipped (an event's time starts when it reaches the strip, not when it arrived). While the strip has focus they wait.
 * Bounded at [cap] (periodic-work rule 7): past that the oldest waiting one goes, which at 30 s each is 25 minutes behind.
 */
class StripQueue(private val showMs: Long = FantasyDiff.HOLD_MS, private val cap: Int = 50) {
    private val q = ArrayDeque<String>()
    private var headAt: Long? = null

    /** A new game or the panel reopened: what was waiting no longer applies (review A 2 and 3). */
    @Synchronized fun clear() { q.clear(); headAt = null }

    @Synchronized fun push(text: String) { q.addLast(text); while (q.size > cap) { q.removeFirst(); headAt = null } }

    /** The event on the strip at [now], or null for the page. [paused]: the strip has focus, so nothing interrupts it. */
    @Synchronized fun current(now: Long, paused: Boolean = false): String? {
        if (paused) { headAt = null; return null }
        while (q.isNotEmpty()) {
            val at = headAt ?: now.also { headAt = it }
            if (now - at < showMs) return q.first()
            q.removeFirst(); headAt = null
        }
        return null
    }

    @Synchronized fun size() = q.size
}

/** Strip events from Kalshi bets: a settled bet, and a score in a game they have an open bet on. */
object BetEvents {
    private fun team(ticker: String) = ticker.substringAfterLast('-', "")

    /**
     * "Won: Yes DEN" / "Lost: No KC" for bets that were open in [prev] and are settled in [next] (review A 1: never an
     * old settlement sliding into the hub's window; nothing on the first snapshot).
     */
    fun settled(prev: FeedView<BetRow>?, next: FeedView<BetRow>?): List<String> {
        if (prev == null || next == null || next.needsLogin || prev.needsLogin) return emptyList()
        val wasOpen = prev.rows.filter { BetsPlan.open(it) }.mapTo(HashSet()) { it.ticker to it.side }
        val seen = prev.rows.filter { it.status == "settled" }.mapTo(HashSet()) { it.ticker to it.side }
        return next.rows.filter { it.status == "settled" && it.count > 0 && (it.ticker to it.side) in wasOpen && (it.ticker to it.side) !in seen }.map { r ->
            val bet = "${r.side.replaceFirstChar { it.uppercase() }} ${team(r.ticker).ifEmpty { r.ticker }}"
            when (r.result) { "" -> "Settled: $bet"; r.side -> "Won: $bet"; else -> "Lost: $bet" }
        }
    }

    /**
     * "Bet: Yes DEN now ahead, DEN 17 to MIA 10" when the score of a game they have an open bet on changes. [before] and
     * [now] are the games as shown (spoiler-delayed), by id.
     */
    fun scored(before: Map<String, Game>, now: List<Game>, open: List<BetRow>): List<String> = now.flatMap { g ->
        val p = before[g.id] ?: return@flatMap emptyList()
        if (p.away.score == g.away.score && p.home.score == g.home.score) return@flatMap emptyList()
        val a = g.away.score?.toIntOrNull() ?: 0; val h = g.home.score?.toIntOrNull() ?: 0
        open.filter { BetsPlan.open(it) && FeedParse.isThisGame(it.ticker, g) }.mapNotNull { r ->
            val t = team(r.ticker)
            val home = FeedParse.sameTeam(t, g.home.abbr)
            if (!home && !FeedParse.sameTeam(t, g.away.abbr)) return@mapNotNull null
            val lead = (if (home) h - a else a - h) * (if (r.side == "no") -1 else 1)
            val mine = if (home) "${g.home.abbr} $h" else "${g.away.abbr} $a"
            val other = if (home) "${g.away.abbr} $a" else "${g.home.abbr} $h"
            "Bet: ${r.side.replaceFirstChar { it.uppercase() }} $t now ${when { lead > 0 -> "ahead"; lead < 0 -> "behind"; else -> "level" }}, $mine to $other"
        }
    }
}
