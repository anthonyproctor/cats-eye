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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.BrowseRow
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.Tile

/** Search channels, movies and shows at once; results are the same rows as everywhere else. */
@Composable
fun SearchScreen(state: AppState) {
    val t = theme
    val kb = LocalSoftwareKeyboardController.current
    val field = remember { TvFieldState() }
    val keyboard = remember { KeyboardHost() }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // Voice: the system speech recognizer fills the query. No microphone permission here; the recognizer app records.
    val voiceOk = remember { me.proctor.shieldplayer.Voice.available(ctx) }
    val voiceLauncher = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { res ->
        me.proctor.shieldplayer.Voice.result(res.resultCode, res.data)?.let { q ->
            keyboard.close(); state.searchQuery = q; state.searchUi.focusKey = null
        }
    }
    val startVoice: () -> Unit = { runCatching { voiceLauncher.launch(me.proctor.shieldplayer.Voice.intent()) }.onFailure { state.showToast("Voice search isn't available right now.") } }
    LaunchedEffect(voiceOk) { keyboard.voice = if (voiceOk) startVoice else null }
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
        shownQuery = q
        fastRows = r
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

    BackHandler(enabled = menu == null) { kb?.hide(); state.searchShowHidden = false; state.go(Tab.HOME) }

    LaunchedEffect(Unit) {
        if (returning) {
            restoreToken++
        } else {
            runCatching { field.shell.requestFocus() }
            if (state.searchOpenKeyboard) { withFrameNanos { }; field.editing = true }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            TopBar(state, null)
            TvTextField(
                value = state.searchQuery,
                onValueChange = { state.searchQuery = it; state.searchUi.focusKey = null },
                placeholder = "Search channels, movies and shows",
                imeAction = ImeAction.Search,
                fieldState = field,
                keyboard = keyboard,
                label = "Search",
                keyboardHint = if (state.searchQuery.isBlank()) null else rows.sumOf { it.tiles.size }.let { if (it == 0) "no matches" else "$it found" },
                onImeAction = { if (rows.isNotEmpty()) { state.searchUi.focusKey = null; restoreToken++ } },
                modifier = Modifier.fillMaxWidth().padding(start = Dims.gutter, end = Dims.gutter, top = 8.dp),
            )
            androidx.compose.foundation.layout.Row(Modifier.padding(start = Dims.gutter, top = 10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                if (voiceOk) PillButton("\uD83C\uDF99  Search by voice", onClick = startVoice)
                else TvText("Voice search isn't available on this device (no speech recognizer installed).", color = t.textMuted, size = TvType.small)
                // 1.14: hidden sections and channels stay out of results unless asked for (off each time Search opens).
                androidx.compose.foundation.layout.Spacer(Modifier.padding(start = 16.dp))
                PillButton(if (state.searchShowHidden) "\u2713 Showing hidden results" else "Show hidden results", selected = state.searchShowHidden,
                    onClick = { state.searchShowHidden = !state.searchShowHidden })
            }
            val total = rows.sumOf { it.tiles.size }
            androidx.compose.foundation.layout.Row(Modifier.padding(start = Dims.gutter, top = 12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                if (state.searchQuery.isNotBlank()) SectionTitle("In Cats Eye   ")
                TvText(
                    when {
                        state.searchQuery.isBlank() -> "Type a name. Results show as you type."
                        total == 0 -> "Nothing matches “${state.searchQuery.trim()}”."
                        else -> rows.joinToString("   ·   ") { "${it.tiles.size} ${it.title.lowercase()}" }
                    },
                    color = t.textMuted, modifier = Modifier.padding(start = 4.dp),
                )
            }
            if (state.searchQuery.isNotBlank()) {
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
        AnimatedVisibility(menu != null, enter = fadeIn(), exit = fadeOut()) {
            menu?.let { (tl, r) -> OptionsMenu(state, tl, r) { menu = null; restoreToken++ } }
        }
        WatchChooser(state, watchUi)
        TvKeyboard(keyboard, Modifier.align(androidx.compose.ui.Alignment.BottomCenter))
        // Easter egg (1.10): "tears in rain" brings a brief amber and teal rain. Off in Light mode; no keys, no focus.
        val rainy = !state.light && me.proctor.shieldplayer.EasterEggs.isRainQuery(state.searchQuery)
        var rainToken by remember { mutableIntStateOf(0) }
        LaunchedEffect(rainy) { if (rainy) rainToken++ }
        RainWash(rainToken)
        Toast(state.toast)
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
