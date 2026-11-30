package me.proctor.shieldplayer.ui.looks

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.LookId
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.Tile
import me.proctor.shieldplayer.Tmdb
import me.proctor.shieldplayer.ui.AlsoOnLine
import me.proctor.shieldplayer.ui.ClockText
import me.proctor.shieldplayer.ui.Dims
import me.proctor.shieldplayer.ui.ProfileChip
import me.proctor.shieldplayer.ui.ShowPageModel
import me.proctor.shieldplayer.ui.MoviePageModel
import me.proctor.shieldplayer.ui.TitleOrLogo
import me.proctor.shieldplayer.ui.TvType
import me.proctor.shieldplayer.ui.a11yTarget
import me.proctor.shieldplayer.ui.rememberPivotSpec
import me.proctor.shieldplayer.ui.theme

/**
 * A. Cinematic (the default for new installs): text tabs along the top with an accent underline, a full-bleed
 * backdrop hero, wide Continue Watching cards, and a show page in the same frame with season chips and stills.
 */
object CinematicLook : LookShell {
    override val id = LookId.CINEMATIC
    override val railWidth = 0.dp
    override val wideRows = setOf(AppState.CONTINUE, AppState.NEW_EPISODES)
    override val heroRotates = true
    override val heroFollowsFocus = true

    @Composable
    override fun Nav(state: AppState, current: Tab?, firstFocus: FocusRequester?, modifier: Modifier) {
        val t = theme
        Row(modifier.fillMaxWidth().padding(start = Dims.gutter, end = Dims.gutter, top = 22.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LookIconView(LookIcon.EYE, t.accent, 24.dp, Modifier.padding(end = 8.dp))
            Tab.entries.forEach { tab ->
                TextTab(tab.label, selected = tab == current, onClick = { if (tab != current) state.go(tab) },
                    modifier = if (tab == current && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier)
            }
            Spacer(Modifier.weight(1f))
            NavIcon(LookIcon.SEARCH, "Search") { state.searchOpenKeyboard = true; state.searchUi.focusKey = null; state.screen = Screen.Search }
            NavIcon(LookIcon.SETTINGS, "Settings") { state.screen = Screen.Settings }
            ClockText(size = TvType.meta, color = t.textMuted)
            ProfileChip(state, compact = true)
        }
    }

    @Composable
    override fun HomeBackground(state: AppState, hero: HeroState, focusedTile: Tile?, inRows: Boolean) {
        val t = theme
        val item = hero.current
        val art = item?.let { rememberTileArt(state, it.tile, tmdbFirst = true) }
        // The backdrop fills the hero's height (55% of the screen) and fades into the rows; it follows focus, so it
        // isn't dimmed while the rows have it.
        Box(Modifier.fillMaxSize().background(t.backgroundSolid)) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(0.62f)) {
                StillBackdrop(art?.backdrop, art?.poster, Modifier.fillMaxSize())
                HeroTrailer(state, art?.trailer, Modifier.align(Alignment.TopEnd).fillMaxHeight().fillMaxWidth(0.7f))
                CinemaScrims(t.backgroundSolid, leftStop = 0.6f, bottomFrom = 0.4f)
            }
        }
    }

    @Composable
    override fun HomeHeader(state: AppState, hero: HeroState, focusedTile: Tile?, heroFocus: FocusRequester) {
        val item = hero.current ?: run { Spacer(Modifier.height(24.dp)); return }
        val art = rememberTileArt(state, item.tile, tmdbFirst = true)
        // 218 dp under the nav: with the nav the hero stays inside 55% of the screen (spec, size and look targets).
        HeroStack(
            text = { HeroText(state, item, art, titleSize = 40.sp, maxPlot = 2, titleLines = 1, logoH = 56.dp) },
            buttons = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    HeroButtons(state, item, heroFocus)
                    if (hero.followed == null) HeroDots(hero)
                }
            },
            modifier = Modifier.height(218.dp).padding(start = Dims.gutter, top = 12.dp).widthIn(max = 500.dp),
        )
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    override fun ShowPage(m: ShowPageModel) {
        val t = theme
        var more by remember { mutableStateOf(false) }
        Box(Modifier.fillMaxSize().background(t.backgroundSolid)) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(0.72f)) {
                StillBackdrop(m.heroUrl, m.show.cover, Modifier.fillMaxSize())
                CinemaScrims(t.backgroundSolid, leftStop = 0.66f, bottomFrom = 0.5f)
            }
            // Living room 1.17 items 21 and #3: the page scrolls with focus, so the episode row's "36 min left", the
            // synopsis and the cast row under it are never cut off by the screen edge with the TV's real fonts.
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 26.dp)) {
                Column(Modifier.padding(start = Dims.gutter).widthIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(listOfNotNull("SERIES", m.show.genre?.split(',')?.firstOrNull()?.trim()?.uppercase()).joinToString("  ·  "),
                        color = t.accent, fontSize = TvType.floor, fontWeight = FontWeight.Bold, fontFamily = t.font, letterSpacing = 2.sp)
                    LookTitle(Tmdb.logo(m.d?.logo), m.show.title, 46.sp, maxH = 76.dp)
                    MetaRow(showMeta(m), "s:${m.show.id}", m.d?.imdbId ?: m.info?.imdbId)
                    m.plot?.let { Text(it, color = t.text.copy(alpha = 0.85f), fontSize = TvType.body, fontFamily = t.font, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 27.sp) }
                    ShowActions(m, Modifier.padding(top = 2.dp)) { more = true }
                    AlsoOnLine(m.state, tv = true, tmdbId = m.d?.id, title = m.show.title)
                }
                SeasonChips(m, Modifier.padding(start = Dims.gutter, top = 12.dp, bottom = 2.dp)) {
                    seasonSummary(m)?.let { Text(it, color = t.textMuted, fontSize = TvType.meta, fontFamily = t.font, modifier = Modifier.padding(start = 8.dp)) }
                }
                val eps = m.episodes
                if (eps.isNotEmpty()) {
                    val listState = rememberLazyListState()
                    // Item 21: Down into the episodes lands on the one you're on (else the first new one), not Episode 1.
                    val target = remember(m.season, m.newCodes, eps) { eps.indexOfFirst { it.id == m.resumeEp?.id }.takeIf { it >= 0 } ?: eps.indexOfFirst { m.isNew(it) || m.leftFor(it) != null }.coerceAtLeast(0) }
                    val targetFocus = remember { FocusRequester() }
                    LaunchedEffect(m.season, m.newCodes) { listState.scrollToItem(target) }
                    CompositionLocalProvider(LocalBringIntoViewSpec provides rememberPivotSpec(Dims.gutter)) {
                        LazyRow(state = listState, contentPadding = PaddingValues(start = Dims.gutter, end = 200.dp, top = 10.dp, bottom = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            modifier = Modifier.focusProperties { onEnter = { runCatching { targetFocus.requestFocus() } } }.focusGroup()) {
                            itemsIndexed(eps, key = { _, e -> e.id }) { i, ep -> EpisodeStillCard(m, ep, 196.dp, if (i == target) Modifier.focusRequester(targetFocus) else Modifier) }
                        }
                    }
                    EpisodeSynopsis(m, Modifier.padding(start = Dims.gutter, end = Dims.gutter * 4, top = 2.dp, bottom = 16.dp).height(46.dp))
                } else Spacer(Modifier.height(40.dp))
                ShowCast(m, Modifier.padding(start = Dims.gutter, bottom = 24.dp))
            }
            if (more) WatchedMenu(m) { more = false; runCatching { m.play.requestFocus() } }
        me.proctor.shieldplayer.ui.EpisodeMenu(m)
        }
    }

    @Composable
    override fun MoviePage(m: MoviePageModel) {
        val t = theme
        Box(Modifier.fillMaxSize().background(t.backgroundSolid)) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(0.72f)) {
                StillBackdrop(m.heroUrl, m.movie.poster, Modifier.fillMaxSize())
                CinemaScrims(t.backgroundSolid, leftStop = 0.66f, bottomFrom = 0.5f)
            }
            Column(Modifier.fillMaxSize().padding(top = 26.dp)) {
                Column(Modifier.weight(1f).clipToBounds().padding(start = Dims.gutter).widthIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(listOfNotNull("MOVIE", m.genres?.split(',')?.firstOrNull()?.trim()?.uppercase()).joinToString("  \u00B7  "),
                        color = t.accent, fontSize = TvType.floor, fontWeight = FontWeight.Bold, fontFamily = t.font, letterSpacing = 2.sp)
                    LookTitle(Tmdb.logo(m.d?.logo), m.movie.title, 46.sp, maxH = 76.dp)
                    MetaRow(movieMeta(m), "m:${m.movie.id}", m.d?.imdbId ?: m.info?.imdbId)
                    (m.plot ?: "No synopsis from your provider for this title.").let { Text(it, color = t.text.copy(alpha = 0.85f), fontSize = TvType.body, fontFamily = t.font, maxLines = 3, overflow = TextOverflow.Ellipsis, lineHeight = 27.sp) }
                    MovieActions(m, Modifier.padding(top = 2.dp))
                    AlsoOnLine(m.state, tv = false, tmdbId = m.d?.id, title = m.movie.title)
                }
                if (m.d?.cast?.isNotEmpty() == true) MovieCast(m, Modifier.padding(start = Dims.gutter, bottom = 4.dp))
                else SimilarStrip(m, Modifier.padding(start = Dims.gutter, bottom = 14.dp))
            }
        }
    }
}

/** A text tab: white when it's the current one, an accent underline under it; focused, a soft white pill. */
@Composable
fun TextTab(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val t = theme
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Surface(onClick = onClick, interactionSource = interaction, modifier = modifier.a11yTarget(label + if (selected) ", current" else ""),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = Color.White, contentColor = t.text, focusedContentColor = Color(0xFF0B0B0B)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.04f),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp))) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, fontSize = TvType.body, fontWeight = if (selected || focused) FontWeight.Bold else FontWeight.SemiBold, fontFamily = t.font,
                color = if (focused) Color(0xFF0B0B0B) else if (selected) Color.White else t.textMuted)
            Spacer(Modifier.height(4.dp))
            Box(Modifier.width(28.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(if (selected) t.accent else Color.Transparent))
        }
    }
}

/** A plain nav icon button (search, settings) for the top navs. */
@Composable
fun NavIcon(icon: LookIcon, label: String, onClick: () -> Unit) {
    IconCircle(icon, label, onClick, size = 44.dp, filled = Color.Transparent)
}
