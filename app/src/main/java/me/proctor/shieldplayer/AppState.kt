package me.proctor.shieldplayer

import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import me.proctor.shieldplayer.sync.Perf
import me.proctor.shieldplayer.sync.Json
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.guide.GuideRepository
import me.proctor.shieldplayer.ui.ThemeId
import me.proctor.shieldplayer.ui.Themes

// ---------------------------------------------------------------- browse model

/** One thing on a browse row. */
sealed interface Tile {
    val key: String

    data class Live(val channel: Channel) : Tile {
        override val key get() = "l:${channel.streamId}"
    }

    data class Film(val movie: Movie, val resume: ResumePoint? = null) : Tile {
        override val key get() = "m:${movie.id}"
    }

    data class Series(val show: Show, val resume: ResumePoint? = null) : Tile {
        override val key get() = "s:${show.id}"
    }
}

enum class RowStyle { LIVE, POSTER }

/** First-run load: what is happening and how far along. */
data class LoadProgress(val stage: String, val fraction: Float, val counts: String = "")

sealed interface SyncStatus {
    data object Idle : SyncStatus
    data object Updating : SyncStatus
    data class Updated(val atMs: Long) : SyncStatus
    data class Failed(val why: Friendly) : SyncStatus
}

fun countsLine(live: Int?, movies: Int?, series: Int?): String = listOfNotNull(
    live?.let { "%,d channels".format(it) }, movies?.let { "%,d movies".format(it) }, series?.let { "%,d series".format(it) },
).joinToString("  \u00B7  ")

fun LibraryData.titleCount() = live.sumOf { it.channels.size } + movies.size + shows.size

data class BrowseRow(val id: String, val title: String, val tiles: List<Tile>, val style: RowStyle, val why: String? = null, val rowKey: String? = null,
    /** 1.14: the provider section behind a category row ('l', 'm' or 's' plus its name), for Hide this section and New. */
    val section: Pair<Char, String>? = null, val isNew: Boolean = false)

enum class Tab(val label: String) { HOME("Home"), LIVE("Live"), MOVIES("Movies"), SHOWS("Shows"), SPORTS("Sports"), GUIDE("Guide") }

/** Remembered scroll and focus for one browse screen. */
class BrowseUi {
    val column = LazyListState()
    val rows = HashMap<String, LazyListState>()
    var focusKey: String? = null
}

/** What the VOD player plays. */
sealed interface VodItem {
    data class Film(val movie: Movie) : VodItem
    data class Ep(val show: Show, val episodes: List<Episode>, val index: Int) : VodItem
    /** Catch-up: a past (or current) programme on an archive channel, played with VOD controls. */
    data class Replay(val channel: Channel, val start: Long, val stop: Long, val title: String) : VodItem
}

sealed interface Screen {
    data object Loading : Screen
    data object Login : Screen
    data class Browse(val tab: Tab) : Screen
    data class Guide(val returnTo: Screen) : Screen
    data object Search : Screen
    data object Settings : Screen
    data class MovieDetail(val movie: Movie, val returnTo: Screen) : Screen
    data class ShowDetail(val show: Show, val returnTo: Screen) : Screen
    /** [tune] is new for every tune request, so a player already open follows a reminder's switch (M4). */
    data class Player(val title: String, val rowId: String, val channels: List<Channel>, val index: Int, val returnTo: Screen, val tune: Long = 0) : Screen {
        companion object { private val tunes = java.util.concurrent.atomic.AtomicLong(); fun nextTune() = tunes.incrementAndGet() }
    }
    data class VodPlayer(val item: VodItem, val startMs: Long, val returnTo: Screen) : Screen
    data class Multiview(val channels: List<Channel>, val tiles: Int, val returnTo: Screen) : Screen
    /** "Who's watching?" */
    data object Profiles : Screen
    /** Classic layout's Live TV: categories and channel lists. */
    data object ClassicLive : Screen
}

/** All app state in one place. UI scroll and focus positions live here too so they survive screen changes. */
class AppState(private val ctx: Context, private val scope: CoroutineScope) {
    var screen by mutableStateOf<Screen>(Screen.Loading)
    var themeId by mutableStateOf(Themes.parse(Prefs.theme(ctx)))
        private set
    var creds by mutableStateOf<Credentials?>(null)
        private set
    var account by mutableStateOf(AccountInfo(1))
        private set
    var library by mutableStateOf(LibraryData(emptyList(), emptyList(), emptyList(), emptyList(), emptyList()))
        private set
    var vodLoading by mutableStateOf(false)
        private set
    var favorites by mutableStateOf<List<String>>(emptyList())
        private set
    var recents by mutableStateOf<List<String>>(emptyList())
        private set
    var resume by mutableStateOf<List<ResumePoint>>(emptyList())
        private set
    /** My Movies and My Shows (ids in this catalog); and saved items this provider doesn't have. */
    var myMovies by mutableStateOf<List<String>>(emptyList())
        private set
    var myShows by mutableStateOf<List<String>>(emptyList())
        private set
    /** Followed shows with new episodes for this profile: show id -> count. */
    var newEpisodeCounts by mutableStateOf<Map<String, Int>>(emptyMap())
        private set
    private var newBannerShown = false
    /** For drawing progress and checkmarks on every card without touching storage. */
    var resumeByMovie: Map<String, ResumePoint> = emptyMap(); private set
    var resumeByShow: Map<String, ResumePoint> = emptyMap(); private set
    var watchedMovieIds: Set<String> = emptySet(); private set
    private var watcher: Job? = null
    private var missingMovies: List<me.proctor.shieldplayer.sync.ProfileLibrary.Missing> = emptyList()
    private var missingShows: List<me.proctor.shieldplayer.sync.ProfileLibrary.Missing> = emptyList()
    private var missingFavs: List<me.proctor.shieldplayer.sync.ProfileLibrary.Missing> = emptyList()

    val sync = me.proctor.shieldplayer.sync.SyncManager.get(ctx)
    var profiles by mutableStateOf<List<me.proctor.shieldplayer.sync.Profile>>(emptyList())
        private set
    var profile by mutableStateOf<me.proctor.shieldplayer.sync.Profile?>(null)
        private set
    /** The quick profile switcher overlay (top-bar avatar, Hold OK menu, Settings). */
    var profileSwitcher by mutableStateOf(false)
    /** The row jump list on browse screens (Left at the start of a row, the menu, or the side menu). */
    var rowJump by mutableStateOf(false)
    fun profileColor(p: me.proctor.shieldplayer.sync.Profile? = profile): Long = p?.colorOr(profiles.indexOfFirst { it.id == p.id }) ?: 0xFF7A8794
    /** "Robin's My Movies" once two or more people use the app. */
    fun owned(title: String) = profile?.takeIf { profiles.size > 1 }?.let { "${it.name}'s $title" } ?: title
    /** Who's watching on open: "always", "idle" (after [ASK_IDLE_HOURS] hours away), or "never" (use the last profile). */
    var askProfileOnOpen: String
        get() = ctx.getSharedPreferences("profiles", android.content.Context.MODE_PRIVATE).getString("ask", "always") ?: "always"
        set(v) { ctx.getSharedPreferences("profiles", android.content.Context.MODE_PRIVATE).edit().putString("ask", v).apply(); rowsVersion++ }
    fun markActive() = ctx.getSharedPreferences("profiles", android.content.Context.MODE_PRIVATE).edit().putLong("active", System.currentTimeMillis()).apply()
    private fun shouldAskProfile(): Boolean {
        if (profile?.pin?.isNotEmpty() == true) return true
        if (profiles.size < 2) return false
        val away = System.currentTimeMillis() - ctx.getSharedPreferences("profiles", android.content.Context.MODE_PRIVATE).getLong("active", 0)
        return when (askProfileOnOpen) { "never" -> false; "idle" -> away > ASK_IDLE_HOURS * 3_600_000L; else -> true }
    }
    /** Light mode (smaller images, simpler motion, multiview up to 2): automatic unless overridden in Settings. */
    // ---- sleep timer (player menu): minutes, or the end of the current episode
    var sleepAt by mutableStateOf<Long?>(null)
        private set
    var sleepAtEpisodeEnd by mutableStateOf(false)
        private set
    private var sleepJob: Job? = null

    fun setSleep(minutes: Int?) {
        sleepAtEpisodeEnd = false
        sleepAt = minutes?.let { System.currentTimeMillis() + it * 60_000L }
        sleepJob?.cancel()
        if (minutes == null) { showToast("Sleep timer off"); return }
        showToast("Sleeping in $minutes min")
        sleepJob = scope.launch {
            var warned = false
            while (true) {
                when (SleepTimer.state(sleepAt, System.currentTimeMillis())) {
                    "warning" -> if (!warned) { warned = true; showToast("Sleeping in 1 minute. Open the menu to cancel.") }
                    "sleep" -> { goToSleep(); return@launch }
                }
                delay(5_000)
            }
        }
    }

    fun sleepAtEnd() { sleepJob?.cancel(); sleepAt = null; sleepAtEpisodeEnd = true; showToast("Sleeping at the end of this episode") }

    /** Stops playback and goes back to Home (the TV's own sleep takes over from there). */
    fun goToSleep() {
        sleepAt = null; sleepAtEpisodeEnd = false
        if (screen is Screen.Player || screen is Screen.VodPlayer || screen is Screen.Multiview) screen = Screen.Browse(Tab.HOME)
        showToast("Sleep timer: playback stopped")
    }

    // ---- updates
    val updater = Updater(ctx)
    var updateAvailable by mutableStateOf<Updates.Release?>(null)
        private set
    fun checkUpdates(force: Boolean = false) {
        if (!force && !updater.dueForCheck()) return
        scope.launch { updateAvailable = withContext(Dispatchers.IO) { updater.check() }; if (updateAvailable != null) showToast("Update available: ${updateAvailable!!.version}") }
    }
    /** The last update attempt's result, shown under the Updates section (toasts are easy to miss). */
    var updateMessage by mutableStateOf<String?>(null)
    fun installUpdate() {
        val r = updateAvailable ?: return
        updateMessage = "Downloading ${r.version}\u2026"
        scope.launch { val m = withContext(Dispatchers.IO) { updater.downloadAndInstall(r) }; updateMessage = m; showToast(m) }
    }

    // ---- lineup trimming (per profile)
    var lineup by mutableStateOf(Lineup.NONE)
        private set
    fun applyLineup(r: Lineup.Rules) {
        lib?.let { l ->
            if (r.toJson() != lineup.toJson() || l.lineup() == null) l.setLineup(r.toJson())
            if (r.hideJson() != lineup.hideJson() || l.lineupHide() == null) l.setLineupHide(r.hideJson())
        }
        lineup = r; rebuildCaches(); rowsVersion++
    }
    fun allCategoryNames(): List<String> = (library.live.map { it.category.name } + library.movieCats.map { it.name } + library.showCats.map { it.name }).distinct()

    // ---- watched
    fun watchedCodes(show: Show) = lib?.watchedCodes(show).orEmpty()
    fun setWatched(show: Show, codes: Collection<String>, watched: Boolean) { lib?.setWatched(show, codes, watched); refreshLibrary(); rowsVersion++ }
    fun movieWatched(m: Movie) = lib?.movieWatched(m) == true
    fun setMovieWatched(m: Movie, w: Boolean) { lib?.setMovieWatched(m, w); refreshLibrary(); rowsVersion++ }

    // ---- report a problem: to the hub, or a one-time local download link (QR)
    var reportUrl by mutableStateOf<String?>(null)
        private set
    private var reportServer: me.proctor.shieldplayer.sync.MiniHttp? = null
    fun reportProblem(where: String) {
        val json = ProblemReport.build(ctx, this, where)
        scope.launch {
            if (withContext(Dispatchers.IO) { ProblemReport.sendToHub(this@AppState, json) }) showToast("Report sent to your hub. Thanks.")
            else ProblemReport.serveLocally(json) { srv, url -> reportServer?.stop(); reportServer = srv; reportUrl = url }
        }
    }
    fun closeReport() { reportServer?.stop(); reportServer = null; reportUrl = null }

    // ---- layouts, View options and the custom setup file (all per profile, synced)
    var layout by mutableStateOf(LayoutStyle.GLASS)
        private set
    var customConfig by mutableStateOf<CustomSetup.Config?>(null)
        private set
    private fun pkey(k: String) = "p/${sync.currentProfile}/$k"
    fun chooseLayout(l: LayoutStyle) { sync.store.put(pkey("cfg/layout"), Json.obj("layout" to l.name)); layout = l; browseUis.clear(); rowsVersion++ }
    fun viewOptions(screen: String): ViewOptions = ViewOptions.parse(sync.store.get(pkey("view/$screen"))?.value)
    fun setViewOptions(screen: String, v: ViewOptions) { sync.store.put(pkey("view/$screen"), v.toJson()); rowsVersion++ }
    private fun loadLayoutPrefs() {
        layout = LayoutStyle.parse(Json.s(sync.store.value(pkey("cfg/layout")), "layout"))
        customConfig = sync.store.get(pkey("home/config"))?.value?.let { CustomSetup.parse(it).config }
    }
    /** Imports a custom setup file for this profile. Returns the friendly errors (empty when all good). */
    fun importCustomSetup(text: String): List<String> {
        val r = CustomSetup.parse(text)
        val c = r.config ?: return r.errors
        if (CustomSetup.blocking(r.errors).isNotEmpty()) return r.errors
        sync.store.put(pkey("home/config"), CustomSetup.export(c))
        c.layout?.let { chooseLayout(it) }
        if (c.hiddenCategories.isNotEmpty()) applyLineup(lineup.copy(hiddenCategories = lineup.hiddenCategories + c.hiddenCategories.map(Lineup::key)))
        customConfig = c; rowsVersion++
        return r.errors
    }
    fun exportCustomSetup(): String = CustomSetup.export(customConfig ?: CustomSetup.Config(layout, HomePlan.DEFAULT_ORDER.map { CustomSetup.Row(it, true) }, emptyList(), emptyList(), null, null, null))
    /** Settings: hide or move a Home row. */
    fun setHomeRows(rows: List<CustomSetup.Row>) {
        val c = (customConfig ?: CustomSetup.Config(null, emptyList(), emptyList(), emptyList(), null, null, null)).copy(rows = rows)
        sync.store.put(pkey("home/config"), CustomSetup.export(c)); customConfig = c; rowsVersion++
    }

    /** Teams whose game is on now: channel -> programme title, live first. */
    // ---- learned Home (HomeLearning): updated once per profile per app open, never while browsing
    private fun learning() = sync.currentProfile?.let { HomeLearningStore(sync.store, it) }
    var learned by mutableStateOf(HomeLearning.State())
        private set
    var homePins by mutableStateOf<Map<String, Int>>(emptyMap())
        private set
    private val learnedThisLaunch = HashSet<String>()
    private fun loadLearned() {
        val ls = learning() ?: return
        val pid = sync.currentProfile ?: return
        if (BuildConfig.DEBUG) DemoMode.seedLearning(ctx, sync.store, pid)
        homePins = ls.pins()
        learned = if (learnedThisLaunch.add(pid)) HomeLearning.update(ls.state(), ls.history(), System.currentTimeMillis(), homePins.keys).also { ls.saveState(it) }
            else ls.state()
    }
    fun pinRow(id: String, position: Int) { learning()?.pin(id, position); homePins = learning()?.pins().orEmpty(); rowsVersion++ }
    fun unpinRow(id: String) { learning()?.unpin(id); homePins = learning()?.pins().orEmpty(); rowsVersion++ }
    fun resetHome(keepPins: Boolean) { learning()?.reset(keepPins); learned = HomeLearning.State(); homePins = learning()?.pins().orEmpty(); rowsVersion++; showToast("Home reset") }
    /** Category names like "ACTION MOVIES" or "EN | Crime" as a genre. */
    private fun genreOf(category: String): String? = category.substringAfterLast('|').replace(Regex("(?i)\\b(movies?|films?|vod|4k|hd|new)\\b"), "").trim()
        .lowercase().replaceFirstChar { it.uppercase() }.takeIf { it.length in 3..24 }
    fun noteLiveWatch(c: Channel) {
        val title = guide.nowNext(c, System.currentTimeMillis() / 1000)?.now?.title ?: return
        val teams = me.proctor.shieldplayer.sync.Teams.selected(sync.store).map { k -> TeamMatch.words(k, me.proctor.shieldplayer.sync.Teams.ALL[k]) }
        if (teams.any { TeamMatch.mentions(title, it) }) learning()?.recordFinished(HomeLearning.Finished('l', c.streamId + "@" + System.currentTimeMillis() / HomeLearning.DAY, title, null, true, System.currentTimeMillis()))
    }

    /** Your Teams' game cards: channel -> the team key whose game it is (for ESPN logos and records). */
    var gameTeams: Map<String, String> = emptyMap(); private set

    /** Team games on now ([soonSec] = 0) or starting within [soonSec]: channel -> programme title, live first. */
    fun teamGames(soonSec: Long = 0): List<Pair<Channel, String>> {
        val now = System.currentTimeMillis() / 1000
        val teams = me.proctor.shieldplayer.sync.Teams.selected(sync.store).map { k -> k to TeamMatch.words(k, me.proctor.shieldplayer.sync.Teams.ALL[k]) }
        val live = ArrayList<Pair<Channel, String>>(); val soon = ArrayList<Pair<Channel, String>>()
        val keys = HashMap<String, String>()
        for (g in visibleLive) for (c in g.channels) {
            val nn = guide.nowNext(c, now) ?: continue
            val on = nn.now?.title
            val next = nn.next?.takeIf { soonSec > 0 && it.start - now in 0..soonSec }?.title
            teams.firstOrNull { on != null && TeamMatch.mentions(on, it.second) }?.let { (k, _) -> live += c to on!!; keys.putIfAbsent(c.streamId, k) }
                ?: teams.firstOrNull { next != null && TeamMatch.mentions(next, it.second) }?.let { (k, _) -> soon += c to next!!; keys.putIfAbsent(c.streamId, k) }
        }
        gameTeams = keys
        return (live + soon).distinctBy { it.first.streamId }.take(20)
    }
    fun teamsLiveNow() = teamGames(0)

    /**
     * The default Home: TV shows first, movies second, sports only when relevant. Your Teams appears only when one
     * of the teams is live or starts within an hour, and never above Continue Watching. No league rows on Home.
     */
    private fun homeRows(): List<BrowseRow> {
        val rows = LinkedHashMap<String, BrowseRow>()
        val live = teamGames(0)
        val soonOrLive = teamGames(3600)
        val cw = continueTiles(null)
        val showNext = cw.firstOrNull { it is Tile.Series }
        val newEps = newEpisodeTiles()
        val topNew = newestMovies.filter { (it.rating ?: 0.0) >= 7.0 }.maxByOrNull { it.rating ?: 0.0 } ?: newestMovies.firstOrNull()
        val featured: Tile? = when (HomePlan.featured(live.isNotEmpty() && learned.teamsAllowed, showNext != null, newEps.isNotEmpty(), topNew != null)) {
            HomePlan.Featured.GAME -> Tile.Live(live.first().first)
            HomePlan.Featured.NEXT_EPISODE -> showNext
            HomePlan.Featured.NEW_EPISODE -> newEps.first()
            HomePlan.Featured.NEW_MOVIE -> topNew?.let { Tile.Film(it, resumeByMovie[it.id]) }
            HomePlan.Featured.NONE -> null
        }
        featured?.let { rows["featured"] = BrowseRow("home:featured", "Featured", listOf(it), RowStyle.POSTER) }
        if (cw.isNotEmpty()) rows["continue"] = BrowseRow(CONTINUE, owned("Continue Watching"), cw, RowStyle.POSTER)
        // Your Teams only for profiles that have watched team games before.
        if (soonOrLive.isNotEmpty() && learned.teamsAllowed) rows["teams"] = liveRow("home:teams", if (live.isNotEmpty()) "Your Teams \u00B7 Live now" else "Your Teams \u00B7 Starting soon", soonOrLive.map { it.first })
        // 1.14 Sports Now on Home: only when this profile turned it on in Settings (off by default).
        if (sportsOnHome) {
            refreshSportsForHome()
            val sn = lastSportsNow.filter { it.channel.streamId in visibleChannelIds }
            if (sn.isNotEmpty()) rows["sports_now"] = liveRow("home:sports", "Sports Now", sn.map { it.channel })
        }
        if (newEps.isNotEmpty()) rows["new_episodes"] = BrowseRow(NEW_EPISODES, "New Episodes", newEps, RowStyle.POSTER)
        myListTiles('s').takeIf { it.isNotEmpty() }?.let { rows["my_shows"] = BrowseRow(MY_SHOWS, owned("My Shows"), it, RowStyle.POSTER) }
        // Learned rows (finished watches only): Because You Watched, and genre rows earned this month.
        val allShows = showsByCat.values.flatten(); val allMovies = moviesByCat.values.flatten()
        for (l in learned.rows) when {
            l.id == "because" -> {
                val t = l.param ?: continue
                val sh = allShows.firstOrNull { it.title == t }; val mv = allMovies.firstOrNull { it.title == t }
                val tiles: List<Tile> = when {
                    sh != null -> { val g = sh.genre?.split(',', '/')?.firstOrNull()?.trim()
                        allShows.filter { it.id != sh.id && (it.categoryId == sh.categoryId || (g != null && it.genre?.contains(g, true) == true)) }.sortedByDescending { it.rating ?: 0.0 }.take(20).map { Tile.Series(it) } }
                    mv != null -> moviesByCat[mv.categoryId].orEmpty().filter { it.id != mv.id }.sortedByDescending { it.rating ?: 0.0 }.take(20).map { Tile.Film(it, resumeByMovie[it.id]) }
                    else -> emptyList()
                }
                if (tiles.isNotEmpty()) rows["because"] = BrowseRow("home:because", "Because You Watched $t", tiles, RowStyle.POSTER, why = l.why, rowKey = "because")
            }
            l.id.startsWith("genre:") -> {
                val g = l.param ?: continue
                val shows = l.id.endsWith(":s")
                val tiles: List<Tile> = if (shows) allShows.filter { it.genre?.contains(g, true) == true }.sortedByDescending { it.rating ?: 0.0 }.take(20).map { Tile.Series(it) }
                    else allMovies.filter { categoryName(it.categoryId)?.contains(g, true) == true }.sortedByDescending { it.rating ?: 0.0 }.take(20).map { Tile.Film(it, resumeByMovie[it.id]) }
                if (tiles.isNotEmpty()) rows[l.id] = BrowseRow("home:${l.id}", "$g ${if (shows) "Shows" else "Movies"}", tiles, RowStyle.POSTER, why = l.why, rowKey = l.id)
            }
        }
        myListTiles('m').takeIf { it.isNotEmpty() }?.let { rows["my_movies"] = BrowseRow(MY_MOVIES, owned("My Movies"), it, RowStyle.POSTER) }
        if (newestShows.isNotEmpty()) rows["recent_shows"] = BrowseRow("shows:new", "Recently Updated Shows", newestShows.map { Tile.Series(it) }, RowStyle.POSTER)
        if (newestMovies.isNotEmpty()) rows["recent_movies"] = BrowseRow("movies:new", "Recently Added Movies", newestMovies.map { Tile.Film(it, resumeByMovie[it.id]) }, RowStyle.POSTER)
        val topShows = showsByCat.values.flatten().filter { it.rating != null }.sortedByDescending { it.rating }.take(10).map { Tile.Series(it) }
        val topMovies = moviesByCat.values.flatten().filter { it.rating != null }.sortedByDescending { it.rating }.take(10).map { m -> Tile.Film(m, resumeByMovie[m.id]) }
        (topShows + topMovies).takeIf { it.isNotEmpty() }?.let { rows["top_rated"] = BrowseRow("home:top", "Top Rated", it, RowStyle.POSTER) }
        val genres = showsByCat.values.flatten().mapNotNull { it.genre?.split(',', '/')?.firstOrNull()?.trim()?.takeIf { g -> g.isNotEmpty() } }.distinct()
        HomePlan.genreOfTheDay(genres, java.time.LocalDate.now().toEpochDay())?.let { g ->
            showsByCat.values.flatten().filter { it.genre?.contains(g, true) == true }.take(20).takeIf { it.isNotEmpty() }
                ?.let { rows["genre"] = BrowseRow("home:genre", "$g Shows", it.map { s -> Tile.Series(s) }, RowStyle.POSTER) }
        }
        (favoriteEntries().mapNotNull { liveById[it] }.filter { it.streamId in visibleChannelIds } + missingFavoriteChannels()).takeIf { it.isNotEmpty() }?.let { rows["favorites"] = liveRow(FAVORITES, "Favorite Channels", it) }
        // Custom rows from the setup file, e.g. channels matching "Avs|Nuggets".
        val cfg = customConfig
        cfg?.customRows?.forEach { cr ->
            val re = runCatching { Regex(cr.match, RegexOption.IGNORE_CASE) }.getOrNull() ?: return@forEach
            val tiles: List<Tile> = when (cr.type) {
                "movies" -> moviesByCat.values.flatten().filter { re.containsMatchIn(it.title) }.take(40).map { Tile.Film(it, resumeByMovie[it.id]) }
                "shows" -> showsByCat.values.flatten().filter { re.containsMatchIn(it.title) }.take(40).map { Tile.Series(it) }
                else -> visibleLive.flatMap { it.channels }.filter { re.containsMatchIn(it.name) }.distinctBy { it.streamId }.take(40).map { Tile.Live(it) }
            }
            if (tiles.isNotEmpty()) rows[cr.id] = BrowseRow("home:${cr.id}", cr.title, tiles, if (cr.type == "channels") RowStyle.LIVE else RowStyle.POSTER)
        }
        val baseOrder = cfg?.rows?.map { it.id }?.takeIf { it.isNotEmpty() } ?: HomePlan.DEFAULT_ORDER
        val order0 = HomeLearning.withLearned(baseOrder, learned.rows.map { it.id }, moviesFirst = learned.rows.any { it.id == "mix:movies" })
        // Sports Now sits right after Your Teams (or Continue Watching) when it's on.
        val order = if ("sports_now" !in rows) order0 else order0.toMutableList().apply {
            val at = indexOf("teams").takeIf { it >= 0 } ?: indexOf("continue")
            add(if (at >= 0) at + 1 else 0, "sports_now")
        }
        val hidden = cfg?.rows?.filter { !it.visible }?.map { it.id }?.toSet().orEmpty()
        val custom = cfg?.customRows?.map { it.id }.orEmpty() + learned.rows.map { it.id } + listOfNotNull("sports_now".takeIf { it in rows })
        val planned = HomePlan.plan(rows.keys, order, hidden - homePins.keys, custom)
        // Pinned rows keep their place (and stay even past the row limit); Featured and Continue stay 1 and 2.
        val pinned = HomeLearning.applyPins(planned + homePins.keys.filter { it in rows && it !in planned }, homePins, rows.keys)
        val skeleton = listOf("featured", "continue").filter { it in pinned }
        return (skeleton + pinned.filter { it !in skeleton }).mapNotNull { id -> rows[id]?.let { if (it.rowKey == null) it.copy(rowKey = id) else it } }
    }

    var light by mutableStateOf(Perf.isLight(ctx))
        private set
    fun setPerformance(choice: String) { Prefs.setPerformance(ctx, choice); light = Perf.isLight(ctx); Images.light = light }
    /** The live channel watched before the current one (for "previous channel"). */
    var lastLive: Channel? = null
    var showAdult by mutableStateOf(Prefs.showAdult(ctx))
        private set
    var loginBusy by mutableStateOf(false)
        private set
    var loginError by mutableStateOf<Pair<Friendly, String?>?>(null)
        private set
    /** Details sent from the phone sign-in page; shown in the TV's fields if the sign-in fails. Memory only. */
    var phoneFill by mutableStateOf<PhoneLink.Form?>(null)
        private set
    private var phonePending: java.util.concurrent.CompletableFuture<String?>? = null

    /** Called from the phone server thread. Completes with null when signed in, or a short reason. */
    fun signInFromPhone(f: PhoneLink.Form): java.util.concurrent.CompletableFuture<String?> {
        val fut = java.util.concurrent.CompletableFuture<String?>()
        scope.launch(Dispatchers.Main) {
            if (screen !is Screen.Login || loginBusy) { fut.complete("The TV is busy."); return@launch }
            phonePending?.complete("Replaced by a newer try.")
            phonePending = fut
            phoneFill = f
            signIn(f.server, f.username, f.password)
            if (!loginBusy) finishPhone(loginError?.first?.title) // rejected before any network call
        }
        return fut
    }

    private fun finishPhone(error: String?) {
        val p = phonePending ?: return
        phonePending = null
        p.complete(error?.let { it.trimEnd('.') + "." })
    }

    var loadProgress by mutableStateOf<LoadProgress?>(null)
        private set
    var syncStatus by mutableStateOf<SyncStatus>(SyncStatus.Idle)
        private set
    var startupInfo by mutableStateOf<String?>(null)
        private set
    var toast by mutableStateOf<String?>(null)
        private set
    /** Bumped when rows change in a way that should re-run focus restore. */
    var rowsVersion by mutableIntStateOf(0)
        private set

    val guide = GuideRepository(ctx, scope)

    // Remembered UI positions
    private val browseUis = HashMap<Tab, BrowseUi>()
    fun browseUi(tab: Tab) = browseUis.getOrPut(tab) { BrowseUi() }
    var searchQuery by mutableStateOf("")
    val searchUi = BrowseUi()
    var searchOpenKeyboard = true
    var guideFocusStreamId: String? = null

    /**
     * Long-press actions (the options menu) run AFTER the OK key-up has reached the card, so the card's own
     * long-press handling finishes cleanly and the key-up can't "click" the menu's first button.
     */
    private var afterOkUp: (() -> Unit)? = null
    private var afterOkJob: Job? = null

    fun runAfterOkUp(action: () -> Unit) {
        afterOkUp = action
        afterOkJob?.cancel()
        afterOkJob = scope.launch { delay(1200); takeAfterOkUp()?.invoke() } // remotes that never send the key-up
    }

    fun takeAfterOkUp(): (() -> Unit)? = afterOkUp.also { afterOkUp = null; afterOkJob?.cancel() }

    private var lib: me.proctor.shieldplayer.sync.ProfileLibrary? = null
    private var catalogView: me.proctor.shieldplayer.sync.CatalogView? = null
    private var accountKeyNow: String = ""

    init {
        Images.light = light
        sync.start()
        // A burst of synced changes rebuilds the library once, not once per change.
        @OptIn(kotlinx.coroutines.FlowPreview::class)
        scope.launch { sync.dataVersion.debounce(500L).collect { profiles = me.proctor.shieldplayer.sync.Profiles(sync.store).list(); rebuildLib(); refreshLibrary(); rowsVersion++ } }
    }
    private var liveById: Map<String, Channel> = emptyMap()
    private var movieById: Map<String, Movie> = emptyMap()
    private var showById: Map<String, Show> = emptyMap()
    private var toastJob: Job? = null

    val isDemo get() = creds?.let { DemoMode.isDemo(it.server) } == true

    // ---------------------------------------------------------------- session

    fun start() {
        val saved = Prefs.load(ctx) ?: run { screen = Screen.Login; return }
        scope.launch {
            // Instant start: open from the saved catalog, then refresh quietly in the background.
            val acct = LibraryStore.accountKey(saved.server, saved.username)
            val cached = withContext(Dispatchers.IO) { CatalogCache.read(catalogFile(acct)) }
            if (cached != null) {
                enterSession(saved, account, cached.first, fromSaved = true)
                markStartup(cached = true, titles = cached.first.titleCount())
                refreshInBackground(saved)
            } else {
                fullLoad(saved, fromSaved = true)
            }
        }
    }

    fun setTheme(id: ThemeId) {
        themeId = id
        Prefs.setTheme(ctx, id.name)
    }

    fun signIn(serverInput: String, user: String, pass: String) {
        if (DemoMode.isDemo(serverInput)) {
            fullLoad(DemoMode.credentials(serverInput, user), fromSaved = false)
            return
        }
        val server = try {
            Xtream.normalizeServer(serverInput)
        } catch (e: XtreamException) {
            loginError = Errors.friendly(e.kind) to e.detail
            return
        }
        if (user.isBlank() || pass.isEmpty()) {
            loginError = Friendly(ErrorKind.BAD_LOGIN, "Enter your username and password", "Both come from your provider.", "OK") to null
            return
        }
        fullLoad(Credentials(server, user.trim(), pass), fromSaved = false)
    }

    /** Re-runs the last sign-in (the Retry button on an error). */
    fun retrySignIn() {
        val c = Prefs.load(ctx) ?: lastAttempt ?: return
        fullLoad(c, fromSaved = false)
    }

    private var lastAttempt: Credentials? = null

    /** Login plus the whole catalog, reporting progress. Runs on an IO thread. */
    private fun loadAll(c: Credentials, progress: (LoadProgress) -> Unit): Pair<AccountInfo, LibraryData> {
        if (DemoMode.isDemo(c.server)) {
            DemoMode.simulatedLoginError(c.username)?.let { (k, status) -> throw XtreamException(Errors.friendly(k, status).title, status?.let { "status=$it" } ?: "demo", k) }
            return DemoMode.account to DemoMode.loadWithProgress(ctx, c.server, progress)
        }
        val client = XtreamClient(c)
        progress(LoadProgress("Signing in", 0.03f))
        val info = client.login()
        progress(LoadProgress("Loading live channels", 0.08f))
        val live = client.loadGroups()
        val nLive = live.sumOf { it.channels.size }
        progress(LoadProgress("Loading movies", 0.35f, countsLine(nLive, null, null)))
        val m = runCatching { client.loadMovies() }.getOrDefault(emptyList<Category>() to emptyList())
        progress(LoadProgress("Loading series", 0.70f, countsLine(nLive, m.second.size, null)))
        val sh = runCatching { client.loadShows() }.getOrDefault(emptyList<Category>() to emptyList())
        progress(LoadProgress("Saving for next time", 0.96f, countsLine(nLive, m.second.size, sh.second.size)))
        return info to LibraryData(live, m.first, m.second, sh.first, sh.second)
    }

    private fun fullLoad(c: Credentials, fromSaved: Boolean) {
        val loadT0 = android.os.SystemClock.elapsedRealtime()
        lastAttempt = c
        loginBusy = true
        loginError = null
        loadProgress = LoadProgress("Signing in", 0f)
        screen = Screen.Loading
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { loadAll(c) { p -> scope.launch { loadProgress = p } } }
            }
            loginBusy = false
            r.onSuccess { (info, lib) ->
                Prefs.save(ctx, c)
                info.timeZone?.let { Prefs.setServerTimeZone(ctx, it) }
                enterSession(c, info, lib, fromSaved)
                saveCatalog(c, lib)
                loadProgress = null
                phoneFill = null
                finishPhone(null)
                markStartup(cached = false, titles = lib.titleCount(), since = loadT0)
            }.onFailure { e ->
                val k = Errors.fromThrowable(e)
                loginError = Errors.friendly(k, (e as? XtreamException)?.detail?.substringAfter("status=", "")?.ifEmpty { null }) to
                    ((e as? XtreamException)?.detail ?: e.javaClass.simpleName)
                loadProgress = null
                screen = Screen.Login
                finishPhone(loginError?.first?.title ?: "Couldn't sign in")
            }
        }
    }

    private fun refreshInBackground(c: Credentials) {
        syncStatus = SyncStatus.Updating
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { loadAll(c) { } } }
            r.onSuccess { (info, lib) ->
                account = info
                catalogLoads++
                applyLibrary(lib)
                refreshLibrary()
                diffWhatsNew()
                saveCatalog(c, lib)
                syncStatus = SyncStatus.Updated(System.currentTimeMillis())
            }.onFailure { e ->
                syncStatus = SyncStatus.Failed(Errors.friendly(Errors.fromThrowable(e)))
            }
        }
    }

    private fun enterSession(c: Credentials, info: AccountInfo, lib: LibraryData, fromSaved: Boolean) {
        creds = c
        account = info
        catalogLoads++
        applyLibrary(lib)
        val acct = LibraryStore.accountKey(c.server, c.username)
        accountKeyNow = acct
        catalogView = me.proctor.shieldplayer.sync.CatalogView(lib.live.flatMap { it.channels }, lib.movies, lib.shows)
        val ps = me.proctor.shieldplayer.sync.Profiles(sync.store)
        // First run with profiles: everything this device had moves into the first profile.
        if (ps.list().isEmpty()) ps.add("Me")
        if (!sync.migrated(acct)) {
            val first = ps.list().first()
            val oldRes = ResumeStore(Prefs.library(ctx), acct).also { if (DemoMode.isDemo(c.server)) DemoMode.seedResume(it, lib) }
            me.proctor.shieldplayer.sync.ProfileLibrary(sync.store, first.id, catalogView!!, acct).migrateFrom(LibraryStore(Prefs.library(ctx), acct), oldRes)
            sync.markMigrated(acct)
        }
        profiles = ps.list()
        if (profiles.none { it.id == sync.currentProfile }) sync.currentProfile = profiles.first().id
        rebuildLib()
        refreshLibrary()
        diffWhatsNew()
        if (!fromSaved) browseUis.clear()
        startEpisodeWatcher(c)
        checkUpdates()
        // Pick on open when more than one person uses this TV (or the profile has a PIN).
        screen = if (shouldAskProfile()) Screen.Profiles
            else if (pendingSearch != null) { pendingSearch = null; Screen.Search } else Screen.Browse(Tab.HOME)
        if (screen !is Screen.Profiles && profiles.size > 1) profile?.let { showToast("Watching as ${it.name}") }
        if (fromSaved && screen is Screen.Browse && LivePrefs.openOnLast(ctx)) openLastChannel()
        guide.start(c, acct, lib.live)
    }

    private fun catalogFile(acct: String) = java.io.File(ctx.filesDir, "catalog/$acct.bin")

    private fun saveCatalog(c: Credentials, lib: LibraryData) {
        val f = catalogFile(LibraryStore.accountKey(c.server, c.username))
        scope.launch(Dispatchers.IO) { runCatching { CatalogCache.write(f, lib, System.currentTimeMillis()) } }
    }

    /** [since]: when this load began (a full load can start long after the app did, for example after signing in). */
    private fun markStartup(cached: Boolean, titles: Int, since: Long = android.os.Process.getStartElapsedRealtime()) {
        val ms = android.os.SystemClock.elapsedRealtime() - since
        startupInfo = (if (cached) "Opened from the saved catalog" else "Full load") + " in $ms ms ($titles titles)"
        if (BuildConfig.DEBUG) android.util.Log.i("ShieldPlayer", "startup cached=$cached ms=$ms titles=$titles")
    }

    /** The catalog as the provider sent it; [library] is this with the viewer's channel edits applied (1.12). */
    /** Duplicate feeds of one channel, shown as one entry (1.15). */
    val feeds = FeedsState(ctx)
    fun regroupFeeds() = applyLibrary(rawLibrary)
    private var rawLibrary = LibraryData(emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
    val rawLive: List<CategoryGroup> get() = rawLibrary.live
    /** The account key (last channel, and the 1.12 per-account channel edits before they moved to profiles). */
    fun channelEditsKey(): String? = creds?.let { LibraryStore.accountKey(it.server, it.username) }
    /** 1.14: channel edits (hide, rename, reorder, groups) are per profile on this TV. */
    private fun profileEditsKey(): String? {
        val acct = channelEditsKey() ?: return null
        val pid = sync.currentProfile ?: return null
        // Once per account: the old per-account edits are copied into every profile, then retired.
        // 1.16.2 (L1): edits copied now weren't in the lists built before, so they're applied again.
        if (acct !in editsMigrated && profiles.isNotEmpty()) { if (ChannelEditStore.migrateToProfiles(ctx, acct, profiles.map { it.id })) editsAppliedFor = null; editsMigrated += acct }
        return ChannelEditStore.key(acct, pid)
    }
    private val editsMigrated = HashSet<String>()
    private var editsAppliedFor: String? = null
    fun channelEdits(): ChannelEdits = profileEditsKey()?.let { ChannelEditStore.load(ctx, it) } ?: ChannelEdits()
    fun saveChannelEdits(e: ChannelEdits) { profileEditsKey()?.let { ChannelEditStore.save(ctx, it, e) }; applyLibrary(rawLibrary) }

    private fun applyLibrary(lib: LibraryData) {
        rawLibrary = lib
        library = lib.copy(live = runCatching { channelEdits().apply(lib.live) }.getOrDefault(lib.live))
        editsAppliedFor = profileEditsKey()
        liveById = lib.live.flatMap { it.channels }.associateBy { it.streamId }
        movieById = lib.movies.associateBy { it.id }
        showById = lib.shows.associateBy { it.id }
        // 1.15: duplicate feeds of one channel show as one entry (after the viewer's channel edits).
        feeds.useAccount(creds?.let { LibraryStore.accountKey(it.server, it.username) })
        library = library.copy(live = feeds.collapse(library.live))
        rebuildCaches()
        runCatching { migrateGroupFavorites() }
        rowsVersion++
    }

    fun reload() {
        val c = creds ?: return
        refreshInBackground(c)
    }

    fun signOut() {
        creds?.let { c -> runCatching { catalogFile(LibraryStore.accountKey(c.server, c.username)).delete() } }
        Prefs.clear(ctx)
        guide.stop()
        creds = null
        applyLibrary(LibraryData(emptyList(), emptyList(), emptyList(), emptyList(), emptyList()))
        favorites = emptyList(); recents = emptyList(); resume = emptyList(); myMovies = emptyList(); myShows = emptyList()
        lib = null
        browseUis.clear()
        searchQuery = ""
        screen = Screen.Login
    }

    // ---------------------------------------------------------------- adult filter

    fun hasPin() = Prefs.pinHash(ctx) != null

    fun setPin(pin: String) = Prefs.setPin(ctx, pin)

    fun checkPin(pin: String) = Prefs.checkPin(ctx, pin)

    fun changeShowAdult(show: Boolean) {
        showAdult = show
        Prefs.setShowAdult(ctx, show)
        rebuildCaches()
        rowsVersion++
    }

    private var visibleLive: List<CategoryGroup> = emptyList()
    /** The movies and shows this profile may see (adult filter and hidden sections): Top 10, chips and cast use them. */
    var visibleMovies: List<Movie> = emptyList(); private set
    var visibleShows: List<Show> = emptyList(); private set
    private var visibleMovieCats: List<Category> = emptyList()
    private var moviesByCat: Map<String, List<Movie>> = emptyMap()
    private var newestMovies: List<Movie> = emptyList()
    private var visibleShowCats: List<Category> = emptyList()
    private var showsByCat: Map<String, List<Show>> = emptyMap()
    private var newestShows: List<Show> = emptyList()

    private fun rebuildCaches() {
        val lib = library
        // Adult filter and the profile's lineup trimming apply everywhere (guide, search, home, Live).
        // 1.14: whole sections and country or language prefixes too. 1.13.1 (M3): a channel whose own section is hidden
        // (adult or the lineup) also leaves the viewer's custom groups, so a hidden section really is gone everywhere.
        visibleLive = Catalog.visibleLive(lib.live, showAdult) { lineup.hidesSection('l', it) }
        visibleChannelIds = visibleLive.flatMapTo(HashSet()) { g -> g.channels.map { it.streamId } }
        val hiddenMovieCats = lib.movieCats.filter { (!showAdult && Catalog.isAdult(it.name)) || lineup.hidesSection('m', it.name) }.map { it.id }.toSet()
        visibleMovieCats = lib.movieCats.filter { it.id !in hiddenMovieCats }
        val movies = Catalog.visibleVod(lib.movieCats, lib.movies, showAdult, { lineup.hidesSection('m', it) }) { it.categoryId }
        visibleMovies = movies
        moviesByCat = movies.groupBy { it.categoryId }
        newestMovies = movies.sortedByDescending { it.added }.take(40)
        val hiddenShowCats = lib.showCats.filter { (!showAdult && Catalog.isAdult(it.name)) || lineup.hidesSection('s', it.name) }.map { it.id }.toSet()
        visibleShowCats = lib.showCats.filter { it.id !in hiddenShowCats }
        val shows = Catalog.visibleVod(lib.showCats, lib.shows, showAdult, { lineup.hidesSection('s', it) }) { it.categoryId }
        visibleShows = shows
        showsByCat = shows.groupBy { it.categoryId }
        newestShows = shows.sortedByDescending { it.updated }.take(40)
        val chans = visibleLive.flatMap { it.channels }.distinctBy { it.streamId }
        scope.launch(Dispatchers.Default) { searchIndex = SearchIndex(chans, movies, shows) }
        searchIndexAll = null // rebuilt on demand when "Show hidden results" is on
        sportsIndex = null
        refreshNewBadges()
    }

    /** Channels visible after edits, adult filter and hidden sections (1.14): favorites and recents use it too. */
    private var visibleChannelIds: Set<String> = emptySet()
    fun isChannelVisible(id: String) = id in visibleChannelIds

    fun visibleLiveGroups() = visibleLive

    // ---------------------------------------------------------------- 1.14 hide and show (per profile, synced)

    /** Hides or shows one provider section ('l', 'm' or 's'). */
    fun hideSection(kind: Char, name: String, hide: Boolean = true) {
        applyLineup(lineup.withSection(kind, name, hide))
        showToast(if (hide) "Hidden: ${name.trim().titleCase()}. Settings \u203A Hidden brings it back." else "Showing ${name.trim().titleCase()} again")
    }

    fun hidePrefix(prefix: String, hide: Boolean) { applyLineup(lineup.withPrefix(prefix, hide)) }

    /** Country and language prefixes present in this lineup (hidden ones included, so they can be shown again). */
    fun sectionPrefixes(): List<SectionPrefix.Info> = SectionPrefix.detect(
        rawLibrary.live.filter { !ChannelEdits.isCustom(it.category.id) && (showAdult || !Catalog.isAdult(it.category.name)) }.map { it.category.name },
        rawLibrary.movieCats.filter { showAdult || !Catalog.isAdult(it.name) }.map { it.name },
        rawLibrary.showCats.filter { showAdult || !Catalog.isAdult(it.name) }.map { it.name })

    /** Every provider section for the bulk list: kind, name, hidden now. Works for providers with no prefixes. */
    fun allSections(): List<Triple<Char, String, Boolean>> {
        val out = ArrayList<Triple<Char, String, Boolean>>()
        rawLibrary.live.forEach { if (!ChannelEdits.isCustom(it.category.id) && (showAdult || !Catalog.isAdult(it.category.name))) out += Triple('l', it.category.name, lineup.hidesSection('l', it.category.name)) }
        rawLibrary.movieCats.forEach { if (showAdult || !Catalog.isAdult(it.name)) out += Triple('m', it.name, lineup.hidesSection('m', it.name)) }
        rawLibrary.showCats.forEach { if (showAdult || !Catalog.isAdult(it.name)) out += Triple('s', it.name, lineup.hidesSection('s', it.name)) }
        return out.distinctBy { it.first + Lineup.key(it.second) }
    }

    /** Hide or show many sections in one change (one synced write). */
    fun setSectionsHidden(sections: Collection<Pair<Char, String>>, hide: Boolean) {
        if (sections.isEmpty()) return
        applyLineup(sections.fold(lineup) { r, (k, n) -> r.withSection(k, n, hide) })
        showToast((if (hide) "Hidden: " else "Showing again: ") + "${sections.size} section" + if (sections.size == 1) "" else "s")
    }

    fun hiddenItems(): List<HiddenItem> {
        val names = HashMap<String, String>()
        rawLibrary.live.forEach { names[Lineup.sectionKey('l', it.category.name)] = it.category.name }
        rawLibrary.movieCats.forEach { names[Lineup.sectionKey('m', it.name)] = it.name }
        rawLibrary.showCats.forEach { names[Lineup.sectionKey('s', it.name)] = it.name }
        val chans = channelEdits().hidden.associateWith { id -> liveById[id]?.name ?: id }
        // 1.16.2 (M3): the feeds of one grouped channel are hidden together and listed once, under the shared name.
        return HiddenList.of(lineup, names, HiddenList.collapseFeeds(chans, ::rawFeedGroup))
    }

    fun showAgain(item: HiddenItem) {
        when (item.kind) {
            HiddenItem.Kind.SECTION -> applyLineup(lineup.copy(hiddenSections = lineup.hiddenSections - item.key))
            HiddenItem.Kind.PREFIX -> applyLineup(lineup.withPrefix(item.key, false))
            HiddenItem.Kind.OLD_CATEGORY -> applyLineup(lineup.copy(hiddenCategories = lineup.hiddenCategories - item.key))
            HiddenItem.Kind.CHANNEL -> saveChannelEdits(channelEdits().withHiddenAll(rawFeedGroup(item.key), false))
        }
        showToast("Showing ${item.label} again")
    }

    /**
     * 1.16.2 (M3): the feeds grouped with [id] in the provider's own lineup (just [id] when it has none, or when
     * Settings > Picture shows every feed). Worked out on the raw lineup, so it still finds them once hidden.
     */
    fun rawFeedGroup(id: String): List<String> {
        if (!PicturePrefs.groupFeeds(ctx)) return listOf(id)
        val sec = rawLibrary.live.firstOrNull { g -> g.channels.any { it.streamId == id } } ?: return listOf(id)
        return runCatching { FeedGrouping.groups(sec.channels).firstOrNull { g -> g.members.any { it.streamId == id } }?.members?.map { it.streamId } }
            .getOrNull()?.takeIf { it.isNotEmpty() } ?: listOf(id)
    }

    /** Hide this channel: on a grouped entry, every feed of the group (M3; spec.md, Best feed). */
    fun hideChannel(c: Channel) { saveChannelEdits(channelEdits().withHiddenAll(rawFeedGroup(c.streamId), true)); showToast("Hidden: ${c.name}. Settings \u203A Hidden brings it back.") }

    // ---------------------------------------------------------------- 1.14 Sports Now

    /** Sports Now on Home: per profile, synced, off by default (sports are a once or twice a week thing here). */
    var sportsOnHome: Boolean
        get() = sync.store.value(pkey("cfg/sportsnow"))?.get("home") == true
        set(v) { sync.store.put(pkey("cfg/sportsnow"), Json.obj("home" to v)); rowsVersion++ }

    /** Channels that could carry sports, worked out once per lineup and guide (never per tick). */
    private class SportsIndex(val live: List<CategoryGroup>, val guideData: Any?, val ext: String, val candidates: List<Pair<Channel, String?>>)
    @Volatile private var sportsIndex: SportsIndex? = null

    private fun sportsIndexFor(): SportsIndex {
        val live = visibleLive; val d = guide.data; val ext = guide.extStatus
        sportsIndex?.let { if (it.live === live && it.guideData === d && it.ext == ext) return it }
        val catName = HashMap<String, String>()
        rawLibrary.live.forEach { if (!ChannelEdits.isCustom(it.category.id)) catName[it.category.id] = it.category.name }
        // One pass over the guide's string pool: which titles look like games, which categories are sports.
        val pool = d?.titles
        val sportyTitle = pool?.let { p -> BooleanArray(p.size) { SportsDetect.titleLooksSporty(p[it]) } }
        val sportyCat = pool?.let { p -> BooleanArray(p.size) { p[it].length <= 60 && SportsDetect.epgIsSports(p[it]) } }
        val out = ArrayList<Pair<Channel, String?>>()
        val seen = HashSet<String>()
        for (g in live) for (c in g.channels) {
            if (!seen.add(c.streamId)) continue
            val cat = catName[c.categoryId]
            var hit = cat?.let { SportsDetect.categoryTag(it) } != null
            if (!hit && d != null && sportyTitle != null && sportyCat != null) {
                val l = d.list(c.epgId)
                if (l != null) for (i in 0 until l.size) {
                    val ci = l.cats[i]
                    if (sportyTitle[l.titles[i]] || (ci >= 0 && ci < sportyCat.size && sportyCat[ci])) { hit = true; break }
                }
            }
            if (hit) out += c to cat
            if (out.size >= MAX_SPORTS_CANDIDATES) break
        }
        return SportsIndex(live, d, ext, out).also { sportsIndex = it }
    }

    /**
     * What's on now ([first]) and starting within the hour ([second]), hidden sections and channels left out.
     * Cheap per call: only the candidate channels, each a binary search in its guide. Call off the main thread.
     */
    fun sportsNow(nowSec: Long = System.currentTimeMillis() / 1000): Pair<List<SportsItem>, List<SportsItem>> {
        val idx = sportsIndexFor()
        val teams = me.proctor.shieldplayer.sync.Teams.selected(sync.store).map { k -> TeamMatch.words(k, me.proctor.shieldplayer.sync.Teams.ALL[k]) }
        fun mine(title: String) = teams.any { TeamMatch.mentions(title, it) }
        val now = ArrayList<SportsItem>(); val soon = ArrayList<SportsItem>()
        for ((c, cat) in idx.candidates) {
            if (c.streamId !in visibleChannelIds) continue
            val progs = guide.programs(c, nowSec - 1, nowSec + SportsNowPlan.SOON_S)
            val on = progs.firstOrNull { it.isOn(nowSec) }
            if (on != null) SportsDetect.classify(cat, on.title, guide.category(on), c.name)?.let { (tag, ev) ->
                now += SportsItem(c, tag, on.title, on.start, on.stop, ev, ev && mine(on.title), cat)
            }
            val next = progs.firstOrNull { it.start > nowSec && it.start - nowSec <= SportsNowPlan.SOON_S }
            if (next != null) SportsDetect.classify(cat, next.title, guide.category(next), c.name)?.let { (tag, ev) ->
                if (ev) soon += SportsItem(c, tag, next.title, next.start, next.stop, true, mine(next.title), cat)
            }
        }
        return SportsNowPlan.order(now) to SportsNowPlan.soon(soon)
    }

    /** Home's optional Sports Now row, from the last tick (never computed on the main thread). */
    @Volatile var lastSportsNow: List<SportsItem> = emptyList()
    private var sportsHomeJob: Job? = null
    private fun refreshSportsForHome() {
        if (sportsHomeJob?.isActive == true) return
        sportsHomeJob = scope.launch {
            val r = withContext(Dispatchers.Default) { runCatching { sportsNow().first }.getOrDefault(emptyList()) }
            if (r.map { it.channel.streamId } != lastSportsNow.map { it.channel.streamId }) { lastSportsNow = r; rowsVersion++ }
        }
    }

    // ---------------------------------------------------------------- 1.14 What's new

    var whatsNew by mutableStateOf(WhatsNew.EMPTY)
        private set
    var newSectionKeys: Set<String> = emptySet(); private set
    var newChannelIds: Set<String> = emptySet(); private set
    /** Bumped on every real catalog load (not on channel edits), so the diff runs once per load and profile. */
    private var catalogLoads = 0
    private val diffed = HashSet<String>()

    private fun whatsNewKey(): String? { val pid = sync.currentProfile ?: return null; return accountKeyNow.takeIf { it.isNotEmpty() }?.let { "$it/$pid" } }

    private fun diffWhatsNew() {
        val key = whatsNewKey() ?: return
        if (!diffed.add("$key#$catalogLoads")) return
        if (diffed.size > 50) diffed.clear()
        val lib = rawLibrary
        if (lib.live.isEmpty() && lib.movieCats.isEmpty() && lib.showCats.isEmpty()) return
        scope.launch {
            val next = withContext(Dispatchers.IO) {
                runCatching {
                    val before = WhatsNewStore.load(ctx, key)
                    val after = WhatsNew.diff(before, WhatsNew.catalogOf(lib), System.currentTimeMillis())
                    WhatsNewStore.save(ctx, key, before, after)
                    after
                }.getOrNull()
            } ?: return@launch
            if (whatsNewKey() == key) { whatsNew = next; refreshNewBadges(); rowsVersion++ }
        }
    }

    /** Is this section hidden for the profile watching? ("l:us| news" style key.) */
    fun sectionKeyHidden(key: String, name: String): Boolean = key.firstOrNull()?.let { lineup.hidesSection(it, name) } ?: false

    private fun refreshNewBadges() {
        val live = WhatsNew.live(whatsNew, System.currentTimeMillis())
        newSectionKeys = live.filter { it.type == "sec" && !sectionKeyHidden(it.key, it.name) }.mapTo(HashSet()) { it.key }
        newSectionKeys = newSectionKeys.filterTo(HashSet()) { k -> showAdult || !Catalog.isAdult(k.substringAfter(':')) }
        // A new feed of a grouped channel badges the group's entry (L10).
        newChannelIds = live.filter { it.type == "ch" }.mapNotNull { e -> (feedHeadOf(e.key) ?: e.key).takeIf { it in visibleChannelIds } }.toHashSet()
    }

    /** Recently added, newest first: (entry, hidden now). */
    fun recentlyAdded(): List<Pair<WhatsNew.Entry, Boolean>> = WhatsNew.forViewer(WhatsNew.live(whatsNew, System.currentTimeMillis()), showAdult).map { e ->
        // A new feed of a grouped channel counts as visible when its entry is (L10).
        e to if (e.type == "sec") sectionKeyHidden(e.key, e.name) else (feedHeadOf(e.key) ?: e.key) !in visibleChannelIds
    }

    /** Opening something clears its New badge. */
    fun markOpened(type: String, key: String) {
        if (whatsNew.entries.none { it.type == type && it.key == key }) return
        val before = whatsNew
        val after = WhatsNew.opened(before, type, key)
        whatsNew = after; refreshNewBadges(); rowsVersion++
        val k = whatsNewKey() ?: return
        scope.launch(Dispatchers.IO) { runCatching { WhatsNewStore.save(ctx, k, before, after) } }
    }

    /** Recently added's Show: a new section (even one under a hidden prefix) or channel comes back. */
    fun showRecent(e: WhatsNew.Entry) {
        if (e.type == "sec") { e.key.firstOrNull()?.let { hideSection(it, e.name, false) }; return }
        if (e.key in channelEdits().hidden) saveChannelEdits(channelEdits().withHidden(e.key, false))
        val c = liveById[e.key] ?: return
        categoryName(c.categoryId)?.let { n -> if (lineup.hidesSection('l', n)) hideSection('l', n, false) else showToast("Showing ${c.name} again") }
    }

    fun hideRecentChannel(e: WhatsNew.Entry) { liveById[e.key]?.let { hideChannel(it) } }

    /** Recently added: OK on a section opens its tab on that row; on a channel, tunes it. */
    fun openRecent(e: WhatsNew.Entry) {
        markOpened(e.type, e.key)
        if (e.type == "ch") { if (!tuneStream(e.key)) showToast("That channel is hidden or gone"); return }
        val kind = e.key.firstOrNull() ?: return
        val tab = when (kind) { 'l' -> Tab.LIVE; 'm' -> Tab.MOVIES; else -> Tab.SHOWS }
        val row = rows(tab).firstOrNull { it.section?.let { s -> Lineup.sectionKey(s.first, s.second) } == e.key }
        if (row == null) { showToast("That section is hidden or empty"); return }
        row.tiles.firstOrNull()?.let { browseUi(tab).focusKey = "${row.id}|${it.key}" }
        screen = Screen.Browse(tab)
    }

    // ---------------------------------------------------------------- rows

    private fun liveRow(id: String, title: String, ch: List<Channel>) = BrowseRow(id, title, ch.map { Tile.Live(it) }, RowStyle.LIVE)

    private fun continueTiles(kind: Char?): List<Tile> = resume.mapNotNull { p ->
        when {
            p.kind == 'm' && (kind == null || kind == 'm') -> movieById[p.id]?.let { Tile.Film(it, p) }
            p.kind == 'e' && (kind == null || kind == 'e') -> showById[p.seriesId]?.let { Tile.Series(it, p) }
            else -> null
        }
    }

    fun rows(tab: Tab): List<BrowseRow> {
        val out = ArrayList<BrowseRow>()
        when (tab) {
            Tab.HOME -> out += homeRows()
            Tab.LIVE -> {
                val fav = favoriteEntries().mapNotNull { liveById[it] }.filter { it.streamId in visibleChannelIds } + missingFavoriteChannels()
                if (fav.isNotEmpty()) out += liveRow(FAVORITES, "Favorite Channels", fav)
                val rec = FeedGrouping.toHeads(recents, ::feedHeadOf).mapNotNull { liveById[it] }.filter { it.streamId in visibleChannelIds }
                if (rec.isNotEmpty()) out += liveRow(RECENTS, "Recently Watched", rec)
                visibleLive.forEach {
                    val sec = if (ChannelEdits.isCustom(it.category.id)) null else 'l' to it.category.name
                    out += liveRow("cat:${it.category.id}", it.category.name, it.channels).copy(section = sec, isNew = sec != null && Lineup.sectionKey('l', it.category.name) in newSectionKeys)
                }
            }
            Tab.MOVIES -> {
                val cw = continueTiles('m')
                if (cw.isNotEmpty()) out += BrowseRow(CONTINUE, owned("Continue Watching"), cw, RowStyle.POSTER)
                myListTiles('m').takeIf { it.isNotEmpty() }?.let { out += BrowseRow(MY_MOVIES, owned("My Movies"), it, RowStyle.POSTER) }
                if (newestMovies.isNotEmpty()) out += BrowseRow("movies:new", "New Releases", newestMovies.map { Tile.Film(it) }, RowStyle.POSTER)
                visibleMovieCats.forEach { c ->
                    val m = moviesByCat[c.id].orEmpty()
                    if (m.isNotEmpty()) out += BrowseRow("vcat:${c.id}", c.name.titleCase(), m.map { Tile.Film(it) }, RowStyle.POSTER, section = 'm' to c.name, isNew = Lineup.sectionKey('m', c.name) in newSectionKeys)
                }
            }
            Tab.SHOWS -> {
                val cw = continueTiles('e')
                if (cw.isNotEmpty()) out += BrowseRow(CONTINUE, owned("Continue Watching"), cw, RowStyle.POSTER)
                myListTiles('s').takeIf { it.isNotEmpty() }?.let { out += BrowseRow(MY_SHOWS, owned("My Shows"), it, RowStyle.POSTER) }
                if (newestShows.isNotEmpty()) out += BrowseRow("shows:new", "Recently Updated", newestShows.map { Tile.Series(it) }, RowStyle.POSTER)
                visibleShowCats.forEach { c ->
                    val s = showsByCat[c.id].orEmpty()
                    if (s.isNotEmpty()) out += BrowseRow("scat:${c.id}", c.name.titleCase(), s.map { Tile.Series(it) }, RowStyle.POSTER, section = 's' to c.name, isNew = Lineup.sectionKey('s', c.name) in newSectionKeys)
                }
                // Genre rows from the show metadata (first genre of each show).
                showsByCat.values.flatten().groupBy { it.genre?.split(',', '&', '/')?.first()?.trim()?.ifEmpty { null } }
                    .filterKeys { it != null }.entries.sortedByDescending { it.value.size }.take(6)
                    .forEach { (g, s) -> if (s.size >= 4) out += BrowseRow("genre:$g", g!!, s.map { Tile.Series(it) }, RowStyle.POSTER) }
            }
            Tab.GUIDE, Tab.SPORTS -> {}
        }
        return out
    }

    /** A query from the system's search hand-off: shown once the catalog is open. */
    private var pendingSearch: String? = null

    fun searchFromSystem(q: String) {
        searchQuery = q; searchUi.focusKey = null; searchOpenKeyboard = false
        if (creds != null && screen !is Screen.Login && screen !is Screen.Loading && screen !is Screen.Profiles) screen = Screen.Search else pendingSearch = q
    }

    /** 1.14: Search's "Show hidden results" (off by default; not remembered). */
    var searchShowHidden by mutableStateOf(false)
    @Volatile private var searchIndexAll: SearchIndex? = null
    /** Everything but adult sections (the PIN still guards those), hidden sections and channels included. Built on demand. */
    private fun buildSearchAll(): SearchIndex {
        val lib = rawLibrary
        val chans = lib.live.filter { showAdult || !Catalog.isAdult(it.category.name) }.flatMap { it.channels }.distinctBy { it.streamId }
        val badM = lib.movieCats.filter { !showAdult && Catalog.isAdult(it.name) }.mapTo(HashSet()) { it.id }
        val badS = lib.showCats.filter { !showAdult && Catalog.isAdult(it.name) }.mapTo(HashSet()) { it.id }
        return SearchIndex(chans, lib.movies.filter { it.categoryId !in badM }, lib.shows.filter { it.categoryId !in badS }).also { searchIndexAll = it }
    }

    /** Built once per catalog (and when adult categories are shown or hidden), off the main thread. */
    @Volatile var searchIndex: SearchIndex? = null
        private set

    /** Fast search for the Search screen: index scan, capped, safe to call off the main thread. */
    fun searchRowsFast(query: String): List<BrowseRow> {
        val idx = (if (searchShowHidden) searchIndexAll ?: buildSearchAll() else searchIndex) ?: return searchRows(query)
        val r = idx.search(query)
        val resumeByMovie = resume.filter { it.kind == 'm' }.associateBy { it.id }
        return listOfNotNull(
            r.channels.takeIf { it.isNotEmpty() }?.let { liveRow("search:live", "Channels", it) },
            r.movies.takeIf { it.isNotEmpty() }?.let { BrowseRow("search:movies", "Movies", it.map { m -> Tile.Film(m, resumeByMovie[m.id]) }, RowStyle.POSTER) },
            r.shows.takeIf { it.isNotEmpty() }?.let { BrowseRow("search:shows", "Shows", it.map { s -> Tile.Series(s) }, RowStyle.POSTER) },
        )
    }

    /** The original search (kept for before/after measurements in debug builds). */
    fun searchRows(query: String): List<BrowseRow> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        fun <T> rank(items: List<T>, name: (T) -> String): List<T> {
            val starts = items.filter { name(it).startsWith(q, ignoreCase = true) }
            val words = items.filter { it !in starts && name(it).split(' ').any { w -> w.startsWith(q, ignoreCase = true) } }
            val contains = items.filter { it !in starts && it !in words && name(it).contains(q, ignoreCase = true) }
            return (starts + words + contains).take(60)
        }
        val ch = rank(visibleLive.flatMap { it.channels }.distinctBy { it.streamId }) { it.name }
        val mv = rank(moviesByCat.values.flatten()) { it.title }
        val sh = rank(showsByCat.values.flatten()) { it.title }
        return listOfNotNull(
            ch.takeIf { it.isNotEmpty() }?.let { liveRow("search:live", "Channels", it) },
            mv.takeIf { it.isNotEmpty() }?.let { BrowseRow("search:movies", "Movies", it.map { m -> Tile.Film(m, resumeFor('m', m.id)) }, RowStyle.POSTER) },
            sh.takeIf { it.isNotEmpty() }?.let { BrowseRow("search:shows", "Shows", it.map { s -> Tile.Series(s) }, RowStyle.POSTER) },
        )
    }

    fun categoryName(categoryId: String): String? =
        library.live.firstOrNull { it.category.id == categoryId }?.category?.name
            ?: library.movieCats.firstOrNull { it.id == categoryId }?.name
            ?: library.showCats.firstOrNull { it.id == categoryId }?.name

    /** Channels in guide order: the provider's category order (no sports-first reshuffle). */
    fun guideChannels(): List<Pair<String, List<Channel>>> = visibleLive.map { it.category.name to it.channels }

    /** 1.14: the guide's filter, remembered per profile (synced). */
    var guideFilter: GuideFilter
        get() = GuideFilter.parse(Json.s(sync.store.value(pkey("cfg/guidefilter")), "f"))
        set(v) { sync.store.put(pkey("cfg/guidefilter"), Json.obj("f" to v.name)); rowsVersion++ }

    /** Guide channels under [f]. Sports only reuses Sports Now's candidates and detection. Call off the main thread for SPORTS. */
    fun guideChannels(f: GuideFilter, nowSec: Long = System.currentTimeMillis() / 1000): List<Pair<String, List<Channel>>> {
        val all = guideChannels()
        if (f == GuideFilter.ALL) return all
        val sports = if (f == GuideFilter.SPORTS) sportsChannelIds(nowSec) else emptySet()
        return GuideFilter.apply(all, f, { it.streamId in sports }, favoriteEntries().toSet())
    }

    /** Channels whose section is sports, or whose now or next programme is (the same rules as Sports Now). */
    fun sportsChannelIds(nowSec: Long): Set<String> {
        val out = HashSet<String>()
        for ((c, cat) in sportsIndexFor().candidates) {
            if (cat != null && SportsDetect.categoryTag(cat) != null) { out += c.streamId; continue }
            val ps = guide.programs(c, nowSec - 1, nowSec + 12 * 3600)
            val on = ps.firstOrNull { it.isOn(nowSec) }
            val next = ps.firstOrNull { it.start >= (on?.stop ?: nowSec) && it !== on }
            if (listOfNotNull(on, next).any { SportsDetect.classify(cat, it.title, guide.category(it), c.name) != null }) out += c.streamId
        }
        return out
    }

    // ---------------------------------------------------------------- library

    private fun rebuildLib() {
        val cv = catalogView ?: return
        val id = sync.currentProfile ?: return
        profile = profiles.firstOrNull { it.id == id }
        lib = me.proctor.shieldplayer.sync.ProfileLibrary(sync.store, id, cv, accountKeyNow)
        loadLayoutPrefs()
        loadLearned()
        val rules = Lineup.parse(lib?.lineup(), lib?.lineupHide())
        // Another profile has its own channel edits: re-apply them to the provider's lineup (this rebuilds the caches).
        val rulesChanged = rules != lineup
        if (rulesChanged) lineup = rules
        val editsKey = profileEditsKey() // first: a migration it runs marks the edits as not applied yet (L1)
        if (editsAppliedFor != editsKey) applyLibrary(rawLibrary) else if (rulesChanged) rebuildCaches()
    }

    private fun refreshLibrary() {
        val l = lib
        favorites = l?.favorites()?.map { it.streamId }.orEmpty()
        myMovies = l?.movies()?.map { it.id }.orEmpty()
        myShows = l?.shows()?.map { it.id }.orEmpty()
        recents = l?.recents()?.map { it.streamId }.orEmpty()
        resume = l?.continueWatching().orEmpty()
        missingMovies = l?.moviesMissing().orEmpty(); missingShows = l?.showsMissing().orEmpty(); missingFavs = l?.favoritesMissing().orEmpty()
        resumeByMovie = resume.filter { it.kind == 'm' }.associateBy { it.id }
        resumeByShow = resume.filter { it.kind == 'e' && it.seriesId != null }.associateBy { it.seriesId!! }
        watchedMovieIds = l?.watchedMovieIds().orEmpty()
        newEpisodeCounts = if (l == null) emptyMap() else myShows.mapNotNull { id -> showById[id]?.let { s -> l.newCodes(s).size.takeIf { it > 0 }?.let { id to it } } }.toMap()
        if (!newBannerShown && newEpisodeCounts.isNotEmpty() && screen is Screen.Browse) {
            newBannerShown = true
            val n = newEpisodeCounts.size
            showToast(if (n == 1) "1 show has new episodes" else "$n shows have new episodes")
        }
    }

    // ---------------------------------------------------------------- new episodes

    private fun fetchSeries(c: Credentials, show: Show): SeriesInfo? =
        if (DemoMode.isDemo(c.server)) { DemoMode.extraEpisodes = if (BuildConfig.DEBUG && java.io.File(ctx.filesDir, "demo_new_episodes").exists()) 2 else 0; DemoMode.seriesInfo(show) }
        else runCatching { XtreamClient(c).seriesInfo(show.id) }.getOrNull()

    /**
     * Checks followed shows (every profile's My Shows) about every 6 hours, one show at a time with a pause
     * between, oldest check first. The result is shared, so one TV's check covers the house.
     */
    private fun startEpisodeWatcher(c: Credentials) {
        watcher?.cancel()
        watcher = scope.launch {
            delay(5_000)
            while (true) {
                val cv = catalogView
                if (cv != null) {
                    val followed = sync.store.live("p/").filter { it.key.contains("/shows/") }.mapNotNull { r ->
                        Json.parseObj(r.value)?.let { m -> cv.sh.find(Json.s(m, "tmdb"), null, Json.s(m, "title"), Json.l(m, "year")?.toInt()) }
                    }.distinctBy { it.id }
                    val probe = me.proctor.shieldplayer.sync.ProfileLibrary(sync.store, sync.currentProfile ?: "", cv, accountKeyNow)
                    // Debug: a file flag runs every check now (instead of waiting 6 hours).
                    val force = BuildConfig.DEBUG && java.io.File(ctx.filesDir, "episodes_check_now").delete()
                    val now = System.currentTimeMillis() + if (force) 7 * 3_600_000L else 0
                    val due = me.proctor.shieldplayer.sync.NewEpisodes.plan(followed.associate { it.id to probe.checkedAt(it) }, now)
                    for (id in due) {
                        val show = showById[id] ?: continue
                        val info = withContext(Dispatchers.IO) { fetchSeries(c, show) } ?: continue
                        val codes = me.proctor.shieldplayer.sync.NewEpisodes.codes(info)
                        if (codes.isNotEmpty()) {
                            // Every profile following the show gets a baseline the first time.
                            for (p in profiles) me.proctor.shieldplayer.sync.ProfileLibrary(sync.store, p.id, cv, accountKeyNow).saveLatest(show, codes, show.updated)
                        }
                        refreshLibrary(); rowsVersion++
                        delay(if (isDemo) 300 else 30_000) // go easy on the provider
                    }
                }
                delay(if (BuildConfig.DEBUG) 20_000L else 30 * 60_000L)
            }
        }
    }

    /** Debug and tests: check every followed show now. */
    fun checkNewEpisodesNow() { creds?.let { c -> profiles.forEach { p -> sync.store.live("cfg/eps/").forEach { sync.store.put(it.key, Json.obj(listOf("codes" to (Json.parseObj(it.value)?.get("codes")), "checked" to 0, "changed" to (Json.l(Json.parseObj(it.value), "changed") ?: 0)))) } }; startEpisodeWatcher(c) } }

    /**
     * The show page opened: refreshes the shared episode list and returns the new episode codes (to mark them).
     */
    fun openedShow(show: Show, info: SeriesInfo): Set<String> {
        val l = lib ?: return emptySet()
        val codes = me.proctor.shieldplayer.sync.NewEpisodes.codes(info)
        if (codes.isNotEmpty() && l.inShows(show)) l.saveLatest(show, codes, show.updated)
        // Opening the page only shows what's new; playing an episode or "Mark watched" clears it.
        val fresh = l.newCodes(show).toSet()
        refreshLibrary(); rowsVersion++
        return fresh
    }

    fun playedEpisode(show: Show, season: Int, number: Int) {
        lib?.markSeen(show, listOf(me.proctor.shieldplayer.sync.NewEpisodes.code(season, number)))
        refreshLibrary()
    }

    // ---------------------------------------------------------------- profiles

    /** Switches who's watching. A profile PIN is checked by the picker before this is called. */
    fun chooseProfile(p: me.proctor.shieldplayer.sync.Profile) {
        sync.currentProfile = p.id
        rebuildLib(); refreshLibrary()
        whatsNew = WhatsNew.EMPTY; refreshNewBadges(); diffWhatsNew()
        browseUis.clear(); rowsVersion++
        screen = if (pendingSearch != null) { pendingSearch = null; Screen.Search } else Screen.Browse(Tab.HOME)
        profileSwitcher = false; markActive()
        showToast("Watching as ${p.name}")
    }

    fun addProfile(name: String): me.proctor.shieldplayer.sync.Profile {
        val p = me.proctor.shieldplayer.sync.Profiles(sync.store).add(name)
        profiles = me.proctor.shieldplayer.sync.Profiles(sync.store).list()
        return p
    }

    fun setProfileAvatar(id: String, avatar: String?) { me.proctor.shieldplayer.sync.Profiles(sync.store).setAvatar(id, avatar); refreshProfiles() }
    fun setProfileColor(id: String, color: Long?) { me.proctor.shieldplayer.sync.Profiles(sync.store).setColor(id, color); refreshProfiles() }

    // ---- hub invite: the hub offers, this TV shows a code, the admin approves it with `catseye invite approve <code>`
    var inviteOffer by mutableStateOf<me.proctor.shieldplayer.sync.SyncManager.InviteOffer?>(null)
    /** The code this TV shows while it waits for approval (null until the viewer chose to join). */
    var inviteCode by mutableStateOf<String?>(null)
    /** After joining: ask, separately, whether this TV's own logins go to the household pool. */
    var shareLoginsAsk by mutableStateOf(false)
    private var invitePoll: kotlinx.coroutines.Job? = null
    private fun lookForInvite() = scope.launch {
        kotlinx.coroutines.delay(4000)
        if (sync.mode != me.proctor.shieldplayer.sync.SyncManager.Mode.NONE) return@launch
        inviteOffer = withContext(Dispatchers.IO) { sync.findInvite() }
    }
    fun answerInvite(ok: Boolean) {
        val o = inviteOffer ?: return
        if (!ok) { inviteOffer = null; inviteCode = null; invitePoll?.cancel(); sync.snoozeInvite(); return }
        invitePoll?.cancel()
        invitePoll = scope.launch {
            val ticket = withContext(Dispatchers.IO) { runCatching { sync.startInvite(o) }.getOrNull() }
            if (ticket == null) { inviteOffer = null; showToast("Couldn't reach the hub. Try again from Settings, Household."); return@launch }
            inviteCode = ticket.code
            val until = System.currentTimeMillis() + 10 * 60_000L
            while (System.currentTimeMillis() < until) {
                kotlinx.coroutines.delay(2500)
                val r = withContext(Dispatchers.IO) { sync.pollInvite(o, ticket) } ?: continue
                inviteOffer = null; inviteCode = null
                when (r) {
                    is me.proctor.shieldplayer.sync.SyncManager.PairResult.Failed -> showToast(r.message)
                    is me.proctor.shieldplayer.sync.SyncManager.PairResult.Done -> { showToast("Connected to ${o.hubName}. Your lists will sync."); shareLoginsAsk = r.canShare }
                    else -> showToast("Connected to ${o.hubName}.")
                }
                refreshProfiles()
                return@launch
            }
            inviteOffer = null; inviteCode = null
            showToast("The code wasn't approved in time. The hub can send a new invite.")
        }
    }
    fun answerShareLogins(share: Boolean) {
        shareLoginsAsk = false
        if (!share) return
        scope.launch { val n = withContext(Dispatchers.IO) { sync.shareLocalLogins() }; showToast(if (n == 0) "Nothing was shared." else "Shared $n login${if (n == 1) "" else "s"} with the hub.") }
    }
    /** Screen and title, for `catseye devices` and `now-playing`. Never a stream address or login. */
    private fun describeScreen(s: Screen): Pair<String, String?> = when (s) {
        is Screen.Browse -> s.tab.label to null
        is Screen.Player -> "Live TV" to s.channels.getOrNull(s.index)?.let { c -> c.name + (guide.nowNext(c, System.currentTimeMillis() / 1000)?.now?.title?.let { " \u00B7 $it" } ?: "") }
        is Screen.VodPlayer -> "Player" to when (val i = s.item) { is VodItem.Film -> i.movie.title; is VodItem.Ep -> i.episodes.getOrNull(i.index)?.let { "${i.show.title} S${it.season}:E${it.number}" }; is VodItem.Replay -> i.title }
        is Screen.MovieDetail -> "Details" to s.movie.title
        is Screen.ShowDetail -> "Details" to s.show.title
        else -> s::class.simpleName.orEmpty() to null
    }
    private fun startStatusReports() = scope.launch {
        androidx.compose.runtime.snapshotFlow { screen }.collect { s ->
            sync.touch()
            val (name, title) = describeScreen(s)
            withContext(Dispatchers.IO) { sync.reportStatus(name, title, profile?.name, BuildConfig.VERSION_NAME) }
        }
    }

    init {
        startStatusReports()
        lookForInvite()
        if (me.proctor.shieldplayer.ui.TrailerPreviews.recoverFromCrash(ctx)) scope.launch { kotlinx.coroutines.delay(2500); showToast("Trailer previews were turned off: the last one stopped the app.") }
    }

    fun refreshProfiles() { profiles = me.proctor.shieldplayer.sync.Profiles(sync.store).list(); rebuildLib(); refreshLibrary(); runCatching { migrateGroupFavorites() }; browseUis.clear(); rowsVersion++ }

    fun isFavorite(id: String) = id in favorites || (feedHeadOf(id) ?: id) in favoriteEntries()

    /** 1.16.2 (M4): the entry a grouped feed shows under (its group's first member), or null when it has no group. */
    fun feedHeadOf(id: String): String? = feeds.groupOf(id)?.members?.firstOrNull()?.streamId
    /** Favorites as the entries lists show: a favorite saved on any feed of a group counts for the group. */
    fun favoriteEntries(): List<String> = FeedGrouping.toHeads(favorites, ::feedHeadOf)

    /** Moves favorites saved on a non-first feed to the group's entry, once per catalog (M4). */
    private fun migrateGroupFavorites() {
        val l = lib ?: return
        val moves = FeedGrouping.moves(favorites, ::feedHeadOf)
        if (moves.isEmpty()) return
        moves.forEach { (member, head) ->
            val m = liveById[member] ?: return@forEach
            val h = liveById[head] ?: return@forEach
            if (!l.isFavorite(h)) l.toggleFavorite(h)
            if (l.isFavorite(m)) l.toggleFavorite(m)
        }
        refreshLibrary()
    }

    /** A saved title this provider doesn't have: shown greyed, "Not on this service". */
    private fun missingMovie(m: me.proctor.shieldplayer.sync.ProfileLibrary.Missing) =
        Movie(MISSING + m.key, m.title + " \u00B7 Not on this service", null, null, "", 0, "mp4")
    private fun missingShow(m: me.proctor.shieldplayer.sync.ProfileLibrary.Missing) =
        Show(MISSING + m.key, m.title + " \u00B7 Not on this service", null, null, null, null, null, "", 0)

    fun inMyList(tile: Tile) = when (tile) {
        is Tile.Film -> tile.movie.id in myMovies || tile.movie.id.startsWith(MISSING)
        is Tile.Series -> tile.show.id in myShows || tile.show.id.startsWith(MISSING)
        is Tile.Live -> false
    }

    /** My Movies for films, My Shows for series. */
    fun toggleMyList(tile: Tile) {
        val l = lib ?: return
        val msg = when (tile) {
            is Tile.Film -> if (tile.movie.id.startsWith(MISSING)) { sync.store.delete(tile.movie.id.removePrefix(MISSING)); "Removed from My Movies" }
                else if (l.toggleMovie(tile.movie)) "Added to My Movies" else "Removed from My Movies"
            is Tile.Series -> if (tile.show.id.startsWith(MISSING)) { sync.store.delete(tile.show.id.removePrefix(MISSING)); "Removed from My Shows" }
                else if (l.toggleShow(tile.show)) "Added to My Shows" else "Removed from My Shows"
            is Tile.Live -> return
        }
        refreshLibrary(); rowsVersion++
        showToast(msg)
    }

    /** Followed shows with new episodes, newest change first. */
    private fun newEpisodeTiles(): List<Tile> {
        val l = lib ?: return emptyList()
        return newEpisodeCounts.keys.mapNotNull { showById[it] }.sortedByDescending { l.latestChanged(it) }.map { Tile.Series(it) }
    }

    private fun myListTiles(kind: Char?): List<Tile> {
        val out = ArrayList<Tile>()
        if (kind == null || kind == 'm') {
            myMovies.mapNotNullTo(out) { id -> movieById[id]?.let { Tile.Film(it, resumeFor('m', it.id)) } }
            missingMovies.mapTo(out) { Tile.Film(missingMovie(it), null) }
        }
        if (kind == null || kind == 's') {
            myShows.mapNotNullTo(out) { id -> showById[id]?.let { Tile.Series(it) } }
            missingShows.mapTo(out) { Tile.Series(missingShow(it)) }
        }
        return out
    }

    /** The server's time zone for catch-up URLs (server_info.timezone, remembered from the last sign-in). */
    val serverZone get() = Catchup.zone(account.timeZone ?: Prefs.serverTimeZone(ctx))

    /** A visible live channel by its number, with the category it lives in. */
    fun channelByNumber(n: Int): Pair<Channel, CategoryGroup>? {
        for (g in visibleLive) g.channels.firstOrNull { it.number == n }?.let { return it to g }
        // 1.15: the number of a duplicate feed finds the one entry that stands for its group.
        for (g in visibleLive) g.channels.firstOrNull { c -> feeds.groupOf(c.streamId)?.members?.any { it.number == n } == true }?.let { return it to g }
        return null
    }

    fun replay(channel: Channel, start: Long, stop: Long, title: String) = playVod(VodItem.Replay(channel, start, stop, title), 0)

    fun openMultiview(channels: List<Channel>, tiles: Int) {
        val back = (screen as? Screen.Player)?.let { it } ?: screen
        screen = Screen.Multiview(channels, tiles, back)
    }

    fun toggleFavorite(channel: Channel) {
        val l = lib ?: return
        if (channel.streamId.startsWith(MISSING)) { sync.store.delete(channel.streamId.removePrefix(MISSING)); refreshLibrary(); rowsVersion++; showToast("Removed from Favorites"); return }
        // A grouped entry (M4): its favorite may sit on another feed of the group; removing removes them all.
        val g = feeds.groupOf(channel.streamId)
        val members = g?.members.orEmpty().mapNotNull { liveById[it.streamId] }
        val now = if (g != null && members.any { l.isFavorite(it) }) { members.forEach { if (l.isFavorite(it)) l.toggleFavorite(it) }; false }
            else l.toggleFavorite(liveById[g?.members?.first()?.streamId ?: ""] ?: channel)
        refreshLibrary()
        showToast(if (now) "Added to Favorites" else "Removed from Favorites")
    }

    /** Favorite channels this provider doesn't have, as greyed tiles. */
    fun missingFavoriteChannels(): List<Channel> = missingFavs.map { Channel(MISSING + it.key, it.title + " \u00B7 Not on this service", "", null) }

    fun markWatched(channel: Channel) {
        if (channel.streamId.startsWith(MISSING)) return
        channelEditsKey()?.let { LivePrefs.setLastChannel(ctx, it, channel.streamId) }
        markOpened("ch", channel.streamId)
        categoryName(channel.categoryId)?.let { markOpened("sec", Lineup.sectionKey('l', it)) }
        lib?.addRecent(channel)
        refreshLibrary()
    }

    fun resumeFor(kind: Char, id: String): ResumePoint? = resume.firstOrNull { it.kind == kind && it.id == id } ?: lib?.resumeFor(kind, id)

    fun latestEpisodeResume(showId: String): ResumePoint? = lib?.all()?.firstOrNull { it.kind == 'e' && it.seriesId == showId }

    fun saveResume(p: ResumePoint) {
        // A finished movie or episode feeds the learned Home (per profile, synced, computed on this device).
        if (p.durationMs > 0 && p.progress >= ResumeStore.DONE) learning()?.let { ls ->
            val now = System.currentTimeMillis()
            when (p.kind) {
                'm' -> movieById[p.id]?.let { m -> ls.recordFinished(HomeLearning.Finished('m', m.id, m.title, categoryName(m.categoryId)?.let(::genreOf), false, now)) }
                'e' -> p.seriesId?.let { sid -> showsByCat.values.flatten().firstOrNull { it.id == sid } }?.let { sh ->
                    ls.recordFinished(HomeLearning.Finished('s', p.id, sh.title, sh.genre, false, now)) }
            }
        }
        lib?.saveResume(p)
        resume = lib?.continueWatching().orEmpty()
    }

    fun clearResume(kind: Char, id: String) {
        lib?.removeResume(kind, id)
        resume = lib?.continueWatching().orEmpty()
    }

    fun showToast(msg: String) {
        toastJob?.cancel()
        toast = msg
        toastJob = scope.launch { delay(2200); toast = null }
    }

    // ---------------------------------------------------------------- navigation

    fun go(tab: Tab) {
        screen = if (tab == Tab.GUIDE) Screen.Guide(Screen.Browse(Tab.HOME)) else Screen.Browse(tab)
    }

    fun open(tile: Tile, row: BrowseRow) {
        val missing = when (tile) { is Tile.Live -> tile.channel.streamId; is Tile.Film -> tile.movie.id; is Tile.Series -> tile.show.id }.startsWith(MISSING)
        if (missing) { showToast("Not on this service. Hold OK to remove it."); return }
        when (tile) {
            is Tile.Live -> {
                val list = row.tiles.filterIsInstance<Tile.Live>().map { it.channel }
                play(row.title, row.id, list, list.indexOfFirst { it.streamId == tile.channel.streamId }.coerceAtLeast(0))
            }
            is Tile.Film -> screen = Screen.MovieDetail(tile.movie, screen)
            is Tile.Series -> screen = Screen.ShowDetail(tile.show, screen)
        }
    }

    fun play(title: String, rowId: String, channels: List<Channel>, index: Int) {
        val back = screen.let { s ->
            when (s) {
                is Screen.Player -> s.returnTo
                is Screen.Guide -> s.copy(returnTo = (s.returnTo as? Screen.Player)?.returnTo ?: s.returnTo)
                else -> s
            }
        }
        screen = Screen.Player(title, rowId, channels, index, back, Screen.Player.nextTune())
    }

    fun playVod(item: VodItem, startMs: Long) {
        screen = Screen.VodPlayer(item, startMs, screen)
    }

    /** Back from the live player: return focus to the channel that was last on screen. */
    fun closePlayer(p: Screen.Player, current: Channel) {
        when (val r = p.returnTo) {
            is Screen.Browse -> browseUi(r.tab).focusKey = "${p.rowId}|l:${current.streamId}"
            Screen.Search -> { searchUi.focusKey = "${p.rowId}|l:${current.streamId}"; searchOpenKeyboard = false }
            is Screen.Guide -> guideFocusStreamId = current.streamId
            else -> {}
        }
        screen = p.returnTo
    }

    /** "Open on the last channel" (1.12): tune the channel last watched, in its own category. False if it's gone or hidden. */
    fun openLastChannel(): Boolean {
        val id = channelEditsKey()?.let { LivePrefs.lastChannel(ctx, it) } ?: return false
        val g = visibleLive.firstOrNull { gr -> !ChannelEdits.isCustom(gr.category.id) && gr.channels.any { it.streamId == id } }
            ?: visibleLive.firstOrNull { gr -> gr.channels.any { it.streamId == id } } ?: return false
        play(g.category.name.titleCase(), "last", g.channels, g.channels.indexOfFirst { it.streamId == id })
        return true
    }

    /** Tune a channel by stream id (reminders), in its own category so Up and Down zap there. */
    fun tuneStream(streamId: String): Boolean {
        if (!me.proctor.shieldplayer.ui.ReminderUi.ready(creds != null, screen)) return false // never behind the PIN picker (M1)
        val g = visibleLive.firstOrNull { gr -> !ChannelEdits.isCustom(gr.category.id) && gr.channels.any { it.streamId == streamId } }
            ?: visibleLive.firstOrNull { gr -> gr.channels.any { it.streamId == streamId } } ?: return false
        play(g.category.name.titleCase(), "reminder", g.channels, g.channels.indexOfFirst { it.streamId == streamId })
        return true
    }

    fun openGuide(from: Screen, focusStreamId: String?) {
        guideFocusStreamId = focusStreamId
        screen = Screen.Guide(from)
    }

    companion object {
        const val FAVORITES = "favorites"
        const val RECENTS = "recents"
        const val CONTINUE = "continue"
        const val MY_LIST = "mylist"
        const val MY_MOVIES = "mymovies"
        const val MY_SHOWS = "myshows"
        const val NEW_EPISODES = "newepisodes"
        /** Id prefix for saved items this provider doesn't have. */
        const val MISSING = "missing:"
        const val MAX_SPORTS_CANDIDATES = 3_000
    }
}

/** "NEW RELEASES" -> "New Releases", "TV SHOWS - CURRENT" -> "TV Shows - Current"; keeps NFL, ESPN+, 24/7; leaves mixed case alone. */
fun String.titleCase(): String =
    if (this != uppercase()) this else split(' ').joinToString(" ") { w ->
        val letters = w.count { it.isLetter() }
        val acronym = (letters in 1..3 && w !in commonShortWords) || w.any { it == '+' || it.isDigit() }
        if (acronym) w else w.lowercase().replaceFirstChar { it.titlecase() }
    }

private val commonShortWords = setOf("NEW", "THE", "AND", "FOR", "OF", "TO", "IN", "ON", "ALL", "TOP", "BIG", "HOT", "OLD", "MY", "OUR", "BY", "A", "AT")

const val ASK_IDLE_HOURS = 4
