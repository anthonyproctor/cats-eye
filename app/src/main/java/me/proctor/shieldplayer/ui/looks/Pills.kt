package me.proctor.shieldplayer.ui.looks

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.proctor.shieldplayer.ui.probe
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.ImgSpec
import me.proctor.shieldplayer.LookId
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.Tile
import me.proctor.shieldplayer.Tmdb
import me.proctor.shieldplayer.rememberImage
import me.proctor.shieldplayer.ui.AlsoOnLine
import me.proctor.shieldplayer.ui.CastRow
import me.proctor.shieldplayer.ui.ClockText
import me.proctor.shieldplayer.ui.Dims
import me.proctor.shieldplayer.ui.ProfileChip
import me.proctor.shieldplayer.ui.ShowPageModel
import me.proctor.shieldplayer.ui.MoviePageModel
import me.proctor.shieldplayer.ui.TvType
import me.proctor.shieldplayer.ui.a11yTarget
import me.proctor.shieldplayer.ui.theme

/**
 * B. Clean pills: a pill capsule nav with the logo, date, time, search and avatar; the focused title's backdrop as
 * a blurred, tinted wash behind everything with its details on the right; poster rows with a play button on the
 * focused card. Show page: poster left, info and pill buttons, episodes in a side panel, cast underneath.
 */
/** Where Clean pills' header text ends, measured from the right edge (48 + 400 dp of 960). */
const val PILLS_TEXT_END = (48f + 400f) / 960f

object PillsLook : LookShell {
    override val id = LookId.PILLS
    override val railWidth = 0.dp
    override val wideRows = emptySet<String>()
    override val heroRotates = false
    override val heroFocusable = false

    private val glass = Color(0x9E0A1013)
    private val hairline = Color(0x1FFFFFFF)

    @Composable
    override fun Nav(state: AppState, current: Tab?, firstFocus: FocusRequester?, modifier: Modifier) {
        val t = theme
        Row(modifier.fillMaxWidth().padding(start = Dims.browseGutter - 4.dp, end = Dims.browseGutter - 4.dp, top = 22.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.clip(RoundedCornerShape(50)).background(glass).border(1.dp, hairline, RoundedCornerShape(50)).padding(5.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Box(Modifier.size(40.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.1f)), contentAlignment = Alignment.Center) {
                    LookIconView(LookIcon.EYE, t.accent, 22.dp)
                }
                val here = Tab.navOf(current) // 1.22.2: four tabs; Guide and Sports Now sit under Live
                Tab.nav.forEach { tab ->
                    NavPill(tab.label, selected = tab == here, onClick = { if (tab != current) state.go(tab) },
                        modifier = if (tab == here && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier)
                }
            }
            // Kept narrow so the avatar always fits inside the safe area (the capsule takes most of the width). The date
            // is the only part that gives way: it's the weighted child, measured last, so the clock, Search, Settings
            // and the profile chip keep their full size (final check 1.17 L5: the chip was squeezed to 30 dp and lost
            // its label to the 48 dp touch target).
            // Garage 1.17: it was clipped to "Mon, Nov". Now the longest form that fits ("Mon, Nov 30", "Mon 30"), or none.
            androidx.compose.foundation.layout.BoxWithConstraints(contentAlignment = Alignment.CenterEnd, modifier = Modifier.weight(1f)) {
                val measurer = androidx.compose.ui.text.rememberTextMeasurer()
                val style = androidx.compose.ui.text.TextStyle(fontSize = TvType.meta, fontFamily = t.font)
                val date = firstThatFits(navDateChoices().map { "$it \u00B7 " }, constraints.maxWidth) { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width }
                if (date != null) Text(date, color = t.textMuted, style = style, maxLines = 1, softWrap = false)
            }
            // 1.22.2 (owner): no clock in the top bar.
            me.proctor.shieldplayer.ui.UpdateChip(state)
            IconCircle(LookIcon.SEARCH, "Search", onClick = { state.searchOpenKeyboard = true; state.searchUi.focusKey = null; state.screen = Screen.Search }, size = 44.dp, filled = glass)
            IconCircle(LookIcon.SETTINGS, "Settings", onClick = { state.screen = Screen.Settings }, size = 44.dp, filled = glass)
            ProfileChip(state, compact = true)
        }
    }

    @Composable
    override fun HomeBackground(state: AppState, hero: HeroState, focusedTile: Tile?, inRows: Boolean) {
        val t = theme
        val tile = focusedTile?.takeIf { it !is Tile.Live } ?: hero.current?.tile
        val art = tile?.let { rememberTileArt(state, it, tmdbFirst = false) }
        Box(Modifier.fillMaxSize()) {
            TintedWash(art?.backdrop, art?.poster, Modifier.fillMaxSize())
            // 1.19: the header's text (top right) on HeroScrim, at least 82% under it (4.5:1 over white art; spec).
            HeroTextScrim(PILLS_TEXT_END, Modifier.fillMaxSize(), fromEnd = true)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 0.38f to t.backgroundSolid.copy(alpha = 0.5f), 0.62f to t.backgroundSolid.copy(alpha = 0.92f), 1f to t.backgroundSolid)))
        }
    }

    @Composable
    override fun HomeHeader(state: AppState, hero: HeroState, focusedTile: Tile?, heroFocus: FocusRequester) {
        val t = theme
        val tile = focusedTile?.takeIf { it !is Tile.Live } ?: hero.current?.tile
        val z = me.proctor.shieldplayer.ui.LocalUiSize.current
        Box(Modifier.fillMaxWidth().height(z.pillsHeader).probe("pillsheader")) {
            if (tile == null) return@Box
            val art = rememberTileArt(state, tile, tmdbFirst = false)
            val item = HeroItem(tile, "", primaryLabel(state, tile))
            Column(Modifier.align(Alignment.TopEnd).padding(end = 48.dp, top = if (z.compact) 10.dp else 18.dp).width(400.dp), verticalArrangement = Arrangement.spacedBy(if (z.compact) 4.dp else 8.dp)) {
                // 1.19 Compact: the title with its meta and one line, so two rows show under it.
                if (z.compact) HeroTextCompact(state, item, art, titleSize = 28.sp)
                // Review 1.19 D7: one line of synopsis at large font scales, so a whole row still shows under the header.
                else HeroText(state, item, art, titleSize = 34.sp, maxPlot = if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.05f) 1 else 2, kicker = false)
            }
        }
    }

    @Composable
    override fun ShowPage(m: ShowPageModel) {
        val t = theme
        var more by remember { mutableStateOf(false) }
        Box(Modifier.fillMaxSize()) {
            TintedWash(m.heroUrl, m.show.cover, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to t.backgroundSolid, 0.4f to t.backgroundSolid.copy(alpha = 0.88f), 1f to t.backgroundSolid.copy(alpha = 0.3f))))
            IconCircle(LookIcon.BACK, "Back", onClick = { m.state.screen = m.returnTo }, modifier = Modifier.padding(start = Dims.gutter - 4.dp, top = 24.dp), size = 44.dp, filled = glass)
            Row(Modifier.fillMaxSize().padding(start = Dims.gutter - 4.dp, top = 84.dp, end = 36.dp)) {
                // Garage 1.17: poster, actions and cast are taller than the room under the header, so the cast row was
                // cut off by the bottom edge. The column scrolls (focus brings a face and its name into view); when
                // everything fits, the cast still sits at the bottom.
                androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                val room = maxHeight
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = room), verticalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                        val poster = rememberImage(m.show.cover, ImgSpec.POSTER)
                        Box(Modifier.size(160.dp, 240.dp).clip(RoundedCornerShape(16.dp)).background(t.tile)) {
                            if (poster != null) Image(poster, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            else ArtFill(null, null, m.show.title, Modifier.fillMaxSize())
                        }
                        Column(Modifier.widthIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            m.show.genre?.let { Text(it, color = t.textMuted, fontSize = TvType.meta, fontFamily = t.font, maxLines = 1) }
                            LookTitle(Tmdb.logo(m.d?.logo), m.show.title, 40.sp, maxH = 70.dp)
                            MetaRow(showMeta(m), "s:${m.show.id}", m.d?.imdbId ?: m.info?.imdbId)
                            m.plot?.let { Text(it, color = t.text.copy(alpha = 0.85f), fontSize = TvType.body, fontFamily = t.font, maxLines = 3, overflow = TextOverflow.Ellipsis, lineHeight = 27.sp) }
                        }
                    }
                    ShowActions(m, Modifier.padding(top = 18.dp), labels = true) { more = true }
                    AlsoOnLine(m.state, tv = true, tmdbId = m.d?.id, title = m.show.title, modifier = Modifier.padding(top = 8.dp))
                }
                Column(Modifier.padding(top = 12.dp)) {
                    val cast = m.d?.cast.orEmpty()
                    if (cast.isNotEmpty()) {
                        Text("In this show", color = t.text, fontSize = 22.sp, fontWeight = FontWeight.Medium, fontFamily = t.font)
                        CastRow(cast, Modifier.padding(top = 8.dp, bottom = 22.dp)) { p ->
                            me.proctor.shieldplayer.ui.DetailCast.excludeId = "s" + m.show.id; me.proctor.shieldplayer.ui.DetailCast.person = p }
                    } else EpisodeSynopsis(m, Modifier.padding(bottom = 26.dp, end = 24.dp))
                }
                }
                }
                // The side panel: season capsule, then this season's episodes.
                Column(Modifier.width(272.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val info = m.info
                    // Every season (final check 1.17: it showed only the last four), in a lazy row that scrolls with focus.
                    if (info != null && info.seasons.size > 1) {
                        val seasonRow = rememberLazyListState()
                        LaunchedEffect(info.seasons) { info.seasons.indexOf(m.season).takeIf { it > 0 }?.let { seasonRow.scrollToItem(it) } }
                        androidx.compose.foundation.lazy.LazyRow(Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).background(glass).border(1.dp, hairline, RoundedCornerShape(50)).padding(4.dp),
                            state = seasonRow, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            items(info.seasons, key = { it }) { s -> NavPill(if (info.seasons.size > 2) "S$s" else "Season $s", selected = s == m.season, onClick = { m.season = s }, small = true) }
                        }
                    }
                    seasonSummary(m)?.let { Text(it, color = t.textMuted, fontSize = TvType.floor, fontFamily = t.font) }
                    val eps = m.episodes
                    val list = rememberLazyListState()
                    LaunchedEffect(m.season, m.newCodes) { list.scrollToItem(eps.indexOfFirst { m.isNew(it) || m.leftFor(it) != null }.coerceAtLeast(0)) }
                    LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(top = 4.dp, bottom = 40.dp, start = 4.dp, end = 4.dp)) {
                        itemsIndexed(eps, key = { _, e -> e.id }) { _, ep -> EpisodeRowItem(m, ep, thumb = 84.dp, modifier = Modifier.fillMaxWidth()) }
                    }
                }
            }
            if (more) WatchedMenu(m) { more = false; runCatching { m.play.requestFocus() } }
        me.proctor.shieldplayer.ui.EpisodeMenu(m)
        }
    }

    @Composable
    override fun MoviePage(m: MoviePageModel) {
        val t = theme
        Box(Modifier.fillMaxSize()) {
            TintedWash(m.heroUrl, m.movie.poster, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to t.backgroundSolid, 0.4f to t.backgroundSolid.copy(alpha = 0.88f), 1f to t.backgroundSolid.copy(alpha = 0.3f))))
            IconCircle(LookIcon.BACK, "Back", onClick = { m.state.screen = m.returnTo }, modifier = Modifier.padding(start = Dims.gutter - 4.dp, top = 24.dp), size = 44.dp, filled = glass)
            Column(Modifier.fillMaxSize().padding(start = Dims.gutter - 4.dp, top = 84.dp, end = 36.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    val poster = rememberImage(m.movie.poster, ImgSpec.POSTER)
                    Box(Modifier.size(160.dp, 240.dp).clip(RoundedCornerShape(16.dp)).background(t.tile)) {
                        if (poster != null) Image(poster, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        else ArtFill(m.heroUrl, m.movie.poster, m.movie.title, Modifier.fillMaxSize())
                    }
                    Column(Modifier.widthIn(max = 560.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        m.genres?.let { Text(it, color = t.textMuted, fontSize = TvType.meta, fontFamily = t.font, maxLines = 1) }
                        LookTitle(Tmdb.logo(m.d?.logo), m.movie.title, 40.sp, maxH = 70.dp)
                        MetaRow(movieMeta(m), "m:${m.movie.id}", m.d?.imdbId ?: m.info?.imdbId)
                        m.plot?.let { Text(it, color = t.text.copy(alpha = 0.85f), fontSize = TvType.body, fontFamily = t.font, maxLines = 3, overflow = TextOverflow.Ellipsis, lineHeight = 27.sp) }
                        MovieActions(m, Modifier.padding(top = 6.dp), labels = true)
                    }
                }
                AlsoOnLine(m.state, tv = false, tmdbId = m.d?.id, title = m.movie.title, modifier = Modifier.padding(top = 8.dp))
                Spacer(Modifier.weight(1f))
                if (m.d?.cast?.isNotEmpty() == true) MovieCast(m, Modifier.padding(bottom = 18.dp))
                else SimilarStrip(m, Modifier.padding(bottom = 14.dp))
            }
        }
    }

}

/** A pill in the capsule nav: the current one in the accent; focused, white. */
@Composable
fun NavPill(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, small: Boolean = false) {
    val t = theme
    val shape = RoundedCornerShape(50)
    Surface(onClick = onClick, modifier = modifier.a11yTarget(label + if (selected) ", current" else ""),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(containerColor = if (selected) t.accent else Color.Transparent, contentColor = if (selected) t.onAccent else t.textMuted,
            focusedContainerColor = Color.White, focusedContentColor = Color(0xFF0B1A1E), pressedContainerColor = t.accent),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(0.dp, Color.Transparent), shape = shape)),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp))) {
        me.proctor.shieldplayer.ui.PillLabel(label, if (small) TvType.floor else TvType.meta, if (selected) FontWeight.SemiBold else FontWeight.Medium, t.font,
            Modifier.padding(horizontal = 12.dp, vertical = if (small) 6.dp else 8.dp))
    }
}
