package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.BrowseRow
import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.LayoutStyle
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.Tile
import me.proctor.shieldplayer.ViewOptions
import me.proctor.shieldplayer.sortItems

/** Card size from View options. */
val LocalCardScale = compositionLocalOf { 1f }

/** 1.47: the same for channel cards, which keep their full size in Compact: Card size alone changes them. */
val LocalChannelScale = compositionLocalOf { 1f }

private fun cycle(list: List<String>, cur: String) = list[(list.indexOf(cur) + 1) % list.size]

/** "View": rows, grid or list; card size; art; density; info panel; sort. Remembered per screen and profile.
 * 1.47: only what does something on this page in this view ([ViewOptions.offers]). [live]: channels only. [hero]: a page with a Look's hero. */
@Composable
fun ViewOptionsPanel(state: AppState, screenKey: String, live: Boolean = false, hero: Boolean = false, onJump: (() -> Unit)? = null, onDone: () -> Unit) {
    val t = theme
    var v by remember { mutableStateOf(state.viewOptions(screenKey)) }
    val first = remember { FocusRequester() }
    BackHandler { onDone() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    fun set(n: ViewOptions) { v = n; state.setViewOptions(screenKey, n) }
    val sortNames = mapOf("default" to "As listed", "newest" to "Newest", "az" to "A to Z", "rating" to "Rating", "recent" to "Recently watched")
    // 1.22.2: the browse pop-outs' quiet look (QuietPanel): a soft gradient from the right, plain text items.
    QuietPanel("View \u00B7 for this screen, ${state.profile?.name ?: "this profile"}", Modifier.trapFocus().probe("viewpanel"), fromEnd = true) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val on = v.offers(live, hero)
            // 1.17: the row jump list lives here (Menu), not in a floating button.
            if (onJump != null) QuietItem("Jump to a row", onClick = onJump, modifier = Modifier.focusRequester(first))
            QuietItem("Show as: ${v.mode.replaceFirstChar { it.uppercase() }}", onClick = { set(v.copy(mode = cycle(ViewOptions.MODES, v.mode))) },
                modifier = Modifier.let { if (onJump == null) it.focusRequester(first) else it })
            if ("size" in on) QuietItem("Card size: ${v.size}", onClick = { set(v.copy(size = cycle(ViewOptions.SIZES, v.size))) })
            if ("art" in on) QuietItem("Art: ${if (v.art == "wide") "Wide" else "Poster"}", onClick = { set(v.copy(art = cycle(ViewOptions.ARTS, v.art))) })
            if ("density" in on) QuietItem("Spacing: ${v.density.replaceFirstChar { it.uppercase() }}", onClick = { set(v.copy(density = cycle(ViewOptions.DENSITIES, v.density))) })
            if ("info" in on) QuietItem("Info panel: ${if (v.info) "On" else "Off"}", onClick = { set(v.copy(info = !v.info)) })
            QuietItem("Sort: ${sortNames[v.sort]}", onClick = { set(v.copy(sort = cycle(ViewOptions.sorts(live), v.sort))) })
            TvText("Home", color = t.textMuted, size = TvType.small, modifier = Modifier.padding(start = 14.dp, top = 12.dp))
            // 1.17: the Look's Home or the guide; the classic layouts are under Settings > Advanced.
            offeredLayouts().forEach { l ->
                QuietItem((if (state.layout == l) "\u2713  " else "") + layoutName(state, l), current = state.layout == l, onClick = { state.chooseLayout(l); onDone() })
            }
        }
    }
}

/** Home choices: the Look's Home and Guide-as-Home (1.17 cut the classic layouts). */
fun offeredLayouts(): List<LayoutStyle> = LayoutStyle.entries

fun layoutName(state: AppState, l: LayoutStyle): String = when (l) {
    LayoutStyle.LOOK -> "${state.look.label} Home"
    LayoutStyle.GUIDE -> "Guide as Home"
}

/** Applies View options to a list of rows: sort within each row. */
fun applySort(state: AppState, rows: List<BrowseRow>, v: ViewOptions): List<BrowseRow> = if (v.sort == "default") rows else rows.map { r ->
    r.copy(tiles = sortItems(r.tiles, v.sort,
        title = { when (it) { is Tile.Film -> it.movie.title; is Tile.Series -> it.show.title; is Tile.Live -> it.channel.name } },
        added = { when (it) { is Tile.Film -> it.movie.added; is Tile.Series -> it.show.updated; is Tile.Live -> 0L } },
        rating = { when (it) { is Tile.Film -> it.movie.rating; is Tile.Series -> it.show.rating; is Tile.Live -> null } },
        recent = { when (it) { is Tile.Film -> state.resumeByMovie[it.movie.id]?.updatedAt; is Tile.Series -> state.resumeByShow[it.show.id]?.updatedAt; is Tile.Live -> state.recents.indexOf(it.channel.streamId).takeIf { i -> i >= 0 }?.let { i -> Long.MAX_VALUE - i } } },
    ))
}

/** Cinema's slim left menu (icons and short words) and Hub's wide sidebar (labels, gold accent). */
