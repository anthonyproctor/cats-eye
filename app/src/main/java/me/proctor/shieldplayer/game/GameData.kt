package me.proctor.shieldplayer.game

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import me.proctor.shieldplayer.discardBody
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/** GET from ESPN's public site API: https, one pinned host, no redirects, timeouts, and a counted body cap. */
object EspnHttp {
    const val HOST = "site.api.espn.com"

    fun allowed(url: String) = runCatching { java.net.URI(url) }.getOrNull()?.let { it.scheme == "https" && it.host == HOST && it.userInfo == null && it.port == -1 } == true

    fun get(url: String, cap: Int): String? = open(url) { readCapped(it, cap) }

    /** 1.49: the answer read as it arrives, never held whole (a busy day's soccer board is 3.4 MB). Past [cap] bytes it fails. */
    fun <T : Any> stream(url: String, cap: Int, use: (java.io.Reader) -> T?): T? = open(url) { use(java.io.InputStreamReader(Capped(it, cap), Charsets.UTF_8)) }

    private class Capped(input: InputStream, private var left: Int) : java.io.FilterInputStream(input) {
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) { left -= it; if (left < 0) throw IOException("too long") } }
    }

    private fun <T : Any> open(url: String, use: (InputStream) -> T?): T? {
        if (!me.proctor.shieldplayer.preview.NetGate.allowed("espn")) return null
        if (!allowed(url)) return null
        val c = URL(url).openConnection() as HttpURLConnection
        var answered = false
        return try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 6_000; c.readTimeout = 10_000
            c.setRequestProperty("Accept", "application/json")
            me.proctor.shieldplayer.AppAgent.on(c)
            val code = c.responseCode
            answered = true
            if (code != 200) null else c.inputStream.use(use)
        } catch (e: Exception) { null } finally {
            // 1.18: an error or redirect body we don't read is closed before disconnect (CloseGuard, review 1.17).
            if (answered) c.discardBody()
            c.disconnect()
        }
    }

    /** Stops reading at [cap] bytes: a huge answer is refused, never buffered whole. */
    fun readCapped(input: InputStream, cap: Int): String? {
        val out = ByteArrayOutputStream(); val buf = ByteArray(16_384)
        while (true) {
            val n = try { input.read(buf) } catch (e: IOException) { return null }
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > cap) return null
        }
        return out.toString("UTF-8")
    }
}

/**
 * Scores for the chip, the panel and Home's Your Teams card. Public ESPN data only, straight from the TV: works with
 * no hub. Single-flight per URL, backoff to 10 minutes per league, nothing fetched while the app is in the
 * background, and every cache bounded by count and bytes.
 */
object GameData {
    /** Injected in tests. */
    @Volatile var fetch: (String, Int) -> String? = EspnHttp::get
    @Volatile var clock: () -> Long = System::currentTimeMillis
    /** False while the app is in the background: no ESPN calls at all then (periodic-work rules). */
    @Volatile var foreground = true

    private val boards = BoundedCache<League, List<Game>>(maxCount = 5, maxBytes = 1024 * 1024)
    private val summaries = BoundedCache<String, Summary>(maxCount = 20, maxBytes = 1024 * 1024)
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val backoff = ConcurrentHashMap<String, Backoff>()
    /**
     * Living-room test (Nuggets at Raptors, "Waiting 30 s" for over 70 s): 20 games was too few. A full college
     * Saturday or every league's board at once pushed the watched game's buffer out and its delay restarted. 20 snapshots
     * each (5 minutes at 15 s, past the 120 s maximum delay). 1.49: 64 games was too few again: the five boards on a December
     * Sunday hold 102, and they pushed each other out every minute. 128 now, and a game that isn't on goes first ([trimGames]);
     * games before kickoff and just over are still kept, since the panel shows both held back.
     */
    private val history = LinkedHashMap<String, SpoilerBuffer<Game>>(16, 0.75f, true)
    /** Plays, stats and odds as fetched, so the panel can hold them behind live like the score (M7). */
    private val summaryHistory = LinkedHashMap<String, SpoilerBuffer<Summary>>(8, 0.75f, true)
    const val HISTORY_GAMES = 128
    const val SUMMARY_GAMES = 4
    /** 1.36 (second opinion 13): the summary history's byte cap, on top of its 4 games. */
    const val SUMMARY_BYTES = 1024L * 1024L
    /**
     * 1.36: games a tile is showing (multiview's two engines, or the one-game panel). A pinned game's score and summary
     * history is never evicted by a big board (the 1.17 "Waiting 30 s for 70 s" bug), so a swap always finds it warm.
     * Counted, so two tiles on the same game need two unpins.
     */
    private val pins = ConcurrentHashMap<String, Int>()
    fun pin(gameId: String) { pins.merge(gameId, 1, Int::plus) }
    fun unpin(gameId: String) { pins.computeIfPresent(gameId) { _, n -> if (n <= 1) null else n - 1 } }
    fun pinned(gameId: String) = (pins[gameId] ?: 0) > 0

    /** LRU trim that skips pinned games (oldest access first). */
    private fun <V> trim(map: LinkedHashMap<String, V>, max: Int, idOf: (String) -> String) {
        if (map.size <= max) return
        val it = map.entries.iterator()
        while (map.size > max && it.hasNext()) { val e = it.next(); if (!pinned(idOf(e.key))) it.remove() }
    }

    /** 1.49: over the bound, games that aren't on and weren't within the longest delay go first; pinned ones never go. */
    private fun trimGames(now: Long) {
        if (history.size <= HISTORY_GAMES) return
        val it = history.entries.iterator()
        while (history.size > HISTORY_GAMES && it.hasNext()) {
            val e = it.next()
            if (!pinned(e.key) && !e.value.since(now - CompanionRules.MAX_DELAY_S * 1000L, MAX_STALE_MS) { g -> g.live }) it.remove()
        }
        trim(history, HISTORY_GAMES) { it }
    }

    /** The summary history's bytes (every kept snapshot, weighed like the cache). */
    internal fun summaryBytes(): Long = synchronized(summaryHistory) { summaryHistory.values.sumOf { b -> b.weight(::weigh) } }

    /** Count first, then bytes: whole unpinned games go first, then the oldest snapshots of pinned ones (at least 2 kept). */
    private fun trimSummaries() {
        trim(summaryHistory, SUMMARY_GAMES) { it.substringAfter(':') }
        var total = summaryHistory.values.sumOf { b -> b.weight(::weigh) }
        if (total <= SUMMARY_BYTES) return
        val it = summaryHistory.entries.iterator()
        while (total > SUMMARY_BYTES && it.hasNext()) {
            val e = it.next()
            if (!pinned(e.key.substringAfter(':'))) { total -= e.value.weight(::weigh); it.remove() }
        }
        while (total > SUMMARY_BYTES) {
            val big = summaryHistory.values.filter { it.size() > 2 }.maxByOrNull { it.weight(::weigh) } ?: break
            big.dropOldest()
            total = summaryHistory.values.sumOf { b -> b.weight(::weigh) }
        }
    }
    @Volatile var calls = 0; private set

    fun weigh(g: Game): Long = 600L + 2L * (g.name.length + g.detail.length + (g.lastPlay?.length ?: 0) + (g.downDistance?.length ?: 0) +
        listOf(g.home, g.away).sumOf { it.displayName.length + (it.logo?.length ?: 0) + 40 })
    fun weigh(s: Summary): Long = 400L + 2L * (s.plays.sumOf { it.text.length + 20 } + s.stats.sumOf { it.label.length + it.away.length + it.home.length + 20 }) + (s.full?.weight ?: 0L)

    private fun get(key: String, url: String, cap: Int): String? {
        val now = clock()
        val b = backoff.getOrPut(key) { Backoff() }
        if (!foreground || !b.ready(now) || !inFlight.add(key)) return null
        try {
            calls++
            val body = fetch(url, cap)
            if (body == null) b.failed(now) else b.ok()
            return body
        } finally { inFlight.remove(key) }
    }

    /** Today's games in [league], cached for [maxAgeMs]. Null when ESPN is unreachable and nothing is cached. */
    fun scoreboard(league: League, maxAgeMs: Long = 20_000): List<Game>? {
        boards.get(league)?.let { (v, at) -> if (clock() - at < maxAgeMs) return v }
        val today = get("sb:" + league.key, EspnScores.scoreboardUrl(league), EspnScores.SCOREBOARD_CAP)?.let { EspnScores.parseScoreboard(league, it) }
        // After midnight Eastern a late game is only on yesterday's board: merge it in (living-room test #4).
        var whole = true
        val parsed = EspnScores.lateNightYesterday(clock())?.let { y ->
            val yest = get("sby:" + league.key, EspnScores.scoreboardUrl(league, y), EspnScores.SCOREBOARD_CAP)?.let { EspnScores.parseScoreboard(league, it) }
            whole = today != null && yest != null
            if (today == null) yest else today + yest.orEmpty().filter { g -> today.none { it.id == g.id } }
        } ?: today
        if (parsed == null) {
            boards.get(league)?.let { return it.first } // the last good data
            return null
        }
        val now = clock()
        boards.put(league, parsed, parsed.sumOf(::weigh), now); if (whole) partial -= league else partial += league
        synchronized(history) { parsed.forEach { g -> history.getOrPut(g.id) { SpoilerBuffer(maxItems = 20) }.add(now, g) }; trimGames(now) }
        return parsed
    }

    fun summary(g: Game, maxAgeMs: Long = 25_000): Summary? {
        val key = g.league.key + ":" + g.id
        summaries.get(key)?.let { (v, at) -> if (clock() - at < maxAgeMs) return v }
        val url = EspnScores.summaryUrl(g.league, g.id) ?: return null
        val parsed = get("sum:$key", url, EspnScores.SUMMARY_CAP)?.let { EspnScores.parseSummary(it, g.away.abbr, g.home.abbr, g.league) }
            ?: return summaries.get(key)?.first
        val now = clock()
        summaries.put(key, parsed, weigh(parsed), now)
        synchronized(summaryHistory) { summaryHistory.getOrPut(key) { SpoilerBuffer(maxItems = 16) }.add(now, parsed); trimSummaries() }
        return parsed
    }

    /** Plays, stats and odds as ESPN had them [delayMs] ago (the spoiler delay); null when nothing is that old yet. */
    fun delayedSummary(g: Game, delayMs: Long): Summary? =
        synchronized(summaryHistory) { summaryHistory[g.league.key + ":" + g.id]?.view(clock(), delayMs) }

    /** What ESPN said about this game [delayMs] ago (the spoiler delay), or null when nothing is that old yet. */
    fun delayed(gameId: String, delayMs: Long): Game? = synchronized(history) { history[gameId]?.view(clock(), delayMs) }

    /**
     * 1.49: the same for a card nobody has been polling for: a snapshot kept from when the channel was first tuned (up to
     * hours ago) is no score at all, so past [MAX_STALE_MS] it's null until a fresh one is due.
     */
    fun fresh(gameId: String, delayMs: Long): Game? = synchronized(history) { history[gameId]?.fresh(clock(), delayMs, MAX_STALE_MS) }
    const val MAX_STALE_MS = 3 * 60_000L

    /** 1.49: still on in the picture [delayMs] behind, whatever ESPN says by now (a card that left at the final whistle told on the game). */
    fun stillOn(gameId: String, delayMs: Long): Boolean = synchronized(history) { history[gameId]?.since(clock() - delayMs, MAX_STALE_MS) { it.live } } == true

    /** ESPN's board for this league has been read (it may hold no games), all of it and lately: a game that isn't on it isn't on. */
    fun loaded(league: League) = league !in partial && boards.get(league)?.let { clock() - it.second <= MAX_STALE_MS } == true
    private val partial = ConcurrentHashMap.newKeySet<League>()
    /** This league's games as last read, however long ago; none when it never was. Asks for nothing. */
    fun scoreboardRead(league: League): List<Game> = boards.get(league)?.first.orEmpty()
    /** What [loaded] boards hold, without asking for anything. */
    fun cached(): List<Game> = League.entries.filter(::loaded).flatMap { boards.get(it)?.first.orEmpty() }

    /** 1.34.1: when this game's delayed view (score or summary) next moves on its own; null when nothing is waiting. */
    fun nextChangeAt(g: Game, delayMs: Long): Long? {
        val now = clock()
        val a = synchronized(history) { history[g.id]?.nextChangeAt(now, delayMs) }
        val b = synchronized(summaryHistory) { summaryHistory[g.league.key + ":" + g.id]?.nextChangeAt(now, delayMs) }
        return listOfNotNull(a, b).minOrNull()
    }

    /** All of today's games across leagues (for "Which game?"), live first. */
    fun allToday(leagues: Collection<League> = League.entries): List<Game> = leagues.flatMap { scoreboard(it, 60_000).orEmpty() }

    /** When ESPN's oldest kept snapshot of this game was taken (null: none yet). */
    fun oldestAt(gameId: String): Long? = synchronized(history) { history[gameId]?.oldestAt() }
    /** The last scoreboard or summary call for this league or game failed and is backing off. */
    fun failing(league: League) = backoff["sb:" + league.key]?.ready(clock()) == false
    fun summaryFailing(g: Game) = backoff["sum:" + g.league.key + ":" + g.id]?.ready(clock()) == false

    fun retryInMs(league: League) = backoff["sb:" + league.key]?.waitMs(clock()) ?: 0

    /** Tests. */
    fun reset() {
        boards.clearAll(); summaries.clearAll(); inFlight.clear(); backoff.clear(); synchronized(history) { history.clear() }; synchronized(summaryHistory) { summaryHistory.clear() }; pins.clear(); partial.clear(); calls = 0
        fetch = EspnHttp::get; clock = System::currentTimeMillis; foreground = true
    }
    internal fun summaryGames() = synchronized(summaryHistory) { summaryHistory.size }
    internal fun hasHistory(gameId: String) = synchronized(history) { history.containsKey(gameId) }
    internal fun cacheSizes() = Triple(boards.size(), summaries.size(), synchronized(history) { history.size })
}
