package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.CastMatch
import me.proctor.shieldplayer.ImgSpec
import me.proctor.shieldplayer.Tmdb
import me.proctor.shieldplayer.VodItem
import me.proctor.shieldplayer.rememberImage

/**
 * "In this episode" on pause (1.10): the cast from TMDB with headshots. Fetched only once the viewer has been
 * paused a moment, once per title, from the TMDB JSON cache when it can be; headshots go through the shared image
 * cache (memory LRU and the disk budget). No key, no row. The key is the one set in Settings or by the hub.
 */
object PauseCast {
    /** Loads the cast for what's playing; empty when there's no key, no match or no network. Call off the main thread. */
    fun load(ctx: android.content.Context, state: AppState, item: VodItem): List<Tmdb.Person> {
        val c = state.creds ?: return emptyList()
        val demo = me.proctor.shieldplayer.DemoMode.isDemo(c.server)
        if (!Tmdb.hasKey(ctx)) return if (demo && item !is VodItem.Replay) me.proctor.shieldplayer.DemoMode.demoCast() else emptyList()
        return when (item) {
            is VodItem.Ep -> {
                val tmdbId = item.show.tmdb ?: if (demo) me.proctor.shieldplayer.DemoMode.seriesInfo(item.show)?.tmdbId
                    else runCatching { me.proctor.shieldplayer.XtreamClient(c).seriesInfo(item.show.id) }.getOrNull()?.tmdbId
                val d = Tmdb.show(ctx, tmdbId, item.show.title, item.show.year) ?: return emptyList()
                val e = item.episodes[item.index]
                Tmdb.episodeCast(ctx, d.id, e.season, e.number).ifEmpty { d.cast }
            }
            is VodItem.Film -> {
                val tmdbId = item.movie.tmdb ?: if (demo) me.proctor.shieldplayer.DemoMode.movieInfo(item.movie)?.tmdbId
                    else runCatching { me.proctor.shieldplayer.XtreamClient(c).movieInfo(item.movie.id) }.getOrNull()?.tmdbId
                Tmdb.movie(ctx, tmdbId, item.movie.title, item.movie.year)?.cast.orEmpty()
            }
            is VodItem.Replay -> emptyList()
        }
    }

    fun heading(item: VodItem) = if (item is VodItem.Ep) "In this episode" else "In this movie"
    fun playingId(item: VodItem) = when (item) { is VodItem.Ep -> "s" + item.show.id; is VodItem.Film -> "m" + item.movie.id; is VodItem.Replay -> null }
}

/** The row of headshots. Down or Back leaves it; OK on a person opens their titles in your library. */
@Composable
fun PauseCastRow(heading: String, cast: List<Tmdb.Person>, first: FocusRequester, onPick: (Tmdb.Person) -> Unit, onLeave: () -> Unit) {
    val t = theme
    Column(Modifier.fillMaxWidth().onPreviewKeyEvent { ev ->
        if (ev.type == KeyEventType.KeyDown && (ev.key == Key.DirectionUp || ev.key == Key.Back)) { onLeave(); true } else false
    }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TvText(heading, color = Color.White, weight = t.titleWeight)
            Spacer(Modifier.width(10.dp))
            TvText(PauseCastNav.HINT, color = t.accent, size = TvType.small, modifier = Modifier.probe("cast-hint"))
            Spacer(Modifier.width(14.dp))
            TvText("OK to see them in your library", color = Color.White.copy(alpha = 0.6f), size = TvType.small)
        }
        LazyRow(contentPadding = PaddingValues(top = 8.dp, bottom = 6.dp, end = 120.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(cast.size) { i ->
                val p = cast[i]
                Surface(onClick = { onPick(p) }, modifier = (if (i == 0) Modifier.focusRequester(first) else Modifier).a11y(p.name + (p.role?.let { " as $it" } ?: "")).width(104.dp),
                    shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
                    colors = ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = t.overlayPanel),
                    scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
                    border = ClickableSurfaceDefaults.border(focusedBorder = androidx.tv.material3.Border(BorderStroke(3.dp, t.focusBorder)))) {
                    Column(Modifier.padding(vertical = 6.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Headshot(p, 64)
                        Spacer(Modifier.height(4.dp))
                        Text(p.name, color = Color.White, fontSize = 16.sp, fontFamily = t.font, maxLines = 1, modifier = Modifier.padding(horizontal = 4.dp))
                        p.role?.let { Text(it, color = Color.White.copy(alpha = 0.7f), fontSize = 16.sp, fontFamily = t.font, maxLines = 1, modifier = Modifier.padding(horizontal = 4.dp)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Headshot(p: Tmdb.Person, sizeDp: Int) {
    val t = theme
    val img = rememberImage(Tmdb.face(p.photo), ImgSpec.POSTER)
    Box(Modifier.size(sizeDp.dp).clip(CircleShape).background(t.tile), contentAlignment = Alignment.Center) {
        if (img != null) Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Text(p.name.split(' ').mapNotNull { it.firstOrNull() }.take(2).joinToString(""), color = t.textMuted, fontSize = (sizeDp / 3).sp)
    }
}

/**
 * Where Down goes on the paused movie or episode (owner bug, 1.17: the cast row sat under the controls but was
 * entered with Up). Order: controls, then (episodes) the episodes row, then the cast row; Up or Back leaves it.
 */
object PauseCastNav {
    enum class Target { EPISODES, CAST, PICKER, TRAY }
    const val HINT = "Cast \u2193"
    fun downFromControls(episode: Boolean, paused: Boolean, hasCast: Boolean): Target = when {
        episode -> Target.EPISODES
        paused && hasCast -> Target.CAST
        else -> Target.PICKER
    }
    fun downFromEpisodes(paused: Boolean, hasCast: Boolean): Target = if (paused && hasCast) Target.CAST else Target.TRAY
}

/** A side panel: this person's titles that are in your library. OK opens one; Back closes. */
@Composable
fun PersonPanel(state: AppState, person: Tmdb.Person, excludeId: String?, onOpen: (CastMatch.Hit) -> Unit, onDismiss: () -> Unit, closeLabel: String = "Back to the video") {
    val t = theme
    val ctx = LocalContext.current
    var hits by remember(person) { mutableStateOf<List<CastMatch.Hit>?>(null) }
    val first = remember { FocusRequester() }
    val close = remember { FocusRequester() }
    BackHandler { onDismiss() }
    LaunchedEffect(person) {
        hits = withContext(Dispatchers.IO) {
            val credits = person.id?.let { id ->
                me.proctor.shieldplayer.DemoMode.demoCredits(id, state.library.movies, state.library.shows) ?: Tmdb.personCredits(ctx, id)
            }.orEmpty()
            CastMatch.inLibrary(credits, state.visibleMovies, state.visibleShows, excludeId) // never adult or hidden titles
        }
    }
    LaunchedEffect(hits) { kotlinx.coroutines.delay(40); runCatching { if (hits.isNullOrEmpty()) close.requestFocus() else first.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0x99000000))) {
        Panel(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(440.dp).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(horizontal = 26.dp, vertical = 30.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Headshot(person, 72)
                    Spacer(Modifier.width(16.dp))
                    Column {
                        TitleText(person.name, size = TvType.rowTitle)
                        person.role?.let { TvText("as $it", color = t.textMuted, maxLines = 1) }
                    }
                }
                Spacer(Modifier.height(18.dp))
                TvText("In your library", color = t.accent, weight = t.titleWeight)
                Spacer(Modifier.height(8.dp))
                when (val h = hits) {
                    null -> Row(verticalAlignment = Alignment.CenterVertically) { Spinner(28.dp); Spacer(Modifier.width(12.dp)); TvText("Looking…", color = t.textMuted) }
                    else -> {
                        if (h.isEmpty()) TvText("Nothing else with ${person.name} in your library.", color = t.textMuted, maxLines = 3)
                        LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
                            items(h.size) { i ->
                                val hit = h[i]
                                val key = when (hit) { is CastMatch.Hit.Series -> "s:${hit.show.id}"; is CastMatch.Hit.Film -> "m:${hit.movie.id}" }
                                val imdb = rememberImdb(key, null)
                                val label = (if (hit is CastMatch.Hit.Series) "▤  " else "▣  ") + hit.title + (imdb?.let { "   IMDb ${it.label}" } ?: "")
                                PillButton(label, onClick = { onOpen(hit) }, modifier = (if (i == 0) Modifier.focusRequester(first) else Modifier).fillMaxWidth())
                            }
                        }
                        if (h.isNotEmpty()) TvText(me.proctor.shieldplayer.Imdb.NOTICE, color = t.textMuted.copy(alpha = 0.8f), size = TvType.small, maxLines = 2, modifier = Modifier.padding(top = 6.dp))
                        Spacer(Modifier.height(12.dp))
                        PillButton(closeLabel, onClick = onDismiss, modifier = Modifier.focusRequester(close))
                    }
                }
            }
        }
    }
}
