package me.proctor.shieldplayer.game

import java.time.ZoneId
import java.util.Locale

/**
 * 1.34 the Fantasy page (docs/design/spec.md "1.34"). The hub's 1.33 `league` key, read inside the sealed fantasy
 * answer ([me.proctor.shieldplayer.sync.SyncManager.feed]). Plain Kotlin so it runs in JVM tests. Every field is
 * checked again here (types, bounds, no control or bidi characters): a bad field degrades to null or a dropped row,
 * never a crash, and a missing number stays null (never 0).
 */
data class FTeam(
    val id: Int, val name: String, val abbrev: String, val wins: Int, val losses: Int, val ties: Int,
    val seed: Int?, val score: Double?, val projected: Double?, val winProb: Int?,
) {
    /** "11-2", or "9-3-1" with a tie. */
    val record get() = "$wins-$losses" + if (ties > 0) "-$ties" else ""
}

data class FSlot(
    val slot: String, val playerId: Long, val name: String, val position: String, val proTeam: String,
    val actual: Double?, val projected: Double?, val injury: String?, val eventId: String?,
) {
    val starter get() = slot != "Bench" && slot != "IR"
    /** A team defense: ESPN's negative id (-16000 less the pro team id). No headshot exists; the team logo stands in. */
    val dst get() = playerId in -16999L..-16000L
    /** OUT or on IR: the name dims. */
    val out get() = slot == "IR" || injury == "OUT" || injury == "INJURY_RESERVE"
}

data class FStanding(
    val id: Int, val name: String, val abbrev: String, val wins: Int, val losses: Int, val ties: Int,
    val pf: Double?, val pa: Double?, val seed: Int?, val streak: String, val clinch: String,
) {
    val record get() = "$wins-$losses-$ties"
}

/** One NFL game this week for a team in either lineup ([final]: ESPN marked the stats official). */
data class FGame(val proTeam: String, val eventId: String, val kickoffMs: Long, val atHome: Boolean, val opp: String, val final: Boolean) {
    /** "DEN at NYJ" (the reminder's title; [me.proctor.shieldplayer.GameReminders.fixture] reads it back). */
    val title get() = if (atHome) "$opp at $proTeam" else "$proTeam at $opp"
    /** A 1.31 schedule fixture, so [LiveLink] works out its phase and Sports Now's card the same way as a league page. */
    fun fixture(): Fixture {
        fun side(a: String) = SideTeam(a, a, a, a, null)
        val home = if (atHome) proTeam else opp; val away = if (atHome) opp else proTeam
        return Fixture(eventId, FantasyParse.NFL_PATH, kickoffMs, true, if (final) "post" else "pre", side(home), side(away), null)
    }
}

data class FantasyLeague(
    val asOfMs: Long?, val error: String?, val stale: Boolean, val season: Int?, val week: Int?, val weekKind: String,
    val round: String?, val nextRound: String?, val me: FTeam?, val opp: FTeam?,
    val lineup: List<FSlot>, val oppLineup: List<FSlot>, val standings: List<FStanding>, val games: List<FGame>,
) {
    val auth get() = error == "auth"
    /** Show the last answer dimmed: the hub says stale, or the fetcher has an error. */
    val dim get() = stale || error != null
    val bye get() = weekKind == "bye"
    /** The season is over (or not begun): the tile says "Season over"; standings stay on the page. */
    val off get() = weekKind == "off"
    fun gameFor(s: FSlot): FGame? = s.eventId?.let { id -> games.firstOrNull { it.eventId == id && it.proTeam == s.proTeam } ?: games.firstOrNull { it.eventId == id } }
}

object FantasyParse {
    const val NFL_PATH = "football/nfl"
    private val KINDS = setOf("regular", "playoff", "bye", "none", "off")
    private val ROUNDS = Regex("Week [0-9]{1,2}|Quarterfinal|Semifinal|Final|Consolation|Playoffs|Off-season")
    private val ABBR = Regex("[A-Z]{2,4}")
    private val EVENT = Regex("[0-9]{1,15}")
    private val INJURY = Regex("[A-Z_]{2,20}")
    /** Review N3: a slot name ESPN adds later ("Starter", "SUPERFLEX") keeps its player (shown as a starter); only the shape is checked. */
    private val SLOT = Regex("[A-Za-z][A-Za-z/]{0,11}")
    /** Bidi controls and zero-width marks: a name must never reorder or hide the text around it. */
    private val BIDI = Regex("[\\u061c\\u200b-\\u200f\\u202a-\\u202e\\u2060-\\u2069\\ufeff]")

    private fun text(m: Map<*, *>?, k: String, n: Int): String? = (m?.get(k) as? String)?.let { GameJson.clean(it.replace(BIDI, ""), n) }?.takeIf { it.isNotBlank() }
    /** A finite number, never a boolean, in bounds; else null. */
    private fun num(m: Map<*, *>?, k: String, lo: Double, hi: Double): Double? = (m?.get(k) as? Number)?.toDouble()?.takeIf { it.isFinite() && it in lo..hi }
    private fun int(m: Map<*, *>?, k: String, lo: Int, hi: Int): Int? = num(m, k, lo.toDouble(), hi.toDouble())?.takeIf { it % 1.0 == 0.0 }?.toInt()
    private fun pts(m: Map<*, *>?, k: String) = num(m, k, -50.0, 300.0)

    /** [answer] is [me.proctor.shieldplayer.sync.SyncManager.feed]'s map: `{stale, data: {rows, matchup, league}}`. */
    fun fromFeed(answer: Map<*, *>?): FantasyLeague? {
        val data = answer?.get("data") as? Map<*, *> ?: return null
        return league(data["league"] as? Map<*, *>, answer["stale"] == true)
    }

    fun league(x: Map<*, *>?, outerStale: Boolean = false): FantasyLeague? {
        if (x == null || int(x, "v", 1, 1) == null) return null
        val error = (x["error"] as? String)?.takeIf { it == "auth" || it == "too_large" }
        val kind = (x["week_kind"] as? String)?.takeIf { it in KINDS } ?: if (error != null) "none" else return null
        // Review S3: one row per player and per team (a duplicate id would crash a keyed list); the first wins.
        fun lineup(k: String) = GameJson.list(x, k, 20).mapNotNull { slot(it) }.distinctBy { it.playerId }
        return FantasyLeague(
            num(x, "as_of", 0.0, 4.0e12)?.toLong(), error, outerStale || x["stale"] == true, int(x, "season", 2000, 2100), int(x, "week", 0, 25), kind,
            text(x, "round", 40)?.takeIf { ROUNDS.matches(it) }, text(x, "next_round", 40)?.takeIf { ROUNDS.matches(it) },
            team(x["me"] as? Map<*, *>), if (kind == "bye") null else team(x["opp"] as? Map<*, *>),
            lineup("lineup"), if (kind == "bye") emptyList() else lineup("opp_lineup"),
            GameJson.list(x, "standings", 20).mapNotNull { standing(it) }.distinctBy { it.id },
            GameJson.list(x, "games", 40).mapNotNull { game(it) },
        )
    }

    private fun team(t: Map<*, *>?): FTeam? {
        t ?: return null
        return FTeam(int(t, "id", 0, 1000) ?: return null, text(t, "name", 40) ?: return null, text(t, "abbrev", 6) ?: "",
            int(t, "wins", 0, 30) ?: 0, int(t, "losses", 0, 30) ?: 0, int(t, "ties", 0, 30) ?: 0, int(t, "seed", 1, 20),
            pts(t, "score"), pts(t, "projected"), int(t, "win_prob", 0, 100))
    }

    private fun slot(r: Map<*, *>): FSlot? {
        val id = num(r, "player_id", -16999.0, 1.0e12)?.takeIf { it % 1.0 == 0.0 }?.toLong()?.takeIf { it >= 1 || it in -16999L..-16000L } ?: return null
        return FSlot(text(r, "slot", 12)?.takeIf { SLOT.matches(it) } ?: return null, id, text(r, "name", 40) ?: return null,
            text(r, "position", 6) ?: "", text(r, "pro_team", 12)?.takeIf { ABBR.matches(it) } ?: "",
            pts(r, "actual"), pts(r, "projected"), text(r, "injury", 40)?.uppercase(Locale.US)?.takeIf { INJURY.matches(it) && it != "ACTIVE" && it != "NORMAL" },
            text(r, "event_id", 40)?.takeIf { EVENT.matches(it) })
    }

    private fun standing(r: Map<*, *>): FStanding? = FStanding(
        int(r, "id", 0, 1000) ?: return null, text(r, "name", 40) ?: return null, text(r, "abbrev", 6) ?: "",
        int(r, "wins", 0, 30) ?: 0, int(r, "losses", 0, 30) ?: 0, int(r, "ties", 0, 30) ?: 0,
        num(r, "pf", 0.0, 10000.0), num(r, "pa", 0.0, 10000.0), int(r, "seed", 1, 20),
        text(r, "streak", 12)?.takeIf { Regex("[WLT][0-9]{1,2}").matches(it) } ?: "", text(r, "clinch", 12)?.takeIf { it == "x" || it == "z" } ?: "",
    )

    private fun game(g: Map<*, *>): FGame? = FGame(
        text(g, "pro_team", 12)?.takeIf { ABBR.matches(it) } ?: return null, text(g, "event_id", 40)?.takeIf { EVENT.matches(it) } ?: return null,
        num(g, "kickoff", 1.0e12, 4.0e12)?.toLong() ?: return null, g["at_home"] == true, text(g, "opp", 12)?.takeIf { ABBR.matches(it) } ?: return null,
        g["final"] == true,
    )
}

/** One table row: his player and the opponent's in the same slot. [chip] is the center label. */
data class FRow(val chip: String, val mine: FSlot?, val theirs: FSlot?, val bench: Boolean)

/**
 * What the tile, the top panel and the page say, worked out from the league and a phase lookup (ESPN's minute copy,
 * else the clock). Pure; tested in FantasyStateTest.
 */
object FantasyView {
    /** The lineup table: starters paired slot by slot in ESPN's order, then the bench (Bench, then IR) paired in order. */
    fun rows(l: FantasyLeague): List<FRow> {
        fun pair(a: List<FSlot>, b: List<FSlot>, bench: Boolean) = (0 until maxOf(a.size, b.size)).map { i ->
            val m = a.getOrNull(i); val t = b.getOrNull(i)
            FRow(chip((m ?: t)!!.slot), m, t, bench)
        }
        return pair(l.lineup.filter { it.starter }, l.oppLineup.filter { it.starter }, false) +
            pair(l.lineup.filterNot { it.starter }.sortedBy { if (it.slot == "IR") 1 else 0 }, l.oppLineup.filterNot { it.starter }.sortedBy { if (it.slot == "IR") 1 else 0 }, true)
    }

    fun chip(slot: String) = when (slot) { "Bench" -> "BN"; "RB/WR" -> "R/W"; "WR/TE" -> "W/T"; else -> slot.uppercase(Locale.US) }

    /** The 16 sp injury pill: "Q", "D", "O", "IR", "SUS"; null when he's fine. */
    fun injuryTag(s: FSlot): String? = when (s.injury) {
        null -> if (s.slot == "IR") "IR" else null
        "QUESTIONABLE" -> "Q"; "DOUBTFUL" -> "D"; "OUT" -> "O"; "INJURY_RESERVE" -> "IR"; "SUSPENSION" -> "SUS"; "PROBABLE" -> "P"
        "DAY_TO_DAY" -> "DTD"
        else -> s.injury.take(3)
    }

    fun pts(v: Double?) = v?.let { "%.1f".format(Locale.US, it) } ?: "-"

    /** A starter's game on now (either side): the tile's LIVE tag. */
    fun anyLive(l: FantasyLeague, phase: (FGame) -> LiveLink.Phase): Boolean =
        (l.lineup + l.oppLineup).filter { it.starter }.mapNotNull { l.gameFor(it) }.distinct().any { phase(it) == LiveLink.Phase.LIVE }

    /** The starters' games, at least one, all over: the week is done for scoring on screen. */
    fun allFinal(l: FantasyLeague, phase: (FGame) -> LiveLink.Phase): Boolean {
        val g = (l.lineup + l.oppLineup).filter { it.starter }.mapNotNull { l.gameFor(it) }.distinct()
        return g.isNotEmpty() && g.all { phase(it) == LiveLink.Phase.FINAL }
    }

    fun anyStarted(l: FantasyLeague, phase: (FGame) -> LiveLink.Phase): Boolean =
        (l.lineup + l.oppLineup).filter { it.starter }.mapNotNull { l.gameFor(it) }.distinct().any { phase(it) != LiveLink.Phase.UPCOMING }

    /** The tile: line 1 his team, line 2 the state, [live] for the LIVE tag, and the 20 sp line under the tile. */
    data class Tile(val title: String, val line: String, val live: Boolean, val dim: Boolean, val under: String)

    fun tile(l: FantasyLeague, phase: (FGame) -> LiveLink.Phase): Tile {
        val me = l.me
        val under = when { l.auth -> "ESPN login needed"; l.dim -> "Not updating"; else -> "Fantasy" }
        val title = me?.name ?: "Fantasy"
        // Never blank: every state says what it is in plain words.
        if (me == null) return Tile(title, when { l.auth -> "ESPN login needed"; l.off -> "Season over"; l.weekKind == "none" -> "No game this week"; else -> "No scores yet" },
            false, l.dim, under)
        val score = "${pts(me.score)} to ${pts(l.opp?.score)}"
        // Review D2: the last data, not now: no LIVE tag while stale or on auth.
        val live = !l.dim && !l.bye && l.opp != null && anyLive(l, phase)
        val line = when {
            l.off -> "Season over"
            l.bye -> "Bye week" + (l.nextRound?.let { " · $it next" } ?: "")
            l.weekKind == "none" || l.opp == null -> "No game this week"
            live || l.dim -> score
            allFinal(l, phase) -> "Final · $score"
            !anyStarted(l, phase) && (me.score ?: 0.0) == 0.0 && (l.opp.score ?: 0.0) == 0.0 -> (l.round ?: "Week ${l.week ?: ""}".trim()) + " · vs ${l.opp.name}"
            else -> score
        }
        return Tile(title, line, live, l.dim, under)
    }

    /** Live's top panel for the focused tile: kicker, title, one line. */
    fun panel(l: FantasyLeague, updatedAt: String?): Triple<String, String, String> {
        val me = l.me
        val title = when { me == null -> "Fantasy"; l.off -> me.name; l.bye -> "${me.name}, bye week"; l.opp != null -> "${me.name} vs ${l.opp.name}"; else -> me.name }
        val line = when {
            l.auth -> "Needs a fresh ESPN login on the hub"
            l.dim -> "Couldn't update" + (updatedAt?.let { ", last updated $it" } ?: "")
            l.off -> "Season over. Final standings are on the page."
            l.bye -> l.nextRound?.let { "Next: $it" } ?: "No game this week"
            l.opp == null -> "No game this week"
            else -> listOfNotNull(
                if (me?.projected != null || l.opp?.projected != null) "Projected ${pts(me?.projected)} to ${pts(l.opp?.projected)}" else null,
                me?.winProb?.let { "$it% to win" },
            ).joinToString(" · ").ifEmpty { l.round ?: "Fantasy" }
        }
        return Triple("FANTASY", title, line)
    }

    /**
     * Settings > Hub and sync: one quiet line, only on a TV with a hub (built in or a Pi). Null without a hub, so people
     * who never use fantasy see it nowhere else.
     */
    fun settingsLine(l: FantasyLeague?, hub: Boolean, hubDown: Boolean = false): String? = when {
        !hub -> null
        hubDown -> "Fantasy football: can't reach the hub right now."
        l == null -> "Fantasy football: not set up. It needs a Pi hub with catseye-feeds (see the hub README)."
        l.auth -> "Fantasy football: needs a fresh ESPN login on the hub."
        else -> "Fantasy football: on. It's the first tile in Live, Leagues."
    }

    /** The banner under the page's header when the data isn't current. Null when it is. */
    fun banner(l: FantasyLeague): String? = when {
        l.auth -> "Needs a fresh ESPN login on the hub. Showing the last scores."
        l.error == "too_large" -> "The hub couldn't read this week's answer. Showing the last scores."
        l.dim -> "Not updating. Showing the last scores."
        else -> null
    }

    /**
     * The meta line under a player's name: "WR · DEN · Sun 11:00 AM". While live it is the game alone, "Q2 7:12 · DEN 7-3"
     * (the score names his team and the slot chip his position), so it fits beside the LIVE tag at 18 sp.
     */
    fun meta(s: FSlot, state: String, live: Boolean, frozen: Boolean = false): String = when {
        // Re-review N7: the clock and score come from ESPN's live board even when the fantasy data is stale, so no
        // "Last seen": the page drops the LIVE tag and the band says when the fantasy scores are from.
        // Review D5: beside the LIVE tag, the clock and score, or just his team ("LIVE TB"), never "Live now" or the position again.
        live -> if (state == "Live now") s.proTeam else state
        else -> listOf(s.position, s.proTeam, state).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    /** Review D10: a player whose game hasn't started shows "-", not 0.0. */
    fun points(s: FSlot, ph: LiveLink.Phase?): String = if (ph == LiveLink.Phase.UPCOMING && (s.actual ?: 0.0) == 0.0) "-" else pts(s.actual)

    /** Review D6: where his team finished, from the standings order the hub sends (by seed): "Regular season 1st · 11-2". */
    fun finished(l: FantasyLeague): String? {
        val me = l.me ?: return null
        val at = l.standings.indexOfFirst { it.id == me.id }.takeIf { it >= 0 } ?: return null
        val n = at + 1
        val suf = if (n % 100 in 11..13) "th" else when (n % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
        return "Regular season $n$suf · ${me.record}"
    }

    /**
     * A player's game, said in one short line: "Sun 11:00 AM", "Q2 7:12 · DEN 7-3" (his team first), "Final · W 24-17",
     * "Bye". [board] is ESPN's minute copy of that game, when there is one.
     */
    fun gameState(s: FSlot, g: FGame?, ph: LiveLink.Phase?, board: Game?, nowMs: Long, zone: ZoneId, h24: Boolean): String {
        if (g == null || ph == null) return "Bye"
        fun ours(): Pair<String, String>? = board?.let { b ->
            val mine = if (FeedParse.sameTeam(b.home.abbr, s.proTeam)) b.home else if (FeedParse.sameTeam(b.away.abbr, s.proTeam)) b.away else return null
            val other = if (mine === b.home) b.away else b.home
            (mine.score ?: "0") to (other.score ?: "0")
        }
        return when (ph) {
            // Short so it fits beside the position at 18 sp: "Sun 11:00 AM" (the day always, never "Tomorrow").
            LiveLink.Phase.UPCOMING -> java.time.format.DateTimeFormatter.ofPattern(if (h24) "EEE HH:mm" else "EEE h:mm a", Locale.US)
                .format(java.time.Instant.ofEpochMilli(g.kickoffMs).atZone(zone))
            LiveLink.Phase.LIVE -> board?.let { b ->
                val clock = if (b.clock != null && b.clock != "0:00") " ${b.clock}" else ""
                val sc = ours()?.let { (a, o) -> " · ${s.proTeam} $a-$o" } ?: ""
                GameZap.shortPeriod(b) + clock + sc
            } ?: "Live now"
            LiveLink.Phase.FINAL -> ours()?.let { (a, o) ->
                val ai = a.toIntOrNull(); val oi = o.toIntOrNull()
                val wl = if (ai == null || oi == null) "" else if (ai > oi) "W " else if (ai < oi) "L " else "T "
                "Final · $wl$a-$o"
            } ?: "Final"
        }
    }

    /**
     * OK on a player while his game is on: the distinct live games of every starter on both sides, in lineup order,
     * as Sports Now cards (best feed first comes from the caller's pick), the player's own game first in the list
     * order it already holds. [cardFor] finds Sports Now's card for a game (null: not on his channels).
     */
    fun <C> tuneList(l: FantasyLeague, phase: (FGame) -> LiveLink.Phase, cardFor: (FGame) -> C?): List<C> =
        (l.lineup.filter { it.starter } + l.oppLineup.filter { it.starter })
            .mapNotNull { l.gameFor(it) }.distinctBy { it.eventId }
            .filter { phase(it) == LiveLink.Phase.LIVE }
            .mapNotNull { cardFor(it) }.distinct()

    /** The picture for a player: his headshot, or for a team defense the team's logo; both through ESPN's resizer. */
    fun face(s: FSlot): String? = if (s.dst) teamLogo(s.proTeam) else LeadersParse.face(SportLeague.NFL, null, s.playerId.takeIf { it > 0 }?.toString())

    fun teamLogo(abbr: String): String? = abbr.takeIf { Regex("[A-Z]{2,4}").matches(it) }
        ?.let { EspnScores.logo("https://${EspnScores.LOGO_HOST}/i/teamlogos/nfl/500/${it.lowercase(Locale.US)}.png") }
}

/** Where the TV gets the fantasy answer: the hub ([read]'s argument), or in a debug build's demo, a made-up one. */
object FantasyFeed {
    /** Debug builds only (DemoScores, demo-public): a made-up answer with no network. Never set in a release build. */
    @Volatile var demo: (() -> Map<*, *>?)? = null
    /** How long the last good answer stays on screen (dimmed) when polls fail. */
    const val KEEP_MS = 15 * 60_000L

    /** How a poll went: an answer, the hub said no (no feed for this TV: 403, 404, no hub), or the hub didn't answer. */
    enum class Outcome { OK, REFUSED, DOWN }

    fun read(hub: () -> Pair<Map<*, *>?, Outcome>): Pair<Map<*, *>?, Outcome> = demo?.let { d -> d().let { it to if (it != null) Outcome.OK else Outcome.REFUSED } } ?: hub()

    /**
     * The answer to show after a poll, with when it arrived: the new one (off-season too: "Season over"). The hub
     * refusing (review N1: a 403 or 404 after being allowed) drops the tile at once; the hub not answering keeps the
     * last one marked stale for up to [KEEP_MS], then nothing (the tile goes).
     */
    fun next(prev: Pair<FantasyLeague, Long>?, got: FantasyLeague?, outcome: Outcome, nowMs: Long): Pair<FantasyLeague, Long>? = when {
        got != null -> got to nowMs
        outcome != Outcome.DOWN -> null
        prev != null && nowMs - prev.second < KEEP_MS -> prev.first.copy(stale = true) to prev.second
        else -> null
    }

    /** Review N2 (periodic-work rule 5): after [fails] polls in a row the hub didn't answer, wait 30 s doubling to 10 minutes. */
    /**
     * Re-review N4: only the hub itself saying no (a signed 403 or 404: not on its list, no feed set up) means no tile.
     * Anything else (an unsigned 429 too_many_requests, a 401 replay, a 5xx) is the hub not answering properly: DOWN.
     */
    fun refusal(status: Int, signed: Boolean): Outcome = if (signed && (status == 403 || status == 404)) Outcome.REFUSED else Outcome.DOWN

    fun backoffMs(fails: Int): Long = if (fails <= 0) 0L else minOf(10 * 60_000L, 30_000L shl minOf(fails - 1, 10))
}
