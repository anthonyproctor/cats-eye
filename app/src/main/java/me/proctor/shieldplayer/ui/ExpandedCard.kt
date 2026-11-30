package me.proctor.shieldplayer.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.BrowseRow
import me.proctor.shieldplayer.CardInfo
import me.proctor.shieldplayer.DemoMode
import me.proctor.shieldplayer.ExpandGate
import me.proctor.shieldplayer.ImgSpec
import me.proctor.shieldplayer.Tile
import me.proctor.shieldplayer.Tmdb
import me.proctor.shieldplayer.Trailers
import me.proctor.shieldplayer.VodItem
import me.proctor.shieldplayer.XtreamClient
import me.proctor.shieldplayer.rememberImage
import kotlin.math.roundToInt

/**
 * 1.16: the Prime-style expanded card. Focus resting ~1.5 s on a movie or show poster grows it into a card that
 * floats over its neighbours and the row below (the row never reflows): a muted trailer or a slow-panning backdrop
 * on top, then the title (or logo), Play/Resume, My List, Episodes (shows), badges and a two-line summary.
 *
 * Keys (spec.md, "Expanded card"): Down from the expanded card goes to its buttons; Up from the buttons goes back to
 * the card; Down from the buttons closes it and moves to the next row; Left, Right or Up on the card close it and
 * move as usual; OK on the card still opens the detail page; Back closes it first (from the buttons: back to the card).
 */
class ExpandUi {
    val gate = ExpandGate()
    var key by mutableStateOf<String?>(null); private set
    var tile: Tile? = null; private set
    var row: BrowseRow? = null; private set
    var expanded by mutableStateOf(false); private set
    var inButtons by mutableStateOf(false); internal set
    /** Layout coordinates of the focused card, kept only for that one card (cheap: no state, no recomposition). */
    var coords: LayoutCoordinates? = null
    var cardFocused = false; private set
    private var cardRequester: FocusRequester? = null
    val buttons = FocusRequester()

    fun now() = SystemClock.uptimeMillis()

    fun cardFocus(key: String, tile: Tile, row: BrowseRow, requester: FocusRequester) {
        if (key != this.key) { collapse(); coords = null }
        this.key = key; this.tile = tile; this.row = row; cardRequester = requester
        cardFocused = true
        gate.focus(key, now())
    }

    /** Focus went to something that never expands (a channel, the Featured card). */
    fun clear() { collapse(); key = null; tile = null; row = null; coords = null; cardFocused = false; gate.focus(null, now()) }

    fun cardFocusChanged(key: String, focused: Boolean) {
        if (key == this.key) cardFocused = focused
    }

    fun expand() { if (key != null && tile != null) expanded = true }

    fun collapse() { expanded = false; inButtons = false }

    /** Back to the card itself (from the buttons). False when the card is gone (its row changed under it). */
    fun focusCard(): Boolean {
        inButtons = false
        return runCatching { cardRequester?.requestFocus() ?: return false }.isSuccess
    }

    /** Fed every key on the browse screen before anything else. True when the expanded card used it. */
    fun onKey(ev: KeyEvent, moveDown: () -> Unit, lost: () -> Unit): Boolean {
        val dpad = ev.key == Key.DirectionUp || ev.key == Key.DirectionDown || ev.key == Key.DirectionLeft || ev.key == Key.DirectionRight
        if (dpad) gate.key(ev.type == KeyEventType.KeyDown, ev.nativeKeyEvent.repeatCount, now())
        if (!expanded || ev.type != KeyEventType.KeyDown || !dpad) return false
        if (inButtons) return when (ev.key) {
            Key.DirectionUp -> { if (!focusCard()) { collapse(); lost() }; true }
            Key.DirectionDown -> { val ok = focusCard(); collapse(); if (ok) moveDown() else lost(); true }
            else -> false // Left and Right move along the buttons (the panel traps focus at its ends)
        }
        return when (ev.key) {
            Key.DirectionDown -> { inButtons = true; runCatching { buttons.requestFocus() }.onFailure { inButtons = false }; true }
            else -> { collapse(); false }
        }
    }
}

val LocalExpand = compositionLocalOf<ExpandUi?> { null }

/** Modifiers a poster card on a browse row adds so it can expand. Only movies and shows. */
fun Modifier.expandable(ex: ExpandUi?, key: String, tile: Tile): Modifier {
    if (ex == null || tile is Tile.Live) return this
    return this.onFocusChanged { ex.cardFocusChanged(key, it.isFocused) }
        .onGloballyPositioned { if (ex.key == key) ex.coords = it }
}

/** Waits out the gate for the focused card, then expands it. Runs only while expansion is allowed on this screen. */
@Composable
fun ExpandDriver(ex: ExpandUi, enabled: Boolean) {
    LaunchedEffect(ex.key, enabled, ex.expanded) {
        if (!enabled) { ex.collapse(); return@LaunchedEffect }
        if (ex.key == null || ex.expanded) return@LaunchedEffect
        while (true) {
            val now = ex.now()
            if (ex.gate.ready(now)) { if (ex.cardFocused && ex.coords?.isAttached == true) ex.expand(); break }
            delay(ex.gate.waitMs(now))
        }
    }
}

/** The floating card itself. Drawn over the rows; [onLost] restores focus when the card's tile left its row. */
@Composable
fun ExpandedCardLayer(state: AppState, ex: ExpandUi, onLost: () -> Unit) {
    val resumed = rememberResumed()
    // Leaving the browse screen (a detail page, the player, Settings) destroys the one trailer view.
    DisposableEffect(Unit) { onDispose { TrailerHost.destroy() } }
    LaunchedEffect(resumed) { if (!resumed) ex.collapse() }
    // Back closes the card and it stays closed until focus moves (final-1.16.1 M1; spec: "Back: Close it").
    BackHandler(enabled = ex.expanded) { if (ex.inButtons) { if (!ex.focusCard()) { ex.gate.dismiss(); ex.collapse(); onLost() } } else { ex.gate.dismiss(); ex.collapse() } }
    var layer by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Box(Modifier.fillMaxSize().onGloballyPositioned { layer = it }) {
        val tile = ex.tile
        val card: Rect? = if (ex.expanded) ex.coords?.takeIf { it.isAttached }?.boundsInRoot() else null
        val origin = layer?.takeIf { it.isAttached }?.positionInRoot()
        AnimatedVisibility(ex.expanded && tile != null && card != null && origin != null,
            enter = if (state.light) fadeIn(tween(1)) else fadeIn(tween(160)) + scaleIn(tween(200), initialScale = 0.82f, transformOrigin = TransformOrigin(0f, 0.5f)),
            exit = fadeOut(tween(if (state.light) 1 else 120))) {
            if (tile != null && card != null && origin != null) {
                val d = LocalDensity.current
                val w = with(d) { (if (tile is Tile.Series) WIDTH_SHOW else WIDTH).toPx() }; val h = with(d) { HEIGHT.toPx() }
                val sw = with(d) { (layer?.size?.width ?: 0).toFloat() }; val sh = (layer?.size?.height ?: 0).toFloat()
                val gx = with(d) { Dims.gutter.toPx() }; val gy = with(d) { Dims.safeTop.toPx() }
                val x = (card.left - origin.x - with(d) { 10.dp.toPx() }).coerceIn(gx, maxOf(gx, sw - gx - w))
                val y = (card.top - origin.y - with(d) { 24.dp.toPx() }).coerceIn(gy, maxOf(gy, sh - gy - h))
                Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }) {
                    ExpandedCard(state, tile, ex, resumed, onLost)
                }
            }
        }
    }
}

private val WIDTH = 400.dp
/** Shows carry an Episodes button, and a playing trailer adds the mute button (final-1.16.1 M7): a wider card. */
private val WIDTH_SHOW = 480.dp
private val HEIGHT = 225.dp + 196.dp

@Composable
private fun ExpandedCard(state: AppState, tile: Tile, ex: ExpandUi, resumed: Boolean, onLost: () -> Unit) {
    val t = theme
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val tv = tile is Tile.Series
    val title = when (tile) { is Tile.Film -> tile.movie.title; is Tile.Series -> tile.show.title; else -> "" }
    val year = when (tile) { is Tile.Film -> tile.movie.year; is Tile.Series -> tile.show.year; else -> null }
    val tmdbId = when (tile) { is Tile.Film -> tile.movie.tmdb; is Tile.Series -> tile.show.tmdb; else -> null }
    // TMDB details for this one title (cached a week on disk), only once it has expanded: never per card.
    val d = rememberTmdb(tv, tmdbId, title, year)
    val trailer = remember(d) { Trailers.pick(null, d?.videos.orEmpty()) }
    var trailerOk by remember(tile.key) { mutableStateOf(true) }
    var playing by remember(tile.key) { mutableStateOf(false) }
    var sound by remember { mutableStateOf(TrailerHost.wantSound) }
    val previews = remember(state.light) { TrailerPreviews.allowed(ctx, state.light) }
    val resume = when (tile) {
        is Tile.Film -> tile.resume ?: state.resumeByMovie[tile.movie.id]
        is Tile.Series -> tile.resume ?: state.resumeByShow[tile.show.id]
        else -> null
    }
    val shape = RoundedCornerShape(minOf(t.cardRadius, 14.dp))
    Column(Modifier.width(if (tv) WIDTH_SHOW else WIDTH).heightIn(max = HEIGHT).shadow(18.dp, shape).clip(shape).background(t.backgroundSolid)
        .border(t.focusBorderWidth, if (ex.inButtons) t.panelBorder else t.focusBorder, shape)) {
        // Top: trailer (muted), with the panning backdrop under it until it plays, or for good if there is none.
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(t.tile)) {
            val art = Tmdb.backdrop(d?.backdrop, state.light) ?: (tile as? Tile.Series)?.show?.backdrop
                ?: (tile as? Tile.Film)?.movie?.poster ?: (tile as? Tile.Series)?.show?.cover
            PanningArt(art, still = state.light)
            if (trailer != null && trailerOk && previews && resumed) {
                LaunchedEffect(trailer) { playing = false }
                TrailerSurface(trailer, Modifier.fillMaxSize(), onStarted = { playing = true }, onFailed = { trailerOk = false; playing = false })
            }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.6f to Color.Transparent, 1f to t.backgroundSolid)))
        }
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 2.dp, bottom = 12.dp)) {
            val logo = rememberImage(Tmdb.logo(d?.logo), ImgSpec.CLEARLOGO)
            if (logo != null) Image(logo, title, contentScale = ContentScale.Fit, alignment = Alignment.CenterStart, modifier = Modifier.widthIn(max = 240.dp).height(40.dp))
            else Text(title, color = t.text, fontSize = TvType.rowTitle, fontWeight = t.titleWeight, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.trapFocus(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                PillButton("▶  " + CardInfo.primaryLabel(tile, resume), primary = true, modifier = Modifier.focusRequester(ex.buttons), onClick = {
                    TrailerHost.destroy() // player start: the trailer view goes first
                    when (tile) {
                        is Tile.Film -> state.playVod(VodItem.Film(tile.movie), resume?.positionMs ?: 0)
                        is Tile.Series -> scope.launch { playShow(state, tile) }
                        else -> {}
                    }
                })
                val inList = state.inMyList(tile)
                // Icon only, with a spoken label, so every button fits the card and none sits outside it (M7).
                PillButton(if (inList) "✓" else "+", selected = inList, modifier = Modifier.a11yTarget(if (inList) "Remove from My List" else "Add to My List"), onClick = {
                    state.toggleMyList(tile)
                    // Removing it from a My List row takes the card away: close and let the rows hand focus on.
                    if (inList && ex.row?.id.let { it == AppState.MY_MOVIES || it == AppState.MY_SHOWS || it == AppState.MY_LIST }) { ex.collapse(); onLost() }
                })
                if (tv) PillButton("Episodes", modifier = Modifier.widthIn(min = 120.dp), onClick = { ex.row?.let { r -> TrailerHost.destroy(); state.open(tile, r) } })
                if (playing) PillButton(if (sound) "🔊" else "🔇", modifier = Modifier.a11yTarget(if (sound) "Mute trailer" else "Unmute trailer"),
                    onClick = { sound = !sound; TrailerHost.setSound(sound) })
            }
            Spacer(Modifier.height(8.dp))
            val badges = CardInfo.badges(
                stars = (tile as? Tile.Film)?.movie?.rating ?: (tile as? Tile.Series)?.show?.rating,
                year = year ?: d?.year, seasons = if (tv) d?.seasons else null,
                newEpisodes = (tile as? Tile.Series)?.let { state.newEpisodeCounts[it.show.id] }, contentRating = d?.rating)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Badges(badges)
                ImdbBadge(rememberImdb(tile.key, d?.imdbId), Modifier.padding(start = 8.dp))
            }
            Spacer(Modifier.height(6.dp))
            val plot = (tile as? Tile.Series)?.show?.plot?.takeIf { it.isNotBlank() } ?: d?.overview
            plot?.let { TvText(it, color = t.text.copy(alpha = 0.85f), maxLines = 2) }
        }
    }
}

/** The backdrop with a slow Ken Burns drift (still in Light mode). */
@Composable
private fun PanningArt(url: String?, still: Boolean) {
    val img = rememberImage(url, ImgSpec.BACKDROP) ?: return
    val drift = if (still) null else rememberInfiniteTransition(label = "cardpan").animateFloat(0f, 1f,
        infiniteRepeatable(tween(14_000, easing = LinearEasing), RepeatMode.Reverse), label = "pan")
    Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().graphicsLayer {
        val k = drift?.value ?: 0f
        scaleX = 1.06f + 0.08f * k; scaleY = scaleX
        translationX = -size.width * 0.03f * k; translationY = size.height * 0.015f * k
    })
}

/** Play or resume a show from the card: the resume episode if there is one, else the first. The provider's series info, not a stream. */
private suspend fun playShow(state: AppState, tile: Tile.Series) {
    val show = tile.show
    val c = state.creds ?: return
    val info = withContext(Dispatchers.IO) {
        if (DemoMode.isDemo(c.server)) DemoMode.seriesInfo(show) else runCatching { XtreamClient(c).seriesInfo(show.id) }.getOrNull()
    }
    if (info == null || info.seasons.isEmpty()) { state.showToast("Couldn't load the episodes. Try again."); return }
    val last = state.latestEpisodeResume(show.id)
    val all = info.episodes.values.flatten()
    val ep = all.firstOrNull { it.id == last?.id } ?: info.seasons.firstOrNull()?.let { info.episodes[it]?.firstOrNull() } ?: return
    val start = if (ep.id == last?.id) last.positionMs else 0L
    state.playedEpisode(show, ep.season, ep.number)
    val (list, idx) = me.proctor.shieldplayer.EpisodeQueue.forEpisode(info, ep, info.episodes[ep.season].orEmpty().ifEmpty { listOf(ep) })
    TrailerHost.destroy()
    state.playVod(VodItem.Ep(show, list, idx), start)
}
