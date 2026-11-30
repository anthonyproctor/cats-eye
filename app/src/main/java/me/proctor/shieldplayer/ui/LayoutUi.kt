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

/** Card size from View options, and the Glass layout's focus tilt. */
val LocalCardScale = compositionLocalOf { 1f }
val LocalTilt = compositionLocalOf { false }

private fun cycle(list: List<String>, cur: String) = list[(list.indexOf(cur) + 1) % list.size]

/** "View": rows, grid or list; card size; art; density; info panel; sort. Remembered per screen and profile. */
@Composable
fun ViewOptionsPanel(state: AppState, screenKey: String, onDone: () -> Unit) {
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
                PillButton("Show as: ${v.mode.replaceFirstChar { it.uppercase() }}", onClick = { set(v.copy(mode = cycle(ViewOptions.MODES, v.mode))) }, modifier = Modifier.fillMaxWidth().focusRequester(first))
                PillButton("Card size: ${v.size}", onClick = { set(v.copy(size = cycle(ViewOptions.SIZES, v.size))) }, modifier = Modifier.fillMaxWidth())
                PillButton("Art: ${if (v.art == "wide") "Wide" else "Poster"}", onClick = { set(v.copy(art = cycle(ViewOptions.ARTS, v.art))) }, modifier = Modifier.fillMaxWidth())
                PillButton("Spacing: ${v.density.replaceFirstChar { it.uppercase() }}", onClick = { set(v.copy(density = cycle(ViewOptions.DENSITIES, v.density))) }, modifier = Modifier.fillMaxWidth())
                PillButton("Info panel: ${if (v.info) "On" else "Off"}", onClick = { set(v.copy(info = !v.info)) }, modifier = Modifier.fillMaxWidth())
                PillButton("Sort: ${sortNames[v.sort]}", onClick = { set(v.copy(sort = cycle(ViewOptions.SORTS, v.sort))) }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                TitleText("Layout", size = TvType.rowTitle)
                LayoutStyle.entries.forEach { l ->
                    PillButton((if (state.layout == l) "✓  " else "") + "${l.label}: ${l.blurb}", selected = state.layout == l,
                        onClick = { state.chooseLayout(l); onDone() }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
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
@Composable
fun SideMenu(state: AppState, current: Tab, wide: Boolean, firstFocus: FocusRequester? = null) {
    val t = theme
    val items = listOf(Triple("⌂", "Home", Tab.HOME), Triple("◉", "Live", Tab.LIVE), Triple("▣", "Movies", Tab.MOVIES), Triple("▤", "Shows", Tab.SHOWS), Triple("\u25CE", "Sports Now", Tab.SPORTS))
    Column(Modifier.fillMaxHeight().width(if (wide) 220.dp else 92.dp).background(if (wide) Color(0xF0151515) else Color(0x66000000)).padding(vertical = Dims.safeTop, horizontal = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
        // Hub's sidebar: the brand is the title (logo and "Cats Eye"); "Home" appears once, as the first item.
        if (wide) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp, bottom = 4.dp)) {
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(me.proctor.shieldplayer.R.drawable.ic_logo_eye), null,
                modifier = Modifier.width(28.dp).height(18.dp))
            Spacer(Modifier.width(8.dp))
            TitleText(androidx.compose.ui.res.stringResource(me.proctor.shieldplayer.R.string.brand_name))
        }
        // Spacing outside the chip, so its spoken label covers exactly the focusable control.
        Box(Modifier.padding(bottom = 6.dp)) { ProfileChip(state, compact = !wide) }
        items.forEachIndexed { i, (icon, label, tab) ->
            PillButton(if (wide) "$icon   $label" else icon, selected = tab == current, onClick = { state.go(tab) },
                modifier = Modifier.fillMaxWidth().height(44.dp).let { if (i == 0 && firstFocus != null) it.focusRequester(firstFocus) else it })
        }
        PillButton(if (wide) "▦   Guide" else "▦", onClick = { state.go(Tab.GUIDE) }, modifier = Modifier.fillMaxWidth().height(44.dp))
        PillButton(if (wide) "⌕   Search" else "⌕", onClick = { state.screen = Screen.Search }, modifier = Modifier.fillMaxWidth().height(44.dp))
        PillButton(if (wide) "⚙   Settings" else "⚙", onClick = { state.screen = Screen.Settings }, modifier = Modifier.fillMaxWidth().height(44.dp))
        // The row jump list lives in the side menu in Cinema and Hub.
        PillButton(if (wide) "\u2261   Rows" else "\u2261", onClick = { state.rowJump = true }, modifier = Modifier.fillMaxWidth().height(44.dp))
    }
}

/** Classic: a big tile dashboard. */
@Composable
fun ClassicDashboard(state: AppState, firstFocus: FocusRequester? = null) {
    val t = theme
    val own = remember { FocusRequester() }
    val first = firstFocus ?: own
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    val tiles = listOf(
        Triple("Live TV", "${state.visibleLiveGroups().sumOf { it.channels.size }} channels", { state.screen = Screen.ClassicLive }),
        Triple("Movies", "${state.library.movies.size} titles", { state.go(Tab.MOVIES) }),
        Triple("Series", "${state.library.shows.size} shows", { state.go(Tab.SHOWS) }),
        Triple("Catch Up", "Guide and replays", { state.go(Tab.GUIDE) }),
        Triple("Sports Now", "Games on right now", { state.go(Tab.SPORTS) }),
        Triple("Search", "Channels, movies, shows", { state.screen = Screen.Search }),
        Triple("Settings", "Profiles, sync, layout", { state.screen = Screen.Settings }),
    )
    val colors = listOf(0xFF2B6CB0, 0xFFC0392B, 0xFF8E44AD, 0xFF16A085, 0xFFD35400, 0xFF7F8C8D, 0xFF34495E)
    val cw = remember(state.rowsVersion, state.resume) { state.rows(Tab.HOME).firstOrNull { it.id == me.proctor.shieldplayer.AppState.CONTINUE }?.takeIf { it.tiles.isNotEmpty() } }
    // With Continue Watching the tiles are a little shorter so the strip shows below them; Down scrolls it into view.
    val tileH = if (cw != null) 140.dp else 170.dp
    Column(Modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = Dims.gutter, vertical = Dims.safeTop)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TitleText(me.proctor.shieldplayer.HomeNav.tabLabel(Tab.HOME), size = TvType.hero); Spacer(Modifier.weight(1f)); ProfileChip(state); Spacer(Modifier.width(16.dp)); ClockText()
        }
        Spacer(Modifier.height(24.dp))
        tiles.chunked(3).forEachIndexed { ri, rowTiles ->
            Row(horizontalArrangement = Arrangement.spacedBy(22.dp), modifier = Modifier.padding(bottom = 22.dp)) {
                rowTiles.forEachIndexed { ci, (title, sub, go) ->
                    val c = Color(colors[ri * 3 + ci])
                    androidx.tv.material3.Surface(onClick = go, modifier = Modifier.a11y("$title, $sub").size(270.dp, tileH).let { if (ri == 0 && ci == 0) it.focusRequester(first) else it },
                        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(containerColor = c, focusedContainerColor = c, contentColor = Color.White, focusedContentColor = Color.White),
                        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1.07f),
                        border = androidx.tv.material3.ClickableSurfaceDefaults.border(focusedBorder = androidx.tv.material3.Border(androidx.compose.foundation.BorderStroke(4.dp, Color.White))),
                        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))) {
                        Column(Modifier.padding(20.dp)) {
                            androidx.tv.material3.Text(title, fontSize = 34.sp, fontFamily = t.font, fontWeight = t.titleWeight)
                            Spacer(Modifier.weight(1f))
                            androidx.tv.material3.Text(sub, fontSize = 18.sp, fontFamily = t.font, color = Color.White.copy(alpha = 0.85f))
                        }
                    }
                }
            }
        }
        // Continue Watching under the tiles, so Classic also picks up where you left off.
        if (cw != null) {
            TitleText(cw.title, size = TvType.rowTitle, modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
            androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(18.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 10.dp, end = 48.dp, top = 8.dp, bottom = 12.dp), modifier = Modifier.padding(start = 0.dp)) {
                items(cw.tiles.size) { i ->
                    when (val tile = cw.tiles[i]) {
                        is me.proctor.shieldplayer.Tile.Film -> PosterCard(kind = "Movie", title = tile.movie.title, image = tile.movie.poster, badge = null,
                            progress = (tile.resume ?: state.resumeByMovie[tile.movie.id])?.progress,
                            onClick = { state.open(tile, cw) }, onLongClick = { state.open(tile, cw) })
                        is me.proctor.shieldplayer.Tile.Series -> PosterCard(kind = "Show", title = tile.show.title, image = tile.show.cover,
                            badge = (tile.resume ?: state.resumeByShow[tile.show.id])?.label, progress = (tile.resume ?: state.resumeByShow[tile.show.id])?.progress,
                            onClick = { state.open(tile, cw) }, onLongClick = { state.open(tile, cw) })
                        else -> {}
                    }
                }
            }
        }
    }
}

/** Classic's Live TV: categories on the left, channels on the right. Fastest for flipping. */
@Composable
fun ClassicLiveScreen(state: AppState) {
    val t = theme
    val groups = state.visibleLiveGroups()
    var cat by remember { mutableStateOf(0) }
    val first = remember { FocusRequester() }
    var hideAsk by remember { mutableStateOf<me.proctor.shieldplayer.Category?>(null) }
    BackHandler(enabled = hideAsk == null) { state.go(Tab.HOME) }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    val now = System.currentTimeMillis() / 1000
    Box(Modifier.fillMaxSize()) {
    Row(Modifier.fillMaxSize().padding(vertical = Dims.safeTop)) {
        LazyColumn(Modifier.width(320.dp).fillMaxHeight().padding(start = Dims.gutter, end = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(groups.size) { i ->
                PillButton("${groups[i].category.name}  (${groups[i].channels.size})", selected = i == cat, onClick = { cat = i },
                    onLongClick = groups[i].category.takeIf { !me.proctor.shieldplayer.ChannelEdits.isCustom(it.id) }?.let { c -> { state.runAfterOkUp { hideAsk = c } } },
                    modifier = Modifier.fillMaxWidth().let { if (i == 0) it.focusRequester(first) else it }
                        .onFocusChanged { if (it.isFocused) cat = i })
            }
        }
        val list: List<Channel> = groups.getOrNull(cat)?.channels.orEmpty()
        LazyColumn(Modifier.weight(1f).fillMaxHeight().padding(end = Dims.gutter), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(list.size) { i ->
                val c = list[i]
                val prog = state.guide.nowNext(c, now)?.now?.title
                PillButton(listOfNotNull(c.number?.toString(), c.name).joinToString("   ") + (prog?.let { "      $it" } ?: ""),
                    onClick = { state.play(groups[cat].category.name, "classic:${groups[cat].category.id}", list, i) }, modifier = Modifier.fillMaxWidth().height(50.dp))
            }
        }
    }
    hideAsk?.let { c -> HideSectionDialog(c.name, "Live") { yes -> hideAsk = null; if (yes) { state.hideSection('l', c.name); cat = 0 } } }
    }
}
