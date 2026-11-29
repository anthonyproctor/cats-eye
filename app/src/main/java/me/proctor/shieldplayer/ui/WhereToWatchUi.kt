package me.proctor.shieldplayer.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.LaunchEnv
import me.proctor.shieldplayer.StreamingApp
import me.proctor.shieldplayer.StreamingApps
import me.proctor.shieldplayer.WatchData
import me.proctor.shieldplayer.WatchLaunch
import me.proctor.shieldplayer.WatchPolicy
import me.proctor.shieldplayer.WatchResults
import me.proctor.shieldplayer.WatchSearchRunner
import me.proctor.shieldplayer.WatchSections
import me.proctor.shieldplayer.WatchService
import me.proctor.shieldplayer.WatchTitle
import me.proctor.shieldplayer.WhereToWatch

/** JustWatch supplies TMDB's watch-provider data, and TMDB's terms ask apps to credit it wherever it shows. */
const val JUSTWATCH_NOTICE = "Where-to-watch data from JustWatch, via TMDB."

/** Android's side of [LaunchEnv]: explicit packages, resolve before start, NEW_TASK only, no grants, no results. */
class AndroidLaunchEnv(private val ctx: Context) : LaunchEnv {
    private val pm get() = ctx.packageManager
    private fun view(url: String, pkg: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    private fun home(pkg: String) = (pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg))?.setPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    @Suppress("DEPRECATION")
    override fun resolveView(url: String, pkg: String): String? = pm.resolveActivity(view(url, pkg), 0)?.activityInfo?.packageName
    @Suppress("DEPRECATION")
    override fun resolveHome(pkg: String): String? = home(pkg)?.let { pm.resolveActivity(it, 0)?.activityInfo?.packageName }
    override fun startView(url: String, pkg: String) = ctx.startActivity(view(url, pkg))
    override fun startHome(pkg: String) { ctx.startActivity(home(pkg) ?: return) }
}

/** The current profile's "Open other apps" setting. */
fun watchAllowed(ctx: Context, state: AppState): Boolean =
    WatchPolicy.allowed(WatchPolicy.stored(ctx, state.profile?.id), state.profile?.pin?.isNotEmpty() == true)

/** The first package of [app] that this TV can open (resolve-checked). Kept in memory only, worked out fresh. */
private fun openable(env: LaunchEnv, app: StreamingApp): String? = app.packages.firstOrNull { WatchLaunch.canOpen(env, app, it) }

/** What the chooser shows: open one of the installed apps, or get one that isn't. */
@Stable
class WatchUi { var pick by mutableStateOf<WatchTitle?>(null) }

/**
 * Looks up [query] on TMDB 700 ms after the last key: up to 8 titles, then each title's providers one call at a time,
 * all inside a 10 s deadline. A new key cancels the lookup in flight. Nothing at all when [allowed] is false.
 */
@Composable
fun rememberWhereToWatch(query: String, allowed: Boolean): WatchResults? {
    val ctx = LocalContext.current.applicationContext
    var res by remember { mutableStateOf<WatchResults?>(null) }
    val scope = rememberCoroutineScope()
    val runner = remember {
        WatchSearchRunner(scope) { q ->
            val env = AndroidLaunchEnv(ctx)
            val found = withTimeoutOrNull(10_000) {
                withContext(Dispatchers.IO) {
                    val hits = WhereToWatch.search(ctx, q)
                    val avail = hits.orEmpty().map { h -> ensureActive(); WhereToWatch.providers(ctx, h.tmdbId, h.tv) }
                    WatchSections.build(q, true, hits, avail) { openable(env, it) }
                }
            } ?: WatchResults(q, emptyList(), emptyList(), failed = true)
            res = found
        }
    }
    LaunchedEffect(query, allowed) {
        val q = query.trim()
        if (!allowed || q.length < 2) { res = null; runner.submit(""); return@LaunchedEffect }
        if (!WhereToWatch.hasKey(ctx)) { res = WatchResults(q, emptyList(), emptyList(), noKey = true); return@LaunchedEffect }
        if (res?.query != q) res = null
        runner.submit(q)
    }
    return res?.takeIf { allowed && it.query == query.trim() }
}

/** The "On your apps" and dimmed "Elsewhere" sections, as items after search's "In Cats Eye" rows. */
fun LazyListScope.whereToWatchItems(results: WatchResults?, ui: WatchUi, open: (WatchTitle) -> Unit) {
    if (results == null || results.empty) return
    when {
        results.noKey -> item(key = "watch:nokey") {
            TvText("Add a TMDB key in Settings to see which of your apps have this.", color = theme.textMuted, size = TvType.small,
                modifier = Modifier.padding(start = Dims.gutter, top = 18.dp))
        }
        results.failed && results.onApps.isEmpty() && results.elsewhere.isEmpty() -> item(key = "watch:failed") {
            TvText("Couldn't check where to watch.", color = theme.textMuted, size = TvType.small, modifier = Modifier.padding(start = Dims.gutter, top = 18.dp))
        }
        else -> {
            if (results.onApps.isNotEmpty()) item(key = "watch:apps") { WatchRow("On your apps", results.onApps, dim = false) { w -> if (w.installed.size == 1) open(w) else ui.pick = w } }
            if (results.elsewhere.isNotEmpty()) item(key = "watch:else") { WatchRow("Elsewhere", results.elsewhere, dim = true) { ui.pick = it } }
            item(key = "watch:credit") { WatchCredit(Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 4.dp)) }
        }
    }
}

/** OK on a single-app "On your apps" card: opens it. */
fun openFirst(ctx: Context, state: AppState, w: WatchTitle) {
    val s = w.installed.firstOrNull() ?: return
    if (!WatchLaunch.open(AndroidLaunchEnv(ctx), watchAllowed(ctx, state), s.app!!, s.pkg!!, w.hit.title)) state.showToast("Couldn't open ${s.name}.")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WatchRow(title: String, titles: List<WatchTitle>, dim: Boolean, onClick: (WatchTitle) -> Unit) {
    val t = theme
    Column(Modifier.padding(bottom = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = Dims.gutter, end = Dims.gutter, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            SectionTitle(title, Modifier.graphicsLayer { alpha = if (dim) 0.6f else 1f })
            if (dim) TvText("   Not on this TV. OK to get the app.", color = t.textMuted, size = TvType.small, maxLines = 1)
        }
        CompositionLocalProvider(LocalBringIntoViewSpec provides rememberPivotSpec(Dims.gutter)) {
            LazyRow(
                contentPadding = PaddingValues(start = Dims.gutter, end = 160.dp, top = 14.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(Dims.gap),
            ) {
                items(titles, key = { "${if (it.hit.tv) "t" else "m"}${it.hit.tmdbId}" }) { w ->
                    var focused by remember { mutableStateOf(false) }
                    val names = (if (dim) w.services.filter { it.app != null } else w.installed).joinToString(", ") { it.name }
                    // Dimmed until focused: focus must always be plain to see.
                    PosterCard(
                        title = w.hit.title + (w.hit.year?.let { " ($it)" } ?: ""),
                        image = WatchData.posterUrl(w.hit.poster),
                        badge = if (dim) "Get: $names" else names,
                        progress = null,
                        onClick = { onClick(w) },
                        onLongClick = { onClick(w) },
                        modifier = Modifier.onFocusChanged { focused = it.isFocused }.graphicsLayer { alpha = if (dim && !focused) 0.45f else 1f },
                        kind = if (w.hit.tv) "Show" else "Movie",
                    )
                }
            }
        }
    }
}

/** The JustWatch credit with TMDB's logo; shown wherever where-to-watch data is. */
@Composable
fun WatchCredit(modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(me.proctor.shieldplayer.R.drawable.tmdb_logo), "TMDB",
            modifier = Modifier.width(92.dp).height(12.dp))
        Spacer(Modifier.width(12.dp))
        TvText(JUSTWATCH_NOTICE, color = theme.textMuted, size = TvType.small)
    }
}

/** Open one of several installed apps, or get one that isn't installed. Back closes it. */
@Composable
fun WatchChooser(state: AppState, ui: WatchUi) {
    val w = ui.pick ?: return
    val ctx = LocalContext.current
    val env = remember { AndroidLaunchEnv(ctx) }
    val fire = remember { TrailerLauncher.isFireTv(ctx) }
    val first = remember { FocusRequester() }
    BackHandler { ui.pick = null }
    LaunchedEffect(w) { runCatching { first.requestFocus() } }
    val t = theme
    Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.widthIn(max = 640.dp)) {
            Column(Modifier.padding(28.dp)) {
                TitleText(w.hit.title)
                Spacer(Modifier.height(16.dp))
                val installed = w.installed
                val gettable = remember(w) { w.services.filter { it.pkg == null && it.app != null && WatchLaunch.canGet(env, it.app, fire) } }
                var firstUsed = false
                fun mod(): Modifier = if (!firstUsed) { firstUsed = true; Modifier.focusRequester(first) } else Modifier
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    installed.forEach { s ->
                        PillButton("Open in ${s.name}", primary = true, modifier = mod(), onClick = {
                            ui.pick = null
                            if (!WatchLaunch.open(env, watchAllowed(ctx, state), s.app!!, s.pkg!!, w.hit.title)) state.showToast("Couldn't open ${s.name}.")
                        })
                    }
                    gettable.forEach { s ->
                        PillButton("Get the app: ${s.name}", modifier = mod(), onClick = {
                            ui.pick = null
                            if (!WatchLaunch.getApp(env, watchAllowed(ctx, state), s.app!!, fire)) state.showToast("Couldn't open the app store.")
                        })
                    }
                    PillButton("Cancel", modifier = mod(), onClick = { ui.pick = null })
                }
                val others = w.services.filter { it.app == null || (it.pkg == null && it !in gettable) }.map { it.name }
                if (others.isNotEmpty()) TvText("Also on: " + others.joinToString(", "), color = t.textMuted, size = TvType.small, maxLines = 2, modifier = Modifier.padding(top = 12.dp))
                Spacer(Modifier.height(12.dp))
                WatchCredit()
            }
        }
    }
}

/**
 * The detail page's "Also on ..." line: installed apps as buttons that open the title there, then the rest by name,
 * dimmed. Hidden with "Open other apps" off, with no TMDB key, no match, or nothing streaming in the region.
 */
@Composable
fun AlsoOnLine(state: AppState, tv: Boolean, tmdbId: String?, title: String, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val allowed = remember(state.profile) { watchAllowed(ctx, state) }
    var services by remember(tmdbId, tv) { mutableStateOf<List<WatchService>>(emptyList()) }
    LaunchedEffect(tmdbId, tv, allowed) {
        val id = tmdbId?.takeIf { WatchData.validId(it) && allowed } ?: run { services = emptyList(); return@LaunchedEffect }
        val app = ctx.applicationContext
        services = withTimeoutOrNull(8_000) {
            withContext(Dispatchers.IO) {
                val env = AndroidLaunchEnv(app)
                WhereToWatch.providers(app, id, tv)?.let { a -> WatchSections.resolve(a) { openable(env, it) } }
            }
        }.orEmpty()
    }
    if (services.isEmpty() || !allowed) return
    val t = theme
    Column(modifier) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            TvText("Also on", color = t.textMuted)
            services.filter { it.pkg != null }.forEach { s ->
                PillButton(s.name, onClick = {
                    if (!WatchLaunch.open(AndroidLaunchEnv(ctx), watchAllowed(ctx, state), s.app!!, s.pkg!!, title)) state.showToast("Couldn't open ${s.name}.")
                })
            }
            val rest = services.filter { it.pkg == null }.map { it.name }
            if (rest.isNotEmpty()) TvText((if (services.any { it.pkg != null }) "·  " else "") + rest.joinToString(", "), color = t.textMuted.copy(alpha = 0.7f))
        }
        TvText(JUSTWATCH_NOTICE, color = t.textMuted.copy(alpha = 0.8f), size = TvType.small, modifier = Modifier.padding(top = 4.dp))
    }
}

/**
 * Settings: the region where-to-watch looks in, and this profile's "Open other apps" (off by default for a profile
 * with a PIN, on otherwise).
 */
@Composable
fun WhereToWatchSettings(state: AppState) {
    val ctx = LocalContext.current
    val t = theme
    var region by remember { mutableStateOf(WhereToWatch.region(ctx)) }
    var allowed by remember(state.profile) { mutableStateOf(watchAllowed(ctx, state)) }
    SectionTitle("Where to watch", Modifier.padding(start = Dims.gutter, top = 28.dp))
    Column(Modifier.padding(start = Dims.gutter, end = Dims.gutter)) {
        TvText("Search and title pages say which of the streaming apps on this TV have a title. The apps come from what's installed; there's no list to keep, and it never leaves this TV. Uses the TMDB key above.",
            color = t.textMuted, maxLines = 3, modifier = Modifier.padding(top = 6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
            PillButton(if (allowed) "✓ Open other apps" else "Open other apps: off", selected = allowed, onClick = {
                allowed = !allowed; WatchPolicy.set(ctx, state.profile?.id, allowed)
            })
            PillButton("Region: $region", onClick = {
                val all = WatchData.REGIONS
                region = all[(all.indexOf(region) + 1).mod(all.size)]
                WhereToWatch.setRegion(ctx, region)
            })
        }
        TvText("Open other apps is for ${state.profile?.name ?: "this profile"}. Region: OK for the next one.", color = t.textMuted, size = TvType.small, modifier = Modifier.padding(top = 6.dp))
        WatchCredit(Modifier.padding(top = 8.dp))
    }
}
