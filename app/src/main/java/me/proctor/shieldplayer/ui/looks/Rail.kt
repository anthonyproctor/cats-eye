package me.proctor.shieldplayer.ui.looks

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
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
import me.proctor.shieldplayer.ui.Dims
import me.proctor.shieldplayer.ui.ProfileAvatar
import me.proctor.shieldplayer.ui.ShowPageModel
import me.proctor.shieldplayer.ui.MoviePageModel
import me.proctor.shieldplayer.ui.TvType
import me.proctor.shieldplayer.ui.a11yTarget
import me.proctor.shieldplayer.ui.theme

/**
 * C. Library rail: a left rail of icons and labels (collapsing to icons on the show page), an inset rounded hero
 * card, wide Continue Watching and New Episodes cards. Show page: the collapsed rail, a hero card, season chips and
 * a 3-column episode grid.
 */
object RailLook : LookShell {
    override val id = LookId.RAIL
    override val railWidth = 176.dp
    override val wideRows = setOf(AppState.CONTINUE, AppState.NEW_EPISODES)
    override val heroRotates = true
    override val heroFollowsFocus = true

    @Composable
    override fun Nav(state: AppState, current: Tab?, firstFocus: FocusRequester?, modifier: Modifier) = Rail(state, current, firstFocus, modifier, compact = false)

    @Composable
    override fun HomeBackground(state: AppState, hero: HeroState, focusedTile: Tile?, inRows: Boolean) {
        Box(Modifier.fillMaxSize().background(theme.backgroundSolid))
    }

    @Composable
    override fun HomeHeader(state: AppState, hero: HeroState, focusedTile: Tile?, heroFocus: FocusRequester) {
        val item = hero.current ?: run { Spacer(Modifier.height(8.dp)); return }
        val art0 = rememberTileArt(state, item.tile, tmdbFirst = true, ready = hero.rested)
        // 1.22: the card's backdrop follows the rested title; its text follows focus at once.
        val back = hero.artCurrent?.let { rememberTileArt(state, it.tile, tmdbFirst = true) }
        val art = art0.copy(backdrop = back?.backdrop, poster = back?.poster)
        val z = me.proctor.shieldplayer.ui.LocalUiSize.current
        if (z.compact || z.heroShort) {
            // 1.19 Compact (1.20: and Comfortable's short hero on Movies and Shows): a shorter card (title with its meta, one line, the buttons), about a third of the screen.
            // Review 1.19 B N4: a fixed height (the description line is never empty), so rows never move under focus.
            val extra = me.proctor.shieldplayer.ui.heroFontExtra
            HeroCard(art.backdrop, art.poster, Modifier.padding(start = 26.dp, end = 26.dp, top = 4.dp, bottom = 8.dp).height(z.railHeroCard + extra),
                top = 14.dp) {
                HeroStack(
                    text = { HeroTextCompact(state, item, art, titleSize = 28.sp) },
                    buttons = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            HeroButtons(state, item, heroFocus)
                        }
                    },
                    modifier = Modifier.height(z.railHeroCard + extra - 14.dp - 12.dp).padding(bottom = 12.dp), gap = 8.dp, bottom = true,
                )
            }
            return
        }
        HeroCard(art.backdrop, art.poster, Modifier.padding(start = 26.dp, end = 26.dp, top = 4.dp, bottom = 10.dp).height(z.railHeroCard)) {
            // The card's padding (20 dp top) leaves 216 dp; the buttons are measured first (HeroStack, living room #1).
            HeroStack(
                text = {
                    Text(item.kicker, color = Color.White, fontSize = TvType.floor, fontWeight = FontWeight.SemiBold, fontFamily = theme.font,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.14f)).padding(horizontal = 12.dp, vertical = 4.dp))
                    HeroText(state, item, art, titleSize = 34.sp, maxPlot = 2, kicker = false, titleLines = 1, logoH = 52.dp)
                },
                buttons = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        HeroButtons(state, item, heroFocus)
                    }
                },
                modifier = Modifier.height(236.dp - 20.dp - 10.dp),
            )
        }
    }

    @Composable
    override fun HomePinned(state: AppState, hero: HeroState, rank: Int?, height: Dp) {
        val item = hero.current ?: return
        val text = rememberTileArt(state, item.tile, tmdbFirst = true, ready = hero.rested)
        val back = hero.artCurrent?.let { rememberTileArt(state, it.tile, tmdbFirst = true) }
        // 1.22: the inset card stays, as tall as the hero's place, with the focused title's text and no buttons.
        Box(Modifier.height(height), contentAlignment = Alignment.BottomStart) {
            HeroCard(back?.backdrop, back?.poster, Modifier.padding(start = 26.dp, end = 26.dp, top = 4.dp, bottom = 8.dp).fillMaxHeight(), top = 8.dp) {
                Box(Modifier.fillMaxHeight().padding(bottom = 6.dp), contentAlignment = Alignment.BottomStart) { PinnedHeroText(state, item, text, rank, titleSize = 28.sp, inline = true) }
            }
        }
    }

    @Composable
    override fun ShowPage(m: ShowPageModel) {
        val t = theme
        var more by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxSize().background(t.backgroundSolid)) {
            Rail(m.state, Tab.SHOWS, null, Modifier, compact = true)
            Column(Modifier.fillMaxSize().padding(start = 26.dp, end = 26.dp, top = 24.dp)) {
                HeroCard(m.heroUrl, m.show.cover, Modifier.height(232.dp)) {
                    LookTitle(Tmdb.logo(m.d?.logo), m.show.title, 36.sp, maxH = 64.dp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        (listOfNotNull(m.show.genre?.split(',')?.firstOrNull()?.trim()) + showMeta(m)).forEach { OutlineChip(it) }
                        me.proctor.shieldplayer.ui.ImdbBadge(me.proctor.shieldplayer.ui.rememberImdb("s:${m.show.id}", m.d?.imdbId ?: m.info?.imdbId))
                    }
                    m.plot?.let { Text(it, color = t.text.copy(alpha = 0.85f), fontSize = TvType.meta, fontFamily = t.font, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 25.sp) }
                    ShowActions(m) { more = true }
                }
                AlsoOnLine(m.state, tv = true, tmdbId = m.d?.id, title = m.show.title, modifier = Modifier.padding(top = 6.dp))
                Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SeasonChips(m, Modifier.weight(1f)) // bounded, so chips past the edge scroll (final check 1.17 M3)
                    seasonSummary(m)?.let { Text(it, color = t.textMuted, fontSize = TvType.meta, fontFamily = t.font) }
                }
                LazyVerticalGrid(GridCells.Fixed(3), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 40.dp, top = 4.dp, start = 4.dp, end = 4.dp)) {
                    itemsIndexed(m.episodes, key = { _, e -> e.id }) { _, ep -> EpisodeRowItem(m, ep, thumb = 104.dp, modifier = Modifier.fillMaxWidth()) }
                    // Living room 1.17 #3: the cast under the episodes, reachable with Down.
                    item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { ShowCast(m, Modifier.padding(top = 8.dp)) }
                }
            }
        }
        if (more) WatchedMenu(m) { more = false; runCatching { m.play.requestFocus() } }
        me.proctor.shieldplayer.ui.EpisodeMenu(m)
        // Final check 1.17 M7: the page opened with focus on the rail's Home (the first focusable in the tree, left of
        // the hero), so OK went Home. Ask for the primary pill once it's placed, and again when the episodes arrive.
        LaunchedEffect(m.show.id, m.info != null) { focusPrimaryWhenPlaced(m.play) }
    }

    @Composable
    override fun MoviePage(m: MoviePageModel) {
        val t = theme
        Row(Modifier.fillMaxSize().background(t.backgroundSolid)) {
            Rail(m.state, Tab.MOVIES, null, Modifier, compact = true)
            Column(Modifier.fillMaxSize().padding(start = 26.dp, end = 26.dp, top = 24.dp)) {
                HeroCard(m.heroUrl, m.movie.poster, Modifier.height(260.dp)) {
                    LookTitle(Tmdb.logo(m.d?.logo), m.movie.title, 36.sp, maxH = 64.dp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        (listOfNotNull(m.genres?.split(',')?.firstOrNull()?.trim()) + movieMeta(m)).forEach { OutlineChip(it) }
                        me.proctor.shieldplayer.ui.ImdbBadge(me.proctor.shieldplayer.ui.rememberImdb("m:${m.movie.id}", m.d?.imdbId ?: m.info?.imdbId))
                    }
                    m.plot?.let { Text(it, color = t.text.copy(alpha = 0.85f), fontSize = TvType.meta, fontFamily = t.font, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 25.sp) }
                    MovieActions(m)
                }
                AlsoOnLine(m.state, tv = false, tmdbId = m.d?.id, title = m.movie.title, modifier = Modifier.padding(top = 6.dp))
                MovieCast(m, Modifier.padding(top = 14.dp))
                SimilarStrip(m, Modifier.padding(top = 12.dp))
            }
        }
    }

}

/** Requests [target] once it's attached and laid out: waits up to a few frames instead of giving up on the first. */
suspend fun focusPrimaryWhenPlaced(target: FocusRequester) {
    repeat(8) {
        androidx.compose.runtime.withFrameNanos { }
        if (runCatching { target.requestFocus(androidx.compose.ui.focus.FocusDirection.Enter) }.getOrDefault(false)) return
    }
}

/** The rail: logo, the tabs, Search and Settings, the profile at the bottom. [compact]: icons only. */
@Composable
fun Rail(state: AppState, current: Tab?, firstFocus: FocusRequester?, modifier: Modifier, compact: Boolean) {
    val t = theme
    val w: Dp = if (compact) 72.dp else RailLook.railWidth
    Column(modifier.width(w).fillMaxHeight().background(t.panel).padding(vertical = 20.dp, horizontal = if (compact) 10.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp), horizontalAlignment = if (compact) Alignment.CenterHorizontally else Alignment.Start) {
        Row(Modifier.padding(start = if (compact) 0.dp else 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            LookIconView(LookIcon.EYE, t.accent, 26.dp)
            if (!compact) { Spacer(Modifier.width(10.dp)); Text(androidx.compose.ui.res.stringResource(me.proctor.shieldplayer.R.string.brand_name), color = Color.White, fontSize = TvType.body, fontWeight = FontWeight.ExtraBold, fontFamily = t.font, maxLines = 1) }
        }
        val here = Tab.navOf(current) // 1.22.2: four tabs; Guide and Sports Now sit under Live
        Tab.nav.forEach { tab ->
            RailItem(iconFor(tab), tab.label, selected = tab == here, compact = compact, onClick = { if (tab != current) state.go(tab) },
                modifier = if (tab == here && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier)
        }
        RailItem(LookIcon.SEARCH, "Search", selected = false, compact = compact, onClick = { state.searchOpenKeyboard = true; state.searchUi.focusKey = null; state.screen = Screen.Search })
        RailItem(LookIcon.SETTINGS, "Settings", selected = false, compact = compact, onClick = { state.screen = Screen.Settings })
        // 1.24: the Update ready chip; icon only in the compact rail.
        state.updateAvailable?.let { up ->
            RailItem(null, me.proctor.shieldplayer.ui.UpdateWords.chip(up.version, state.updateBusy), selected = true, compact = compact,
                onClick = { state.installUpdate() }, leading = { Text("\u2B06", color = androidx.tv.material3.LocalContentColor.current, fontSize = TvType.meta, maxLines = 1) })
        }
        Spacer(Modifier.weight(1f))
        state.profile?.let { p ->
            val c = Color(state.profileColor(p))
            RailItem(null, p.name, selected = false, compact = compact, onClick = { state.profileSwitcher = true },
                leading = { ProfileAvatar(p.name, p.avatar, c, 28.dp, ring = 2.dp) })
        }
    }
}

@Composable
private fun RailItem(icon: LookIcon?, label: String, selected: Boolean, compact: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, leading: (@Composable () -> Unit)? = null) {
    val t = theme
    val shape = RoundedCornerShape(12.dp)
    Surface(onClick = onClick, modifier = modifier.let { if (compact) it.size(46.dp) else it.fillMaxWidth() }.a11yTarget(label + if (selected) ", current" else ""),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(containerColor = if (selected) t.accent else Color.Transparent, contentColor = if (selected) t.onAccent else t.textMuted,
            focusedContainerColor = Color.White, focusedContentColor = Color(0xFF16112B), pressedContainerColor = t.accent),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.04f),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(0.dp, Color.Transparent), shape = shape)),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp))) {
        val fg = androidx.tv.material3.LocalContentColor.current
        Row(Modifier.let { if (compact) it.fillMaxSize() else it.padding(horizontal = 12.dp, vertical = 6.dp) }, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (compact) Arrangement.Center else Arrangement.Start) {
            if (leading != null) leading() else if (icon != null) LookIconView(icon, fg, 20.dp)
            if (!compact) { Spacer(Modifier.width(12.dp)); Text(label, color = fg, fontSize = TvType.meta, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, fontFamily = t.font, maxLines = 1) }
        }
    }
}

/** The inset rounded hero card: art on the right, fading to the page on the left, the content on top. */
@Composable
fun HeroCard(backdrop: String?, poster: String?, modifier: Modifier, top: Dp = 20.dp, content: @Composable () -> Unit) {
    val t = theme
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(t.panel)) {
        // matchParentSize: the card is as tall as its text and buttons when it wraps them (review 1.19 D2).
        StillBackdrop(backdrop, poster, Modifier.matchParentSize())
        // 1.19: the text sits on HeroScrim (at least 82% under it, 4.5:1 over white art; spec). The card is about
        // 732 dp wide beside the rail; the text column (26 + 460 dp) ends about two thirds across.
        HeroTextScrim(RAIL_TEXT_END, Modifier.matchParentSize())
        Column(Modifier.padding(start = 26.dp, top = top, end = 26.dp).widthIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) { content() }
    }
}

/** Where Library rail's hero text ends across its card (26 + 460 dp of about 732). */
const val RAIL_TEXT_END = (26f + 460f) / 732f

@Composable
private fun OutlineChip(text: String) {
    val t = theme
    Text(text, color = t.text, fontSize = TvType.floor, fontFamily = t.font, maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(50))
            .border(1.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(50)).padding(horizontal = 11.dp, vertical = 2.dp))
}
