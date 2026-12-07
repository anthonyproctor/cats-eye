package me.proctor.shieldplayer.ui.looks

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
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
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.Episode
import me.proctor.shieldplayer.ImgSpec
import me.proctor.shieldplayer.LookId
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.Tile
import me.proctor.shieldplayer.rememberImage
import me.proctor.shieldplayer.ui.Dims
import me.proctor.shieldplayer.ui.Panel
import me.proctor.shieldplayer.ui.PillButton
import me.proctor.shieldplayer.ui.ShowPageModel
import me.proctor.shieldplayer.ui.MoviePageModel
import me.proctor.shieldplayer.ui.TitleText
import me.proctor.shieldplayer.ui.TvType
import me.proctor.shieldplayer.ui.a11y
import me.proctor.shieldplayer.ui.focusRing
import me.proctor.shieldplayer.ui.formatDuration
import me.proctor.shieldplayer.ui.theme
import me.proctor.shieldplayer.ui.trapFocus

/**
 * A Look is a thin shell (1.17, docs/design/looks.md): its nav, its Home hero and its show page layout. Rows,
 * cards, the expanded card, Top 10, service chips, Sports, the player, search and settings are shared and never
 * know which Look is on. A new feature is built once, in the shared part; a Look only decides where it sits.
 */
interface LookShell {
    val id: LookId
    /** Width of a left rail on browse screens, or 0 when the nav runs along the top. */
    val railWidth: Dp
    /** Home rows drawn as wide 16:9 cards (the rest keep posters). */
    val wideRows: Set<String>
    /** The hero rotates through featured items (slowly, only when the remote is idle). */
    val heroRotates: Boolean
    /** Home opens on the hero's Play button (false: the hero is information only and Home opens on the first row). */
    val heroFocusable: Boolean get() = true
    /** A fixed hero over the rows that follows the focused tile (Cinematic, Library rail); false: Pills' inline info. */
    val heroFollowsFocus: Boolean get() = false

    /** The nav: tabs along the top, a pill capsule, or a left rail. [firstFocus] goes on the current tab. */
    @Composable fun Nav(state: AppState, current: Tab?, firstFocus: FocusRequester?, modifier: Modifier)

    /** Full-screen layer behind Home (art, washes, scrims). [focusedTile]: what the rows have focused, if anything. */
    @Composable fun HomeBackground(state: AppState, hero: HeroState, focusedTile: Tile?, inRows: Boolean)

    /** The top of Home, scrolled with the rows: the hero (or Pills' info block). */
    @Composable fun HomeHeader(state: AppState, hero: HeroState, focusedTile: Tile?, heroFocus: FocusRequester)

    /**
     * 1.22: the pinned hero while focus is in the rows (no buttons): the focused title's text in [height], from the top
     * of the hero's place (the nav has thinned above it). Only Looks with [heroFollowsFocus] use it. [rank]: the
     * focused title's Top 10 rank, if any.
     */
    @Composable fun HomePinned(state: AppState, hero: HeroState, rank: Int?, height: Dp) {}

    /** The show page, arranged from [ShowPageModel]'s shared pieces. */
    @Composable fun ShowPage(m: ShowPageModel)

    /** The movie page: the show page's frame without seasons, with cast and More like this (MoviePageModel). */
    @Composable fun MoviePage(m: MoviePageModel)
}

object LookShells {
    fun of(id: LookId): LookShell = when (id) {
        LookId.CINEMATIC -> CinematicLook
        LookId.PILLS -> PillsLook
        LookId.RAIL -> RailLook
    }
}

// ---------------------------------------------------------------- shared art layers

/**
 * A still, full-bleed backdrop (no per-frame motion: calm, and cheap on a 2017 Shield). Cross-fades slowly when the
 * item changes. Falls back to the poster's wash, then to the page color.
 */
@Composable
fun StillBackdrop(url: String?, poster: String?, modifier: Modifier = Modifier, alignment: Alignment = Alignment.TopEnd) {
    val t = theme
    // 1.22: Light mode (and low-memory boxes, which turn it on) swaps at once: one backdrop decoded, never two.
    val light = me.proctor.shieldplayer.ui.LocalAppLight.current
    Crossfade(targetState = url to poster, animationSpec = if (light) androidx.compose.animation.core.snap() else tween(700), label = "backdrop", modifier = modifier) { (u, p) ->
        val back = rememberImage(u, ImgSpec.HERO)
        val wash = if (back == null) rememberImage(p, ImgSpec.WASH) else null
        Box(Modifier.fillMaxSize().background(t.backgroundSolid)) {
            when {
                back != null -> Image(back, null, contentScale = ContentScale.Crop, alignment = alignment, modifier = Modifier.fillMaxSize())
                wash != null -> Image(wash, null, contentScale = ContentScale.Crop, alpha = 0.8f, modifier = Modifier.fillMaxSize())
            }
        }
    }
}

/** Cinematic's scrims: dark from the left for the text, and from the bottom into the page. */
@Composable
fun CinemaScrims(base: Color, leftStop: Float = 0.62f, bottomFrom: Float = 0.46f) {
    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to base.copy(alpha = 0.96f), leftStop * 0.55f to base.copy(alpha = 0.78f), leftStop to base.copy(alpha = 0f))))
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(bottomFrom to Color.Transparent, 1f to base)))
}

/**
 * Clean pills: the focused title's backdrop as a blurred, tinted wash. The blur is done once per image at decode
 * (ImgSpec.WASH, 40 px box blur, drawn stretched), never per frame.
 */
@Composable
fun TintedWash(url: String?, poster: String?, modifier: Modifier = Modifier) {
    val t = theme
    Crossfade(targetState = url ?: poster, animationSpec = tween(600), label = "wash", modifier = modifier) { u ->
        val wash = rememberImage(u, ImgSpec.WASH)
        Box(Modifier.fillMaxSize().background(t.backgroundSolid)) {
            if (wash != null) Image(wash, null, contentScale = ContentScale.Crop, alpha = 0.7f, modifier = Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(t.accent.copy(alpha = 0.06f)))
        }
    }
}

// ---------------------------------------------------------------- shared show page pieces

/** Season chips. Each chip says how many are watched when some are. A lazy row (final check 1.17 M3): chips past the
 *  edge scroll into view with focus, and it opens scrolled to the current season. */
@Composable
fun SeasonChips(m: ShowPageModel, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    val info = m.info ?: return
    val row = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(info.seasons) { info.seasons.indexOf(m.season).takeIf { it > 0 }?.let { row.scrollToItem(it) } }
    androidx.compose.foundation.lazy.LazyRow(modifier, state = row, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 4.dp)) {
        if (info.seasons.size > 1) items(info.seasons, key = { it }) { s -> GhostPill("Season $s", onClick = { m.season = s }, selected = s == m.season, small = true) }
        else info.seasons.firstOrNull()?.let { s -> item { Text("Season $s", color = theme.text, fontSize = TvType.body, fontWeight = FontWeight.Bold, fontFamily = theme.font) } }
        if (trailing != null) item { trailing() }
    }
}

/** "8 episodes · 4 watched" for the current season. */
fun seasonSummary(m: ShowPageModel): String? {
    val eps = m.episodes.takeIf { it.isNotEmpty() } ?: return null
    val w = eps.count { m.isWatched(it) }
    return "${eps.size} episode${if (eps.size == 1) "" else "s"}" + if (w > 0) " · $w watched" else ""
}

/** The line under an episode: "38 min left", "58 min · Watched", "New · 55 min". */
fun episodeSub(m: ShowPageModel, ep: Episode): String = m.leftFor(ep) ?: listOfNotNull(
    if (m.isNew(ep)) "New" else null,
    ep.durationSec?.takeIf { it > 0 }?.let { formatDuration(it * 1000L) },
    if (m.isWatched(ep)) "Watched" else null,
).joinToString(" · ")

/** The still for an episode: TMDB's still, else the provider's, else the show's backdrop. */
fun stillFor(m: ShowPageModel, ep: Episode): String? = m.stills[m.code(ep)] ?: ep.image ?: m.show.backdrop ?: m.info?.backdrop

/**
 * Menu on a focused episode opens its menu: watched or unwatched, and watched up to here (EpisodeMenu). Living room
 * 1.17 #4: Hold OK on the episode opens the same menu (the Shield's remote has no Menu key), and "⋯" has it too.
 */
private fun Modifier.episodeMenu(onMenu: () -> Unit) = onPreviewKeyEvent { ev ->
    if (ev.type == KeyEventType.KeyDown && ev.key == Key.Menu) { onMenu(); true } else false
}

/** A 16:9 episode card with the title and time under it (Cinematic's show page). */
@Composable
fun EpisodeStillCard(m: ShowPageModel, ep: Episode, width: Dp, modifier: Modifier = Modifier) {
    val t = theme
    val shape = RoundedCornerShape(t.cardRadius)
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    LaunchedEffect(focused) { if (focused) m.focusedEp = ep }
    val sub = episodeSub(m, ep)
    Column(Modifier.width(width)) {
        Card(onClick = { m.playFocused(ep) }, onLongClick = { m.state.runAfterOkUp { m.menuFor = ep } }, interactionSource = interaction,
            modifier = modifier.let { if (m.focusedEp?.id == ep.id) it.focusRequester(m.epReturn) else it }.a11y("Episode ${ep.number}: ${ep.title}, $sub").width(width).height(width * 9f / 16f).focusRing(focused, t.cardRadius, t.focusScale).episodeMenu { m.menuFor = ep },
            shape = CardDefaults.shape(shape), colors = CardDefaults.colors(containerColor = t.tile, focusedContainerColor = t.tileFocused),
            scale = CardDefaults.scale(focusedScale = t.focusScale),
            border = CardDefaults.border(focusedBorder = Border(BorderStroke(0.dp, Color.Transparent), shape = shape)),
            glow = CardDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp))) {
            EpisodeArt(m, ep)
        }
        Spacer(Modifier.height(8.dp))
        Text("${ep.number}. ${ep.title}", color = t.text, fontSize = TvType.meta, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(sub, color = if (m.leftFor(ep) != null) t.text.copy(alpha = 0.85f) else t.textMuted, fontSize = TvType.floor, fontFamily = t.font, maxLines = 1)
    }
}

/** The art inside an episode card: still, progress along the bottom, NEW or a check. */
@Composable
fun EpisodeArt(m: ShowPageModel, ep: Episode) {
    val t = theme
    Box(Modifier.fillMaxSize()) {
        ArtFill(stillFor(m, ep), m.show.cover, m.show.title + ep.number, Modifier.fillMaxSize())
        if (stillFor(m, ep) == null) Text("E${ep.number}", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, modifier = Modifier.align(Alignment.Center))
        val p = m.progressFor(ep)
        when {
            p != null -> Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(5.dp).background(Color.White.copy(alpha = 0.25f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(p.coerceIn(0.02f, 1f)).background(t.accent))
            }
            m.isWatched(ep) -> Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(5.dp).background(t.textMuted))
        }
        if (m.isNew(ep)) ArtChip("NEW", Modifier.align(Alignment.TopEnd).padding(8.dp), accent = true)
        else if (m.isWatched(ep)) Box(Modifier.align(Alignment.TopEnd).padding(8.dp).size(26.dp).clip(CircleShape).background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
            LookIconView(LookIcon.CHECK, Color.White, 16.dp)
        }
    }
}

/** An episode as a row: thumbnail left, title and time right (Clean pills' side panel, Library rail's grid). */
@Composable
fun EpisodeRowItem(m: ShowPageModel, ep: Episode, thumb: Dp, modifier: Modifier = Modifier, firstFocus: FocusRequester? = null) {
    val t = theme
    val shape = RoundedCornerShape(t.cardRadius)
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    LaunchedEffect(focused) { if (focused) m.focusedEp = ep }
    val sub = episodeSub(m, ep)
    val playing = m.leftFor(ep) != null
    Card(onClick = { m.playFocused(ep) }, onLongClick = { m.state.runAfterOkUp { m.menuFor = ep } }, interactionSource = interaction,
        modifier = modifier.let { if (m.focusedEp?.id == ep.id) it.focusRequester(m.epReturn) else it }.a11y("Episode ${ep.number}: ${ep.title}, $sub").let { if (firstFocus != null) it.focusRequester(firstFocus) else it }.episodeMenu { m.menuFor = ep },
        shape = CardDefaults.shape(shape),
        colors = CardDefaults.colors(containerColor = if (playing) t.accent.copy(alpha = 0.16f) else Color(0x8C0A0E12), focusedContainerColor = Color.White.copy(alpha = 0.2f)),
        scale = CardDefaults.scale(focusedScale = 1.03f),
        border = CardDefaults.border(
            border = Border(BorderStroke(1.dp, if (playing) t.accent.copy(alpha = 0.5f) else Color.Transparent), shape = shape),
            focusedBorder = Border(BorderStroke(3.dp, Color.White), shape = shape)),
        glow = CardDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp))) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(thumb).height(thumb * 9f / 16f).clip(RoundedCornerShape(8.dp))) { EpisodeArt(m, ep) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("${ep.number}. ${ep.title}", color = t.text, fontSize = TvType.meta, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(sub, color = if (playing) t.accent else t.textMuted, fontSize = TvType.floor, fontFamily = t.font, maxLines = 1)
            }
        }
    }
}

/** The focused episode's synopsis, 2 lines (UX review #12). */
@Composable
fun EpisodeSynopsis(m: ShowPageModel, modifier: Modifier = Modifier) {
    val t = theme
    val ep = m.focusedEp?.takeIf { it.season == m.season } ?: return
    val plot = ep.plot?.takeIf { it.isNotBlank() } ?: return
    Text(plot, color = t.textMuted, fontSize = TvType.meta, fontFamily = t.font, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 24.sp, modifier = modifier)
}

/** The "⋯" actions kept off the main row (UX review #12): watched for the season or the whole show. */
@Composable
fun WatchedMenu(m: ShowPageModel, onDismiss: () -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    BackHandler { onDismiss() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(460.dp).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TitleText(m.show.title, size = TvType.rowTitle)
                val allW = m.seasonAllWatched
                if (m.episodes.isNotEmpty()) PillButton(if (allW) "Mark season unwatched" else "Mark season watched", onClick = { m.setSeasonWatched(!allW); onDismiss() },
                    modifier = Modifier.fillMaxWidth().focusRequester(first))
                // Living room 1.17 #4: the episode options are here too, so they're reachable without a Menu key (the
                // Shield remote has none, and on the test Shield Menu never reached the app): the focused episode,
                // else the one you're on, else the first.
                (m.focusedEp ?: m.resumeEp ?: m.episodes.firstOrNull() ?: m.firstEp)?.let { ep ->
                    val w = m.isWatched(ep)
                    PillButton(if (w) "Mark S${ep.season}:E${ep.number} unwatched" else "Mark S${ep.season}:E${ep.number} watched", onClick = { m.toggleEpisodeWatched(ep); onDismiss() }, modifier = Modifier.fillMaxWidth())
                    PillButton("Mark watched up to S${ep.season}:E${ep.number}", onClick = { m.markUpTo(ep); onDismiss() }, modifier = Modifier.fillMaxWidth())
                }
                PillButton("Mark whole show watched", onClick = { m.setShowWatched(); onDismiss() },
                    modifier = Modifier.fillMaxWidth().let { if (m.episodes.isEmpty()) it.focusRequester(first) else it })
                PillButton("Cancel", onClick = onDismiss, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/** The show page's cast (1.17 cast row spec, living room #3): the same focusable faces as a movie page. */
@Composable
fun ShowCast(m: ShowPageModel, modifier: Modifier = Modifier) {
    val cast = m.d?.cast.orEmpty()
    if (cast.isEmpty()) return
    Column(modifier) {
        Text("Cast", color = theme.text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, fontFamily = theme.font)
        me.proctor.shieldplayer.ui.CastRow(cast, Modifier.padding(top = 8.dp)) { p ->
            me.proctor.shieldplayer.ui.DetailCast.excludeId = "s" + m.show.id; me.proctor.shieldplayer.ui.DetailCast.person = p }
    }
}

/** The show page's action row: the primary pill, Trailer, My List and "⋯". Shared by all three Looks. */
@Composable
fun ShowActions(m: ShowPageModel, modifier: Modifier = Modifier, labels: Boolean = false, onMore: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val state = m.state
    Row(modifier.wrapContentWidth(Alignment.Start, unbounded = true), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        val p = m.primary
        // Living room review #9: one pill for loading and loaded. Swapping a loading pill for the real one dropped
        // focus onto My List, so a second OK added the show instead of playing it.
        PrimaryPill(p?.first ?: m.loadingLabel, onClick = { p?.second?.invoke() }, icon = if (p != null) LookIcon.PLAY else null, modifier = Modifier.focusRequester(m.play))
        if (m.trailerIntent != null || m.trailer != null) GhostPill("Trailer", modifier = Modifier.focusRequester(m.trailerFocus), onClick = { me.proctor.shieldplayer.ui.openTrailer(ctx, state, m.trailer, m.trailerIntent) })
        val tile = Tile.Series(m.show)
        val inList = state.inMyList(tile)
        if (labels) GhostPill(if (inList) "In My List" else "My List", onClick = { state.toggleMyList(tile) }, selected = inList)
        else IconCircle(if (inList) LookIcon.CHECK else LookIcon.PLUS, if (inList) "In My List. Remove" else "Add to My List", onClick = { state.toggleMyList(tile) })
        IconCircle(LookIcon.MORE, "More: mark watched", onClick = onMore)
    }
}

/** The show's kicker and meta: genre, years, seasons, rating badges and IMDb. */
fun showMeta(m: ShowPageModel): List<String> = listOfNotNull(
    if (m.episodes.isNotEmpty() && m.info?.episodes?.values?.flatten()?.filter { it.season > 0 }?.all { m.isWatched(it) } == true) "\u2713 Watched" else null,
    (m.show.year ?: m.d?.year)?.toString(), m.seasonsLabel, m.d?.rating,
    if (Regex("""(?i)\b(4k|uhd|2160p)\b""").containsMatchIn(m.show.title + " " + (m.show.genre ?: ""))) "4K" else null,
)

/** A tidy date for the Pills nav: "Sunday, Nov 29" ("Sun, Nov 29" when [short]). */
fun navDate(nowMs: Long = System.currentTimeMillis(), short: Boolean = false): String =
    java.text.SimpleDateFormat(if (short) "EEE, MMM d" else "EEEE, MMM d", java.util.Locale.getDefault()).format(java.util.Date(nowMs))

/** Garage 1.17: the date as it steps down when the nav is short of room, longest first ("Mon, Nov 30", "Mon 30"). */
fun navDateChoices(nowMs: Long = System.currentTimeMillis()): List<String> = listOf(
    navDate(nowMs, short = true), java.text.SimpleDateFormat("EEE d", java.util.Locale.getDefault()).format(java.util.Date(nowMs)))

/** The first of [choices] whose [width] fits in [max], or null (show nothing rather than a cut date). */
fun firstThatFits(choices: List<String>, max: Int, width: (String) -> Int): String? = choices.firstOrNull { width(it) <= max }

@Suppress("unused") private val keepDims = Dims.gutter


// ---------------------------------------------------------------- shared movie page pieces

/** The movie's meta: year, runtime, rating, 4K or HDR (IMDb goes beside it through MetaRow). */
fun movieMeta(m: MoviePageModel): List<String> = listOfNotNull(
    if (m.watched) "\u2713 Watched" else null,
    (m.movie.year ?: m.d?.year)?.toString(), m.runtime, m.d?.rating,
    if (Regex("""(?i)\b(4k|uhd|2160p)\b""").containsMatchIn(m.movie.title + " " + (m.category ?: ""))) "4K" else null,
)

/** The movie's action row: Resume (with time left) or Play, Trailer, My List and "⋯" (start over, watched). */
@Composable
fun MovieActions(m: MoviePageModel, modifier: Modifier = Modifier, labels: Boolean = false) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val state = m.state
    var more by remember { mutableStateOf(false) }
    // Its own width even inside the page's 520 dp text column: "Resume · 2 h 27 min left" squeezed "⋯" into a sliver.
    Row(modifier.wrapContentWidth(Alignment.Start, unbounded = true), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        val p = m.primary
        PrimaryPill(p.first, onClick = p.second, modifier = Modifier.focusRequester(m.play))
        if (m.trailerIntent != null || m.trailer != null) GhostPill("Trailer", modifier = Modifier.focusRequester(m.trailerFocus), onClick = { me.proctor.shieldplayer.ui.openTrailer(ctx, state, m.trailer, m.trailerIntent) })
        val tile = Tile.Film(m.movie)
        val inList = state.inMyList(tile)
        if (labels) GhostPill(if (inList) "In My List" else "My List", onClick = { state.toggleMyList(tile) }, selected = inList)
        else IconCircle(if (inList) LookIcon.CHECK else LookIcon.PLUS, if (inList) "In My List. Remove" else "Add to My List", onClick = { state.toggleMyList(tile) })
        IconCircle(LookIcon.MORE, "More: start over, mark watched", onClick = { more = true })
    }
    if (more) MovieMoreMenu(m) { more = false; runCatching { m.play.requestFocus() } }
}

@Composable
private fun MovieMoreMenu(m: MoviePageModel, onDismiss: () -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    BackHandler { onDismiss() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    androidx.compose.ui.window.Popup(properties = androidx.compose.ui.window.PopupProperties(focusable = true)) {
        Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
            Panel(Modifier.width(460.dp).trapFocus(), color = t.overlayPanel) {
                Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    TitleText(m.movie.title, size = TvType.rowTitle)
                    if (m.resume != null) PillButton("Start over", onClick = { onDismiss(); m.startOver() }, modifier = Modifier.fillMaxWidth().focusRequester(first))
                    val w = m.watched
                    PillButton(if (w) "Mark unwatched" else "Mark watched", onClick = { m.state.setMovieWatched(m.movie, !w); onDismiss() },
                        modifier = Modifier.fillMaxWidth().let { if (m.resume == null) it.focusRequester(first) else it })
                    PillButton("Cancel", onClick = onDismiss, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

/** "More like this": small posters from the same category; OK opens that movie's page. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun SimilarStrip(m: MoviePageModel, modifier: Modifier = Modifier, title: Boolean = true) {
    val t = theme
    if (m.similar.isEmpty()) return
    Column(modifier) {
        if (title) Text("More like this", color = t.text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, fontFamily = t.font)
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides me.proctor.shieldplayer.ui.rememberPivotSpec(0.dp)) {
            androidx.compose.foundation.lazy.LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 10.dp, bottom = 10.dp, end = 120.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(m.similar.size, key = { m.similar[it].id }) { i ->
                    val mv = m.similar[i]
                    me.proctor.shieldplayer.ui.PosterCard(kind = "Movie", title = mv.title, image = mv.poster, badge = if (mv.id in m.state.watchedMovieIds) "\u2713" else null,
                        progress = m.state.resumeByMovie[mv.id]?.progress, onClick = { m.open(mv) }, onLongClick = { m.open(mv) },
                        tmdb = me.proctor.shieldplayer.ui.TmdbRef(false, mv.tmdb, mv.title, mv.year),
                        modifier = Modifier.width(88.dp).height(132.dp))
                }
            }
        }
    }
}

/** Cast with headshots (from TMDB), or nothing without a key. */
@Composable
fun MovieCast(m: MoviePageModel, modifier: Modifier = Modifier) {
    val cast = m.d?.cast.orEmpty()
    if (cast.isEmpty()) return
    Column(modifier) {
        Text("Cast", color = theme.text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, fontFamily = theme.font)
        me.proctor.shieldplayer.ui.CastRow(cast, Modifier.padding(top = 8.dp)) { p ->
            me.proctor.shieldplayer.ui.DetailCast.excludeId = "m" + m.movie.id; me.proctor.shieldplayer.ui.DetailCast.person = p }
    }
}
