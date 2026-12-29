package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.BrowseRow
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.Tile

/**
 * Search channels, movies and shows at once; results are the same rows as everywhere else.
 * Living room review #14 (1.17): a compact pad on the left (letters, digits, space, backspace, clear; no URL keys)
 * with live results beside it, Netflix and Prime Video TV style. Movies and shows come before channels.
 */
@Composable
fun SearchScreen(state: AppState) {
    val t = theme
    val first = remember { FocusRequester() }
    var padFocused by remember { mutableStateOf(false) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // Voice: the system speech recognizer fills the query. No microphone permission here; the recognizer app records.
    val voiceOk = remember { me.proctor.shieldplayer.Voice.available(ctx) }
    val voiceLauncher = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { res ->
        me.proctor.shieldplayer.Voice.result(res.resultCode, res.data)?.let { q -> state.searchQuery = q; state.searchUi.focusKey = null }
    }
    val startVoice: () -> Unit = { runCatching { voiceLauncher.launch(me.proctor.shieldplayer.Voice.intent()) }.onFailure { state.showToast("Voice search isn't available right now.") } }
    var menu by remember { mutableStateOf<Pair<Tile, BrowseRow>?>(null) }
    var restoreToken by remember { mutableIntStateOf(0) }
    // Debug-only switch for before/after numbers: the old synchronous search, run on every key.
    val legacy = remember { me.proctor.shieldplayer.BuildConfig.DEBUG && java.io.File(ctx.filesDir, "searchperf_legacy").exists() }
    me.proctor.shieldplayer.SearchPerf.legacy = legacy
    var fastRows by remember { mutableStateOf(state.searchRowsFast(state.searchQuery)) }
    var shownQuery by remember { mutableStateOf<String?>(null) }
    val rows = if (legacy) remember(state.searchQuery, state.rowsVersion, state.favorites) { state.searchRows(state.searchQuery) } else fastRows
    // Typing stays instant: the search runs ~200 ms after the last key, off the main thread, against the index.
    LaunchedEffect(state.searchQuery, state.rowsVersion, state.searchShowHidden) {
        if (legacy) { withFrameNanos { }; me.proctor.shieldplayer.SearchPerf.resultsShown(); return@LaunchedEffect }
        val q = state.searchQuery
        if (q.isNotBlank()) kotlinx.coroutines.delay(200)
        val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { state.searchRowsFast(q) }
        val reset = SearchScroll.resetToTop(shownQuery, q, fastRows.map { it.id }, r.map { it.id })
        // 1.48 (Shield): a row keeps its first card in place as its results change, so a better match put before it was off the
        // left edge ("espn 2" showed ESPN+ 20). A new query starts every row at its first result, unless focus is in it.
        val retyped = shownQuery != null && shownQuery!!.trim() != q.trim()
        shownQuery = q
        fastRows = r
        if (retyped) state.searchUi.rows.forEach { (id, row) -> if (id != state.searchUi.focusRow) row.requestScrollToItem(0) }
        // H6: a new result set starts at the top. Without this, after a no-match query the footer (then the only
        // item) kept its place at the top and the returning rows were laid out above it, off screen.
        if (reset) state.searchUi.column.scrollToItem(0)
        withFrameNanos { }
        if (reset && state.searchUi.column.firstVisibleItemIndex != 0) state.searchUi.column.scrollToItem(0)
        me.proctor.shieldplayer.SearchPerf.resultsShown()
    }
    // Where to watch (1.11): the same query on TMDB, for the apps on this TV. Never in My List.
    val watchOk = remember(state.profile) { watchAllowed(ctx, state) }
    val watch = rememberWhereToWatch(state.searchQuery, watchOk)
    val watchUi = remember { WatchUi() }
    val returning = remember { state.searchUi.focusKey != null && !state.searchOpenKeyboard }
    fun setQuery(q: String) { state.searchQuery = q; state.searchUi.focusKey = null }

    // Back in the results goes to the pad; Back on the pad goes Home.
    BackHandler(enabled = menu == null) {
        if (!padFocused) runCatching { first.requestFocus() }
        else { state.searchShowHidden = false; state.go(Tab.HOME) }
    }

    LaunchedEffect(Unit) {
        if (returning) restoreToken++
        else { withFrameNanos { }; runCatching { first.requestFocus() } }
        state.searchOpenKeyboard = false
    }

    Box(Modifier.fillMaxSize().onPreviewKeyEvent { ev ->
        // A hardware keyboard and the remote's digits type straight in.
        if (menu != null || ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val ne = ev.nativeKeyEvent
        when {
            ne.keyCode == android.view.KeyEvent.KEYCODE_DEL -> { setQuery(SearchPad.apply(state.searchQuery, SearchPad.BACK)); true }
            else -> SearchPad.typed(ne.unicodeChar.toChar())?.takeIf { ne.unicodeChar != 0 }?.let { setQuery(SearchPad.apply(state.searchQuery, it)); true } ?: false
        }
    }) {
        LookFrame(state, null, null) {
            Row(Modifier.fillMaxSize()) {
                // 1.14: hidden sections and channels stay out of results unless asked for (off each time Search opens).
                SearchPadPanel(state.searchQuery, ::setQuery, first, if (voiceOk) startVoice else null,
                    state.searchShowHidden, { state.searchShowHidden = !state.searchShowHidden },
                    Modifier.padding(start = Dims.gutter, top = 4.dp), onFocus = { padFocused = it })
                Column(Modifier.weight(1f).probe("searchresults")) {
                    val total = rows.sumOf { it.tiles.size }
                    Row(Modifier.height(44.dp).padding(start = Dims.gutter, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        TvText(
                            when {
                                state.searchQuery.isBlank() -> "Results show as you type."
                                total == 0 && state.library.movies.isEmpty() && state.library.shows.isEmpty() && state.library.live.isEmpty() && state.stillLoading(me.proctor.shieldplayer.Tab.MOVIES, late = true) -> "Loading your library\u2026"
                                total == 0 -> "Nothing matches \u201C${state.searchQuery.trim()}\u201D."
                                else -> SearchCounts.line(rows)
                            },
                            color = t.textMuted,
                        )
                    }
                    if (state.searchQuery.isNotBlank()) {
                        // Left from a row's first card goes back to the pad (not the row jump list).
                        CompositionLocalProvider(LocalSideMenu provides true) {
                            RowsList(
                                state, state.searchUi, rows,
                                restoreOnEnter = false,
                                onFocusTile = { _, _ -> },
                                onOptions = { tl, r -> menu = tl to r },
                                restoreToken = restoreToken,
                                footer = {
                                    whereToWatchItems(watch, watchUi) { w -> openFirst(ctx, state, w) }
                                },
                            )
                        }
                    }
                }
            }
        }
        AnimatedVisibility(menu != null, enter = fadeIn(), exit = fadeOut()) {
            menu?.let { (tl, r) -> OptionsMenu(state, tl, r) { menu = null; restoreToken++ } }
        }
        WatchChooser(state, watchUi)
        // Easter egg (1.10): "tears in rain" brings a brief amber and teal rain. Off in Light mode; no keys, no focus.
        val rainy = !state.light && me.proctor.shieldplayer.EasterEggs.isRainQuery(state.searchQuery)
        var rainToken by remember { mutableIntStateOf(0) }
        LaunchedEffect(rainy) { if (rainy) rainToken++ }
        RainWash(rainToken)
        Toast(state.toast)
    }
}

/** Search's count line, from the rows on screen (#14: it said "26 found" over 24 results). */
internal object SearchCounts {
    fun line(rows: List<BrowseRow>): String = rows.joinToString("  \u00B7  ") { r ->
        val n = r.tiles.size
        val word = r.title.lowercase().let { w -> if (n == 1) w.removeSuffix("s") else w }
        "$n $word"
    }
}

/** When Search's results jump back to the top (H6, final-1.13). Pure so it can be tested. */
internal object SearchScroll {
    /**
     * [shownQuery] is the query whose results are on screen, or null on the first run (coming back from a page,
     * where focus restore owns the scroll). A different query, or a different set of rows, starts at the top.
     */
    fun resetToTop(shownQuery: String?, newQuery: String, rowsBefore: List<String>, rowsAfter: List<String>): Boolean =
        shownQuery != null && (shownQuery.trim() != newQuery.trim() || rowsBefore != rowsAfter)
}
