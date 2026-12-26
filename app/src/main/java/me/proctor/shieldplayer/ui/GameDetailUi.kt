package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.tv.material3.Border
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.game.Clip
import me.proctor.shieldplayer.game.ClipKeys
import me.proctor.shieldplayer.game.DetailLeader
import me.proctor.shieldplayer.game.DetailSide
import me.proctor.shieldplayer.game.GameDetail
import me.proctor.shieldplayer.game.GameDetailParse
import me.proctor.shieldplayer.game.HighlightPlan
import me.proctor.shieldplayer.game.HighlightSearch
import me.proctor.shieldplayer.game.LiveLink
import me.proctor.shieldplayer.game.Loaded
import me.proctor.shieldplayer.game.ScheduleData

/** 1.41 size targets (docs/design/spec.md "1.41"), on the 960 x 540 dp canvas. */
internal object GameSizes {
    val logo = 56.dp
    val clipW = 250.dp
    val clipH = 96.dp
    val bigW = 760.dp
    val bigH = 96.dp
    val statLabelW = 190.dp
    val statValueW = 110.dp
    val lineCellW = 44.dp
}

/** The page's fetch: loading (done false), loaded, or failed with nothing kept (done, null). */
private data class DetailFetch(val done: Boolean, val value: Loaded<GameDetail>?)

/**
 * 1.41: one football game's page, opened with OK on a live or final game on the NFL (or college football) page. Top to
 * bottom: the score, the actions (Watch while it's on one of their channels; a finished game's one big highlight), the
 * live situation, the highlight clips, team stats beside each team's leaders, and the scoring by quarter. Every section
 * takes focus in turn (Up and Down), so the list scrolls with the remote; Back returns to the same game on the list.
 * A live game reads again on the sports minute (ESPN's summary, [ScheduleData.gameDetail]).
 */
@Composable
fun GameScreen(state: AppState, s: Screen.Game) {
    val t = theme
    val f = s.fixture
    val ctx = LocalContext.current
    // Review M1: the clips the player opened with, frozen (a refresh can add or drop clips), and which one plays.
    var playing by remember { mutableStateOf<Pair<List<Clip>, Int>?>(null) }
    BackHandler(enabled = playing == null) { state.screen = s.returnTo }
    LaunchedEffect(Unit) { state.liveKick(force = true) }
    val now = maxOf(rememberMinute(), state.liveBoard.atMs)
    val board = state.liveBoard.game(f)
    val live = SchedUi.live(state, f, now)
    val phase = live.phase
    val fetch by produceState(DetailFetch(false, null), f.key) {
        while (true) {
            val wantLive = value.value?.value?.live ?: (phase == LiveLink.Phase.LIVE)
            val v = withContext(Dispatchers.IO) { runCatching { ScheduleData.gameDetail(f, wantLive) }.getOrNull() }
            value = DetailFetch(true, v ?: value.value)
            val nowLive = value.value?.value?.live == true
            delay(if (nowLive) ScheduleData.LIVE_MS else if (v == null || v.failed) 3 * 60_000L else 10 * 60_000L)
        }
    }
    val d = fetch.value?.value
    val clips = d?.clips.orEmpty()
    val plan = HighlightPlan.plan(d, phase)
    val more = plan.more
    val firstAction = remember { FocusRequester() }
    val firstSection = remember { FocusRequester() }
    val list = rememberLazyListState()
    // Focus starts on the first action (or the first section when there's none), once the page has something to show.
    var placed by remember { mutableStateOf(false) }
    val hasAction = live.action == LiveLink.Action.TUNE || plan.big != HighlightPlan.Big.NONE
    var pageFocused by remember { mutableStateOf(false) }
    LaunchedEffect(fetch.done, hasAction) {
        if (placed || !fetch.done) return@LaunchedEffect
        // Until it really has focus (a request in the first frames can go through and still not take), up to 2 s.
        val until = System.currentTimeMillis() + 2_000
        while (!pageFocused && System.currentTimeMillis() < until) { runCatching { (if (hasAction) firstAction else firstSection).requestFocus() }; withFrameNanos { }; delay(16) }
        placed = pageFocused
    }
    // The clip player gives focus back to the clip that was playing (or the action row).
    var clipReturn by remember { mutableStateOf<String?>(null) }
    // Review M2, M3, L2: when the focused button or section goes away (Watch once the game ends, YouTube once clips
    // arrive, the situation once it's final), focus goes back to the first action or section instead of nowhere.
    LaunchedEffect(pageFocused, playing == null, placed) {
        if (pageFocused || playing != null || !placed) return@LaunchedEffect
        delay(400) // a clip card taking focus back after the player closes comes first
        val until = System.currentTimeMillis() + 1_500
        while (!pageFocused && System.currentTimeMillis() < until) {
            runCatching { firstAction.requestFocus() }.onFailure { runCatching { firstSection.requestFocus() } }
            withFrameNanos { }; delay(16)
        }
        clipReturn = null
    }
    Backdrop {
        Column(Modifier.fillMaxSize().padding(top = Dims.safeTop).onFocusChanged { pageFocused = it.hasFocus }) {
            Header(state, f, d, board, phase)
            // The actions stay put above the list (the score and Watch never scroll away).
            if (hasAction) Row(Modifier.fillMaxWidth().padding(horizontal = Dims.gutter, vertical = 6.dp).probe("game:actions"), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                var first = true
                fun mod(): Modifier = if (first) { first = false; Modifier.focusRequester(firstAction) } else Modifier
                val card = live.card
                if (live.action == LiveLink.Action.TUNE && card != null) PillButton("Watch on " + state.pickFeed(card).name, onClick = { state.tuneLive(card, f.title) }, primary = true, modifier = mod())
                // 1.41 (owner 12/20): one big highlight first. ESPN's recap plays here; without one, the NFL's full-game
                // video on YouTube. The short clips are under it ("More clips"). Live: the in-progress clips.
                when (plan.big) {
                    HighlightPlan.Big.RECAP -> plan.recap?.let { r ->
                        BigHighlight("Game highlights", r.headline, r.seconds?.let { clipTime(it * 1000L) } ?: "Play", mod()) { playing = listOf(r) + more to 0 }
                    }
                    HighlightPlan.Big.YOUTUBE -> BigHighlight("Full highlights on YouTube",
                        if (HighlightSearch.maybeNotPosted(f.startMs, now)) HighlightSearch.NOT_YET else HighlightSearch.where(s.league), "", mod()) {
                        val q = HighlightSearch.fullGame(f.away.short, f.home.short, s.league == me.proctor.shieldplayer.game.SportLeague.NFL, d?.season, d?.seasonType, d?.week)
                        if (!YoutubeSearch.open(ctx, q)) state.showToast("YouTube isn't on this TV")
                    }
                    HighlightPlan.Big.NONE -> Unit
                }
            }
        LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 4.dp, bottom = 60.dp)) {
            if (!fetch.done) item(key = "loading") { Quiet2("Loading the game…") }
            else if (d == null) item(key = "failed") {
                val msg = "Couldn't load this game's stats right now. It tries again in a few minutes."
                Section(msg, Modifier.focusRequester(firstSection)) { TvText(msg, color = theme.textMuted, maxLines = 3) }
            }
            if (d != null) {
                val dd = board?.takeIf { it.live }?.downDistance ?: d.downDistance
                val poss = board?.takeIf { it.live }?.possession ?: d.possession
                val lastPlay = board?.takeIf { it.live }?.lastPlay ?: d.lastPlay
                var firstUsed = false
                fun sectionMod(): Modifier = if (!firstUsed) { firstUsed = true; Modifier.focusRequester(firstSection) } else Modifier
                if (d.live && phase == LiveLink.Phase.LIVE && (dd != null || lastPlay != null)) {
                    val m = sectionMod()
                    item(key = "situation") {
                        Section("Situation: " + listOfNotNull(poss?.let { "$it ball" }, dd, lastPlay?.let { "last play, $it" }).joinToString(", "), m) {
                            Column {
                                TvText(listOfNotNull(poss?.let { "$it ball" }, dd).joinToString("  ·  ").ifEmpty { "Live" }, weight = t.titleWeight, color = t.accent)
                                lastPlay?.let { TvText(it, color = t.text, maxLines = 2, modifier = Modifier.padding(top = 2.dp)) }
                            }
                        }
                    }
                }
                if (more.isNotEmpty()) item(key = "clips") {
                    ClipsRow(plan.moreTitle, more, clipReturn, onReturned = { clipReturn = null }) { playing = more to it }
                }
                if (d.stats.isNotEmpty() || d.awayLeaders.isNotEmpty() || d.homeLeaders.isNotEmpty()) {
                    val m = sectionMod()
                    item(key = "stats") {
                        Section("Team stats and leaders", m) {
                            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                                if (d.stats.isNotEmpty()) StatsTable(d, Modifier.weight(1f))
                                if (d.awayLeaders.isNotEmpty() || d.homeLeaders.isNotEmpty()) LeadersTable(d, Modifier.weight(1f))
                            }
                        }
                    }
                }
                if (d.away.line.isNotEmpty() || d.scoring.isNotEmpty()) {
                    val m = sectionMod()
                    item(key = "line") { Section("Scoring by quarter", m) { LineScore(d) } }
                }
                GameDetailParse.byQuarter(d.scoring).forEach { (q, plays) ->
                    val m = sectionMod()
                    item(key = "q:$q") {
                        Section("$q: " + plays.joinToString("; ") { it.text }, m) {
                            Column {
                                TvText(q, color = t.accent, weight = t.titleWeight)
                                plays.forEach { p ->
                                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.Top) {
                                        TvText(listOfNotNull(p.team, p.clock).joinToString(" "), color = t.textMuted, modifier = Modifier.width(110.dp))
                                        TvText(p.text, modifier = Modifier.weight(1f), maxLines = 2)
                                        if (p.away != null && p.home != null) TvText("${p.away}-${p.home}", color = t.textMuted, modifier = Modifier.padding(start = 12.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        }
        Toast(state.toast)
        playing?.let { (list, i) ->
            ClipPlayer(list, i, onIndex = { playing = list to it }, onClose = { clipReturn = list.getOrNull(playing?.second ?: i)?.id; playing = null })
        }
    }
}

@Composable
private fun Quiet2(text: String) {
    Box(Modifier.fillMaxWidth().padding(horizontal = Dims.gutter, vertical = 18.dp)) { TvText(text, color = theme.textMuted, maxLines = 3) }
}

/** The score across the top: away at left, the status in the middle, home at right. Not focusable. */
@Composable
private fun Header(state: AppState, f: me.proctor.shieldplayer.game.Fixture, d: GameDetail?, board: me.proctor.shieldplayer.game.Game?, phase: LiveLink.Phase) {
    val t = theme
    // The minute's board is fresher than the summary for the score itself.
    val b = board?.takeIf { it.live || it.final }
    val awayScore = b?.away?.score ?: d?.away?.score
    val homeScore = b?.home?.score ?: d?.home?.score
    val final = phase == LiveLink.Phase.FINAL || d?.final == true
    val status = when {
        b != null && b.final -> GameDetailParse.status("post", b.detail, null, null)
        b != null && b.live -> GameDetailParse.status("in", b.detail, b.period, b.clock)
        d != null && (d.live || d.final) -> d.status
        phase == LiveLink.Phase.FINAL -> "Final"
        else -> "Live"
    }
    val aWin = final && (awayScore?.toIntOrNull() ?: -1) > (homeScore?.toIntOrNull() ?: Int.MAX_VALUE)
    val hWin = final && (homeScore?.toIntOrNull() ?: -1) > (awayScore?.toIntOrNull() ?: Int.MAX_VALUE)
    Row(Modifier.fillMaxWidth().padding(horizontal = Dims.gutter).padding(bottom = 8.dp).probe("game:header"), verticalAlignment = Alignment.CenterVertically) {
        TeamBlock(f.away.logo, f.away.abbr, f.away.short, d?.away?.record, Modifier.weight(1f), alignEnd = false)
        BigScore(awayScore, aWin, hWin, "game:score:away")
        Column(Modifier.width(200.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (phase == LiveLink.Phase.LIVE) LiveTag()
            TvText(status, weight = t.titleWeight, color = if (final) t.textMuted else t.text, modifier = Modifier.probe("game:status"))
            TvText(f.network ?: "", color = t.textMuted)
        }
        BigScore(homeScore, hWin, aWin, "game:score:home")
        TeamBlock(f.home.logo, f.home.abbr, f.home.short, d?.home?.record, Modifier.weight(1f), alignEnd = true)
    }
}

@Composable
private fun BigScore(v: String?, wins: Boolean, loses: Boolean, probe: String) {
    val t = theme
    Text(v ?: "", color = if (loses) t.textMuted else t.text, fontSize = TvType.hero, fontFamily = t.font,
        fontWeight = if (wins) FontWeight.ExtraBold else t.bodyWeight, textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.width(84.dp).probe(probe))
}

@Composable
private fun TeamBlock(logo: String?, abbr: String, name: String, record: String?, modifier: Modifier, alignEnd: Boolean) {
    val t = theme
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = if (alignEnd) Arrangement.End else Arrangement.Start) {
        if (!alignEnd) { TeamLogo(logo, abbr, GameSizes.logo); Spacer(Modifier.width(12.dp)) }
        Column(horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start) {
            TitleText(name, size = TvType.rowTitle)
            record?.let { TvText(it, color = t.textMuted) }
        }
        if (alignEnd) { Spacer(Modifier.width(12.dp)); TeamLogo(logo, abbr, GameSizes.logo) }
    }
}

/** A focusable section: the D-pad steps section to section and the list scrolls with it; focus shows as a ring. */
@Composable
private fun Section(label: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val t = theme
    val shape = RoundedCornerShape(12.dp)
    Surface(onClick = {}, modifier = modifier.fillMaxWidth().padding(horizontal = Dims.gutter, vertical = 6.dp).a11y(label, androidx.compose.ui.semantics.Role.Image).probeFocus("section:" + label.substringBefore(':').take(30)),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(containerColor = t.panel, contentColor = t.text, focusedContainerColor = t.panel, focusedContentColor = t.text),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        border = ClickableSurfaceDefaults.border(border = Border(BorderStroke(1.dp, t.panelBorder), shape = shape),
            focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape)),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp)),
    ) { Box(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) { content() } }
}

@Composable
private fun StatsTable(d: GameDetail, modifier: Modifier) {
    val t = theme
    Column(modifier.probe("game:stats")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TvText("Team stats", color = t.accent, weight = t.titleWeight, modifier = Modifier.weight(1f))
            TvText(d.away.abbr, color = t.textMuted, weight = t.titleWeight, modifier = Modifier.width(GameSizes.statValueW).padding(end = 6.dp))
            TvText(d.home.abbr, color = t.textMuted, weight = t.titleWeight)
        }
        d.stats.forEach { s ->
            Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                TvText(s.label, color = t.textMuted, modifier = Modifier.weight(1f))
                TvText(s.away, modifier = Modifier.width(GameSizes.statValueW).padding(end = 6.dp))
                TvText(s.home)
            }
        }
    }
}

@Composable
private fun LeadersTable(d: GameDetail, modifier: Modifier) {
    val t = theme
    Column(modifier.probe("game:leaders")) {
        TvText("Leaders", color = t.accent, weight = t.titleWeight)
        listOf(d.away to d.awayLeaders, d.home to d.homeLeaders).forEach { (side, ls) ->
            if (ls.isEmpty()) return@forEach
            ls.forEach { l: DetailLeader ->
                Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    TvText(side.abbr, color = t.textMuted, modifier = Modifier.width(58.dp))
                    TvText(l.name, weight = t.titleWeight, modifier = Modifier.width(158.dp).padding(end = 8.dp))
                    TvText(l.line, color = t.text, modifier = Modifier.weight(1f), maxLines = 2)
                }
            }
        }
    }
}

@Composable
private fun LineScore(d: GameDetail) {
    val t = theme
    val n = maxOf(d.away.line.size, d.home.line.size)
    val heads = GameDetailParse.lineHeads(n)
    Column(Modifier.probe("game:linescore")) {
        Row {
            TvText("Scoring by quarter", color = t.accent, weight = t.titleWeight, modifier = Modifier.width(260.dp))
            heads.forEach { h -> TvText(h, color = t.textMuted, modifier = Modifier.width(GameSizes.lineCellW)) }
        }
        listOf(d.away, d.home).forEach { side: DetailSide ->
            Row(Modifier.padding(top = 3.dp)) {
                TvText(side.name, weight = if (side.winner) FontWeight.Bold else t.bodyWeight, modifier = Modifier.width(260.dp))
                (0 until n).forEach { i -> TvText(side.line.getOrElse(i) { "-" }, modifier = Modifier.width(GameSizes.lineCellW)) }
                TvText(side.score ?: "-", weight = t.titleWeight, modifier = Modifier.width(GameSizes.lineCellW))
            }
        }
    }
}

/** The highlight clips: a titled row of cards, OK plays one in the app. */
@Composable
private fun ClipsRow(title: String, clips: List<Clip>, returnTo: String?, onReturned: () -> Unit, onPlay: (Int) -> Unit) {
    val t = theme
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp).probe("game:clips")) {
        TvText(title, color = t.accent, weight = t.titleWeight, modifier = Modifier.padding(start = Dims.gutter + 4.dp, bottom = 6.dp))
        val rowState = rememberLazyListState()
        LazyRow(state = rowState, contentPadding = PaddingValues(start = Dims.gutter, end = 120.dp, top = 6.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            itemsIndexed(clips, key = { _, c -> c.id }) { i, c ->
                val req = remember { FocusRequester() }
                var focused by remember { mutableStateOf(false) }
                if (returnTo == c.id) LaunchedEffect(Unit) {
                    rowState.scrollToItem(i)
                    for (n in 0 until 30) { runCatching { req.requestFocus() }; withFrameNanos { }; if (focused) break }
                    onReturned()
                }
                val shape = RoundedCornerShape(t.cardRadius)
                androidx.tv.material3.Card(onClick = { onPlay(i) },
                    modifier = Modifier.focusRequester(req).onFocusChanged { focused = it.hasFocus }
                        .a11y("Highlight: ${c.headline}" + (c.seconds?.let { ", ${clipTime(it * 1000L)}" } ?: ""))
                        .width(GameSizes.clipW).height(GameSizes.clipH).focusRing(focused, t.cardRadius, t.focusScale).probe("clip:$i").probeFocus("clip:$i"),
                    shape = CardDefaults.shape(shape),
                    colors = CardDefaults.colors(containerColor = t.tile, focusedContainerColor = t.tileFocused),
                    scale = CardDefaults.scale(focusedScale = t.focusScale),
                    border = CardDefaults.border(border = Border(BorderStroke(1.dp, t.panelBorder), shape = shape), focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape)),
                    glow = CardDefaults.glow(focusedGlow = Glow(t.glow, t.glowElevation)),
                ) {
                    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text(c.headline, color = t.text, fontSize = TvType.card, fontFamily = t.font, fontWeight = t.titleWeight, maxLines = 2,
                            overflow = TextOverflow.Ellipsis, lineHeight = TvType.card * 1.2f, modifier = Modifier.weight(1f))
                        TvText("\u25B6  " + (c.seconds?.let { clipTime(it * 1000L) } ?: "Play"), color = t.textMuted)
                    }
                }
            }
        }
    }
}

/** 1.41: the one big highlight tile (ESPN's recap, or the full game on YouTube): 760 x 96 dp, the first action. */
@Composable
private fun BigHighlight(title: String, line: String, length: String, modifier: Modifier, onClick: () -> Unit) {
    val t = theme
    val shape = RoundedCornerShape(t.cardRadius)
    var focused by remember { mutableStateOf(false) }
    androidx.tv.material3.Card(onClick = onClick,
        modifier = modifier.onFocusChanged { focused = it.hasFocus }.a11y(listOf(title, line, length).filter { it.isNotEmpty() }.joinToString(", ")).width(GameSizes.bigW).height(GameSizes.bigH)
            .focusRing(focused, t.cardRadius, t.focusScale).probe("game:big").probeFocus("game:big"),
        shape = CardDefaults.shape(shape),
        colors = CardDefaults.colors(containerColor = t.tile, focusedContainerColor = t.tileFocused),
        scale = CardDefaults.scale(focusedScale = t.focusScale),
        border = CardDefaults.border(border = Border(BorderStroke(1.dp, t.panelBorder), shape = shape), focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape)),
        glow = CardDefaults.glow(focusedGlow = Glow(t.glow, t.glowElevation)),
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(52.dp).clip(RoundedCornerShape(26.dp)).background(t.accent), contentAlignment = Alignment.Center) {
                Text("\u25B6", color = t.onAccent, fontSize = TvType.rowTitle, fontFamily = t.font)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                TvText(title, size = TvType.rowTitle, weight = t.titleWeight)
                TvText(line, color = t.textMuted, modifier = Modifier.probe("game:big:line"))
            }
            if (length.isNotEmpty()) { Spacer(Modifier.width(10.dp)); TvText(length, color = t.textMuted, weight = t.titleWeight) }
        }
    }
}

/** "0:23", "1:05:09". */
internal fun clipTime(ms: Long): String {
    val s = (ms.coerceAtLeast(0) / 1000)
    val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
    return if (h > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, sec) else String.format(java.util.Locale.US, "%d:%02d", m, sec)
}

/** Opens the YouTube TV app's search for the words, else any YouTube handler, else nothing (false). */
object YoutubeSearch {
    fun intents(q: String): List<android.content.Intent> = listOf(
        android.content.Intent(android.content.Intent.ACTION_SEARCH).setPackage(YoutubeIntent.TV_PACKAGE).putExtra("query", q),
        android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(HighlightSearch.webUrl(q))).setPackage(YoutubeIntent.TV_PACKAGE),
        android.content.Intent(android.content.Intent.ACTION_SEARCH).setPackage("com.google.android.youtube").putExtra("query", q),
        android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(HighlightSearch.webUrl(q))),
    ).onEach { it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }

    fun open(ctx: android.content.Context, q: String): Boolean = intents(q).any { i -> runCatching { ctx.startActivity(i) }.isSuccess }
}

/**
 * 1.41: the highlight player, full screen over the game page. ESPN's clip streams play in Cats Eye's own Media3 player:
 * nothing is downloaded or kept, and only ESPN's two clip hosts are opened ([GameDetailParse.clipUrl], checked for the
 * playlist and every segment). OK plays and pauses, Left and Right skip 10 s, Down is the next clip and Up the one
 * before, Back returns to the game page on the clip that was playing. At the end of a clip the next one starts; after
 * the last, the page comes back.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun ClipPlayer(clips: List<Clip>, index: Int, onIndex: (Int) -> Unit, onClose: () -> Unit) {
    val t = theme
    val ctx = LocalContext.current
    val clip = clips[index]
    val player = remember {
        // Review H2: every request and every redirect hop is checked against ESPN's two clip hosts (ClipDataSource).
        val pinned = me.proctor.shieldplayer.ClipDataSource.Factory()
        androidx.media3.exoplayer.ExoPlayer.Builder(ctx).setTrackSelector(me.proctor.shieldplayer.catsEyeTrackSelector(ctx))
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(ctx).setDataSourceFactory(pinned)).build()
            .apply {
                // ESPN's playlists mark their captions DEFAULT and AUTOSELECT; Cats Eye's default is subtitles off (office TV, 12/20).
                trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, true).build()
                setAudioAttributes(androidx.media3.common.AudioAttributes.Builder().setUsage(androidx.media3.common.C.USAGE_MEDIA).setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            }
    }
    DisposableEffect(Unit) { onDispose { player.release() } }
    var failed by remember(index) { mutableStateOf(false) }
    var buffering by remember(index) { mutableStateOf(true) }
    var paused by remember { mutableStateOf(false) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var shownAt by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var ended by remember(index) { mutableIntStateOf(0) }
    LaunchedEffect(index) {
        failed = false; buffering = true; pos = 0; dur = 0
        paused = false // 1.48: a clip somebody goes to plays, whatever the last one was doing
        val url = clip.url
        if (url == null || !GameDetailParse.clipUrl(url)) { failed = true; return@LaunchedEffect }
        player.setMediaItem(androidx.media3.common.MediaItem.fromUri(url))
        player.prepare(); player.playWhenReady = true
        shownAt = System.currentTimeMillis()
    }
    // Review H1: one listener per clip, so it writes this clip's state (failed, buffering, ended), not the first one's.
    DisposableEffect(player, index) {
        val l = object : androidx.media3.common.Player.Listener {
            override fun onPlaybackStateChanged(st: Int) {
                buffering = st == androidx.media3.common.Player.STATE_BUFFERING
                if (st == androidx.media3.common.Player.STATE_ENDED) ended++
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) { failed = true; buffering = false }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }
    LaunchedEffect(ended) { if (ended > 0) { if (index + 1 < clips.size) onIndex(index + 1) else onClose() } }
    // Paused when the app leaves the screen.
    val started = rememberStarted()
    LaunchedEffect(started) { if (!started) { player.playWhenReady = false; paused = true } }
    LaunchedEffect(index) { while (true) { pos = player.currentPosition; dur = player.duration.takeIf { it > 0 } ?: ((clip.seconds ?: 0) * 1000L); delay(400) } }
    KeepScreenOn(clip.id) { listOf(ScreenAwake.of(player, stopped = failed, ended = player.playbackState == androidx.media3.common.Player.STATE_ENDED && index + 1 >= clips.size)) }
    if (UiProbe.on) androidx.compose.runtime.SideEffect { UiProbe.values["clip"] = "$index paused=$paused" }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { for (i in 0 until 20) { if (runCatching { focus.requestFocus() }.isSuccess) break; withFrameNanos { } } }
    BackHandler { onClose() }
    val now = rememberTick(500)
    val controls = paused || failed || buffering || now - shownAt < 4_000
    Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(focus).focusable().probe("clipplayer")
        .a11y("Highlight ${index + 1} of ${clips.size}: ${clip.headline}", androidx.compose.ui.semantics.Role.Image)
        .onPreviewKeyEvent { ev ->
            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent ev.key != Key.Back
            val name = when (ev.key) {
                Key.Back -> return@onPreviewKeyEvent false // BackHandler
                Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> "Center"
                Key.MediaPlayPause -> "PlayPause"; Key.MediaPlay -> "Play"; Key.MediaPause -> "Pause"
                Key.DirectionLeft -> "Left"; Key.MediaRewind -> "Rewind"
                Key.DirectionRight -> "Right"; Key.MediaFastForward -> "FastForward"
                Key.DirectionDown -> "Down"; Key.MediaNext -> "Next"
                Key.DirectionUp -> "Up"; Key.MediaPrevious -> "Previous"
                else -> "Other"
            }
            shownAt = System.currentTimeMillis()
            when (ClipKeys.action(name)) {
                ClipKeys.Action.TOGGLE -> { paused = !paused; player.playWhenReady = !paused }
                ClipKeys.Action.BACK_10 -> player.seekTo((player.currentPosition - ClipKeys.SEEK_MS).coerceAtLeast(0))
                ClipKeys.Action.AHEAD_10 -> player.seekTo((player.currentPosition + ClipKeys.SEEK_MS).coerceAtMost(maxOf(0, player.duration - 500)))
                ClipKeys.Action.NEXT -> if (index + 1 < clips.size) onIndex(index + 1)
                ClipKeys.Action.PREVIOUS -> if (index > 0) onIndex(index - 1) else player.seekTo(0)
                ClipKeys.Action.CLOSE -> onClose()
                else -> Unit
            }
            true
        }) {
        AndroidView(factory = { c -> androidx.media3.ui.PlayerView(c).apply { useController = false; isFocusable = false; setShowBuffering(androidx.media3.ui.PlayerView.SHOW_BUFFERING_NEVER); this.player = player } },
            update = { it.player = player }, modifier = Modifier.fillMaxSize())
        if (failed) Box(Modifier.align(Alignment.Center).clip(RoundedCornerShape(12.dp)).background(Color(0xCC000000)).padding(horizontal = 24.dp, vertical = 14.dp)) {
            TvText(if (index + 1 < clips.size) "This clip can't play right now. Down for the next one." else "This clip can't play right now.", color = Color.White, maxLines = 2)
        }
        if (controls) {
            Column(Modifier.fillMaxWidth().align(Alignment.TopStart).background(Color(0x99000000)).padding(horizontal = Dims.gutter, vertical = 18.dp)) {
                TvText("Highlight ${index + 1} of ${clips.size}", color = Color(0xFFCCCCCC))
                TvText(clip.headline, size = TvType.rowTitle, color = Color.White, weight = t.titleWeight, maxLines = 2)
            }
            Column(Modifier.fillMaxWidth().align(Alignment.BottomStart).background(Color(0x99000000)).padding(horizontal = Dims.gutter, vertical = 16.dp).probe("clipbar")) {
                Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x55FFFFFF))) {
                    val frac = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
                    Box(Modifier.fillMaxHeight().fillMaxWidth(frac).background(t.accent))
                }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    TvText(clipTime(pos), color = Color.White)
                    Spacer(Modifier.weight(1f))
                    TvText(if (buffering && !failed) "Loading…" else if (paused) "Paused  ·  OK plays" else "OK pauses  ·  \u25C0 \u25B6 10 s  ·  \u25BC next", color = Color(0xFFCCCCCC))
                    Spacer(Modifier.weight(1f))
                    TvText("-" + clipTime((dur - pos).coerceAtLeast(0)), color = Color.White)
                }
            }
        }
    }
}

/** The wall clock every [ms]. */
@Composable
private fun rememberTick(ms: Long): Long {
    val v by produceState(System.currentTimeMillis()) { while (true) { delay(ms); value = System.currentTimeMillis() } }
    return v
}
