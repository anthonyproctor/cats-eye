package me.proctor.shieldplayer.game

import java.util.concurrent.ConcurrentHashMap

/** A value and when it was fetched; [failed] when the last try failed and this is the last good copy. */
data class Loaded<T>(val value: T, val atMs: Long, val failed: Boolean = false)

/**
 * 1.31: the fetch side of schedules and league pages. Same rules as [GameData]: ESPN's one pinned host through
 * [EspnHttp], nothing fetched in the background ([GameData.foreground]), single flight per URL, exponential backoff to
 * 10 minutes per URL, and one bounded cache (count and bytes). Schedules are kept an hour, standings and leaders six.
 * A failed refresh hands back the last good copy marked [Loaded.failed] ("Couldn't update, last updated 3:40 PM").
 * Every call blocks: callers are off the main thread.
 */
object ScheduleData {
    const val SCHEDULE_MS = 3600_000L
    const val TABLE_MS = 6 * 3600_000L
    const val CAP = 2 * 1024 * 1024

    /** Injected in tests. */
    @Volatile var fetch: (String, Int) -> String? = EspnHttp::get
    @Volatile var clock: () -> Long = System::currentTimeMillis

    private val cache = BoundedCache<String, Any>(maxCount = 60, maxBytes = 3L * 1024 * 1024)
    private val backoff = ConcurrentHashMap<String, Backoff>()
    /**
     * Review S1: the league page loads its sections in parallel and some share a URL (F1 standings and leaders, NFL games
     * and season). A second load of a URL in flight waits for the first (one lock per URL stripe, bounded), then reads
     * what it fetched, instead of coming back empty ("Couldn't load" on the first open).
     */
    private val locks = Array(32) { Any() }
    /** The last bodies fetched, for a minute: a waiter with another parse of the same URL reuses it (no second call). */
    private val bodies = BoundedCache<String, String>(maxCount = 6, maxBytes = 6L * 1024 * 1024)
    private const val BODY_MS = 60_000L
    @Volatile var calls = 0; private set

    /**
     * [key] -> the parsed value of [url], fresh for [maxAgeMs]. [weigh] estimates the kept bytes. Null when nothing was
     * ever fetched and the fetch fails (or is backing off, or the app is in the background).
     */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> get(key: String, url: String, maxAgeMs: Long, weigh: (T) -> Long, parse: (String) -> T?): Loaded<T>? {
        fun kept() = cache.get(key)?.let { (v, at) -> v as Loaded<T> to at }
        kept()?.let { if (clock() - it.second < maxAgeMs) return it.first }
        synchronized(locks[(url.hashCode() and 0x7fffffff) % locks.size]) {
            val k = kept()
            val now = clock()
            if (k != null && now - k.second < maxAgeMs) return k.first // a load that finished while this one waited
            val b = backoff.getOrPut(url) { Backoff() }
            val body = bodies.get(url)?.takeIf { now - it.second < BODY_MS }?.first ?: run {
                if (!GameData.foreground || !b.ready(now)) return k?.first?.copy(failed = k.first.failed || !b.ready(now))
                calls++
                fetch(url, CAP)?.also { bodies.put(url, it, 2L * it.length, now) }
            }
            val parsed = body?.let { runCatching { parse(it) }.getOrNull() }
            if (parsed == null) {
                b.failed(now)
                // Keep the old copy's time, so a refresh tried again soon after (backoff permitting) isn't "fresh".
                return k?.first?.copy(failed = true)
            }
            b.ok()
            val l = Loaded(parsed, now)
            cache.put(key, l, weigh(parsed).coerceAtLeast(64), now)
            return l
        }
    }

    private fun weighFixtures(l: List<Fixture>) = 200L + l.size * 400L

    /** A team's schedule. With nothing left in the regular season it asks for the postseason (bowls, playoffs). */
    fun teamSchedule(team: HouseTeam): Loaded<List<Fixture>>? {
        val base = "https://site.api.espn.com/apis/site/v2/sports/${team.path}/teams/${team.scheduleId}/schedule"
        val mine = { t: SideTeam -> ComingUp.isTeam(t, team) }
        val reg = get("ts:${team.cardKey}", base, SCHEDULE_MS, ::weighFixtures) { SchedJson.fixtures(team.path, it, mine) } ?: return null
        val now = clock()
        // Review N8: every league (playoffs for NBA, NHL and MLB too), not only football's bowls and playoffs.
        if (reg.value.any { it.startMs > now }) return reg
        val post = get("tsp:${team.cardKey}", "$base?seasontype=3", SCHEDULE_MS, ::weighFixtures) { SchedJson.fixtures(team.path, it, mine) }
        return if (post == null) reg else Loaded(reg.value + post.value, minOf(reg.atMs, post.atMs), reg.failed || post.failed)
    }

    /** Whether each league is in season (its default scoreboard, or F1's year), six hours. */
    fun season(l: SportLeague): Loaded<Season>? {
        if (l == SportLeague.F1) {
            val w = f1Weekends() ?: return null
            return Loaded(F1Parse.season(w.value, clock()), w.atMs, w.failed)
        }
        return get("season:${l.key}", "https://site.api.espn.com/apis/site/v2/sports/${l.path}/scoreboard", TABLE_MS, { 200L }) { SeasonParse.fromScoreboard(it, clock()) }
    }

    /** This year's and next year's F1 calendars (the year's last race done: next year's first). */
    fun f1Weekends(): Loaded<List<F1Weekend>>? {
        val parts = LeagueSchedule.urls(SportLeague.F1, clock()).mapNotNull { u ->
            get("f1:$u", u, TABLE_MS, { 300L + it.size * 600L }) { F1Parse.weekends(it) }
        }
        if (parts.isEmpty()) return null
        return Loaded(parts.flatMap { it.value }.distinctBy { it.name + it.startMs }.sortedBy { it.startMs }, parts.minOf { it.atMs }, parts.any { it.failed })
    }

    /** The league page's games: this week's slate or the next 7 days, merged from each URL. */
    fun leagueGames(l: SportLeague): Loaded<List<Fixture>>? {
        val parts = LeagueSchedule.urls(l, clock()).mapNotNull { u -> get("lg:$u", u, SCHEDULE_MS, ::weighFixtures) { SchedJson.fixtures(l.path, it) } }
        if (parts.isEmpty()) return null
        return Loaded(parts.flatMap { it.value }, parts.minOf { it.atMs }, parts.any { it.failed })
    }

    /** The league's games around [atMs]: only that day's URL (the week's slate for football). Null when it couldn't be read. */
    fun leagueGamesOn(l: SportLeague, atMs: Long): List<Fixture>? {
        val day = LeagueSchedule.days(atMs).first()
        val u = LeagueSchedule.urls(l, clock()).let { all -> all.firstOrNull { "dates=$day" in it } ?: all.first() }
        return get("lg:$u", u, SCHEDULE_MS, ::weighFixtures) { SchedJson.fixtures(l.path, it) }?.value
    }

    fun standings(l: SportLeague): Loaded<List<StandGroup>>? {
        val url = StandingsParse.url(l) ?: return null
        return get("st:${l.key}", url, TABLE_MS, { g -> 200L + g.sumOf { it.rows.size } * 300L }) { StandingsParse.parse(l, it) }
    }

    fun leaders(l: SportLeague): Loaded<Pair<List<LeaderCat>, String?>>? {
        if (l == SportLeague.F1) return standings(l)?.let { Loaded(LeadersParse.fromF1(it.value) to null, it.atMs, it.failed) }
        val url = LeadersParse.url(l) ?: return null
        return get("ld:${l.key}", url, TABLE_MS, { p -> 200L + p.first.sumOf { it.leaders.size } * 600L }) { t -> LeadersParse.parse(l, t)?.let { it to LeadersParse.seasonName(t) } }
    }

    /**
     * 1.41: one football game's page: ESPN's summary for the event (the Game Companion's call). A live game is looked
     * at again after [LIVE_MS] (the shared body copy holds a minute, so about the sports minute tick); a final one is
     * kept [SCHEDULE_MS]. Null for a league the summary isn't read for.
     */
    const val LIVE_MS = 30_000L
    fun gameDetail(f: Fixture, live: Boolean): Loaded<GameDetail>? {
        val lg = LiveLink.league(f.path) ?: return null
        val url = EspnScores.summaryUrl(lg, f.id) ?: return null
        return get("gd:${f.key}", url, if (live) LIVE_MS else SCHEDULE_MS, { it.weight }) { GameDetailParse.parse(it, clock()) }
    }

    /** Tests. */
    fun reset() {
        cache.clearAll(); bodies.clearAll(); backoff.clear(); calls = 0
        fetch = EspnHttp::get; clock = System::currentTimeMillis
    }
    internal fun cacheSize() = cache.size()
}
