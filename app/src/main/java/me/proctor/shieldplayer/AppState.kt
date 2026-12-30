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
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import me.proctor.shieldplayer.sync.Perf
import me.proctor.shieldplayer.sync.Json
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.guide.GuideRepository
import me.proctor.shieldplayer.ui.ThemeId
import me.proctor.shieldplayer.ui.Themes
import me.proctor.shieldplayer.ui.UpdatePrefetch
import me.proctor.shieldplayer.ui.UpdateWords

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
    live?.let { plural(it, "channel") }, movies?.let { plural(it, "movie") }, series?.let { "%,d series".format(it) },
).joinToString("  \u00B7  ")

/** "1 channel", "2,345 channels" (1.17: UX review #11, no "1 channels"). */
fun plural(n: Int, one: String, many: String = one + "s"): String = "%,d %s".format(n, if (n == 1) one else many)

fun LibraryData.titleCount() = live.sumOf { it.channels.size } + movies.size + shows.size

data class BrowseRow(val id: String, val title: String, val tiles: List<Tile>, val style: RowStyle, val why: String? = null, val rowKey: String? = null,
    /** 1.14: the provider section behind a category row ('l', 'm' or 's' plus its name), for Hide this section and New. */
    val section: Pair<Char, String>? = null, val isNew: Boolean = false,
    /** 1.31: a row of its own cards (Coming Up, Leagues), drawn by the row itself; their keys, for focus restore. */
    val cards: List<String> = emptyList())

/** 1.22.2: for the Navigation entry and tests: rows built vs reused, and how long the last build took. */
object RowsStats {
    @Volatile var hits = 0; @Volatile var misses = 0; @Volatile var lastBuildMs = 0L
    /** Builds on the main thread, kept rows served while a background build ran, waits for one, background builds. */
    @Volatile var mainBuilds = 0; @Volatile var served = 0; @Volatile var waited = 0; @Volatile var background = 0
}

enum class Tab(val label: String) {
    HOME("Home"), LIVE("Live"), MOVIES("Movies"), SHOWS("Shows"), SPORTS("Sports"), GUIDE("Guide");
    companion object {
        /**
         * 1.22.2 (owner: "all five it is", fewer tabs): the top bar is Home, Movies, Shows and Live. Guide is a view inside
         * Live (one press), and Sports Now is reached from Live and from the sports row on Home; both stay destinations
         * (SPORTS and GUIDE) so every path into them keeps working, but neither is a tab any more. Nothing stored names a
         * tab, so there is nothing to migrate; "Guide as Home" is a layout and is unchanged.
         */
        val nav = listOf(HOME, MOVIES, SHOWS, LIVE)
        /** The tab the nav highlights for [tab]: the Guide and Sports Now views belong to Live. */
        fun navOf(tab: Tab?): Tab? = when (tab) { GUIDE, SPORTS -> LIVE; else -> tab }
    }
}

/**
 * 1.21 (cheap boxes): in Light mode (a low-RAM device, under 1.6 GB, or chosen) the rows column, when it composes the
 * next row ahead of time, composes only that row's first card instead of Compose's default two. Used for the column
 * only: a row has no lazy list inside it, so the setting would do nothing there (review 1.21-b N4).
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun lightListState(light: Boolean): LazyListState =
    if (light) LazyListState(prefetchStrategy = androidx.compose.foundation.lazy.LazyListPrefetchStrategy(nestedPrefetchItemCount = 1)) else LazyListState()

/** Remembered scroll and focus for one browse screen. */
class BrowseUi(val light: Boolean = false) {
    val column = lightListState(light)
    /** 1.47: the same for Grid and List, whose lines don't match the rows'. */
    val grid = lightListState(light)
    /**
     * Grid and List: the viewer went to the tabs, so focus on its way back to a card stops there. [left] counts it for a page
     * that is opening; [leftToken] is the last restore asked for before it (a menu or a panel that closed).
     */
    var left = 0; var leftToken = -1
    /** Where [focusKey] was in Grid and List: its row's place and its own in the row, for when that title is gone. */
    var gridAt: Triple<String, Int, Int>? = null
    /**
     * 1.48 (Shield): when a menu, a panel or a page goes away with the focus in it, Android gives focus to the first thing it
     * finds (the first card, or the tabs) before it's put back. That isn't the viewer: from [hold] until the next key press,
     * focus that lands by itself changes neither [focusKey] nor [leftToken].
     */
    private var heldAt = -1
    /** 1.49.2: focus in a sports row is on its "All sports now" card, not on a channel. */
    var onAllSports = false
    fun hold() { heldAt = me.proctor.shieldplayer.ui.looks.RemoteIdle.presses }
    fun viewers() = heldAt != me.proctor.shieldplayer.ui.looks.RemoteIdle.presses
    /** The viewer was last on a card of Grid or List, not on the tabs. */
    var onPage = false
    val rows = HashMap<String, LazyListState>()
    var focusKey: String? = null
    /** 1.22.2: the row that has focus (null on the hero, the nav or a menu): the other rows' titles dim (Prime Video). */
    var focusRow by androidx.compose.runtime.mutableStateOf<String?>(null)
    /** 1.20 (review B B2): the tab's last built "On Netflix" ... rows, spliced in while a new build runs and on return. */
    var serviceRows: List<BrowseRow> = emptyList()
}

/**
 * gc-fix: Sports Now's last lists, chip, focused card and scroll, kept here so Back from the player shows them at
 * once (no black screen, no reload) while the screen refreshes in the background.
 */
class SportsUi {
    var now by mutableStateOf<List<SportsItem>>(emptyList())
    var soon by mutableStateOf<List<SportsItem>>(emptyList())
    var idle by mutableStateOf<List<Pair<Channel, String?>>>(emptyList())
    var games by mutableStateOf<List<me.proctor.shieldplayer.game.Game>>(emptyList())
    var loaded by mutableStateOf(false)
    var chip by mutableStateOf<SportTag?>(null)
    var updatedAt by mutableStateOf(0L)
    /** 1.49.1: the programmes on now that are reruns ([AppState.rerunsIn]), and the On now row's order while it's open. */
    var reruns by mutableStateOf<Set<String>>(emptySet())
    var order: List<String> = emptyList()
    var focusKey: String? = null
    /** The card that has focus now (key, in the On now row) and its place, so a refresh that removes it can refocus. */
    var focusedCard: Pair<String, Boolean>? = null
    var focusedIndex = -1
    var lostFocusAt by mutableStateOf(-1)
    var lostRowLive = true
    val column = LazyListState()
    val nowRow = LazyListState()
    val soonRow = LazyListState()
    fun clear() { now = emptyList(); soon = emptyList(); idle = emptyList(); games = emptyList(); loaded = false; chip = null; focusKey = null; reruns = emptySet(); order = emptyList() }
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
    /** "Who's watching?" */
    data object Profiles : Screen
    /** 1.39: the first-run guide (FirstRunUi.kt); where it is lives in [AppState.guide1]. */
    data object FirstRun : Screen
    /** 1.45: Bring your favorites, opened from Settings (the guide's step draws the same screen itself). */
    data object BringFavorites : Screen
    /** 1.31: a league's page (Schedule, Standings, Leaders), opened from Live's Leagues row. */
    data class League(val league: me.proctor.shieldplayer.game.SportLeague, val returnTo: Screen) : Screen
    /** 1.34: the Fantasy page (Matchup, Standings), opened from the Fantasy tile first in Live's Leagues row. */
    data class Fantasy(val returnTo: Screen) : Screen
    /** 1.41: one football game's page (score, stats, leaders, scoring, highlights), opened from its league page. */
    data class Game(val fixture: me.proctor.shieldplayer.game.Fixture, val league: me.proctor.shieldplayer.game.SportLeague, val returnTo: Screen) : Screen
}

/** All app state in one place. UI scroll and focus positions live here too so they survive screen changes. */
class AppState(private val ctx: Context, private val scope: CoroutineScope) {
    private var screenState by mutableStateOf<Screen>(Screen.Loading)
    /**
     * The screen. Review 1.21 S2: a pending row jump or View options ask belongs to the screen it was made on; any
     * screen change (a tab, a title, Search) drops it, so the panel never opens by itself later somewhere else.
     */
    var screen: Screen
        get() = screenState
        set(v) { if (v != screenState) { rowJump = false; viewOptionsAsk = false; closePregame()
            if (v !is Screen.Profiles) profilesBack = null
            if (v !is Screen.BringFavorites && v !is Screen.FirstRun) closeBring() } // 1.45: leaving it, any way, drops it
            val played = isPlayer(screenState); screenState = v
            if (played && !isPlayer(v)) guide.check() } // 1.49.2: a refresh that waited for the movie or the channel
    /** 1.48: where Back on "Who's watching?" goes, when someone opened it (with the Settings section it was opened from). */
    private var profilesBack: Pair<Screen, SettingsMenu.Section?>? = null
    fun openProfiles(section: SettingsMenu.Section? = null) { val from = screen; screen = Screen.Profiles; profilesBack = from to section }
    /** Not when the TV asks by itself (the app opened, a PIN, or the person was removed): then somebody has to be picked. */
    val canLeaveProfiles: Boolean get() = profilesBack != null && profiles.any { it.id == sync.currentProfile }
    private fun isPlayer(s: Screen) = s is Screen.Player || s is Screen.VodPlayer
    fun leaveProfiles() {
        val (to, section) = profilesBack ?: return
        if (to is Screen.Settings) SettingsMenu.openOn = section
        guide1.awaitingProfiles = false
        screen = to
    }
    /** 1.48: the laptop setup page is open (moving off the screen would close it under the person using it). */
    var setupPageOpen by mutableStateOf(false)
    /** A person with a PIN this TV was matched to: their PIN is asked before anything else. */
    private var pinDue: String? = null
    private var whoJob: Job? = null
    /** 1.48: the person in use is gone (or has a PIN nobody typed yet): "Who's watching?", once nothing is playing and no guide or setup page is up. */
    private fun askWho() {
        if (whoJob?.isActive == true) return
        whoJob = scope.launch(Dispatchers.Main.immediate) {
            androidx.compose.runtime.snapshotFlow { !setupPageOpen && joinAskState == null && screen.let { it !is Screen.Player && it !is Screen.VodPlayer && it !is Screen.FirstRun && google.step == null &&
                it !is Screen.Login && it !is Screen.Loading && it !is Screen.Profiles } }.first { it }
            if (profiles.none { it.id == sync.currentProfile } || pinDue == sync.currentProfile) screen = Screen.Profiles
        }
    }
    /** 1.48: "Things were added here by someone who was removed. Add them to [name]?": asked once, after somebody is picked. */
    data class LeftoverAsk(val profileId: String, val name: String)
    private var leftoverAskState by mutableStateOf<LeftoverAsk?>(null)
    /** The question, on a screen where it isn't in the way. */
    val leftoverAsk: LeftoverAsk? get() = leftoverAskState?.takeIf { screen is Screen.Browse || screen is Screen.Settings || screen is Screen.Search }
    private fun offerLeftovers() {
        val p = profiles.firstOrNull { it.id == sync.currentProfile } ?: return
        leftoverAskState = if (sync.leftovers() > 0) LeftoverAsk(p.id, p.name) else null
    }
    fun answerLeftovers(add: Boolean) {
        val a = leftoverAskState ?: return
        leftoverAskState = null
        if (a.profileId != sync.currentProfile) return // somebody else was picked meanwhile: they're asked instead
        if (!add) { sync.leaveLeftovers(); return }
        sync.adoptLeftovers(a.profileId); refreshLibrary(); rowsVersion++
        showToast("Added to ${a.name}'s lists")
    }
    /** The pre-Looks theme an old install picked (no longer set anywhere; [MainActivity] reads it on Guide as Home). */
    val themeId: ThemeId = Themes.parse(Prefs.theme(ctx))
    var creds by mutableStateOf<Credentials?>(null)
        private set
    var account by mutableStateOf(AccountInfo(1))
        private set
    var library by mutableStateOf(LibraryData(emptyList(), emptyList(), emptyList(), emptyList(), emptyList()))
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
    /** 1.31: seasons the provider has episodes for, per show id, learned when a show page opens or the episode watcher checks it. */
    private var seasonsSeen by mutableStateOf<Map<String, Int>>(emptyMap())
    private fun learnSeasons(show: Show, info: SeriesInfo) {
        val n = info.seasons.count { it > 0 }.takeIf { it > 0 } ?: info.seasons.size
        if (n > 0 && seasonsSeen[show.id] != n) seasonsSeen = seasonsSeen + (show.id to n)
    }
    /** The provider's season count for [show], or null when this TV hasn't seen its episode list (then TMDB's is used). */
    fun providerSeasons(show: Show): Int? = seasonsSeen[show.id]
        ?: lib?.latestCodes(show)?.mapNotNull { me.proctor.shieldplayer.sync.NewEpisodes.parse(it)?.first }?.filter { it > 0 }?.distinct()?.size?.takeIf { it > 0 }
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
    /** 1.21 (basic remote audit): Hold OK on a card opens the View panel the Menu key opens (a Fire TV remote has no Menu). */
    var viewOptionsAsk by mutableStateOf(false)
    fun profileColor(p: me.proctor.shieldplayer.sync.Profile? = profile): Long = p?.colorOr(profiles.indexOfFirst { it.id == p.id }) ?: 0xFF7A8794
    /** "Robin's My Movies" once two or more people use the app. */
    fun owned(title: String) = profile?.takeIf { profiles.size > 1 }?.let { "${it.name}'s $title" } ?: title
    /** Who's watching on open: "always", "idle" (after [ASK_IDLE_HOURS] hours away), or "never" (use the last profile). */
    var askProfileOnOpen: String
        get() = ctx.getSharedPreferences("profiles", android.content.Context.MODE_PRIVATE).getString("ask", "always") ?: "always"
        set(v) { ctx.getSharedPreferences("profiles", android.content.Context.MODE_PRIVATE).edit().putString("ask", v).apply(); rowsVersion++ }
    fun markActive() = ctx.getSharedPreferences("profiles", android.content.Context.MODE_PRIVATE).edit().putLong("active", System.currentTimeMillis()).apply()
    /** 1.48: the last person was removed and nobody has been picked since: asked at every start until somebody is, whatever the setting. */
    private var mustAsk: Boolean
        get() = ctx.getSharedPreferences("profiles", android.content.Context.MODE_PRIVATE).getBoolean("must_ask", false)
        set(v) { if (v != mustAsk) ctx.getSharedPreferences("profiles", android.content.Context.MODE_PRIVATE).edit().putBoolean("must_ask", v).apply() }
    private fun shouldAskProfile(): Boolean {
        if (mustAsk) return true
        if (profile?.pin?.isNotEmpty() == true) return true
        if (profiles.size < 2) return false
        val away = System.currentTimeMillis() - ctx.getSharedPreferences("profiles", android.content.Context.MODE_PRIVATE).getLong("active", 0)
        return when (askProfileOnOpen) { "never" -> false; "idle" -> away > ASK_IDLE_HOURS * 3_600_000L; else -> true }
    }
    /** Light mode (smaller images, simpler motion): automatic unless overridden in Settings. */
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
        if (screen is Screen.Player || screen is Screen.VodPlayer) screen = Screen.Browse(Tab.HOME)
        showToast("Sleep timer: playback stopped")
    }

    // ---- updates
    val updater = Updater(ctx)
    var updateAvailable by mutableStateOf<Updates.Release?>(null)
        private set
    fun checkUpdates(force: Boolean = false) {
        if (me.proctor.shieldplayer.preview.Preview.active) return // 1.37: no update check in preview (zero network)
        if (!force && !updater.dueForCheck()) return
        scope.launch { updateAnswer(withContext(Dispatchers.IO) { updater.check() }, force) }
    }
    /** [asked]: Check now was pressed, so every answer is said (it was silent with nothing newer, and offline). */
    internal fun updateAnswer(a: Updater.Answer, asked: Boolean) {
        when (a) {
            is Updater.Answer.Newer -> { updateAvailable = a.release; showToast("Update available: ${a.release.version}"); prefetchUpdate(a.release) }
            Updater.Answer.Current -> { updateAvailable = null; if (asked) showToast("You're up to date (${BuildConfig.VERSION_NAME})") }
            Updater.Answer.OwnBuild -> { updateAvailable = null; if (asked) showToast(Updater.OWN_BUILD) }
            Updater.Answer.Failed -> if (asked) showToast("Couldn't check for updates. Check this TV's internet and try again.")
        }
    }
    /** 1.25: true once the update is downloaded and checked, so the Home button installs at once. */
    var updateReady by mutableStateOf(false)
        private set
    private var prefetchJob: kotlinx.coroutines.Job? = null
    /**
     * 1.25: downloads [r] in the background so pressing Update installs right away. Waits while anything is playing (a
     * stream comes first), one at a time, one try per check. A failure is quiet: the button then downloads as before.
     */
    private fun prefetchUpdate(r: Updates.Release) {
        if (prefetchJob?.isActive == true) return
        prefetchJob = scope.launch {
            while (UpdatePrefetch.waitForPlayback(screen)) kotlinx.coroutines.delay(30_000)
            if (updateAvailable != r || updateBusy) return@launch
            val (f, _) = withContext(Dispatchers.IO) { runCatching { updater.prepare(r) }.getOrElse { null to null } }
            if (updateAvailable == r) updateReady = f != null
        }
    }
    /** The last update attempt's result, shown under the Updates section (toasts are easy to miss). */
    var updateMessage by mutableStateOf<String?>(null)
    /** 1.24 Home chip: true while a download is running, so a second press doesn't start a second one. */
    var updateBusy by mutableStateOf(false)
        private set
    fun installUpdate() {
        val r = updateAvailable ?: return
        if (updateBusy) return
        updateBusy = true
        updateMessage = UpdateWords.pressed(r.version, updateReady)
        showToast(updateMessage!!)
        scope.launch {
            prefetchJob?.let { it.cancel(); it.join() } // never two downloads of the same file
            val m = try { withContext(Dispatchers.IO) { updater.downloadAndInstall(r) } } finally { updateBusy = false; updateReady = false }
            updateMessage = m; showToast(m)
        }
    }

    // ---- lineup trimming (per profile)
    var lineup by mutableStateOf(Lineup.NONE)
        private set
    fun applyLineup(r: Lineup.Rules) {
        lib?.let { l ->
            if (r.toJson() != lineup.toJson() || l.lineup() == null) l.setLineup(r.toJson())
            if (r.hideJson() != lineup.hideJson() || l.lineupHide() == null) l.setLineupHide(r.hideJson())
            if (r.showJson() != lineup.showJson()) l.setLineupShow(r.showJson())
        }
        lineup = r; rebuildCaches(); clearKeptRows(); rowsVersion++ // recheck S1: a hide never shows the old rows
    }
    fun allCategoryNames(): List<String> = (library.live.map { it.category.name } + library.movieCats.map { it.name } + library.showCats.map { it.name }).distinct()

    // ---- watched
    fun watchedCodes(show: Show) = lib?.watchedCodes(show).orEmpty()
    fun setWatched(show: Show, codes: Collection<String>, watched: Boolean) { lib?.setWatched(show, codes, watched); showWatchedCache.clear(); refreshLibrary(); rowsVersion++ }
    /** 1.17: every known episode of [show] watched by this profile (cached until watched state changes). */
    fun showFullyWatched(show: Show): Boolean = showWatchedCache.getOrPut(show.id) { lib?.showFullyWatched(show) == true }
    private val showWatchedCache = HashMap<String, Boolean>()
    /** The show page saw the whole episode list: remembered so rows can badge a fully watched show. */
    fun rememberEpisodeList(show: Show, codes: List<String>) { lib?.saveEpisodeList(show, codes); showWatchedCache.remove(show.id) }
    fun movieWatched(m: Movie) = lib?.movieWatched(m) == true
    fun setMovieWatched(m: Movie, w: Boolean) { lib?.setMovieWatched(m, w); refreshLibrary(); rowsVersion++ }

    // ---- report a problem: to the hub, or a one-time local download link (QR)
    var reportUrl by mutableStateOf<String?>(null)
        private set
    private var reportServer: me.proctor.shieldplayer.sync.MiniHttp? = null
    fun reportProblem(where: String) {
        if (me.proctor.shieldplayer.preview.Preview.active) { showToast("Reports are off in the preview."); return } // 1.37: no hub, no local server
        val json = ProblemReport.build(ctx, this, where)
        scope.launch {
            if (withContext(Dispatchers.IO) { ProblemReport.sendToHub(this@AppState, json) }) showToast("Report sent to your hub. Thanks.")
            else ProblemReport.serveLocally(json) { srv, url -> reportServer?.stop(); reportServer = srv; reportUrl = url }
        }
    }
    fun closeReport() { reportServer?.stop(); reportServer = null; reportUrl = null }

    // ---- layouts, View options and the custom setup file (all per profile, synced)
    var layout by mutableStateOf(LayoutStyle.LOOK)
        private set
    /** 1.17: the profile's Look and accent (null until chosen; then the Look's default applies). */
    var lookPrefs by mutableStateOf<LookPrefs?>(null)
        private set
    val legacyInstall: Boolean by lazy { Prefs.legacyInstall(ctx) }
    val look: LookId get() = lookPrefs?.look ?: LookId.CINEMATIC
    val accent: AccentId get() = (lookPrefs ?: LookPrefs()).accent
    /** Whether the Look's palette and shell apply (Looks.lookActive). */
    val lookActive: Boolean get() = Looks.lookActive(layout, lookPrefs != null, legacyInstall)
    /** 1.46: Settings > Sports and scores > Betting on this TV (this TV only). */
    var betting by mutableStateOf(Prefs.betting(ctx))
        private set
    fun chooseBetting(b: me.proctor.shieldplayer.game.Betting) { Prefs.setBetting(ctx, b); betting = b }
    /** Settings > Appearance: pick a Look. Guide-as-Home stays. */
    fun chooseLook(l: LookId) {
        val p = (lookPrefs ?: LookPrefs()).copy(look = l)
        sync.store.put(pkey("cfg/look"), p.toJson()); lookPrefs = p
        browseUis.clear(); rowsVersion++
    }
    /** 1.19: Settings > Appearance > Size (Compact by default). A classic layout keeps Comfortable. */
    val uiSize: UiSize get() = if (!lookActive) UiSize.COMFORTABLE else (lookPrefs ?: LookPrefs()).size
    fun chooseSize(s: UiSize) {
        val p = (lookPrefs ?: LookPrefs()).copy(size = s)
        sync.store.put(pkey("cfg/look"), p.toJson()); lookPrefs = p
        browseUis.clear(); rowsVersion++
    }
    /** 1.22: the pinned hero (default) or 1.21's slide-away hero, per profile, stored with the Look. */
    val heroMode: HeroMode get() = (lookPrefs ?: LookPrefs()).hero
    fun chooseHeroMode(m: HeroMode) {
        val p = (lookPrefs ?: LookPrefs()).copy(hero = m)
        sync.store.put(pkey("cfg/look"), p.toJson()); lookPrefs = p
        browseUis.clear(); rowsVersion++
    }
    fun chooseAccent(a: AccentId) {
        val p = (lookPrefs ?: LookPrefs()).withAccent(a)
        sync.store.put(pkey("cfg/look"), p.toJson()); lookPrefs = p
        // 1.48: a custom setup file's color covers the accent, so picking one here lets it go (the pick used to do nothing).
        customConfig?.takeIf { it.accent != null }?.let { saveConfig(it.copy(accent = null)) }
    }
    /** Key hints (keycaps): the first few app starts only, unless turned on or off in Settings > Advanced. */
    var hintsVisible by mutableStateOf(Prefs.hintsVisible(ctx))
        private set
    private var hintModeState by mutableStateOf(Prefs.hintMode(ctx))
    var hintMode: String
        get() = hintModeState
        set(v) { Prefs.setHintMode(ctx, v); hintModeState = v; hintsVisible = Prefs.hintsVisible(ctx) }
    var customConfig by mutableStateOf<CustomSetup.Config?>(null)
        private set
    private fun pkey(k: String) = "p/${sync.currentProfile}/$k"
    /** "v": 17 marks a choice made in 1.17 or later (Looks.resolveLayout). */
    fun chooseLayout(l: LayoutStyle) { sync.store.put(pkey("cfg/layout"), Json.obj("layout" to l.name, "v" to 17)); layout = l; browseUis.clear(); rowsVersion++ }
    fun viewOptions(screen: String): ViewOptions = ViewOptions.parse(sync.store.get(pkey("view/$screen"))?.value)
    fun setViewOptions(screen: String, v: ViewOptions) { sync.store.put(pkey("view/$screen"), v.toJson()); rowsVersion++ }
    private fun loadLayoutPrefs() {
        val stored = sync.store.value(pkey("cfg/layout"))
        val r = Looks.resolveLayout(Json.s(stored, "layout"), (Json.l(stored, "v") ?: 0) >= 17, Prefs.theme(ctx))
        layout = r.layout
        lookPrefs = Looks.parse(sync.store.get(pkey("cfg/look"))?.value)
        if (r.fromClassic) {
            // 1.17 cuts: a classic layout moves to Cinematic with its default accent, once (then it's stored as the Look).
            val p = LookPrefs()
            sync.store.put(pkey("cfg/look"), p.toJson()); lookPrefs = p
            sync.store.put(pkey("cfg/layout"), Json.obj("layout" to LayoutStyle.LOOK.name, "v" to 17))
        }
        customConfig = sync.store.get(pkey("home/config"))?.value?.let { CustomSetup.parse(it).config }
    }
    /** Settings: hide or move a Home row. */
    fun setHomeRows(rows: List<CustomSetup.Row>) =
        saveConfig((customConfig ?: CustomSetup.Config(null, emptyList(), emptyList(), emptyList(), null, null, null)).copy(rows = rows))
    private fun saveConfig(c: CustomSetup.Config) { sync.store.put(pkey("home/config"), CustomSetup.export(c)); customConfig = c; rowsVersion++ }
    /** Settings > Home rows: the rows that can be on Home, in order. */
    fun homeRowList(): List<CustomSetup.Row> = HomePlan.settingsRows(HomePlan.fullOrder(customConfig?.rows), homePins.keys)
    /** Hide or Show. 1.48: hiding a pinned row unpins it too (a pin wins over Hide, so Hide did nothing). */
    fun showHomeRow(id: String, on: Boolean) {
        val pinned = id in homePins
        setHomeRows(HomePlan.fullOrder(customConfig?.rows).map { if (it.id == id) it.copy(visible = on) else it })
        if (!on && pinned) { unpinRow(id); if (id in HomePlan.OFF_HOME) showToast("${HomePlan.NAMES[id]} isn't a Home row any more, so it's gone from this list too") }
    }
    fun moveHomeRowUp(id: String) = setHomeRows(HomePlan.moveUp(HomePlan.fullOrder(customConfig?.rows), id, homePins.keys))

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
    /** 1.48: the standard Home again: order, hidden rows, pins and what it learned. Your Teams stays for someone who watches them; custom rows stay. */
    fun resetHome() {
        val ls = learning() ?: return
        ls.reset(keepPins = false)
        learned = HomeLearning.State(teamsAllowed = HomeLearning.hasTeamHistory(ls.history(), System.currentTimeMillis())).also { ls.saveState(it) }
        homePins = emptyMap()
        if (customConfig?.rows?.isNotEmpty() == true) setHomeRows(emptyList())
        rowsVersion++; showToast("Home is back to standard")
    }
    /** Category names like "ACTION MOVIES" or "EN | Crime" as a genre. */
    private fun genreOf(category: String): String? = category.substringAfterLast('|').replace(Regex("(?i)\\b(movies?|films?|vod|4k|hd|new)\\b"), "").trim()
        .lowercase().replaceFirstChar { it.uppercase() }.takeIf { it.length in 3..24 }
    fun noteLiveWatch(c: Channel) {
        val title = guide.nowNext(c, System.currentTimeMillis() / 1000)?.now?.title ?: return
        val teams = me.proctor.shieldplayer.sync.Teams.selected(sync.store).map { k -> TeamMatch.words(k, me.proctor.shieldplayer.sync.Teams.ALL[k]) }
        if (teams.any { TeamMatch.theirs(title, it, null, categoryName(c.categoryId), c.name) }) learning()?.recordFinished(HomeLearning.Finished('l', c.streamId + "@" + System.currentTimeMillis() / HomeLearning.DAY, title, null, true, System.currentTimeMillis()))
    }

    /** 1.23: a US feed (UsFeeds), and the ranking hook for US-league games when the setting is on (else null). */
    fun usFeed(c: Channel): Boolean = UsFeeds.isUs(c.name, categoryName(c.categoryId))
    fun usRank(): ((Channel) -> Boolean)? = if (Prefs.preferUsSports(ctx)) ::usFeed else null

    /** Your Teams' game cards: channel -> the team key whose game it is (for ESPN logos and records). 1.22.2: from the sports tick. */
    val gameTeams: Map<String, String> get() = sports.gameTeams

    /** Team games on now ([soonSec] = 0) or starting within [soonSec]: channel -> programme title, live first. */
    fun teamGames(soonSec: Long = 0): List<Pair<Channel, String>> = teamGamesBoth(soonSec).let { if (soonSec > 0) it.second else it.first }

    // ---------------------------------------------------------------- 1.22.2 review B-B1: sports rows on their own tick

    /**
     * The rows that change with the clock (Your Teams, Sports Now, the Featured game) are worked out once a minute off the
     * main thread, single flight, and kept here with their own [sportsVersion]. They're spliced into Home and Live as the
     * screen shows ([withSports]); a change never bumps [rowsVersion], so the kept tab rows stay kept.
     */
    data class SportsRows(val teamsLive: List<Pair<Channel, String>> = emptyList(), val teamsSoonOrLive: List<Pair<Channel, String>> = emptyList(),
                          val now: List<SportsItem> = emptyList(), val gameTeams: Map<String, String> = emptyMap(),
                          /** 1.49.2: the programme behind each Your Teams card, by channel. */
                          val teamItems: Map<String, SportsItem> = emptyMap()) {
        /** 1.51: without what has ended by [nowSec]: worked out before the TV slept, these are from another evening. */
        fun still(nowSec: Long): SportsRows {
            fun on(p: Pair<Channel, String>) = teamItems[p.first.streamId]?.let { it.stop > nowSec } != false
            val live = teamsLive.filter(::on); val soon = teamsSoonOrLive.filter(::on); val ids = soon.mapTo(HashSet()) { it.first.streamId }
            return if (soon.size == teamsSoonOrLive.size && live.size == teamsLive.size && now.all { it.stop > nowSec }) this
                else SportsRows(live, soon, now.filter { it.stop > nowSec }, gameTeams.filterKeys { it in ids }, teamItems.filterKeys { it in ids })
        }
        /** What the rows show: a new value only when one of these changes. */
        fun sig() = listOf(teamsLive.map { it.first.streamId + it.second }, teamsSoonOrLive.map { it.first.streamId + it.second + teamItems[it.first.streamId]?.start }, now.map { it.channel.streamId })
    }
    var sports by mutableStateOf(SportsRows()); private set
    var sportsVersion by mutableIntStateOf(0); private set
    private val sportsBusy = java.util.concurrent.atomic.AtomicBoolean(false)

    /** When the rows were last worked out. */
    @Volatile private var sportsAt = 0L
    /**
     * 1.51: the app is on screen again. The minute's tick rests meanwhile, and used to leave last night's rows up, a finished game as LIVE among them, until it came round.
     * What has ended goes at once, and the look starts now. (While the tick runs nothing is taken out early: the next programme takes its card's place in one step.)
     */
    fun sportsBack() { if (System.currentTimeMillis() - sportsAt > SPORTS_OLD_MS) publishSports(sports.still(System.currentTimeMillis() / 1000)); sportsKick() }

    /** Works the sports rows out again (off the main thread); at most one pass in flight. */
    @Volatile private var sportsAgain = false
    fun sportsKick() {
        // Recheck N3: not while a player is up; a kick that arrives during a pass runs once more after it.
        if (creds == null || screen is Screen.Player || screen is Screen.VodPlayer) return
        if (!sportsBusy.compareAndSet(false, true)) { sportsAgain = true; return }
        sportsAgain = false
        scope.launch(Dispatchers.Main.immediate) {
            try {
                val r = withContext(Dispatchers.Default) { catchingNotCancel {
                    val found = teamHits(3600); var t = teamRows(found); if (readTeamBoards(t)) t = teamRows(found)
                    t.copy(now = liveOnly(sportsNow().first))
                }.getOrNull() }
                if (r != null) { publishSports(r); sportsAt = System.currentTimeMillis() }
                sportsLooked = true
            } finally { sportsBusy.set(false); if (sportsAgain) sportsKick() }
        }
    }
    /**
     * 1.49.2: the scoreboards of the leagues their teams are on in, so a finished game isn't "Live now". Only while Home or Live
     * is up with such a card (which reads the same boards itself), at most once a minute each; 2 s for them, and a slower one
     * counts from the next look. False: nothing to ask.
     */
    private suspend fun readTeamBoards(t: SportsRows): Boolean {
        val tab = (screen as? Screen.Browse)?.tab
        if (me.proctor.shieldplayer.preview.Preview.active || !learned.teamsAllowed || tab != Tab.HOME && tab != Tab.LIVE) return false
        val leagues = t.teamsLive.mapNotNullTo(HashSet()) { (c, _) -> t.gameTeams[c.streamId]?.let { me.proctor.shieldplayer.game.League.ofTeamKey(it) } }
        if (leagues.isEmpty()) return false
        val reads = leagues.map { l -> scope.launch(Dispatchers.IO) { runCatching { me.proctor.shieldplayer.game.GameData.scoreboard(l, 60_000) } } }
        kotlinx.coroutines.withTimeoutOrNull(2_000) { reads.forEach { it.join() } }
        return true
    }
    private fun publishSports(r: SportsRows) { if (r.sig() != sports.sig() || r.gameTeams != sports.gameTeams) { sports = r; sportsVersion++ } }
    /** Sports Now's own minute tick hands its list over ([liveOnly]), so Home and Live show the same games. */
    fun publishSportsNow(n: List<SportsItem>) { if (n.map { it.channel.streamId } != sports.now.map { it.channel.streamId }) publishSports(sports.copy(now = n)) }
    private var sportsTick: Job? = null
    private fun startSportsTick() {
        if (sportsTick?.isActive == true) return
        // 1.31: the same minute flips schedule cards (Coming Up, a league page) to LIVE and Final.
        sportsTick = scope.launch { while (true) { if (me.proctor.shieldplayer.game.GameData.foreground) { sportsKick(); liveKick() }; delay(60_000) } }
    }

    /** [rows] (kept) with this minute's sports rows put in: Home's slots and Featured game, Live's first two rows. Pure. */
    fun withSports(tab: Tab, rows: List<BrowseRow>, sp: SportsRows = sports): List<BrowseRow> {
        val visible = visibleChannelIds
        fun teamsRow(id: String) = sp.teamsSoonOrLive.filter { it.first.streamId in visible }.takeIf { it.isNotEmpty() && learned.teamsAllowed }
            ?.let { liveRow(id, if (sp.teamsLive.isNotEmpty()) "Your Teams \u00B7 Live now" else "Your Teams \u00B7 Starting soon", it.map { p -> p.first }) }
        fun sportsRow(id: String, title: String) = sp.now.filter { it.channel.streamId in visible }.takeIf { it.isNotEmpty() }?.let { liveRow(id, title, it.map { s -> s.channel }) }
        return when (tab) {
            Tab.HOME -> rows.mapNotNull { r ->
                when (r.id) {
                    "home:teams" -> teamsRow("home:teams")?.copy(rowKey = r.rowKey)
                    "home:sports" -> sportsRow("home:sports", "Sports Now")?.copy(rowKey = r.rowKey)
                    "home:featured" -> if (sp.teamsLive.isNotEmpty() && learned.teamsAllowed) r.copy(tiles = listOf(Tile.Live(sp.teamsLive.first().first))) else r.takeIf { it.tiles.isNotEmpty() }
                    else -> r
                }
            }
            // 1.31: Coming Up (their teams' next games) under Your Teams, then the Leagues row, then Sports on Now.
            Tab.LIVE -> listOfNotNull(teamsRow("live:teams"), comingUpRow(), leaguesRow(), sportsRow("live:sports", "Sports on Now")) + rows
            else -> rows
        }
    }

    /**
     * (on now, on now or starting within [soonSec]) in one pass over the lineup. Garage 1.17: Home asked twice, each a
     * guide lookup per channel, about a third of a 1.6 s stall on opening Home on the Shield. No teams: no lookups.
     */
    private fun teamGamesBoth(soonSec: Long): Pair<List<Pair<Channel, String>>, List<Pair<Channel, String>>> = teamRows(teamHits(soonSec)).let { it.teamsLive to it.teamsSoonOrLive }

    /** A programme that names one of their teams, and the team's key. */
    private class TeamHit(val item: SportsItem, val key: String)

    /** 1.22.2: no state written (it runs off the main thread). Per channel: what's on, and what starts within [soonSec]. */
    private fun teamHits(soonSec: Long): List<Pair<TeamHit?, TeamHit?>> {
        val now = System.currentTimeMillis() / 1000
        val teams = me.proctor.shieldplayer.sync.Teams.selected(sync.store).map { k -> k to TeamMatch.words(k, me.proctor.shieldplayer.sync.Teams.ALL[k]) }
        if (teams.isEmpty()) return emptyList()
        // The scoreboards as last read: a game both of whose sides this programme names.
        fun onBoard(c: Channel, e: EpgEntry) = GameGroups.gameFor(SportsItem(c, SportTag.OTHER, e.title, e.start, e.stop, true, true, null), me.proctor.shieldplayer.game.GameData.cached()) != null
        // (Most titles name no team, and for those nothing more is looked up.)
        fun hit(c: Channel, e: EpgEntry?): TeamHit? = e?.let { teams.firstOrNull { t -> TeamMatch.mentions(e.title, t.second) && TeamMatch.theirs(e.title, t.second, guide.categoryAt(c, e.start), categoryName(c.categoryId), c.name) { onBoard(c, e) } } }?.takeIf { !SportsDetect.isFiller(e!!.title) }?.let { (k, _) ->
            val cat = categoryName(c.categoryId)
            val (tag, event) = SportsDetect.classify(cat, e.title, null, c.name) ?: (SportTag.OTHER to SportsDetect.isEvent(e.title, null))
            TeamHit(SportsItem(c, tag, e.title, e.start, e.stop, event, true, cat), k)
        }
        val found = ArrayList<Pair<TeamHit?, TeamHit?>>()
        for (g in visibleLive) for (c in g.channels) {
            val nn = guide.nowNext(c, now) ?: continue
            val on = hit(c, nn.now); val next = hit(c, nn.next?.takeIf { soonSec > 0 && it.start - now in 0..soonSec })
            if (on != null || next != null) found += on to next
        }
        return found
    }

    /**
     * The teams' part of [SportsRows]. 1.49.2: what's on goes through [liveOnly], as Sports on Now does, so a finished game or a rerun isn't here;
     * that channel can still have their next game, starting soon. Reads nothing.
     */
    private fun teamRows(found: List<Pair<TeamHit?, TeamHit?>>): SportsRows {
        if (found.isEmpty()) return SportsRows()
        val now = System.currentTimeMillis() / 1000
        val live = ArrayList<Pair<Channel, String>>(); val soon = ArrayList<Pair<Channel, String>>()
        val keys = HashMap<String, String>(); val items = HashMap<String, SportsItem>()
        val ids = liveOnly(found.mapNotNull { it.first?.item }.distinctBy { it.channel.streamId }).mapTo(HashSet()) { me.proctor.shieldplayer.game.RerunJudge.id(it) }
        val boards = me.proctor.shieldplayer.game.GameData.cached()
        fun isOn(i: SportsItem) = me.proctor.shieldplayer.game.RerunJudge.id(i) in ids && SportsBadge.of(true, i.event, i.title, false, i.start, now).first != SportsBadge.Kind.REPLAY
        // The game again, later on the same channel, isn't one to wait for; said once, it holds when the board goes quiet. (A second game
        // that day is on the board as its own.)
        fun toCome(i: SportsItem): Boolean {
            val g = GameGroups.gameFor(i, boards) ?: return !reruns.knows(i)
            val over = g.final && !me.proctor.shieldplayer.game.GameData.stillOn(g.id, panelDelayMs(i.channel)); reruns.game(listOf(i), over); return !over
        }
        for ((on, next) in found) {
            val h = on?.takeIf { isOn(it.item) }?.also { live += it.item.channel to it.item.title }
                ?: next?.takeIf { toCome(it.item) }?.also { soon += it.item.channel to it.item.title } ?: continue
            keys.putIfAbsent(h.item.channel.streamId, h.key); items.putIfAbsent(h.item.channel.streamId, h.item)
        }
        // 1.23: their teams' games are US-league games: US channels first when the setting is on (stable otherwise).
        // 1.26.1: and a non-US channel is dropped when a US channel has that team's game (a wrong guide listing abroad).
        val us = usRank()
        val all = (live + soon).distinctBy { it.first.streamId }
        val usFor: ((Pair<Channel, String>) -> Boolean)? = us?.let { f -> { p: Pair<Channel, String> -> f(p.first) } }
        val kept = TeamMatch.preferUs(all, { keys[it.first.streamId] }, usFor).map { it.first.streamId }.toSet()
        fun ordered(l: List<Pair<Channel, String>>) = l.filter { it.first.streamId in kept }.let { k -> if (us == null) k else k.sortedBy { if (us(it.first)) 0 else 1 } }
        return SportsRows(ordered(live.distinctBy { it.first.streamId }).take(20), (ordered(live.distinctBy { it.first.streamId }) + ordered(soon)).distinctBy { it.first.streamId }.take(20),
            gameTeams = keys.filterKeys { it in kept }, teamItems = items.filterKeys { it in kept })
    }
    fun teamsLiveNow() = teamGames(0)

    // ---------------------------------------------------------------- 1.31: Coming Up and the Leagues row

    /** A Coming Up card: the game, and the provider's channel when the guide already lists it. */
    data class UpCard(val card: me.proctor.shieldplayer.game.ComingUp.Card, val channel: Channel?) {
        val key get() = card.key
        /** The reminder's id: stable whatever channel is found later. */
        val gameId get() = "game:" + card.key
    }
    data class Sched(val upcoming: List<UpCard> = emptyList(), val leagues: List<me.proctor.shieldplayer.game.SportLeague> = me.proctor.shieldplayer.game.SportLeague.entries,
                     val seasons: Map<me.proctor.shieldplayer.game.SportLeague, me.proctor.shieldplayer.game.Season> = emptyMap(),
                     val atMs: Long = 0, val failed: Boolean = false)
    var sched by mutableStateOf(Sched()); private set
    var schedVersion by mutableIntStateOf(0); private set
    private val schedBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var schedAgain = false

    /** 1.46: nobody here ever picked a team (an emptied list is a choice): one card says how. */
    private val noTeamsYet get() = !me.proctor.shieldplayer.preview.Preview.active && me.proctor.shieldplayer.sync.Teams.stored(sync.store) == null &&
        me.proctor.shieldplayer.sync.Teams.starting.isEmpty()

    internal fun comingUpRow(): BrowseRow? = if (noTeamsYet) BrowseRow(COMING_UP, "Coming Up", emptyList(), RowStyle.LIVE, cards = listOf(ADD_TEAMS)) else sched.upcoming.takeIf { it.isNotEmpty() && me.proctor.shieldplayer.sync.Teams.selected(sync.store).isNotEmpty() }
        ?.let { BrowseRow(COMING_UP, "Coming Up", emptyList(), RowStyle.LIVE, cards = it.map { c -> c.key }) }
    private fun leaguesRow(): BrowseRow = BrowseRow(LEAGUES, "Leagues", emptyList(), RowStyle.LIVE,
        cards = (if (fantasy != null) listOf(FANTASY_CARD) else emptyList()) + sched.leagues.map { it.key })

    /**
     * Works out Coming Up and the Leagues order again, off the main thread, single flight (periodic-work rule 2). The
     * ESPN calls are cached ([me.proctor.shieldplayer.game.ScheduleData]: schedules 1 h, seasons 6 h), so a kick that
     * finds them fresh only rematches channels. Run while Live is on screen, in the foreground.
     */
    fun schedKick() {
        if (me.proctor.shieldplayer.preview.Preview.active) return // 1.37: Coming Up and league pages use live ESPN data; preview has only the made-up games
        if (creds == null || !me.proctor.shieldplayer.game.GameData.foreground) return
        if (!schedBusy.compareAndSet(false, true)) { schedAgain = true; return }
        schedAgain = false
        scope.launch(Dispatchers.Main.immediate) {
            try {
                val r = withContext(Dispatchers.IO) { catchingNotCancel { schedPure() }.getOrNull() }
                if (r != null && r != sched) { sched = r; schedVersion++ }
            } finally { schedBusy.set(false); if (schedAgain) schedKick() }
        }
    }

    private fun schedPure(): Sched {
        val now = System.currentTimeMillis()
        val keys = me.proctor.shieldplayer.sync.Teams.selected(sync.store)
        val teams = keys.flatMap { k -> me.proctor.shieldplayer.game.HouseTeam.of(k, me.proctor.shieldplayer.sync.Teams.ALL[k]?.substringBefore(" (") ?: k) }
        val loaded = teams.mapNotNull { t -> me.proctor.shieldplayer.game.ScheduleData.teamSchedule(t)?.let { t to it } }
        val cards = me.proctor.shieldplayer.game.ComingUp.build(loaded.map { it.first to it.second.value }, now)
        // Review S2: game reminders follow ESPN's time (an NFL flex, a time just posted); a change re-arms the alarm.
        val starts = loaded.flatMap { it.second.value }.associate { f -> "game:" + f.key to ((f.startMs / 1000) to f.timeKnown) }
        val rl = ReminderStore.load(ctx)
        val re = rl.retimed(starts)
        if (re !== rl && ReminderStore.save(ctx, re)) me.proctor.shieldplayer.ui.ReminderUi.changed()
        val seasons = me.proctor.shieldplayer.game.SportLeague.entries.associateWith { me.proctor.shieldplayer.game.ScheduleData.season(it)?.value }
        val chans = channelsForGames(cards, now / 1000)
        return Sched(cards.map { UpCard(it, chans[it.key]) }, me.proctor.shieldplayer.game.SeasonParse.order(seasons),
            seasons.mapNotNull { (k, v) -> v?.let { k to it } }.toMap(), loaded.minOfOrNull { it.second.atMs } ?: 0L, loaded.any { it.second.failed })
    }

    /**
     * The channel that carries each game, when the guide already lists it: a programme starting from 45 minutes
     * before the game to 15 after, whose title names one of their teams in it. Both teams named beats one; US channels
     * first when that setting is on. Off the main thread; one short guide lookup per channel and game.
     */
    private fun channelsForGames(cards: List<me.proctor.shieldplayer.game.ComingUp.Card>, nowSec: Long): Map<String, Channel> {
        val soon = cards.filter { it.fixture.timeKnown && it.fixture.startMs / 1000 - nowSec < 3 * 86400 }
        if (soon.isEmpty()) return emptyMap()
        val us = usRank()
        val out = HashMap<String, Channel>()
        for (c in soon) {
            val start = c.fixture.startMs / 1000
            val words = c.teams.flatMap { TeamMatch.words(it.key, me.proctor.shieldplayer.sync.Teams.ALL[it.key]) }
            val other = listOf(c.fixture.home, c.fixture.away).filter { s -> c.teams.none { t -> me.proctor.shieldplayer.game.ComingUp.isTeam(s, t) } }
                .flatMap { listOf(it.short, it.place, it.name.substringAfterLast(' ')) }.filter { it.length >= 3 }.distinct()
            var best: Channel? = null; var bestScore = -1
            for (g in visibleLive) for (ch in g.channels) {
                val p = guide.programs(ch, start - 2700, start + 900, max = 4).firstOrNull { it.start in (start - 2700)..(start + 900) && TeamMatch.mentions(it.title, words) } ?: continue
                val score = (if (TeamMatch.mentions(p.title, other)) 2 else 0) + (if (us?.invoke(ch) == true) 1 else 0)
                if (score > bestScore) { best = ch; bestScore = score }
            }
            best?.let { out[c.key] = it }
        }
        return out
    }


    // ---------------------------------------------------------------- 1.34: the Fantasy tile and page

    /** The last fantasy answer from the hub: when it came, and whether the latest poll failed. */
    data class FantasyHold(val league: me.proctor.shieldplayer.game.FantasyLeague, val atMs: Long, val failed: Boolean = false)
    /** Null: no tile (no hub, not on its list, no league yet, or the hub has been down over 15 minutes). Off-season keeps it ("Season over"). */
    var fantasy by mutableStateOf<FantasyHold?>(null); private set
    private val fantasyBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var fantasyAtMs = 0L
    /** Review N2: polls in a row the hub didn't answer, and when the next may go (30 s doubling to 10 minutes). */
    private var fantasyFails = 0
    private var fantasyRetryAtMs = 0L
    /** When the tile last appeared (null to shown); the Leagues row hands focus to it only right then (review S2). */
    var fantasyShownAtMs = 0L; private set
    /** Review N7: the last poll found the hub down (Settings says "can't reach the hub", not "not set up"). */
    var fantasyHubDown by mutableStateOf(false); private set
    /** Review N4: the player cell OK tuned from ("me:<id>" or "opp:<id>"), so Back from the player lands on it again. */
    var fantasyReturn: String? = null
    /** The lineup's scroll, kept across the player so the cell is still on screen when focus comes back. */
    var fantasyList = androidx.compose.foundation.lazy.LazyListState(); private set

    /**
     * One poll of the hub's fantasy answer, single flight, off the main thread, only in front ([AppForeground]). The
     * Leagues row and the Fantasy page call [fantasyTick] every 30 s while on screen (every 5 minutes while there's no
     * tile, backing off to 10 minutes while the hub is down); Settings > Hub and sync looks once. Never otherwise.
     */
    fun fantasyKick() {
        if (me.proctor.shieldplayer.preview.Preview.active) return // 1.37: the Fantasy tile needs a hub; preview has none
        if (creds == null || !me.proctor.shieldplayer.game.GameData.foreground) return
        if (!fantasyBusy.compareAndSet(false, true)) return
        scope.launch(Dispatchers.Main.immediate) {
            try {
                val now = System.currentTimeMillis()
                val down = me.proctor.shieldplayer.game.FantasyFeed.Outcome.DOWN
                val (l, outcome) = withContext(Dispatchers.IO) {
                    catchingNotCancel {
                        val (answer, how) = me.proctor.shieldplayer.game.FantasyFeed.read { sync.feedAnswer("fantasy") }
                        me.proctor.shieldplayer.game.FantasyParse.fromFeed(answer) to how
                    }.getOrNull() ?: (null to down)
                }
                fantasyAtMs = now
                fantasyFails = if (outcome == down) fantasyFails + 1 else 0
                fantasyRetryAtMs = now + me.proctor.shieldplayer.game.FantasyFeed.backoffMs(fantasyFails)
                fantasyHubDown = outcome == down
                val next = me.proctor.shieldplayer.game.FantasyFeed.next(fantasy?.let { it.league to it.atMs }, l, outcome, now)
                    ?.let { (lg, at) -> FantasyHold(lg, at, failed = l == null) }
                val shown = fantasy != null
                if (next != fantasy) fantasy = next
                if (next != null && !shown) fantasyShownAtMs = System.currentTimeMillis()
                if ((next != null) != shown) schedVersion++ // the Leagues row gains or loses the tile
            } finally { fantasyBusy.set(false) }
        }
    }

    /**
     * The Leagues row's and the page's 30 s tick: a poll, but only every 5 minutes while there's no tile (most TVs have
     * no fantasy feed), and not before the backoff while the hub is down (review N2).
     */
    fun fantasyTick() {
        val now = System.currentTimeMillis()
        if (now < fantasyRetryAtMs) return
        // Re-review N5: no tile keeps its 5-minute floor whether the hub said no or is down.
        if (fantasy == null && now - fantasyAtMs < 5 * 60_000L) return
        fantasyKick()
    }

    /** Re-review N6: back in front, one read at once when the Fantasy page or Live is showing, not up to 30 s later. */
    fun fantasyResumed() {
        val s = screen
        if (s is Screen.Fantasy || (s is Screen.Browse && s.tab == Tab.LIVE)) fantasyTick()
    }

    /** 1.41: the league page game OK opened (its key), so Back from the game page lands on it again. */
    var leagueReturn: String? = null
    /** 1.41: each league page's schedule scroll, kept across the game page so the game is still on screen. */
    val leagueLists = HashMap<me.proctor.shieldplayer.game.SportLeague, androidx.compose.foundation.lazy.LazyListState>()
    fun leagueList(l: me.proctor.shieldplayer.game.SportLeague) = leagueLists.getOrPut(l) { androidx.compose.foundation.lazy.LazyListState() }

    /** A fresh visit from Live's Leagues row: the schedule from its top. */
    fun openLeague(l: me.proctor.shieldplayer.game.SportLeague) { leagueReturn = null; leagueLists.remove(l); screen = Screen.League(l, screen) }

    /** 1.41: OK on a live or final football game on its league page. */
    fun openGame(f: me.proctor.shieldplayer.game.Fixture, l: me.proctor.shieldplayer.game.SportLeague) { leagueReturn = f.key; screen = Screen.Game(f, l, screen) }

    /** A fresh visit from the tile: the lineup's top and the Matchup pill. */
    fun openFantasy() { fantasyReturn = null; fantasyList = androidx.compose.foundation.lazy.LazyListState(); screen = Screen.Fantasy(screen) }

    /** OK on a live player: their game's best feed, with every live starter's game as the list (Up and Down step game to game). */
    fun tuneFantasy(card: SportsCard, games: List<SportsCard>, title: String) {
        val list = (if (card in games) games else listOf(card) + games).distinctBy { it.key }
        play(title, "sports:fantasy", list.map { pickFeed(it) }, list.indexOf(card).coerceAtLeast(0))
    }

    // ---------------------------------------------------------------- 1.31: live games on schedule cards

    /** This minute's live games as Sports Now groups them (best feed first) and ESPN's copy of today's games. */
    data class LiveBoard(val cards: List<SportsCard> = emptyList(), val games: Map<String, me.proctor.shieldplayer.game.Game> = emptyMap(), val atMs: Long = 0) {
        fun game(f: me.proctor.shieldplayer.game.Fixture) = me.proctor.shieldplayer.game.LiveLink.league(f.path)?.let { games["${it.key}:${f.id}"] }
    }
    var liveBoard by mutableStateOf(LiveBoard()); private set
    private val liveBusy = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Sports Now's game cards, the same pass the player's game ring uses ([GameGroups.group] over ESPN's boards for the
     * leagues on now plus [extra]). Off the main thread.
     */
    fun liveSportsCards(extra: Set<me.proctor.shieldplayer.game.League> = emptySet()): Pair<List<SportsCard>, List<me.proctor.shieldplayer.game.Game>> {
        val (now, _) = sportsNow()
        val idle = sportsIdle
        val leagues = SportsNowPlan.leagues(now).ifEmpty { if (idle.isNotEmpty()) setOf(me.proctor.shieldplayer.game.League.NFL) else emptySet() } + extra
        val games = if (leagues.isEmpty()) emptyList() else me.proctor.shieldplayer.game.GameData.allToday(leagues)
        val rank: (List<Channel>) -> List<Channel> = { l -> FeedRanking.rank(l) { feeds.record(it) } }
        val us = usRank()
        return GameGroups.group(now, games, idle, rank) { l -> FeedRanking.rankUs(l, { feeds.record(it) }, us) } to games
    }

    /** 1.49.1: what's known to be a rerun, for the Other games row, the Sports list and Home's and Live's sports rows. */
    val reruns = me.proctor.shieldplayer.game.RerunJudge()
    private val companionDelays by lazy { me.proctor.shieldplayer.game.CompanionPrefs(ctx) }
    internal fun panelDelayMs(c: Channel) = companionDelays.delayS(c.streamId) * 1000L

    /** The programmes of [cards] that are reruns ([RerunJudge.id]), by the boards as last read: it reads none. Off the main thread. */
    fun rerunsIn(cards: List<SportsCard>): Set<String> {
        val now = System.currentTimeMillis(); val extra = me.proctor.shieldplayer.game.ExtraScores; val out = HashSet<String>()
        if (me.proctor.shieldplayer.preview.Preview.active) return out // its made-up games are on no board
        // A pro game's own board has the last word on its feeds.
        for (c in cards) c.game?.let { g -> if (!g.final) reruns.game(c.feeds, over = false) else reruns.game(over(c), over = true) }
        for (c in cards) if (c.game == null && reruns.isRerun(c.best, now, me.proctor.shieldplayer.game.GameData::loaded, extra::peek) {
                it.state == "in" || it.state == "post" && extra.stillOn(it.key, panelDelayMs(c.best.channel)) }) c.feeds.mapTo(out) { me.proctor.shieldplayer.game.RerunJudge.id(it) }
        return out
    }

    /** 1.49.2: the feeds of a finished game whose own picture, by that channel's delay, is past the end. */
    private fun over(c: SportsCard): List<SportsItem> = c.game?.takeIf { it.final }?.let { g -> c.feeds.filter { !me.proctor.shieldplayer.game.GameData.stillOn(g.id, panelDelayMs(it.channel)) } }.orEmpty()

    /** Home's Sports Now row and Live's Sports on Now are what's on: no reruns and no finished games, as far as the boards already read can tell. Off the main thread. */
    fun liveOnly(items: List<SportsItem>): List<SportsItem> {
        val data = me.proctor.shieldplayer.game.GameData; val cards = GameGroups.group(items, data.cached()); val was = rerunsIn(cards)
        val over = cards.flatMapTo(HashSet()) { c -> over(c).map { it.channel.streamId } }
        return items.filter { me.proctor.shieldplayer.game.RerunJudge.id(it) !in was && it.channel.streamId !in over }
    }

    /** The extra boards that could tell whether some of [cards] are on. */
    fun boardsFor(cards: List<SportsCard>): Set<me.proctor.shieldplayer.game.ExtraBoard> = if (me.proctor.shieldplayer.preview.Preview.active) emptySet() else me.proctor.shieldplayer.game.OtherEvents.wants(cards, System.currentTimeMillis(), me.proctor.shieldplayer.game.GameData::loaded)

    /** 1.49: RedZone and NFL Network in the lineup, found once per lineup (never per tick). */
    private class NflIndex(val live: List<CategoryGroup>, val found: List<Pair<me.proctor.shieldplayer.game.NflChannels.Kind, Channel>>)
    @Volatile private var nflIndex: NflIndex? = null
    private fun nflChannels(): List<Pair<me.proctor.shieldplayer.game.NflChannels.Kind, Channel>> {
        val live = visibleLive
        val idx = nflIndex?.takeIf { it.live === live } ?: NflIndex(live, live.asSequence().flatMap { it.channels }.distinctBy { it.streamId }
            .mapNotNull { c -> me.proctor.shieldplayer.game.NflChannels.kind(c.name)?.let { it to c } }.take(40).toList()).also { nflIndex = it }
        return idx.found.filter { it.second.streamId in visibleChannelIds }
    }

    /** 1.49: how much of the ring to work out. CLOSED: the row isn't open, so nothing beyond Sports Now's own boards is read or matched. */
    enum class RingFor { CLOSED, OPENING, OPEN }
    /** [cards]: Sports Now's; [others]: the stops that aren't one of the five leagues' games; [wants]: extra boards that could score some; [keep]: a game over at ESPN but not on this TV. */
    class RingParts(val cards: List<SportsCard>, val others: List<me.proctor.shieldplayer.game.GameStop>, val watching: String?,
                    val wants: Set<me.proctor.shieldplayer.game.ExtraBoard>, val keep: (SportsCard) -> Boolean)

    /**
     * 1.49: what the player's game ring is made of: Sports Now's game cards, RedZone and NFL Network (hidden channels stay
     * out) and the other sports on now. While the row isn't open, of those last only the channel on now ([current]). It reads
     * no extra board itself: the row shows first ([RingFor.OPENING]), [readBoards] follows. Off the main thread.
     */
    fun ringParts(current: Channel?, delayMs: (Channel) -> Long, mode: RingFor): RingParts {
        val nfl = nflChannels()
        val (cards, games) = liveSportsCards(if (nfl.isEmpty()) emptySet() else setOf(me.proctor.shieldplayer.game.League.NFL))
        val now = System.currentTimeMillis()
        val data = me.proctor.shieldplayer.game.GameData
        val keep = { c: SportsCard -> c.feeds.any { it.channel.streamId == current?.streamId } || c.game?.let { data.stillOn(it.id, delayMs(pickFeed(c))) } == true }
        val held = me.proctor.shieldplayer.game.CompanionRules.DEFAULT_DELAY_S * 1000L
        val liveNfl = games.count { it.league == me.proctor.shieldplayer.game.League.NFL && (it.live || data.stillOn(it.id, held)) }
        val picked = cards.filter { it.game != null && (it.game.live || it.game.final && keep(it)) }.mapTo(HashSet()) { pickFeed(it).streamId }
        val own = me.proctor.shieldplayer.game.NflChannels.Kind.entries.mapNotNull { k ->
            val on = nfl.filter { it.first == k }.map { (_, c) ->
                me.proctor.shieldplayer.game.NflChannels.Feed(c, guide.programs(c, now / 1000 - 1, now / 1000 + 1).firstOrNull { it.isOn(now / 1000) }?.title) }
                .let { me.proctor.shieldplayer.game.NflChannels.on(k, it, liveNfl, data.clock()) }.map { it.channel }
                // The RedZone channel they're on keeps its card, and Up and Down with it, after it signs off too.
                .let { l -> nfl.firstOrNull { k == me.proctor.shieldplayer.game.NflChannels.Kind.REDZONE && it.first == k && it.second.streamId == current?.streamId }?.second?.takeIf { it !in l }?.let { l + it } ?: l }
                .ifEmpty { return@mapNotNull null }
            val group = FeedGroup("nfl:${k.key}", on)
            val best = FeedRanking.chooseUs(group, feeds.pick(group), { feeds.record(it) }, usRank())
            // The game on NFL Network already has this feed as its card.
            if (best.streamId in picked) null
            else me.proctor.shieldplayer.game.GameStop(null, best, on.mapTo(HashSet()) { it.streamId }, false, nfl = k, title = k.title, label = "NFL", sport = "football")
        }
        val extra = me.proctor.shieldplayer.game.ExtraScores
        val watching = me.proctor.shieldplayer.game.OtherEvents.watching(cards, current?.streamId, current?.name)
        val others = me.proctor.shieldplayer.game.OtherEvents.stops(cards, ::pickFeed, now, current?.streamId, watching, data::loaded, extra::peek,
            wait = { mode == RingFor.OPENING || extra.waiting(it) }, stillOn = { f, c -> extra.stillOn(f.key, delayMs(c)) }, onlyCurrent = mode == RingFor.CLOSED, judge = reruns)
        val wants = if (mode == RingFor.CLOSED) emptySet() else me.proctor.shieldplayer.game.OtherEvents.wants(cards, now, data::loaded)
        return RingParts(cards, own + others, watching, wants, keep)
    }

    /** Reads the extra boards again (each at most once in [maxAgeMs], a minute as a rule). Off the main thread. */
    fun readBoards(wants: Set<me.proctor.shieldplayer.game.ExtraBoard>, maxAgeMs: Long = me.proctor.shieldplayer.game.ExtraScores.AGE_MS) = wants.forEach { me.proctor.shieldplayer.game.ExtraScores.refresh(it, maxAgeMs) }

    /** The channel Sports Now would tune for a card: the pick or the best-ranked feed. */
    fun pickFeed(card: SportsCard): Channel {
        val g = card.game ?: return card.best.channel
        val group = FeedGroup("game:${g.league.key}:${g.id}", card.feeds.map { it.channel })
        return FeedRanking.chooseUs(group, feeds.pick(group), { feeds.record(it) }, usRank())
    }

    /** Wanted while a league page is open, or Live shows a Coming Up game starting within 15 minutes or under way. */
    private fun liveWanted(): Boolean {
        if (screen is Screen.League || screen is Screen.Fantasy || screen is Screen.Game) return true
        if ((screen as? Screen.Browse)?.tab != Tab.LIVE) return false
        val now = System.currentTimeMillis()
        return sched.upcoming.any { it.card.fixture.startMs - now < 15 * 60_000L }
    }

    /** On the sports rows' minute tick: rebuilds [liveBoard] (single flight) so schedule cards flip to LIVE and Final in place. */
    fun liveKick(force: Boolean = false) {
        if (creds == null || !me.proctor.shieldplayer.game.GameData.foreground || (!force && !liveWanted())) return
        if (!liveBusy.compareAndSet(false, true)) return
        val extra = (sched.upcoming.map { it.card.fixture.path } + listOfNotNull((screen as? Screen.League)?.league?.path, (screen as? Screen.Game)?.league?.path,
            if (screen is Screen.Fantasy) me.proctor.shieldplayer.game.FantasyParse.NFL_PATH else null))
            .mapNotNull { me.proctor.shieldplayer.game.LiveLink.league(it) }.toSet()
        scope.launch(Dispatchers.Main.immediate) {
            try {
                val r = withContext(Dispatchers.IO) {
                    catchingNotCancel {
                        val (cards, games) = liveSportsCards(extra)
                        LiveBoard(cards.filter { it.game == null || it.game.live }, games.associateBy { "${it.league.key}:${it.id}" }, System.currentTimeMillis())
                    }.getOrNull()
                }
                // Every tick (its time moves too): cards whose phase comes from the clock (no ESPN board) flip on it.
                if (r != null) liveBoard = r
            } finally { liveBusy.set(false) }
        }
    }

    /** 1.42: OK on a game that starts soon: go to its channel now (pregame), or set the reminder. [back] gives focus back to its card. */
    data class PregameAsk(val title: String, val startMs: Long, val channel: Channel, val reminded: Boolean, val remind: () -> String, val going: () -> Unit, val back: () -> Unit)
    var pregameAsk by mutableStateOf<PregameAsk?>(null); private set
    /** One press being looked up. [moved]: the remote went on, so its choice would open over another game (1.43). */
    private class PregameLook { var moved = false }
    private var pregameLook: PregameLook? = null
    private val pregameJobs = HashSet<kotlinx.coroutines.Job>()
    private val pregameLock = kotlinx.coroutines.sync.Mutex() // one look over the channels at a time
    fun remoteMoved() { pregameLook?.moved = true }

    /** Gone without an answer: the screen changed, or a reminder came due (review 1.42 #1). */
    fun closePregame() { pregameJobs.toList().forEach { it.cancel() }; pregameJobs.clear(); pregameLook = null; pregameAsk = null }

    /**
     * Finds the game's channel off the main thread, then asks. No channel found: the reminder, as before 1.42. [known]
     * is the channel Coming Up already matched; [network] alone serves an F1 session (no [f]).
     */
    fun askPregame(title: String, startMs: Long, f: me.proctor.shieldplayer.game.Fixture?, network: String?, known: Channel?, reminded: () -> Boolean,
                   remind: () -> String, going: () -> Unit = {}, back: () -> Unit = {}) {
        if (pregameAsk != null || pregameLook?.moved == false) return // a second press while it looks
        val look = PregameLook(); pregameLook = look // one they moved on from keeps going: its game may still need its reminder
        val from = screen
        val job = scope.launch(Dispatchers.Main.immediate) {
            val slow = launch { kotlinx.coroutines.delay(600); showToast("Finding the channel…") }
            val ch = known ?: pregameLock.withLock { withContext(Dispatchers.IO) { catchingNotCancel { pregameChannel(f, network, startMs / 1000) }.getOrNull() } }
            slow.cancel()
            if (pregameLook === look) pregameLook = null
            if (screen != from) return@launch // they moved on
            // No channel: the reminder they pressed for, wherever focus is now. A channel: only while they're still on the game.
            if (ch == null) showToast(remind()) else if (!look.moved) pregameAsk = PregameAsk(title, startMs, ch, reminded(), remind, going, back)
        }
        if (job.isActive) { pregameJobs += job; job.invokeOnCompletion { scope.launch(Dispatchers.Main.immediate) { pregameJobs -= job } } }
    }

    /** One short guide lookup per channel (off the main thread), then [me.proctor.shieldplayer.game.PregameChannel]; the best feed of what it finds. */
    internal fun pregameChannel(f: me.proctor.shieldplayer.game.Fixture?, network: String?, startSec: Long): Channel? {
        val rows = visibleLive.flatMap { it.channels }.distinctBy { it.streamId }.map { c ->
            me.proctor.shieldplayer.game.PregameChannel.Row(c, guide.programs(c, startSec - 60, startSec + 900, max = 4).let { l -> l.firstOrNull { it.isOn(startSec + 60) } ?: l.firstOrNull() }?.title)
        }
        // The league's other games, so a CBS with three games on at once is never guessed at (review 1.42 #2). From the cache when it's fresh.
        val others = {
            val l = me.proctor.shieldplayer.game.SportLeague.entries.firstOrNull { it.path == f?.path }
            if (l == null) emptyList() else catchingNotCancel { me.proctor.shieldplayer.game.ScheduleData.leagueGamesOn(l, startSec * 1000) }.getOrNull()
        }
        val hits = if (f != null) me.proctor.shieldplayer.game.PregameChannel.find(f, rows, others) { usFeed(it) }
            else me.proctor.shieldplayer.game.PregameChannel.byNetwork(network, rows).filter { usFeed(it) }
        val us = hits.filter { usFeed(it) }.ifEmpty { hits }
        return FeedRanking.rankUs(us, { feeds.record(it) }, usRank()).firstOrNull()
    }

    /** The choice's answer: true goes to the channel, false sets or clears the reminder, null (Back) neither. */
    fun answerPregame(go: Boolean?) {
        val a = pregameAsk ?: return
        pregameAsk = null
        when (go) {
            true -> { a.going(); if (!tuneStream(a.channel.streamId)) { showToast("${a.channel.name} isn't in your channels any more"); leagueReturn = null; a.back() } }
            false -> { showToast(a.remind()); a.back() }
            null -> a.back()
        }
    }

    /** Tunes a live game from a schedule card the way Sports Now does: its best feed, the live games as the list (Up/Down step game to game). */
    fun tuneLive(card: SportsCard, title: String) {
        val games = liveBoard.cards.filter { it.game?.live == true }.ifEmpty { listOf(card) }
        val list = (if (card in games) games else listOf(card) + games).distinctBy { it.key }
        play(title, "sports:schedule", list.map { pickFeed(it) }, list.indexOf(card).coerceAtLeast(0))
    }

    /**
     * A game reminder said "Tune in": the channel the guide had for it, else the one airing their team now (Your Teams),
     * else Live, where Your Teams shows it once the guide lists it.
     */
    fun tuneGame(r: Reminder): Boolean {
        r.tune?.let { if (tuneStream(it)) return true }
        val ch = sports.teamsSoonOrLive.map { it.first }.firstOrNull { sports.gameTeams[it.streamId] == r.game }
        if (ch != null && tuneStream(ch.streamId)) return true
        // 1.48: a Formula 1 session: the card Sports Now has for it, else the channel of its network with a race on at the start.
        GameReminders.f1Race(r)?.let { race ->
            scope.launch(Dispatchers.Main.immediate) {
                val (card, on) = withContext(Dispatchers.IO) {
                    val card = catchingNotCancel { me.proctor.shieldplayer.game.LiveLink.cardForF1(race, liveSportsCards().first) }.getOrNull()
                    card to if (card != null) null else catchingNotCancel { pregameChannel(null, r.channelName.ifBlank { null }, r.start) }.getOrNull()
                }
                if (card != null) tuneLive(card, r.title) else if (on == null || !tuneStream(on.streamId)) { go(Tab.LIVE); showToast("${r.title} isn't on your channels") }
            }
            return false
        }
        // Review N7: Sports Now's card for the game (the same match the schedule cards use), worked out off the main thread.
        val fx = gameFixtureOf(r)
        if (fx != null) scope.launch(Dispatchers.Main.immediate) {
            val lg = me.proctor.shieldplayer.game.LiveLink.league(fx.path)
            val card = withContext(Dispatchers.IO) { catchingNotCancel { me.proctor.shieldplayer.game.LiveLink.cardFor(fx, liveSportsCards(setOfNotNull(lg)).first) }.getOrNull() }
            if (card != null) tuneLive(card, r.title) else { go(Tab.LIVE); showToast("Not on your channels") }
        } else { go(Tab.LIVE); showToast("The guide doesn't list ${r.title} on a channel. Your Teams shows it when it does.") }
        return false
    }

    /** A game reminder's game, from its id ("game:<path>:<id>") and title ("Broncos at Jets"), for [LiveLink.cardFor]. */
    internal fun gameFixtureOf(r: Reminder): me.proctor.shieldplayer.game.Fixture? = GameReminders.fixture(r)

    /**
     * The default Home: TV shows first, movies second, sports only when relevant. Your Teams appears only when one
     * of the teams is live or starts within an hour, and never above Continue Watching. No league rows on Home.
     */
    /**
     * 1.22.2 (owner: "all five it is", fewer rows on Home, about 6): Continue Watching, your lists, Top 10 (added by the
     * service rows), Recently added, and the sports rows when they're on. Genre rows, Because You Watched, Top Rated,
     * New Episodes and Favorite Channels leave Home (genres stay on Movies and Shows, channels on Live), and aren't even
     * worked out. A row this profile pinned stays where it was pinned, and custom rows from the setup file still show.
     */
    private val homeKeep = setOf("featured", "continue", "teams", "sports_now", "my_shows", "my_movies", "recent_shows", "recent_movies")
    private fun homeWants(id: String) = id in homeKeep || id in homePins

    private fun homeRows(): List<BrowseRow> {
        val rows = LinkedHashMap<String, BrowseRow>()
        // 1.22.2 review B-B1: no clock-driven work here (rows() is kept, and may run off the main thread). Your Teams and
        // Sports Now get empty slots in their planned places; withSports fills them from the minute tick (or drops them).
        val teamsOn = learned.teamsAllowed && me.proctor.shieldplayer.sync.Teams.selected(sync.store).isNotEmpty()
        val cw = continueTiles(null)
        val showNext = cw.firstOrNull { it is Tile.Series }
        val newEps = newEpisodeTiles()
        val topNew = newestMovies.filter { (it.rating ?: 0.0) >= 7.0 }.maxByOrNull { it.rating ?: 0.0 } ?: newestMovies.firstOrNull()
        val featured: Tile? = when (HomePlan.featured(false, showNext != null, newEps.isNotEmpty(), topNew != null)) {
            HomePlan.Featured.GAME -> null
            HomePlan.Featured.NEXT_EPISODE -> showNext
            HomePlan.Featured.NEW_EPISODE -> newEps.first()
            HomePlan.Featured.NEW_MOVIE -> topNew?.let { Tile.Film(it, resumeByMovie[it.id]) }
            HomePlan.Featured.NONE -> null
        }
        // A team game takes the Featured spot (withSports); the slot is kept for it even when nothing else is featured.
        if (featured != null || teamsOn) rows["featured"] = BrowseRow("home:featured", "Featured", listOfNotNull(featured), RowStyle.POSTER)
        if (cw.isNotEmpty()) rows["continue"] = BrowseRow(CONTINUE, owned("Continue Watching"), cw, RowStyle.POSTER)
        // Your Teams only for profiles that have watched team games before (filled by withSports).
        if (teamsOn) rows["teams"] = liveRow("home:teams", "Your Teams", emptyList())
        // 1.14 Sports Now on Home: only when this profile turned it on in Settings (off by default; filled by withSports).
        if (sportsOnHome) rows["sports_now"] = liveRow("home:sports", "Sports Now", emptyList())
        if (newEps.isNotEmpty() && homeWants("new_episodes")) rows["new_episodes"] = BrowseRow(NEW_EPISODES, "New Episodes", newEps, RowStyle.POSTER)
        myListTiles('s').takeIf { it.isNotEmpty() }?.let { rows["my_shows"] = BrowseRow(MY_SHOWS, owned("My Shows"), it, RowStyle.POSTER) }
        // Learned rows (finished watches only): Because You Watched, and genre rows earned this month.
        val allShows = showsByCat.values.flatten(); val allMovies = moviesByCat.values.flatten()
        for (l in learned.rows.filter { homeWants(it.id) || (it.id == "because" && homeWants("because")) }) when {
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
        val topShows = if (homeWants("top_rated")) topShowsCache.map { Tile.Series(it) } else emptyList()
        val topMovies = if (homeWants("top_rated")) topMoviesCache.map { m -> Tile.Film(m, resumeByMovie[m.id]) } else emptyList()
        (topShows + topMovies).takeIf { it.isNotEmpty() && homeWants("top_rated") }?.let { rows["top_rated"] = BrowseRow("home:top", "Top Rated", it, RowStyle.POSTER) }
        HomePlan.genreOfTheDay(showGenresCache, java.time.LocalDate.now().toEpochDay())?.takeIf { homeWants("genre") }?.let { g ->
            showsByCat.values.flatten().filter { it.genre?.contains(g, true) == true }.take(20).takeIf { it.isNotEmpty() }
                ?.let { rows["genre"] = BrowseRow("home:genre", "$g Shows", it.map { s -> Tile.Series(s) }, RowStyle.POSTER) }
        }
        (favoriteEntries().mapNotNull { liveById[it] }.filter { it.streamId in visibleChannelIds } + missingFavoriteChannels()).takeIf { it.isNotEmpty() && homeWants("favorites") }?.let { rows["favorites"] = liveRow(FAVORITES, "Favorite Channels", it) }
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
        // Recheck N2: the sports slots (filled or dropped by withSports) don't use up Home's row cap.
        // The planner's own order (capped as before), then as many rows the cap cut as there are sports slots in it.
        val slots = setOf("teams", "sports_now")
        val withSlots = HomePlan.plan(rows.keys, order, hidden - homePins.keys, custom)
        val noSlots = HomePlan.plan(rows.keys - slots, order, hidden - homePins.keys, custom)
        val planned = withSlots + noSlots.filter { it !in withSlots }.take(withSlots.count { it in slots })
        // Pinned rows keep their place (and stay even past the row limit); Featured and Continue stay 1 and 2.
        val pinned = HomeLearning.applyPins(planned + homePins.keys.filter { it in rows && it !in planned }, homePins, rows.keys)
        val skeleton = listOf("featured", "continue").filter { it in pinned }
        return (skeleton + pinned.filter { it !in skeleton }).mapNotNull { id -> rows[id]?.let { if (it.rowKey == null) it.copy(rowKey = id) else it } }
    }

    var light by mutableStateOf(Perf.isLight(ctx))
        private set
    fun setPerformance(choice: String) {
        Prefs.setPerformance(ctx, choice); light = Perf.isLight(ctx); Images.light = light
        // Review 1.21 N1/N3: the cache size and the lists' prefetch follow the change now, not at the next start.
        Images.configure(ctx); browseUis.clear(); rowsVersion++
    }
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

    val guide = GuideRepository(ctx, scope).also { it.playing = { when (screen) { is Screen.VodPlayer -> me.proctor.shieldplayer.guide.GuideCache.Playing.TITLE; is Screen.Player -> me.proctor.shieldplayer.guide.GuideCache.Playing.LIVE; else -> me.proctor.shieldplayer.guide.GuideCache.Playing.NOTHING } } }

    // Remembered UI positions
    private val browseUis = HashMap<Tab, BrowseUi>()
    fun browseUi(tab: Tab) = browseUis.getOrPut(tab) { BrowseUi(light) }
    var searchQuery by mutableStateOf("")
    val searchUi = BrowseUi(light) // review 1.21-b N5: Search gets Light's prefetch too
    val sportsUi = SportsUi()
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
        if (!me.proctor.shieldplayer.preview.Preview.active) scope.launch { kotlinx.coroutines.delay(8_000); withContext(Dispatchers.IO) { runCatching { sync.mainTvTip() }.getOrNull() }?.let { showToast(it) } } // joined from the setup page
        // A burst of synced changes rebuilds the library once, not once per change.
        @OptIn(kotlinx.coroutines.FlowPreview::class)
        scope.launch { sync.dataVersion.debounce(500L).collect { val at = sync.store.edits; profiles = me.proctor.shieldplayer.sync.Profiles(sync.store).list(); rebuildLib(); refreshLibrary(); rowsVersion++; listsAt = at } }
        // 1.27: the home screen's Play Next row follows Continue Watching (and the person), a couple of seconds behind.
        @OptIn(kotlinx.coroutines.FlowPreview::class)
        scope.launch { androidx.compose.runtime.snapshotFlow { resume to profile?.id }.debounce(2_000L).collect { syncPlayNext() } }
    }

    // ---------------------------------------------------------------- 1.27: Play Next on the home screen

    /** This TV's switch (Settings > Appearance > Home rows). */
    var playNextOn: Boolean
        get() = Prefs.playNext(ctx)
        set(v) { Prefs.setPlayNext(ctx, v); syncPlayNext() }

    private val playNextLock = kotlinx.coroutines.sync.Mutex()

    /** Writes Continue Watching to Play Next, or clears it (setting off, nobody signed in, or a profile with a PIN). */
    fun syncPlayNext() {
        if (me.proctor.shieldplayer.preview.Preview.active) return // 1.37: the home screen's Play Next is the system's; preview never writes or clears it
        val on = Prefs.playNext(ctx); val p = profile; val pts = resume; val signedIn = creds != null
        val movies = movieById; val shows = showById
        scope.launch(Dispatchers.IO) {
            playNextLock.withLock {
                if (!on || !signedIn || p == null || p.pin?.isNotEmpty() == true) { WatchNext.clear(ctx); return@withLock }
                WatchNext.sync(ctx, WatchNextPlan.plan(pts, movies::get, shows::get, { c -> categoryName(c)?.let { Catalog.isAdult(it) } == true }, p.id))
            }
        }
    }

    /** A Play Next entry was opened: play it now, or once sign-in has the catalog ready. */
    private var pendingPlay: WatchNextPlan.Target? = null

    fun playFromHome(t: WatchNextPlan.Target) {
        if (creds != null && !sessionBuilding && screen !is Screen.Login && screen !is Screen.Loading && screen !is Screen.Profiles && screen !is Screen.FirstRun) startHomePick(t) else pendingPlay = t
    }

    /** Opened from Play Next for the person last used on this TV (no PIN): skip "Who's watching?". */
    private fun homePickSkipsPicker(): Boolean {
        val t = pendingPlay ?: return false
        return !mustAsk && t.profileId == sync.currentProfile && profile?.pin.isNullOrEmpty()
    }

    private fun startHomePick(t: WatchNextPlan.Target) {
        pendingPlay = null
        val row = BrowseRow(CONTINUE, "Continue Watching", emptyList(), RowStyle.POSTER)
        when (t.kind) {
            'm' -> movieById[t.id]?.let { playNow(Tile.Film(it), row) } ?: showToast("That movie isn't in your service's list right now")
            's' -> showById[t.id]?.let { sh -> playNow(Tile.Series(sh, t.episodeId?.let { e -> resume.firstOrNull { it.kind == 'e' && it.id == e } }), row) }
                ?: showToast("That show isn't in your service's list right now")
        }
    }
    private var liveById: Map<String, Channel> = emptyMap()
    private var movieById: Map<String, Movie> = emptyMap()
    private var showById: Map<String, Show> = emptyMap()
    private var toastJob: Job? = null

    val isDemo get() = creds?.let { DemoMode.isDemo(it.server) } == true

    // ---------------------------------------------------------------- session

    fun start() {
        startSportsTick() // 1.22.2: Your Teams and Sports Now, once a minute, off the main thread
        // Decided before any sign-in is saved, so a fresh install isn't mistaken for an older one (Looks.resolveLayout).
        legacyInstall
        // 1.46: and whether this TV was set up before 1.46 (it keeps its betting lines; on a hub, its starting teams too).
        val onHub = { sync.mode != me.proctor.shieldplayer.sync.SyncManager.Mode.NONE }
        Prefs.decideFreshStart(ctx, onHub) {
            Prefs.load(ctx) != null || Prefs.firstRunDone(ctx) || onHub() ||
                runCatching { me.proctor.shieldplayer.sync.Profiles(sync.store).list().isNotEmpty() }.getOrDefault(true)
        }
        betting = Prefs.betting(ctx)
        me.proctor.shieldplayer.sync.Teams.starting = when {
            me.proctor.shieldplayer.preview.Preview.active -> me.proctor.shieldplayer.preview.PreviewCatalog.TEAMS
            Prefs.keepsTeamsBefore146(ctx) -> me.proctor.shieldplayer.sync.Teams.BEFORE_146
            else -> emptyList()
        }
        Prefs.countSession(ctx)
        // 1.19: the storage size class, stale update APKs and every cache to its caps (spec "storage on small devices").
        scope.launch(Dispatchers.IO) { runCatching { StorageGuard.startup(ctx) } }
        // Review 1.22 A-N10: the remembered frame rates are read off the main thread before the first play.
        scope.launch(Dispatchers.IO) { runCatching { RateMemoryStore.of(ctx) } }
        // Review 1.22 B-S3: the hub coming back reloads the catalog (rows that came up empty fill in), at most every 10 min.
        scope.launch {
            var prev = false
            sync.hubDown.collect { down ->
                if (prev && !down && System.currentTimeMillis() - hubReloadAt > 10 * 60_000L) { hubReloadAt = System.currentTimeMillis(); reload() }
                prev = down
            }
        }
        // 1.37: a preview process opens straight into the made-up catalog (its settings start empty every time).
        if (me.proctor.shieldplayer.preview.Preview.active) { fullLoad(me.proctor.shieldplayer.preview.Preview.credentials, fromSaved = false); return }
        val saved = Prefs.load(ctx) ?: run { screen = firstScreenWithNoLogin(); return }
        // Re-check R1: a login leased on 1.17 to 1.38 was saved without the household mark; the hub-login record says
        // whose it is. Marked once, here, so the form never shows it and a failed load retries through the hub.
        if (!Prefs.loginFromHub(ctx) && Prefs.isHubLogin(ctx, saved)) Prefs.save(ctx, saved, fromHub = true)
        scope.launch {
            // Instant start: open from the saved catalog, then refresh quietly in the background.
            val acct = LibraryStore.accountKey(saved.server, saved.username)
            val cached = withContext(Dispatchers.IO) { CatalogCache.read(catalogFile(acct)) }
            if (cached != null) {
                enterSession(saved, account, cached.first, fromSaved = true)
                markStartup(cached = true, titles = cached.first.titleCount())
                refreshInBackground(saved)
            } else {
                fullLoad(saved, fromSaved = true, fromHub = Prefs.loginFromHub(ctx))
            }
        }
    }

    fun signIn(serverInput: String, user: String, pass: String) {
        hubSignInErr = null // review 1.39 L4: a typed sign-in replaces the hub's last answer
        if (DemoMode.isDemo(serverInput)) {
            fullLoad(DemoMode.credentials(serverInput, user), fromSaved = false)
            return
        }
        val server = try {
            Xtream.normalizeServer(serverInput)
        } catch (e: XtreamException) {
            loginError = SetupCopy.signIn(e.kind) to e.detail
            return
        }
        if (user.isBlank() || pass.isEmpty()) {
            loginError = Friendly(ErrorKind.BAD_LOGIN, "Enter your username and password", "Both come from your provider.", "OK") to null
            return
        }
        fullLoad(Credentials(server, user.trim(), pass), fromSaved = false)
    }

    private var lastAttempt: Credentials? = null
    /** F11 (1.39): what was last typed, so a failed sign-in comes back with the fields filled and Try again retries it.
     *  Only ever a login typed on this TV (or sent from the phone): a household login from the hub is never held here
     *  (second opinion Q2-1), and it's dropped once a sign-in works or the TV signs out. */
    val lastTyped: Credentials? get() = lastAttempt

    /** Login plus the whole catalog, reporting progress. Runs on an IO thread. */
    private fun loadAll(c: Credentials, progress: (LoadProgress) -> Unit): Pair<AccountInfo, LibraryData> {
        if (DemoMode.isDemo(c.server)) {
            DemoMode.rehearsedLoginError(c.username)?.let { (k, status) -> throw XtreamException(Errors.friendly(k, status).title, status?.let { "status=$it" } ?: "demo", k) }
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

    private fun fullLoad(c: Credentials, fromSaved: Boolean, fromHub: Boolean = false) {
        val loadT0 = android.os.SystemClock.elapsedRealtime()
        lastAttempt = if (fromHub || fromSaved) null else c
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
                lastAttempt = null
                Prefs.setSignedOutHere(ctx, false)
                Prefs.save(ctx, c, fromHub)
                // 1.39 second opinion Q3-3: a TV that has signed in once is set up; signing out later never brings
                // the first-run guide back (Settings > Set-up guide still opens it).
                if (!me.proctor.shieldplayer.preview.Preview.active) Prefs.setFirstRunDone(ctx)
                info.timeZone?.let { Prefs.setServerTimeZone(ctx, it) }
                enterSession(c, info, lib, fromSaved)
                saveCatalog(c, lib)
                loadProgress = null
                phoneFill = null
                finishPhone(null)
                markStartup(cached = false, titles = lib.titleCount(), since = loadT0)
            }.onFailure { e ->
                val k = Errors.fromThrowable(e)
                val f = SetupCopy.signIn(k, (e as? XtreamException)?.detail?.substringAfter("status=", "")?.ifEmpty { null })
                if (fromHub) {
                    // Re-check R2: a household login that didn't load is the hub's to retry. The sign-in screen shows
                    // the hub block (Try again re-leases through the hub; the form stays this TV's own and empty).
                    loginError = null
                    hubSignInErr = SetupCopy.Err(f.title, f.body, listOf(SetupCopy.TRY_AGAIN))
                } else loginError = f to ((e as? XtreamException)?.detail ?: e.javaClass.simpleName)
                loadProgress = null
                screen = Screen.Login
                finishPhone(loginError?.first?.title ?: hubSignInErr?.title ?: "Couldn't sign in")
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
                // 1.48.1: the lists match against the new catalog too. They kept the one the app opened with, so a show the
                // provider had just added could be played and saved, but its + did nothing and Home said "Not on this service".
                val cv = withContext(Dispatchers.Default) { me.proctor.shieldplayer.sync.CatalogView(lib.live.flatMap { it.channels }, lib.movies, lib.shows) }
                applyLibraryAsync(lib)
                catalogView = cv
                this@AppState.lib?.let { this@AppState.lib = me.proctor.shieldplayer.sync.ProfileLibrary(sync.store, it.profileId, cv, accountKeyNow) }
                refreshLibrary()
                diffWhatsNew()
                saveCatalog(c, lib)
                syncStatus = SyncStatus.Updated(System.currentTimeMillis())
            }.onFailure { e ->
                syncStatus = SyncStatus.Failed(Errors.friendly(Errors.fromThrowable(e)))
            }
        }
    }

    /** 1.17: how long the last sign-in's main-thread work took (catalog caches, profiles, rows), for the budget test. */
    @Volatile var enterSessionMs = 0L
        private set

    /**
     * 1.18 (review C2): how long the last sign-in's background part took (catalog index, edits, feed grouping, the
     * visible lists). [enterSessionMs] leaves it out, so LargeHomeTest gives it a budget of its own.
     */
    @Volatile var enterSessionOffMainMs = 0L
        private set

    private suspend fun enterSession(c: Credentials, info: AccountInfo, lib: LibraryData, fromSaved: Boolean) {
        val t0 = System.nanoTime(); offMainNs = 0L
        try { enterSessionInner(c, info, lib, fromSaved) } finally {
            enterSessionMs = (System.nanoTime() - t0 - offMainNs) / 1_000_000
            enterSessionOffMainMs = offMainNs / 1_000_000
        }
    }

    /**
     * Garage 1.17 cold start: the catalog index and the feed grouping took about 4 s of the 2017 Shield's main thread
     * on a real lineup (a frozen first frame on a 0% bar). Pure work runs here, on a background thread; its time is
     * not counted in [enterSessionMs], which measures only what still runs on the main thread.
     */
    private var offMainNs = 0L
    private suspend fun <T> offMain(block: () -> T): T {
        val t = System.nanoTime()
        try { return withContext(Dispatchers.Default) { block() } } finally { val d = System.nanoTime() - t; offMainNs += d; stepOffNs += d }
    }

    /** Final check 1.17 M5: how long each step of [enterSession] took on the main thread (ms), for LargeHomeTest. */
    val enterSessionSteps = java.util.LinkedHashMap<String, Long>()
    private var stepT = 0L
    private var stepOffNs = 0L
    private fun step(name: String) { val now = System.nanoTime(); enterSessionSteps[name] = (now - stepT - stepOffNs) / 1_000_000; stepT = now; stepOffNs = 0L }

    private suspend fun enterSessionInner(c: Credentials, info: AccountInfo, lib: LibraryData, fromSaved: Boolean) {
        enterSessionSteps.clear(); stepT = System.nanoTime(); stepOffNs = 0L
        creds = c
        account = info
        catalogLoads++
        val acct = LibraryStore.accountKey(c.server, c.username)
        accountKeyNow = acct
        val ps = me.proctor.shieldplayer.sync.Profiles(sync.store)
        // First run with profiles: everything this device had moves into the first profile.
        if (ps.list().isEmpty()) ps.add("Me")
        // Garage 1.17 cold start: "Who's watching?" needs only the profiles, so it shows now, while the catalog is
        // worked out behind it. A pick made meanwhile is held and finished when the catalog is ready.
        // 1.39: a sign-in the guide started goes back to the guide, whose own "Who's watching?" step comes next.
        var askNow = askProfileNext.also { askProfileNext = false } && !guide1.awaitingSignIn
        var pickerFirst = false
        if (sync.migrated(acct)) {
            profiles = ps.list()
            if (settleProfile()) askNow = true
            profile = profiles.firstOrNull { it.id == sync.currentProfile }
            if ((askNow || shouldAskProfile()) && !homePickSkipsPicker() && !guide1.awaitingSignIn) { pickerFirst = true; sessionBuilding = true; pendingProfile = null; screen = Screen.Profiles }
        }
        try { enterSessionRest(c, lib, fromSaved, acct, ps, askNow, pickerFirst) } finally { sessionBuilding = false }
    }

    /**
     * 1.48: the profile in use has to be one that exists. True when the last one is gone, so who's watching is asked; up to
     * 1.47 the TV went on as the first person in the list. The TV's first sign-in just takes the first.
     */
    private fun settleProfile(): Boolean {
        sync.followMoved(); sync.sweepMoved()
        val was = sync.currentProfile
        if (profiles.any { it.id == was }) return false
        sync.currentProfile = profiles.first().id
        if (was == null) return false
        sync.profileLost(was); mustAsk = true
        return true
    }

    /** True while sign-in still builds the catalog behind an early "Who's watching?" (a pick waits in [pendingProfile]). */
    private var sessionBuilding = false
    private var pendingProfile by mutableStateOf<me.proctor.shieldplayer.sync.Profile?>(null)
    /** 1.49.2: the person just picked, while the catalog behind the picker isn't ready: the picker says their Home is loading. */
    val pickedEarly: me.proctor.shieldplayer.sync.Profile? get() = pendingProfile
    fun unpick() { pendingProfile = null }
    /** Tests: called off the main thread before a piece of work ("session", "profile", "rows"), to make it slow. */
    @Volatile internal var beforeWork: (String) -> Unit = {}

    private suspend fun enterSessionRest(c: Credentials, lib: LibraryData, fromSaved: Boolean, acct: String, ps: me.proctor.shieldplayer.sync.Profiles, askNow: Boolean, pickerFirst: Boolean) {
        step("picker")
        catalogView = offMain { beforeWork("session"); me.proctor.shieldplayer.sync.CatalogView(lib.live.flatMap { it.channels }, lib.movies, lib.shows) }; step("catalogView")
        if (!sync.migrated(acct)) {
            val first = ps.list().first()
            val oldRes = ResumeStore(Prefs.library(ctx), acct).also { if (DemoMode.isDemo(c.server)) DemoMode.seedResume(it, lib) }
            me.proctor.shieldplayer.sync.ProfileLibrary(sync.store, first.id, catalogView!!, acct).migrateFrom(LibraryStore(Prefs.library(ctx), acct), oldRes)
            sync.markMigrated(acct)
        }
        val at = sync.store.edits
        profiles = ps.list()
        val ask = settleProfile() || askNow
        step("profiles")
        rebuildLib(applyEdits = false); step("rebuildLib")
        applyLibraryAsync(lib); step("applyLibrary")
        refreshLibrary(); step("refreshLibrary"); listsAt = at
        diffWhatsNew(); step("diffWhatsNew")
        if (!fromSaved) { browseUis.clear(); sportsUi.clear() }
        startEpisodeWatcher(c)
        checkUpdates(); step("watchers")
        if (pickerFirst) {
            sessionBuilding = false
            val p = pendingProfile.also { pendingProfile = null }
            if (p != null) { if (p.id == sync.currentProfile) finishPick(p) else chooseProfile(p) }
            step("screen")
            guide.start(c, acct, lib.live); scope.launch(Dispatchers.IO) { runCatching { StorageGuard.keepAccount(ctx, acct) } }; step("guide.start")
            return
        }
        // Pick on open when more than one person uses this TV (or the profile has a PIN).
        screen = if ((ask || shouldAskProfile()) && !homePickSkipsPicker()) Screen.Profiles
            else if (pendingSearch != null) { pendingSearch = null; Screen.Search } else Screen.Browse(Tab.HOME)
        if (guide1.awaitingSignIn) { guide1.awaitingSignIn = false; guideAfterSignIn() }
        pendingPlay?.let { t -> if (screen is Screen.Browse) startHomePick(t) }
        if (screen !is Screen.Profiles && profiles.size > 1) profile?.let { showToast("Watching as ${it.name}") }
        if (screen !is Screen.Profiles) offerLeftovers() // not answered last time
        if (fromSaved && screen is Screen.Browse && LivePrefs.openOnLast(ctx)) openLastChannel()
        step("screen")
        guide.start(c, acct, lib.live); scope.launch(Dispatchers.IO) { runCatching { StorageGuard.keepAccount(ctx, acct) } }; step("guide.start")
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
    fun saveChannelEdits(e: ChannelEdits) { profileEditsKey()?.let { ChannelEditStore.save(ctx, it, e) }; clearKeptRows(); applyLibrary(rawLibrary) }

    /** Bumped by every [applyLibrary], so a background build can tell the catalog or the edits changed meanwhile. */
    private var libGen = 0

    /**
     * [applyLibrary] with its pure part (channel edits, feed grouping, the visible lists) on a background thread
     * (garage 1.17: on a real lineup that was about 2.5 s of a frozen screen at start and a 1 s stall at the quiet
     * refresh after it). If anything it used changed meanwhile, it falls back to the plain main-thread apply.
     */
    private suspend fun applyLibraryAsync(lib: LibraryData) {
        feeds.useAccount(creds?.let { LibraryStore.accountKey(it.server, it.username) })
        val editsKey = profileEditsKey()
        val edits = channelEdits()
        val rules = lineup; val adult = showAdult; val gen = libGen
        class Built(val library: LibraryData, val collapsed: FeedsState.Collapsed, val caches: Caches,
            val liveById: Map<String, Channel>, val movieById: Map<String, Movie>, val showById: Map<String, Show>)
        val b = catchingNotCancel { // C1: a cancelled build stops here; it never falls back to applyLibrary on main
            offMain {
                val edited = lib.copy(live = runCatching { edits.apply(lib.live) }.getOrDefault(lib.live))
                val collapsed = feeds.compute(edited.live)
                val lib2 = edited.copy(live = collapsed.out)
                Built(lib2, collapsed, computeCaches(lib2, rules, adult), lib.live.flatMap { it.channels }.associateBy { it.streamId },
                    lib.movies.associateBy { it.id }, lib.shows.associateBy { it.id })
            }
        }.getOrNull()
        if (b == null || gen != libGen || editsKey != profileEditsKey() || rules != lineup || adult != showAdult) { applyLibrary(lib); return }
        libGen++
        rawLibrary = lib
        library = b.library
        editsAppliedFor = editsKey
        liveById = b.liveById; movieById = b.movieById; showById = b.showById
        feeds.adopt(b.collapsed)
        assignCaches(b.caches)
        rowsVersion++
    }

    private fun applyLibrary(lib: LibraryData) {
        libGen++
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
        // N7 (recheck-1.16.2): favorites saved on a feed are no longer rewritten to the group's first feed;
        // favoriteEntries() and isFavorite() already show them under the group, so the saved pick stays as made.
        rowsVersion++
    }

    fun reload() {
        val c = creds ?: return
        refreshInBackground(c)
    }

    fun signOut() {
        creds?.let { c -> runCatching { catalogFile(LibraryStore.accountKey(c.server, c.username)).delete() } }
        Prefs.clear(ctx)
        lastAttempt = null
        // Review 1.39 M1, L4: Sign out sticks on a joined TV, and the sign-in screen says so (not an old hub answer).
        hubSignInNote = null
        hubSignInErr = if (sync.mode == me.proctor.shieldplayer.sync.SyncManager.Mode.CLIENT) { Prefs.setSignedOutHere(ctx, true); SetupCopy.SIGNED_OUT } else null
        guide.stop()
        creds = null
        applyLibrary(LibraryData(emptyList(), emptyList(), emptyList(), emptyList(), emptyList()))
        favorites = emptyList(); recents = emptyList(); resume = emptyList(); myMovies = emptyList(); myShows = emptyList()
        clearKeptRows(); sports = SportsRows(); sportsVersion++
        lib = null
        browseUis.clear(); sportsUi.clear()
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
        clearKeptRows() // recheck S1: a content filter change is never served from the old rows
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

    /** What [rebuildCaches] works out. Pure, so a profile switch builds it off the main thread (living room review #12). */
    private class Caches(
        val live: List<CategoryGroup>, val channelIds: Set<String>,
        val movieCats: List<Category>, val movies: List<Movie>, val moviesByCat: Map<String, List<Movie>>, val newestMovies: List<Movie>,
        val showCats: List<Category>, val shows: List<Show>, val showsByCat: Map<String, List<Show>>, val newestShows: List<Show>,
        /** Home's catalog-wide picks (garage 1.17: sorting every movie by rating took a third of a second at each Home). */
        val topShows: List<Show>, val topMovies: List<Movie>, val showGenres: List<String>,
    )

    private fun computeCaches(lib: LibraryData, lineup: Lineup.Rules, showAdult: Boolean): Caches {
        // Adult filter and the profile's lineup trimming apply everywhere (guide, search, home, Live).
        // 1.14: whole sections and country or language prefixes too. 1.13.1 (M3): a channel whose own section is hidden
        // (adult or the lineup) also leaves the viewer's custom groups, so a hidden section really is gone everywhere.
        val live = Catalog.visibleLive(lib.live, showAdult) { lineup.hidesSection('l', it) }
        val hiddenMovieCats = lib.movieCats.filter { (!showAdult && Catalog.isAdult(it.name)) || lineup.hidesSection('m', it.name) }.map { it.id }.toSet()
        val movies = Catalog.visibleVod(lib.movieCats, lib.movies, showAdult, { lineup.hidesSection('m', it) }) { it.categoryId }
        val hiddenShowCats = lib.showCats.filter { (!showAdult && Catalog.isAdult(it.name)) || lineup.hidesSection('s', it.name) }.map { it.id }.toSet()
        val shows = Catalog.visibleVod(lib.showCats, lib.shows, showAdult, { lineup.hidesSection('s', it) }) { it.categoryId }
        val moviesByCat = movies.groupBy { it.categoryId }; val showsByCat = shows.groupBy { it.categoryId }
        val allShows = showsByCat.values.flatten()
        return Caches(
            live, live.flatMapTo(HashSet()) { g -> g.channels.map { it.streamId } },
            lib.movieCats.filter { it.id !in hiddenMovieCats }, movies, moviesByCat, movies.sortedByDescending { it.added }.take(40),
            lib.showCats.filter { it.id !in hiddenShowCats }, shows, showsByCat, shows.sortedByDescending { it.updated }.take(40),
            allShows.filter { it.rating != null }.sortedByDescending { it.rating }.take(10),
            moviesByCat.values.flatten().filter { it.rating != null }.sortedByDescending { it.rating }.take(10),
            allShows.mapNotNull { it.genre?.split(',', '/')?.firstOrNull()?.trim()?.takeIf { g -> g.isNotEmpty() } }.distinct(),
        )
    }

    private fun assignCaches(c: Caches) {
        visibleLive = c.live
        visibleChannelIds = c.channelIds
        lineupCache = null
        visibleMovieCats = c.movieCats; visibleMovies = c.movies; moviesByCat = c.moviesByCat; newestMovies = c.newestMovies
        visibleShowCats = c.showCats; visibleShows = c.shows; showsByCat = c.showsByCat; newestShows = c.newestShows
        topShowsCache = c.topShows; topMoviesCache = c.topMovies; showGenresCache = c.showGenres
        val chans = c.live.flatMap { it.channels }.distinctBy { it.streamId }
        scope.launch(Dispatchers.Default) { searchIndex = SearchIndex(chans, c.movies, c.shows) }
        searchIndexAll = null // rebuilt on demand when "Show hidden results" is on
        sportsIndex = null
        refreshNewBadges()
    }

    private fun rebuildCaches() = assignCaches(computeCaches(library, lineup, showAdult))
    private var topShowsCache: List<Show> = emptyList()
    private var topMoviesCache: List<Movie> = emptyList()
    private var showGenresCache: List<String> = emptyList()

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
    /** 1.48: sections with [prefix] that a language rule still hides once the prefix itself is shown again. */
    fun prefixStillHidden(prefix: String): Boolean = allSections().any { (_, name, hidden) -> hidden && SectionPrefix.of(name) == prefix && lineup.hidesByLanguage(name) }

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
        showToast(HiddenWords.confirm(sections.map { it.second }, hide))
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
            HiddenItem.Kind.SECTION -> applyLineup(lineup.withSection(item.key.first(), item.key.substringAfter(':'), false)) // 1.48: under a language rule or a prefix too
            HiddenItem.Kind.ONLY -> applyLineup(lineup.copy(keepOnly = null))
            HiddenItem.Kind.LANGUAGE -> applyLineup(lineup.copy(hiddenLanguages = lineup.hiddenLanguages - item.key))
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
        val now = ArrayList<SportsItem>(); val soon = ArrayList<SportsItem>(); val idle = ArrayList<Pair<Channel, String?>>()
        for ((c, cat) in idx.candidates) {
            if (c.streamId !in visibleChannelIds) continue
            val progs = guide.programs(c, nowSec - 1, nowSec + SportsNowPlan.SOON_S)
            val on = progs.firstOrNull { it.isOn(nowSec) }
            // gc-fix: a team channel with nothing in the guide ("NFL CLEVELAND BROWNS") can join its team's live game.
            if (on == null && cat != null && idle.size < MAX_SPORTS_IDLE) idle += c to cat
            if (on != null) SportsDetect.classify(cat, on.title, guide.category(on), c.name)?.let { (tag, ev) ->
                now += SportsItem(c, tag, on.title, on.start, on.stop, ev, ev && mine(on.title), cat)
            }
            val next = progs.firstOrNull { it.start > nowSec && it.start - nowSec <= SportsNowPlan.SOON_S }
            if (next != null) SportsDetect.classify(cat, next.title, guide.category(next), c.name)?.let { (tag, ev) ->
                if (ev) soon += SportsItem(c, tag, next.title, next.start, next.stop, true, mine(next.title), cat)
            }
        }
        sportsIdle = idle
        return SportsNowPlan.order(now) to SportsNowPlan.soon(soon)
    }

    /** Sports channels with no programme now, from the last [sportsNow] (team channels join a live game). */
    @Volatile var sportsIdle: List<Pair<Channel, String?>> = emptyList()

    /** Sports Now's list from the last tick (1.22.2: kept in [sports]). */
    val lastSportsNow: List<SportsItem> get() = sports.now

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

    // ---------------------------------------------------------------- 1.22.2: rows kept per tab (tab switch speed)

    /**
     * 1.22.2 (owner: the top menu felt slow; garage 1.22.0: switching to Home took 1.7 s, Movies, Shows and Live about
     * 0.3 s). Each tab's rows are kept with the key they were built from, so going back to a tab draws them at once; the
     * other tabs are built ahead of time off the main thread once a screen is up. The key is every input [rows] reads
     * (each by identity: a changed list is a new object), so a kept list is never stale. Light mode keeps only the tab
     * on screen and builds nothing ahead.
     */
    private class RowsMemo(val key: List<Any?>, val rows: List<BrowseRow>)
    private val rowsMemo = java.util.concurrent.ConcurrentHashMap<Tab, RowsMemo>()
    /** Review 1.22.2 A-N1: every input by reference (compared with ===), values by equality; never a hash code. */
    private fun rowsKey(tab: Tab): List<Any?> = listOf(tab, rowsVersion, profileLoading, profile?.id, favorites, recents, resume, guide.data, guide.shiftHours,
        visibleLive, moviesByCat, showsByCat, newestMovies, newestShows, visibleMovieCats, visibleShowCats,
        homePins, learned, newEpisodeCounts, watchedMovieIds, lineup, sportsOnHome, customConfig, myMovies, myShows)
    private fun sameKey(a: List<Any?>, b: List<Any?>): Boolean = a.size == b.size && a.indices.all { i ->
        val x = a[i]; val y = b[i]
        x === y || ((x is Number || x is Boolean || x is String || x is Enum<*>) && x == y)
    }
    /** Background builds in flight, one per tab: the main thread waits for one, never builds a second copy (review B-B1). */
    private val rowsInFlight = java.util.concurrent.ConcurrentHashMap<Tab, kotlinx.coroutines.Deferred<List<BrowseRow>>>()
    /** Bumped when a background build is kept, so a screen showing older kept rows picks the new ones up. */
    var rowsKeptTick by mutableIntStateOf(0); private set

    /**
     * [rows] for [tab], from the kept list when nothing it reads has changed. A build already running in the background
     * is used, never repeated: the screen shows the last kept rows meanwhile (or, with none, waits for that build).
     * rows() may run off the main thread, so it must not write state.
     */
    fun rowsCached(tab: Tab): List<BrowseRow> {
        val k = rowsKey(tab)
        val kept = rowsMemo[tab]
        if (kept != null && sameKey(kept.key, k)) { RowsStats.hits++; return kept.rows }
        // Kept rows that are out of date stay on screen while one background build replaces them (rowsKeptTick then
        // brings the new ones in); only a tab never built yet, or Light mode, builds on the main thread.
        if (kept != null && !light) { buildInBackground(tab); RowsStats.served++; return kept.rows }
        rowsInFlight[tab]?.takeIf { it.isActive }?.let { d ->
            val r = runCatching { kotlinx.coroutines.runBlocking { d.await() } }.getOrNull()
            if (r != null) { RowsStats.waited++; return r }
        }
        val t0 = android.os.SystemClock.uptimeMillis()
        val r = rows(tab)
        RowsStats.lastBuildMs = android.os.SystemClock.uptimeMillis() - t0; RowsStats.misses++; RowsStats.mainBuilds++
        if (light) rowsMemo.keys.retainAll(setOf(tab))
        rowsMemo[tab] = RowsMemo(k, r)
        return r
    }

    /**
     * 1.49.2: whether something that could fill an empty [tab] is still on its way. A page with nothing on it said "Nothing here yet" at once: after a
     * pick on "Who's watching?" the rows kept from while that person's lists were being built (none) were served until the first
     * real build was done, about 9 s on the living room TV. [late]: it has been long enough that only work still running counts.
     */
    fun stillLoading(tab: Tab, late: Boolean): Boolean {
        if (profileLoading || sessionBuilding || syncStatus is SyncStatus.Updating) return true
        rowsKeptTick // read, so a build that lands is noticed
        if (rowsInFlight[tab]?.isActive == true) return true
        if (late) return false
        if (rowsMemo[tab]?.let { sameKey(it.key, rowsKey(tab)) } != true) return true
        return when (tab) {
            Tab.HOME -> !sportsLooked && (sportsOnHome || learned.teamsAllowed && me.proctor.shieldplayer.sync.Teams.selected(sync.store).isNotEmpty())
            Tab.LIVE -> sched.atMs == 0L && !sched.failed && !me.proctor.shieldplayer.preview.Preview.active
            else -> false
        }
    }
    /** The sports rows have been worked out at least once since the app or this person's Home opened. */
    private var sportsLooked by mutableStateOf(false)

    /** One background build of [tab] at a time; it goes again if what it read changed while it ran. */
    private fun buildInBackground(tab: Tab) {
        if (rowsInFlight[tab]?.isActive == true) return
        scope.launch(Dispatchers.Main.immediate) {
            for (pass in 0 until 3) {
                val k = rowsKey(tab)
                val d = buildAsync(tab)
                val r = try { d.await() } catch (e: kotlinx.coroutines.CancellationException) { rowsInFlight.remove(tab, d); throw e } catch (e: Exception) { null }
                rowsInFlight.remove(tab, d)
                if (r == null) return@launch
                if (sameKey(rowsKey(tab), k)) { rowsMemo[tab] = RowsMemo(k, r); RowsStats.background++; rowsKeptTick++; return@launch }
            }
            // Recheck N1: it kept changing; the screen asks again (and builds again) on the next frame.
            rowsKeptTick++
        }
    }

    /** A cancellable background build of [tab], registered so the main thread can wait for it and a player can stop it. */
    private fun buildAsync(tab: Tab): kotlinx.coroutines.Deferred<List<BrowseRow>> =
        scope.async(Dispatchers.Default) { ensureActive(); beforeWork("rows"); rows(tab) }.also { rowsInFlight[tab] = it }

    private var prewarmJob: Job? = null
    /** Builds the other tabs' rows (and this one, if its kept rows are out of date) off the main thread. Not in Light mode. */
    fun prewarmRows(current: Tab) {
        if (light) return
        prewarmJob?.cancel()
        prewarmJob = scope.launch(Dispatchers.Main.immediate) {
            delay(400)
            // Recheck S2: a cancelled build ahead stops here (CancellationException is never swallowed).
            if (me.proctor.shieldplayer.ui.ServicePrefs.top10Home(ctx)) catchingNotCancel { buildTop10() }
            for (tab in listOf(current) + Tab.nav.filter { it != current }) {
                ensureActive()
                val k = rowsKey(tab)
                if (rowsMemo[tab]?.let { sameKey(it.key, k) } == true) continue
                val mine = rowsInFlight[tab]?.takeIf { it.isActive } == null
                val d = if (mine) buildAsync(tab) else rowsInFlight[tab]!!
                val r = try { d.await() } catch (e: kotlinx.coroutines.CancellationException) { if (mine) { d.cancel(); rowsInFlight.remove(tab, d) }; throw e } catch (e: Exception) { null }
                if (mine) rowsInFlight.remove(tab, d) // never a build this loop didn't start
                if (r != null && sameKey(rowsKey(tab), k)) { rowsMemo[tab] = RowsMemo(k, r); RowsStats.background++; if (tab == current) rowsKeptTick++ }
            }
        }
    }

    /** For tests: the tabs whose rows are kept now. */
    fun keptTabs(): Set<Tab> = rowsMemo.keys.toSet()

    /** For tests: background row builds still running. */
    fun rowsBuildsInFlight(): Int = rowsInFlight.values.count { it.isActive }

    // Review 1.22.2 B-S2: Home's Top 10 match, kept per Top 10 list and catalog, so Home's first frame has its final rows.
    private class Top10Memo(val version: Int, val movies: List<Movie>, val shows: List<Show>, val tiles: List<Pair<Tile, Int>>)
    @Volatile private var top10Memo: Top10Memo? = null
    /** The kept Top 10 match when it is still current, else null. */
    fun top10Kept(): List<Pair<Tile, Int>>? = top10Memo?.takeIf { it.version == ServiceSync.top10Version && it.movies === visibleMovies && it.shows === visibleShows }?.tiles
    /** Works the Top 10 match out (off the main thread) and keeps it. */
    suspend fun buildTop10(): List<Pair<Tile, Int>> {
        top10Kept()?.let { return it }
        val v = ServiceSync.top10Version; val movies = visibleMovies; val shows = visibleShows
        val r = withContext(Dispatchers.Default) { NetflixTop10.match(withContext(Dispatchers.IO) { ServiceSync.top10(ctx) }, movies, shows) }
        top10Memo = Top10Memo(v, movies, shows, r)
        return r
    }

    /** Review B-N3: nothing is built while a player starts. */
    fun cancelPrewarm() { prewarmJob?.cancel(); rowsInFlight.values.forEach { it.cancel() }; rowsInFlight.clear() }

    /** Review A-N2: another account's rows (and its catalog) aren't kept. */
    fun clearKeptRows() { cancelPrewarm(); rowsMemo.clear(); top10Memo = null }

    fun rows(tab: Tab): List<BrowseRow> {
        val out = ArrayList<BrowseRow>()
        if (profileLoading) return out // living room review #12: the new person's rows are still being built
        when (tab) {
            Tab.HOME -> out += homeRows()
            Tab.LIVE -> {
                // 1.22.2: the Sports tab is gone; Live leads with Your Teams and "Sports on Now", put in by withSports from
                // the minute tick (never worked out here).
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
                if (newestMovies.isNotEmpty()) out += BrowseRow("movies:new", "Recently Added", newestMovies.map { Tile.Film(it) }, RowStyle.POSTER)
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
        return RowNames.distinct(out)
    }

    /** A query from the system's search hand-off: shown once the catalog is open. */
    private var pendingSearch: String? = null

    fun searchFromSystem(q: String) {
        searchQuery = q; searchUi.focusKey = null; searchOpenKeyboard = false
        if (creds != null && screen !is Screen.Login && screen !is Screen.Loading && screen !is Screen.Profiles && screen !is Screen.FirstRun) screen = Screen.Search else pendingSearch = q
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
        val favs = favorites.toHashSet().apply { addAll(favoriteEntries()) }
        val r = idx.search(query) { it.streamId in favs || feedHeadOf(it.streamId)?.let { h -> h in favs } == true }
        val resumeByMovie = resume.filter { it.kind == 'm' }.associateBy { it.id }
        return SearchOrder.rows(r.movies, r.shows, r.channels, { m -> Tile.Film(m, resumeByMovie[m.id]) }) { liveRow("search:live", "Channels", it) }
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
        return SearchOrder.rows(mv, sh, SearchOrder.channels(ch), { m -> Tile.Film(m, resumeFor('m', m.id)) }) { liveRow("search:live", "Channels", it) }
    }

    fun categoryName(categoryId: String): String? =
        library.live.firstOrNull { it.category.id == categoryId }?.category?.name
            ?: library.movieCats.firstOrNull { it.id == categoryId }?.name
            ?: library.showCats.firstOrNull { it.id == categoryId }?.name

    /** Channels in guide order: the provider's category order (no sports-first reshuffle). */
    fun guideChannels(): List<Pair<String, List<Channel>>> = visibleLive.map { it.category.name to it.channels }

    /** 1.22 item 5: the guide's All view, led by this profile's favorites and recently watched channels (GuideOrder). */
    fun guideChannelsYoursFirst(): List<Pair<String, List<Channel>>> {
        val all = guideChannels()
        // Review 1.22 B-S6: "Your channels" is worked out when the guide is opened from elsewhere and kept while the
        // viewer goes guide, channel, guide, so tuning a channel never moves their place in the guide.
        val picks = guidePicks ?: GuideOrder.picks(all, favoriteEntries(), FeedGrouping.toHeads(recents, ::feedHeadOf)).also { guidePicks = it }
        return GuideOrder.withPicks(all, picks)
    }
    @Volatile private var guidePicks: List<String>? = null
    /** A fresh visit to the guide (not back from a channel), or another profile: "Your channels" is worked out again. */
    fun refreshGuidePicks() { guidePicks = null }

    /** 1.14: the guide's filter, remembered per profile (synced). */
    var guideFilter: GuideFilter
        get() = GuideFilter.parse(Json.s(sync.store.value(pkey("cfg/guidefilter")), "f"))
        set(v) { sync.store.put(pkey("cfg/guidefilter"), Json.obj("f" to v.name)); rowsVersion++ }

    /** Guide channels under [f]. Sports only reuses Sports Now's candidates and detection. Call off the main thread for SPORTS. */
    fun guideChannels(f: GuideFilter, nowSec: Long = System.currentTimeMillis() / 1000): List<Pair<String, List<Channel>>> {
        val all = guideChannels()
        if (f == GuideFilter.ALL) return all
        val sports = if (f == GuideFilter.SPORTS) sportsChannelIds(nowSec) else emptySet()
        return GuideFilter.apply(all, f, { it.streamId in sports }, favoriteEntries(),
            hasGuide = { c -> guide.programs(c, nowSec - 1, nowSec + 12 * 3600).isNotEmpty() })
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

    /** [applyEdits] false: the caller applies the new catalog itself next (sign-in does, off the main thread). */
    private fun rebuildLib(applyEdits: Boolean = true) {
        guidePicks = null // review 1.22 B-S6: another profile's channels
        val cv = catalogView ?: return
        val id = sync.currentProfile ?: return
        lib?.profileId?.let { if (it != id) sync.sweepMoved(it) }
        // 1.48: never on a profile that's gone. Until somebody is picked the last person's name stays up.
        val p = profiles.firstOrNull { it.id == id }
        if (p == null && profiles.isNotEmpty()) { sync.profileLost(id); askWho() }
        else if (p != null && p.pin.isNotEmpty() && profile?.let { it.id != id } == true) { pinDue = id; askWho() } // matched to someone with a PIN
        profile = p ?: profile
        lib = me.proctor.shieldplayer.sync.ProfileLibrary(sync.store, id, cv, accountKeyNow)
        loadLayoutPrefs()
        loadLearned()
        val rules = Lineup.parse(lib?.lineup(), lib?.lineupHide(), lib?.lineupShow())
        // Another profile has its own channel edits: re-apply them to the provider's lineup (this rebuilds the caches).
        val rulesChanged = rules != lineup
        if (rulesChanged) lineup = rules
        val editsKey = profileEditsKey() // first: a migration it runs marks the edits as not applied yet (L1)
        if (!applyEdits) return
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
        showWatchedCache.clear()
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
        if (me.proctor.shieldplayer.preview.Preview.active) return // 1.37: made-up shows don't get new episodes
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
                        learnSeasons(show, info)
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
        learnSeasons(show, info)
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
        // Picked on the early "Who's watching?" before the catalog is ready: held until it is (garage 1.17).
        if (sessionBuilding) { pendingProfile = p; return }
        if (listsReadyFor(p.id)) { browseUis.clear(); sportsUi.clear(); finishPick(p); return }
        if (pendingPlay?.profileId != p.id) pendingPlay = null // 1.27: a Play Next pick belongs to the person it was made for
        // Living room review #12: this used to rebuild the whole catalog for the new person on the main thread (about
        // 3 s on the 2017 Shield). Now the new person's Home shows at once, rows "loading" for a moment, and the
        // rebuild (channel edits, feed grouping, hidden sections) runs on a background thread. #24: nothing of the
        // last person's Home (header, hero, rows) stays on screen meanwhile.
        sync.currentProfile = p.id; sync.cloudPace.person()
        pinDue = null; mustAsk = false; leftoverAskState = null
        val backToGuide = guide1.awaitingProfiles // 1.48: picked from the guide's Add people: back to it, not Home
        val at = sync.store.edits
        // Recheck S1 (#24): no row of the last person's is ever served, not even while the new one's are built.
        clearKeptRows(); sports = SportsRows(); sportsVersion++
        profile = profiles.firstOrNull { it.id == p.id } ?: p
        val cv = catalogView
        lib = cv?.let { me.proctor.shieldplayer.sync.ProfileLibrary(sync.store, p.id, it, accountKeyNow) }
        loadLayoutPrefs()
        whatsNew = WhatsNew.EMPTY
        profileLoading = true; sportsLooked = false
        browseUis.clear(); sportsUi.clear(); rowsVersion++
        screen = if (backToGuide) Screen.FirstRun else if (pendingSearch != null) { pendingSearch = null; Screen.Search } else Screen.Browse(Tab.HOME)
        profileSwitcher = false; markActive()
        showToast("Watching as ${p.name}")
        profileJob?.cancel()
        val rules = Lineup.parse(lib?.lineup(), lib?.lineupHide(), lib?.lineupShow())
        val editsKey = profileEditsKey()
        val edits = channelEdits()
        val raw = rawLibrary; val adult = showAdult
        profileJob = scope.launch {
            val built = catchingNotCancel { // C1: a newer pick cancels this one; never rebuild on its behalf
                withContext(Dispatchers.Default) {
                    beforeWork("profile")
                    val edited = raw.copy(live = runCatching { edits.apply(raw.live) }.getOrDefault(raw.live))
                    val collapsed = feeds.compute(edited.live)
                    val lib2 = edited.copy(live = collapsed.out)
                    Triple(lib2, collapsed, computeCaches(lib2, rules, adult))
                }
            }.getOrNull()
            if (sync.currentProfile != p.id) return@launch // switched again; that switch finishes the job
            val t0 = System.nanoTime()
            if (built == null || rawLibrary !== raw || showAdult != adult) { rebuildLib() } // the catalog changed meanwhile
            else {
                lineup = rules
                library = built.first; feeds.adopt(built.second); editsAppliedFor = editsKey
                assignCaches(built.third)
                loadLearned()
            }
            refreshLibrary()
            refreshNewBadges(); diffWhatsNew()
            profileLoading = false; listsAt = at
            rowsVersion++
            profileCommitMs = (System.nanoTime() - t0) / 1_000_000
            offerLeftovers()
            guideAfterProfiles() // the guide's next step reads this person's favorites, so it waits for them
        }
    }

    /**
     * 1.50: the person picked is the one everything on this TV is already built for, and nothing kept here has changed since, so
     * it isn't built again (part of the 9 s between a name and its rows on opening). A change synced from the hub, or made
     * on the setup page, while the names were up counts at once, before it has reached the lists.
     */
    private fun listsReadyFor(id: String): Boolean = id == sync.currentProfile && id == profile?.id && id == lib?.profileId && !profileLoading &&
        catalogView != null && listsAt == sync.store.edits && editsAppliedFor == profileEditsKey()
    /** [me.proctor.shieldplayer.sync.RecordStore.edits] as the lists on screen were built. */
    private var listsAt = -1

    /** The person picked on open is the one sign-in already built everything for: just go to their Home. */
    private fun finishPick(p: me.proctor.shieldplayer.sync.Profile) {
        profile = profiles.firstOrNull { it.id == p.id } ?: p
        pinDue = null; mustAsk = false; offerLeftovers(); sync.cloudPace.person()
        screen = if (pendingSearch != null) { pendingSearch = null; Screen.Search } else Screen.Browse(Tab.HOME)
        profileSwitcher = false; markActive()
        showToast("Watching as ${p.name}")
        if (guideAfterProfiles()) return // 1.39: the guide's Add people comes back to the guide
        // 1.27: a Play Next pick waiting on "Who's watching?" plays for the person it belongs to; anyone else, Home.
        pendingPlay?.let { t -> if (t.profileId == p.id) startHomePick(t) else pendingPlay = null }
    }

    /** Tests: the main-thread part of the last profile switch's finish, in ms. */
    var profileCommitMs = 0L; private set

    /** True while a profile switch is still building the new person's lists (living room review #12). */
    var profileLoading by mutableStateOf(false)
        private set
    private var profileJob: kotlinx.coroutines.Job? = null

    fun addProfile(name: String): me.proctor.shieldplayer.sync.Profile {
        val p = me.proctor.shieldplayer.sync.Profiles(sync.store).add(name)
        profiles = me.proctor.shieldplayer.sync.Profiles(sync.store).list()
        return p
    }

    fun setProfileAvatar(id: String, avatar: String?) { me.proctor.shieldplayer.sync.Profiles(sync.store).setAvatar(id, avatar); refreshProfiles() }
    fun setProfileColor(id: String, color: Long?) { me.proctor.shieldplayer.sync.Profiles(sync.store).setColor(id, color); refreshProfiles() }

    /**
     * 1.47: Rename on "Who's watching?", with the setup page's rules (24 characters, never blank) and the same record, so
     * it reaches the hub and the other TVs the same way. False when there's no name left to save.
     */
    fun renameProfile(id: String, name: String): Boolean {
        val n = me.proctor.shieldplayer.sync.HubCore.clean(name.trim(), me.proctor.shieldplayer.sync.Profiles.NAME_MAX).trim()
        if (n.isEmpty()) return false
        me.proctor.shieldplayer.sync.Profiles(sync.store).rename(id, n)
        refreshProfiles()
        profile = profiles.firstOrNull { it.id == profile?.id } ?: profile // also before the catalog is ready
        return true
    }

    // ---- hub invite: the hub offers, this TV shows a code, the admin approves it with `catseye invite approve <code>`
    var inviteOffer by mutableStateOf<me.proctor.shieldplayer.sync.SyncManager.InviteOffer?>(null)
    /** The code this TV shows while it waits for approval (null until the viewer chose to join). */
    var inviteCode by mutableStateOf<String?>(null)
    /** After joining: ask, separately, whether this TV's own logins go to the household pool. */
    var shareLoginsAsk by mutableStateOf(false)
    private var invitePoll: kotlinx.coroutines.Job? = null
    private fun lookForInvite() = scope.launch {
        if (me.proctor.shieldplayer.preview.Preview.active) return@launch // 1.37: preview never looks for a hub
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
            if (ticket == null) { inviteOffer = null; showToast(me.proctor.shieldplayer.sync.HubWords.DOWN + ". Try again from Settings > Hub and sync."); return@launch }
            inviteCode = ticket.code
            val until = System.currentTimeMillis() + 10 * 60_000L
            while (System.currentTimeMillis() < until) {
                kotlinx.coroutines.delay(2500)
                val r = withContext(Dispatchers.IO) { sync.pollInvite(o, ticket) } ?: continue
                inviteOffer = null; inviteCode = null
                when (r) {
                    is me.proctor.shieldplayer.sync.SyncManager.PairResult.Failed -> showToast(r.message)
                    is me.proctor.shieldplayer.sync.SyncManager.PairResult.Done -> {
                        showToast("Connected to ${o.hubName}. Your lists will sync.")
                        // 1.17: a fresh TV signs in with a login from the household pool instead of waiting on the form.
                        if (me.proctor.shieldplayer.sync.HubSignIn.shouldTry(true, Prefs.load(ctx) != null, screen == Screen.Login)) signInThroughHub(o.hubName)
                        else shareLoginsAsk = r.canShare
                        scope.launch { kotlinx.coroutines.delay(5_000); withContext(Dispatchers.IO) { sync.mainTvTip() }?.let { showToast(it) } }
                    }
                    is me.proctor.shieldplayer.sync.SyncManager.PairResult.Ask -> joinAsk = r
                    else -> showToast("Connected to ${o.hubName}.")
                }
                refreshProfiles()
                return@launch
            }
            inviteOffer = null; inviteCode = null
            showToast("The code wasn't approved in time. The hub can send a new invite.")
        }
    }
    /** Set while signing in through the hub, and the message when it couldn't (shown on the sign-in screen). */
    var hubSignInNote by mutableStateOf<String?>(null)
    /** 1.39: why the last hub sign-in didn't work, in the error table's words, with Try again (null: none). */
    var hubSignInErr by mutableStateOf<SetupCopy.Err?>(null)

    // ------------------------------------------------------------------ 1.39 first-run guide

    /** Where the guide is and what was answered. Kept here, so a hop to sign in, Settings or profiles keeps it. */
    class Guide {
        var path by mutableStateOf(FirstRun.Path.UNDECIDED)
        var step by mutableStateOf(FirstRun.Step.WELCOME)
        val history = androidx.compose.runtime.mutableStateListOf<FirstRun.Step>()
        /** Kept across Back and errors (F11): the name picked or typed, the hub address and the code. */
        var name by mutableStateOf<String?>(null)
        var typedName by mutableStateOf("")
        var hubUrl by mutableStateOf("")
        var code by mutableStateOf("")
        val skipped = androidx.compose.runtime.mutableStateListOf<FirstRun.Step>()
        var facts by mutableStateOf(FirstRun.Facts())
        var error by mutableStateOf<SetupCopy.Err?>(null)
        var busy by mutableStateOf(false)
        /** Opened again from Settings: Back on its first screen returns to Settings, and nothing is cleared. */
        var reopened = false
        /** The guide handed off to the sign-in screen (or the hub sign-in) and comes back when it lands. */
        var awaitingSignIn = false
        /** The guide opened "Who's watching?" (Add people) and comes back after a pick. */
        var awaitingProfiles = false
        /** Hubs the person said aren't theirs ("That's not mine", "None of these"): never picked for them later. */
        val rejected = androidx.compose.runtime.mutableStateListOf<String>()
        /** Home hub's "Not yet, show me how" is open. */
        var howTo by mutableStateOf(false)
        /** A [guideNext] is in flight (review 1.39 L3). */
        @Volatile var moving = false
        /** Opened from the sign-in screen's Add a login: Back on its first step returns there. */
        var fromSignIn = false
        /** 1.46: the betting question came up in this run, so its step (and the count) stays. */
        var bettingSeen = false
        /** How many it added (the Done list). */
        var favoritesAdded = 0
    }
    val guide1 = Guide()

    /** A1: a fresh TV gets the guide; a TV joined to a hub tries the hub's logins again (1.38 leftover: it sat on the
     *  sign-in screen with no retry after a restart); anything else gets the sign-in screen. */
    private fun firstScreenWithNoLogin(): Screen {
        val hasProfiles = runCatching { me.proctor.shieldplayer.sync.Profiles(sync.store).list().isNotEmpty() }.getOrDefault(true)
        if (FirstRun.shouldShow(false, sync.mode != me.proctor.shieldplayer.sync.SyncManager.Mode.NONE, hasProfiles, Prefs.firstRunDone(ctx), me.proctor.shieldplayer.preview.Preview.active)) {
            guide1.step = FirstRun.Step.WELCOME; return Screen.FirstRun
        }
        if (sync.mode == me.proctor.shieldplayer.sync.SyncManager.Mode.CLIENT) {
            // Review 1.39 M1: after Sign out here, the household login isn't taken back on its own.
            if (Prefs.signedOutHere(ctx)) hubSignInErr = SetupCopy.SIGNED_OUT else signInThroughHub(sync.hubName ?: "your hub")
        }
        return Screen.Login
    }

    /** Reads what's true now for the guide's next move (the hub's PIN, logins and main TV when joined). */
    suspend fun refreshGuideFacts() {
        val mode = sync.mode
        val joined = mode == me.proctor.shieldplayer.sync.SyncManager.Mode.CLIENT
        val v = if (joined) withContext(Dispatchers.IO) { runCatching { sync.streams() }.getOrNull() } else null
        guide1.facts = FirstRun.Facts(
            signedIn = creds != null, joined = joined || mode == me.proctor.shieldplayer.sync.SyncManager.Mode.SELF,
            builtInHub = mode == me.proctor.shieldplayer.sync.SyncManager.Mode.SELF,
            canMakePin = v != null && !v.pinSet && (v.setupUntil ?: 0L) > System.currentTimeMillis(),
            pinSet = v?.pinSet == true,
            hubHasLogins = if (joined) (v?.logins?.isNotEmpty() ?: guide1.facts.hubHasLogins) else true,
            priorityTvExists = v?.priorityTvExists ?: true,
            // Once seen, the step stays in this run (its count and Back stay right); a profile with favorites isn't asked.
            askFavorites = guide1.step == FirstRun.Step.FAVORITES || FirstRun.Step.FAVORITES in guide1.history ||
                (!Prefs.favoritesAsked(ctx) && favorites.isEmpty()),
            askBetting = guide1.bettingSeen || Prefs.bettingAsk(ctx),
        )
    }

    /** Moves the guide to [to], remembering where it was for Back. */
    fun guideGo(to: FirstRun.Step) {
        val g = guide1
        g.error = null
        if (to == FirstRun.Step.SIGN_IN && creds == null) { g.history.add(g.step); g.step = to; g.awaitingSignIn = true; screen = Screen.Login; return }
        if (to != g.step) g.history.add(g.step)
        g.step = to
        screen = Screen.FirstRun
    }

    /** The step after the current one, with the facts read fresh. [skip]: the person chose Skip this step. */
    fun guideNext(skip: Boolean = false) {
        val g = guide1
        // Review 1.39 L3: one move at a time; a second press during the hub round trip is ignored.
        if (g.moving) return
        g.moving = true
        g.awaitingProfiles = false // 1.48: moving on by hand while a pick is still loading: the pick doesn't move it a second time
        if (skip) g.skipped.add(g.step) else g.skipped.remove(g.step)
        if (g.step == FirstRun.Step.FAVORITES) { Prefs.setFavoritesAsked(ctx); closeBring() }
        if (g.step == FirstRun.Step.BETTING) { g.bettingSeen = true; Prefs.setBettingAsked(ctx) }
        scope.launch { try { refreshGuideFacts(); guideGo(FirstRun.next(g.path, g.facts, g.step)) } finally { g.moving = false } }
    }

    /** Back: the step before, keeping what was typed. False on the first screen (the caller asks to leave). */
    fun guideBack(): Boolean {
        val g = guide1
        g.error = null
        closeBring()
        // Second opinion Q3-1, Q3-2: a sign-in or profile pick still in flight can't pull the TV back into the guide.
        g.awaitingSignIn = false; g.awaitingProfiles = false
        val prev = g.history.removeLastOrNull() ?: run {
            // Back to the Settings section it was opened from (not the menu's first section).
            if (g.reopened) { g.reopened = false; SettingsMenu.open(this, if (g.path == FirstRun.Path.MORE_TVS) SettingsMenu.Block.HUB_AND_SYNC else SettingsMenu.Block.ACCOUNT, null); return true }
            if (g.fromSignIn) { g.fromSignIn = false; screen = Screen.Login; return true }
            return false
        }
        g.step = prev
        if (prev == FirstRun.Step.WELCOME) g.path = FirstRun.Path.UNDECIDED
        screen = Screen.FirstRun
        return true
    }

    /** The sign-in screen's Back while the guide sent it there: back into the guide. */
    fun guideBackFromSignIn(): Boolean {
        if (!guide1.awaitingSignIn) return false
        return guideBack()
    }

    /** A sign-in the guide started has landed: carry on after it. */
    private fun guideAfterSignIn() {
        val g = guide1
        scope.launch {
            refreshGuideFacts()
            val from = if (g.step == FirstRun.Step.SIGN_IN || g.path == FirstRun.Path.ONLY_TV || g.path == FirstRun.Path.TV_HUB) FirstRun.Step.SIGN_IN else FirstRun.Step.JOIN
            g.step = from
            guideGo(FirstRun.next(g.path, g.facts, from))
        }
    }

    /** After "Who's watching?" (opened from the guide's Add people), the guide picks up at the next step. */
    fun guideAfterProfiles(): Boolean {
        if (!guide1.awaitingProfiles) return false
        guide1.awaitingProfiles = false
        guideNext()
        return true
    }

    /** The sign-in screen's Add a login (a joined TV whose hub has no logins): the guide's Add logins step. */
    fun guideAddLoginFromSignIn() {
        val g = guide1
        g.history.clear(); g.error = null; g.fromSignIn = true; g.reopened = false
        g.path = FirstRun.Path.MORE_TVS
        g.facts = g.facts.copy(joined = true, hubHasLogins = false)
        g.step = FirstRun.Step.LOGINS
        screen = Screen.FirstRun
    }

    /** Settings > Profiles and account > Set-up guide, or Hub and sync > Set up more TVs ([moreTvs]). Clears nothing. */
    fun openGuide(moreTvs: Boolean) {
        val g = guide1
        g.history.clear(); g.error = null; g.reopened = true; g.bettingSeen = false; g.awaitingSignIn = false; g.awaitingProfiles = false; g.code = ""
        g.name = sync.deviceName
        g.path = if (moreTvs) FirstRun.Path.MORE_TVS else FirstRun.Path.UNDECIDED
        g.step = if (moreTvs) FirstRun.Step.HOME_HUB else FirstRun.Step.WELCOME
        scope.launch { refreshGuideFacts() }
        screen = Screen.FirstRun
    }

    /** Done's Start watching (or leaving the guide once signed in). */
    fun guideFinish() {
        Prefs.setFirstRunDone(ctx)
        guide1.reopened = false; guide1.history.clear()
        guide1.awaitingSignIn = false; guide1.awaitingProfiles = false; guide1.fromSignIn = false; guide1.code = ""
        screen = if (creds != null) Screen.Browse(Tab.HOME) else Screen.Login
    }

    /** The guide's Join: names this TV, pairs with the code, then signs in from the household's logins. */
    fun guideJoin() {
        val g = guide1
        if (g.busy) return
        val code = FirstRun.cleanCode(g.code)
        if (code.length < 8) { g.error = SetupCopy.WRONG_CODE; return }
        g.busy = true; g.error = null
        scope.launch {
            // Second opinion Q1-5: the name goes out with the pairing and is kept only once the hub took it.
            val name = g.name?.takeIf { FirstRun.nameProblem(it) == null }
            val r = withContext(Dispatchers.IO) { sync.pair(g.hubUrl, code, name) }
            g.busy = false
            when (r) {
                is me.proctor.shieldplayer.sync.SyncManager.PairResult.Failed -> g.error = r.err ?: SetupCopy.GENERIC
                is me.proctor.shieldplayer.sync.SyncManager.PairResult.Ask -> { g.code = ""; joinAsk = r; refreshGuideFacts() }
                is me.proctor.shieldplayer.sync.SyncManager.PairResult.OtherHome -> { g.code = ""; refreshGuideFacts() } // asked by [homeAsk]
                is me.proctor.shieldplayer.sync.SyncManager.PairResult.Done -> {
                    g.code = "" // second opinion Q2-3: the code is spent
                    guideJoined()
                }
            }
        }
    }

    private suspend fun guideJoined() {
        refreshGuideFacts()
        if (creds == null && guide1.facts.hubHasLogins) { guide1.awaitingSignIn = true; signInThroughHub(sync.hubName ?: "your hub") }
        else guideNext()
    }

    /** 1.48: the join's profile question is answered: carry on where it was asked, which with no login here means signing in. */
    private suspend fun joinCarriesOn() {
        if (screen is Screen.FirstRun && guide1.step == FirstRun.Step.JOIN) guideJoined()
        else if (me.proctor.shieldplayer.sync.HubSignIn.shouldTry(true, creds != null, screen == Screen.Login)) signInThroughHub(sync.hubName ?: "your hub")
    }

    /** The guide's Make this TV the hub: the built-in hub, then this TV signs in with its own login. */
    fun guideBecomeHub() {
        scope.launch {
            withContext(Dispatchers.IO) { sync.becomeHub() }
            guide1.path = FirstRun.Path.TV_HUB
            guideNext()
        }
    }
    private var askProfileNext = false
    /** 1.38: a join waiting on "which household profile is yours?" (nothing syncs until it's answered). */
    private val joinQ = me.proctor.shieldplayer.sync.JoinQuestion()
    private var joinAskState by mutableStateOf<me.proctor.shieldplayer.sync.SyncManager.PairResult.Ask?>(null)
    var joinAsk: me.proctor.shieldplayer.sync.SyncManager.PairResult.Ask?
        get() = joinAskState
        set(v) { if (v != null) joinQ.asked(v) else joinQ.answered(); joinAskState = joinQ.showing }
    /** "Decide later": the prompt closes, the join stays open (nothing syncs) and Settings offers to reopen it. */
    fun decideJoinLater() { joinQ.decideLater(); joinAskState = null }
    val joinWaiting: Boolean get() = joinQ.waiting || sync.joinPending
    /** Settings > Hub and sync, "Pick a profile to finish joining": asks the hub again and reopens the prompt. */
    fun reopenJoin() {
        scope.launch {
            when (val r = withContext(Dispatchers.IO) { sync.finishJoin(null, null) }) {
                is me.proctor.shieldplayer.sync.SyncManager.PairResult.Ask -> { joinQ.reopen(r); joinAskState = r }
                is me.proctor.shieldplayer.sync.SyncManager.PairResult.Failed -> showToast(r.message)
                is me.proctor.shieldplayer.sync.SyncManager.PairResult.OtherHome -> {}
                else -> { joinQ.answered(); joinAskState = null; showToast("Joined. Your lists will sync."); refreshProfiles(); joinCarriesOn() }
            }
        }
    }
    /** 1.51: Google Drive's screens. */
    val google by lazy { me.proctor.shieldplayer.cloud.CloudSetup(sync, scope, object : me.proctor.shieldplayer.cloud.CloudSetup.Host {
        override fun toast(text: String) = showToast(text)
        override fun changed() = refreshProfiles()
        // The names, and the guide goes on after a pick, as after Add people.
        override fun arrived() { refreshProfiles(); guide1.awaitingProfiles = true; openProfiles() }
        override fun typeName() { guide1.awaitingProfiles = true; openProfiles() }
    }) }

    /** Somebody with a PIN this TV was never told: no PIN typed here can be right until one is made. */
    fun lockedHere(p: me.proctor.shieldplayer.sync.Profile) = google.on && p.pin == me.proctor.shieldplayer.cloud.CloudFiles.PIN_SET

    /** 1.51: "Should they mix with this home's lists?", in the join itself ([homeAsk]) or later in Settings. */
    fun answerOtherHome(same: Boolean) {
        val joining = sync.joinPending
        sync.homeAsk.value = null
        scope.launch {
            if (!joining) { withContext(Dispatchers.IO) { if (same) sync.cloud?.sameHousehold() else sync.cloudOff(send = false) }; if (!same) showToast(me.proctor.shieldplayer.cloud.CloudCopy.OFF_HERE); return@launch }
            val r = withContext(Dispatchers.IO) { sync.finishJoin(null, null, sameHome = same) }
            if (r is me.proctor.shieldplayer.sync.SyncManager.PairResult.Ask) joinAsk = r
            if (r is me.proctor.shieldplayer.sync.SyncManager.PairResult.Failed) showToast(r.message)
            refreshProfiles()
            if (r is me.proctor.shieldplayer.sync.SyncManager.PairResult.Done) { showToast("Joined. Your lists will sync."); joinCarriesOn() }
        }
    }
    /** Back: the join stays open, and nothing syncs. "Pick a profile to finish joining" in Settings brings the question back. */
    fun otherHomeLater() { sync.homeAsk.value = null; showToast(me.proctor.shieldplayer.cloud.CloudCopy.HOME_LATER) }

    fun answerJoin(choices: Map<String, String>) {
        scope.launch {
            val r = withContext(Dispatchers.IO) { sync.finishJoin(null, choices) }
            joinAsk = r as? me.proctor.shieldplayer.sync.SyncManager.PairResult.Ask
            if (r is me.proctor.shieldplayer.sync.SyncManager.PairResult.Failed) showToast(r.message)
            if (r is me.proctor.shieldplayer.sync.SyncManager.PairResult.Done) showToast("Joined. Your lists will sync.")
            refreshProfiles()
            if (r is me.proctor.shieldplayer.sync.SyncManager.PairResult.Done) joinCarriesOn()
        }
    }

    /** Signs in with a login from the joined hub's pool, then opens "Who's watching?". The form stays the fallback. */
    /** 1.38 "Use my home hub" on the sign-in screen: pair with the hub's code (the installer's setup code, or a TV
     *  code), then sign in from the household's logins. Null when it worked, else the message to show. */
    suspend fun joinHubFromSignIn(url: String, code: String): String? {
        val r = withContext(Dispatchers.IO) { sync.pair(url, code.filter { it.isDigit() }) }
        return when (r) {
            is me.proctor.shieldplayer.sync.SyncManager.PairResult.Failed -> r.message
            is me.proctor.shieldplayer.sync.SyncManager.PairResult.Ask -> { joinAsk = r; null }
            is me.proctor.shieldplayer.sync.SyncManager.PairResult.OtherHome -> null
            is me.proctor.shieldplayer.sync.SyncManager.PairResult.Done -> { signInThroughHub(sync.hubName ?: "your hub"); null }
        }
    }

    /** A login leased from the household's pool: loaded, saved marked as the household's, never kept for the form. */
    internal fun loadLeased(c: Credentials) = fullLoad(c, fromSaved = false, fromHub = true)

    fun signInThroughHub(hubName: String) {
        Prefs.setSignedOutHere(ctx, false) // the person (or a fresh join) asked for the household login
        scope.launch {
            hubSignInNote = "Signing in through your home hub ($hubName)\u2026"
            hubSignInErr = null
            when (val r = withContext(Dispatchers.IO) { sync.leaseForSignIn() }) {
                is me.proctor.shieldplayer.sync.HubSignIn.Result.Got -> {
                    hubSignInNote = null
                    showToast(me.proctor.shieldplayer.sync.HubSignIn.signedInNote(hubName))
                    askProfileNext = true
                    loadLeased(r.creds)
                }
                else -> {
                    hubSignInNote = null
                    hubSignInErr = me.proctor.shieldplayer.sync.HubSignIn.err(r)
                    // The guide waits on the sign-in: an empty pool goes to its Add logins step instead of the form.
                    if (guide1.awaitingSignIn && (screen is Screen.Login || screen is Screen.FirstRun || screen is Screen.Loading)) { guide1.awaitingSignIn = false; scope.launch { refreshGuideFacts(); guide1.facts = guide1.facts.copy(hubHasLogins = r != me.proctor.shieldplayer.sync.HubSignIn.Result.NoLogins); guideGo(FirstRun.next(guide1.path, guide1.facts, FirstRun.Step.JOIN)) } }
                }
            }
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
            sync.touch(); sync.cloudPace.player(s is Screen.Player || s is Screen.VodPlayer)
            val (name, title) = describeScreen(s)
            withContext(Dispatchers.IO) { sync.reportStatus(name, title, profile?.name, BuildConfig.VERSION_NAME) }
        }
    }

    init {
        startStatusReports()
        lookForInvite()
        if (me.proctor.shieldplayer.ui.TrailerPreviews.recoverFromCrash(ctx)) scope.launch { kotlinx.coroutines.delay(2500); showToast("A trailer stopped the app last time.") }
    }

    fun refreshProfiles() { profiles = me.proctor.shieldplayer.sync.Profiles(sync.store).list(); rebuildLib(); refreshLibrary(); browseUis.clear(); sportsUi.clear(); rowsVersion++ }

    fun isFavorite(id: String) = id in favorites || (feedHeadOf(id) ?: id) in favoriteEntries()

    /** 1.16.2 (M4): the entry a grouped feed shows under (its group's first member), or null when it has no group. */
    fun feedHeadOf(id: String): String? = feeds.groupOf(id)?.members?.firstOrNull()?.streamId
    /** Favorites as the entries lists show: a favorite saved on any feed of a group counts for the group. */
    fun favoriteEntries(): List<String> = FeedGrouping.toHeads(favorites, ::feedHeadOf)


    /** A saved title this provider doesn't have: shown greyed, "Not on this service". */
    private fun missingMovie(m: me.proctor.shieldplayer.sync.ProfileLibrary.Missing) =
        Movie(MISSING + m.key, m.title + " \u00B7 Not on this service", null, null, "", 0, "mp4")
    private fun missingShow(m: me.proctor.shieldplayer.sync.ProfileLibrary.Missing) =
        Show(MISSING + m.key, m.title + " \u00B7 Not on this service", null, null, null, null, null, "", 0)

    /** 1.48: a saved title or channel this service doesn't have: it can only be removed. */
    fun isMissing(tile: Tile): Boolean = when (tile) { is Tile.Live -> tile.channel.streamId; is Tile.Film -> tile.movie.id; is Tile.Series -> tile.show.id }.startsWith(MISSING)

    fun inMyList(tile: Tile) = when (tile) {
        // 1.48.1: a title listed twice is one saved title, so both listings say so (the lists hold the first).
        is Tile.Film -> tile.movie.id in myMovies || tile.movie.id.startsWith(MISSING) || lib?.inMovies(tile.movie) == true
        is Tile.Series -> tile.show.id in myShows || tile.show.id.startsWith(MISSING) || lib?.inShows(tile.show) == true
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

    /** 1.40.1: the favorites as the Favorite Channels row shows them (entries this provider has and that are visible). */
    fun favoriteRowIds(): List<String> = favoriteEntries().filter { it in liveById && it in visibleChannelIds }

    /** 1.40.1: the reorder moves Hold OK offers on [channel] in a Favorite Channels row. */
    fun favoriteMoves(channel: Channel): List<FavoriteOrder.Move> =
        if (channel.streamId.startsWith(MISSING)) emptyList() else FavoriteOrder.moves(favoriteRowIds(), feedHeadOf(channel.streamId) ?: channel.streamId)

    /**
     * 1.40.1: moves a favorite in the row and saves the order for this profile (synced). A grouped entry moves with every
     * feed of its group that's a favorite. The guide's "Your channels" is worked out again.
     */
    fun moveFavorite(channel: Channel, move: FavoriteOrder.Move) {
        val l = lib ?: return
        val head = feedHeadOf(channel.streamId) ?: channel.streamId
        val next = FavoriteOrder.apply(favoriteEntries(), favoriteRowIds(), head, move) ?: return
        val ordered = next.flatMap { h -> favorites.filter { (feedHeadOf(it) ?: it) == h } }.mapNotNull { liveById[it] }
        l.setFavoriteOrder(ordered)
        refreshLibrary(); refreshGuidePicks(); rowsVersion++
    }

    // ---------------------------------------------------------------- 1.45 Bring your favorites

    /** Open only while its screen or the guide's step is (spec.md "1.45"). */
    var bring by mutableStateOf<BringState?>(null); private set

    /** Starts it for the profile watching now; what an open one holds is kept. */
    fun startBring(): BringState = bring ?: run {
        val pid = sync.currentProfile
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        BringState(
            source = {
                // Only what this profile sees: hidden sections and channels and locked categories aren't in it at all.
                val seen = visibleLive.sortedBy { ChannelEdits.isCustom(it.category.id) }.flatMap { g -> g.channels.map { it to g.category.name } }
                BringMatcher(seen, java.util.Locale.getDefault().country.ifEmpty { "US" }, java.util.TimeZone.getDefault().id.substringAfterLast('/', "").replace('_', ' ').ifEmpty { null },
                    record = { feeds.groupOf(it)?.let { g -> feeds.record(feeds.ranked(g).first().streamId) } ?: feeds.record(it) }, feeds = { feeds.groupOf(it)?.size ?: 1 })
            },
            // Listed twice under one guide id: the other listing being a favorite counts.
            favorite = { id -> isFavorite(id) || liveById[id]?.let { it.epgId != null && lib?.isFavorite(it) == true } == true },
            saver = { ids -> if (sync.currentProfile != pid) null else addFavorites(ids) },
            undoer = { keys -> if (sync.currentProfile == pid) { lib?.removeFavorites(keys); afterFavorites() } },
            onMain = { f -> main.post { f() } },
            // 1.46: movies and shows, from what this profile sees too.
            titleSource = { TitleMatcher(visibleMovies.map { it to categoryName(it.categoryId).orEmpty() }, visibleShows.map { it to categoryName(it.categoryId).orEmpty() }, java.util.Locale.getDefault().country.ifEmpty { "US" }) },
            inMyList = { id -> if (id.startsWith("m:")) id.drop(2) in myMovies || movieById[id.drop(2)]?.let { lib?.inMovies(it) } == true else id.drop(2) in myShows || showById[id.drop(2)]?.let { lib?.inShows(it) } == true },
            titleSaver = { ids ->
                val l = lib
                if (l == null || sync.currentProfile != pid) null else {
                    val movies = visibleMovies.mapTo(HashSet()) { it.id }; val shows = visibleShows.mapTo(HashSet()) { it.id } // still visible, checked again
                    l.addTitles(ids.mapNotNull { id -> val x = id.drop(2); if (id.startsWith("m:")) movieById[x]?.takeIf { x in movies } else showById[x]?.takeIf { x in shows } }).also { if (it.isNotEmpty()) afterFavorites() }
                }
            },
            titleUndoer = { keys -> if (sync.currentProfile == pid) { lib?.removeTitles(keys); afterFavorites() } },
        ).also { bring = it }
    }

    fun closeBring() { bring?.phoneOn = false; bring = null }

    /** Settings > Live TV and guide > Bring your favorites. */
    fun openBring() { closeBring(); startBring(); screen = Screen.BringFavorites }

    /** Adds the channels still on this service and still visible, in order; a grouped entry by its first feed, as Hold OK does. */
    private fun addFavorites(ids: List<String>): me.proctor.shieldplayer.sync.ProfileLibrary.Added? {
        val l = lib ?: return null
        val chans = ids.filter { it in visibleChannelIds && !isFavorite(it) }.mapNotNull { id -> liveById[feedHeadOf(id) ?: id] }
        return l.addFavorites(chans).also { afterFavorites() }
    }

    private fun afterFavorites() { refreshLibrary(); refreshGuidePicks(); rowsVersion++ }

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

    /** Whether [tile] is on Continue Watching now (Hold OK offers "Remove from Continue Watching"). */
    fun inContinueWatching(tile: Tile): Boolean = continuePoint(tile) != null
    private fun continuePoint(tile: Tile): ResumePoint? = when (tile) {
        is Tile.Film -> resume.firstOrNull { it.kind == 'm' && it.id == tile.movie.id }
        is Tile.Series -> resume.firstOrNull { it.kind == 'e' && it.seriesId == tile.show.id }
        else -> null
    }
    /** Removes a movie or a whole show from Continue Watching for this profile (synced; playing it again brings it back). */
    fun dismissContinue(tile: Tile) {
        val p = continuePoint(tile) ?: return
        lib?.dismissContinue(p)
        resume = lib?.continueWatching().orEmpty()
        rowsVersion++
        showToast("Removed from Continue Watching")
    }

    /**
     * 1.18 Settings > Advanced > Clear cache. The guide's files went with the caches, so it's fetched again, after any
     * refresh already running (that one may have written an index for a description file the clear removed; review
     * LOW 5). The catalog copy is written again from what's in memory, so the next start opens at once (no full load).
     */
    fun cacheCleared() {
        guide.refreshAfterClear()
        val c = creds ?: return
        if (rawLibrary.live.isNotEmpty() || rawLibrary.movies.isNotEmpty() || rawLibrary.shows.isNotEmpty()) saveCatalog(c, rawLibrary)
    }

    /** 1.18 Settings > Sports and scores > Your Teams changed the household's teams: rows that use them follow. */
    fun teamsChanged() { rowsVersion++ }

    fun clearResume(kind: Char, id: String) {
        lib?.removeResume(kind, id)
        resume = lib?.continueWatching().orEmpty()
    }

    private var hubReloadAt = 0L
    /** Review 1.22 B-S3: Try again on a hub-down screen; runs on the app's scope, so leaving the screen doesn't cancel it. */
    var hubRetrying by mutableStateOf(false)
        private set
    fun retryHub() {
        if (hubRetrying) return
        hubRetrying = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    // A sync already running answers for this ask: wait for it (up to 30 s) instead of reporting a miss.
                    var w = 0
                    while (sync.syncRunning && w < 30_000) { kotlinx.coroutines.delay(200); w += 200 }
                    sync.syncNow()
                    w = 0
                    while (sync.syncRunning && w < 30_000) { kotlinx.coroutines.delay(200); w += 200 }
                }
                if (!sync.hubDown.value) { showToast(me.proctor.shieldplayer.sync.HubWords.RETRY_OK); hubReloadAt = System.currentTimeMillis(); reload() }
                else showToast(me.proctor.shieldplayer.sync.HubWords.RETRY_FAILED)
            } finally { hubRetrying = false }
        }
    }

    fun showToast(msg: String) {
        toastJob?.cancel()
        toast = msg
        toastJob = scope.launch { delay(2200); toast = null }
    }

    // ---------------------------------------------------------------- navigation

    fun go(tab: Tab) {
        // 1.22.2: the Guide is a view of Live, so its Back goes to Live.
        screen = if (tab == Tab.GUIDE) Screen.Guide(Screen.Browse(Tab.LIVE)) else Screen.Browse(tab)
    }

    /** Review 1.22.2 B-S8 / A-N9: where Back from Sports Now goes (the screen it was opened from; Live by default). */
    var sportsReturnTo: Screen? = null
    fun openSports(from: Screen) {
        sportsReturnTo = from.takeIf { it !is Screen.Browse || (it as Screen.Browse).tab != Tab.SPORTS }
        go(Tab.SPORTS)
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

    /**
     * 1.17 (UX review #3): OK on Continue Watching, the Home hero or New Episodes plays straight away: a movie from
     * where it stopped, a show's last episode from where it stopped, or its first new episode. Hold OK > Details
     * opens the page. Anything that can't be resolved falls back to the page, never to nothing.
     */
    fun playNow(tile: Tile, row: BrowseRow) {
        val missing = when (tile) { is Tile.Live -> tile.channel.streamId; is Tile.Film -> tile.movie.id; is Tile.Series -> tile.show.id }.startsWith(MISSING)
        if (missing) { open(tile, row); return }
        when (tile) {
            is Tile.Live -> open(tile, row)
            is Tile.Film -> playVod(VodItem.Film(tile.movie), (tile.resume ?: resumeFor('m', tile.movie.id))?.positionMs ?: 0)
            is Tile.Series -> {
                val c = creds ?: run { open(tile, row); return }
                val show = tile.show
                val from = screen
                val r = tile.resume ?: latestEpisodeResume(show.id)
                val wantNew = me.proctor.shieldplayer.Looks.baseRowId(row.id) == NEW_EPISODES || r == null
                scope.launch {
                    val info = withContext(Dispatchers.IO) { fetchSeries(c, show) }
                    if (screen != from) return@launch // the viewer moved on while it loaded
                    val eps = info?.episodes?.values?.flatten().orEmpty()
                    val newCode = if (wantNew) lib?.newCodes(show)?.minOrNull() else null
                    val ep = newCode?.let { code -> eps.firstOrNull { me.proctor.shieldplayer.sync.NewEpisodes.code(it.season, it.number) == code } }
                        ?: r?.let { p -> eps.firstOrNull { it.id == p.id } }
                        ?: info?.seasons?.firstOrNull { it > 0 }?.let { s -> info.episodes[s]?.minByOrNull { it.number } }
                    if (info == null || ep == null) { open(tile, row); return@launch }
                    playedEpisode(show, ep.season, ep.number)
                    val (list, idx) = EpisodeQueue.forEpisode(info, ep, info.episodes[ep.season].orEmpty().ifEmpty { listOf(ep) })
                    playVod(VodItem.Ep(show, list, idx), if (r != null && r.id == ep.id) r.positionMs else 0)
                }
            }
        }
    }

    /** Details page for a tile (Hold OK > Details on rows where OK plays). */
    fun openDetails(tile: Tile) {
        when (tile) {
            is Tile.Film -> screen = Screen.MovieDetail(tile.movie, screen)
            is Tile.Series -> screen = Screen.ShowDetail(tile.show, screen)
            is Tile.Live -> {}
        }
    }

    /** A trailer playing full screen in the app (a bare YouTube id; TrailerPlayer.kt). */
    var trailerFull by mutableStateOf<String?>(null)

    /** Settings > Advanced (1.17): the channel the per-channel tools act on: the last one watched (this run, else Recently watched). */
    fun lastLiveChannel(): Channel? = lastLive ?: recents.firstNotNullOfOrNull { liveById[it] }

    fun play(title: String, rowId: String, channels: List<Channel>, index: Int) {
        val back = screen.let { s ->
            when (s) {
                is Screen.Player -> s.returnTo
                is Screen.Guide -> s.copy(returnTo = (s.returnTo as? Screen.Player)?.returnTo ?: s.returnTo)
                else -> s
            }
        }
        // Living room review #7: a one-channel list (Favorites with one favorite) surfs the full lineup instead.
        val surf = SurfList.resolve(title, channels, index, ::surfLineup)
        screen = Screen.Player(surf.title, rowId, surf.channels, surf.index, back, Screen.Player.nextTune())
    }

    /** The full lineup for surfing, rebuilt lazily after the visible lineup changes. */
    private var lineupCache: List<Channel>? = null
    fun surfLineup(): List<Channel> = lineupCache ?: SurfList.lineup(visibleLive).also { lineupCache = it }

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
        /** 1.31 Live rows with their own cards. */
        const val COMING_UP = "live:comingup"
        /** 1.46: Coming Up's one card while no team was ever picked. */
        const val ADD_TEAMS = "add-teams"
        const val LEAGUES = "live:leagues"
        /** 1.34: the Fantasy tile's key in the Leagues row (league keys are "nfl", "nba", ...). */
        const val FANTASY_CARD = "fantasy"
        const val RECENTS = "recents"
        const val CONTINUE = "continue"
        const val MY_LIST = "mylist"
        const val MY_MOVIES = "mymovies"
        const val MY_SHOWS = "myshows"
        const val NEW_EPISODES = "newepisodes"
        /** Id prefix for saved items this provider doesn't have. */
        const val MISSING = "missing:"
        const val MAX_SPORTS_CANDIDATES = 3_000
        /** Two ticks missed: the app was away. */
        private const val SPORTS_OLD_MS = 150_000L
        const val MAX_SPORTS_IDLE = 400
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


/** 1.18: how one screen gives way to the next (MainActivity's transition), pure so it can be tested. */
object ScreenSwap {
    enum class Kind { CUT, GROW, FADE_OVER }

    fun of(from: Screen, to: Screen, light: Boolean): Kind = when {
        light -> Kind.CUT
        from is Screen.Player || from is Screen.VodPlayer || to is Screen.Player || to is Screen.VodPlayer -> Kind.CUT
        to is Screen.MovieDetail || to is Screen.ShowDetail -> Kind.GROW
        else -> Kind.FADE_OVER
    }
}
