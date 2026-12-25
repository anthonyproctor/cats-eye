package me.proctor.shieldplayer.game

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/*
 * 1.36 multiview: the Game Companion's data, hoisted out of the panel (design section 4, second opinion 12 to 14).
 *
 * Today's one-game panel keys its match, poll loop and summary on the channel, so pointing it at another channel
 * re-runs the match, nulls the game and waits: their "Holding 30 s behind live" after a swap. Here each tile owns a
 * [CompanionEngine] from the moment it tunes until it closes, panel open or not; the panel only binds to the heard
 * tile's engine, so a swap is a recomposition with the data already in hand. [GameEvents] is the one multiview-level
 * queue for fantasy and bet events (tagged by game, released at that game's own delay, never cleared by a swap), and
 * [BoardWarmer] polls each live league's board while multiview or its picker is up, so a fresh tune rarely holds.
 * All three are plain classes driven by `step()` with an injected clock and source, so the tests run them with a fake
 * clock and a fetch that counts URLs.
 */

/** What an engine reads. [Live] is GameData and CompanionPrefs; tests give a fake. */
interface CompanionSource {
    fun games(leagues: Collection<League>): List<Game>
    fun board(league: League, maxAgeMs: Long): List<Game>?
    fun summary(g: Game, maxAgeMs: Long): Summary?
    fun delayed(gameId: String, delayMs: Long): Game?
    fun delayedSummary(g: Game, delayMs: Long): Summary?
    /** 1.34.1 port: when [g]'s delayed view (score or summary) next moves on its own; null when nothing is waiting. */
    fun nextChangeAt(g: Game, delayMs: Long): Long?
    fun oldestAt(gameId: String): Long?
    fun failing(league: League): Boolean
    fun retryInMs(league: League): Long
    fun pick(streamId: String): String?
    fun delayS(streamId: String): Int
    fun pin(gameId: String)
    fun unpin(gameId: String)

    class Live(private val prefs: CompanionPrefs) : CompanionSource {
        override fun games(leagues: Collection<League>) = GameData.allToday(leagues)
        override fun board(league: League, maxAgeMs: Long) = GameData.scoreboard(league, maxAgeMs)
        override fun summary(g: Game, maxAgeMs: Long) = GameData.summary(g, maxAgeMs)
        override fun delayed(gameId: String, delayMs: Long) = GameData.delayed(gameId, delayMs)
        override fun delayedSummary(g: Game, delayMs: Long) = GameData.delayedSummary(g, delayMs)
        override fun nextChangeAt(g: Game, delayMs: Long) = GameData.nextChangeAt(g, delayMs)
        override fun oldestAt(gameId: String) = GameData.oldestAt(gameId)
        override fun failing(league: League) = GameData.failing(league)
        override fun retryInMs(league: League) = GameData.retryInMs(league)
        override fun pick(streamId: String) = prefs.pick(streamId)
        override fun delayS(streamId: String) = prefs.delayS(streamId)
        override fun pin(gameId: String) = GameData.pin(gameId)
        override fun unpin(gameId: String) = GameData.unpin(gameId)
    }
}

/**
 * One tile's companion data: the match (channel name, guide title, the channel's remembered pick), that channel's own
 * spoiler delay, the poll loop's state and the score bug. Nothing here is keyed on which tile is heard.
 */
class CompanionEngine(val tile: Char, private val src: CompanionSource, private val clock: () -> Long = System::currentTimeMillis) {
    var streamId: String? = null; private set
    private var name: String = ""
    private var guideTitle: String? = null
    private var listTitle: String? = null
    private var needMatch = false
    private var pinned: String? = null

    var game by mutableStateOf<Game?>(null); private set
    var choices by mutableStateOf<List<Game>>(emptyList()); private set
    var delayS by mutableIntStateOf(CompanionRules.DEFAULT_DELAY_S); private set
    var summary by mutableStateOf<Summary?>(null); private set
    var unavailable by mutableStateOf(false); private set
    /** Bumped on every poll (and each second of a countdown): the panel recomputes its delayed view from it. */
    var tick by mutableLongStateOf(0L); private set
    /** When this tile tuned its current channel: the one honest "Showing in N s" is within its delay after this. */
    var tunedAt = 0L; private set
    var polls = 0; private set
    /** Bumped by [tune]: the poll loop restarts at once for a new channel (no 15 s wait for the match). */
    var tuneSeq by mutableIntStateOf(0); private set

    /** The tile tuned [streamId] (a new channel, or the guide title arrived). Never fetches here; [step] matches. */
    private val lock = Any()
    /** QA N2: a step that started before a retune drops its match (the retune's own step matches the new channel). */
    @Volatile private var gen = 0

    fun tune(streamId: String, name: String, guideTitle: String?, listTitle: String?) = synchronized(lock) {
        val newChannel = streamId != this.streamId
        if (!newChannel && guideTitle == this.guideTitle) return@synchronized
        this.streamId = streamId; this.name = name; this.guideTitle = guideTitle; this.listTitle = listTitle
        delayS = src.delayS(streamId)
        needMatch = true
        gen++
        tuneSeq++
        if (newChannel) { tunedAt = clock(); summary = null; choices = emptyList() }
    }

    /** "Which game?" answered (or Pick game): this channel shows [g] from now on. */
    fun pickGame(g: Game) { synchronized(lock) { bindGame(g, null); choices = emptyList(); needMatch = false } }

    fun setDelay(s: Int) { delayS = s.coerceIn(0, CompanionRules.MAX_DELAY_S) }

    /**
     * Sets the game and its pin. [ifGen]: only if no retune has happened since that generation (re-review N4: checked
     * inside the lock, so a retune between the check and the bind can't land an old match). True when bound.
     */
    private fun bindGame(g: Game?, ifGen: Int?): Boolean = synchronized(lock) {
        if (ifGen != null && gen != ifGen) return false
        if (g?.id != game?.id) summary = null
        game = g
        val id = g?.id
        if (id != pinned) { pinned?.let(src::unpin); id?.let(src::pin); pinned = id }
        true
    }

    /**
     * One poll (blocking; off the main thread in the app): the match when the channel changed, then the board and the
     * summary. Returns the ms until the next poll: 15 s while the clock runs (FullRules), slower at breaks, before
     * and after, and never sooner than the league's backoff.
     */
    fun step(): Long {
        polls++
        // One consistent view of the tune under the lock (QA N2), then the slow part without it.
        val sid: String; val g0gen: Int; val wantMatch: Boolean; val name: String; val listTitle: String?; val guideTitle: String?
        synchronized(lock) {
            sid = streamId ?: return IDLE_MS
            g0gen = gen; wantMatch = needMatch; needMatch = false
            name = this.name; listTitle = this.listTitle; guideTitle = this.guideTitle
        }
        if (wantMatch) {
            val hint = GameMatch.leagueHint(name, listTitle, guideTitle)
            val games = if (GameMatch.isRedZone(name)) src.board(League.NFL, 20_000).orEmpty() else src.games(listOfNotNull(hint).ifEmpty { League.entries })
            unavailable = games.isEmpty()
            val now = clock()
            var r = GameMatch.match(name, guideTitle, games, listTitle, nowMs = now)
            if (r !is GameMatch.Result.One) src.pick(sid)?.let { id -> games.firstOrNull { it.id == id && GameMatch.near(it, now) } }?.let { r = GameMatch.Result.One(it) }
            // Retuned while matching: this answer is for the old channel; drop it and match again now.
            val bound = when (val m = r) {
                is GameMatch.Result.One -> bindGame(m.game, g0gen).also { if (it) choices = emptyList() }
                is GameMatch.Result.Pick -> bindGame(null, g0gen).also { if (it) choices = m.choices }
                else -> bindGame(null, g0gen).also { if (it) choices = emptyList() }
            }
            if (!bound) return 0L
        }
        if (gen != g0gen) return 0L
        val g0 = game ?: run { tick++; return IDLE_MS }
        val board = src.board(g0.league, BOARD_AGE_MS)
        val g = board?.firstOrNull { it.id == g0.id } ?: g0
        val pace = FullRules.refreshMs(g.state, g.detail)
        val sum = src.summary(g, minOf(25_000L, pace - 1_000L))
        // Re-review N4: never write a summary fetched for an old game over a retuned engine.
        synchronized(lock) { if (sum != null && gen == g0gen && game?.id == g0.id) summary = sum }
        unavailable = board == null
        tick++
        return maxOf(pace, src.retryInMs(g.league))
    }

    /** What the panel and the tile's score bug show: ESPN's snapshot from this channel's delay ago, or null. */
    fun shown(): Game? = game?.let { src.delayed(it.id, delayS * 1000L) }
    fun shownSummary(): Summary? = game?.let { src.delayedSummary(it, delayS * 1000L) }

    /** "DEN 7 · KC 3 · 4:12 2nd" (delayed), "DEN at KC" before the start, or null with no game or nothing old enough. */
    fun bug(): String? {
        val g = game ?: return null
        val s = shown() ?: return if (g.state == "pre") "${g.away.abbr} at ${g.home.abbr}" else null
        return if (s.state == "pre") s.scoreLine else "${s.scoreLine} · ${s.detail}"
    }

    /** Null when the delayed view is ready; else the honest countdown (or "No data from ESPN"). Never a frozen wait. */
    fun holding(): String? {
        val g = game ?: return null
        if (g.state == "pre" || shown() != null) return null
        return CompanionRules.holdingText(clock(), delayS * 1000L, src.oldestAt(g.id), src.failing(g.league))
    }

    /** The countdown's second tick (only while [holding]), and the wake at [nextChangeAt]. */
    fun bump() { tick++ }

    /**
     * 1.34.1 port: when this tile's delayed view next moves on its own (a snapshot comes due), or null. Without a wake
     * then, [shown] only moved on the next poll, and after FINAL that poll is 10 minutes away: a side-by-side tile and
     * its panel sat on the last 4th-quarter snapshot, and a swap rebound the panel to that stale view.
     */
    fun nextChangeAt(): Long? = game?.let { src.nextChangeAt(it, delayS * 1000L) }

    /** One wake (MultiviewPollers runs it, keyed on [tick]): sleeps until [nextChangeAt], then [bump]s. False: nothing waiting. */
    suspend fun wake(sleep: suspend (Long) -> Unit): Boolean = DelayedWake.once(::nextChangeAt, clock, sleep, ::bump)

    /** The tile closed: its game is no longer pinned. */
    fun close() = synchronized(lock) { pinned?.let(src::unpin); pinned = null; streamId = null; gen++; game = null; summary = null; choices = emptyList() }

    companion object {
        const val IDLE_MS = 15_000L
        /** The engine's board read: the warmer's 15 s poll usually answers it from the cache. */
        const val BOARD_AGE_MS = 10_000L
    }
}

/**
 * 1.34.1 hotfix, shared by the one-game panel (GameCompanionLayer) and each multiview engine (MultiviewPollers): the
 * spoiler-delayed view moves on its own clock, not only when a poll lands. [once] sleeps until [nextAt] (plus
 * [MARGIN_MS], so the snapshot is due when the view recomputes) and calls [bump]; the caller's effect is keyed on the
 * tick it bumps, so it runs again for the next snapshot. FinalWakeTest fails if either caller stops waking.
 */
object DelayedWake {
    const val MARGIN_MS = 50L

    suspend fun once(nextAt: () -> Long?, now: () -> Long, sleep: suspend (Long) -> Unit, bump: () -> Unit): Boolean {
        val at = nextAt() ?: return false
        sleep(maxOf(0L, at - now()) + MARGIN_MS)
        bump()
        return true
    }
}

/**
 * 1.36 (second opinion 14, QA S2): while multiview or its tile picker is up, every league is looked at on every pass.
 * A "hot" league (a game live, or one starting within [SOON_MS]) has its board read at most [AGE_MS] old, so a game he
 * tunes into a tile already has delayed snapshots; the others are read from the cache and refreshed only every
 * [COLD_AGE_MS], so a league that comes alive (SNF at 8:20 while they watch NBA) turns hot within minutes, and one whose
 * read failed is simply tried again on a later pass (GameData's backoff keeps that polite).
 */
class BoardWarmer(private val src: CompanionSource, private val clock: () -> Long = System::currentTimeMillis) {
    private val hotSet = java.util.Collections.synchronizedSet(HashSet<League>())
    val hot: Set<League> get() = synchronized(hotSet) { hotSet.toSet() }
    var passes = 0; private set

    fun step(): Long {
        passes++
        val now = clock()
        for (l in League.entries) {
            val wasHot = l in hotSet
            val b = src.board(l, if (wasHot) AGE_MS else COLD_AGE_MS) ?: continue // failed: as it was, tried again next pass
            val isHot = b.any { it.live || (it.state == "pre" && (it.startMs ?: Long.MAX_VALUE) - now in -15 * 60_000L..SOON_MS) }
            if (isHot) hotSet += l else hotSet -= l
        }
        return PACE_MS
    }

    companion object {
        const val PACE_MS = 15_000L
        /** Just under the pace, so each pass reads a hot board once and the engines' reads come from the cache. */
        const val AGE_MS = 14_000L
        /** A quiet league's board is read again this often, so a game that starts is noticed. */
        const val COLD_AGE_MS = 5 * 60_000L
        /** A game starting this soon counts: tuning it now builds its delayed snapshots before kickoff. */
        const val SOON_MS = 3 * 3600_000L
    }
}

/**
 * 1.36 (second opinion 12): the one multiview-level queue for fantasy and bet events. Every event is tagged with the
 * game it's about (null: none on screen, say a fantasy player in another game) and released at that game's tile delay
 * after it was seen; an untagged one waits the longer of the two delays. A swap never clears it: what's due for the
 * game now heard shows, and the other game's events keep waiting for their own moment.
 *
 * The spoiler invariant (GameEventsTest): an event about game X is never returned before seen + X's delay.
 */
class GameEvents(private val cap: Int = 50, private val keepMs: Long = 2 * 60_000L) {
    data class Ev(val gameId: String?, val seenAt: Long, val text: String, val score: ScoreEvent?)

    private val q = ArrayList<Ev>()

    @Synchronized fun add(gameId: String?, seenAt: Long, text: String, score: ScoreEvent?) {
        q += Ev(gameId, seenAt, text, score)
        while (q.size > cap) q.removeAt(0)
    }

    /**
     * Events now due for the heard game (or untagged), oldest first; they leave the queue. QA N4: the release time is
     * worked out here, from [delayOf] as it is now (an event's game's tile delay; for null, the longest), so a delay
     * changed after the event arrived still holds it back. Events for the other game stay until it's heard; anything
     * due longer than [keepMs] ago goes quietly (a swap never dumps a backlog).
     */
    @Synchronized fun take(now: Long, heard: String?, delayOf: (String?) -> Long): List<Ev> {
        q.removeAll { now - (it.seenAt + delayOf(it.gameId)) > keepMs }
        val out = q.filter { it.seenAt + delayOf(it.gameId) <= now && (it.gameId == null || it.gameId == heard) }
        q.removeAll(out.toSet())
        return out
    }

    @Synchronized fun size() = q.size
    @Synchronized fun clear() = q.clear()
}

/** One-game panel: a fantasy or bet event waiting for the panel delay (1.36 re-review N1, N2). */
data class PanelEvent(val seenAt: Long, val text: String, val score: ScoreEvent?, val due: Boolean) {
    companion object {
        /** The events due at [now] under [delayMs] as it is now, in arrival order; they leave [q]. */
        fun takeDue(q: MutableList<PanelEvent>, now: Long, delayMs: Long): List<PanelEvent> {
            val out = q.filter { it.due || it.seenAt + delayMs <= now }
            q.removeAll(out)
            return out
        }
    }
}

/**
 * QA S3: the Fantasy and Bets tabs (and Fantasy's where-each-game-stands board) show the snapshot that is at least the
 * panel's delay old, like the score: a fantasy jump or a settled bet is a spoiler too. Snapshots are kept as they
 * arrive (every 30 s), bounded; nothing old enough yet: null (the tab waits).
 */
class DelayedFeeds(maxItems: Int = 12) {
    private val fantasy = SpoilerBuffer<FeedView<FantasyRow>>(maxItems)
    private val bets = SpoilerBuffer<FeedView<BetRow>>(maxItems)
    private val week = SpoilerBuffer<List<Game>>(maxItems)
    fun add(now: Long, fan: FeedView<FantasyRow>?, bet: FeedView<BetRow>?, wk: List<Game>?) {
        fan?.let { fantasy.add(now, it) }; bet?.let { bets.add(now, it) }; wk?.let { week.add(now, it) }
    }
    fun fantasy(now: Long, delayMs: Long) = fantasy.view(now, delayMs)
    fun bets(now: Long, delayMs: Long) = bets.view(now, delayMs)
    fun week(now: Long, delayMs: Long) = week.view(now, delayMs)
}

/** Which tile game a fantasy event is about: the scoring player's pro team in one of the [games], else null. */
object EventTags {
    fun fantasyGame(e: ScoreEvent, next: FeedView<FantasyRow>?, games: List<Game>): String? {
        val row = next?.rows?.firstOrNull { it.starter && it.opp == !e.mine && FantasyDiff.shortName(it.player, it.position) == e.who } ?: return null
        val team = row.proTeam.takeIf { it.isNotBlank() } ?: return null
        return games.firstOrNull { g -> FeedParse.sameTeam(team, g.home.abbr) || FeedParse.sameTeam(team, g.away.abbr) }?.id
    }

    /** A settled bet's game among [games] ("Won: Yes DEN"), else null. */
    fun betGame(ticker: String, games: List<Game>): String? = games.firstOrNull { FeedParse.isThisGame(ticker, it) }?.id
}
