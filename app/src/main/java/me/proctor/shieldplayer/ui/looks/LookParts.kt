package me.proctor.shieldplayer.ui.looks

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.BrowseRow
import me.proctor.shieldplayer.ImgSpec
import me.proctor.shieldplayer.LookId
import me.proctor.shieldplayer.Looks
import me.proctor.shieldplayer.Tile
import me.proctor.shieldplayer.Tmdb
import me.proctor.shieldplayer.rememberImage
import me.proctor.shieldplayer.ui.Dims
import me.proctor.shieldplayer.ui.PillLabel
import me.proctor.shieldplayer.ui.pillFloor
import me.proctor.shieldplayer.ui.ImdbBadge
import me.proctor.shieldplayer.ui.ProgressLine
import me.proctor.shieldplayer.ui.TvType
import me.proctor.shieldplayer.ui.a11y
import me.proctor.shieldplayer.ui.a11yTarget
import me.proctor.shieldplayer.ui.focusRing
import me.proctor.shieldplayer.ui.rememberImdb
import me.proctor.shieldplayer.ui.rememberTmdb
import me.proctor.shieldplayer.ui.theme
import me.proctor.shieldplayer.ui.probe

// Shared building blocks for the three Looks. Anything here is used by more than one Look; a Look file only arranges.

/** 1.22: the hero is the pinned kind (HeroMode.PINNED, a Look with a hero over the rows): its words say what a title is. */
val LocalPinnedHero = androidx.compose.runtime.compositionLocalOf { false }

/** 1.19: focus is down in the rows and the hero has slid away (BrowseScreen). */

/** When the remote was last pressed (MainActivity's key hook). The hero rotates only when this is old. */
object RemoteIdle {
    @Volatile var lastKeyMs = 0L
    /** 1.48: remote presses since the start (and a held arrow's repeats), counted before anything on screen gets them. */
    @Volatile var presses = 0
    fun count(e: android.view.KeyEvent) {
        if (e.action == android.view.KeyEvent.ACTION_DOWN && (e.repeatCount == 0 || e.keyCode in android.view.KeyEvent.KEYCODE_DPAD_UP..android.view.KeyEvent.KEYCODE_DPAD_RIGHT)) presses++
    }
    /** A D-pad key is being held (auto-repeat): the hero doesn't follow focus until it's let go. */
    @Volatile var keyHeld = false
    /** One of the hero's buttons has focus: the hero doesn't rotate under it (garage 1.17). */
    @Volatile var heroButtonFocused = false
}

// ---------------------------------------------------------------- buttons

/**
 * The one bright primary button: white in Cinematic, the accent in the others. Focus: a ring in the accent (white
 * on the accent buttons) and a small scale, the same everywhere.
 */
@Composable
fun PrimaryPill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: LookIcon? = LookIcon.PLAY, onLongClick: (() -> Unit)? = null) {
    val t = theme
    val white = t.look == LookId.CINEMATIC || t.look == null
    val bg = if (white) Color.White else t.accent
    val fg = if (white) Color(0xFF0B0B0B) else t.onAccent
    val shape = RoundedCornerShape(t.pillRadius)
    val z = me.proctor.shieldplayer.ui.LocalUiSize.current
    Surface(onClick = onClick, onLongClick = onLongClick, modifier = modifier.pillFloor(TvType.body, z.pillPadV).a11yTarget(text, minHeight = me.proctor.shieldplayer.ui.pillMinHeight).probe("primarypill"),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(containerColor = bg, contentColor = fg, focusedContainerColor = bg, focusedContentColor = fg, pressedContainerColor = bg),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(3.dp, if (white) t.accent else Color.White), shape = shape)),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp))) {
        Row(Modifier.padding(horizontal = z.pillPadH, vertical = z.pillPadV), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) { LookIconView(icon, fg, 16.dp); Spacer(Modifier.width(10.dp)) }
            PillLabel(text, TvType.body, FontWeight.Bold, t.font, color = fg)
        }
    }
}

/** A quiet translucent pill (Episodes, Trailer, season chips). Focused it turns white with dark text. */
@Composable
fun GhostPill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean = false, small: Boolean = false, onLongClick: (() -> Unit)? = null) {
    val t = theme
    val shape = RoundedCornerShape(t.pillRadius)
    val bg = if (selected) Color.White.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.13f)
    val fg = if (selected) Color(0xFF0B0B0B) else t.text
    val z = me.proctor.shieldplayer.ui.LocalUiSize.current
    val padV = if (small) z.smallPadV else z.pillPadV
    Surface(onClick = onClick, onLongClick = onLongClick, modifier = modifier.pillFloor(if (small) TvType.meta else TvType.body, padV).a11yTarget(text + if (selected) ", selected" else "", minHeight = me.proctor.shieldplayer.ui.pillMinHeight),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(containerColor = bg, contentColor = fg, focusedContainerColor = Color.White, focusedContentColor = Color(0xFF0B0B0B), pressedContainerColor = t.accent),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(0.dp, Color.Transparent), shape = shape)),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp))) {
        PillLabel(text, if (small) TvType.meta else TvType.body, FontWeight.SemiBold, t.font,
            Modifier.padding(horizontal = if (small) 18.dp else z.pillPadH - 2.dp, vertical = padV))
    }
}

/** A round icon button (My List, more, search). The label is spoken, never drawn. */
@Composable
fun IconCircle(icon: LookIcon, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = me.proctor.shieldplayer.ui.LocalUiSize.current.iconButton, filled: Color? = null) {
    val t = theme
    val shape = if (t.look == LookId.RAIL) RoundedCornerShape(12.dp) else CircleShape
    Surface(onClick = onClick, modifier = modifier.size(size).a11yTarget(label),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(containerColor = filled ?: Color.White.copy(alpha = 0.13f), contentColor = t.text,
            focusedContainerColor = Color.White, focusedContentColor = Color(0xFF0B0B0B), pressedContainerColor = t.accent),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp))) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            LookIconView(icon, androidx.tv.material3.LocalContentColor.current, size * 0.42f)
        }
    }
}

/** "S2:E3" and similar, on art. */
@Composable
fun ArtChip(text: String, modifier: Modifier = Modifier, accent: Boolean = false) {
    val t = theme
    Text(text, color = if (accent) t.onAccent else Color.White, fontSize = TvType.floor, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = modifier.clip(RoundedCornerShape(5.dp)).background(if (accent) t.accent else Color(0xB3000000)).padding(horizontal = 7.dp, vertical = 1.dp))
}

/** Meta line pieces with an IMDb tag: "2024 · Sci-fi · TV-MA · IMDb 8.3". */
@Composable
fun MetaRow(parts: List<String>, imdbKey: String?, imdbId: String?, modifier: Modifier = Modifier, quiet: Boolean = false) {
    val t = theme
    // 1.20 minimal pass ([quiet], the hero): the IMDb rating joins the line as quiet text ("IMDb 8.3") instead of the
    // yellow tag, so the hero's meta is one quiet line with no separate badge. Details pages keep the tag.
    val rating = if (imdbKey != null) rememberImdb(imdbKey, imdbId) else null
    val all = parts.filter { it.isNotBlank() } + listOfNotNull(rating?.takeIf { quiet }?.let { "IMDb ${it.label}" })
    // Garage pass 1.22: parts that don't fit whole are left off from the end (never "IMDb" without its number, or a year
    // cut to "1"); the first part always shows.
    androidx.compose.ui.layout.Layout(content = {
        all.forEachIndexed { i, p ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (i > 0) Text("·", color = t.textMuted, fontSize = TvType.meta, fontFamily = t.font)
                Text(p, color = t.textMuted, fontSize = TvType.meta, fontFamily = t.font, maxLines = 1, softWrap = false)
            }
        }
        if (!quiet) ImdbBadge(rating)
    }, modifier = modifier) { ms, c ->
        val gap = 10.dp.roundToPx()
        val loose = androidx.compose.ui.unit.Constraints()
        val ps = ms.map { it.measure(loose) }
        val placed = ArrayList<androidx.compose.ui.layout.Placeable>()
        var w = 0
        for ((i, p) in ps.withIndex()) {
            val add = (if (placed.isEmpty()) 0 else gap) + p.width
            if (i > 0 && c.hasBoundedWidth && w + add > c.maxWidth) break
            placed += p; w += add
        }
        val h = placed.maxOfOrNull { it.height } ?: 0
        layout(w.coerceAtMost(if (c.hasBoundedWidth) c.maxWidth else w), h) {
            var x = 0
            placed.forEachIndexed { i, p -> if (i > 0) x += gap; p.place(x, (h - p.height) / 2); x += p.width }
        }
    }
}

// ---------------------------------------------------------------- art

/** A title's art for wide cards and heroes: TMDB first on heroes, the provider's art first on cards (no extra calls). */
data class TileArt(val backdrop: String?, val logo: String?, val poster: String?, val plot: String?, val imdbId: String?, val tmdbYear: Int?, val trailer: String? = null,
    /** 1.22 (the pinned hero's meta line): TMDB's genres, runtime, season count, content rating and first two cast names. */
    val genres: List<String> = emptyList(), val runtimeMin: Int? = null, val seasons: Int? = null, val rating: String? = null, val cast: List<String> = emptyList(),
    /** Review 1.22 B-B2: the remote rested on this title, so its TMDB answer is its own and its IMDb id may be learned. */
    val rested: Boolean = true)

/**
 * A title's art and details. [ready] false holds the TMDB lookup back (1.22: the hero's text follows focus at once
 * from the catalog's own fields; TMDB's details join once the remote rests, so skimming a row makes no lookups).
 */
@Composable
fun rememberTileArt(state: AppState, tile: Tile, tmdbFirst: Boolean, ready: Boolean = true): TileArt {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val hasKey = remember { Tmdb.hasKey(ctx) }
    return when (tile) {
        is Tile.Series -> {
            val s = tile.show
            val needTmdb = hasKey && ready && (tmdbFirst || s.backdrop == null)
            val d = rememberTmdb(true, s.tmdb, s.title, s.year, ready = needTmdb)
            val tb = Tmdb.backdrop(d?.backdrop, state.light)
            TileArt(if (tmdbFirst) tb ?: s.backdrop else s.backdrop ?: tb, Tmdb.logo(d?.logo), s.cover, s.plot?.takeIf { it.isNotBlank() } ?: d?.overview, d?.imdbId, d?.year,
                me.proctor.shieldplayer.Trailers.pick(null, d?.videos.orEmpty()), d?.genres.orEmpty(), null, d?.seasons, d?.rating, d?.cast.orEmpty().take(2).map { it.name }, ready)
        }
        is Tile.Film -> {
            val m = tile.movie
            val d = rememberTmdb(false, m.tmdb, m.title, m.year, ready = hasKey && ready)
            TileArt(Tmdb.backdrop(d?.backdrop, state.light), Tmdb.logo(d?.logo), m.poster, d?.overview, d?.imdbId, d?.year,
                me.proctor.shieldplayer.Trailers.pick(null, d?.videos.orEmpty()), d?.genres.orEmpty(), d?.runtimeMin, null, d?.rating, d?.cast.orEmpty().take(2).map { it.name }, ready)
        }
        is Tile.Live -> TileArt(null, null, tile.channel.logo, null, null, null)
    }
}

/** Backdrop, else the poster's blurred wash, else a quiet gradient: never a blank box. */
@Composable
fun ArtFill(backdrop: String?, poster: String?, seed: String, modifier: Modifier = Modifier) {
    val t = theme
    val back = rememberImage(backdrop, ImgSpec.BACKDROP)
    val wash = if (back == null) rememberImage(poster, ImgSpec.WASH) else null
    Box(modifier) {
        when {
            back != null -> Image(back, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            wash != null -> Image(wash, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else -> {
                val c = t.monogramPalette[Math.floorMod(seed.hashCode(), t.monogramPalette.size)]
                Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(c, Color(0xFF0E0F12)))))
            }
        }
    }
}

// ---------------------------------------------------------------- the wide card

/**
 * The landscape row card (1.22.2, Prime Video's rows; 1.17's Continue Watching card made the shape). 16:9 at
 * [UiSizes.landscapeW] times the View option's size. A row uses it only when its titles have landscape art
 * ([CardArt.rowLandscape], decided when the screen opens), so a row has one card design. Art: the provider's backdrop
 * or a TMDB backdrop already known ([CardArt.backdrop], in memory, picked once per card: it never changes under the
 * viewer); [lookup] (Continue Watching, New Episodes) keeps 1.17's per-card TMDB lookup and title logo. While the art
 * loads the card is the plain tile colour (review A-S3: no poster first, then a swap). A title with no landscape art
 * (past a row's first ten) shows its poster on its own blurred wash. Badges: NEW or the watched check top right (the
 * Top 10 rank goes top left, review A-S4). In Looks whose hero names the focused title, no "38 min left" and no S1:E3
 * on the card; Clean pills keeps both (review A-S5).
 */
@Composable
fun LandscapeCard(state: AppState, tile: Tile, isNew: Boolean, onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier = Modifier, onFocused: () -> Unit = {}, lookup: Boolean = false) {
    val t = theme
    val z = me.proctor.shieldplayer.ui.LocalUiSize.current
    val heroNames = me.proctor.shieldplayer.ui.LocalLandscapeRows.current
    val view = me.proctor.shieldplayer.ui.LocalCardScale.current / z.cardBase
    val w = if (heroNames) z.landscapeW * view else Dims.episodeW * z.cardBase; val h = w * 9f / 16f // Clean pills: as in 1.22.0
    val shape = RoundedCornerShape(minOf(t.cardRadius, 12.dp))
    val interaction = remember { MutableInteractionSource() }
    // Review 1.19 B N7: focus read from the focus system, not interactions (a focus requested before the
    // interaction collector started was missed, so a card opened focused showed no ring at font scale 1.15).
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused) { if (focused) onFocused() }
    val (title, resume) = when (tile) {
        is Tile.Series -> tile.show.title to (tile.resume ?: state.resumeByShow[tile.show.id])
        is Tile.Film -> tile.movie.title to (tile.resume ?: state.resumeByMovie[tile.movie.id])
        is Tile.Live -> tile.channel.name to null
    }
    val left = resume?.let { Looks.timeLeft(it.positionMs, it.durationMs) }
    val sub = left ?: if (isNew) "New episodes" else if (tile is Tile.Series) "Next episode" else "Ready to play"
    val light = state.light
    val looked = if (lookup) rememberTileArt(state, tile, tmdbFirst = false) else null
    val backdrop = if (looked != null) looked.backdrop else remember(tile.key, light) { me.proctor.shieldplayer.CardArt.backdrop(tile, light) }
    val poster = looked?.poster ?: when (tile) { is Tile.Series -> tile.show.cover; is Tile.Film -> tile.movie.poster; is Tile.Live -> tile.channel.logo }
    Card(onClick = onClick, onLongClick = onLongClick, interactionSource = interaction,
        modifier = modifier.onFocusChanged { focused = it.hasFocus }.a11y("$title" + (resume?.label?.let { ", $it" } ?: "") + (resume?.let { ", ${(it.progress * 100).toInt()}% watched" } ?: ""))
            .width(w).height(h).focusRing(focused, minOf(t.cardRadius, 12.dp), t.focusScale).let { if (focused) it.probe("focusedcard") else it }.probe("landcard"),
        shape = CardDefaults.shape(shape), colors = CardDefaults.colors(containerColor = t.tile, focusedContainerColor = t.tileFocused),
        scale = CardDefaults.scale(focusedScale = t.focusScale),
        border = CardDefaults.border(focusedBorder = Border(BorderStroke(0.dp, Color.Transparent), shape = shape)),
        glow = CardDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp))) {
        Box(Modifier.fillMaxSize()) {
            if (backdrop != null) {
                val back = rememberImage(backdrop, if (lookup) ImgSpec.BACKDROP else ImgSpec.CARD)
                if (back != null) Image(back, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Color(0xD9000000))))
                val logo = if (looked != null) rememberImage(looked.logo, ImgSpec.CLEARLOGO) else null
                if (logo != null) Image(logo, null, contentScale = ContentScale.Fit, alignment = Alignment.BottomStart,
                    modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 14.dp).width(w * 0.6f).height(h * 0.32f))
                else CardTitle(title, Modifier.align(Alignment.BottomStart).padding(start = 12.dp, end = 12.dp, bottom = 12.dp))
            } else PosterOnWash(poster, title, h)
            if (!heroNames) {
                // Clean pills (no hero names the focused title): 1.20's labels stay, on one top line so they never overlap.
                Row(Modifier.align(Alignment.TopStart).fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    if (focused) ArtChip(sub, Modifier.weight(1f, fill = false).padding(end = 6.dp).probe("cw_timeleft")) else Spacer(Modifier.weight(1f))
                    resume?.label?.let { ArtChip(it, Modifier.probe("cw_episode")) }
                }
            }
            val labelTopEnd = !heroNames && resume?.label != null
            if (isNew && resume == null && !labelTopEnd) ArtChip("NEW", Modifier.align(Alignment.TopEnd).padding(8.dp), accent = true)
            // 1.17: a fully watched title shows a check.
            val done = when (tile) { is Tile.Film -> tile.movie.id in state.watchedMovieIds; is Tile.Series -> state.showFullyWatched(tile.show); else -> false }
            if (done && resume == null && !isNew) Box(Modifier.align(Alignment.TopEnd).padding(8.dp).size(26.dp).clip(CircleShape).background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
                LookIconView(LookIcon.CHECK, Color.White, 16.dp)
            }
            resume?.let { r ->
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(5.dp).background(Color.White.copy(alpha = 0.22f)).probe("cw_progress")) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(r.progress.coerceIn(0.02f, 1f)).background(t.accent))
                }
            }
        }
    }
}

/**
 * A card's title over its art (review 1.22.2 B-S6): up to two lines that break between words, never inside one. The
 * size steps down (20, 18, 16 sp) until the longest word fits the card; if even 16 sp can't hold it, one line that
 * ends in an ellipsis.
 */
@Composable
fun CardTitle(title: String, modifier: Modifier = Modifier, color: Color = Color.White) {
    val t = theme
    androidx.compose.foundation.layout.BoxWithConstraints(modifier) {
        val measurer = androidx.compose.ui.text.rememberTextMeasurer()
        val maxW = constraints.maxWidth
        val words = remember(title) { title.split(' ').filter { it.isNotEmpty() } }
        val size = remember(title, maxW) {
            listOf(20, 18, 16).firstOrNull { sz ->
                val style = androidx.compose.ui.text.TextStyle(fontSize = sz.sp, fontWeight = FontWeight.ExtraBold, fontFamily = t.font)
                words.all { wd -> measurer.measure(wd, style, softWrap = false, maxLines = 1).size.width <= maxW }
            }
        }
        val sp = (size ?: 16).sp
        Text(title, color = color, fontSize = sp, fontWeight = FontWeight.ExtraBold, fontFamily = t.font, maxLines = if (size == null) 1 else 2,
            softWrap = size != null, overflow = TextOverflow.Ellipsis, lineHeight = sp * 1.12f,
            style = androidx.compose.ui.text.TextStyle(lineBreak = androidx.compose.ui.text.style.LineBreak.Heading))
    }
}

/** A landscape card with no landscape art: the poster at full height on its blurred wash, the title beside it. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.PosterOnWash(poster: String?, title: String, h: Dp) {
    val t = theme
    val img = rememberImage(poster, ImgSpec.POSTER)
    val wash = rememberImage(poster, ImgSpec.WASH)
    if (wash != null) Image(wash, null, contentScale = ContentScale.Crop, alpha = 0.75f, modifier = Modifier.fillMaxSize())
    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color.Transparent, 0.3f to Color(0x66000000), 1f to Color(0xB3000000))))
    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(h * 2f / 3f).fillMaxHeight().background(t.tile)) {
            if (img != null) Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        CardTitle(title, Modifier.padding(horizontal = 10.dp))
    }
}

/** Clean pills: the round play button on the focused poster. */
@Composable
fun androidx.compose.foundation.layout.BoxScope.PlayGlyph(visible: Boolean) {
    if (!visible) return
    val t = theme
    Box(Modifier.align(Alignment.Center).size(48.dp).clip(CircleShape).background(t.accent), contentAlignment = Alignment.Center) {
        LookIconView(LookIcon.PLAY, t.onAccent, 18.dp, Modifier.padding(start = 3.dp))
    }
}

// ---------------------------------------------------------------- the hero

/** One item the Home hero can show. The art comes later (rememberTileArt), so building these costs nothing. */
data class HeroItem(val tile: Tile, val kicker: String, val primary: String)

/** Home's hero row, for OK-plays and focus bookkeeping. */
val HERO_ROW = BrowseRow("home:hero", "Featured", emptyList(), me.proctor.shieldplayer.RowStyle.POSTER)

/**
 * Up to [Looks.HERO_MAX] items: Featured first, then Continue Watching, New Episodes and recently added titles.
 * Live channels are left to the rows (a channel has no backdrop to lead with).
 */
fun heroItems(state: AppState, rows: List<BrowseRow>): List<HeroItem> {
    val out = LinkedHashMap<String, HeroItem>()
    fun add(t: Tile, kicker: String) {
        if (t is Tile.Live || out.size >= Looks.HERO_MAX || t.key in out) return
        out[t.key] = HeroItem(t, kicker, primaryLabel(state, t))
    }
    rows.firstOrNull { it.id == "home:featured" }?.tiles?.forEach { add(it, if (it is Tile.Series) "Next episode" else "New and top rated") }
    rows.firstOrNull { it.id == AppState.CONTINUE }?.tiles?.take(2)?.forEach { add(it, "Continue watching") }
    rows.firstOrNull { it.id == AppState.NEW_EPISODES }?.tiles?.take(2)?.forEach { add(it, "New episode") }
    rows.firstOrNull { it.id == "shows:new" }?.tiles?.take(2)?.forEach { add(it, "Recently updated") }
    rows.firstOrNull { it.id == "movies:new" }?.tiles?.take(2)?.forEach { add(it, "Recently added") }
    // Movies and Shows: the first titles of the first rows.
    if (out.isEmpty()) rows.take(3).forEach { r -> r.tiles.firstOrNull()?.let { add(it, kickerFor(state, it)) } }
    return out.values.toList()
}

fun primaryLabel(state: AppState, t: Tile): String = when (t) {
    is Tile.Series -> (t.resume ?: state.resumeByShow[t.show.id])?.label?.let { "Resume $it" }
        ?: if (state.newEpisodeCounts.containsKey(t.show.id)) "Play new episode" else "Play"
    is Tile.Film -> if ((t.resume ?: state.resumeByMovie[t.movie.id]) != null) "Resume" else "Play"
    is Tile.Live -> "Watch"
}

/** The hero's current item: slow rotation (12 s) only while the remote is idle (10 s), never while it's in use. */
class HeroState(val items: List<HeroItem>) {
    var index by mutableIntStateOf(0)
    var shownSince by mutableLongStateOf(System.currentTimeMillis())
    /** The focused title the hero follows (1.17, Prime Video pattern); rotation pauses while one is set. */
    var followed by androidx.compose.runtime.mutableStateOf<HeroItem?>(null)
    /**
     * 1.22: the title whose backdrop (and TMDB details) shows. The text follows focus at once ([followed]); the art
     * waits for the remote to rest ([Looks.FOLLOW_DEBOUNCE_MS], never while a key is held), so fast scrolling neither
     * flickers nor decodes every card's backdrop.
     */
    var artFollowed by androidx.compose.runtime.mutableStateOf<HeroItem?>(null)
    val current get() = followed ?: items.getOrNull(index)
    /** The item whose backdrop shows: the rested one, else (nothing followed yet) the rotation's. */
    val artCurrent get() = (if (followed == null) null else artFollowed) ?: items.getOrNull(index)
    /** True once the remote rested on [current]: its TMDB details may be looked up. */
    val rested get() = followed == null || artFollowed?.tile?.key == followed?.tile?.key
    fun follow(t: Tile, state: AppState) { if (followed?.tile?.key != t.key) followed = HeroItem(t, kickerFor(state, t), primaryLabel(state, t)) }
    fun followArt(t: Tile) { if (artFollowed?.tile?.key != t.key) artFollowed = followed?.takeIf { it.tile.key == t.key } ?: HeroItem(t, "", "") }
    fun unfollow() { followed = null; artFollowed = null }
}

fun kickerFor(state: AppState, t: Tile): String = when (t) {
    is Tile.Series -> if ((t.resume ?: state.resumeByShow[t.show.id]) != null) "Continue watching" else if (state.newEpisodeCounts.containsKey(t.show.id)) "New episodes" else "Series"
    is Tile.Film -> if ((t.resume ?: state.resumeByMovie[t.movie.id]) != null) "Continue watching" else "Movie"
    is Tile.Live -> "Live"
}

@Composable
fun rememberHeroState(state: AppState, rows: List<BrowseRow>, rotate: Boolean): HeroState {
    val items = remember(rows) { heroItems(state, rows) }
    val hs = remember(items.map { it.tile.key }) { HeroState(items) }
    if (rotate && !state.light) LaunchedEffect(hs) {
        while (true) {
            delay(1_000)
            val now = System.currentTimeMillis()
            if (hs.followed == null && Looks.heroShouldAdvance(now, RemoteIdle.lastKeyMs, hs.shownSince, hs.items.size, RemoteIdle.heroButtonFocused)) {
                hs.index = (hs.index + 1) % hs.items.size; hs.shownSince = now
            }
        }
    }
    return hs
}

/** The hero's text block, shared by the three Looks: kicker, logo or title, meta with IMDb, synopsis. */
@Composable
fun HeroText(state: AppState, item: HeroItem, art: TileArt, titleSize: androidx.compose.ui.unit.TextUnit, maxPlot: Int = 2, kicker: Boolean = true, titleLines: Int = 2, logoH: Dp = 84.dp) {
    val t = theme
    val (title, year, genre) = when (val tl = item.tile) {
        is Tile.Series -> Triple(tl.show.title, tl.show.year ?: art.tmdbYear, tl.show.genre?.split(',')?.take(2)?.joinToString(", ") { it.trim() })
        is Tile.Film -> Triple(tl.movie.title, tl.movie.year ?: art.tmdbYear, state.categoryName(tl.movie.categoryId)?.let { me.proctor.shieldplayer.Catalog.leagueOf(it) ?: null })
        is Tile.Live -> Triple(tl.channel.name, null, null)
    }
    if (kicker) Text(item.kicker.uppercase(), color = t.accent, fontSize = TvType.floor, fontWeight = FontWeight.Bold, fontFamily = t.font, letterSpacing = 2.sp)
    LookTitle(art.logo, title, titleSize, maxH = logoH, maxLines = titleLines)
    val key = when (val tl = item.tile) { is Tile.Series -> "s:${tl.show.id}"; is Tile.Film -> "m:${tl.movie.id}"; else -> null }
    // 1.22 (pinned hero): the meta line says what it is (Movie · genres · year · runtime · rating; Series · genre · year ·
    // seasons). Review 1.22 B-S5: "Slides away" keeps 1.21's words exactly (year · genre · S1:E3).
    val pinnedMode = LocalPinnedHero.current
    MetaRow(if (pinnedMode) heroMetaParts(state, item, art) else listOfNotNull(year?.toString(), genre, (item.tile as? Tile.Series)?.let { s -> (s.resume ?: state.resumeByShow[s.show.id])?.label }),
        key, heroImdbToLearn(art), quiet = true)
    (if (pinnedMode) heroDescription(state, item, art) else art.plot)?.let { Text(it, color = t.text.copy(alpha = 0.85f), fontSize = TvType.body, fontFamily = t.font, maxLines = maxPlot, overflow = TextOverflow.Ellipsis, lineHeight = 27.sp) }
}

/**
 * The hero's text over its buttons, shared by the Looks (living room 1.17 #1). The buttons are measured first and
 * always get their full height; the text gets what is left, clipped (the synopsis ellipsizes) when a TMDB logo, a
 * long plot or the TV's font scale makes it taller than the hero. Before this a fixed-height column handed the
 * buttons whatever the text left over, and on the Shield that was too little to draw "Resume".
 */
@Composable
fun HeroStack(text: @Composable () -> Unit, buttons: @Composable () -> Unit, modifier: Modifier = Modifier, gap: Dp = 10.dp, bottom: Boolean = false) {
    androidx.compose.ui.layout.Layout(
        contents = listOf({ Column(Modifier.clipToBounds(), verticalArrangement = Arrangement.spacedBy(6.dp)) { text() } }, buttons),
        modifier = modifier,
    ) { (textM, buttonM), c ->
        val loose = c.copy(minWidth = 0, minHeight = 0)
        val gapPx = gap.roundToPx()
        val b = buttonM.map { it.measure(loose.copy(maxHeight = androidx.compose.ui.unit.Constraints.Infinity)) }
        val bh = b.maxOfOrNull { it.height } ?: 0
        val room = if (c.hasBoundedHeight) (c.maxHeight - bh - gapPx).coerceAtLeast(0) else androidx.compose.ui.unit.Constraints.Infinity
        // Garage 1.15 check: under the screenshot tests, note when the text needs more room than the block gives it.
        if (me.proctor.shieldplayer.ui.UiProbe.on && c.hasBoundedHeight) runCatching {
            val need = textM.maxOfOrNull { it.maxIntrinsicHeight(c.maxWidth) } ?: 0
            if (need > room + 1) me.proctor.shieldplayer.ui.UiProbe.values["hero-text-clipped"] = "needs $need px, has $room"
        }
        val tx = textM.map { it.measure(loose.copy(maxHeight = room)) }
        val th = tx.maxOfOrNull { it.height } ?: 0
        val w = maxOf(tx.maxOfOrNull { it.width } ?: 0, b.maxOfOrNull { it.width } ?: 0).coerceIn(c.minWidth, c.maxWidth)
        val h = (th + gapPx + bh).coerceIn(c.minHeight, if (c.hasBoundedHeight) c.maxHeight else Int.MAX_VALUE)
        // [bottom] (1.19 Compact): the text and buttons sit low in the block, on the art's faded part, by the rows.
        val y0 = if (bottom) (h - th - gapPx - bh).coerceAtLeast(0) else 0
        layout(w, h) {
            tx.forEach { it.place(0, y0) }
            b.forEach { it.place(0, y0 + th + gapPx) }
        }
    }
}

/** The hero's buttons, shared: Resume or Play (plays at once), Episodes or Details, and My List. */
@Composable
fun HeroButtons(state: AppState, item: HeroItem, firstFocus: androidx.compose.ui.focus.FocusRequester?, modifier: Modifier = Modifier) {
    val tile = item.tile
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { RemoteIdle.heroButtonFocused = false } }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Row(modifier.then(Modifier.onFocusChanged {
        RemoteIdle.heroButtonFocused = it.hasFocus
        // Review 1.22.2 B-N11: once per TV, say where Details and My List went (the hero has one button now).
        if (it.hasFocus && me.proctor.shieldplayer.Prefs.firstTime(ctx, "hint_hero_hold_ok")) state.showToast("Hold OK for Details and My List")
    }), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        // Hold OK on the hero's Play: the same options as on a card (Remove from Continue Watching among them).
        val options = me.proctor.shieldplayer.ui.LocalTileOptions.current
        PrimaryPill(item.primary, onClick = { state.playNow(tile, HERO_ROW) },
            modifier = if (firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier,
            onLongClick = options?.let { o -> { state.runAfterOkUp { o(tile, HERO_ROW) } } })
        // 1.22.2 (owner, simpler hero): Play or Resume only. Details / Episodes and My List moved to Hold OK on this button
        // (the same options menu as a card: Details, Add to My Shows / My Movies ...), so the basic remote reaches both.
    }
}

/**
 * The title's TMDB logo (transparent PNG, at most [maxH] tall), else the title as text. Long titles step down a
 * size so the page below them keeps its room.
 */
@Composable
fun LookTitle(logo: String?, title: String, size: androidx.compose.ui.unit.TextUnit, maxH: Dp = 84.dp, maxLines: Int = 2) {
    val t = theme
    val img = rememberImage(logo, ImgSpec.CLEARLOGO)
    if (img != null) {
        Image(img, null, contentScale = ContentScale.Fit, alignment = Alignment.CenterStart,
            modifier = Modifier.width(360.dp).height(maxH))
        return
    }
    val s = if (title.length > 18) size * 0.78f else size
    Text(title, color = Color.White, fontSize = s, fontWeight = t.titleWeight, fontFamily = t.font, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
        lineHeight = s * 1.04f, letterSpacing = t.titleTracking)
}


// ---------------------------------------------------------------- 1.19: the compact hero, its scrim and its motion

/**
 * The hero's text in Compact (spec 1.19): the title (logo or text) with the meta beside it on one line, then one line
 * of description. No kicker. Words keep their sizes (meta 18 sp, description 20 sp); only the empty space goes.
 */
@Composable
fun HeroTextCompact(state: AppState, item: HeroItem, art: TileArt, titleSize: androidx.compose.ui.unit.TextUnit = 30.sp) {
    val t = theme
    val (title, year, genre) = when (val tl = item.tile) {
        is Tile.Series -> Triple(tl.show.title, tl.show.year ?: art.tmdbYear, tl.show.genre?.split(',')?.firstOrNull()?.trim())
        is Tile.Film -> Triple(tl.movie.title, tl.movie.year ?: art.tmdbYear, state.categoryName(tl.movie.categoryId)?.let { me.proctor.shieldplayer.Catalog.leagueOf(it) ?: null })
        is Tile.Live -> Triple(tl.channel.name, null, null)
    }
    val key = when (val tl = item.tile) { is Tile.Series -> "s:${tl.show.id}"; is Tile.Film -> "m:${tl.movie.id}"; else -> null }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        val img = rememberImage(art.logo, ImgSpec.CLEARLOGO)
        // The logo at its own width (up to 220 dp), so the meta sits right after it (garage 1.19: a fixed box left a gap).
        if (img != null) Image(img, title, contentScale = ContentScale.Fit, alignment = Alignment.CenterStart, modifier = Modifier.height(36.dp).widthIn(max = 220.dp))
        else Text(title, color = Color.White, fontSize = if (title.length > 18) titleSize * 0.8f else titleSize, fontWeight = t.titleWeight, fontFamily = t.font,
            maxLines = 1, overflow = TextOverflow.Ellipsis, letterSpacing = t.titleTracking, modifier = Modifier.widthIn(max = 300.dp))
        // Beside the title there is room for three parts and IMDb. Pinned: kind, one genre, then the episode being watched
        // (review 1.22 B-S4: S1:E3 stays, as in 1.20's minimal pass) or the year. Slides away: 1.21's year · genre · S1:E3.
        val ep = (item.tile as? Tile.Series)?.let { s -> (s.resume ?: state.resumeByShow[s.show.id])?.label }
        MetaRow(if (LocalPinnedHero.current) HeroMeta.compact(heroMetaParts(state, item, art), ep) else listOfNotNull(year?.toString(), genre, ep),
            key, heroImdbToLearn(art), quiet = true)
    }
    // Review 1.19 B N4 and D2: the line is always there, so the hero's height never changes when TMDB's description
    // arrives late (rows would move under focus). Until then, or with none, it names the provider's category.
    val fallback = when (val tl = item.tile) {
        is Tile.Film -> state.categoryName(tl.movie.categoryId)
        is Tile.Series -> state.categoryName(tl.show.categoryId)
        else -> null
    }
    val plot = art.plot?.takeIf { it.isNotBlank() } ?: (if (LocalPinnedHero.current) heroDescription(state, item, art)?.takeIf { fallback == null || it != quietCategory(fallback) } else null)
    // Review 1.20: the category stands in quietly, in sentence case ("Staff picks", not "STAFF PICKS").
    Text(plot ?: fallback?.let { quietCategory(it) } ?: " ", color = if (plot != null) t.text.copy(alpha = 0.9f) else t.textMuted, fontSize = TvType.body, fontFamily = t.font,
        maxLines = 1, minLines = 1, overflow = TextOverflow.Ellipsis)
}

/**
 * The scrim under a hero's text (spec 1.19): at least [TEXT_ALPHA] of the page colour wherever text sits, so over
 * pure white art the text and the muted meta keep 4.5:1 (HeroScrimTest), then fading out over [FADE] of the width.
 */
object HeroScrim {
    const val TEXT_ALPHA = 0.82f
    const val EDGE_ALPHA = 0.94f
    const val FADE = 0.28f

    /** Horizontal stops for text that ends [textEnd] of the way across (from the start, or from the end). */
    fun stops(textEnd: Float, fromEnd: Boolean, base: Color): Array<Pair<Float, Color>> {
        val e = textEnd.coerceIn(0.05f, 0.95f); val f = (e + FADE).coerceAtMost(1f)
        val s = arrayOf(0f to base.copy(alpha = EDGE_ALPHA), e to base.copy(alpha = TEXT_ALPHA), f to base.copy(alpha = 0f))
        return if (!fromEnd) s else s.map { (x, c) -> (1f - x) to c }.reversed().toTypedArray()
    }

    /** The alpha at [x] (0..1 across) for [stops]: for tests and the probe. */
    fun alphaAt(x: Float, textEnd: Float, fromEnd: Boolean = false): Float {
        val st = stops(textEnd, fromEnd, Color.Black)
        if (x <= st.first().first) return st.first().second.alpha
        for (i in 1 until st.size) if (x <= st[i].first) {
            val (x0, c0) = st[i - 1]; val (x1, c1) = st[i]
            return c0.alpha + (c1.alpha - c0.alpha) * ((x - x0) / (x1 - x0).coerceAtLeast(1e-6f))
        }
        return st.last().second.alpha
    }

    /** WCAG contrast of [text] over [art] seen through a scrim of [base] at [alpha] (blended in sRGB, as drawn). */
    fun contrast(text: Color, art: Color, base: Color, alpha: Float): Double {
        fun mix(a: Float, b: Float) = b * alpha + a * (1 - alpha)
        val bg = Color(mix(art.red, base.red), mix(art.green, base.green), mix(art.blue, base.blue))
        fun lum(c: Color): Double {
            fun ch(v: Float): Double = if (v <= 0.04045f) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
            return 0.2126 * ch(c.red) + 0.7152 * ch(c.green) + 0.0722 * ch(c.blue)
        }
        val a = lum(text); val b = lum(bg)
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }
}

/** Draws [HeroScrim] across the whole box. */
@Composable
fun HeroTextScrim(textEnd: Float, modifier: Modifier = Modifier, fromEnd: Boolean = false) {
    val base = theme.backgroundSolid
    Box(modifier.background(Brush.horizontalGradient(*HeroScrim.stops(textEnd, fromEnd, base))))
}

/**
 * How much of the hero shows: 1 at rest, 0 once focus is down in the rows (spec 1.19: it slides up and the art dims
 * over [Looks.HERO_SLIDE_MS], calm, no Ken Burns). Instant with reduced motion.
 */
@Composable
fun rememberHeroReveal(away: Boolean): androidx.compose.runtime.State<Float> {
    val reduced = me.proctor.shieldplayer.ui.rememberReducedMotion()
    return androidx.compose.animation.core.animateFloatAsState(if (away) 0f else 1f,
        if (reduced) androidx.compose.animation.core.snap() else androidx.compose.animation.core.tween(Looks.HERO_SLIDE_MS, easing = androidx.compose.animation.core.LinearOutSlowInEasing),
        label = "heroReveal")
}

/** A provider category for the hero's quiet line: sentence case ("STAFF PICKS" reads "Staff picks"); mixed case is kept. Pure. */
internal fun quietCategory(name: String): String {
    val n = name.trim()
    if (n.any { it.isLowerCase() }) return n
    val lower = n.lowercase()
    return lower.replaceFirstChar { it.titlecase() }
}


// ---------------------------------------------------------------- 1.22: the pinned hero's text

/**
 * The hero's meta line (1.22, owner: "its hard to tell what some of these show are movies are - just from album art
 * alone"): it always says what kind of thing it is, then what it's about. Pure (HeroMetaTest).
 * - Movie: Movie · up to two genres · year · runtime · content rating
 * - Show: Series · genre · year · N seasons, or the S1:E2 being watched
 * - Live: Live · league or category · what's on now and its times
 */
object HeroMeta {
    fun movie(genres: List<String>, year: Int?, runtimeMin: Int?, rating: String?): List<String> = listOfNotNull(
        "Movie", genres.take(2).joinToString(", ").takeIf { it.isNotBlank() }, year?.toString(), runtimeMin?.takeIf { it > 0 }?.let { runtime(it) }, rating?.takeIf { it.isNotBlank() })

    fun show(genre: String?, year: Int?, seasons: Int?, episode: String?, listed: Int? = null): List<String> = listOfNotNull(
        "Series", genre?.takeIf { it.isNotBlank() }, year?.toString(), episode ?: seasonsLabel(seasons, listed))

    /**
     * 1.31 (owner, Dune: Prophecy: "on the home screen it says 2 seasons and when i click in it says one season"):
     * [have] = seasons the provider has episodes for, [listed] = TMDB's count, which includes a season once it's
     * announced. The provider's count wins; when TMDB lists more, say what's coming. Unknown provider count falls
     * back to TMDB's.
     */
    fun seasonsLabel(have: Int?, listed: Int?): String? {
        fun n(k: Int) = if (k == 1) "1 season" else "$k seasons"
        val h = have?.takeIf { it > 0 } ?: return listed?.takeIf { it > 0 }?.let { n(it) }
        val l = listed ?: return n(h)
        return when {
            l == h + 1 -> "${n(h)} \u00B7 S$l coming"
            l > h -> "${n(h)} of $l"
            else -> n(h)
        }
    }

    fun live(category: String?, now: String?, times: String?): List<String> = listOfNotNull("Live", category?.takeIf { it.isNotBlank() }, now, times)

    /**
     * The compact rest hero's three parts beside the title (review 1.22 B-S4): the kind, one genre, then the episode
     * being watched when there is one, else the year.
     */
    fun compact(parts: List<String>, episode: String?): List<String> {
        val kind = parts.firstOrNull() ?: return emptyList()
        val genre = parts.getOrNull(1)?.takeIf { it.none(Char::isDigit) }?.substringBefore(", ")
        val year = parts.firstOrNull { it.length == 4 && it.all(Char::isDigit) }
        return listOfNotNull(kind, genre, episode ?: year)
    }

    /** "1h 52m", "48m". */
    fun runtime(min: Int): String = if (min >= 60) "${min / 60}h" + (if (min % 60 > 0) " ${min % 60}m" else "") else "${min}m"

    /**
     * The two-line description: TMDB's overview (or the provider's plot), else the genre and the first two cast names
     * ("Drama. With Harrison Ford and Ryan Gosling."), else the provider's category in sentence case.
     */
    fun description(plot: String?, genre: String?, cast: List<String>, category: String?): String? {
        plot?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val g = genre?.trim()?.takeIf { it.isNotEmpty() }
        val c = cast.filter { it.isNotBlank() }.take(2).takeIf { it.isNotEmpty() }?.joinToString(" and ")
        if (g != null || c != null) return listOfNotNull(g?.let { "$it." }, c?.let { "With $it." }).joinToString(" ")
        return category?.let { quietCategory(it) }
    }

    /** The small line under the description (Prime Video's "Included with Prime"): the most useful one fact, or null. */
    fun note(timeLeft: String?, newEpisodes: Int?, top10Rank: Int?, inMyList: Boolean, watched: Boolean): String? = when {
        timeLeft != null -> "Resume \u00B7 $timeLeft"
        newEpisodes != null && newEpisodes > 0 -> if (newEpisodes == 1) "1 new episode" else "$newEpisodes new episodes"
        top10Rank != null -> "#$top10Rank in the Top 10 on Netflix this week"
        watched -> "\u2713 Watched"
        inMyList -> "\u2713 In My List"
        else -> null
    }
}

/** The meta parts for [item] (HeroMeta), from the catalog at once and TMDB once it's in. */
@Composable
fun heroMetaParts(state: AppState, item: HeroItem, art: TileArt): List<String> = when (val tl = item.tile) {
    // Review 1.22 B-N1 and the sparse-hero NIT: a title TMDB can't match still says the best the provider has (its
    // category as the genre, the provider's star rating).
    is Tile.Film -> HeroMeta.movie(art.genres.ifEmpty { listOfNotNull(state.categoryName(tl.movie.categoryId)?.let { me.proctor.shieldplayer.Catalog.leagueOf(it) ?: quietCategory(it) }) },
        tl.movie.year ?: art.tmdbYear, art.runtimeMin, art.rating ?: tl.movie.rating?.takeIf { it > 0 }?.let { "\u2605 %.1f".format(java.util.Locale.US, it) })
    is Tile.Series -> HeroMeta.show(tl.show.genre?.split(',')?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: art.genres.firstOrNull(),
        tl.show.year ?: art.tmdbYear, state.providerSeasons(tl.show), (tl.resume ?: state.resumeByShow[tl.show.id])?.label, art.seasons)
    is Tile.Live -> {
        val nn = state.guide.nowNext(tl.channel, System.currentTimeMillis() / 1000)
        HeroMeta.live(state.categoryName(tl.channel.categoryId)?.let { me.proctor.shieldplayer.Catalog.leagueOf(it) ?: quietCategory(it) },
            nn?.now?.title, nn?.now?.let { "${me.proctor.shieldplayer.ui.formatTime(it.start)} \u2013 ${me.proctor.shieldplayer.ui.formatTime(it.stop)}" })
    }
}

/** The two lines for [item] (HeroMeta.description); for a channel, what's on next. */
@Composable
fun heroDescription(state: AppState, item: HeroItem, art: TileArt): String? = when (val tl = item.tile) {
    // Without TMDB the meta line already names the category, so the description doesn't repeat it.
    is Tile.Film -> HeroMeta.description(art.plot, art.genres.firstOrNull(), art.cast, state.categoryName(tl.movie.categoryId)?.takeIf { art.genres.isNotEmpty() })
    is Tile.Series -> HeroMeta.description(art.plot, tl.show.genre?.split(',')?.firstOrNull()?.trim() ?: art.genres.firstOrNull(), art.cast, state.categoryName(tl.show.categoryId))
    is Tile.Live -> state.guide.nowNext(tl.channel, System.currentTimeMillis() / 1000)?.next?.let { "Next at ${me.proctor.shieldplayer.ui.formatTime(it.start)}: ${it.title}" }
        ?: (tl.channel.number?.let { "Channel $it" } ?: "Live channel")
}

/** The note for [item] (HeroMeta.note). */
fun heroNote(state: AppState, item: HeroItem, rank: Int?): String? = when (val tl = item.tile) {
    is Tile.Film -> HeroMeta.note((tl.resume ?: state.resumeByMovie[tl.movie.id])?.let { Looks.timeLeft(it.positionMs, it.durationMs) }, null, rank,
        state.inMyList(tl), tl.movie.id in state.watchedMovieIds)
    is Tile.Series -> HeroMeta.note((tl.resume ?: state.resumeByShow[tl.show.id])?.let { Looks.timeLeft(it.positionMs, it.durationMs) }, state.newEpisodeCounts[tl.show.id], rank,
        state.inMyList(tl), state.showFullyWatched(tl.show))
    is Tile.Live -> if (state.isFavorite(tl.channel.streamId)) "\u2605 Favorite channel" else null
}

/** The title as the hero shows it: the TMDB logo when it's cached, else the title as text (never the poster alone). */
@Composable
fun HeroTitle(item: HeroItem, art: TileArt, size: androidx.compose.ui.unit.TextUnit, logoH: Dp, maxW: Dp = 300.dp) {
    val t = theme
    val title = when (val tl = item.tile) { is Tile.Series -> tl.show.title; is Tile.Film -> tl.movie.title; is Tile.Live -> tl.channel.name }
    val img = rememberImage(art.logo, ImgSpec.CLEARLOGO)
    if (img != null) Image(img, title, contentScale = ContentScale.Fit, alignment = Alignment.CenterStart, modifier = Modifier.height(logoH).widthIn(max = maxW))
    else Text(title, color = Color.White, fontSize = if (title.length > 22) size * 0.82f else size, fontWeight = t.titleWeight, fontFamily = t.font,
        maxLines = 1, overflow = TextOverflow.Ellipsis, letterSpacing = t.titleTracking)
}

/**
 * 1.22: the pinned hero's text, shown while focus is in the rows: the title (logo or text), one meta line that says
 * what it is (HeroMeta), two lines of description, and a small note line. Every line keeps its height whether or not
 * it has words yet, so the rows under it never move. Shared by Cinematic and Library rail.
 */
@Composable
fun PinnedHeroText(state: AppState, item: HeroItem, art: TileArt, rank: Int?, titleSize: androidx.compose.ui.unit.TextUnit = 30.sp, inline: Boolean = false) {
    val t = theme
    // 1.22.2 (Prime Video's hero): each line on its own with room between them (8 dp; 1.22.0 had 4).
    Column(verticalArrangement = Arrangement.spacedBy(if (inline) 4.dp else 8.dp), modifier = Modifier.probe("pinned-text").clipToBounds()) {
        val key = when (val tl = item.tile) { is Tile.Series -> "s:${tl.show.id}"; is Tile.Film -> "m:${tl.movie.id}"; else -> null }
        // [inline] (Library rail's shorter card): the meta sits beside the title, as in the compact hero.
        if (inline) Row(Modifier.height(38.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            HeroTitle(item, art, titleSize, 34.dp, maxW = 220.dp)
            MetaRow(heroMetaParts(state, item, art), key, heroImdbToLearn(art), quiet = true)
        } else {
            Box(Modifier.height(38.dp), contentAlignment = Alignment.CenterStart) { HeroTitle(item, art, titleSize, 36.dp) }
            MetaRow(heroMetaParts(state, item, art), key, heroImdbToLearn(art), quiet = true)
        }
        Text(heroDescription(state, item, art) ?: " ", color = t.text.copy(alpha = 0.88f), fontSize = TvType.body, fontFamily = t.font,
            maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 27.sp)
        val note = heroNote(state, item, rank)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(24.dp)) {
            if (note != null) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(t.accent))
                Spacer(Modifier.width(8.dp))
                Text(note, color = t.textMuted, fontSize = TvType.floor, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * Review 1.22 B-B2: the IMDb id a hero may teach the library (Imdb.learn writes it to disk): only the rested title's own
 * TMDB answer, never one seen while skimming. The rating itself still shows from what's already known.
 */
fun heroImdbToLearn(art: TileArt): String? = art.imdbId.takeIf { art.rested }
