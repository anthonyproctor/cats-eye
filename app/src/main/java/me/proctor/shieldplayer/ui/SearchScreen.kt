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
    var menu by remember { mutableStateOf<Pair<Tile, BrowseRow>?>(null) }
    var restoreToken by remember { mutableIntStateOf(0) }
    val rows = remember(state.searchQuery, state.rowsVersion, state.favorites) { state.searchRows(state.searchQuery) }
    val returning = remember { state.searchUi.focusKey != null && !state.searchOpenKeyboard }

    BackHandler(enabled = menu == null) { kb?.hide(); state.go(Tab.HOME) }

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
            val total = rows.sumOf { it.tiles.size }
            TvText(
                when {
                    state.searchQuery.isBlank() -> "Type a name. Results show as you type."
                    total == 0 -> "Nothing matches “${state.searchQuery.trim()}”."
                    else -> rows.joinToString("   ·   ") { "${it.tiles.size} ${it.title.lowercase()}" }
                },
                color = t.textMuted, modifier = Modifier.padding(start = Dims.gutter + 4.dp, top = 12.dp),
            )
            if (rows.isNotEmpty()) {
                RowsList(
                    state, state.searchUi, rows,
                    restoreOnEnter = false,
                    onFocusTile = { _, _ -> },
                    onOptions = { tl, r -> menu = tl to r },
                    restoreToken = restoreToken,
                )
            }
        }
        AnimatedVisibility(menu != null, enter = fadeIn(), exit = fadeOut()) {
            menu?.let { (tl, r) -> OptionsMenu(state, tl, r) { menu = null; restoreToken++ } }
        }
        TvKeyboard(keyboard, Modifier.align(androidx.compose.ui.Alignment.BottomCenter))
        Toast(state.toast)
    }
}
