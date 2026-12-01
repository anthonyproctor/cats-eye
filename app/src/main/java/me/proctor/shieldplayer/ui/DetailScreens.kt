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
import androidx.compose.foundation.layout.offset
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
import me.proctor.shieldplayer.Looks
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

/**
 * Everything a movie page knows and can do, shared by every Look (1.17), like ShowPageModel for shows.
 */
class MoviePageModel(val state: AppState, val movie: Movie, val returnTo: me.proctor.shieldplayer.Screen, val play: FocusRequester) {
    var info by mutableStateOf<MovieInfo?>(null)
    var infoDone by mutableStateOf(false)
    var d by mutableStateOf<Tmdb.Details?>(null)
    var trailer by mutableStateOf<String?>(null)
    var trailerIntent by mutableStateOf<android.content.Intent?>(null)
    /** The Trailer button, so Back from the full-screen trailer lands on it. */
    val trailerFocus = FocusRequester()
    var similar by mutableStateOf<List<Movie>>(emptyList())
    val resume get() = state.resumeFor('m', movie.id)
    val category get() = state.categoryName(movie.categoryId)
    val heroUrl: String? get() = Tmdb.backdrop(d?.backdrop, state.light) ?: info?.backdrop
    val plot: String? get() = info?.plot ?: d?.overview
    val watched get() = movie.id in state.watchedMovieIds
    val runtime: String? get() = (d?.runtimeMin ?: info?.durationSec?.div(60))?.takeIf { it > 0 }?.let { m -> if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m" }
    val genres: String? get() = info?.genre ?: d?.genres?.take(3)?.joinToString(", ")
    /** Resume (with time left) or Play. */
    val primary: Pair<String, () -> Unit> get() = resume?.let { r ->
        ("Resume" + (Looks.timeLeft(r.positionMs, r.durationMs)?.let { " \u00B7 $it" } ?: "")) to { state.playVod(VodItem.Film(movie), r.positionMs) }
    } ?: ("Play" to { state.playVod(VodItem.Film(movie), 0) })
    fun startOver() = state.playVod(VodItem.Film(movie), 0)
    fun open(other: Movie) { state.screen = me.proctor.shieldplayer.Screen.MovieDetail(other, returnTo) }
}

@Composable
fun rememberMoviePage(state: AppState, movie: Movie, returnTo: me.proctor.shieldplayer.Screen): MoviePageModel {
    val ctx = LocalContext.current
    val play = remember { FocusRequester() }
    val m = remember(movie.id) { MoviePageModel(state, movie, returnTo, play) }
    LaunchedEffect(movie.id) {
        runCatching { play.requestFocus() }
        val c = state.creds ?: return@LaunchedEffect
        m.info = withContext(Dispatchers.IO) {
            if (DemoMode.isDemo(c.server)) DemoMode.movieInfo(movie) else runCatching { XtreamClient(c).movieInfo(movie.id) }.getOrNull()
        }
        m.infoDone = true
        runCatching { play.requestFocus() }
    }
    val d = rememberTmdb(false, m.info?.tmdbId ?: movie.tmdb, movie.title, movie.year, ready = m.infoDone)
    m.d = d
    m.trailer = remember(d, m.info) { me.proctor.shieldplayer.Trailers.pick(m.info?.youtubeTrailer, d?.videos.orEmpty()) }
    m.trailerIntent = remember(m.trailer) { m.trailer?.let { TrailerLauncher.intentFor(ctx, it) } }
    m.similar = remember(movie.id, state.rowsVersion) { state.visibleMovies.filter { it.categoryId == movie.categoryId && it.id != movie.id }.take(30) }
    return m
}

/** The movie page: the Look's layout when a Look is active, the classic page otherwise. */
@Composable
fun MovieDetailScreen(state: AppState, movie: Movie, returnTo: me.proctor.shieldplayer.Screen) {
    val m = rememberMoviePage(state, movie, returnTo)
    BackHandler { state.screen = returnTo }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
        if (state.lookActive) me.proctor.shieldplayer.ui.looks.LookShells.of(state.look).MoviePage(m)
        else ClassicMoviePage(m)
        DetailCastPanel(state)
        TrailerFullScreen(state, m.trailerFocus)
    }
}

@Composable
private fun ClassicMoviePage(m: MoviePageModel) {
    val t = theme
    val state = m.state; val movie = m.movie; val returnTo = m.returnTo; val play = m.play
    val info = m.info; val resume = m.resume; val category = m.category; val d = m.d
    val ctx = LocalContext.current
    val trailer = m.trailer; val trailerIntent = m.trailerIntent
    var previewOk by remember(movie.id) { mutableStateOf(true) }
    val similar = m.similar
    val heroUrl = m.heroUrl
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
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.offset(x = (-10).dp).horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 10.dp, vertical = 6.dp)) {
                    if (resume != null) {
                        PillButton("▶  Resume  ${formatClock(resume.positionMs)}", onClick = { state.playVod(VodItem.Film(movie), resume.positionMs) }, primary = true, modifier = Modifier.focusRequester(play))
                        PillButton("Start over", onClick = { state.playVod(VodItem.Film(movie), 0) })
                    } else {
                        PillButton("▶  Play", onClick = { state.playVod(VodItem.Film(movie), 0) }, primary = true, modifier = Modifier.focusRequester(play))
                    }
                    val tile = Tile.Film(movie)
                    PillButton(if (state.inMyList(tile)) "\u2713  My Movies" else "+  My Movies", onClick = { state.toggleMyList(tile) }, selected = state.inMyList(tile))
                    if (trailerIntent != null || trailer != null) PillButton("\u25B6  Trailer", modifier = Modifier.focusRequester(m.trailerFocus), onClick = { openTrailer(ctx, state, trailer, trailerIntent) })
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

/**
 * Everything a show page knows and can do, shared by every Look (1.17). A Look's show page only arranges these
 * pieces; loading, TMDB art and stills, new-episode marks, watched state and playing live here, once.
 */
class ShowPageModel(
    val state: AppState,
    val show: Show,
    val returnTo: me.proctor.shieldplayer.Screen,
    val play: FocusRequester,
) {
    var info by mutableStateOf<SeriesInfo?>(null)
    var failed by mutableStateOf(false)
    var season by mutableIntStateOf(-1)
    var focusedEp by mutableStateOf<Episode?>(null)
    /** The focused episode card, so focus goes back to it when its menu closes. */
    val epReturn = FocusRequester()
    var newCodes by mutableStateOf<Set<String>>(emptySet())
    var watchedTick by mutableIntStateOf(0)
    var stills by mutableStateOf<Map<String, String>>(emptyMap())
    var d by mutableStateOf<Tmdb.Details?>(null)
    var trailerIntent by mutableStateOf<android.content.Intent?>(null)
    var trailer by mutableStateOf<String?>(null)
    /** The Trailer button, so Back from the full-screen trailer lands on it. */
    val trailerFocus = FocusRequester()
    // 1.18 (C3, seen on the garage Shield): read the watched tick and the resume list, so a Mark watched that drops a
    // resume point redraws the hero's primary ("Resume S1:E1" went stale until the page was reopened).
    val last get() = run { @Suppress("UNUSED_EXPRESSION") watchedTick; @Suppress("UNUSED_EXPRESSION") state.resume; state.latestEpisodeResume(show.id) }
    val watched: Set<String> get() { @Suppress("UNUSED_EXPRESSION") watchedTick; return state.watchedCodes(show).toSet() }
    fun code(e: Episode) = me.proctor.shieldplayer.sync.NewEpisodes.code(e.season, e.number)
    val episodes: List<Episode> get() = info?.episodes?.get(season).orEmpty()
    val resumeEp: Episode? get() = info?.episodes?.values?.flatten()?.firstOrNull { it.id == last?.id }
    val firstEp: Episode? get() = info?.seasons?.firstOrNull()?.let { info?.episodes?.get(it)?.firstOrNull() }
    val firstNew: Episode? get() = newCodes.minOrNull()?.let { c -> info?.episodes?.values?.flatten()?.firstOrNull { code(it) == c } }
    val heroUrl: String? get() = Tmdb.backdrop(d?.backdrop, state.light) ?: show.backdrop ?: info?.backdrop
    val plot: String? get() = show.plot ?: info?.plot ?: d?.overview
    val seasonsLabel: String? get() = info?.seasons?.size?.let { if (it == 1) "1 season" else "$it seasons" }
    fun isNew(ep: Episode) = code(ep) in newCodes
    fun isWatched(ep: Episode) = code(ep) in watched
    fun leftFor(ep: Episode): String? = state.resumeFor('e', ep.id)?.let { Looks.timeLeft(it.positionMs, it.durationMs) }
    fun progressFor(ep: Episode): Float? = state.resumeFor('e', ep.id)?.progress
    fun playEpisode(ep: Episode, start: Long) {
        state.playedEpisode(show, ep.season, ep.number)
        // The queue is the whole show, so Next carries on into the next season (1.13 QA, review M9).
        val (list, idx) = me.proctor.shieldplayer.EpisodeQueue.forEpisode(info, ep, info?.episodes?.get(ep.season).orEmpty().ifEmpty { listOf(ep) })
        state.playVod(VodItem.Ep(show, list, idx), start)
    }
    fun playFocused(ep: Episode) = playEpisode(ep, state.resumeFor('e', ep.id)?.positionMs ?: 0)
    /** The one primary action: Play new, Resume (with time left), or Play the first episode. Null while loading. */
    val primary: Pair<String, () -> Unit>? get() {
        val l = last
        val (kind, ep) = Looks.showPrimary(resumeEp?.takeIf { l != null }, firstNew, firstEp) ?: return null
        return when (kind) {
            Looks.ShowAction.RESUME -> ("Resume S${ep.season}:E${ep.number}" + (Looks.timeLeft(l!!.positionMs, l.durationMs)?.let { " \u00B7 $it" } ?: "")) to { playEpisode(ep, l.positionMs) }
            Looks.ShowAction.PLAY_NEW -> ("Play new S${ep.season}:E${ep.number}" + if (newCodes.size > 1) "  (${newCodes.size} new)" else "") to { playEpisode(ep, 0) }
            Looks.ShowAction.PLAY_FIRST -> "Play S${ep.season}:E${ep.number}" to { playEpisode(ep, 0) }
        }
    }
    val loadingLabel get() = if (failed) "Episodes unavailable" else "Loading episodes\u2026"
    fun toggleEpisodeWatched(ep: Episode) {
        val w = isWatched(ep); state.setWatched(show, listOf(code(ep)), !w); if (!w) clearProgress(listOf(ep)); newCodes = newCodes - code(ep); watchedTick++
        state.showToast(if (w) "Marked unwatched" else "Marked watched")
    }
    /** The episode whose Menu (watched, watched up to here) is open. */
    var menuFor by mutableStateOf<Episode?>(null)
    /** 1.17: this episode and every one before it, earlier seasons included, watched (per profile, synced). */
    fun markUpTo(ep: Episode) {
        val eps = me.proctor.shieldplayer.EpisodeQueue.upTo(info, ep)
        val codes = eps.map { code(it) }
        state.setWatched(show, codes, true); clearProgress(eps); newCodes = newCodes - codes.toSet(); watchedTick++
        state.showToast("Watched up to S${ep.season}:E${ep.number}")
    }
    fun setSeasonWatched(w: Boolean) { val c = episodes.map { code(it) }; state.setWatched(show, c, w); if (w) clearProgress(episodes); newCodes = newCodes - c.toSet(); watchedTick++ }
    fun setShowWatched() { val all = info?.episodes?.values?.flatten().orEmpty(); state.setWatched(show, all.map { code(it) }, true); clearProgress(all); newCodes = emptySet(); watchedTick++ }
    /** Final check 1.17 M6: an episode marked watched drops its resume point, so it shows the check, not "1 min left"
     *  and a bar (and Resume moves on). Only episodes that have one are touched. */
    private fun clearProgress(eps: Collection<Episode>) { for (e in eps) if (state.resumeFor('e', e.id) != null) state.clearResume('e', e.id) }
    val seasonAllWatched get() = episodes.isNotEmpty() && episodes.all { isWatched(it) }
    fun watchedCount(s: Int) = info?.episodes?.get(s).orEmpty().count { isWatched(it) }
}

/** Loads a show page's model once per show (provider info, TMDB details and season stills). */
@Composable
fun rememberShowPage(state: AppState, show: Show, returnTo: me.proctor.shieldplayer.Screen): ShowPageModel {
    val ctx = LocalContext.current
    val play = remember { FocusRequester() }
    val m = remember(show.id) { ShowPageModel(state, show, returnTo, play) }
    val d = rememberTmdb(true, m.info?.tmdbId ?: show.tmdb, show.title, show.year, ready = m.info != null || m.failed)
    m.d = d
    m.trailer = remember(d, m.info) { me.proctor.shieldplayer.Trailers.pick(m.info?.youtubeTrailer, d?.videos.orEmpty()) }
    m.trailerIntent = remember(m.trailer) { m.trailer?.let { TrailerLauncher.intentFor(ctx, it) } }
    LaunchedEffect(d?.id, m.season) {
        val id = d?.id ?: return@LaunchedEffect
        if (m.season < 0) return@LaunchedEffect
        m.stills = m.stills + withContext(Dispatchers.IO) { Tmdb.season(ctx, id, m.season) }.mapNotNull { s -> Tmdb.still(s.still, state.light)?.let { me.proctor.shieldplayer.sync.NewEpisodes.code(s.season, s.episode) to it } }
    }
    LaunchedEffect(show.id) {
        runCatching { play.requestFocus() }
        val c = state.creds ?: return@LaunchedEffect
        val r = withContext(Dispatchers.IO) {
            if (DemoMode.isDemo(c.server)) DemoMode.seriesInfo(show) else runCatching { XtreamClient(c).seriesInfo(show.id) }.getOrNull()
        }
        m.info = r
        m.failed = r == null || r.seasons.isEmpty()
        if (r != null) m.newCodes = state.openedShow(show, r)
        if (r != null) state.rememberEpisodeList(show, r.episodes.values.flatten().filter { it.season > 0 }.map { m.code(it) }.distinct().sorted())
        val last = m.last
        val firstNewSeason = m.newCodes.minOrNull()?.let { me.proctor.shieldplayer.sync.NewEpisodes.parse(it)?.first }
        val lastSeason = r?.episodes?.entries?.firstOrNull { (_, eps) -> eps.any { it.id == last?.id } }?.key
        m.season = firstNewSeason ?: lastSeason ?: r?.seasons?.firstOrNull() ?: -1
        runCatching { play.requestFocus() }
    }
    return m
}

/** The show page: the Look's layout when a Look is active, the classic page otherwise. */
@Composable
fun ShowDetailScreen(state: AppState, show: Show, returnTo: me.proctor.shieldplayer.Screen) {
    val m = rememberShowPage(state, show, returnTo)
    BackHandler { state.screen = returnTo }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
        if (state.lookActive) me.proctor.shieldplayer.ui.looks.LookShells.of(state.look).ShowPage(m)
        else ClassicShowPage(m)
        DetailCastPanel(state)
        TrailerFullScreen(state, m.trailerFocus)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ClassicShowPage(m: ShowPageModel) {
    val t = theme
    val state = m.state; val show = m.show; val d = m.d
    val ctx = LocalContext.current
    var previewOk by remember(show.id) { mutableStateOf(true) }
    val episodes = m.episodes
    Box(Modifier.fillMaxSize()) {
        val heroUrl = m.heroUrl
        if (heroUrl != null) HeroBackdrop(heroUrl, show.backdrop ?: m.info?.backdrop, state.light) else DetailBackdrop(null, show.cover)
        val trailer = m.trailer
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
                    ImdbBadge(rememberImdb("s:${show.id}", d?.imdbId ?: m.info?.imdbId), Modifier.padding(end = 12.dp))
                    MetaLine(listOf(show.rating?.let { "★ %.1f".format(it) }, m.seasonsLabel))
                }
                Spacer(Modifier.height(10.dp))
                m.plot?.let { TvText(it, color = t.text.copy(alpha = 0.88f), maxLines = 2) }
                Spacer(Modifier.height(12.dp))
                // Living room review #9: inner padding so the focused (scaled) first pill isn't clipped at the left, and one
                // primary pill for loading and loaded so focus stays on it instead of falling to My Shows.
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.offset(x = (-10).dp).horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 10.dp, vertical = 6.dp)) {
                    val p = m.primary
                    PillButton(p?.let { "\u25B6  " + it.first } ?: m.loadingLabel, onClick = { p?.second?.invoke() }, primary = p != null, modifier = Modifier.focusRequester(m.play))
                    val tile = Tile.Series(show)
                    PillButton(if (state.inMyList(tile)) "\u2713  My Shows" else "+  My Shows", onClick = { state.toggleMyList(tile) }, selected = state.inMyList(tile))
                    if (m.trailerIntent != null || m.trailer != null) PillButton("\u25B6  Trailer", modifier = Modifier.focusRequester(m.trailerFocus), onClick = { openTrailer(ctx, state, m.trailer, m.trailerIntent) })
                    if (episodes.isNotEmpty()) {
                        val allW = m.seasonAllWatched
                        // Living room review #21: actions read as actions, not states.
                        PillButton(if (allW) "Mark season unwatched" else "Mark season watched", onClick = { m.setSeasonWatched(!allW) })
                        PillButton("Mark show watched", onClick = { m.setShowWatched() })
                    }
                }
                AlsoOnLine(state, tv = true, tmdbId = d?.id, title = show.title, modifier = Modifier.padding(top = 8.dp))
            }
            Spacer(Modifier.height(10.dp))
            m.info?.takeIf { it.seasons.size > 1 }?.let { inf ->
                Row(Modifier.padding(start = Dims.gutter), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    inf.seasons.forEach { s ->
                        val eps = inf.episodes[s].orEmpty()
                        val w = m.watchedCount(s)
                        PillButton("Season $s" + if (w > 0) "  \u00B7 $w of ${eps.size} watched" else "", onClick = { m.season = s }, selected = s == m.season)
                    }
                }
            }
            if (episodes.isNotEmpty()) {
                val listState = rememberLazyListState()
                // Open on the first new episode of this season, if any.
                LaunchedEffect(m.season, m.newCodes) { listState.scrollToItem(episodes.indexOfFirst { m.isNew(it) }.coerceAtLeast(0)) }
                CompositionLocalProvider(LocalBringIntoViewSpec provides rememberPivotSpec(Dims.gutter)) {
                    LazyRow(
                        state = listState,
                        contentPadding = PaddingValues(start = Dims.gutter, end = 200.dp, top = 12.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(Dims.gap),
                    ) {
                        itemsIndexed(episodes, key = { _, e -> e.id }) { _, ep ->
                            EpisodeCard(ep, show, m.progressFor(ep), still = m.stills[m.code(ep)], isNew = m.isNew(ep), watched = m.isWatched(ep),
                                left = m.leftFor(ep), onMenu = { m.menuFor = ep }, onHold = { m.state.runAfterOkUp { m.menuFor = ep } }, onFocused = { m.focusedEp = ep }) { m.playFocused(ep) }
                        }
                    }
                }
                m.focusedEp?.takeIf { it.season == m.season }?.let { ep ->
                    TvText(
                        listOfNotNull("S${ep.season}:E${ep.number}  ${ep.title}", ep.durationSec?.let { formatDuration(it * 1000L) }, ep.plot).joinToString("   ·   "),
                        color = t.textMuted, modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter), maxLines = 2,
                    )
                }
            }
        }
        EpisodeMenu(m)
    }
}

@Composable
private fun EpisodeCard(ep: Episode, show: Show, progress: Float?, still: String? = null, isNew: Boolean = false, watched: Boolean = false, left: String? = null,
                        onMenu: () -> Unit = {}, onHold: () -> Unit = {}, onFocused: () -> Unit, onClick: () -> Unit) {
    val t = theme
    val shape = RoundedCornerShape(minOf(t.cardRadius, 12.dp))
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    LaunchedEffect(focused) { if (focused) onFocused() }
    Column(Modifier.width(Dims.episodeW)) {
        Card(
            onClick = onClick,
            // 1.21 basic-remote audit: Hold OK too (a Fire TV remote has no Menu key). Review 1.21 B2: on the OK key-up
            // (runAfterOkUp), never under the finger, or the held key lands on "Mark watched" and flips it.
            onLongClick = onHold,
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


/**
 * Menu on an episode (every Look and the classic page): watched or unwatched, and "Mark watched up to here", which
 * marks it and every earlier episode, earlier seasons included.
 */
@Composable
fun EpisodeMenu(m: ShowPageModel) {
    val ep = m.menuFor ?: return
    val t = theme
    val first = remember { FocusRequester() }
    // Focus goes back to the episode when the menu closes (it fell to the action row on the Shield).
    fun dismiss() { m.menuFor = null; android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ runCatching { m.epReturn.requestFocus() } }, 80) }
    BackHandler { dismiss() }
    LaunchedEffect(ep.id) { runCatching { first.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(480.dp).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TitleText("S${ep.season}:E${ep.number}  ${ep.title}", size = TvType.rowTitle)
                val w = m.isWatched(ep)
                PillButton(if (w) "Mark unwatched" else "Mark watched", onClick = { dismiss(); m.toggleEpisodeWatched(ep) },
                    modifier = Modifier.fillMaxWidth().focusRequester(first))
                PillButton("Mark watched up to here", onClick = { dismiss(); m.markUpTo(ep) }, modifier = Modifier.fillMaxWidth())
                PillButton("Cancel", onClick = { dismiss() }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
