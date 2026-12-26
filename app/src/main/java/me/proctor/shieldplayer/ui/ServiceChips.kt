package me.proctor.shieldplayer.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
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
 * 1.16: streaming services on Movies and Shows (1.20: one "On Netflix", "On Hulu" ... row per service, replacing
 * 1.16's chips), coverage and a "Not in your library" list; and Home's "Top 10 on Netflix this week" row. Data: [Services], [NetflixTop10], [ServiceSync].
 */
object ServicePrefs {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("services", Context.MODE_PRIVATE)
    /** Home's Top 10 on Netflix row: on by default. */
    fun top10Home(ctx: Context) = sp(ctx).getBoolean("top10_home", true)
    fun setTop10Home(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("top10_home", on).apply(); homeTick++ }
    /** 1.22 item 4: the "On Netflix", "On Hulu" ... rows on Movies and Shows: on by default; off leaves the tabs' own rows. */
    fun serviceRows(ctx: Context) = sp(ctx).getBoolean("service_rows", true)
    fun setServiceRows(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("service_rows", on).apply(); homeTick++ }
    /** Bumped when the Home toggle changes, so Home re-reads it. */
    var homeTick by androidx.compose.runtime.mutableIntStateOf(0); private set
}

class ServiceUi {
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
    val v = ServiceSync.top10Version
    // Review 1.22.2 B-S2: the kept match shows on the first frame (no row popping in under the others); it's worked
    // out again only when the Top 10 list or the profile-visible catalog changed (final-1.16.1 H1), off the main thread.
    val r by produceState(state.top10Kept() ?: emptyList(), v, state.rowsVersion, active) {
        if (!active) return@produceState
        value = state.buildTop10()
    }
    return r
}

/** Pure: Home with the Top 10 row placed after Continue Watching (or second). Hidden under [NetflixTop10.MIN_SHOWN]. */
fun withTop10Row(rows: List<BrowseRow>, top10: List<Pair<Tile, Int>>): List<BrowseRow> {
    if (top10.size < NetflixTop10.MIN_SHOWN) return rows
    val row = BrowseRow(TOP10_ROW, "Top 10 on Netflix this week", top10.map { it.first }, RowStyle.POSTER)
    val at = rows.indexOfFirst { it.id == AppState.CONTINUE }.let { if (it >= 0) it + 1 else minOf(1, rows.size) }
    return rows.take(at) + row + rows.drop(at)
}

/**
 * 1.20 (owner on 1.19: the chips "are not great looking - remove them ... or find a better way to present those
 * minimally"): Movies and Shows get one row per service instead of a chip bar, Netflix-style: "On Netflix",
 * "On Hulu" ..., each with the titles in this tab that the service has (its originals and everything it streams
 * now), only for services with at least one, most matches first, placed after the first [SERVICE_ROWS_AT] rows.
 * Pure (NetflixTop10Test).
 */
const val SERVICE_ROWS_AT = 3
const val SERVICE_ROW_MAX = 40
fun withServiceRows(rows: List<BrowseRow>, result: Services.Result?, tv: Boolean, at: Int = SERVICE_ROWS_AT): List<BrowseRow> {
    if (result == null || rows.isEmpty()) return rows
    val p = if (tv) "s:" else "m:"
    val svc = Services.ALL.mapNotNull { s ->
        val keys = (result.keys(s.id, Services.Mode.ORIGINALS) + result.keys(s.id, Services.Mode.ON_NOW)).filterTo(HashSet()) { it.startsWith(p) }
        if (keys.isEmpty()) return@mapNotNull null
        val seen = HashSet<String>()
        var style: RowStyle? = null
        val tiles = ArrayList<Tile>()
        for (r in rows) for (tl in r.tiles) if (tl.key in keys && seen.add(tl.key)) { if (style == null) style = r.style; if (tiles.size < SERVICE_ROW_MAX) tiles += tl }
        if (tiles.isEmpty()) null else BrowseRow("svc:${s.id}", "On ${s.label}", tiles, style ?: RowStyle.POSTER) to seen.size
    }.sortedByDescending { it.second }.map { it.first }
    if (svc.isEmpty()) return rows
    val i = at.coerceIn(0, rows.size)
    return rows.take(i) + svc + rows.drop(i)
}

/**
 * Review 1.20 B B2: while a new build of the service rows runs (every rows rebuild: a sync, a guide refresh, My List)
 * and on return to the tab, the last built service rows stay in place, each keeping only the titles still in [rows]
 * (empty ones drop), so the list never shrinks under focus and a focus restore into "On Netflix" finds its row. Pure.
 */
fun spliceServiceRows(rows: List<BrowseRow>, last: List<BrowseRow>, at: Int = SERVICE_ROWS_AT): List<BrowseRow> {
    if (last.isEmpty() || rows.isEmpty()) return rows
    val present = rows.flatMapTo(HashSet()) { r -> r.tiles.map { it.key } }
    val kept = last.mapNotNull { r -> r.tiles.filter { it.key in present }.takeIf { it.isNotEmpty() }?.let { r.copy(tiles = it) } }
    if (kept.isEmpty()) return rows
    val i = at.coerceIn(0, rows.size)
    return rows.take(i) + kept + rows.drop(i)
}

/** The rows a browse screen shows: Home with the Top 10 row, Movies and Shows with the service rows (1.20). */
@Composable
fun rememberServiceRows(state: AppState, tab: Tab, rows: List<BrowseRow>, ui: ServiceUi): Pair<List<BrowseRow>, Map<String, Int>> {
    val ctx = LocalContext.current
    val svcRowsOn = remember(ServicePrefs.homeTick) { ServicePrefs.serviceRows(ctx) }
    val svcTab = (tab == Tab.MOVIES || tab == Tab.SHOWS) && svcRowsOn
    val top10On = remember(tab, ServicePrefs.homeTick) { ServicePrefs.top10Home(ctx) }
    LaunchedEffect(tab, state.profile) {
        if (svcTab) ServiceSync.kick(ctx)
        me.proctor.shieldplayer.Imdb.kick(ctx, idle = { state.screen is me.proctor.shieldplayer.Screen.Browse })
        if (tab == Tab.HOME && top10On) ServiceSync.kickTop10(ctx, idle = { state.screen is me.proctor.shieldplayer.Screen.Browse })
    }
    val result = rememberServiceResult(state, svcTab)
    val top10 = rememberTop10(state, tab == Tab.HOME && top10On)
    ui.result = result; ui.top10 = top10
    val ranks = remember(top10) { top10.associate { it.first.key to it.second } }
    // Review 1.20 R2: the service rows walk every tile of every row, so they're built off the main thread; until they
    // arrive (and when there are none) the tab shows its rows as they are. They go after row 3, so the rows at open don't move.
    val svc by produceState<Pair<List<BrowseRow>, List<BrowseRow>>?>(null, rows, result, svcTab) {
        value = if (!svcTab || result == null) null else rows to withContext(Dispatchers.Default) { withServiceRows(rows, result, tv = tab == Tab.SHOWS) }
    }
    val out = remember(rows, svc, top10, top10On) {
        when {
            tab == Tab.HOME && top10On -> withTop10Row(rows, top10)
            // A build from this very list, else the last build spliced into it (review B B2), never a list that shrinks.
            svcTab -> svc?.takeIf { it.first === rows }?.second?.also { built -> state.browseUi(tab).serviceRows = built.filter { it.id.startsWith("svc:") } }
                ?: spliceServiceRows(rows, state.browseUi(tab).serviceRows)
            else -> rows
        }
    }
    return out to ranks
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
    // 1.48: over the whole screen in a window of its own (inside Settings' scrolling options the list had no height at all).
    androidx.compose.ui.window.Popup(onDismissRequest = { if (picked != null) picked = null else ui.missingFor = null },
        properties = androidx.compose.ui.window.PopupProperties(focusable = true)) {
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
                        onClick = { picked = m }, modifier = Modifier.fillMaxWidth().let { if (i == 0) it.focusRequester(first).probe("missing_first") else it })
                }
            }
        }
    }
    }
}

/**
 * The rank on a card in a Top 10 row. 1.20 minimal pass: a small "#3" badge on the poster's top right corner instead
 * of 1.16's 112 sp outline numeral beside it, so the row fits as many posters as any other row.
 */
@Composable
fun RankedSlot(rank: Int?, start: Boolean = false, content: @Composable () -> Unit) {
    if (rank == null) { content(); return }
    val t = theme
    Box {
        content()
        // Review 1.22.2 A-S4: on a landscape card the rank sits top left (as Prime Video), clear of NEW and the check.
        Text("#$rank", color = t.onAccent, fontSize = TvType.floor, fontWeight = FontWeight.Black, fontFamily = t.font, maxLines = 1,
            modifier = Modifier.align(if (start) Alignment.TopStart else Alignment.TopEnd).padding(6.dp).then(Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(5.dp)))
                .background(t.accent).padding(horizontal = 7.dp, vertical = 1.dp))
    }
}

/** Settings: the Top 10 row on Home and each service's coverage. */
@Composable
fun StreamingSettings(state: AppState) {
    val ctx = LocalContext.current
    val t = theme
    var top10 by remember { mutableStateOf(ServicePrefs.top10Home(ctx)) }
    var svcRows by remember { mutableStateOf(ServicePrefs.serviceRows(ctx)) }
    SectionTitle("Streaming services", Modifier.padding(start = Dims.gutter, top = 28.dp))
    Column(Modifier.padding(start = Dims.gutter, end = Dims.gutter)) {
        TvText("Movies and Shows have a row per service (On Netflix, On Hulu ...): its originals and everything it streams now that your library has. Lists come from TMDB once a week (uses the TMDB key above).",
            color = t.textMuted, maxLines = 3, modifier = Modifier.padding(top = 6.dp))
        PillRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
            PillButton(if (top10) "✓ Top 10 on Netflix row on Home (this TV)" else "Top 10 on Netflix row (this TV): off", selected = top10, onClick = {
                top10 = !top10; ServicePrefs.setTop10Home(ctx, top10)
            })
            // 1.22 item 4: the per-service rows can be turned off (they come back as they were when turned on).
            PillButton(if (svcRows) "✓ Service rows on Movies and Shows (this TV)" else "Service rows (On Netflix ...) on this TV: off", selected = svcRows, onClick = {
                svcRows = !svcRows; ServicePrefs.setServiceRows(ctx, svcRows)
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
