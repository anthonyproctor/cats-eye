package me.proctor.shieldplayer

import me.proctor.shieldplayer.sync.Json
import me.proctor.shieldplayer.sync.RecordStore

/**
 * Home that learns but stays familiar.
 *
 * - Featured and Continue Watching are always rows 1 and 2; tabs, search and the profile never move.
 * - Up to [MAX_LEARNED] learned rows sit in the middle: genre rows earned from finished watches, "Because you
 *   watched X" from finished titles, a movie-first mix when the profile mostly finishes movies, and permission for
 *   Your Teams to appear on game days (only for profiles that have watched team games).
 * - Learning only changes Home at app open, at most once per profile per [CHANGE_GAP_DAYS] days, and only after a
 *   signal has held for [HOLD_DAYS] days. Pinned rows never move or disappear.
 * - Everything is computed on this device from the profile's synced history. No outside services.
 */
object HomeLearning {
    const val DAY = 86_400_000L
    const val WINDOW_DAYS = 30
    const val HOLD_DAYS = 7
    const val CHANGE_GAP_DAYS = 7
    const val GENRE_MIN = 3
    const val MAX_LEARNED = 4
    const val TEAM_HISTORY_DAYS = 90

    /** A finished watch: a movie or episode past 95%, or a live team game watched for 10+ minutes. */
    data class Finished(val kind: Char, val key: String, val title: String, val genre: String?, val team: Boolean, val at: Long)

    /** A learned row: [id] like "genre:crime:s", "because", "mix:movies", "teams". [param] is what it's about. */
    data class Learned(val id: String, val param: String?, val why: String, val since: Long)

    data class State(
        val rows: List<Learned> = emptyList(),
        val candidates: Map<String, Long> = emptyMap(),   // signal id -> first seen (held while present at each open)
        val lost: Map<String, Long> = emptyMap(),         // learned id -> first open where its signal was gone
        val lastChange: Long = 0,
        val teamsAllowed: Boolean = false,
    ) {
        fun toJson() = Json.obj(
            "rows" to rows.map { mapOf("id" to it.id, "param" to it.param, "why" to it.why, "since" to it.since) },
            "cand" to candidates, "lost" to lost, "last" to lastChange, "teams" to teamsAllowed,
        )

        companion object {
            fun parse(json: String?): State {
                val m = Json.parseObj(json) ?: return State()
                fun longs(k: String) = (m[k] as? Map<*, *>)?.entries?.mapNotNull { (a, b) -> (a as? String)?.let { it to ((b as? Number)?.toLong() ?: 0L) } }?.toMap().orEmpty()
                val rows = (m["rows"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.mapNotNull { r ->
                    Learned(Json.s(r, "id") ?: return@mapNotNull null, Json.s(r, "param"), Json.s(r, "why") ?: "", Json.l(r, "since") ?: 0)
                }.orEmpty()
                return State(rows, longs("cand"), longs("lost"), Json.l(m, "last") ?: 0, m["teams"] as? Boolean ?: false)
            }
        }
    }

    /** One signal: what row it would make and why. */
    data class Signal(val id: String, val param: String?, val why: String)

    private fun plural(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "$n $many"

    /** The signals present now, from finished watches in the last [WINDOW_DAYS] days. Pure. */
    fun signals(history: List<Finished>, now: Long): List<Signal> {
        val recent = history.filter { now - it.at in 0..WINDOW_DAYS * DAY && !it.team }
        val out = ArrayList<Signal>()
        // Genre rows: 3+ finished titles of a genre (counted per title, not per episode).
        for (kind in listOf('s', 'm')) {
            val titles = recent.filter { it.kind == kind && !it.genre.isNullOrBlank() }.groupBy { it.title }
            val byGenre = HashMap<String, Int>()
            for ((_, w) in titles) w.first().genre!!.split(',', '/', '&').map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { g -> byGenre[g] = (byGenre[g] ?: 0) + 1 }
            for ((g, n) in byGenre.entries.sortedByDescending { it.value }) if (n >= GENRE_MIN) {
                val what = if (kind == 's') "show" to "shows" else "movie" to "movies"
                out += Signal("genre:${g.lowercase()}:$kind", g, "Because you've watched ${plural(n, "${g.lowercase()} ${what.first}", "${g.lowercase()} ${what.second}")} this month")
            }
        }
        // Because you watched: the title finished most in the window (shows count episodes), newest breaks ties.
        recent.groupBy { it.title }.maxWithOrNull(compareBy({ it.value.size }, { it.value.maxOf { w -> w.at } }))?.let { (t, w) ->
            out += Signal("because", t, if (w.first().kind == 's') "Because you finished ${plural(w.size, "episode", "episodes")} of $t" else "Because you finished $t")
        }
        // Mix: mostly movies (60%+ of 5+ finished titles) puts movie rows ahead of show rows.
        val shows = recent.filter { it.kind == 's' }.map { it.title }.distinct().size
        val movies = recent.filter { it.kind == 'm' }.map { it.title }.distinct().size
        if (shows + movies >= 5 && movies * 10 >= (shows + movies) * 6) out += Signal("mix:movies", null, "You've finished more movies than shows lately")
        return out
    }

    /** Has this profile watched team games? Then Your Teams may appear on game days. */
    fun hasTeamHistory(history: List<Finished>, now: Long) = history.any { it.team && now - it.at in 0..TEAM_HISTORY_DAYS * DAY }

    /**
     * Called once per app open. Updates the candidates and applies at most one structural change, only when the
     * last change is [CHANGE_GAP_DAYS] days old. Pinned rows are never removed.
     */
    fun update(state: State, history: List<Finished>, now: Long, pinned: Set<String>): State {
        val sigs = signals(history, now).associateBy { it.id }
        val cand = sigs.keys.associateWith { state.candidates[it] ?: now }
        val learnedIds = state.rows.map { it.id }.toSet()
        val lost = learnedIds.filter { it !in sigs }.associateWith { state.lost[it] ?: now }
        // The clock went backwards (a TV with a bad clock, or a reset): nothing changes until time catches up,
        // and the gap can't be skipped by a clock that jumps ahead later.
        if (now < state.lastChange) return state.copy(candidates = cand.mapValues { minOf(it.value, now) })
        val gapOpen = now - state.lastChange >= CHANGE_GAP_DAYS * DAY
        // Content refresh that isn't a structural change: a genre row's "why" text. "Because You Watched" names a
        // title, so changing that title counts as a change and waits for the weekly gate like any other.
        var rows = state.rows.map { r -> sigs[r.id]?.let { s -> if (r.id == "because" && s.param != r.param && !gapOpen) r else r.copy(param = s.param, why = s.why) } ?: r }
        var last = state.lastChange
        if (rows.any { r -> state.rows.any { it.id == r.id && it.param != r.param && r.id == "because" } }) last = now
        if (gapOpen && last == state.lastChange) {
            val drop = rows.firstOrNull { it.id !in pinned && (lost[it.id]?.let { since -> now - since >= HOLD_DAYS * DAY } ?: false) }
            val add = cand.entries.filter { (id, since) -> id !in learnedIds && now - since >= HOLD_DAYS * DAY }
                .sortedBy { it.value }.firstOrNull()?.let { sigs[it.key] }
            when {
                drop != null -> { rows = rows - drop; last = now }
                add != null && rows.size < MAX_LEARNED -> { rows = rows + Learned(add.id, add.param, add.why, now); last = now }
            }
        }
        val keptLost = lost.filterKeys { id -> rows.any { it.id == id } }
        return State(rows, cand, keptLost, last, hasTeamHistory(history, now))
    }

    /** Where learned rows go: after My Shows (or wherever "learned" sits in a custom order). */
    fun withLearned(order: List<String>, learned: List<String>, moviesFirst: Boolean): List<String> {
        val base = order.toMutableList()
        if (moviesFirst) {
            val s = base.indexOf("my_shows"); val m = base.indexOf("my_movies")
            if (s >= 0 && m > s) { base.removeAt(m); base.add(s, "my_movies") }
            val rs = base.indexOf("recent_shows"); val rm = base.indexOf("recent_movies")
            if (rs >= 0 && rm > rs) { base.removeAt(rm); base.add(rs, "recent_movies") }
        }
        val at = base.indexOf("my_shows").let { if (it >= 0) it + 1 else (base.indexOf("continue") + 1).coerceAtLeast(0) }
        val rows = learned.filter { it !in base && it != "mix:movies" && it != "teams" }
        base.addAll(at.coerceAtMost(base.size), rows)
        return base
    }

    /** Pinned rows keep the position they had when pinned. Pure. */
    fun applyPins(planned: List<String>, pins: Map<String, Int>, available: Set<String>): List<String> {
        val pinnedHere = pins.filterKeys { it in available }
        val rest = planned.filter { it !in pinnedHere }.toMutableList()
        for ((id, pos) in pinnedHere.entries.sortedBy { it.value }) rest.add(pos.coerceIn(0, rest.size), id)
        return rest
    }
}

/** The per-profile learned Home and pins, in the synced records ("p/<pid>/home/..."). */
class HomeLearningStore(private val store: RecordStore, private val profileId: String) {
    private fun k(s: String) = "p/$profileId/home/$s"

    fun state() = HomeLearning.State.parse(store.get(k("learned"))?.value)
    fun saveState(s: HomeLearning.State) = store.put(k("learned"), s.toJson())

    fun pins(): Map<String, Int> = (Json.parseObj(store.get(k("pins"))?.value)?.get("pins") as? Map<*, *>)?.entries
        ?.mapNotNull { (a, b) -> (a as? String)?.let { it to ((b as? Number)?.toInt() ?: 0) } }?.toMap().orEmpty()
    fun pin(id: String, position: Int) = store.put(k("pins"), Json.obj("pins" to pins() + (id to position)))
    fun unpin(id: String) = store.put(k("pins"), Json.obj("pins" to pins() - id))

    /** Settings > Home > Reset Home. */
    fun reset(keepPins: Boolean) { store.delete(k("learned")); if (!keepPins) store.delete(k("pins")) }

    // ---- finished-watch history (kept 90 days)
    fun recordFinished(f: HomeLearning.Finished) = store.put(k("hist/") + f.kind + ":" + f.key,
        Json.obj("title" to f.title, "genre" to f.genre, "team" to f.team, "at" to f.at))

    fun history(now: Long = System.currentTimeMillis()): List<HomeLearning.Finished> = store.live(k("hist/")).mapNotNull { r ->
        val m = Json.parseObj(r.value) ?: return@mapNotNull null
        val id = r.key.removePrefix(k("hist/"))
        HomeLearning.Finished(id.first(), id.substringAfter(':'), Json.s(m, "title") ?: return@mapNotNull null, Json.s(m, "genre"),
            m["team"] as? Boolean ?: false, Json.l(m, "at") ?: r.ts)
    }.filter { now - it.at <= HomeLearning.TEAM_HISTORY_DAYS * HomeLearning.DAY }
}
