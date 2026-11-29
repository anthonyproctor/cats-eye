package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.BrowseRow
import me.proctor.shieldplayer.BrowseUi
import me.proctor.shieldplayer.Catalog
import me.proctor.shieldplayer.ImgSpec
import me.proctor.shieldplayer.RowStyle
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.Tile
import me.proctor.shieldplayer.VodItem
import me.proctor.shieldplayer.rememberImage
import me.proctor.shieldplayer.titleCase

// ---------------------------------------------------------------- scrolling

/** Keeps the focused item at a fixed distance from the start of a list, TV style. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberPivotSpec(leading: Dp): BringIntoViewSpec {
    val px = with(LocalDensity.current) { leading.toPx() }
    return remember(px) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = offset - px
        }
    }
}

// ---------------------------------------------------------------- top bar

@Composable
fun TopBar(state: AppState, current: Tab?, modifier: Modifier = Modifier, firstFocus: FocusRequester? = null) {
    Row(
        modifier.fillMaxWidth().padding(start = Dims.gutter, end = Dims.gutter, top = Dims.safeTop, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Tab.entries.forEach { tab ->
            val isHome = tab == Tab.HOME
            PillButton(
                // The brand is the Home tab: the cat's-eye logo and "Cats Eye" (no extra row, no style change).
                if (isHome) androidx.compose.ui.res.stringResource(me.proctor.shieldplayer.R.string.brand_name) else tab.label,
                onClick = { if (tab != current) state.go(tab) },
                selected = tab == current,
                modifier = if (tab == current && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier,
                leading = if (isHome) ({
                    androidx.compose.foundation.Image(
                        androidx.compose.ui.res.painterResource(me.proctor.shieldplayer.R.drawable.ic_logo_eye), null,
                        modifier = Modifier.width(28.dp).height(18.dp),
                    )
                }) else null,
            )
        }
        Spacer(Modifier.weight(1f))
        PillButton("Search", onClick = { state.searchOpenKeyboard = true; state.searchUi.focusKey = null; state.screen = Screen.Search })
        PillButton("Settings", onClick = { state.screen = Screen.Settings })
        ClockText(size = TvType.body)
    }
}

/** Quiet background-refresh indicator: a small spinner while updating, "Updated" for a few seconds after. */
@Composable
private fun SyncBadge(state: AppState) {
    val t = theme
    val st = state.syncStatus
    var showUpdated by remember(st) { mutableStateOf(st is me.proctor.shieldplayer.SyncStatus.Updated) }
    LaunchedEffect(st) { if (st is me.proctor.shieldplayer.SyncStatus.Updated) { delay(6000); showUpdated = false } }
    when {
        st is me.proctor.shieldplayer.SyncStatus.Updating -> Row(verticalAlignment = Alignment.CenterVertically) {
            Spinner(18.dp, t.textMuted); Spacer(Modifier.width(8.dp)); TvText("Updating", color = t.textMuted, size = 18.sp)
        }
        st is me.proctor.shieldplayer.SyncStatus.Updated && showUpdated -> TvText("\u2713 Updated", color = t.textMuted, size = 18.sp)
        st is me.proctor.shieldplayer.SyncStatus.Failed -> TvText("Not updated", color = t.textMuted.copy(alpha = 0.7f), size = 18.sp)
        else -> {}
    }
}

// ---------------------------------------------------------------- small pieces

/** A remote button drawn as a key cap, for hints like "Hold OK  Options". */
@Composable
fun KeyCap(label: String) {
    val t = theme
    Box(
        Modifier.clip(RoundedCornerShape(6.dp)).border(1.5.dp, t.textMuted, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 1.dp)
    ) { Text(label, color = t.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, fontFamily = t.font) }
}

@Composable
fun Hints(vararg hints: Pair<String, String>, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        hints.forEachIndexed { i, (key, label) ->
            if (i > 0) Spacer(Modifier.width(14.dp))
            KeyCap(key)
            TvText(label, color = theme.textMuted, size = TvType.small)
        }
    }
}

@Composable
fun ProgressLine(progress: Float, modifier: Modifier = Modifier, color: Color = theme.accent) {
    Box(modifier.height(5.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.22f))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0f, 1f)).background(color))
    }
}

fun formatDuration(ms: Long): String {
    val m = ms / 60_000
    return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
}

fun formatClock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

// ---------------------------------------------------------------- poster card

/** 2:3 poster. No text under the art (the billboard carries the title); badges and progress sit on the art. */
@Composable
fun PosterCard(
    title: String,
    image: String?,
    badge: String?,
    progress: Float?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {},
) {
    val t = theme
    val shape = RoundedCornerShape(minOf(t.cardRadius, 12.dp))
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    LaunchedEffect(focused) { if (focused) onFocused() }
    Card(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier.width(Dims.posterW).height(Dims.posterH).focusRing(focused, minOf(t.cardRadius, 12.dp), t.focusScale),
        interactionSource = interaction,
        shape = CardDefaults.shape(shape),
        colors = CardDefaults.colors(containerColor = t.tile, focusedContainerColor = t.tileFocused),
        scale = CardDefaults.scale(focusedScale = t.focusScale),
        border = CardDefaults.border(
            border = Border(BorderStroke(1.dp, t.panelBorder), shape = shape),
            focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape),
        ),
        glow = CardDefaults.glow(focusedGlow = Glow(t.glow, t.glowElevation)),
    ) {
        Box(Modifier.fillMaxSize()) {
            val img = rememberImage(image, ImgSpec.POSTER)
            if (img != null) {
                Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                // No poster (or still loading): the title on a quiet tile, never a blank box.
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(t.tileFocused, t.tile))).padding(12.dp), contentAlignment = Alignment.BottomStart) {
                    Text(title, color = t.text, fontSize = 20.sp, fontWeight = t.titleWeight, fontFamily = t.font, maxLines = 4, overflow = TextOverflow.Ellipsis, lineHeight = 24.sp)
                }
            }
            if (badge != null) {
                Box(
                    Modifier.align(Alignment.TopStart).padding(8.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xD9000000))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) { Text(badge, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = t.font) }
            }
            if (progress != null) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000)))).padding(start = 10.dp, end = 10.dp, top = 18.dp, bottom = 10.dp)) {
                    ProgressLine(progress, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

// ---------------------------------------------------------------- billboard

/** The top of every browse screen: details of whatever is focused (Netflix-style details before you press play). */
@Composable
fun Billboard(state: AppState, tile: Tile?, row: BrowseRow?, modifier: Modifier = Modifier) {
    val t = theme
    Box(modifier.fillMaxWidth().height(196.dp)) {
        Crossfade(targetState = tile, animationSpec = tween(220), label = "billboard") { tl ->
            when (tl) {
                null -> Box(Modifier.fillMaxSize())
                is Tile.Live -> LiveBillboard(state, tl, row)
                is Tile.Film -> FilmBillboard(tl)
                is Tile.Series -> SeriesBillboard(tl)
            }
        }
        Hints("OK" to "Open", "Hold OK" to "Options", modifier = Modifier.align(Alignment.BottomEnd).padding(end = Dims.gutter, bottom = 8.dp))
    }
}

@Composable
private fun Kicker(text: String) {
    val t = theme
    Text(text.uppercase(), color = t.accent, fontSize = 18.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, letterSpacing = 1.2.sp, maxLines = 1)
}

@Composable
private fun LiveBillboard(state: AppState, tile: Tile.Live, row: BrowseRow?) {
    val t = theme
    val ch = tile.channel
    LaunchedEffect(ch.streamId) { delay(450); state.guide.requestFallback(ch) }
    val nowSec = System.currentTimeMillis() / 1000
    val nn = state.guide.nowNext(ch, nowSec)
    val league = state.categoryName(ch.categoryId)?.let { Catalog.leagueOf(it) ?: it.titleCase() }
    Row(Modifier.fillMaxSize().padding(start = Dims.gutter, end = Dims.gutter, top = 4.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(272.dp, 153.dp).clip(RoundedCornerShape(t.cardRadius)).background(t.tile)) {
            ChannelArt(ch, Modifier.fillMaxSize(), monogramSize = 44.sp)
        }
        Spacer(Modifier.width(28.dp))
        Column(Modifier.weight(1f).padding(top = 6.dp)) {
            Kicker("Live" + (league?.let { "  ·  $it" } ?: ""))
            Spacer(Modifier.height(4.dp))
            MarqueeText(ch.name, size = TvType.screenTitle)
            Spacer(Modifier.height(6.dp))
            if (nn?.now != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TvText(nn.now.title, weight = t.titleWeight, modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(12.dp))
                    TvText("${formatTime(nn.now.start)} – ${formatTime(nn.now.stop)}", color = t.textMuted)
                }
                val total = (nn.now.stop - nn.now.start).coerceAtLeast(1)
                ProgressLine(((nowSec - nn.now.start).toFloat() / total), Modifier.padding(vertical = 6.dp).width(360.dp))
                nn.next?.let { TvText("Next  ${formatTime(it.start)}  ${it.title}", color = t.textMuted) }
            } else {
                TvText(ch.number?.let { "Channel $it" } ?: "Live channel", color = t.textMuted)
                TvText("No guide information for this channel", color = t.textMuted.copy(alpha = 0.8f))
            }
        }
    }
}

@Composable
private fun FilmBillboard(tile: Tile.Film) {
    val t = theme
    val m = tile.movie
    val wash = rememberImage(m.poster, ImgSpec.WASH)
    val poster = rememberImage(m.poster, ImgSpec.POSTER)
    Box(Modifier.fillMaxSize()) {
        if (wash != null) {
            Image(wash, null, contentScale = ContentScale.Crop, filterQuality = FilterQuality.High, alpha = 0.6f,
                modifier = Modifier.fillMaxHeight().fillMaxWidth(0.7f).align(Alignment.TopEnd).fadeMask(leftFadeEnd = 0.6f, bottomFadeStart = 0.5f, topFadeEnd = 0.15f))
        }
        Row(Modifier.fillMaxSize().padding(start = Dims.gutter, end = Dims.gutter, top = 4.dp)) {
            Box(Modifier.size(102.dp, 153.dp).clip(RoundedCornerShape(10.dp)).background(t.tile)) {
                if (poster != null) Image(poster, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Spacer(Modifier.width(24.dp))
            Column(Modifier.weight(1f).padding(top = 6.dp)) {
                Kicker("Movie")
                Spacer(Modifier.height(4.dp))
                TitleText(m.title, size = TvType.screenTitle)
                Spacer(Modifier.height(6.dp))
                TvText(listOfNotNull(m.year?.toString(), m.rating?.let { "★ %.1f".format(it) }).joinToString("   ·   ").ifEmpty { " " }, color = t.textMuted)
                tile.resume?.let { r ->
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ProgressLine(r.progress, Modifier.width(220.dp))
                        Spacer(Modifier.width(12.dp))
                        TvText("${formatDuration(r.durationMs - r.positionMs)} left", color = t.textMuted)
                    }
                }
            }
        }
    }
}

@Composable
private fun SeriesBillboard(tile: Tile.Series) {
    val t = theme
    val s = tile.show
    val back = rememberImage(s.backdrop, ImgSpec.BACKDROP)
    Box(Modifier.fillMaxSize()) {
        if (back != null) {
            Image(back, null, contentScale = ContentScale.Crop, alignment = Alignment.TopEnd,
                modifier = Modifier.fillMaxHeight().fillMaxWidth(0.66f).align(Alignment.TopEnd).fadeMask(leftFadeEnd = 0.55f, bottomFadeStart = 0.55f, topFadeEnd = 0.12f))
        }
        Column(Modifier.fillMaxHeight().widthIn(max = 560.dp).padding(start = Dims.gutter, top = 10.dp)) {
            Kicker("Series" + (s.genre?.let { "  ·  ${it.split(',').first().trim()}" } ?: ""))
            Spacer(Modifier.height(4.dp))
            TitleText(s.title, size = TvType.screenTitle)
            Spacer(Modifier.height(4.dp))
            val meta = listOfNotNull(s.year?.toString(), s.rating?.let { "★ %.1f".format(it) }, tile.resume?.label?.let { "Continue $it" })
            if (meta.isNotEmpty()) TvText(meta.joinToString("   ·   "), color = t.textMuted)
            Spacer(Modifier.height(6.dp))
            s.plot?.let { TvText(it, color = t.text.copy(alpha = 0.85f), maxLines = 2) }
        }
    }
}


// ---------------------------------------------------------------- options menu

/** Hold OK on any tile: the discoverable way to favorite, open the guide, or clear Continue Watching. */
@Composable
fun OptionsMenu(state: AppState, tile: Tile, row: BrowseRow, onDismiss: () -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    BackHandler { onDismiss() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(460.dp).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val title = when (tile) { is Tile.Live -> tile.channel.name; is Tile.Film -> tile.movie.title; is Tile.Series -> tile.show.title }
                TitleText(title, size = TvType.rowTitle)
                Spacer(Modifier.height(4.dp))
                val actions = ArrayList<Pair<String, () -> Unit>>()
                when (tile) {
                    is Tile.Live -> {
                        actions += "Watch" to { onDismiss(); state.open(tile, row) }
                        actions += (if (state.isFavorite(tile.channel.streamId)) "Remove from Favorites" else "Add to Favorites") to {
                            state.toggleFavorite(tile.channel); onDismiss()
                        }
                        actions += "Show in Guide" to { onDismiss(); state.openGuide(state.screen, tile.channel.streamId) }
                    }
                    is Tile.Film -> {
                        actions += "Details" to { onDismiss(); state.open(tile, row) }
                        actions += (if (state.inMyList(tile)) "Remove from My Movies" else "Add to My Movies") to { state.toggleMyList(tile); onDismiss() }
                        actions += "Play from the beginning" to { onDismiss(); state.playVod(VodItem.Film(tile.movie), 0) }
                        if (tile.resume != null) actions += "Remove from Continue Watching" to { state.clearResume('m', tile.movie.id); onDismiss() }
                    }
                    is Tile.Series -> {
                        actions += "Details" to { onDismiss(); state.open(tile, row) }
                        actions += (if (state.inMyList(tile)) "Remove from My Shows" else "Add to My Shows") to { state.toggleMyList(tile); onDismiss() }
                        tile.resume?.let { r -> actions += "Remove from Continue Watching" to { state.clearResume('e', r.id); onDismiss() } }
                    }
                }
                actions.forEachIndexed { i, (label, act) ->
                    PillButton(label, onClick = act, modifier = Modifier.fillMaxWidth().let { if (i == 0) it.focusRequester(first) else it })
                }
            }
        }
    }
}

// ---------------------------------------------------------------- rows

private fun resolve(key: String?, rows: List<BrowseRow>): Triple<Int, Int, String>? {
    if (rows.isEmpty() || rows.all { it.tiles.isEmpty() }) return null
    if (key != null) {
        val rowId = key.substringBefore('|')
        val tileKey = key.substringAfter('|')
        val r = rows.indexOfFirst { it.id == rowId }
        if (r >= 0) {
            val i = rows[r].tiles.indexOfFirst { it.key == tileKey }
            if (i >= 0) return Triple(r, i, key)
            if (rows[r].tiles.isNotEmpty()) { // the tile left this row: nearest neighbour in the same row
                val j = 0
                return Triple(r, j, "${rows[r].id}|${rows[r].tiles[j].key}")
            }
        }
        rows.forEachIndexed { ri, row -> // same item in another row
            val i = row.tiles.indexOfFirst { it.key == tileKey }
            if (i >= 0) return Triple(ri, i, "${row.id}|$tileKey")
        }
    }
    val r = rows.indexOfFirst { it.tiles.isNotEmpty() }
    return Triple(r, 0, "${rows[r].id}|${rows[r].tiles[0].key}")
}

/**
 * Rows of tiles with TV focus rules: pivot scrolling, focus restored on return (player, details, menu),
 * and a focus hand-off when the focused tile disappears.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RowsList(
    state: AppState,
    ui: BrowseUi,
    rows: List<BrowseRow>,
    modifier: Modifier = Modifier,
    restoreOnEnter: Boolean = true,
    onFocusTile: (Tile, BrowseRow) -> Unit,
    onOptions: (Tile, BrowseRow) -> Unit,
    restoreToken: Int = 0,
) {
    var focusTarget by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(restoreToken, state.rowsVersion) {
        if (!restoreOnEnter && restoreToken == 0) return@LaunchedEffect
        val (r, i, key) = resolve(ui.focusKey, rows) ?: return@LaunchedEffect
        val col = ui.column
        if (col.layoutInfo.visibleItemsInfo.none { it.index == r }) col.scrollToItem(r)
        val rowState = ui.rows.getOrPut(rows[r].id) { LazyListState() }
        withFrameNanos { }
        if (rowState.layoutInfo.visibleItemsInfo.none { it.index == i }) rowState.scrollToItem(i)
        withFrameNanos { }
        focusTarget = key
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides rememberPivotSpec(44.dp)) {
        LazyColumn(state = ui.column, modifier = modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 240.dp)) {
            items(rows, key = { it.id }) { row ->
                OneRow(state, ui, row, focusTarget, onRestored = { focusTarget = null }, onFocusTile = onFocusTile, onOptions = onOptions)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OneRow(
    state: AppState,
    ui: BrowseUi,
    row: BrowseRow,
    focusTarget: String?,
    onRestored: () -> Unit,
    onFocusTile: (Tile, BrowseRow) -> Unit,
    onOptions: (Tile, BrowseRow) -> Unit,
) {
    val t = theme
    val rowState = remember(row.id) { ui.rows.getOrPut(row.id) { LazyListState() } }
    var hasFocus by remember { mutableStateOf(false) }
    Column(Modifier.onFocusChanged { hasFocus = it.hasFocus }.padding(bottom = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = Dims.gutter, end = Dims.gutter, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            SectionTitle(row.title, Modifier.weight(1f))
            TvText("${row.tiles.size}", color = t.textMuted.copy(alpha = if (hasFocus) 0.9f else 0f), size = TvType.small)
        }
        CompositionLocalProvider(LocalBringIntoViewSpec provides rememberPivotSpec(Dims.gutter)) {
            LazyRow(
                state = rowState,
                contentPadding = PaddingValues(start = Dims.gutter, end = 160.dp, top = 14.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(Dims.gap),
            ) {
                itemsIndexed(row.tiles, key = { _, tile -> tile.key }) { _, tile ->
                    val key = "${row.id}|${tile.key}"
                    val requester = remember { FocusRequester() }
                    if (key == focusTarget) {
                        LaunchedEffect(key) { runCatching { requester.requestFocus() }; onRestored() }
                    }
                    val mod = Modifier.focusRequester(requester)
                    val focused = { ui.focusKey = key; onFocusTile(tile, row) }
                    val longPress = { state.runAfterOkUp { onOptions(tile, row) } }
                    when (tile) {
                        is Tile.Live -> ChannelCard(
                            channel = tile.channel,
                            isFavorite = state.isFavorite(tile.channel.streamId),
                            onClick = { state.open(tile, row) },
                            onLongClick = longPress,
                            modifier = mod,
                            onFocused = focused,
                        )
                        is Tile.Film -> PosterCard(
                            title = tile.movie.title,
                            image = tile.movie.poster,
                            badge = null,
                            progress = tile.resume?.progress,
                            onClick = { state.open(tile, row) },
                            onLongClick = longPress,
                            modifier = mod,
                            onFocused = focused,
                        )
                        is Tile.Series -> PosterCard(
                            title = tile.show.title,
                            image = tile.show.cover,
                            badge = state.newEpisodeCounts[tile.show.id]?.let { "\u2605 $it new" } ?: tile.resume?.label,
                            progress = tile.resume?.progress,
                            onClick = { state.open(tile, row) },
                            onLongClick = longPress,
                            modifier = mod,
                            onFocused = focused,
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- screen

@Composable
fun BrowseScreen(state: AppState, tab: Tab) {
    val t = theme
    val ui = state.browseUi(tab)
    val rows = remember(tab, state.rowsVersion, state.favorites, state.recents, state.resume, state.guide.data) { state.rows(tab) }
    var focused by remember { mutableStateOf<Pair<Tile, BrowseRow>?>(null) }
    var menu by remember { mutableStateOf<Pair<Tile, BrowseRow>?>(null) }
    var restoreToken by remember { mutableIntStateOf(0) }
    val barFocus = remember { FocusRequester() }

    var barHasFocus by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // Back from the rows jumps to the tab bar (no scrolling all the way up); Back on the bar goes Home, then exits.
    var confirmExit by remember { mutableStateOf(false) }
    BackHandler(enabled = menu == null && !confirmExit) {
        when {
            !barHasFocus -> {
                scope.launch { ui.column.scrollToItem(0) }
                runCatching { barFocus.requestFocus() }
            }
            tab != Tab.HOME -> state.go(Tab.HOME)
            else -> confirmExit = true // Back on Home's tab bar asks before leaving
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            TopBar(state, tab, firstFocus = barFocus, modifier = Modifier.onFocusChanged { barHasFocus = it.hasFocus })
            Billboard(state, focused?.first, focused?.second)
            when {
                rows.isNotEmpty() -> RowsList(
                    state, ui, rows,
                    onFocusTile = { tl, r -> focused = tl to r },
                    onOptions = { tl, r -> menu = tl to r },
                    restoreToken = restoreToken,
                )
                state.vodLoading && (tab == Tab.MOVIES || tab == Tab.SHOWS) -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically) { Spinner(36.dp); Spacer(Modifier.width(16.dp)); TvText("Loading your library…", color = t.textMuted) }
                }
                else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    TvText(
                        when (tab) {
                            Tab.MOVIES -> "No movies on this account."
                            Tab.SHOWS -> "No shows on this account."
                            else -> "Nothing here yet."
                        },
                        color = t.textMuted,
                    )
                    LaunchedEffect(Unit) { runCatching { barFocus.requestFocus() } }
                }
            }
        }
        // Quiet refresh indicator just under the bar's right end, so it never takes room from the tabs or clock.
        Box(Modifier.align(Alignment.TopEnd).padding(top = Dims.safeTop + 52.dp, end = Dims.gutter)) { SyncBadge(state) }
        if (confirmExit) ExitDialog(onStay = { confirmExit = false; runCatching { barFocus.requestFocus() } })
        AnimatedVisibility(menu != null, enter = fadeIn(tween(120)), exit = fadeOut(tween(120))) {
            menu?.let { (tl, r) ->
                OptionsMenu(state, tl, r) {
                    menu = null
                    restoreToken++ // focus back to the tile (or its neighbour if it left the row)
                }
            }
        }
        Toast(state.toast)
    }
}


/** "Leave Cats Eye?" with Stay focused, so an extra Back press never drops you out of the app. */
@Composable
fun ExitDialog(onStay: () -> Unit) {
    val t = theme
    val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
    val stay = remember { FocusRequester() }
    BackHandler { onStay() }
    LaunchedEffect(Unit) { runCatching { stay.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(460.dp).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(30.dp)) {
                TitleText("Leave ${androidx.compose.ui.res.stringResource(me.proctor.shieldplayer.R.string.brand_name)}?", size = TvType.rowTitle)
                Spacer(Modifier.height(8.dp))
                TvText("You can come back any time from the home screen.", color = t.textMuted, maxLines = 2)
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    PillButton("Stay", onClick = onStay, primary = true, modifier = Modifier.focusRequester(stay))
                    PillButton("Exit", onClick = { activity?.finish() })
                }
            }
        }
    }
}
