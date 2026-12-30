package me.proctor.shieldplayer.ui

import androidx.compose.runtime.collectAsState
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
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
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
import me.proctor.shieldplayer.rememberImageResult
import me.proctor.shieldplayer.titleCase
import me.proctor.shieldplayer.ui.looks.PlayGlyph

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

/**
 * 1.18 (a photo from the couch): the rows' pivot, but never with the focused card cut off at the bottom. Under
 * Cinematic's fixed hero (and 1.18's service chips) the rows area is shorter than a poster row at the anchor, so a
 * focused poster ran off the bottom edge. When the card doesn't fit at the anchor it scrolls just enough to show it
 * whole (the row's title gives way above), unless the card is taller than the whole area.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberFitPivotSpec(leading: Dp): BringIntoViewSpec {
    val px = with(LocalDensity.current) { leading.toPx() }
    val margin = with(LocalDensity.current) { RowFit.MARGIN.toPx() }
    return remember(px, margin) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
                RowFit.distance(offset, size, containerSize, px, margin)
        }
    }
}

/** Review 1.19 D1: the fade at the bottom of the rows while the hero is up. D3: the fade under the nav once scrolled. */
val BOTTOM_FADE = 64.dp
val TOP_FADE = 18.dp

/** The arithmetic of [rememberFitPivotSpec], pure so it can be tested. */
object RowFit {
    /** Room kept under a card scrolled up to fit, so its focus outline isn't on the screen's edge. */
    val MARGIN = 6.dp

    // 1.19: 1.18's cardScale (0.75 under the chips) is gone; with the hero sliding away the rows area under focus is
    // taller than a focused full-size poster row (spec 1.19, DensityTargetTest).

    fun distance(offset: Float, size: Float, containerSize: Float, anchor: Float, margin: Float = 0f): Float {
        val pivot = offset - anchor
        return if (size + margin <= containerSize && anchor + size + margin > containerSize) offset + size + margin - containerSize else pivot
    }
}

/**
 * 1.17: the pivot spec for a list with a Look's hero on top. While the hero has focus the list scrolls back to the
 * very top (so the hero shows whole); everywhere else it pivots as usual and the hero scrolls away.
 */
@OptIn(ExperimentalFoundationApi::class)
class HeaderAwareSpec(private val pivot: BringIntoViewSpec, private val list: LazyListState, private val headerFocused: () -> Boolean) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        if (headerFocused() && list.firstVisibleItemIndex == 0) -list.firstVisibleItemScrollOffset.toFloat()
        else if (headerFocused()) offset
        else pivot.calculateScrollDistance(offset, size, containerSize)
}

/** Clean pills: the title under each poster, as in the mockup. Other Looks keep the art alone. */
@Composable
fun PosterTitled(title: String, card: @Composable () -> Unit) {
    val t = theme
    if (t.look != me.proctor.shieldplayer.LookId.PILLS) { card(); return }
    // Final check 1.17 M4: the focused card widens and carries its own title, so the cut caption under it hides
    // (its space stays, so the row doesn't jump).
    var inFocus by remember { mutableStateOf(false) }
    // Garage 1.17: the caption hides only while the widened face itself names the title (our text or a TMDB logo);
    // over art that may carry its own lettering, the face draws no title and this caption stays.
    var faceNamed by remember { mutableStateOf(true) }
    val host = remember { { named: Boolean -> faceNamed = named } }
    Column(Modifier.onFocusChanged { inFocus = it.hasFocus }, horizontalAlignment = Alignment.Start) {
        CompositionLocalProvider(LocalCaptionHost provides host) { card() }
        Spacer(Modifier.height(10.dp))
        Text(title, color = t.textMuted, fontSize = TvType.meta, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(Dims.posterW * LocalCardScale.current).graphicsLayer { alpha = if (inFocus && t.widenOnFocus && faceNamed) 0f else 1f })
    }
}

/** Set by [PosterTitled]: the widened card tells its caption whether the face names the title itself. */
val LocalCaptionHost = androidx.compose.runtime.compositionLocalOf<((Boolean) -> Unit)?> { null }

/** What a card needs to ask TMDB for a text-free backdrop and a title logo (only once it widens). */
data class TmdbRef(val tv: Boolean, val id: String?, val title: String, val year: Int?)

/** 1.17: row ids the current Look draws as wide 16:9 cards (Continue Watching, New Episodes). */
val LocalWideRows = androidx.compose.runtime.compositionLocalOf { emptySet<String>() }

// ---------------------------------------------------------------- top bar

@Composable
fun TopBar(state: AppState, current: Tab?, modifier: Modifier = Modifier, firstFocus: FocusRequester? = null) {
    Column(modifier.fillMaxWidth()) {
    Row(
        Modifier.fillMaxWidth().padding(start = Dims.gutter, end = Dims.gutter, top = Dims.safeTop, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val here = Tab.navOf(current) // 1.22.2: four tabs; Guide and Sports Now sit under Live
        Tab.nav.forEach { tab ->
            val isHome = tab == Tab.HOME
            PillButton(
                // The Home tab reads "Home", with the cat's-eye logo beside it (owner, 1.13.1). The brand stays on sign-in and About.
                me.proctor.shieldplayer.HomeNav.tabLabel(tab),
                onClick = { if (tab != current) state.go(tab) },
                selected = tab == here,
                modifier = if (tab == here && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier,
                leading = if (isHome) ({
                    androidx.compose.foundation.Image(
                        androidx.compose.ui.res.painterResource(me.proctor.shieldplayer.R.drawable.ic_logo_eye), null,
                        modifier = Modifier.width(28.dp).height(18.dp),
                    )
                }) else null,
            )
        }
        Spacer(Modifier.weight(1f))
        UpdateChip(state)
        // Icons keep the bar on one line with the profile chip and the clock.
        PillButton("\u2315", onClick = { state.searchOpenKeyboard = true; state.searchUi.focusKey = null; state.screen = Screen.Search })
        PillButton("\u2699", onClick = { state.screen = Screen.Settings })
        // 1.14: the Sports tab made the bar wider, so the chip shows the avatar only (the line below keeps the color).
        ProfileChip(state, compact = true)
        // 1.22.2 (owner): no clock in the top bar.
    }
    // A thin line in the profile's color: whose lists these are, at a glance.
    if (state.profile != null) Box(Modifier.padding(horizontal = Dims.gutter).fillMaxWidth().height(2.dp).background(Color(state.profileColor()).copy(alpha = 0.75f)))
    }
}

/** Quiet background-refresh indicator: a small spinner while updating, "Updated" for a few seconds after. */
@Composable
private fun SyncBadge(state: AppState, hasRows: Boolean = true) {
    val t = theme
    val st = state.syncStatus
    var showUpdated by remember(st) { mutableStateOf(st is me.proctor.shieldplayer.SyncStatus.Updated) }
    LaunchedEffect(st) { if (st is me.proctor.shieldplayer.SyncStatus.Updated) { delay(6000); showUpdated = false } }
    @Suppress("UNUSED_VARIABLE") val unused = showUpdated
    // 1.17: only a failed update says anything (UX review #8); a successful refresh is silent.
    // 1.22 item 3: when the home hub doesn't answer, one quiet line says so and what still works (the saved rows).
    val hubDown by state.sync.hubDown.collectAsState()
    // Garage pass 1.22: two short right-aligned lines over the art, clear of the hero's text column (it ends at 540 dp).
    // Review B-S2: only beside rows (an empty screen says it once, in its own words); B-S1: with a small Try again.
    if (hubDown && hasRows) androidx.compose.foundation.layout.Column(Modifier.widthIn(max = 340.dp).probe("hubdown"), horizontalAlignment = Alignment.End) {
        TvText(me.proctor.shieldplayer.sync.HubWords.DOWN, color = t.textMuted.copy(alpha = 0.85f), size = 18.sp, maxLines = 1)
        TvText(me.proctor.shieldplayer.sync.HubWords.SAVED_ROWS, color = t.textMuted.copy(alpha = 0.7f), size = 16.sp, maxLines = 1)
        PillButton(if (state.hubRetrying) "Trying\u2026" else me.proctor.shieldplayer.sync.HubWords.RETRY, onClick = { state.retryHub() }, modifier = Modifier.padding(top = 4.dp))
    }
    else if (st is me.proctor.shieldplayer.SyncStatus.Failed) TvText("Not updated", color = t.textMuted.copy(alpha = 0.8f), size = 18.sp)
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

/** 1.17: whether remote key hints show (the first few app starts, or as set in Settings > Advanced). */
val LocalHintsVisible = androidx.compose.runtime.compositionLocalOf { true }

/** Remote key hints. Hidden after the first few starts unless [always] (error cards keep theirs). */
@Composable
fun Hints(vararg hints: Pair<String, String>, modifier: Modifier = Modifier, always: Boolean = false, fit: Boolean = false) {
    if (!always && !LocalHintsVisible.current) return
    if (fit) { FitHints(hints.toList(), modifier); return }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        hints.forEachIndexed { i, (key, label) ->
            if (i > 0) Spacer(Modifier.width(14.dp))
            KeyCap(key)
            TvText(label, color = theme.textMuted, size = TvType.small)
        }
    }
}

/** Living room 1.17 item 15: as many whole hints as fit, centred; a hint that doesn't fit is left out, never cut. */
@Composable
private fun FitHints(hints: List<Pair<String, String>>, modifier: Modifier) {
    androidx.compose.ui.layout.Layout(content = {
        hints.forEach { h ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                KeyCap(h.first); TvText(h.second, color = theme.textMuted, size = TvType.small, maxLines = 1)
            }
        }
    }, modifier = modifier) { ms, c ->
        val gap = 24.dp.roundToPx()
        val ps = ms.map { it.measure(c.copy(minWidth = 0, minHeight = 0, maxWidth = androidx.compose.ui.unit.Constraints.Infinity)) }
        val shown = ArrayList<androidx.compose.ui.layout.Placeable>()
        var w = 0
        for (p in ps) { val add = p.width + if (shown.isEmpty()) 0 else gap; if (w + add > c.maxWidth) break; shown += p; w += add }
        val h = ps.maxOfOrNull { it.height } ?: 0
        val width = if (c.hasBoundedWidth) c.maxWidth else w
        layout(width, h) {
            var x = (width - w) / 2
            shown.forEach { p -> p.place(x, (h - p.height) / 2); x += p.width + gap }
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
    kind: String = "",
    /** 1.17: art to fall back on (a show's backdrop, blurred) when there's no poster, before the title tile. */
    fallback: String? = null,
    /** 1.17 Clean pills: the one line of info on the widened card ("2024 · Drama", "S2:E3 · 38 min left"). */
    info: String? = null,
    /** Garage 1.17: lets the widened card use TMDB's text-free backdrop and logo. */
    tmdb: TmdbRef? = null,
) {
    val t = theme
    val shape = RoundedCornerShape(minOf(t.cardRadius, 12.dp))
    val interaction = remember { MutableInteractionSource() }
    // Review 1.19 B N7: focus read from the focus system, not interactions (a focus requested before the
    // interaction collector started was missed, so a card opened focused showed no ring at font scale 1.15).
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused) { if (focused) onFocused() }
    val wobble = rememberPawWobble(focused) // cat mode (1.10 Easter egg): null when it's off
    // 1.17 Clean pills (Netflix TV pattern): the focused poster widens to a landscape card, same height; the row
    // moves over to make room. At most 2.1x the poster (spec); a short tween, no overlap, nothing floats.
    val widen = t.widenOnFocus
    val wf by androidx.compose.animation.core.animateFloatAsState(if (widen && focused) me.proctor.shieldplayer.Looks.WIDE_CARD else 1f,
        if (LocalAppLight.current) androidx.compose.animation.core.snap() else androidx.compose.animation.core.tween(180), label = "widen")
    Card(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier.onFocusChanged { focused = it.hasFocus }.a11y((if (kind.isNotEmpty()) "$kind: " else "") + title + (badge?.let { ", $it" } ?: "") + (progress?.let { ", ${(it * 100).toInt()}% watched" } ?: ""))
            .width(Dims.posterW * LocalCardScale.current * wf).height(Dims.posterH * LocalCardScale.current).let { if (widen && focused) it.probe("widecard") else it }.let { if (focused) it.probe("focusedcard") else it }
            .graphicsLayer { wobble?.let { rotationZ = it.value } }
            .focusRing(focused, minOf(t.cardRadius, 12.dp), t.focusScale),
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
            val own = rememberImageResult(image, ImgSpec.POSTER)
            // 1.24.1: the TV service often lists a new movie before it has a poster. Then TMDB's poster, as the
            // title page already does; asked only for cards on screen with no poster of their own.
            val alt = if (own.gone && tmdb != null) rememberTmdbPoster(tmdb) else null
            val img = own.image ?: alt
            val wash = if (img == null) rememberImage(fallback, ImgSpec.WASH) else null
            // Final check 1.17 M4: once the Pills card widens, its face has the title, badge and bar; the poster's own
            // (the no-art title tile above all) stays out from under it, so nothing shows twice.
            val wideFace = widen && wf > 1.05f
            if (wideFace) { /* the wide face below covers the card */ }
            else if (img != null) {
                Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                if (wash != null) Image(wash, null, contentScale = ContentScale.Crop, alpha = 0.7f, modifier = Modifier.fillMaxSize())
                // No poster (or still loading): the title on a quiet tile, never a blank box.
                // With a progress bar the title stops above it (it never runs under the bar).
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(t.tileFocused.copy(alpha = if (wash != null) 0.3f else t.tileFocused.alpha), t.tile))).padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = if (progress != null) 30.dp else 12.dp), contentAlignment = Alignment.BottomStart) {
                    Text(title, color = t.text, fontSize = 20.sp, fontWeight = t.titleWeight, fontFamily = t.font, maxLines = if (progress != null) 3 else 4, overflow = TextOverflow.Ellipsis, lineHeight = 24.sp)
                }
            }
            if (badge != null && !wideFace) {
                Box(
                    Modifier.align(Alignment.TopStart).padding(8.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xD9000000))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) { Text(badge, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 1, softWrap = false) }
            }
            if (progress != null && !wideFace) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000)))).padding(start = 10.dp, end = 10.dp, top = 18.dp, bottom = 10.dp)) {
                    ProgressLine(progress, Modifier.fillMaxWidth())
                }
            }
            // Clean pills: a round play button on the focused poster.
            if (t.playGlyph) PlayGlyph(focused)
            if (wideFace) WideFace(title, badge, info, fallback ?: image, image, progress, (wf - 1f).coerceIn(0f, 1f), tmdb)
            PawSwipe(focused)
        }
    }
}

/** 1.24.1: TMDB's poster for [ref] (one lookup, shared with the title page's), or null without a key or poster. */
@Composable
private fun rememberTmdbPoster(ref: TmdbRef): androidx.compose.ui.graphics.ImageBitmap? {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val hasKey = remember { me.proctor.shieldplayer.Tmdb.hasKey(ctx) }
    val d = rememberTmdb(ref.tv, ref.id, ref.title, ref.year, ready = hasKey)
    return rememberImage(me.proctor.shieldplayer.Tmdb.poster(d?.poster, LocalAppLight.current), ImgSpec.POSTER)
}

/** The widened Pills card's face: landscape art, the title, the S:E chip and one line of info, fading in. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.WideFace(title: String, badge: String?, info: String?, art: String?, poster: String?, progress: Float?, alpha: Float, tmdb: TmdbRef?) {
    val t = theme
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val hasKey = remember { me.proctor.shieldplayer.Tmdb.hasKey(ctx) }
    val d = rememberTmdb(tmdb?.tv == true, tmdb?.id, tmdb?.title ?: title, tmdb?.year, ready = hasKey && tmdb != null)
    val light = LocalAppLight.current
    val host = LocalCaptionHost.current
    val face = me.proctor.shieldplayer.Looks.wideFace(d?.takeIf { it.backdropTextless }?.backdrop?.let { me.proctor.shieldplayer.Tmdb.backdrop(it, light) },
        me.proctor.shieldplayer.Tmdb.logo(d?.logo), art, captionBelow = host != null)
    val logo = rememberImage(face.logo, ImgSpec.CLEARLOGO)
    // A logo still loading (or failing) falls back to our title, so the face never goes without one it promised.
    val showText = face.textTitle || (face.logo != null && logo == null)
    androidx.compose.runtime.SideEffect { host?.invoke(showText || logo != null) }
    val back = rememberImage(face.art, if (face.art == poster) ImgSpec.POSTER else ImgSpec.BACKDROP)
    // Opaque underneath (tileFocused can be translucent), so nothing of the poster shows through.
    Box(Modifier.matchParentSize().background(t.tileFocused.copy(alpha = 1f)).graphicsLayer { this.alpha = alpha }) {
        if (back != null) Image(back, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.3f to Color.Transparent, 1f to Color(0xE6000000))))
        Column(Modifier.align(Alignment.BottomStart).padding(start = 12.dp, end = 12.dp, bottom = if (progress != null) 26.dp else 12.dp)) {
            badge?.let { Text(it, color = t.onAccent, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 1,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(t.accent).padding(horizontal = 7.dp, vertical = 1.dp)) }
            Spacer(Modifier.height(4.dp))
            if (logo != null && !showText) Image(logo, title, contentScale = ContentScale.Fit, alignment = Alignment.BottomStart, modifier = Modifier.height(44.dp).fillMaxWidth(0.7f))
            else if (showText) Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 22.sp)
            info?.let { Text(it, color = Color.White.copy(alpha = 0.85f), fontSize = 16.sp, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        if (progress != null) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 10.dp)) { ProgressLine(progress, Modifier.fillMaxWidth()) }
    }
}

/** Light mode: no animation. */
val LocalAppLight = androidx.compose.runtime.compositionLocalOf { false }

// ---------------------------------------------------------------- billboard

/** The top of every browse screen: details of whatever is focused (Netflix-style details before you press play). */
@Composable
fun Billboard(state: AppState, tile: Tile?, row: BrowseRow?, modifier: Modifier = Modifier, height: androidx.compose.ui.unit.Dp = 196.dp) {
    val t = theme
    Box(modifier.fillMaxWidth().height(height).clipToBounds()) {
        Crossfade(targetState = tile, animationSpec = tween(220), label = "billboard") { tl ->
            when {
                tl == null -> SchedUi.info?.let { SchedBillboard(it, compact = height < 150.dp) } ?: Box(Modifier.fillMaxSize())
                height < 150.dp -> CompactBillboard(state, tl)
                else -> when (tl) {
                is Tile.Live -> LiveBillboard(state, tl, row)
                is Tile.Film -> FilmBillboard(tl)
                is Tile.Series -> SeriesBillboard(tl)
                }
            }
        }
        if (height >= 150.dp) Hints("OK" to "Open", "Hold OK" to "Options", modifier = Modifier.align(Alignment.BottomEnd).padding(end = LocalGutter.current, bottom = 8.dp))
    }
}

/** The info panel when space is tight: kicker, title and one line of details. */
@Composable
private fun CompactBillboard(state: AppState, tile: Tile) {
    val t = theme
    val (kicker, title, meta) = when (tile) {
        is Tile.Live -> Triple("Live", tile.channel.name, state.guide.nowNext(tile.channel, System.currentTimeMillis() / 1000)?.now?.title ?: "")
        is Tile.Film -> Triple("Movie", tile.movie.title, listOfNotNull(tile.movie.year?.toString(), tile.movie.rating?.let { "\u2605 %.1f".format(it) },
            (tile.resume ?: state.resumeByMovie[tile.movie.id])?.let { "${formatDuration(it.durationMs - it.positionMs)} left" }).joinToString("   \u00B7   "))
        is Tile.Series -> Triple("Show", tile.show.title, listOfNotNull(tile.show.year?.toString(), tile.show.genre, state.newEpisodeCounts[tile.show.id]?.let { "$it new" }).joinToString("   \u00B7   "))
    }
    Column(Modifier.fillMaxSize().padding(start = LocalGutter.current, end = 340.dp, top = 6.dp)) {
        Kicker(kicker)
        Row(verticalAlignment = Alignment.Bottom) {
            TitleText(title, size = TvType.rowTitle)
            if (meta.isNotBlank()) { Spacer(Modifier.width(14.dp)); TvText(meta, color = t.textMuted, size = TvType.small, maxLines = 1) }
        }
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
    Row(Modifier.fillMaxSize().padding(start = LocalGutter.current, end = LocalGutter.current, top = 4.dp), verticalAlignment = Alignment.Top) {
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
                TvText(if (state.guide.firstLoad) "Loading the guide\u2026" else "No guide information for this channel", color = t.textMuted.copy(alpha = 0.8f))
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
        Row(Modifier.fillMaxSize().padding(start = LocalGutter.current, end = LocalGutter.current, top = 4.dp)) {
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
        Column(Modifier.fillMaxHeight().widthIn(max = 560.dp).padding(start = LocalGutter.current, top = 10.dp)) {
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
    // 1.15: Hold OK > Feeds (3) on a channel the provider carries more than once.
    var feedsFor by remember { mutableStateOf<me.proctor.shieldplayer.FeedGroup?>(null) }
    feedsFor?.let { g -> val live = tile as Tile.Live; return FeedPicker(state, g, live.channel.name, null,
        onChoose = { id -> state.feeds.setPick(g, id); state.showToast(if (id == null) "Automatic: best known feed" else "Saved: ${g.members.firstOrNull { it.streamId == id }?.name ?: "that feed"} plays for this channel"); onDismiss() },
        onTest = null, // Settings > Advanced (1.17 cuts)
        onDismiss = { feedsFor = null }) }
    // 1.16.2 (L3): Hide this section asks first, like every other entry point (spec 1.14).
    var hideAsk by remember { mutableStateOf<Pair<Char, String>?>(null) }
    hideAsk?.let { (kind, name) -> return HideSectionDialog(name, when (kind) { 'l' -> "Live"; 'm' -> "Movies"; else -> "Shows" }) { yes ->
        hideAsk = null; if (yes) { onDismiss(); state.hideSection(kind, name) } } }
    BackHandler { onDismiss() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    // 1.22.2: the same quiet pop-out as the row jump list (no slab): the title as the heading, plain text actions.
    val title = when (tile) { is Tile.Live -> tile.channel.name; is Tile.Film -> tile.movie.title; is Tile.Series -> tile.show.title }
    QuietPanel(title, Modifier.trapFocus().probe("holdok"), strong = true) {
            // Review 1.22.2 A-S6: it scrolls, so the last action ("Jump to a row, view…") is always reachable.
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val actions = ArrayList<Pair<String, () -> Unit>>()
                state.profile?.let { p -> TvText("Profile: ${p.name}", color = Color(state.profileColor(p)), size = TvType.small, modifier = Modifier.padding(start = 14.dp, bottom = 4.dp)) }
                if (state.isMissing(tile)) actions += when (tile) {
                    is Tile.Live -> "Remove from Favorites" to { state.toggleFavorite(tile.channel); onDismiss() }
                    is Tile.Film -> "Remove from My Movies" to { state.toggleMyList(tile); onDismiss() }
                    is Tile.Series -> "Remove from My Shows" to { state.toggleMyList(tile); onDismiss() }
                } else when (tile) {
                    is Tile.Live -> {
                        actions += "Watch" to { onDismiss(); state.open(tile, row) }
                        actions += (if (state.isFavorite(tile.channel.streamId)) "Remove from Favorites" else "Add to Favorites") to {
                            state.toggleFavorite(tile.channel); onDismiss()
                        }
                        // 1.40.1: reorder the Favorite Channels row (saved per profile, synced; the guide's Favorites follows).
                        if (row.id == AppState.FAVORITES) state.favoriteMoves(tile.channel).forEach { m ->
                            actions += m.label to { state.moveFavorite(tile.channel, m); onDismiss() }
                        }
                        actions += "Show in Guide" to { onDismiss(); state.openGuide(state.screen, tile.channel.streamId) }
                        state.feeds.groupOf(tile.channel.streamId)?.let { g -> actions += "Feeds (${g.size})" to { feedsFor = g } }
                    }
                    is Tile.Film -> {
                        actions += "Details" to { onDismiss(); state.openDetails(tile) }
                        actions += (if (state.inMyList(tile)) "Remove from My Movies" else "Add to My Movies") to { state.toggleMyList(tile); onDismiss() }
                        actions += "Play from the beginning" to { onDismiss(); state.playVod(VodItem.Film(tile.movie), 0) }
                        if (state.inContinueWatching(tile)) actions += "Remove from Continue Watching" to { state.dismissContinue(tile); onDismiss() }
                    }
                    is Tile.Series -> {
                        actions += "Details" to { onDismiss(); state.openDetails(tile) }
                        actions += (if (state.inMyList(tile)) "Remove from My Shows" else "Add to My Shows") to { state.toggleMyList(tile); onDismiss() }
                        if (state.inContinueWatching(tile)) actions += "Remove from Continue Watching" to { state.dismissContinue(tile); onDismiss() }
                    }
                }
                // 1.14: a tile in a provider section can hide the whole section (Settings > Hidden brings it back).
                row.section?.let { sec -> actions += "Hide this section" to { hideAsk = sec } }
                if (tile is Tile.Live && !tile.channel.streamId.startsWith(AppState.MISSING)) actions += "Hide this channel" to { onDismiss(); state.hideChannel(tile.channel) }
                row.rowKey?.let { key ->
                    if (key in state.homePins) actions += "Unpin this row" to { state.unpinRow(key); onDismiss() }
                    else actions += "Pin this row here" to { state.pinRow(key, state.rowsCached(me.proctor.shieldplayer.Tab.HOME).indexOfFirst { it.rowKey == key }.coerceAtLeast(0)); state.showToast("Pinned: it stays here"); onDismiss() }
                }
                if (state.profiles.size > 1) actions += "Switch profile" to { onDismiss(); state.profileSwitcher = true }
                // 1.21 basic-remote audit: View options (sort, card size, grid) was Menu only. "Jump to a row" becomes
                // "Jump to a row, view…": the View panel, which has Jump to a row at its top (no extra item).
                // Review 1.21 S2: offered only where the rows screen handles it (not Sports Now, not Search).
                val tabHere = (state.screen as? me.proctor.shieldplayer.Screen.Browse)?.tab
                if (tabHere != null && tabHere != Tab.SPORTS) actions += "Jump to a row, view\u2026" to { onDismiss(); state.viewOptionsAsk = true }
                actions.forEachIndexed { i, (label, act) ->
                    QuietItem(label, onClick = act, modifier = Modifier.let { if (i == 0) it.focusRequester(first) else it }.probe("holdok:$label"))
                }
            }
    }
}

// ---------------------------------------------------------------- rows

/** 1.31: a row's focusable keys: its tiles, or its own cards (Coming Up, Leagues). */
internal fun BrowseRow.keys(): List<String> = if (cards.isNotEmpty()) cards else tiles.map { it.key }

internal fun resolve(key: String?, rows: List<BrowseRow>): Triple<Int, Int, String>? {
    if (rows.isEmpty() || rows.all { it.keys().isEmpty() }) return null
    if (key != null) {
        val rowId = key.substringBefore('|')
        val tileKey = key.substringAfter('|')
        val r = rows.indexOfFirst { it.id == rowId }
        if (r >= 0) {
            val ks = rows[r].keys()
            val i = ks.indexOf(tileKey)
            if (i >= 0) return Triple(r, i, key)
            if (ks.isNotEmpty()) { // the tile left this row: nearest neighbour in the same row
                val j = 0
                return Triple(r, j, "${rows[r].id}|${ks[j]}")
            }
        }
        rows.forEachIndexed { ri, row -> // same item in another row
            val i = row.keys().indexOf(tileKey)
            if (i >= 0) return Triple(ri, i, "${row.id}|$tileKey")
        }
    }
    val r = rows.indexOfFirst { it.keys().isNotEmpty() }
    return Triple(r, 0, "${rows[r].id}|${rows[r].keys()[0]}")
}

/** 1.49.2: where focus goes when a sports row's focused card, or the row, is in [old] and not in [new]; null when it's still there, or focus is elsewhere. */
internal fun sportsHandOff(focusRow: String?, focusKey: String?, onAll: Boolean, old: List<BrowseRow>, new: List<BrowseRow>): String? {
    if (focusRow == null || focusRow !in SPORTS_ROWS && focusRow != "home:featured") return null
    fun first(r: BrowseRow) = r.keys().firstOrNull()?.let { "${r.id}|$it" }
    val at = old.indexOfFirst { it.id == focusRow }.takeIf { it >= 0 } ?: return null
    val row = new.firstOrNull { it.id == focusRow }?.takeIf { it.keys().isNotEmpty() }
    if (row == null) {
        val left = new.associateBy { it.id }
        return (old.drop(at + 1) + old.take(at).reversed()).firstNotNullOfOrNull { o -> left[o.id]?.let(::first) }
    }
    val key = focusKey?.takeIf { !onAll && it.substringBefore('|') == focusRow }?.substringAfter('|') ?: return null
    if (key in row.keys()) return null
    return "$focusRow|" + row.keys()[old[at].keys().indexOf(key).coerceIn(0, row.keys().size - 1)]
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
    /** Items after the rows (search's where-to-watch sections). After, so row indexes stay what restore expects. */
    footer: (androidx.compose.foundation.lazy.LazyListScope.() -> Unit)? = null,
    /** 1.17: a Look's Home hero, as the list's first item (it scrolls away when focus goes down into the rows). */
    header: (@Composable () -> Unit)? = null,
    /** True while focus is in the header: the list then scrolls back to the very top instead of pivoting. */
    headerFocused: () -> Boolean = { false },
    /** Where the focused row's cards sit below the top of the rows (1.22: the pinned hero puts the row's title at the top). */
    anchor: Dp = RowPeek.ANCHOR,
    /** 1.31: focus went to one of a row's own cards (Coming Up, Leagues), not a tile. */
    onFocusCard: () -> Unit = {},
) {
    val off = if (header != null) 1 else 0
    var focusTarget by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(restoreToken, state.rowsVersion) {
        if (!restoreOnEnter && restoreToken == 0) return@LaunchedEffect
        val (r, i, key) = resolve(ui.focusKey, rows) ?: return@LaunchedEffect
        val col = ui.column
        if (col.layoutInfo.visibleItemsInfo.none { it.index == r + off }) col.scrollToItem(r + off)
        val rowState = ui.rows.getOrPut(rows[r].id) { LazyListState() }
        withFrameNanos { }
        if (rowState.layoutInfo.visibleItemsInfo.none { it.index == i }) rowState.scrollToItem(i)
        withFrameNanos { }
        focusTarget = key
    }
    val pivot = rememberFitPivotSpec(anchor)
    val spec = if (header == null) pivot else remember(pivot) { HeaderAwareSpec(pivot, ui.column, headerFocused) }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec) {
        // Review 1.19 D3, then review B N1 and N2: once the list has scrolled past the first row, what's left of the row
        // above the focused one (a sliver under the nav) fades out. It's a mask on the rows themselves, so it blends
        // into whatever is behind them (the Cinematic art or the page), never a dark strip; and it covers only the space
        // above the focused row, never its own title. Read in the layer and draw lambdas only (no recomposition).
        fun topFade(maxPx: Float): Float {
            val list = ui.column
            if (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0) return 0f
            val id = ui.focusKey?.substringBefore('|') ?: return 0f
            val idx = rows.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.plus(off) ?: return 0f
            val info = list.layoutInfo
            val first = info.visibleItemsInfo.firstOrNull() ?: return 0f
            if (first.index >= idx) return 0f // the focused row is the top one: nothing above it shows
            val item = info.visibleItemsInfo.firstOrNull { it.index == idx } ?: return 0f
            return (item.offset - info.viewportStartOffset).toFloat().coerceIn(0f, maxPx)
        }
        LazyColumn(state = ui.column, modifier = modifier.fillMaxSize()
            .graphicsLayer { compositingStrategy = if (topFade(TOP_FADE.toPx()) > 0f) androidx.compose.ui.graphics.CompositingStrategy.Offscreen else androidx.compose.ui.graphics.CompositingStrategy.Auto }
            .drawWithContent {
                drawContent()
                val h = topFade(TOP_FADE.toPx())
                if (UiProbe.on) UiProbe.values["topfade"] = h.toString()
                if (h > 0f) drawRect(Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black, startY = 0f, endY = h),
                    size = androidx.compose.ui.geometry.Size(size.width, h), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
            }, contentPadding = PaddingValues(bottom = 240.dp)) {
            if (header != null) item(key = "look:header") { header() }
            items(rows, key = { it.id }) { row ->
                if (row.cards.isNotEmpty()) CardsRow(state, ui, row, focusTarget, onRestored = { focusTarget = null }, onFocused = onFocusCard)
                else OneRow(state, ui, row, focusTarget, onRestored = { focusTarget = null }, onFocusTile = onFocusTile, onOptions = onOptions)
            }
            footer?.invoke(this)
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
    val z = LocalUiSize.current // 1.19: Compact rows sit closer, with a slightly smaller title
    val gutter = LocalGutter.current
    // Looks whose hero names the focused title (Cinematic, Library rail): Prime Video's spacing, dimmed titles.
    val landscape = LocalLandscapeRows.current
    // Review 1.22.2 B-S5: one card design per row, landscape only when its titles have landscape art.
    val rowWide = landscape && LocalRowLandscape.current(row)
    // 1.22.2 (Prime Video): with focus in another row, this row's title is dimmed, so the focused row leads and the
    // next one reads as a peek. Nothing is dimmed while focus is on the hero or the nav.
    // Read in the layer only, so a focus move redraws the titles without recomposing the rows.
    Column(Modifier.onFocusChanged {
        hasFocus = it.hasFocus
        if (it.hasFocus) ui.focusRow = row.id else if (ui.focusRow == row.id) ui.focusRow = null
    }.padding(bottom = z.rowBottom).probe("row:${row.id}")) {
        Row(Modifier.fillMaxWidth().padding(start = gutter, end = gutter, top = z.rowTitleTop).probeFull("rowtitle:${row.id}")
            .graphicsLayer { alpha = if (landscape && ui.focusRow != null && ui.focusRow != row.id) 0.5f else 1f }, verticalAlignment = Alignment.CenterVertically) {
            // 1.20 minimal pass: Compact row titles a step smaller and lighter (20 sp semibold, slightly muted), so the
            // posters lead; Comfortable keeps 1.18's 24 sp title.
            RowTitle(row.title)
            if (row.isNew) { Spacer(Modifier.width(10.dp)); NewBadge() }
            // A small vector pin (1.17: no emoji) on rows pinned to their place.
            if (row.rowKey != null && row.rowKey in state.homePins) me.proctor.shieldplayer.ui.looks.LookIconView(me.proctor.shieldplayer.ui.looks.LookIcon.PIN, t.textMuted, 18.dp, Modifier.padding(start = 10.dp))
            // Learned rows say why they're here.
            row.why?.let { TvText("   $it", color = t.textMuted, size = TvType.small, maxLines = 1) }
            Spacer(Modifier.weight(1f))
        }
        // Review 1.22.2 B-S4: on Cinematic and Library rail a poster row uses Compact's poster (104 x 156 at M) in both
        // Sizes, so the next row still peeks in under a Comfortable hero; Comfortable's extra size goes to landscape cards.
        val posterScale = if (landscape && !rowWide && row.id !in LocalWideRows.current) LocalCardScale.current / z.cardBase * UiSizes.COMPACT.cardBase else LocalCardScale.current
        CompositionLocalProvider(LocalBringIntoViewSpec provides rememberPivotSpec(gutter), LocalCardScale provides posterScale) {
            LazyRow(
                state = rowState,
                // Review 1.19 D4: Clean pills' focus scale and widened card need more room under the row title.
                contentPadding = PaddingValues(start = gutter, end = 160.dp, top = if (t.widenOnFocus) maxOf(z.rowCardTop, 12.dp) else z.rowCardTop, bottom = z.rowCardBottom),
                modifier = Modifier.probeFull("rowcards:${row.id}"),
                // 1.22.2: landscape cards sit an even 14 dp apart (Prime Video's 20 px at 1600), posters keep 20.
                horizontalArrangement = Arrangement.spacedBy(if (landscape) z.cardGap else Dims.gap),
            ) {
                itemsIndexed(row.tiles, key = { _, tile -> tile.key }) { idx, tile ->
                    val key = "${row.id}|${tile.key}"
                    val requester = remember { FocusRequester() }
                    // Review B N7 found Movies and Shows opening with nothing focused at font scale 1.15: the one request
                    // could land before the card was ready and be dropped. It's asked again each frame (up to 20) until
                    // the card reports focus.
                    var gotFocus by remember(key) { mutableStateOf(false) }
                    if (key == focusTarget) {
                        LaunchedEffect(key) {
                            for (i in 0 until 20) { runCatching { requester.requestFocus() }; withFrameNanos { }; if (gotFocus) break }
                            onRestored()
                        }
                    }
                    // 1.22.2 (owner: the pop-out "doesnt match our astetic"): Left on a row's first card no longer opens the
                    // row jump list. It stays put (the key is used up, so focus never escapes sideways); side-menu layouts
                    // still move into their menu. Jump to a row is in Hold OK ("Jump to a row, view…") and the Menu key.
                    val mod = Modifier.focusRequester(requester).let { m -> if (idx == 0 && !LocalSideMenu.current) m.onPreviewKeyEvent { ev ->
                        ev.key == androidx.compose.ui.input.key.Key.DirectionLeft } else m }
                    val focused = {
                        gotFocus = true
                        ui.focusKey = key; ui.onAllSports = false; onFocusTile(tile, row)
                        if (UiProbe.on) UiProbe.values["home-focus-row"] = row.id
                        Unit
                    }
                    val longPress = { state.runAfterOkUp { onOptions(tile, row) } }
                    // 1.17 (UX review #3): OK plays at once on Continue Watching, Featured and New Episodes.
                    val ok = { if (me.proctor.shieldplayer.Looks.playsOnOk(row.id)) state.playNow(tile, row) else state.open(tile, row) }
                    val lookup = row.id in LocalWideRows.current
                    RowTile(state, tile, row, wide = (rowWide || lookup) && tile !is Tile.Live, lookup = lookup, landscape = landscape, mod = mod, ok = ok, longPress = longPress, focused = focused)
                }
                // Review 1.22.2 B-S8: the sports rows end in a way into Sports Now (OK), with Back to here.
                if (row.id in SPORTS_ROWS) item(key = "sports:all") { AllSportsCard(onFocused = { ui.onAllSports = true }) { state.openSports(state.screen) } }
            }
        }
    }
}

@Composable
internal fun RowTitle(title: String) {
    val t = theme
    val z = LocalUiSize.current
    if (z.compact) androidx.tv.material3.Text(title, color = t.text.copy(alpha = 0.92f), fontSize = z.rowTitle, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        fontFamily = t.font, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    else TitleText(title, size = z.rowTitle)
}

/** 1.47: Grid and List show the Featured title as a card like the others, and only when no other row has it. */
internal fun featuredOnce(rows: List<BrowseRow>): List<BrowseRow> {
    val f = rows.firstOrNull { it.id == "home:featured" } ?: return rows
    val left = f.tiles.filter { t -> rows.none { r -> r !== f && r.tiles.any { it.key == t.key } } }
    return rows.mapNotNull { if (it !== f) it else if (left.isEmpty()) null else f.copy(tiles = left) }
}

/** One title or channel as a card: the same card in the rows and (1.47) in the grid. [landscape]: a hero above names the focused title. */
@Composable
internal fun RowTile(state: AppState, tile: Tile, row: BrowseRow, wide: Boolean, lookup: Boolean, landscape: Boolean, mod: Modifier, ok: () -> Unit, longPress: () -> Unit, focused: () -> Unit,
    featured: Boolean = row.id == "home:featured") {
    RankedSlot(LocalRanks.current[tile.key]?.takeIf { row.id == TOP10_ROW || row.id.endsWith(":top10") }, start = wide) {
    if (featured) FeaturedCard(state, tile, mod, onClick = ok, onFocused = focused)
    else if (wide) me.proctor.shieldplayer.ui.looks.LandscapeCard(state, tile, isNew = row.id == AppState.NEW_EPISODES, onClick = ok, onLongClick = longPress, modifier = mod, onFocused = focused, lookup = lookup)
    else when (tile) {
        is Tile.Live -> ChannelCard(
            channel = tile.channel,
            isFavorite = state.isFavorite(tile.channel.streamId),
            onClick = { state.open(tile, row) },
            onLongClick = longPress,
            modifier = mod,
            onFocused = focused,
            overlay = state.gameTeams[tile.channel.streamId]?.takeIf { row.id.endsWith(":teams") }?.let { key -> { GameBadge(state, key, tile.channel) } }
                ?: if (tile.channel.streamId in state.newChannelIds) ({ NewBadge(Modifier.align(Alignment.TopStart).padding(8.dp)) }) else null,
        )
        is Tile.Film -> PosterTitled(tile.movie.title) { PosterCard(
            info = listOfNotNull(tile.movie.year?.toString(), (tile.resume ?: state.resumeByMovie[tile.movie.id])?.let { me.proctor.shieldplayer.Looks.timeLeft(it.positionMs, it.durationMs) }
                ?: tile.movie.rating?.let { "\u2605 %.1f".format(it) }).joinToString(" \u00B7 ").ifEmpty { null },
            kind = "Movie",
            title = tile.movie.title,
            image = tile.movie.poster,
            tmdb = TmdbRef(false, tile.movie.tmdb, tile.movie.title, tile.movie.year),
            badge = if (tile.movie.id in state.watchedMovieIds) "\u2713 Watched" else null,
            progress = (tile.resume ?: state.resumeByMovie[tile.movie.id])?.progress,
            onClick = ok,
            onLongClick = longPress,
            modifier = mod,
            onFocused = focused,
        ) }
        is Tile.Series -> PosterTitled(tile.show.title) { PosterCard(
            kind = "Show",
            title = tile.show.title,
            image = tile.show.cover,
            fallback = tile.show.backdrop,
            tmdb = TmdbRef(true, tile.show.tmdb, tile.show.title, tile.show.year),
            info = listOfNotNull(tile.show.year?.toString(), (tile.resume ?: state.resumeByShow[tile.show.id])?.let { me.proctor.shieldplayer.Looks.timeLeft(it.positionMs, it.durationMs) }
                ?: tile.show.genre?.split(',')?.firstOrNull()?.trim()).joinToString(" \u00B7 ").ifEmpty { null },
            // 1.22.2: no S1:E3 label on the card where the hero shows it for the focused card (review A-S5:
            // Clean pills has no such hero and keeps it); the bar stays.
            badge = state.newEpisodeCounts[tile.show.id]?.let { "\u2605 $it new" }
                ?: (if (landscape) null else (tile.resume ?: state.resumeByShow[tile.show.id])?.label)
                ?: if (state.showFullyWatched(tile.show)) "\u2713 Watched" else null, // 1.17: a fully watched show says so
            progress = (tile.resume ?: state.resumeByShow[tile.show.id])?.progress,
            onClick = ok,
            onLongClick = longPress,
            modifier = mod,
            onFocused = focused,
        ) }
    }
    }
}

internal val SPORTS_ROWS = setOf("home:sports", "home:teams", "live:sports", "live:teams")

/** The last card of a sports row: "All sports now", opening Sports Now. A channel card's size, quiet. */
@Composable
internal fun AllSportsCard(modifier: Modifier = Modifier, onFocused: () -> Unit = {}, onClick: () -> Unit) {
    val t = theme
    val shape = RoundedCornerShape(minOf(t.cardRadius, 12.dp))
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused) { if (focused) onFocused() }
    Card(onClick = onClick, modifier = modifier.onFocusChanged { focused = it.hasFocus }.a11y("All sports now").width(t.cardWidth * LocalChannelScale.current).height(t.cardHeight * LocalChannelScale.current)
        .focusRing(focused, minOf(t.cardRadius, 12.dp), t.focusScale).probe("allsports"),
        shape = CardDefaults.shape(shape), colors = CardDefaults.colors(containerColor = t.tile, focusedContainerColor = t.tileFocused),
        scale = CardDefaults.scale(focusedScale = t.focusScale),
        border = CardDefaults.border(focusedBorder = Border(BorderStroke(0.dp, Color.Transparent), shape = shape)),
        glow = CardDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp))) {
        Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.CenterStart) {
            Text("All sports now \u203A", color = t.text, fontSize = TvType.body, fontWeight = FontWeight.SemiBold, fontFamily = t.font, maxLines = 2)
        }
    }
}

// ---------------------------------------------------------------- screen

@Composable
fun BrowseScreen(state: AppState, tab: Tab) {
    if (tab == Tab.SPORTS) { SportsNowScreen(state); return }
    val t = theme
    val ui = state.browseUi(tab)
    // 1.22.2: kept per tab (AppState.rowsCached), so a tab switch back draws its rows at once; the others are built ahead
    // off the main thread once this screen is up.
    val kept = remember(tab, state.rowsVersion, state.favorites, state.recents, state.resume, state.guide.data, state.guide.shiftHours, state.rowsKeptTick) { state.rowsCached(tab) }
    // Review 1.22.2 B-B1: this minute's sports rows (Your Teams, Sports Now) go in as the screen shows, never kept.
    val rows = remember(kept, state.sportsVersion, state.schedVersion, tab) { state.withSports(tab, kept) }
    LaunchedEffect(tab, state.rowsVersion) { state.sportsBack() }
    // 1.31: Coming Up and the Leagues row, while Live is on screen (ESPN answers are cached an hour or six).
    if (tab == Tab.LIVE) LaunchedEffect(state.guide.data) { while (true) { state.schedKick(); kotlinx.coroutines.delay(5 * 60_000L) } }
    // Review 1.22.2 B-B1: the other tabs are rebuilt ahead whenever anything their rows read changes (not only rowsVersion).
    LaunchedEffect(tab, state.rowsVersion, state.favorites, state.recents, state.resume, state.guide.data, state.guide.shiftHours) { state.prewarmRows(tab) }
    var focused by remember { mutableStateOf<Pair<Tile, BrowseRow>?>(null) }
    var menu by remember { mutableStateOf<Pair<Tile, BrowseRow>?>(null) }
    var restoreToken by remember { mutableIntStateOf(0) }
    val barFocus = remember { FocusRequester() }

    var barHasFocus by remember { mutableStateOf(false) }
    // Focus the viewer moved to the tabs is final: a restore a closing menu or panel asked for before it is off (Grid and
    // List). Focus Android puts there for a moment as the menu goes isn't the viewer's ([BrowseUi.hold]).
    remember(ui) { ui.leftToken = -1 }
    fun barFocused(has: Boolean) { barHasFocus = has; if (has && ui.viewers()) { ui.leftToken = restoreToken; ui.onPage = false }; if (UiProbe.on) UiProbe.values["bar-has"] = "$has" }
    val pageFocus = remember { BooleanArray(1) } // anything on this screen: the tabs, the page, a menu or a panel over it
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // Back from the rows jumps to the tab bar (no scrolling all the way up); Back on the bar goes Home, then exits.
    // The decision per layout lives in HomeNav (tested): no layout may trap the viewer.
    var confirmExit by remember { mutableStateOf(false) }
    val layout = state.layout
    val guideHome = tab == Tab.HOME && layout == me.proctor.shieldplayer.LayoutStyle.GUIDE
    BackHandler(enabled = menu == null && !confirmExit && !guideHome) {
        when (me.proctor.shieldplayer.HomeNav.back(layout, tab, barHasFocus)) {
            me.proctor.shieldplayer.HomeNav.Back.FOCUS_MENU -> {
                ui.left++; ui.leftToken = restoreToken; ui.onPage = false
                scope.launch { (if (state.viewOptions("browse:${tab.name}").mode != "rows") ui.grid else ui.column).scrollToItem(0) }
                runCatching { barFocus.requestFocus() }
                if (UiProbe.on) UiProbe.values["back"] = "tabs"
            }
            me.proctor.shieldplayer.HomeNav.Back.GO_HOME -> state.go(Tab.HOME)
            me.proctor.shieldplayer.HomeNav.Back.CONFIRM_EXIT -> confirmExit = true // asks before leaving
            me.proctor.shieldplayer.HomeNav.Back.OPEN_MENU -> {}
        }
    }

    // Guide as Home: the guide's grid replaces Home.
    if (guideHome) {
        // The guide is Home here and has no tab bar: Back at "now" (or Menu) opens the Home menu, and Back on the
        // menu asks to exit (recheck-1.8.1 N-H4: it used to go straight to the exit prompt, trapping the viewer).
        var homeMenu by remember { mutableStateOf(false) }
        var refocus by remember { mutableIntStateOf(0) }
        Box(Modifier.fillMaxSize()) {
            GuideScreen(state, me.proctor.shieldplayer.Screen.Guide(me.proctor.shieldplayer.Screen.Browse(Tab.LIVE)),
                onBack = { if (me.proctor.shieldplayer.HomeNav.back(layout, tab, homeMenu) == me.proctor.shieldplayer.HomeNav.Back.OPEN_MENU) homeMenu = true else confirmExit = true },
                onMenu = { if (me.proctor.shieldplayer.HomeNav.menuKey(layout, tab) == me.proctor.shieldplayer.HomeNav.MenuKey.HOME_MENU) homeMenu = true },
                refocus = refocus)
            if (homeMenu && !confirmExit) GuideHomeMenu(state,
                onClose = { homeMenu = false; refocus++ },
                onBack = { if (me.proctor.shieldplayer.HomeNav.back(layout, tab, true) == me.proctor.shieldplayer.HomeNav.Back.CONFIRM_EXIT) confirmExit = true })
            if (confirmExit) ExitDialog(onStay = { confirmExit = false; homeMenu = false; refocus++ })
            Toast(state.toast)
        }
        return
    }
    val view = remember(tab, state.rowsVersion) { state.viewOptions("browse:${tab.name}") }
    var viewPanel by remember { mutableStateOf(false) }
    LaunchedEffect(state.viewOptionsAsk) { if (state.viewOptionsAsk) { state.viewOptionsAsk = false; viewPanel = true } }
    // 1.48: the app-wide prompts drawn over this screen (the profile menu with its PIN pad among them).
    fun prompted() = state.profileSwitcher || state.joinAsk != null || state.inviteOffer != null || state.leftoverAsk != null || state.shareLoginsAsk || state.reportUrl != null || state.pregameAsk != null
    fun covered() = menu != null || viewPanel || confirmExit || state.rowJump || prompted()
    // Taken as the screen opens and as anything over it comes or goes: before the old focus is gone and Android gives it away.
    remember(ui, covered()) { ui.hold() }
    // Nothing gave focus back when one of the prompts closed over Grid or List.
    val wasPrompted = remember { BooleanArray(1) }
    LaunchedEffect(prompted()) {
        if (prompted()) wasPrompted[0] = true
        else if (wasPrompted[0]) { wasPrompted[0] = false; if (ui.onPage && state.viewOptions("browse:${tab.name}").mode != "rows") restoreToken++ }
    }
    val svcUi = remember(tab) { ServiceUi() }
    // Home's Top 10 on Netflix row, and (1.20) the "On Netflix" ... service rows on Movies and Shows.
    val (built, ranks) = rememberServiceRows(state, tab, remember(rows, view) { applySort(state, rows, view) }, svcUi)
    // 1.47: Sort covers the service rows too (they're spliced in after the sort); a Top 10 keeps its ranks.
    val shown0 = remember(built, view.sort) { if (view.sort == "default") built else built.map { r -> if (r.id.startsWith("svc:") && !r.id.endsWith(":top10")) applySort(state, listOf(r), view)[0] else r } }
    // 1.17: the Look's shell (nav, Home hero); none only for an older install on Guide-as-Home before it picks a Look.
    val shell = if (state.lookActive) me.proctor.shieldplayer.ui.looks.LookShells.of(state.look) else null
    // 1.17 (owner): the floating expanded card is gone. Cinematic and Library rail have a hero at the top of Home,
    // Movies and Shows that follows focus (Prime Video's TV pattern); Clean pills widens the focused poster.
    val heroPage = shell != null && (tab == Tab.HOME || (shell.heroFollowsFocus && (tab == Tab.MOVIES || tab == Tab.SHOWS)))
    // 1.47: Grid and List (View options) take the page: the nav, the info line and the titles, no hero, in every Look.
    // They used to be ignored wherever a hero showed.
    val gridMode = view.mode != "rows"
    val lookHome = heroPage && !gridMode
    // The hero replaces the Featured card. In Grid and List nothing does, so it stays, unless its title is in another row
    // already (Continue Watching's first show, say).
    val shown = if (lookHome) remember(shown0) { shown0.filter { it.id != "home:featured" } } else if (gridMode) remember(shown0) { featuredOnce(shown0) } else shown0
    // 1.49.2: a game that ends takes its card, or its whole row, out from under the focus. The card now in its place gets it, else the row
    // that was under it. Only when the focus was there: not on the tabs, the hero or a menu, nor once a key is pressed.
    val before = remember(ui) { arrayOf(shown) }
    val handOff = remember(ui, shown) {
        val old = before[0]; before[0] = shown
        if (gridMode || covered()) null else androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { sportsHandOff(ui.focusRow, ui.focusKey, ui.onAllSports, old, shown) }?.also { ui.hold() }
    }
    LaunchedEffect(handOff) { if (handOff != null && !ui.viewers()) { ui.focusKey = handOff; restoreToken++ } }
    val hero = if (lookHome) me.proctor.shieldplayer.ui.looks.rememberHeroState(state, shown0, shell!!.heroRotates && tab == Tab.HOME) else null
    // 1.22: the pinned hero (Prime Video's TV pattern, the default): with focus in the rows the hero stays at the top
    // showing the focused title and the rows scroll under it. Settings > Appearance > "Hero while browsing rows" keeps
    // 1.21's slide-away hero; Clean pills and the classic layouts are as before.
    val pinned = lookHome && shell!!.heroFollowsFocus && state.heroMode == me.proctor.shieldplayer.HeroMode.PINNED
    // The hero follows the focused tile. 1.22 (owner: "its hard to tell what some of these show are movies are - just
    // from album art alone"): its text follows at once; the backdrop (and TMDB's details) waits until the remote rests
    // about 300 ms and no D-pad key is held, so fast scrolling neither flickers nor decodes every card's art.
    // Channels: the pinned hero names the channel and what's on; the slide-away hero leaves them to the rows.
    if (hero != null && shell!!.heroFollowsFocus) LaunchedEffect(focused) {
        val tl = focused?.first ?: return@LaunchedEffect
        if (tl is Tile.Live && !pinned) return@LaunchedEffect
        if (pinned) hero.follow(tl, state) // the slide-away hero (hidden in the rows) follows after the rest, as in 1.21
        kotlinx.coroutines.delay(me.proctor.shieldplayer.Looks.FOLLOW_DEBOUNCE_MS)
        while (me.proctor.shieldplayer.ui.looks.RemoteIdle.keyHeld) kotlinx.coroutines.delay(60)
        if (!pinned) hero.follow(tl, state)
        // Review 1.22 B-N2: a channel has no backdrop; the band keeps the last title's art rather than a stretched logo.
        if (tl !is Tile.Live) hero.followArt(tl)
    }
    val heroFocus = remember { FocusRequester() }
    var heroHasFocus by remember { mutableStateOf(false) }
    // 1.19 (woven hero): focus down in the rows sends the hero away (it slides up under the nav and its art dims), so
    // the rows get the screen; focus back on the hero or the nav brings it back. A menu over the rows
    // (focus in neither) leaves it as it was.
    var rowsHaveFocus by remember { mutableStateOf(false) }
    // 1.20 (owner on 1.19: opening Movies or Shows "pushes the hero up/down and puts the continue watching row at
    // the top"): on Movies and Shows the hero stays while focus is in the first row, at open and after; it slides
    // away only when focus goes to the second row or deeper, and comes back on the first row, the hero or the nav.
    // This replaces 1.19's Comfortable open with the hero away (review C3): Comfortable has a shorter hero on these
    // tabs (UiSizes.shortHero), so a focused first-row poster is whole under it. Home is as in 1.19.
    val svcTab = tab == Tab.MOVIES || tab == Tab.SHOWS
    var heroAway by remember(tab) { mutableStateOf(false) }
    var cameFromAbove by remember(tab) { mutableStateOf(false) }
    val above = heroHasFocus || barHasFocus
    val focusedRowIdx = focused?.second?.id?.let { id -> shown.indexOfFirst { it.id == id } } ?: -1
    LaunchedEffect(rowsHaveFocus, above, focused?.second?.id) {
        when {
            above -> { heroAway = false; cameFromAbove = true }
            rowsHaveFocus && svcTab -> heroAway = focusedRowIdx > 0
            rowsHaveFocus && (cameFromAbove || (focused?.second?.id != null && focused?.second?.id != shown.firstOrNull()?.id)) -> heroAway = true
        }
        if (UiProbe.on) UiProbe.values["hero-away"] = "$heroAway rows=$rowsHaveFocus hero=$heroHasFocus bar=$barHasFocus row=$focusedRowIdx"
    }
    // 1.20: back on the first row of Movies or Shows, the rows go back to where they opened (the hero is back).
    if (svcTab && !gridMode) LaunchedEffect(heroAway, focusedRowIdx == 0) {
        if (!heroAway && rowsHaveFocus && focusedRowIdx == 0 && (ui.column.firstVisibleItemIndex != 0 || ui.column.firstVisibleItemScrollOffset != 0))
            ui.column.animateScrollToItem(0)
    }
    // 1.19: the rows area grows while focus is already scrolling to a row in the smaller one; if that row ended up
    // cut off (seen in Comfortable, where a poster row doesn't fit under the hero), put it at the top once the hero is
    // away. A row already whole is left where the pivot put it.
    // Also after each move while the hero is away.
    LaunchedEffect(heroAway, focused?.second?.id, gridMode) {
        if (!heroAway || gridMode) return@LaunchedEffect
        kotlinx.coroutines.delay(me.proctor.shieldplayer.Looks.HERO_SLIDE_MS + 80L)
        val idx = shown.indexOfFirst { it.id == focused?.second?.id }.takeIf { it >= 0 } ?: return@LaunchedEffect
        val info = ui.column.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.key == shown[idx].id }
        if (item == null || item.offset < info.viewportStartOffset || item.offset + item.size > info.viewportEndOffset) ui.column.animateScrollToItem(idx)
    }
    // 1.18 (a photo from the couch): focus back above the rows (the hero or the nav) puts
    // the rows back where they rest on first load, in every Look, every time; they used to stay scrolled to the last
    // row visited, with that row cut off at the bottom. Menus over the rows don't count (focus isn't above them).
    if (lookHome) LaunchedEffect(heroHasFocus || barHasFocus) {
        if ((heroHasFocus || barHasFocus) && (ui.column.firstVisibleItemIndex != 0 || ui.column.firstVisibleItemScrollOffset != 0))
            ui.column.animateScrollToItem(0)
    }
    // Owner, 1.17: the first time a Continue Watching card is focused, say how to remove it (once per TV).
    val hintCtx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(focused?.second?.id) {
        if (focused?.second?.id == me.proctor.shieldplayer.AppState.CONTINUE && me.proctor.shieldplayer.Prefs.firstTime(hintCtx, "hint_cw_hold_ok")) {
            kotlinx.coroutines.delay(400); state.showToast(CW_HINT)
        }
    }
    val pin = remember(tab) { PinnedHeights() }
    val railW = shell?.railWidth ?: 0.dp
    val side = shell != null && railW > 0.dp
    // Easter egg (1.10): Up Up Down Down Left Right Left Right on Home is a minute of cat mode. Off in Light mode.
    // The watcher only listens; every press still moves focus as usual.
    val codeWatcher = remember { me.proctor.shieldplayer.EasterEggs.CodeWatcher() }
    var catMode by remember { mutableStateOf(false) }
    val eggsOn = tab == Tab.HOME && !state.light
    LaunchedEffect(catMode, eggsOn) { if (catMode) { if (!eggsOn) catMode = false else { kotlinx.coroutines.delay(me.proctor.shieldplayer.EasterEggs.CAT_MODE_MS); catMode = false } } }
    // Living room 1.17 #2: Home opens with the hero and Continue Watching right under it. The rows list keeps its
    // place by the first visible row's key, so when Continue Watching arrived after Top 10 (resume points load a
    // moment after the catalog, and again after a profile or tab switch) it was inserted above the viewport and Down
    // from the hero went into Top 10. While focus isn't in the rows, a new first row puts the list back at the top.
    if (lookHome) LaunchedEffect(ui, shown.firstOrNull()?.id) {
        if (ui.focusKey == null && (focused == null || heroHasFocus) && (ui.column.firstVisibleItemIndex != 0 || ui.column.firstVisibleItemScrollOffset != 0))
            ui.column.scrollToItem(0)
    }
    // A Look's Home opens on the hero's Play button (and comes back to it when it had it).
    val heroTakesFocus = lookHome && shell!!.heroFocusable && tab == Tab.HOME
    if (heroTakesFocus) LaunchedEffect(ui, hero?.current != null) { // and again once a profile switch has filled Home // ui changes when the Look or layout changes: the hero takes focus again
        if (ui.focusKey == null && hero?.current != null) for (i in 0 until 20) { withFrameNanos { }; if (runCatching { heroFocus.requestFocus() }.isSuccess) break }
    }

    // 1.22.2 (Prime Video's spacing): a 68 dp side gutter under a top nav (a side rail keeps 40 after the rail), and
    // where the hero follows focus (Cinematic, Library rail) landscape cards on each row whose titles have the art.
    val landscapeScreen = lookHome && shell?.heroFollowsFocus == true
    // Review 1.22.2 B-S5: each row's card design is decided once while this screen is up (never swapped under the viewer).
    val rowShapes = remember(tab) { HashMap<String, Boolean>() }
    val rowShape: (BrowseRow) -> Boolean = remember(rowShapes) { { r -> rowShapes.getOrPut(r.id) { me.proctor.shieldplayer.CardArt.rowLandscape(r.tiles) } } }
    // And while the remote is idle (never in Light mode), the first titles of each row get their backdrops looked up, so a
    // row can be landscape on the next visit.
    val prefetchCtx = androidx.compose.ui.platform.LocalContext.current
    if ((landscapeScreen || (view.mode == "grid" && view.art == "wide" && tab != Tab.LIVE)) && !state.light) LaunchedEffect(tab, shown) {
        if (me.proctor.shieldplayer.Tmdb.hasKey(prefetchCtx)) me.proctor.shieldplayer.CardArt.prefetch(prefetchCtx, shown) {
            // Recheck S3: a held D-pad (auto-repeat sends only key-downs) is never idle.
            System.currentTimeMillis() - me.proctor.shieldplayer.ui.looks.RemoteIdle.lastKeyMs >= me.proctor.shieldplayer.CardArt.IDLE_MS && !me.proctor.shieldplayer.ui.looks.RemoteIdle.keyHeld }
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalGutter provides (if (side) Dims.gutter else Dims.browseGutter),
        LocalLandscapeRows provides landscapeScreen, LocalRowLandscape provides rowShape) {
    androidx.compose.runtime.CompositionLocalProvider(LocalCardScale provides view.scale * LocalUiSize.current.cardBase,
        LocalChannelScale provides view.scale, LocalSideMenu provides side, LocalTileOptions provides { tl, r -> menu = tl to r }, LocalCatMode provides (catMode && eggsOn), LocalRanks provides ranks,
        LocalWideRows provides (shell?.wideRows ?: emptySet()),
        // Review 1.22 B-S8: no trailer while focus is in the rows (pinned or not); the pinned band shows backdrop stills.
        me.proctor.shieldplayer.ui.looks.LocalPinnedHero provides pinned) {
    Box(Modifier.fillMaxSize().onFocusChanged { pageFocus[0] = it.hasFocus }
        // A move on the tabs while the page is still opening: it doesn't take focus after that.
        .onPreviewKeyEvent { ev -> if (barHasFocus && ev.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && ev.key in ARROWS) { ui.left++; ui.leftToken = restoreToken; ui.onPage = false }; false }
        .onPreviewKeyEvent { ev ->
            if (eggsOn && ev.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 &&
                codeWatcher.press(ev.nativeKeyEvent.keyCode, ev.nativeKeyEvent.eventTime)) catMode = true
            false
        }
        // Menu: View options, with Jump to a row at the top (1.17: the floating Rows and View buttons are gone).
        .onPreviewKeyEvent { ev -> if (ev.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && ev.key == androidx.compose.ui.input.key.Key.Menu && menu == null) { viewPanel = true; true } else false }) {
        // 1.22: the pinned hero's art stays at full strength in the rows (it is the band the rows scroll under).
        if (lookHome && hero != null) shell!!.HomeBackground(state, hero, focused?.first, inRows = if (pinned) false else if (shell.heroFollowsFocus) heroAway else !heroHasFocus && focused != null)
        Row(Modifier.fillMaxSize()) {
        // Tracked like the top bar, so Back on the side menu goes Home, then asks to leave (it used to refocus forever).
        if (side) Box(Modifier.onFocusChanged { barFocused(it.hasFocus) }) {
            shell!!.Nav(state, tab, barFocus, Modifier.enterOnCurrentTab(barFocus))
        }
        Column(Modifier.fillMaxSize()) {
            if (!side) {
                // 1.20 minimal pass item 1: with focus down in the rows (the hero away) Cinematic's top bar slides up and
                // fades to a thin 12 dp band, giving the rows its room; Up to the hero or the nav brings it back with the
                // hero. The tabs stay placed (clipped, faded; no video in it), so focus can always reach them.
                val navThin = lookHome && shell?.heroFollowsFocus == true
                val navReveal = me.proctor.shieldplayer.ui.looks.rememberHeroReveal(heroAway && navThin)
                val bandColor = theme.textMuted
                if (shell != null) Box(if (!navThin) Modifier else Modifier.drawWithContent {
                    // Review 1.20 B B5: the band isn't empty: a faint 2 dp line across the bottom says the menu is up there.
                    drawContent()
                    val a = 1f - navReveal.value
                    if (a > 0f) drawRect(bandColor.copy(alpha = 0.35f * a), topLeft = androidx.compose.ui.geometry.Offset(Dims.browseGutter.toPx(), size.height - 2.dp.toPx()),
                        size = androidx.compose.ui.geometry.Size(size.width - 2 * Dims.browseGutter.toPx(), 2.dp.toPx()))
                }.graphicsLayer { clip = navReveal.value < 1f; alpha = navReveal.value }.layout { m, c ->
                    val p = m.measure(c.copy(minHeight = 0))
                    val thin = NAV_THIN.roundToPx().coerceAtMost(p.height)
                    val h = (thin + (p.height - thin) * navReveal.value).toInt()
                    pin.navFull = p.height; pin.navThin = thin; pin.navNow = h
                    layout(p.width, h) { p.place(0, h - p.height) }
                }.probe("navbox")) {
                    shell.Nav(state, tab, barFocus, Modifier.onFocusChanged { barFocused(it.hasFocus) }.enterOnCurrentTab(barFocus))
                }
                else TopBar(state, tab, firstFocus = barFocus, modifier = Modifier.onFocusChanged { barFocused(it.hasFocus) }.enterOnCurrentTab(barFocus))
            } else Spacer(Modifier.height(LocalUiSize.current.railTop))
            if (lookHome && hero != null && shell!!.heroFollowsFocus) {
                // The hero (at most 55% of the screen with the nav in Comfortable, about a third in Compact; spec 1.19)
                // over the rows (1.20: no service chips; they're rows now). With focus in the rows the block slides up under the nav and fades
                // (its height goes with it, so the rows get the room); it comes back when focus does.
                // Review 1.19 C1: the animated value is only read in the layer, layout and draw lambdas, never during
                // composition, so the slide relayouts and redraws without recomposing Browse every frame.
                val reveal = me.proctor.shieldplayer.ui.looks.rememberHeroReveal(heroAway)
                val density = androidx.compose.ui.platform.LocalDensity.current
                // Clipped only while it moves: at rest the focused pill's ring and scale draw past the block's edge.
                // No layer alpha (review C2: a WebView trailer in an offscreen layer doesn't show its video on the Shield).
                // 1.22 pinned: the hero's place never changes height. In the rows the nav thins and the hero's text takes
                // its room (the box grows by what the nav gave up, its content kept at the bottom), so the rows never move
                // between the hero at rest and the hero pinned over the rows.
                Box(Modifier.fillMaxWidth().graphicsLayer { clip = !pinned && reveal.value < 1f }.layout { m, c ->
                    val p = m.measure(c.copy(minHeight = 0))
                    val h = if (pinned) {
                        if (!heroAway && reveal.value >= 1f) pin.restH = p.height
                        (if (pin.restH > 0) pin.restH else p.height) + (pin.navFull - pin.navNow).coerceAtLeast(0)
                    } else (p.height * reveal.value).toInt()
                    if (UiProbe.on) UiProbe.values["hero-box"] = "$h rest=${pin.restH} pinned=$pinned away=$heroAway"
                    layout(p.width, h) { p.place(0, h - p.height) }
                }) {
                    if (pinned && heroAway) {
                        val hPx = (if (pin.restH > 0) pin.restH else 0) + (pin.navFull - pin.navThin).coerceAtLeast(0)
                        Box(Modifier.fillMaxWidth().probe("hero-pinned")) {
                            shell.HomePinned(state, hero, hero.current?.tile?.key?.let { ranks[it] }, with(density) { hPx.toDp() })
                        }
                    } else Column {
                        Box(Modifier.fillMaxWidth().onFocusChanged {
                            heroHasFocus = it.hasFocus
                            if (it.hasFocus) { ui.focusKey = null; if (hero.followed?.tile is Tile.Live) hero.unfollow() }
                        }.probe("hero")) {
                            // 1.20: Comfortable's shorter hero on Movies and Shows (title, meta and one line, like Compact).
                            // 1.22: and on Home when the hero is pinned, so the hero's place is the same at rest and in the rows.
                            val z0 = LocalUiSize.current
                            if ((svcTab || pinned) && !z0.compact) CompositionLocalProvider(LocalUiSize provides z0.shortHero()) { shell.HomeHeader(state, hero, focused?.first, heroFocus) }
                            else shell.HomeHeader(state, hero, focused?.first, heroFocus)
                        }
                        Spacer(Modifier.height(6.dp)) // room for the focus ring under the buttons
                        // 1.22.2 (Prime Video: about 80 px of nothing between the hero and the first row at 900): an empty
                        // band, part of the hero's place, so the pinned hero keeps it too and the rows never move.
                        Spacer(Modifier.height(heroGapNow))
                    }
                }
                // 1.18's 0.75 card scale under the chips is gone (spec 1.19): with the hero away, the rows area under
                // focus is taller than a focused full-size poster row, so cards keep the viewer's size.
                // Review 1.19 D1: at rest the second row runs off the bottom edge; it ends in a fade into the page
                // (a clean line, not sliced posters). The fade leaves with the hero, so focused rows show whole.
                val pageColor = theme.backgroundSolid
                if (shown.isNotEmpty()) Box(Modifier.fillMaxSize().onFocusChanged { rowsHaveFocus = it.hasFocus }.probe("rows")
                    // 1.22 pinned: Up from the first row goes back to the hero's Play (its buttons aren't drawn while it's pinned).
                    .onPreviewKeyEvent { ev ->
                        if (pinned && heroAway && focusedRowIdx == 0 && shell.heroFocusable && hero.current != null &&
                            ev.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && ev.key == androidx.compose.ui.input.key.Key.DirectionUp) {
                            heroAway = false
                            scope.launch { for (i in 0 until 20) { withFrameNanos { }; if (runCatching { heroFocus.requestFocus() }.getOrDefault(false)) break } }
                            true
                        } else false
                    }.drawWithContent {
                    drawContent()
                    // Review 1.22.2 B-S4: with the hero pinned the next row peeking in is meant to show (Prime Video), so
                    // there's no fade over it; the slide-away hero keeps 1.19's fade at rest.
                    val a = if (pinned) 0f else reveal.value
                    // Review B N3: only when the last row on screen is cut by the bottom edge and isn't the only row,
                    // and never above that row's top (whole rows, and the focused one, are never faded).
                    val info = ui.column.layoutInfo
                    val vis = info.visibleItemsInfo
                    val last = vis.lastOrNull()
                    val cut = last != null && vis.size > 1 && last.offset + last.size > info.viewportEndOffset + 1
                    if (UiProbe.on) UiProbe.values["bottomfade"] = if (a > 0f && cut) "${maxOf(size.height - BOTTOM_FADE.toPx(), (last!!.offset - info.viewportStartOffset).toFloat())}" else "none"
                    if (a > 0f && cut) {
                        val top = maxOf(size.height - BOTTOM_FADE.toPx(), (last!!.offset - info.viewportStartOffset).toFloat())
                        val fade = size.height - top
                        if (fade > 0f) drawRect(Brush.verticalGradient(0f to Color.Transparent, 0.55f to pageColor.copy(alpha = 0.85f * a), 1f to pageColor.copy(alpha = a),
                            startY = top, endY = size.height), topLeft = androidx.compose.ui.geometry.Offset(0f, top),
                            size = androidx.compose.ui.geometry.Size(size.width, fade))
                    }
                }) {
                    // 1.22 pinned (garage pass): the focused row's title sits at the very top of the rows, under the hero,
                    // as in Prime Video; 1.17's 50 dp anchor left a sliver of the row above showing under the hero.
                    val zr = LocalUiSize.current
                    val pinAnchor = zr.rowTitleTop + (zr.rowTitle.value * 1.36f * LocalDensity.current.fontScale).dp + zr.rowCardTop
                    RowsList(
                        state, ui, shown,
                        restoreOnEnter = ui.focusKey != null || !heroTakesFocus,
                        onFocusTile = { tl, r -> focused = tl to r },
                        onOptions = { tl, r -> menu = tl to r },
                        restoreToken = restoreToken,
                        anchor = if (pinned) pinAnchor else RowPeek.ANCHOR,
                    )
                } else EmptyBrowse(state, tab, barFocus)
            } else if (lookHome && hero != null) {
                if (shown.isNotEmpty() || hero.current != null) RowsList(
                    state, ui, shown,
                    restoreOnEnter = ui.focusKey != null || !heroTakesFocus,
                    onFocusTile = { tl, r -> focused = tl to r },
                    onOptions = { tl, r -> menu = tl to r },
                    restoreToken = restoreToken,
                    header = {
                        Box(Modifier.onFocusChanged { heroHasFocus = it.hasFocus; if (it.hasFocus) { ui.focusKey = null; focused = null } }) {
                            shell.HomeHeader(state, hero, focused?.first, heroFocus)
                        }
                    },
                    headerFocused = { heroHasFocus },
                ) else EmptyBrowse(state, tab, barFocus)
            } else {
            // 1.22.2: Live holds the Guide and Sports Now (their tabs are gone): one quiet switch above the rows.
            if (tab == Tab.LIVE && shell != null) LiveViewSwitch(state, Tab.LIVE)
            // Review 1.22.2 B-S1: Your Teams or Sports on Now can arrive just after Live opens, as a new first row. Near the
            // top, the list goes back to the very top so it shows (focus stays on its card, which stays on screen).
            if (tab == Tab.LIVE && !gridMode) LaunchedEffect(shown.firstOrNull()?.id) {
                if (ui.column.firstVisibleItemIndex in 1..1 || (ui.column.firstVisibleItemIndex == 0 && ui.column.firstVisibleItemScrollOffset > 0)) ui.column.scrollToItem(0)
            }
            // Next-row peek: the focused row sits at a fixed anchor and the next row's title plus about half its
            // cards stay visible below it. The info panel and the card size give way so the peek always fits.
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            val base = LocalUiSize.current.cardBase
            val compact = LocalUiSize.current.compact
            // 1.47: a grid has no next row to keep in view, so its cards take the size asked for and the info line stays the same.
            val fit = remember(maxHeight, view.info, view.size, base, compact, gridMode) {
                if (gridMode) RowPeek.fit(maxHeight, true, base, compact).let { if (view.info) it.copy(cardScale = view.scale * base) else RowPeek.Fit(8.dp, view.scale * base, false) }
                else RowPeek.fit(maxHeight, view.info, view.scale * base, compact, large = view.size == "L")
            }
            CompositionLocalProvider(LocalCardScale provides fit.cardScale) {
            Column(Modifier.fillMaxSize()) {
            if (fit.showInfo) Billboard(state, focused?.first, focused?.second, height = fit.billboard) else Spacer(Modifier.height(fit.billboard))
            if (gridMode && tab == Tab.LIVE && kept.isEmpty()) Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.TopCenter) { EmptyWords(state, tab) }
            when {
                shown.isNotEmpty() && gridMode -> GridOrList(
                    state, ui, shown, view,
                    onFocusTile = { tl, r -> focused = tl to r },
                    onOptions = { tl, r -> menu = tl to r },
                    restoreToken = restoreToken,
                    onFocusCard = { focused = null },
                    screenHasFocus = { pageFocus[0] },
                    covered = ::covered,
                )
                shown.isNotEmpty() -> RowsList(
                    state, ui, shown,
                    onFocusTile = { tl, r -> focused = tl to r },
                    onOptions = { tl, r -> menu = tl to r },
                    restoreToken = restoreToken,
                    onFocusCard = { focused = null },
                    // Coming Up and Leagues are always here, so Live is never without a row: the line goes under them.
                    footer = if (tab == Tab.LIVE && kept.isEmpty()) ({ item(key = "page:note") { Box(Modifier.fillMaxWidth().padding(top = 24.dp), contentAlignment = Alignment.TopCenter) { EmptyWords(state, tab) } } }) else null,
                )
                else -> EmptyBrowse(state, tab, barFocus)
            }
        }
        }
            }
            }
            }
            }
        // Quiet refresh indicator: only when an update failed (UX review #8; "Updated" no longer flashes up).
        Box(Modifier.align(Alignment.TopEnd).padding(top = Dims.safeTop + 52.dp, end = LocalGutter.current)) { SyncBadge(state, hasRows = shown.isNotEmpty()) }
        if (catMode && eggsOn) CatStroll()
        // 1.47: focus goes back to the card it was on, wherever the new view has put it.
        if (viewPanel) ViewOptionsPanel(state, "browse:${tab.name}", live = tab == Tab.LIVE, hero = heroPage, onJump = { viewPanel = false; state.rowJump = true }) { viewPanel = false; if (gridMode || ui.focusKey != null) restoreToken++ }
        if (state.rowJump) RowJumpList(state, shown, leftInset = if (side) railW else 0.dp,
            onPick = { r ->
                state.rowJump = false
                r.keys().firstOrNull()?.let { ui.focusKey = "${r.id}|$it"; if (!gridMode) scope.launch { ui.column.scrollToItem(shown.indexOf(r).coerceAtLeast(0) + if (lookHome && shell?.heroFollowsFocus != true) 1 else 0) }; restoreToken++ }
            }, onDismiss = { state.rowJump = false; restoreToken++ }, currentId = focused?.second?.id)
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
    }
}

/** Empty or still-loading browse screens: what's happening, never a blank page. */
@Composable
private fun EmptyBrowse(state: AppState, tab: Tab, barFocus: FocusRequester) {
    val t = theme
    LaunchedEffect(Unit) { runCatching { barFocus.requestFocus() } }
    // 1.22 item 3: rows empty because the home hub doesn't answer: say that (not "No movies on this account"), what
    // still works, and offer a retry. One quiet line and one button. Review B-S3: while the first miss is being checked
    // (the quick second try), a neutral "checking" line, never "No movies on this account" first.
    val hubDown by state.sync.hubDown.collectAsState()
    val hubChecking by state.sync.hubChecking.collectAsState()
    if (hubChecking && !hubDown && !state.profileLoading) {
        PageNote { LoadingLine(me.proctor.shieldplayer.sync.HubWords.CHECKING) }
        return
    }
    if (hubDown && !state.profileLoading) {
        Column(Modifier.fillMaxSize().padding(start = Dims.gutter, end = Dims.gutter, top = 40.dp).probe("hubdown-empty"), horizontalAlignment = Alignment.Start) {
            TvText(me.proctor.shieldplayer.sync.HubWords.ROWS_EMPTY, color = t.textMuted, maxLines = 2)
            Spacer(Modifier.height(12.dp))
            PillButton(if (state.hubRetrying) "Trying\u2026" else me.proctor.shieldplayer.sync.HubWords.RETRY, onClick = { state.retryHub() })
        }
        // Review 1.22 #9: focus stays on the tab bar (Down reaches Try again), so moving along the tabs isn't pulled away.
        LaunchedEffect(Unit) { runCatching { barFocus.requestFocus() } }
        return
    }
    PageNote { EmptyWords(state, tab) }
}

/** The one place a page's own line sits, whichever tab and whatever it says. */
@Composable
private fun PageNote(content: @Composable () -> Unit) = Box(Modifier.fillMaxSize().padding(start = Dims.gutter, end = Dims.gutter, top = 40.dp), contentAlignment = Alignment.TopCenter) { content() }

/** A spinner and what it's for. TalkBack reads it once, as it comes. */
@Composable
internal fun LoadingLine(text: String, modifier: Modifier = Modifier) {
    Row(modifier.semantics(mergeDescendants = true) { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
        Spinner(28.dp); Spacer(Modifier.width(14.dp)); TvText(text, color = theme.textMuted)
    }
}

/** 1.49.2: what a page with nothing on it says. Pure words, tested in EmptyPageTest. */
internal object PageWords {
    /** By name when the house has more than one person: whose Home it is matters then. */
    fun home(name: String?, people: Int) = if (name != null && people > 1) "Loading $name's Home\u2026" else "Loading Home\u2026"
    fun loading(tab: Tab, name: String?, people: Int) = when (tab) { Tab.MOVIES -> "Loading movies\u2026"; Tab.SHOWS -> "Loading shows\u2026"; Tab.LIVE -> "Loading live TV\u2026"; else -> home(name, people) }
    fun empty(tab: Tab) = when (tab) {
        Tab.MOVIES -> "No movies on this account."; Tab.SHOWS -> "No shows on this account."
        Tab.LIVE -> "Pick a channel in the Guide. Your favorites show up here."
        else -> "Movies and shows you start, and your favorites, show up here."
    }
    /** The spinner stays this long after the last thing it waited for, so the next one doesn't make it blink. */
    const val HOLD_MS = 500L
    /** Nothing at all is said for this long when nothing seems to be on its way: it may be about to start. */
    const val QUIET_MS = 250L
    /** From here on only work that's really running is waited for. */
    const val LATE_S = 15
}

/** The loading line while anything that could fill [tab] is on its way ([AppState.stillLoading]), then why it's empty. Once it has said so it doesn't go back to loading. */
@Composable
private fun EmptyWords(state: AppState, tab: Tab) {
    var secs by remember(tab, state.profile?.id) { mutableIntStateOf(0) }
    val waits = state.stillLoading(tab, secs >= PageWords.LATE_S)
    // Null: nothing said yet. True: loading. False: empty.
    var said by remember(tab, state.profile?.id) { mutableStateOf(if (waits) true else null) }
    LaunchedEffect(tab, state.profile?.id, waits, state.profileLoading) {
        if (state.profileLoading) said = true
        else if (said != false) { if (waits) said = true else { kotlinx.coroutines.delay(if (said == true) PageWords.HOLD_MS else PageWords.QUIET_MS); said = false } }
    }
    if (said == true) LaunchedEffect(tab, state.profile?.id) { while (true) { kotlinx.coroutines.delay(1_000); secs++ } }
    if (said == true || state.profileLoading) LoadingLine(PageWords.loading(tab, state.profile?.name, state.profiles.size), Modifier.probe("page-loading"))
    else if (said == false) {
        val why = (state.syncStatus as? me.proctor.shieldplayer.SyncStatus.Failed)?.why
        Column(Modifier.probe("page-empty"), horizontalAlignment = Alignment.CenterHorizontally) {
            TvText(why?.title ?: PageWords.empty(tab), color = theme.textMuted, maxLines = 2)
            why?.let { Spacer(Modifier.height(6.dp)); TvText(it.body, color = theme.textMuted, maxLines = 2) }
        }
    }
}


/**
 * Guide-as-Home's menu (the grid has no tab bar): Guide, Live, Movies, Shows, Search, Settings, Layout, Exit, from
 * HomeNav. It holds focus until an item or Back; Back here asks to leave.
 */
@Composable
private fun GuideHomeMenu(state: AppState, onClose: () -> Unit, onBack: () -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    var layouts by remember { mutableStateOf(false) }
    BackHandler { if (layouts) layouts = false else onBack() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0x80000000))) {
        // gc-fix: Right closes the menu and puts focus back on the guide's cell, like Back does from the grid.
        Column(Modifier.width(430.dp).fillMaxHeight().background(Color(0xFF101214)).trapFocus()
            .onPreviewKeyEvent { ev -> if (ev.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && ev.key == androidx.compose.ui.input.key.Key.DirectionRight) { onClose(); true } else false }
            .padding(start = Dims.gutter, end = 16.dp, top = Dims.safeTop, bottom = Dims.safeTop)
            .verticalScroll(androidx.compose.foundation.rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // Title and profile chip share a row so every item, Exit included, fits on screen unclipped (release check a11y).
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    TitleText(me.proctor.shieldplayer.HomeNav.tabLabel(Tab.HOME), size = TvType.rowTitle)
                    TvText("Back again to leave", color = t.textMuted, size = TvType.small)
                }
                ProfileChip(state)
            }
            val wide = Modifier.fillMaxWidth()
            me.proctor.shieldplayer.HomeNav.homeMenu(me.proctor.shieldplayer.LayoutStyle.GUIDE).forEachIndexed { i, d ->
                val m = if (i == 0) wide.focusRequester(first) else wide
                when (d) {
                    me.proctor.shieldplayer.HomeNav.Dest.HOME, me.proctor.shieldplayer.HomeNav.Dest.GUIDE -> PillButton("\u25A6   Guide", onClick = onClose, selected = true, modifier = m)
                    me.proctor.shieldplayer.HomeNav.Dest.LIVE -> PillButton("\u25C9   Live", onClick = { state.go(Tab.LIVE) }, modifier = m)
                    me.proctor.shieldplayer.HomeNav.Dest.MOVIES -> PillButton("\u25A3   Movies", onClick = { state.go(Tab.MOVIES) }, modifier = m)
                    me.proctor.shieldplayer.HomeNav.Dest.SHOWS -> PillButton("\u25A4   Shows", onClick = { state.go(Tab.SHOWS) }, modifier = m)
                    me.proctor.shieldplayer.HomeNav.Dest.SPORTS -> PillButton("\u25CE   Sports Now", onClick = { state.openSports(state.screen) }, modifier = m)
                    // 1.14: the guide's filter, here because Menu on Guide-as-Home opens this menu.
                    me.proctor.shieldplayer.HomeNav.Dest.GUIDE_FILTER -> PillButton("\u25BE   Guide: ${state.guideFilter.label}", onClick = { state.guideFilter = state.guideFilter.next(); onClose() }, modifier = m)
                    // 1.48: beside it, as in the guide's own Menu.
                    me.proctor.shieldplayer.HomeNav.Dest.GUIDE_SHIFT -> PillButton("\u25F7   Guide off by an hour?", onClick = { me.proctor.shieldplayer.SettingsMenu.open(state, me.proctor.shieldplayer.SettingsMenu.Block.GUIDE, state.screen) }, modifier = m.probe("guide_home_shift"))
                    me.proctor.shieldplayer.HomeNav.Dest.SEARCH -> PillButton("\u2315   Search", onClick = {
                        state.searchOpenKeyboard = true; state.searchUi.focusKey = null; state.screen = me.proctor.shieldplayer.Screen.Search }, modifier = m)
                    me.proctor.shieldplayer.HomeNav.Dest.SETTINGS -> PillButton("\u2699   Settings", onClick = { state.screen = me.proctor.shieldplayer.Screen.Settings }, modifier = m)
                    me.proctor.shieldplayer.HomeNav.Dest.LAYOUT -> {
                        PillButton("\u2630   Home: ${layoutName(state, state.layout)}", onClick = { layouts = !layouts }, selected = layouts, modifier = m)
                        if (layouts) offeredLayouts().forEach { l ->
                            PillButton((if (state.layout == l) "\u2713  " else "") + layoutName(state, l), selected = state.layout == l,
                                onClick = { if (state.layout == l) layouts = false else state.chooseLayout(l) }, modifier = wide.padding(start = 24.dp))
                        }
                    }
                    me.proctor.shieldplayer.HomeNav.Dest.EXIT -> PillButton("Exit", onClick = onBack, modifier = m)
                }
            }
        }
    }
}

/** "Leave Cats Eye?" with Stay focused, so an extra Back press never drops you out of the app. */
@Composable
fun ExitDialog(onStay: () -> Unit) {
    val t = theme
    val activity = androidx.activity.compose.LocalActivity.current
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


/** Fitting the focused row plus a peek of the next one on screen, for any card size and info panel. */
object RowPeek {
    val ANCHOR = 50.dp          // where the focused row's cards sit below the top of the rows area (its title shows above)
    private const val BASE_H = 195f   // poster height at size M
    private const val BELOW = 70f     // card bottom padding + the next row's title
    private const val PEEK = 0.5f     // half of the next row's cards
    private const val STRIP = 52f     // room for the Rows and View buttons when the info line is hidden
    data class Fit(val billboard: androidx.compose.ui.unit.Dp, val cardScale: Float, val showInfo: Boolean)

    /**
     * [area]: height under the top bar. Info on: the panel shrinks (to a compact line, minimum 64) before the cards
     * do; large cards push it aside entirely. A 52 dp strip always stays for the Rows and View buttons.
     */
    fun fit(area: androidx.compose.ui.unit.Dp, info: Boolean, scale: Float, compact: Boolean = false, large: Boolean = false): Fit {
        val a = area.value; val anchor = ANCHOR.value
        val want = BASE_H * scale
        // Large cards show a little less of the next row (40% instead of half), still a clear peek. 1.19 Compact: the
        // next row's cards show more than half (peek 0.8, review 1.19 D6: cards stay a couch size), so two rows count.
        // 1.47: Card size L is the viewer's own pick, so in Compact it takes the room of the peek (it came out 5% over M).
        val peek = if (compact && !large) 0.8f else if (compact) 0.4f else if (scale > 1f) 0.4f else PEEK
        fun maxCard(b: Float) = (a - b - anchor - BELOW) / (1 + peek)
        var b = if (!info) STRIP else (a - anchor - BELOW - (1 + peek) * want).coerceIn(64f, 196f)
        if (info && scale > 1f && maxCard(b) < want) b = STRIP
        return Fit(b.dp, minOf(want, maxCard(b)).coerceAtLeast(90f) / BASE_H, info && b >= 64f)
    }
}


val LocalSideMenu = androidx.compose.runtime.compositionLocalOf { false }
/**
 * Living room review #13 (1.17): Up from the rows landed on whichever tab sat above. Entering the nav from anywhere
 * now lands on the CURRENT tab ([current] is the requester on it); Left and Right inside the nav are unchanged.
 */
/**
 * Living room 1.17 #9: Sports and Search drew the Clean pills bar inside Cinematic. Every screen with tabs uses the
 * current Look's nav: the Look's top bar, or for Library rail the side rail beside [content]. Up into the nav lands
 * on the current tab (#13). A classic layout keeps [TopBar].
 */
@Composable
fun LookFrame(state: AppState, current: Tab?, firstFocus: FocusRequester?, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val shell = if (state.lookActive) me.proctor.shieldplayer.ui.looks.LookShells.of(state.look) else null
    val own = remember { FocusRequester() }
    val req = firstFocus ?: own
    val side = shell != null && shell.railWidth > 0.dp
    Row(Modifier.fillMaxSize()) {
        if (side) shell!!.Nav(state, current, req, Modifier.enterOnCurrentTab(req))
        Column(Modifier.fillMaxSize()) {
            when {
                side -> Spacer(Modifier.height(Dims.safeTop))
                shell != null -> shell.Nav(state, current, req, Modifier.enterOnCurrentTab(req))
                else -> TopBar(state, current, firstFocus = req, modifier = Modifier.enterOnCurrentTab(req))
            }
            content()
        }
    }
}

fun Modifier.enterOnCurrentTab(current: FocusRequester): Modifier = this
    .focusProperties { onEnter = { if (!runCatching { current.requestFocus() }.getOrDefault(false)) Unit } }
    .focusGroup()

/** The one-time hint on a first Continue Watching focus. */
const val CW_HINT = "Hold OK for more options"

/** Hold OK on something that isn't a row card (the Look's hero): opens the same options menu as a card. */
val LocalTileOptions = androidx.compose.runtime.compositionLocalOf<((Tile, BrowseRow) -> Unit)?> { null }

/**
 * Every row on this screen in a quiet list at the left; pick one to jump there. 1.22.2 (owner: "it doesnt match our
 * astetic"): no opaque slab and no counter. A soft gradient from the left over the page (the art shows through), the
 * row names in the row-title style at the browse gutter with room between them, the focused one highlighted like a tab.
 * Pin / Unpin (Home rows) is a small quiet word after the name; Hold OK on a provider section still offers to hide it.
 */
@Composable
fun RowJumpList(state: AppState, rows: List<BrowseRow>, leftInset: androidx.compose.ui.unit.Dp, onPick: (BrowseRow) -> Unit, onDismiss: () -> Unit, currentId: String? = null) {
    val t = theme
    val z = LocalUiSize.current
    // Opens on the row you came from (not always the first one).
    val startAt = remember(rows) { rows.indexOfFirst { it.id == currentId }.coerceAtLeast(0) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = maxOf(0, startAt - 3))
    val first = remember { FocusRequester() }
    val requesters = remember(rows) { rows.map { FocusRequester() } }
    var hideAsk by remember { mutableStateOf<BrowseRow?>(null) }
    var keepFocusAt by remember { mutableStateOf<Int?>(null) }
    BackHandler(enabled = hideAsk == null) { onDismiss() }
    LaunchedEffect(Unit) { runCatching { (requesters.getOrNull(startAt) ?: first).requestFocus() }.onFailure { runCatching { first.requestFocus() } } }
    // Review 1.22.2 B-S9: Right from a row's name moves to its Pin; Right anywhere else closes the list (gc-fix).
    // Recheck N5: the focused row's index (not a shared flag), so the order of focus callbacks doesn't matter.
    var focusedName by remember { mutableStateOf<Int?>(null) }
    val nameWithPin = focusedName?.let { rows.getOrNull(it) }?.let { r -> r.rowKey?.takeIf { r.id.startsWith("home:") || it in me.proctor.shieldplayer.HomePlan.DEFAULT_ORDER } } != null
    Box(Modifier.fillMaxSize().probe("rowjump")) {
        // It keeps focus: Down past the last row stays here instead of escaping to the menu behind.
        // gc-fix: Right closes the list and focus goes back to the tile it came from.
        QuietPanel("Jump to a row", Modifier.padding(start = leftInset).trapFocus(enabled = hideAsk == null)
            .onPreviewKeyEvent { ev -> if (hideAsk == null && !nameWithPin && ev.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && ev.key == androidx.compose.ui.input.key.Key.DirectionRight) { onDismiss(); true } else false }) {
            androidx.compose.foundation.lazy.LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
                items(rows.size) { i ->
                    val r = rows[i]
                    val pinKey = r.rowKey?.takeIf { r.id.startsWith("home:") || it in me.proctor.shieldplayer.HomePlan.DEFAULT_ORDER }
                    JumpItem(r.title, isNew = r.isNew, current = r.id == currentId, pin = pinKey?.let { k -> k in state.homePins },
                        onClick = { onPick(r) }, onPin = pinKey?.let { k -> { if (k in state.homePins) state.unpinRow(k) else state.pinRow(k, state.rowsCached(Tab.HOME).indexOfFirst { it.rowKey == k }.coerceAtLeast(0)) } },
                        onLongClick = r.section?.let { { state.runAfterOkUp { hideAsk = r } } },
                        modifier = Modifier.focusRequester(requesters[i]).let { if (i == 0) it.focusRequester(first) else it }
                            .onFocusChanged { f -> if (f.isFocused) focusedName = i else if (focusedName == i) focusedName = null })
                }
            }
        }
        hideAsk?.let { r -> r.section?.let { (kind, name) ->
            HideSectionDialog(name, when (kind) { 'l' -> "Live"; 'm' -> "Movies"; else -> "Shows" }) { yes ->
                hideAsk = null
                if (yes) { state.hideSection(kind, name); onDismiss() } else keepFocusAt = rows.indexOf(r).coerceAtLeast(0)
            }
        } }
        // N1 (recheck-1.16.2): Keep returns focus to the row once the dialog is gone and the panel traps focus again,
        // a frame later; asking in the dialog's own callback sent it behind the panel.
        LaunchedEffect(keepFocusAt, hideAsk) {
            val i = keepFocusAt ?: return@LaunchedEffect
            if (hideAsk != null) return@LaunchedEffect
            withFrameNanos { }
            runCatching { requesters[i].requestFocus() }
            keepFocusAt = null
        }
    }
}


/** Game cards in Your Teams: the team's logo and record (ESPN), and what's on. 1.49.2: the badge is the Sports list's, so only a game that's on says LIVE. */
@Composable
fun androidx.compose.foundation.layout.BoxScope.GameBadge(state: AppState, teamKey: String, channel: me.proctor.shieldplayer.Channel) {
    val t = theme
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val team by androidx.compose.runtime.produceState<me.proctor.shieldplayer.Espn.Team?>(null, teamKey) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { me.proctor.shieldplayer.Espn.team(ctx, teamKey) }
    }
    val logo = rememberImage(team?.logo, ImgSpec.LOGO)
    val item = state.sports.teamItems[channel.streamId] ?: return
    val game = teamCard(state, teamKey, item)
    Box(Modifier.matchParentSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color(0xE6000000))))
    Row(Modifier.align(Alignment.BottomStart).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (logo != null) Image(logo, null, modifier = Modifier.size(38.dp))
        Spacer(Modifier.width(6.dp))
        Column {
            // 1.9 Game Companion: the live score and clock from ESPN when there is one, else what's on.
            (game.line ?: me.proctor.shieldplayer.game.OtherEvents.title(item.title)).let { Text(it, color = Color.White, fontSize = 16.sp, fontFamily = t.font, fontWeight = t.titleWeight, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            team?.record?.let { Text(it, color = Color.White.copy(alpha = 0.85f), fontSize = 16.sp, fontFamily = t.font) }
        }
    }
    // "IN 24 MIN" counts down while the card is on screen.
    var nowSec by remember(item) { mutableStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(item) { while (nowSec < item.start) { kotlinx.coroutines.delay(60_050 - System.currentTimeMillis() % 60_000); nowSec = System.currentTimeMillis() / 1000 } }
    val (kind, label) = me.proctor.shieldplayer.SportsBadge.of(item.start <= nowSec, item.event && game.known || game.live, item.title, game.over, item.start, nowSec)
    Box(Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(5.dp)).background(sportsBadgeColor(kind)).padding(horizontal = 6.dp)) {
        Text(label, color = Color.White, fontSize = 16.sp, fontWeight = t.titleWeight, fontFamily = t.font)
    }
}


/** Home's Featured spot: one wide card (a team game, the next episode, or a top new movie). */
@Composable
private fun FeaturedCard(state: AppState, tile: Tile, modifier: Modifier, onClick: () -> Unit, onFocused: () -> Unit) {
    val t = theme
    val h = Dims.posterH * LocalCardScale.current
    val shape = RoundedCornerShape(minOf(t.cardRadius, 14.dp))
    val interaction = remember { MutableInteractionSource() }
    // Review 1.19 B N7: focus read from the focus system, not interactions (a focus requested before the
    // interaction collector started was missed, so a card opened focused showed no ring at font scale 1.15).
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused) { if (focused) onFocused() }
    val (kicker, title, sub, art) = when (tile) {
        is Tile.Live -> listOf("LIVE NOW \u00B7 YOUR TEAMS", tile.channel.name, state.guide.nowNext(tile.channel, System.currentTimeMillis() / 1000)?.now?.title ?: "", tile.channel.logo)
        is Tile.Series -> listOf("NEXT EPISODE", tile.show.title, tile.resume?.label?.let { "Resume $it" } ?: "Continue", tile.show.backdrop ?: tile.show.cover)
        is Tile.Film -> listOf("NEW AND TOP RATED", tile.movie.title, listOfNotNull(tile.movie.year?.toString(), tile.movie.rating?.let { "\u2605 %.1f".format(it) }).joinToString("  \u00B7  "), tile.movie.poster)
    }
    Card(onClick = onClick, interactionSource = interaction, modifier = modifier.onFocusChanged { focused = it.hasFocus }.a11y("Featured: ${kicker.orEmpty().lowercase()}, ${title.orEmpty()}, ${sub.orEmpty()}").width(h * 2.6f).height(h).focusRing(focused, minOf(t.cardRadius, 14.dp), t.focusScale),
        shape = CardDefaults.shape(shape), colors = CardDefaults.colors(containerColor = t.tile, focusedContainerColor = t.tileFocused),
        scale = CardDefaults.scale(focusedScale = 1.03f),
        border = CardDefaults.border(focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape)),
        glow = CardDefaults.glow(focusedGlow = Glow(t.glow, t.glowElevation))) {
        Box(Modifier.fillMaxSize()) {
            val img = rememberImage(art, if (tile is Tile.Live) ImgSpec.LOGO else ImgSpec.BACKDROP)
            if (img != null) Image(img, null, contentScale = if (tile is Tile.Live) ContentScale.Fit else ContentScale.Crop,
                modifier = if (tile is Tile.Live) Modifier.align(Alignment.CenterEnd).fillMaxHeight(0.7f).fillMaxWidth(0.4f) else Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color(0xE6000000), 0.6f to Color(0x66000000), 1f to Color.Transparent)))
            Column(Modifier.align(Alignment.BottomStart).padding(18.dp).fillMaxWidth(0.62f)) {
                Text(kicker.orEmpty(), color = t.accent, fontSize = 16.sp, fontWeight = t.titleWeight, fontFamily = t.font)
                Text(title.orEmpty(), color = Color.White, fontSize = 30.sp, fontWeight = t.titleWeight, fontFamily = t.font, maxLines = 2, lineHeight = 34.sp)
                if (!sub.isNullOrBlank()) Text(sub, color = Color.White.copy(alpha = 0.85f), fontSize = 16.sp, fontFamily = t.font, maxLines = 1)
                (tile as? Tile.Series)?.resume?.progress?.let { p -> Spacer(Modifier.height(8.dp)); ProgressLine(p, Modifier.width(200.dp)) }
            }
        }
    }
}

/**
 * 1.22.2 (owner: fewer tabs): Live's views, under the top bar on Live and on Sports Now: On now (Live's rows, the
 * default), Guide (the full grid; Back comes back here) and Sports (Sports Now). Each is one press from the top of Live,
 * with OK on the basic remote. Text tabs like the top bar's, a step quieter.
 */
@Composable
fun LiveViewSwitch(state: AppState, current: Tab) {
    // Review 1.22.2 B-S7: a small segmented control (18 sp, one soft capsule, the current view a lighter segment), so it
    // never reads as a second top bar. Focused, a segment turns white like every other focus in the app.
    Row(Modifier.padding(start = LocalGutter.current, top = 4.dp, bottom = 4.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.07f)).padding(3.dp).probe("liveviews"),
        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        Segment("On now", current == Tab.LIVE) { if (current != Tab.LIVE) state.go(Tab.LIVE) }
        Segment("Guide", false) { state.openGuide(Screen.Browse(Tab.LIVE), null) }
        Segment("Sports", current == Tab.SPORTS) { if (current != Tab.SPORTS) state.openSports(Screen.Browse(Tab.LIVE)) }
    }
}

@Composable
private fun Segment(label: String, selected: Boolean, onClick: () -> Unit) {
    val t = theme
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    androidx.tv.material3.Surface(onClick = onClick, interactionSource = interaction, modifier = Modifier.a11y(label + if (selected) ", current" else ""),
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(RoundedCornerShape(50)),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(containerColor = if (selected) Color.White.copy(alpha = 0.16f) else Color.Transparent,
            focusedContainerColor = Color.White, contentColor = t.text, focusedContentColor = Color(0xFF0B0B0B)),
        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1.03f),
        glow = androidx.tv.material3.ClickableSurfaceDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp))) {
        Text(label, fontSize = 18.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, fontFamily = t.font, maxLines = 1,
            color = if (focused) Color(0xFF0B0B0B) else if (selected) Color.White else t.textMuted, modifier = Modifier.padding(horizontal = 14.dp, vertical = 3.dp))
    }
}

/**
 * 1.22.2: the browse pop-outs (row jump list, Hold OK, View) share one look: a soft gradient from one side over the page
 * (the art shows through), a small muted heading, and plain text items that highlight like a tab when focused.
 * [fromEnd]: the gradient and the column sit at the right (View options).
 */
@Composable
fun QuietPanel(heading: String, modifier: Modifier = Modifier, fromEnd: Boolean = false, width: androidx.compose.ui.unit.Dp = 460.dp, strong: Boolean = false, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val t = theme
    val page = t.backgroundSolid
    // Dark enough under the text column (it ends about 55% across) that what's behind never reads through it.
    val stops = arrayOf(0f to page.copy(alpha = 0.97f), 0.46f to page.copy(alpha = 0.93f), 0.64f to page.copy(alpha = 0.55f), 0.88f to Color.Transparent)
    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(*(if (fromEnd) stops.map { (x, c) -> (1f - x) to c }.reversed().toTypedArray() else stops))),
        contentAlignment = if (fromEnd) Alignment.TopEnd else Alignment.TopStart) {
        // The text lines up with the screen's rows (review B-N9: Library rail's rows start 40 dp after its rail).
        val g = LocalGutter.current
        Column(modifier.width(width).fillMaxHeight().padding(top = Dims.safeTop + 12.dp, start = if (fromEnd) 12.dp else g - 14.dp, end = if (fromEnd) g - 14.dp else 12.dp)) {
            // [strong] (Hold OK: the title the actions act on, review B-S10): 20 sp in the text colour; otherwise a quiet caption.
            if (strong) Text(heading, color = t.text.copy(alpha = 0.92f), fontSize = TvType.body, fontWeight = FontWeight.SemiBold, fontFamily = t.font, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 14.dp, bottom = 8.dp))
            else Text(heading, color = t.textMuted, fontSize = TvType.floor, fontWeight = FontWeight.SemiBold, fontFamily = t.font, letterSpacing = 1.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 14.dp, bottom = 10.dp))
            content()
        }
    }
}

/** A plain text action for [QuietPanel]: the row-title style; focused, a soft white pill like a tab. */
@Composable
fun QuietItem(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, current: Boolean = false, onLongClick: (() -> Unit)? = null, trailing: (@Composable (Boolean) -> Unit)? = null) {
    val t = theme
    val z = LocalUiSize.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    androidx.tv.material3.Surface(onClick = onClick, onLongClick = onLongClick, interactionSource = interaction, modifier = modifier.a11y(label + if (current) ", current" else ""),
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = Color.White, contentColor = t.text, focusedContentColor = Color(0xFF0B0B0B)),
        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1.03f),
        glow = androidx.tv.material3.ClickableSurfaceDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp))) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = maxOf(z.rowTitle.value, 20f).sp, fontWeight = FontWeight.SemiBold, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (focused) Color(0xFF0B0B0B) else if (current) Color.White else t.text.copy(alpha = 0.8f))
            trailing?.invoke(focused)
        }
    }
}

/** One row in the jump list: the name in the row-title style; focused, a soft white pill like a tab. Pin is a quiet word. */
@Composable
private fun JumpItem(title: String, isNew: Boolean, current: Boolean, pin: Boolean?, onClick: () -> Unit, onPin: (() -> Unit)?, onLongClick: (() -> Unit)?, modifier: Modifier) {
    val t = theme
    Row(verticalAlignment = Alignment.CenterVertically) {
        QuietItem(title, onClick, modifier.weight(1f, fill = false), current = current, onLongClick = onLongClick,
            trailing = if (!isNew) null else { f -> Text("  \u2022 New", fontSize = TvType.floor, fontFamily = t.font, color = if (f) Color(0xFF0B0B0B) else t.accent, maxLines = 1) })
        if (pin != null && onPin != null) {
            val pi = remember { MutableInteractionSource() }
            val pf by pi.collectIsFocusedAsState()
            androidx.tv.material3.Surface(onClick = onPin, interactionSource = pi, modifier = Modifier.padding(start = 4.dp).a11y(if (pin) "Unpin this row" else "Pin this row here"),
                shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
                colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = Color.White.copy(alpha = 0.9f), contentColor = t.textMuted, focusedContentColor = Color(0xFF0B0B0B)),
                glow = androidx.tv.material3.ClickableSurfaceDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp))) {
                Text(if (pin) "Unpin" else "Pin", fontSize = TvType.floor, fontFamily = t.font, color = if (pf) Color(0xFF0B0B0B) else t.textMuted.copy(alpha = if (pin) 0.95f else 0.7f),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
            }
        }
    }
}

/** 1.20: Cinematic's top bar with focus in the rows (the hero away): this much of its bottom stays, the tab underline. */
private val NAV_THIN = 12.dp

private val ARROWS = setOf(androidx.compose.ui.input.key.Key.DirectionUp, androidx.compose.ui.input.key.Key.DirectionDown, androidx.compose.ui.input.key.Key.DirectionLeft, androidx.compose.ui.input.key.Key.DirectionRight)

/** 1.22: heights (px) the pinned hero keeps constant: the hero at rest, and the nav's full, thin and current heights. */
class PinnedHeights { var restH = 0; var navFull = 0; var navThin = 0; var navNow = 0 }
