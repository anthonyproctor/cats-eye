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
import kotlinx.coroutines.launch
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

data class BrowseRow(val id: String, val title: String, val tiles: List<Tile>, val style: RowStyle)

enum class Tab(val label: String) { HOME("Home"), LIVE("Live"), MOVIES("Movies"), SHOWS("Shows"), GUIDE("Guide") }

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
    data class Player(val title: String, val rowId: String, val channels: List<Channel>, val index: Int, val returnTo: Screen) : Screen
    data class VodPlayer(val item: VodItem, val startMs: Long, val returnTo: Screen) : Screen
    data class Multiview(val channels: List<Channel>, val tiles: Int, val returnTo: Screen) : Screen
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
    var myList by mutableStateOf<List<String>>(emptyList())
        private set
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

    private var store: LibraryStore? = null
    private var resumeStore: ResumeStore? = null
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
                markStartup(cached = false, titles = lib.titleCount())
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
                applyLibrary(lib)
                refreshLibrary()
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
        applyLibrary(lib)
        val acct = LibraryStore.accountKey(c.server, c.username)
        store = LibraryStore(Prefs.library(ctx), acct)
        resumeStore = ResumeStore(Prefs.library(ctx), acct).also { if (DemoMode.isDemo(c.server)) DemoMode.seedResume(it, lib) }
        refreshLibrary()
        if (!fromSaved) browseUis.clear()
        screen = Screen.Browse(Tab.HOME)
        guide.start(c, acct, lib.live)
    }

    private fun catalogFile(acct: String) = java.io.File(ctx.filesDir, "catalog/$acct.bin")

    private fun saveCatalog(c: Credentials, lib: LibraryData) {
        val f = catalogFile(LibraryStore.accountKey(c.server, c.username))
        scope.launch(Dispatchers.IO) { runCatching { CatalogCache.write(f, lib, System.currentTimeMillis()) } }
    }

    private fun markStartup(cached: Boolean, titles: Int) {
        val ms = android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()
        startupInfo = (if (cached) "Opened from the saved catalog" else "Full load") + " in $ms ms ($titles titles)"
        if (BuildConfig.DEBUG) android.util.Log.i("ShieldPlayer", "startup cached=$cached ms=$ms titles=$titles")
    }

    private fun applyLibrary(lib: LibraryData) {
        library = lib
        liveById = lib.live.flatMap { it.channels }.associateBy { it.streamId }
        movieById = lib.movies.associateBy { it.id }
        showById = lib.shows.associateBy { it.id }
        rebuildCaches()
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
        favorites = emptyList(); recents = emptyList(); resume = emptyList()
        store = null; resumeStore = null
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
    private var visibleMovieCats: List<Category> = emptyList()
    private var moviesByCat: Map<String, List<Movie>> = emptyMap()
    private var newestMovies: List<Movie> = emptyList()
    private var visibleShowCats: List<Category> = emptyList()
    private var showsByCat: Map<String, List<Show>> = emptyMap()
    private var newestShows: List<Show> = emptyList()

    private fun rebuildCaches() {
        val lib = library
        visibleLive = lib.live.filter { showAdult || !Catalog.isAdult(it.category.name) }
        val hiddenMovieCats = lib.movieCats.filter { !showAdult && Catalog.isAdult(it.name) }.map { it.id }.toSet()
        visibleMovieCats = lib.movieCats.filter { it.id !in hiddenMovieCats }
        val movies = lib.movies.filter { it.categoryId !in hiddenMovieCats }
        moviesByCat = movies.groupBy { it.categoryId }
        newestMovies = movies.sortedByDescending { it.added }.take(40)
        val hiddenShowCats = lib.showCats.filter { !showAdult && Catalog.isAdult(it.name) }.map { it.id }.toSet()
        visibleShowCats = lib.showCats.filter { it.id !in hiddenShowCats }
        val shows = lib.shows.filter { it.categoryId !in hiddenShowCats }
        showsByCat = shows.groupBy { it.categoryId }
        newestShows = shows.sortedByDescending { it.updated }.take(40)
    }

    fun visibleLiveGroups() = visibleLive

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
            Tab.HOME -> {
                // Sports first: one row per league, merging categories that map to the same league.
                for (league in Catalog.leagues) {
                    val ch = visibleLive.filter { Catalog.leagueOf(it.category.name) == league }.flatMap { it.channels }.distinctBy { it.streamId }
                    if (ch.isNotEmpty()) out += liveRow("league:$league", league, ch)
                }
                val more = visibleLive.filter { Catalog.leagueOf(it.category.name) == null && Catalog.isSports(it.category.name) }
                    .flatMap { it.channels }.distinctBy { it.streamId }
                if (more.isNotEmpty()) out += liveRow("sports:more", "More Sports", more)
                val cw = continueTiles(null)
                if (cw.isNotEmpty()) out += BrowseRow(CONTINUE, "Continue Watching", cw, RowStyle.POSTER)
                val my = myListTiles(null)
                if (my.isNotEmpty()) out += BrowseRow(MY_LIST, "My List", my, RowStyle.POSTER)
                val fav = favorites.mapNotNull { liveById[it] }
                if (fav.isNotEmpty()) out += liveRow(FAVORITES, "Favorite Channels", fav)
                val rec = recents.mapNotNull { liveById[it] }
                if (rec.isNotEmpty()) out += liveRow(RECENTS, "Recently Watched Channels", rec)
                if (newestMovies.isNotEmpty()) out += BrowseRow("movies:new", "New Movies", newestMovies.map { Tile.Film(it) }, RowStyle.POSTER)
                if (newestShows.isNotEmpty()) out += BrowseRow("shows:new", "Recently Updated Shows", newestShows.map { Tile.Series(it) }, RowStyle.POSTER)
            }
            Tab.LIVE -> {
                val fav = favorites.mapNotNull { liveById[it] }
                if (fav.isNotEmpty()) out += liveRow(FAVORITES, "Favorite Channels", fav)
                val rec = recents.mapNotNull { liveById[it] }
                if (rec.isNotEmpty()) out += liveRow(RECENTS, "Recently Watched", rec)
                visibleLive.forEach { out += liveRow("cat:${it.category.id}", it.category.name, it.channels) }
            }
            Tab.MOVIES -> {
                val cw = continueTiles('m')
                if (cw.isNotEmpty()) out += BrowseRow(CONTINUE, "Continue Watching", cw, RowStyle.POSTER)
                myListTiles('m').takeIf { it.isNotEmpty() }?.let { out += BrowseRow(MY_LIST, "My List", it, RowStyle.POSTER) }
                if (newestMovies.isNotEmpty()) out += BrowseRow("movies:new", "New Releases", newestMovies.map { Tile.Film(it) }, RowStyle.POSTER)
                visibleMovieCats.forEach { c ->
                    val m = moviesByCat[c.id].orEmpty()
                    if (m.isNotEmpty()) out += BrowseRow("vcat:${c.id}", c.name.titleCase(), m.map { Tile.Film(it) }, RowStyle.POSTER)
                }
            }
            Tab.SHOWS -> {
                val cw = continueTiles('e')
                if (cw.isNotEmpty()) out += BrowseRow(CONTINUE, "Continue Watching", cw, RowStyle.POSTER)
                myListTiles('s').takeIf { it.isNotEmpty() }?.let { out += BrowseRow(MY_LIST, "My List", it, RowStyle.POSTER) }
                if (newestShows.isNotEmpty()) out += BrowseRow("shows:new", "Recently Updated", newestShows.map { Tile.Series(it) }, RowStyle.POSTER)
                visibleShowCats.forEach { c ->
                    val s = showsByCat[c.id].orEmpty()
                    if (s.isNotEmpty()) out += BrowseRow("scat:${c.id}", c.name.titleCase(), s.map { Tile.Series(it) }, RowStyle.POSTER)
                }
                // Genre rows from the show metadata (first genre of each show).
                showsByCat.values.flatten().groupBy { it.genre?.split(',', '&', '/')?.first()?.trim()?.ifEmpty { null } }
                    .filterKeys { it != null }.entries.sortedByDescending { it.value.size }.take(6)
                    .forEach { (g, s) -> if (s.size >= 4) out += BrowseRow("genre:$g", g!!, s.map { Tile.Series(it) }, RowStyle.POSTER) }
            }
            Tab.GUIDE -> {}
        }
        return out
    }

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

    /** Channels in guide order: sports leagues first, then everything else visible. */
    fun guideChannels(): List<Pair<String, List<Channel>>> {
        val sports = visibleLive.filter { Catalog.isSports(it.category.name) }
            .sortedBy { g -> Catalog.leagueOf(g.category.name)?.let { Catalog.leagues.indexOf(it) } ?: 99 }
        val other = visibleLive.filter { !Catalog.isSports(it.category.name) }
        return (sports + other).map { it.category.name to it.channels }
    }

    // ---------------------------------------------------------------- library

    private fun refreshLibrary() {
        favorites = store?.favorites()?.filter { it in liveById }.orEmpty()
        myList = store?.myList()?.filter { k -> if (k.startsWith("m:")) k.drop(2) in movieById else k.drop(2) in showById }.orEmpty()
        recents = store?.recents()?.filter { it in liveById }.orEmpty()
        resume = resumeStore?.continueWatching().orEmpty()
    }

    fun isFavorite(id: String) = id in favorites

    fun myListKey(tile: Tile): String? = when (tile) {
        is Tile.Film -> "m:${tile.movie.id}"
        is Tile.Series -> "s:${tile.show.id}"
        is Tile.Live -> null
    }

    fun inMyList(tile: Tile) = myListKey(tile)?.let { it in myList } == true

    fun toggleMyList(tile: Tile) {
        val k = myListKey(tile) ?: return
        val s = store ?: return
        val now = s.toggleMyList(k)
        refreshLibrary()
        showToast(if (now) "Added to My List" else "Removed from My List")
    }

    private fun myListTiles(kind: Char?): List<Tile> = myList.mapNotNull { k ->
        when {
            k.startsWith("m:") && (kind == null || kind == 'm') -> movieById[k.drop(2)]?.let { Tile.Film(it, resumeFor('m', it.id)) }
            k.startsWith("s:") && (kind == null || kind == 's') -> showById[k.drop(2)]?.let { Tile.Series(it) }
            else -> null
        }
    }

    /** The server's time zone for catch-up URLs (server_info.timezone, remembered from the last sign-in). */
    val serverZone get() = Catchup.zone(account.timeZone ?: Prefs.serverTimeZone(ctx))

    /** A visible live channel by its number, with the category it lives in. */
    fun channelByNumber(n: Int): Pair<Channel, CategoryGroup>? {
        for (g in visibleLive) g.channels.firstOrNull { it.number == n }?.let { return it to g }
        return null
    }

    fun replay(channel: Channel, start: Long, stop: Long, title: String) = playVod(VodItem.Replay(channel, start, stop, title), 0)

    fun openMultiview(channels: List<Channel>, tiles: Int) {
        val back = (screen as? Screen.Player)?.let { it } ?: screen
        screen = Screen.Multiview(channels, tiles, back)
    }

    fun toggleFavorite(channel: Channel) {
        val s = store ?: return
        val now = s.toggleFavorite(channel.streamId)
        refreshLibrary()
        showToast(if (now) "Added to Favorites" else "Removed from Favorites")
    }

    fun markWatched(channel: Channel) {
        store?.addRecent(channel.streamId)
        refreshLibrary()
    }

    fun resumeFor(kind: Char, id: String): ResumePoint? = resumeStore?.get(kind, id)

    fun latestEpisodeResume(showId: String): ResumePoint? = resumeStore?.all()?.firstOrNull { it.kind == 'e' && it.seriesId == showId }

    fun saveResume(p: ResumePoint) {
        resumeStore?.save(p)
        resume = resumeStore?.continueWatching().orEmpty()
    }

    fun clearResume(kind: Char, id: String) {
        resumeStore?.remove(kind, id)
        resume = resumeStore?.continueWatching().orEmpty()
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
        screen = Screen.Player(title, rowId, channels, index, back)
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

    fun openGuide(from: Screen, focusStreamId: String?) {
        guideFocusStreamId = focusStreamId
        screen = Screen.Guide(from)
    }

    companion object {
        const val FAVORITES = "favorites"
        const val RECENTS = "recents"
        const val CONTINUE = "continue"
        const val MY_LIST = "mylist"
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
