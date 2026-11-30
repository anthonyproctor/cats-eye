package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.DemoMode
import me.proctor.shieldplayer.Episode
import me.proctor.shieldplayer.ImgSpec
import me.proctor.shieldplayer.Movie
import me.proctor.shieldplayer.MovieInfo
import me.proctor.shieldplayer.SeriesInfo
import me.proctor.shieldplayer.Show
import me.proctor.shieldplayer.Tile
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.horizontalScroll
import me.proctor.shieldplayer.Tmdb
import me.proctor.shieldplayer.VodItem
import me.proctor.shieldplayer.XtreamClient
import me.proctor.shieldplayer.rememberImage

/** Full-bleed artwork with a left scrim so the text column always reads (HIG: edge-to-edge artwork). */
@Composable
private fun DetailBackdrop(backdrop: String?, posterWash: String?) {
    val t = theme
    val back = rememberImage(backdrop, ImgSpec.BACKDROP)
    val wash = if (back == null) rememberImage(posterWash, ImgSpec.WASH) else null
    Box(Modifier.fillMaxSize()) {
        when {
            back != null -> Image(back, null, contentScale = ContentScale.Crop, alignment = Alignment.TopEnd, modifier = Modifier.fillMaxSize())
            wash != null -> Image(wash, null, contentScale = ContentScale.Crop, filterQuality = FilterQuality.High, alpha = 0.75f, modifier = Modifier.fillMaxSize())
        }
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to t.backgroundSolid.copy(alpha = 0.97f), 0.4f to t.backgroundSolid.copy(alpha = 0.8f), 0.8f to t.backgroundSolid.copy(alpha = 0.2f), 1f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to t.backgroundSolid)))
    }
}

@Composable
private fun MetaLine(parts: List<String?>) {
    val p = parts.filterNotNull().filter { it.isNotBlank() }
    if (p.isNotEmpty()) TvText(p.joinToString("   ·   "), color = theme.textMuted)
}

// ---------------------------------------------------------------- movie

@Composable
fun MovieDetailScreen(state: AppState, movie: Movie, returnTo: me.proctor.shieldplayer.Screen) {
    val t = theme
    val play = remember { FocusRequester() }
    var info by remember(movie.id) { mutableStateOf<MovieInfo?>(null) }
    var infoDone by remember(movie.id) { mutableStateOf(false) }
    val resume = state.resumeFor('m', movie.id)
    BackHandler { state.screen = returnTo }
    LaunchedEffect(movie.id) {
        runCatching { play.requestFocus() }
        val c = state.creds ?: return@LaunchedEffect
        info = withContext(Dispatchers.IO) {
            if (DemoMode.isDemo(c.server)) DemoMode.movieInfo(movie) else runCatching { XtreamClient(c).movieInfo(movie.id) }.getOrNull()
        }
        infoDone = true
    }
    val category = state.categoryName(movie.categoryId)
    val ctx = LocalContext.current
    val d = rememberTmdb(false, info?.tmdbId ?: movie.tmdb, movie.title, movie.year, ready = infoDone)
    val trailer = remember(d, info) { me.proctor.shieldplayer.Trailers.pick(info?.youtubeTrailer, d?.videos.orEmpty()) }
    val trailerIntent = remember(trailer) { trailer?.let { TrailerLauncher.intentFor(ctx, it) } }
    var previewOk by remember(movie.id) { mutableStateOf(true) }
    val similar = remember(movie.id, state.rowsVersion) {
        state.library.movies.filter { it.categoryId == movie.categoryId && it.id != movie.id }.take(30)
    }
    val heroUrl = Tmdb.backdrop(d?.backdrop, state.light) ?: info?.backdrop
    Box(Modifier.fillMaxSize()) {
        if (heroUrl != null) HeroBackdrop(heroUrl, info?.backdrop, state.light) else DetailBackdrop(null, movie.poster)
        // Hover preview: the trailer, muted, over the art after 2 s on the page (Full mode, not Fire TV).
        if (trailer != null && previewOk && TrailerPreviews.allowed(ctx, state.light))
            TrailerPreview(trailer, Modifier.align(Alignment.TopEnd).fillMaxWidth(0.62f).aspectRatio(16f / 9f), onFailed = { previewOk = false })
        // No backdrop from the provider: show the poster itself, large, on the right (title pages use the art).
        if (heroUrl == null) {
            val poster = rememberImage(movie.poster, ImgSpec.POSTER)
            if (poster != null) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(top = 44.dp, end = Dims.gutter + 20.dp).width(190.dp).height(285.dp)
                        .clip(RoundedCornerShape(14.dp)).background(t.tile)
                ) { Image(poster, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            }
        }
        Column(Modifier.fillMaxSize().padding(start = Dims.gutter, end = Dims.gutter, top = 44.dp)) {
            Column(Modifier.widthIn(max = 560.dp)) {
                TvText("MOVIE" + (category?.let { "  ·  ${it.uppercase()}" } ?: ""), color = t.accent, size = 18.sp, weight = t.titleWeight)
                Spacer(Modifier.height(6.dp))
                TitleOrLogo(Tmdb.logo(d?.logo)) {
                    Text(movie.title, color = t.text, fontSize = TvType.hero, fontWeight = t.titleWeight, fontFamily = t.font, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 44.sp, letterSpacing = t.titleTracking)
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Badges(badgesFor(d, movie.year, info?.durationSec, movie.title, category))
                    ImdbBadge(rememberImdb("m:${movie.id}", d?.imdbId ?: info?.imdbId), Modifier.padding(start = 10.dp))
                }
                Spacer(Modifier.height(6.dp))
                MetaLine(listOf(movie.rating?.let { "★ %.1f".format(it) }, info?.genre ?: d?.genres?.take(3)?.joinToString(", ")))
                Spacer(Modifier.height(10.dp))
                val plot = info?.plot ?: d?.overview
                if (plot != null) TvText(plot, color = t.text.copy(alpha = 0.88f), maxLines = if (d?.cast?.isNotEmpty() == true) 3 else 4)
                else TvText("No synopsis from your provider for this title.", color = t.textMuted.copy(alpha = 0.8f))
                if (movie.added > 0) {
                    Spacer(Modifier.height(6.dp))
                    TvText("Added " + java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(movie.added * 1000)), color = t.textMuted)
                }
                info?.director?.let { Spacer(Modifier.height(6.dp)); TvText("Director: $it", color = t.textMuted, maxLines = 1) }
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState())) {
                    if (resume != null) {
                        PillButton("▶  Resume  ${formatClock(resume.positionMs)}", onClick = { state.playVod(VodItem.Film(movie), resume.positionMs) }, primary = true, modifier = Modifier.focusRequester(play))
                        PillButton("Start over", onClick = { state.playVod(VodItem.Film(movie), 0) })
                    } else {
                        PillButton("▶  Play", onClick = { state.playVod(VodItem.Film(movie), 0) }, primary = true, modifier = Modifier.focusRequester(play))
                    }
                    val tile = Tile.Film(movie)
                    PillButton(if (state.inMyList(tile)) "\u2713  My Movies" else "+  My Movies", onClick = { state.toggleMyList(tile) }, selected = state.inMyList(tile))
                    if (trailerIntent != null) PillButton("\u25B6  Trailer", onClick = { runCatching { ctx.startActivity(trailerIntent) } })
                    val done = movie.id in state.watchedMovieIds
                    PillButton(if (done) "\u2713 Watched" else "Mark watched", selected = done, onClick = { state.setMovieWatched(movie, !done) })
                }
                // Where to watch (1.11): which of this TV's streaming apps also have it.
                AlsoOnLine(state, tv = false, tmdbId = d?.id, title = movie.title, modifier = Modifier.padding(top = 10.dp))
                resume?.let {
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ProgressLine(it.progress, Modifier.width(220.dp)); Spacer(Modifier.width(12.dp))
                        TvText("${formatDuration(it.durationMs - it.positionMs)} left", color = t.textMuted)
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Spacer(Modifier.weight(1f))
            if (d?.cast?.isNotEmpty() == true) CastRow(d.cast, Modifier.padding(bottom = 6.dp))
            if (similar.isNotEmpty() && d?.cast.isNullOrEmpty()) {
                SectionTitle("More like this")
                PosterStrip(similar.map { Tile.Film(it) }) { tile -> state.screen = me.proctor.shieldplayer.Screen.MovieDetail((tile as Tile.Film).movie, returnTo) }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PosterStrip(tiles: List<Tile>, onClick: (Tile) -> Unit) {
    CompositionLocalProvider(LocalBringIntoViewSpec provides rememberPivotSpec(0.dp)) {
        LazyRow(
            contentPadding = PaddingValues(top = 12.dp, bottom = 20.dp, end = 120.dp),
            horizontalArrangement = Arrangement.spacedBy(Dims.gap),
            modifier = Modifier.height(Dims.posterH * 0.72f + 36.dp),
        ) {
            itemsIndexed(tiles, key = { _, it -> it.key }) { _, tile ->
                val m = (tile as? Tile.Film)?.movie
                SmallPoster(m?.title ?: "", m?.poster) { onClick(tile) }
            }
        }
    }
}

@Composable
private fun SmallPoster(title: String, image: String?, onClick: () -> Unit) {
    val t = theme
    val shape = RoundedCornerShape(10.dp)
    Card(
        onClick = onClick,
        modifier = Modifier.a11y("Movie: $title").width(Dims.posterW * 0.72f).height(Dims.posterH * 0.72f),
        shape = CardDefaults.shape(shape),
        colors = CardDefaults.colors(containerColor = t.tile, focusedContainerColor = t.tileFocused),
        scale = CardDefaults.scale(focusedScale = t.focusScale),
        border = CardDefaults.border(focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape)),
        glow = CardDefaults.glow(focusedGlow = Glow(t.glow, t.glowElevation)),
    ) {
        val img = rememberImage(image, ImgSpec.POSTER)
        if (img != null) Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Box(Modifier.fillMaxSize().padding(8.dp), contentAlignment = Alignment.BottomStart) { Text(title, color = t.text, fontSize = 16.sp, fontFamily = t.font, maxLines = 3) }
    }
}

// ---------------------------------------------------------------- series

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ShowDetailScreen(state: AppState, show: Show, returnTo: me.proctor.shieldplayer.Screen) {
    val t = theme
    val ctx = LocalContext.current
    val play = remember { FocusRequester() }
    var info by remember(show.id) { mutableStateOf<SeriesInfo?>(null) }
    var failed by remember(show.id) { mutableStateOf(false) }
    val last = state.latestEpisodeResume(show.id)
    var season by remember(show.id) { mutableIntStateOf(-1) }
    var focusedEp by remember { mutableStateOf<Episode?>(null) }
    var newCodes by remember(show.id) { mutableStateOf<Set<String>>(emptySet()) }
    var watchedTick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") watchedTick
    val watched = state.watchedCodes(show)
    fun code(e: Episode) = me.proctor.shieldplayer.sync.NewEpisodes.code(e.season, e.number)
    val d = rememberTmdb(true, info?.tmdbId ?: show.tmdb, show.title, show.year, ready = info != null || failed)
    val trailer = remember(d, info) { me.proctor.shieldplayer.Trailers.pick(info?.youtubeTrailer, d?.videos.orEmpty()) }
    val trailerIntent = remember(trailer) { trailer?.let { TrailerLauncher.intentFor(ctx, it) } }
    var previewOk by remember(show.id) { mutableStateOf(true) }
    var stills by remember(show.id) { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(d?.id, season) {
        val id = d?.id ?: return@LaunchedEffect
        if (season < 0) return@LaunchedEffect
        stills = stills + withContext(Dispatchers.IO) { Tmdb.season(ctx, id, season) }.mapNotNull { s -> Tmdb.still(s.still, state.light)?.let { code(Episode("", s.season, s.episode, "", "", null, null, null)) to it } }
    }
    BackHandler { state.screen = returnTo }
    LaunchedEffect(show.id) {
        runCatching { play.requestFocus() }
        val c = state.creds ?: return@LaunchedEffect
        val r = withContext(Dispatchers.IO) {
            if (DemoMode.isDemo(c.server)) DemoMode.seriesInfo(show) else runCatching { XtreamClient(c).seriesInfo(show.id) }.getOrNull()
        }
        info = r
        failed = r == null || r.seasons.isEmpty()
        if (r != null) newCodes = state.openedShow(show, r)
        val firstNewSeason = newCodes.minOrNull()?.let { me.proctor.shieldplayer.sync.NewEpisodes.parse(it)?.first }
        val lastSeason = r?.episodes?.entries?.firstOrNull { (_, eps) -> eps.any { it.id == last?.id } }?.key
        season = firstNewSeason ?: lastSeason ?: r?.seasons?.firstOrNull() ?: -1
    }
    val episodes = info?.episodes?.get(season).orEmpty()
    val resumeEp = info?.episodes?.values?.flatten()?.firstOrNull { it.id == last?.id }
    val firstEp = info?.seasons?.firstOrNull()?.let { info?.episodes?.get(it)?.firstOrNull() }
    // New episodes since this profile last looked: "Play new" starts at the first one.
    val firstNew = newCodes.minOrNull()?.let { c -> info?.episodes?.values?.flatten()?.firstOrNull { me.proctor.shieldplayer.sync.NewEpisodes.code(it.season, it.number) == c } }
    fun playEpisode(ep: Episode, start: Long) {
        state.playedEpisode(show, ep.season, ep.number)
        // The queue is the whole show, so Next carries on into the next season (1.13 QA, review M9).
        val (list, idx) = me.proctor.shieldplayer.EpisodeQueue.forEpisode(info, ep, info?.episodes?.get(ep.season).orEmpty().ifEmpty { listOf(ep) })
        state.playVod(VodItem.Ep(show, list, idx), start)
    }
    Box(Modifier.fillMaxSize()) {
        val heroUrl = Tmdb.backdrop(d?.backdrop, state.light) ?: show.backdrop ?: info?.backdrop
        if (heroUrl != null) HeroBackdrop(heroUrl, show.backdrop ?: info?.backdrop, state.light) else DetailBackdrop(null, show.cover)
        if (trailer != null && previewOk && TrailerPreviews.allowed(ctx, state.light))
            TrailerPreview(trailer, Modifier.align(Alignment.TopEnd).fillMaxWidth(0.55f).aspectRatio(16f / 9f), onFailed = { previewOk = false })
        Column(Modifier.fillMaxSize().padding(top = Dims.safeTop)) {
            Column(Modifier.padding(start = Dims.gutter).widthIn(max = 600.dp)) {
                TvText("SERIES" + (show.genre?.let { "  ·  ${it.uppercase()}" } ?: ""), color = t.accent, size = 18.sp, weight = t.titleWeight)
                Spacer(Modifier.height(4.dp))
                // Long titles drop from Title 1 to Title 2 so the episodes stay on screen.
                val long = show.title.length > 26
                TitleOrLogo(Tmdb.logo(d?.logo)) {
                    Text(show.title, color = t.text, fontSize = if (long) TvType.screenTitle else TvType.hero, fontWeight = t.titleWeight, fontFamily = t.font,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = if (long) 34.sp else 44.sp, letterSpacing = t.titleTracking)
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Badges(badgesFor(d, show.year, null, show.title, show.genre)); Spacer(Modifier.width(12.dp))
                    ImdbBadge(rememberImdb("s:${show.id}", d?.imdbId ?: info?.imdbId), Modifier.padding(end = 12.dp))
                    MetaLine(listOf(show.rating?.let { "★ %.1f".format(it) }, info?.seasons?.size?.let { if (it == 1) "1 season" else "$it seasons" }))
                }
                Spacer(Modifier.height(10.dp))
                (show.plot ?: info?.plot ?: d?.overview)?.let { TvText(it, color = t.text.copy(alpha = 0.88f), maxLines = 2) }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState())) {
                    when {
                        firstNew != null ->
                            PillButton("\u25B6  Play new: S${firstNew.season}:E${firstNew.number}" + if (newCodes.size > 1) "  (${newCodes.size} new)" else "", onClick = { playEpisode(firstNew, 0) }, primary = true, modifier = Modifier.focusRequester(play))
                        resumeEp != null && last != null ->
                            PillButton("▶  Resume S${resumeEp.season}:E${resumeEp.number}", onClick = { playEpisode(resumeEp, last.positionMs) }, primary = true, modifier = Modifier.focusRequester(play))
                        firstEp != null ->
                            PillButton("▶  Play S${firstEp.season}:E${firstEp.number}", onClick = { playEpisode(firstEp, 0) }, primary = true, modifier = Modifier.focusRequester(play))
                        else -> PillButton(if (failed) "Episodes unavailable" else "Loading episodes…", onClick = {}, modifier = Modifier.focusRequester(play))
                    }
                    val tile = Tile.Series(show)
                    PillButton(if (state.inMyList(tile)) "\u2713  My Shows" else "+  My Shows", onClick = { state.toggleMyList(tile) }, selected = state.inMyList(tile))
                    if (trailerIntent != null) PillButton("\u25B6  Trailer", onClick = { runCatching { ctx.startActivity(trailerIntent) } })
                    val seasonCodes = episodes.map { code(it) }
                    if (seasonCodes.isNotEmpty()) {
                        val allW = seasonCodes.all { it in watched }
                        PillButton(if (allW) "Season unwatched" else "\u2713 Season watched", onClick = { state.setWatched(show, seasonCodes, !allW); newCodes = newCodes - seasonCodes.toSet(); watchedTick++ })
                        val every = info?.episodes?.values?.flatten()?.map { code(it) }.orEmpty()
                        PillButton("\u2713 Show watched", onClick = { state.setWatched(show, every, true); newCodes = emptySet(); watchedTick++ })
                    }
                }
                AlsoOnLine(state, tv = true, tmdbId = d?.id, title = show.title, modifier = Modifier.padding(top = 8.dp))
            }
            Spacer(Modifier.height(10.dp))
            info?.takeIf { it.seasons.size > 1 }?.let { inf ->
                Row(Modifier.padding(start = Dims.gutter), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    inf.seasons.forEach { s ->
                        val eps = inf.episodes[s].orEmpty()
                        val w = eps.count { code(it) in watched }
                        PillButton("Season $s" + if (w > 0) "  \u00B7 $w of ${eps.size} watched" else "", onClick = { season = s }, selected = s == season)
                    }
                }
            }
            if (episodes.isNotEmpty()) {
                val listState = rememberLazyListState()
                // Open on the first new episode of this season, if any.
                LaunchedEffect(season, newCodes) { listState.scrollToItem(episodes.indexOfFirst { me.proctor.shieldplayer.sync.NewEpisodes.code(it.season, it.number) in newCodes }.coerceAtLeast(0)) }
                CompositionLocalProvider(LocalBringIntoViewSpec provides rememberPivotSpec(Dims.gutter)) {
                    LazyRow(
                        state = listState,
                        contentPadding = PaddingValues(start = Dims.gutter, end = 200.dp, top = 12.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(Dims.gap),
                    ) {
                        itemsIndexed(episodes, key = { _, e -> e.id }) { _, ep ->
                            EpisodeCard(ep, show, state.resumeFor('e', ep.id)?.progress, still = stills[code(ep)], isNew = me.proctor.shieldplayer.sync.NewEpisodes.code(ep.season, ep.number) in newCodes, watched = code(ep) in watched,
                                left = state.resumeFor('e', ep.id)?.let { formatDuration(it.durationMs - it.positionMs) + " left" },
                                onMenu = { val w = code(ep) in watched; state.setWatched(show, listOf(code(ep)), !w); newCodes = newCodes - code(ep); watchedTick++; state.showToast(if (w) "Marked unwatched" else "Marked watched") },
                                onFocused = { focusedEp = ep }) {
                                playEpisode(ep, state.resumeFor('e', ep.id)?.positionMs ?: 0)
                            }
                        }
                    }
                }
                focusedEp?.takeIf { it.season == season }?.let { ep ->
                    TvText(
                        listOfNotNull("S${ep.season}:E${ep.number}  ${ep.title}", ep.durationSec?.let { formatDuration(it * 1000L) }, ep.plot).joinToString("   ·   "),
                        color = t.textMuted, modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter),
                    )
                }
            }
        }
    }
}

@Composable
private fun EpisodeCard(ep: Episode, show: Show, progress: Float?, still: String? = null, isNew: Boolean = false, watched: Boolean = false, left: String? = null,
                        onMenu: () -> Unit = {}, onFocused: () -> Unit, onClick: () -> Unit) {
    val t = theme
    val shape = RoundedCornerShape(minOf(t.cardRadius, 12.dp))
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    LaunchedEffect(focused) { if (focused) onFocused() }
    Column(Modifier.width(Dims.episodeW)) {
        Card(
            onClick = onClick,
            interactionSource = interaction,
            // Menu on a focused episode marks it watched or unwatched.
            modifier = Modifier.a11y("Episode ${ep.number}: ${ep.title}" + (if (watched) ", watched" else "") + (left?.let { ", $it" } ?: "") + (if (isNew) ", new" else ""))
                .width(Dims.episodeW).height(Dims.episodeH).focusRing(focused, minOf(t.cardRadius, 12.dp), t.focusScale)
                .onPreviewKeyEvent { ev -> if (ev.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && ev.key == androidx.compose.ui.input.key.Key.Menu) { onMenu(); true } else false },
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
                val img = rememberImage(still ?: ep.image ?: show.backdrop, ImgSpec.BACKDROP)
                if (img != null) Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(), alpha = 0.85f)
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.4f to Color.Transparent, 1f to Color(0xE6000000))))
                Text("E${ep.number}", color = Color.White, fontSize = 30.sp, fontWeight = t.titleWeight, fontFamily = t.font, modifier = Modifier.align(Alignment.BottomStart).padding(12.dp))
                ep.durationSec?.let { Text(formatDuration(it * 1000L), color = Color.White.copy(alpha = 0.85f), fontSize = 18.sp, fontFamily = t.font, modifier = Modifier.align(Alignment.BottomEnd).padding(14.dp)) }
                progress?.let { ProgressLine(it, Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) }
                if (watched) Text("\u2713", color = Color.White, fontSize = 22.sp, fontWeight = t.titleWeight,
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).background(Color(0xCC1E8E3E), RoundedCornerShape(12.dp)).padding(horizontal = 8.dp))
                if (isNew) Text("NEW", color = t.onAccent, fontSize = 16.sp, fontWeight = t.titleWeight, fontFamily = t.font,
                    modifier = Modifier.align(Alignment.TopStart).padding(10.dp).background(t.accent, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 2.dp))
            }
        }
        Spacer(Modifier.height(10.dp))
        TvText(ep.title + (left?.let { "  \u00B7  $it" } ?: ""), color = if (focused) t.text else t.textMuted, weight = if (focused) t.titleWeight else t.bodyWeight)
    }
}
