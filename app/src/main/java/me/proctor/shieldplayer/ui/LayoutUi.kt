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

private fun cycle(list: List<String>, cur: String) = list[(list.indexOf(cur) + 1) % list.size]

/** "View": rows, grid or list; card size; art; density; info panel; sort. Remembered per screen and profile. */
@Composable
fun ViewOptionsPanel(state: AppState, screenKey: String, onJump: (() -> Unit)? = null, onDone: () -> Unit) {
    val t = theme
    var v by remember { mutableStateOf(state.viewOptions(screenKey)) }
    val first = remember { FocusRequester() }
    BackHandler { onDone() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    fun set(n: ViewOptions) { v = n; state.setViewOptions(screenKey, n) }
    val sortNames = mapOf("default" to "As listed", "newest" to "Newest", "az" to "A to Z", "rating" to "Rating", "recent" to "Recently watched")
    Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.CenterEnd) {
        Panel(Modifier.width(460.dp).fillMaxHeight().padding(vertical = Dims.safeTop, horizontal = Dims.gutter).trapFocus(), color = t.overlayPanel.copy(alpha = maxOf(t.overlayPanel.alpha, 0.97f))) {
            Column(Modifier.padding(22.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TitleText("View", size = TvType.rowTitle)
                TvText("For this screen, for ${state.profile?.name ?: "this profile"}.", color = t.textMuted, size = TvType.small)
                // 1.17: the row jump list lives here (Menu), not in a floating button.
                if (onJump != null) PillButton("Jump to a row", onClick = onJump, modifier = Modifier.fillMaxWidth().focusRequester(first))
                PillButton("Show as: ${v.mode.replaceFirstChar { it.uppercase() }}", onClick = { set(v.copy(mode = cycle(ViewOptions.MODES, v.mode))) },
                    modifier = Modifier.fillMaxWidth().let { if (onJump == null) it.focusRequester(first) else it })
                PillButton("Card size: ${v.size}", onClick = { set(v.copy(size = cycle(ViewOptions.SIZES, v.size))) }, modifier = Modifier.fillMaxWidth())
                PillButton("Art: ${if (v.art == "wide") "Wide" else "Poster"}", onClick = { set(v.copy(art = cycle(ViewOptions.ARTS, v.art))) }, modifier = Modifier.fillMaxWidth())
                PillButton("Spacing: ${v.density.replaceFirstChar { it.uppercase() }}", onClick = { set(v.copy(density = cycle(ViewOptions.DENSITIES, v.density))) }, modifier = Modifier.fillMaxWidth())
                PillButton("Info panel: ${if (v.info) "On" else "Off"}", onClick = { set(v.copy(info = !v.info)) }, modifier = Modifier.fillMaxWidth())
                PillButton("Sort: ${sortNames[v.sort]}", onClick = { set(v.copy(sort = cycle(ViewOptions.SORTS, v.sort))) }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                TitleText("Home", size = TvType.rowTitle)
                // 1.17: the Look's Home or the guide; the classic layouts are under Settings > Advanced.
                offeredLayouts().forEach { l ->
                    PillButton((if (state.layout == l) "✓  " else "") + layoutName(state, l), selected = state.layout == l,
                        onClick = { state.chooseLayout(l); onDone() }, modifier = Modifier.fillMaxWidth())
                }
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

/** Grid and list modes (rows mode is the normal row list). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GridOrList(state: AppState, rows: List<BrowseRow>, v: ViewOptions, onOpen: (Tile, BrowseRow) -> Unit, onFocus: (Tile, BrowseRow) -> Unit) {
    val t = theme
    val gap = if (v.density == "compact") 10.dp else 18.dp
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(start = Dims.gutter, end = Dims.gutter, bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(gap)) {
        rows.forEach { r ->
            item(key = "h:" + r.id) { TvText(r.title, weight = t.titleWeight, size = TvType.rowTitle, modifier = Modifier.padding(top = gap)) }
            if (v.mode == "grid") item(key = "g:" + r.id) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap)) {
                    r.tiles.take(60).forEach { tile -> TileCard(state, tile, r, v, onOpen, onFocus) }
                }
            } else items(r.tiles.take(80), key = { "l:" + r.id + ":" + tileKey(it) }) { tile ->
                val (title, meta) = when (tile) {
                    is Tile.Live -> listOfNotNull(tile.channel.number?.toString(), tile.channel.name).joinToString("  ") to (state.guide.nowNext(tile.channel, System.currentTimeMillis() / 1000)?.now?.title ?: "")
                    is Tile.Film -> tile.movie.title to listOfNotNull(tile.movie.year?.toString(), tile.movie.rating?.let { "★ %.1f".format(it) }, state.resumeByMovie[tile.movie.id]?.let { "${(it.progress * 100).toInt()}% watched" }).joinToString("  ·  ")
                    is Tile.Series -> tile.show.title to listOfNotNull(tile.show.year?.toString(), state.newEpisodeCounts[tile.show.id]?.let { "$it new" }, tile.show.genre).joinToString("  ·  ")
                }
                PillButton("$title" + if (meta.isNotBlank()) "     $meta" else "", onClick = { onOpen(tile, r) }, modifier = Modifier.fillMaxWidth().height(if (v.density == "compact") 44.dp else 54.dp))
            }
        }
    }
}

private fun tileKey(t: Tile) = when (t) { is Tile.Live -> "l" + t.channel.streamId; is Tile.Film -> "m" + t.movie.id; is Tile.Series -> "s" + t.show.id }

@Composable
private fun TileCard(state: AppState, tile: Tile, r: BrowseRow, v: ViewOptions, onOpen: (Tile, BrowseRow) -> Unit, onFocus: (Tile, BrowseRow) -> Unit) {
    androidx.compose.runtime.CompositionLocalProvider(LocalCardScale provides v.scale) {
        when (tile) {
            is Tile.Live -> PosterCard(tile.channel.name, tile.channel.logo, null, null, { onOpen(tile, r) }, {}, onFocused = { onFocus(tile, r) })
            is Tile.Film -> PosterCard(tile.movie.title, tile.movie.poster, if (tile.movie.id in state.watchedMovieIds) "✓ Watched" else null,
                state.resumeByMovie[tile.movie.id]?.progress, { onOpen(tile, r) }, {}, onFocused = { onFocus(tile, r) })
            is Tile.Series -> PosterCard(tile.show.title, if (v.art == "wide") tile.show.backdrop ?: tile.show.cover else tile.show.cover,
                state.newEpisodeCounts[tile.show.id]?.let { "★ $it new" }, state.resumeByShow[tile.show.id]?.progress, { onOpen(tile, r) }, {}, onFocused = { onFocus(tile, r) })
        }
    }
}

/** Cinema's slim left menu (icons and short words) and Hub's wide sidebar (labels, gold accent). */
