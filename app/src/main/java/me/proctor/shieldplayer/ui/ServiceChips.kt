package me.proctor.shieldplayer.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.BrowseRow
import me.proctor.shieldplayer.NetflixTop10
import me.proctor.shieldplayer.RowStyle
import me.proctor.shieldplayer.ServiceSync
import me.proctor.shieldplayer.Services
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.Tile

/**
 * 1.16: the service chips on Movies and Shows (All, Netflix, Prime Video, ...), each with "Originals" / "Everything
 * on it" (and Netflix's "Top 10"), coverage and a "Not in your library" list; and Home's "Top 10 on Netflix this
 * week" row. Data: [Services], [NetflixTop10], [ServiceSync].
 */
enum class ServiceView(val label: String) { ORIGINALS("Originals"), ALL("Everything on it"), TOP10("Top 10") }

object ServicePrefs {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("services", Context.MODE_PRIVATE)
    private fun k(profile: String?) = "view_" + (profile?.filter { it.isLetterOrDigit() || it == '-' || it == '_' }?.take(64) ?: "default")
    /** Originals or Everything on it, remembered per profile. */
    fun view(ctx: Context, profile: String?): ServiceView = runCatching { ServiceView.valueOf(sp(ctx).getString(k(profile), null) ?: "ORIGINALS") }.getOrDefault(ServiceView.ORIGINALS)
    fun setView(ctx: Context, profile: String?, v: ServiceView) { if (view(ctx, profile) != v) sp(ctx).edit().putString(k(profile), v.name).apply() }
    /** Home's Top 10 on Netflix row: on by default. */
    fun top10Home(ctx: Context) = sp(ctx).getBoolean("top10_home", true)
    fun setTop10Home(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("top10_home", on).apply(); homeTick++ }
    /** Bumped when the Home toggle changes, so Home re-reads it. */
    var homeTick by androidx.compose.runtime.mutableIntStateOf(0); private set
}

class ServiceUi {
    var chip by mutableStateOf<String?>(null)
    var view by mutableStateOf(ServiceView.ORIGINALS)
    var missingFor by mutableStateOf<String?>(null)
    /** Computed once per screen by [rememberServiceRows]; the chip bar and the panel read these. */
    var result by mutableStateOf<Services.Result?>(null)
    var top10 by mutableStateOf<List<Pair<Tile, Int>>>(emptyList())
}

const val TOP10_ROW = "home:top10netflix"
/** Tile key -> rank for the rows that show Netflix-style rank numerals. */
val LocalRanks = compositionLocalOf<Map<String, Int>> { emptyMap() }

/** The library matched against every service list. Recomputed only when lists or the library change, off the main thread. */
@Composable
fun rememberServiceResult(state: AppState, active: Boolean): Services.Result? {
    val ctx = LocalContext.current
    val v = ServiceSync.version
    val r by produceState<Services.Result?>(null, v, state.rowsVersion, active) {
        if (!active) return@produceState
        // Only what this profile may see (adult filter, hidden sections): final-1.16.1 H1.
        val movies = state.visibleMovies; val shows = state.visibleShows
        value = withContext(Dispatchers.Default) {
            val lists = withContext(Dispatchers.IO) { ServiceSync.lists(ctx) }
            val items = movies.map { Services.Item("m:${it.id}", false, it.title, it.year) } + shows.map { Services.Item("s:${it.id}", true, it.title, it.year) }
            val ids = buildMap { movies.forEach { m -> m.tmdb?.toLongOrNull()?.let { put("m:${m.id}", it) } }; shows.forEach { s -> s.tmdb?.toLongOrNull()?.let { put("s:${s.id}", it) } } }
            Services.match(lists, items, ids)
        }
    }
    return r
}

@Composable
fun rememberTop10(state: AppState, active: Boolean): List<Pair<Tile, Int>> {
    val ctx = LocalContext.current
    val v = ServiceSync.top10Version
    val r by produceState(emptyList<Pair<Tile, Int>>(), v, state.rowsVersion, active) {
        if (!active) return@produceState
        // The profile-visible lists, like every other row (final-1.16.1 H1).
        val movies = state.visibleMovies; val shows = state.visibleShows
        value = withContext(Dispatchers.Default) { NetflixTop10.match(withContext(Dispatchers.IO) { ServiceSync.top10(ctx) }, movies, shows) }
    }
    return r
}

/** Pure: which views a service has for this tab (only the ones with matches). */
fun serviceViews(result: Services.Result?, service: String, tv: Boolean, top10: List<Pair<Tile, Int>>): List<ServiceView> {
    val p = if (tv) "s:" else "m:"
    return listOfNotNull(
        ServiceView.ORIGINALS.takeIf { result?.keys(service, Services.Mode.ORIGINALS)?.any { it.startsWith(p) } == true },
        ServiceView.ALL.takeIf { result?.keys(service, Services.Mode.ON_NOW)?.any { it.startsWith(p) } == true },
        ServiceView.TOP10.takeIf { service == "netflix" && top10.any { (t, _) -> (t is Tile.Series) == tv } },
    )
}

/** Pure: the rows a chip shows. Category rows keep only matched titles (empty ones drop); Top 10 is one ranked row. */
fun serviceRows(rows: List<BrowseRow>, service: String, view: ServiceView, result: Services.Result?, top10: List<Pair<Tile, Int>>, tv: Boolean): List<BrowseRow> {
    val label = Services.byId(service)?.label ?: service
    if (view == ServiceView.TOP10) {
        val tiles = top10.filter { (t, _) -> (t is Tile.Series) == tv }.map { it.first }
        return if (tiles.isEmpty()) emptyList() else listOf(BrowseRow("svc:$service:top10", "Top 10 on $label this week", tiles, RowStyle.POSTER))
    }
    val keys = result?.keys(service, if (view == ServiceView.ORIGINALS) Services.Mode.ORIGINALS else Services.Mode.ON_NOW).orEmpty()
    return rows.mapNotNull { r ->
        val kept = r.tiles.filter { it.key in keys }
        if (kept.isEmpty()) null else r.copy(id = "svc:$service:${view.name}:${r.id}", tiles = kept, rowKey = null, why = null)
    }
}

/** Pure: Home with the Top 10 row placed after Continue Watching (or second). Hidden under [NetflixTop10.MIN_SHOWN]. */
fun withTop10Row(rows: List<BrowseRow>, top10: List<Pair<Tile, Int>>): List<BrowseRow> {
    if (top10.size < NetflixTop10.MIN_SHOWN) return rows
    val row = BrowseRow(TOP10_ROW, "Top 10 on Netflix this week", top10.map { it.first }, RowStyle.POSTER)
    val at = rows.indexOfFirst { it.id == AppState.CONTINUE }.let { if (it >= 0) it + 1 else minOf(1, rows.size) }
    return rows.take(at) + row + rows.drop(at)
}

/** The rows a browse screen shows, with the chip's filter or the Top 10 row applied. */
@Composable
fun rememberServiceRows(state: AppState, tab: Tab, rows: List<BrowseRow>, ui: ServiceUi): Pair<List<BrowseRow>, Map<String, Int>> {
    val ctx = LocalContext.current
    val chipTab = tab == Tab.MOVIES || tab == Tab.SHOWS
    val top10On = remember(tab, ServicePrefs.homeTick) { ServicePrefs.top10Home(ctx) }
    LaunchedEffect(tab, state.profile) {
        ui.view = ServicePrefs.view(ctx, state.profile?.id)
        if (chipTab) ServiceSync.kick(ctx)
        me.proctor.shieldplayer.Imdb.kick(ctx, idle = { state.screen is me.proctor.shieldplayer.Screen.Browse })
        if (chipTab || (tab == Tab.HOME && top10On)) ServiceSync.kickTop10(ctx, idle = { state.screen is me.proctor.shieldplayer.Screen.Browse })
    }
    val result = rememberServiceResult(state, chipTab)
    val top10 = rememberTop10(state, chipTab || (tab == Tab.HOME && top10On))
    ui.result = result; ui.top10 = top10
    val ranks = remember(top10) { top10.associate { it.first.key to it.second } }
    val out = remember(rows, ui.chip, ui.view, result, top10, top10On) {
        when {
            tab == Tab.HOME && top10On -> withTop10Row(rows, top10)
            chipTab && ui.chip != null -> {
                val tv = tab == Tab.SHOWS
                val views = serviceViews(result, ui.chip!!, tv, top10)
                val v = ui.view.takeIf { it in views } ?: views.firstOrNull()
                if (v == null) rows else serviceRows(rows, ui.chip!!, v, result, top10, tv)
            }
            else -> rows
        }
    }
    return out to ranks
}

/** All, then each service with matches on this tab. Under it, when one is picked: its views, coverage and credits. */
@Composable
fun ServiceChipBar(state: AppState, tab: Tab, ui: ServiceUi) {
    val ctx = LocalContext.current
    val t = theme
    val tv = tab == Tab.SHOWS
    val result = ui.result
    val top10 = ui.top10
    val chips = remember(result, top10, tv) { Services.ALL.filter { serviceViews(result, it.id, tv, top10).isNotEmpty() } }
        .ifEmpty { if (UiProbe.on && UiProbe.fakeChips) Services.ALL.take(6) else emptyList() }
    if (chips.isEmpty()) return
    val padV = LocalUiSize.current.chipPadV // 1.19: slimmer in Compact
    Column(Modifier.fillMaxWidth().padding(start = Dims.gutter, end = Dims.gutter, bottom = 2.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PillButton("All", selected = ui.chip == null, onClick = { ui.chip = null }, padV = padV, modifier = Modifier.probe("chip:all"))
            chips.forEach { s -> PillButton(s.label, selected = ui.chip == s.id, onClick = { ui.chip = if (ui.chip == s.id) null else s.id }, padV = padV) }
        }
        val chip = ui.chip ?: return@Column
        val views = serviceViews(result, chip, tv, top10)
        val current = ui.view.takeIf { it in views } ?: views.firstOrNull()
        Row(Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            views.forEach { v -> PillButton(v.label, selected = v == current, onClick = { ui.view = v; if (v != ServiceView.TOP10) ServicePrefs.setView(ctx, state.profile?.id, v) }, padV = padV) }
            // 1.17 cuts: coverage and "Not in your library" live in Settings > Advanced (LibraryCoverageSettings).
        }
        // Owner, 2026-11-29: the JustWatch / TMDB credit is only in Settings > About (a household app).
        if (current == ServiceView.TOP10) TvText("Top 10 from Netflix's weekly list.", color = t.textMuted.copy(alpha = 0.8f), size = TvType.small, maxLines = 1)
    }
}

/** Titles the service streams that the library doesn't have. Titles only: nothing plays; OK shows "Also on". */
@Composable
fun MissingPanel(state: AppState, ui: ServiceUi) {
    val chip = ui.missingFor ?: return
    val t = theme
    val c = ui.result?.coverage?.get(chip) ?: return
    val label = Services.byId(chip)?.label ?: chip
    val first = remember { FocusRequester() }
    var picked by remember(chip) { mutableStateOf<Services.Missing?>(null) }
    BackHandler { if (picked != null) picked = null else ui.missingFor = null }
    LaunchedEffect(chip) { runCatching { first.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xB3000000))) {
        Column(Modifier.width(620.dp).fillMaxHeight().background(Color(0xFF101214)).trapFocus().padding(start = Dims.gutter, end = 20.dp, top = Dims.safeTop, bottom = Dims.safeTop)) {
            TitleText("Not in your library: $label", size = TvType.rowTitle)
            TvText(Services.coverageText(label, c), color = t.textMuted, size = TvType.small, maxLines = 2)
            Spacer(Modifier.height(8.dp))
            picked?.let { m ->
                AlsoOnLine(state, m.tv, m.tmdbId.toString(), m.title, Modifier.padding(bottom = 8.dp))
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
                items(c.missing.size) { i ->
                    val m = c.missing[i]
                    PillButton((if (m.tv) "Show  " else "Movie  ") + m.title + (m.year?.let { "  ($it)" } ?: ""), selected = picked == m,
                        onClick = { picked = m }, modifier = Modifier.fillMaxWidth().let { if (i == 0) it.focusRequester(first) else it })
                }
            }
        }
    }
}

/** Netflix-style big rank numeral beside a card in a Top 10 row. */
@Composable
fun RankedSlot(rank: Int?, content: @Composable () -> Unit) {
    if (rank == null) { content(); return }
    val t = theme
    Row(verticalAlignment = Alignment.Bottom) {
        Text(rank.toString(), color = Color.White.copy(alpha = 0.6f), fontSize = 112.sp, fontWeight = FontWeight.Black, fontFamily = t.font,
            style = androidx.compose.ui.text.TextStyle(drawStyle = androidx.compose.ui.graphics.drawscope.Stroke(width = 5f)),
            modifier = Modifier.padding(end = 2.dp))
        content()
    }
}

/** Settings: the Top 10 row on Home and each service's coverage. */
@Composable
fun StreamingSettings(state: AppState) {
    val ctx = LocalContext.current
    val t = theme
    var top10 by remember { mutableStateOf(ServicePrefs.top10Home(ctx)) }
    SectionTitle("Streaming services", Modifier.padding(start = Dims.gutter, top = 28.dp))
    Column(Modifier.padding(start = Dims.gutter, end = Dims.gutter)) {
        TvText("Movies and Shows have a chip per service: its originals, or everything it streams now, and how much of it your library has. Lists come from TMDB once a week (uses the TMDB key above).",
            color = t.textMuted, maxLines = 3, modifier = Modifier.padding(top = 6.dp))
        PillRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
            PillButton(if (top10) "✓ Top 10 on Netflix row on Home" else "Top 10 on Netflix row: off", selected = top10, onClick = {
                top10 = !top10; ServicePrefs.setTop10Home(ctx, top10)
            })
        }
    }
}

/** Settings > Advanced (1.17 cuts): each service's coverage of the library, and its "Not in your library" list. */
@Composable
fun LibraryCoverageSettings(state: AppState) {
    val t = theme
    val ui = remember { ServiceUi() }
    TvText("Library coverage", weight = t.titleWeight, modifier = Modifier.padding(start = Dims.gutter, top = 18.dp))
    Column(Modifier.padding(start = Dims.gutter, end = Dims.gutter)) {
        val result = rememberServiceResult(state, true)
        ui.result = result
        val cov = result?.coverage.orEmpty()
        if (cov.isEmpty()) TvText("How much of each service your library has shows here once TMDB's lists are in (uses the TMDB key).",
            color = t.textMuted, size = TvType.small, maxLines = 2, modifier = Modifier.padding(top = 6.dp))
        Services.ALL.forEach { s -> cov[s.id]?.let { c ->
            PillRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                TvText(Services.coverageText(s.label, c), color = t.textMuted, size = TvType.small, maxLines = 2)
                if (c.missing.isNotEmpty()) PillButton("Not in your library: ${s.label}", onClick = { ui.missingFor = s.id })
            }
        } }
    }
    MissingPanel(state, ui)
}
