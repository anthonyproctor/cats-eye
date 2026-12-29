package me.proctor.shieldplayer.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.BrowseRow
import me.proctor.shieldplayer.BrowseUi
import me.proctor.shieldplayer.Looks
import me.proctor.shieldplayer.Tile
import me.proctor.shieldplayer.ViewOptions

/**
 * 1.47: Grid and List (View options) as lines: each line is one item of the lazy column, so only the lines on screen
 * (and one or two around them) exist. Up to 1.46 a whole row's titles, up to 60 cards, were one item.
 */
internal data class GridLine(val row: BrowseRow, /** Index in the row of this line's first title. */ val start: Int, val tiles: List<Tile>,
    /** How many cards a full line holds, for their size. */ val columns: Int = 1,
    /** The sports rows end in "All sports now", as in the rows view. */ val allSports: Boolean = false) {
    val key get() = "${row.id}#$start"
    /** The row's title sits on its first line. */
    val first get() = start == 0
    /** Coming Up and Leagues have cards of their own: they stay one line that scrolls sideways. */
    val ownCards get() = row.cards.isNotEmpty()
}

internal object GridLines {
    /**
     * Where focus belongs when the rows have changed: the same title in its row, else the one now in its place there (or the
     * row's last), else the same title elsewhere, else the row now in its row's place. [at]: where it was ([BrowseUi.gridAt]).
     */
    fun place(key: String?, at: Triple<String, Int, Int>?, rows: List<BrowseRow>): Triple<Int, Int, String>? {
        val was = at?.takeIf { it.first == key }
        if (key == null || was == null) return resolve(key, rows)
        val r = rows.indexOfFirst { it.id == key.substringBefore('|') && it.keys().isNotEmpty() }
        if (r >= 0) {
            val ks = rows[r].keys()
            val i = ks.indexOf(key.substringAfter('|')).takeIf { it >= 0 } ?: was.third.coerceIn(0, ks.lastIndex)
            return Triple(r, i, "${rows[r].id}|${ks[i]}")
        }
        val tile = key.substringAfter('|')
        val other = rows.indexOfFirst { tile in it.keys() }.takeIf { it >= 0 }
            ?: rows.indices.filter { rows[it].keys().isNotEmpty() }.minByOrNull { kotlin.math.abs(it - was.second) } ?: return null
        val i = rows[other].keys().indexOf(tile).coerceAtLeast(0)
        return Triple(other, i, "${rows[other].id}|${rows[other].keys()[i]}")
    }

    /** The place of title [key] in its own row now, as [BrowseUi.gridAt] keeps it; null when it isn't there. */
    fun moved(key: String?, rows: List<BrowseRow>): Triple<String, Int, Int>? {
        val r = rows.indexOfFirst { it.id == (key ?: return null).substringBefore('|') }.takeIf { it >= 0 } ?: return null
        val i = rows[r].keys().indexOf(key!!.substringAfter('|')).takeIf { it >= 0 } ?: return null
        return Triple(key, r, i)
    }

    fun of(rows: List<BrowseRow>, columns: (BrowseRow) -> Int): List<GridLine> = rows.flatMap { r ->
        if (r.keys().isEmpty()) return@flatMap emptyList()
        if (r.cards.isNotEmpty()) return@flatMap listOf(GridLine(r, 0, emptyList()))
        val n = columns(r).coerceAtLeast(1)
        val extra = if (r.id in SPORTS_ROWS) 1 else 0
        (0 until r.tiles.size + extra step n).map { s ->
            GridLine(r, s, r.tiles.subList(minOf(s, r.tiles.size), minOf(s + n, r.tiles.size)), n, allSports = extra == 1 && s + n > r.tiles.size)
        }
    }

    /** The line that holds title [index] of row [rowId]. */
    fun lineOf(lines: List<GridLine>, rowId: String, index: Int): Int = lines.indexOfLast { it.row.id == rowId && it.start <= index }

    /** The nearest whole number of cards; [fill] then sizes them so a full line ends at the right margin. */
    fun columns(width: Float, card: Float, gap: Float): Int = Math.round((width + gap) / (card + gap)).coerceAtLeast(1)
    fun fill(width: Float, card: Float, gap: Float, columns: Int): Float = (width - (columns - 1) * gap) / columns / card * 0.999f
}

/** Scrolls; when a press starts a scroll of its own meanwhile, that one wins and the caller goes on. */
private suspend fun LazyListState.goTo(line: Int, offset: Int = 0) =
    try { scrollToItem(line, offset) } catch (e: kotlinx.coroutines.CancellationException) { currentCoroutineContext().ensureActive() }

/** What [GridOrList] knows about focus between two versions of its rows. Plain fields: none of it is drawn. */
private class GridFocus {
    var has = false; var started = false; var token = 0
    /** Focus was in the page as its lines changed, so it's put back if the change took its card away. */
    var pending = false
    /** The card that has focus, the one it's being put back on, and the one it was on as the lines changed. */
    var on: String? = null; var target: String? = null; var was: String? = null
    /** Asked for from outside: the page opened, or a menu, a panel or the jump list closed. Then it's taken from anywhere, until
     *  the viewer moves or goes to the tabs ([BrowseUi.left], [BrowseUi.leftToken]). */
    var asked = false; var opening = true; var left = 0
    /** The page was at its top as rows arrived above it. */
    var toTop = false
    var firstRow: String? = null
}

/** List: the focused line moves down the screen and the list follows only near the edges, with a line kept in view past it. */
@OptIn(ExperimentalFoundationApi::class)
internal class EdgeSpec(private val margin: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = when {
        offset < margin -> offset - margin
        offset + size > containerSize - margin -> offset + size - (containerSize - margin)
        else -> 0f
    }
}

/**
 * Every title of every row, as a grid of the rows' own cards or as a list of names. Focus works as in [RowsList]: it
 * comes back to the same title after the player, a title's page, a menu or a change of view ([restoreToken]).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GridOrList(state: AppState, ui: BrowseUi, rows: List<BrowseRow>, v: ViewOptions, onFocusTile: (Tile, BrowseRow) -> Unit,
    onOptions: (Tile, BrowseRow) -> Unit, restoreToken: Int = 0, onFocusCard: () -> Unit = {},
    /** Something of the screen has focus: here, or the tabs. */ screenHasFocus: () -> Boolean = { true },
    /** A menu, a panel or a prompt is over the page: focus is theirs. */ covered: () -> Boolean = { false }) {
    val t = theme
    val z = LocalUiSize.current
    val gutter = LocalGutter.current
    val scale = LocalCardScale.current
    val asList = v.mode == "list"
    val wide = v.art == "wide"
    val gap = if (v.density == "compact") 10.dp else 18.dp
    // Channels come in the grid at the Size's card scale (the rows' full-size channel cards make three columns).
    val channel = v.scale * z.cardBase
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val room = maxWidth - gutter * 2
        fun isLive(r: BrowseRow) = r.id in SPORTS_ROWS || r.tiles.firstOrNull() is Tile.Live
        fun card(r: BrowseRow): Dp = if (isLive(r)) t.cardWidth * channel else if (wide) z.landscapeW * v.scale else Dims.posterW * scale
        val lines = remember(rows, asList, wide, gap, scale, room, z, channel) {
            GridLines.of(rows) { r -> if (asList) 1 else GridLines.columns(room.value, card(r).value, gap.value) }
        }
        val list = ui.grid
        var focusTarget by remember { mutableStateOf<String?>(null) }
        // Review 1.47: a title that moves to another line (Recently Watched after the player, Continue Watching, the sports
        // rows, all rebuilt behind the page) takes its card, and the focus on it, away. Noted here, before the old lines
        // go; put back below. Rows that arrive above a page at its top bring it back to the top, as in the rows view.
        val f = remember(ui) { GridFocus() }
        remember(f) { f.left = ui.left }
        remember(ui, lines) {
            Snapshot.withoutReadObservation {
                if (f.has) { f.pending = true; f.was = f.on; ui.hold() }
                // 1.49.2: a title that's still in its row has a new place there, whether or not focus has to be put back on it. It was
                // noted only as focus came, so one that kept its focus, and then went, sent it to whatever is where it had been before.
                GridLines.moved(ui.focusKey, rows)?.let { ui.gridAt = it }
                val first = lines.firstOrNull()?.row?.id
                if (f.firstRow != null && first != f.firstRow && list.firstVisibleItemIndex == 0) f.toTop = true
                f.firstRow = first
            }
            Unit
        }
        /**
         * Focus lost with its card may be put back; focus the viewer moved to the tabs, or in a menu or a panel, is never pulled
         * from it. Nor does focus Android itself moved (to the first card or the tabs) as the card or the menu went stop it.
         */
        fun mayTake() = !covered() && ((f.asked && if (f.opening) f.left == ui.left else restoreToken > ui.leftToken) || (!f.has && !screenHasFocus()) ||
            (f.pending && !ui.viewers() && f.was != ALL_SPORTS && (!f.has || f.on != ui.focusKey)))
        /** Focus came to [key]: whether that's where the viewer now is, or where it was being put back. */
        fun owns(key: String): Boolean {
            f.on = key
            val mine = key == f.target || ui.viewers()
            if (key != f.target && ui.viewers()) { f.target = null; focusTarget = null } // the viewer moved on: an old place put back means nothing now
            return mine.also { if (it) ui.onPage = true }
        }
        LaunchedEffect(ui, restoreToken, lines) {
            if (!f.started || f.token != restoreToken) { if (f.started) f.opening = false; f.started = true; f.token = restoreToken; f.asked = true }
            if (!f.asked && !f.pending && !f.toTop) return@LaunchedEffect
            if (f.asked || f.pending) { f.target = null; focusTarget = null } // one cut short, or never drawn: this one starts clean
            withFrameNanos { }; withFrameNanos { } // the new lines are laid out and the old ones gone
            if ((f.asked || f.pending) && mayTake()) GridLines.place(ui.focusKey, ui.gridAt, rows)?.let { (r, i, key) ->
                val line = GridLines.lineOf(lines, rows[r].id, i)
                if (line >= 0) {
                    if (list.layoutInfo.visibleItemsInfo.none { it.index == line }) list.goTo(line)
                    withFrameNanos { }
                    // A slow TV may still give focus away a frame or two after that: looked at for a few, and asked again.
                    for (t in 0 until 3) {
                        if (!mayTake()) break
                        f.target = key; focusTarget = key
                        for (n in 0 until 24) { if (focusTarget == null) break; withFrameNanos { } }
                        var kept = true
                        for (n in 0 until 6) { withFrameNanos { }; if (!f.has || f.on != key) { kept = false; break } }
                        if (kept || focusTarget != null) break // not drawn yet: it takes focus when it is
                        focusTarget = null; withFrameNanos { }; withFrameNanos { } // drawn without it, so the card asks anew
                    }
                    if (focusTarget == null) f.target = null // back where it was, or given up: stray focus there later isn't ours
                }
            }
            f.asked = false; f.pending = false; f.opening = false
            if (f.toTop) {
                withFrameNanos { }
                // As far up as the focused card allows: it stays on screen. With focus elsewhere, all the way.
                val at = if (f.has) GridLines.place(ui.focusKey, ui.gridAt, rows)?.let { (r, i, _) -> GridLines.lineOf(lines, rows[r].id, i) } ?: 0 else 0
                val info = list.layoutInfo
                val size = info.visibleItemsInfo.firstOrNull { it.index == at }?.size ?: 0
                list.goTo(at, if (at == 0) 0 else -(info.viewportEndOffset - info.afterContentPadding - size).coerceAtLeast(0))
                f.toTop = false
            }
        }
        val margin = with(LocalDensity.current) { 60.dp.toPx() }
        val spec = if (asList) remember(margin) { EdgeSpec(margin) } else rememberFitPivotSpec(RowPeek.ANCHOR)
        // Clean pills' focused poster doesn't widen here: it would push the end of its line off the screen.
        val still = remember(t) { if (t.widenOnFocus) t.copy(widenOnFocus = false) else t }
        CompositionLocalProvider(LocalBringIntoViewSpec provides spec, LocalAppTheme provides still,
            LocalLandscapeRows provides wide) {
            LazyColumn(state = list, modifier = Modifier.fillMaxSize().probe(if (asList) "list" else "grid").onFocusChanged { f.has = it.hasFocus; if (UiProbe.on) UiProbe.values["grid-has"] = "${it.hasFocus}" }
                .onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) { f.asked = false; f.pending = false }; false } // a press in the page: the viewer has it
                // What scrolls under the info line fades out over it, as the rows do under the nav, rather than being cut.
                .graphicsLayer { compositingStrategy = if (list.canScrollBackward) CompositingStrategy.Offscreen else CompositingStrategy.Auto }
                .drawWithContent {
                    drawContent()
                    if (list.canScrollBackward) { val h = 12.dp.toPx()
                        drawRect(Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black, startY = 0f, endY = h), size = Size(size.width, h), blendMode = BlendMode.DstIn) }
                },
                contentPadding = PaddingValues(top = 4.dp, bottom = 40.dp)) {
                items(lines, key = { it.key }, contentType = { if (it.ownCards) "cards" else if (asList) "name" else "line" }) { line ->
                    if (line.ownCards) CardsRow(state, ui, line.row, focusTarget, onRestored = { focusTarget = null }, onFocused = onFocusCard, mayTake = ::mayTake, owns = ::owns)
                    else Column(Modifier.fillMaxWidth().padding(start = gutter, end = gutter, bottom = if (asList) gap / 3 else gap).probe("gridline:${line.key}")) {
                        if (line.first) Row(Modifier.padding(top = 6.dp, bottom = maxOf(z.rowCardTop, 14.dp)), verticalAlignment = Alignment.CenterVertically) {
                            RowTitle(line.row.title)
                            if (line.row.isNew) { Spacer(Modifier.width(10.dp)); NewBadge() }
                        }
                        val fill = if (asList) 1f else GridLines.fill(room.value, card(line.row).value, gap.value, line.columns)
                        CompositionLocalProvider(LocalCardScale provides scale * fill, LocalChannelScale provides channel * fill) {
                        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                            val cells = line.tiles.size + if (line.allSports) 1 else 0
                            line.tiles.forEachIndexed { i, tile ->
                                key(tile.key) { GridCell(state, ui, line, tile, i, i == cells - 1, asList, wide, v.density == "compact", focusTarget, { focusTarget = null }, ::mayTake, ::owns,
                                    { val k = "${line.row.id}|${tile.key}"; ui.focusKey = k; ui.gridAt = Triple(k, rows.indexOfFirst { it.id == line.row.id }, line.start + i) }, { onFocusTile(tile, line.row) }, onOptions) }
                            }
                            if (line.allSports) {
                                val open = { state.openSports(state.screen) }
                                val mod = Modifier.onFocusChanged { if (it.hasFocus) f.on = ALL_SPORTS }.edges(first = cells == 1, last = true)
                                if (asList) NameLine("All sports now \u203A", "", v.density == "compact", mod, {}, null, open) else AllSportsCard(mod, onClick = open)
                            }
                        }
                        }
                    }
                }
            }
        }
    }
}

private const val ALL_SPORTS = "sports:all"

/** Left on a line's first card and Right on its last stay put (Left opens a side menu where there is one), as in the rows. */
@Composable
private fun Modifier.edges(first: Boolean, last: Boolean): Modifier {
    val side = LocalSideMenu.current
    return onPreviewKeyEvent { (first && !side && it.key == Key.DirectionLeft) || (last && it.key == Key.DirectionRight) }
}

@Composable
private fun GridCell(state: AppState, ui: BrowseUi, line: GridLine, tile: Tile, i: Int, last: Boolean, asList: Boolean, wide: Boolean, tight: Boolean,
    focusTarget: String?, onRestored: () -> Unit, mayTake: () -> Boolean, owns: (String) -> Boolean, keep: () -> Unit, onFocus: () -> Unit, onOptions: (Tile, BrowseRow) -> Unit) {
    val row = line.row
    val key = "${row.id}|${tile.key}"
    val requester = remember { FocusRequester() }
    var gotFocus by remember(key) { mutableStateOf(false) }
    if (key == focusTarget) LaunchedEffect(key) {
        // Asked again each frame until the card reports focus, as in the rows (review B N7).
        for (n in 0 until 20) { if (!mayTake()) break; runCatching { requester.requestFocus() }; withFrameNanos { }; if (gotFocus) break }
        onRestored()
    }
    val focused = {
        onFocus()
        if (UiProbe.on) UiProbe.values["grid-focus"] = key
    }
    // What a menu or a page opens from is where focus comes back to.
    val ok = { keep(); if (Looks.playsOnOk(row.id)) state.playNow(tile, row) else state.open(tile, row) }
    val longPress = { state.runAfterOkUp { keep(); onOptions(tile, row) } }
    // At once, not with [focused] a frame later: a press and the rows changing right after it keep their order.
    val mod = Modifier.focusRequester(requester).onFocusChanged { gotFocus = it.hasFocus; if (it.hasFocus && owns(key)) keep() }.edges(first = i == 0, last = last)
    if (!asList) {
        val land = wide && tile !is Tile.Live
        RowTile(state, tile, row, wide = land, lookup = land && row.id in LocalWideRows.current, landscape = false, featured = false, mod = mod, ok = ok, longPress = longPress, focused = focused)
        return
    }
    val (title, meta) = when (tile) {
        is Tile.Live -> listOfNotNull(tile.channel.number?.toString(), tile.channel.name).joinToString("  ") to (state.guide.nowNext(tile.channel, System.currentTimeMillis() / 1000)?.now?.title ?: "")
        is Tile.Film -> tile.movie.title to listOfNotNull(tile.movie.year?.toString(), tile.movie.rating?.let { "\u2605 %.1f".format(it) }, state.resumeByMovie[tile.movie.id]?.let { "${(it.progress * 100).toInt()}% watched" }).joinToString("  \u00B7  ")
        is Tile.Series -> tile.show.title to listOfNotNull(tile.show.year?.toString(), state.newEpisodeCounts[tile.show.id]?.let { "$it new" }, tile.show.genre).joinToString("  \u00B7  ")
    }
    NameLine(title, meta, tight, mod, focused, longPress, ok)
}

/** One line of the List view: the name, with its details at the right; white when focused, like the pop-outs' items. */
@Composable
private fun NameLine(title: String, meta: String, tight: Boolean, modifier: Modifier, onFocused: () -> Unit, onLongClick: (() -> Unit)?, onClick: () -> Unit) {
    val t = theme
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused) { if (focused) onFocused() }
    val ink = Color(0xFF0B0B0B)
    Surface(onClick = onClick, onLongClick = onLongClick,
        modifier = modifier.onFocusChanged { focused = it.hasFocus }.a11y(if (meta.isBlank()) title else "$title, $meta").fillMaxWidth().height(if (tight) 44.dp else 54.dp).let { if (focused) it.probe("focusedcard") else it },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
        colors = ClickableSurfaceDefaults.colors(containerColor = t.tile, focusedContainerColor = Color.White, contentColor = t.text, focusedContentColor = ink),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.01f),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp))) {
        Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = TvType.body, fontWeight = FontWeight.SemiBold, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (focused) ink else t.text, modifier = Modifier.weight(1f))
            if (meta.isNotBlank()) Text(meta, fontSize = TvType.meta, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (focused) ink.copy(alpha = 0.75f) else t.textMuted, modifier = Modifier.padding(start = 20.dp).weight(1f, fill = false))
        }
    }
}
