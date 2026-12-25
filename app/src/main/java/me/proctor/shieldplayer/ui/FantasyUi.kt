package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.ImgSpec
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.game.FGame
import me.proctor.shieldplayer.game.FMatchup
import me.proctor.shieldplayer.game.FStanding
import me.proctor.shieldplayer.game.FRow
import me.proctor.shieldplayer.game.FSlot
import me.proctor.shieldplayer.game.FTeam
import me.proctor.shieldplayer.game.FantasyLeague
import me.proctor.shieldplayer.game.FantasyView
import me.proctor.shieldplayer.game.LiveLink
import me.proctor.shieldplayer.game.SchedTime
import me.proctor.shieldplayer.game.SportLeague
import me.proctor.shieldplayer.guide.ImageRules
import me.proctor.shieldplayer.rememberImageResult
import java.time.ZoneId
import kotlinx.coroutines.launch

/** 1.34 size targets (docs/design/spec.md "1.34"), on the 960 x 540 dp canvas. */
internal object FantasySizes {
    val header = 44.dp
    val band = 88.dp
    val bandCenter = 150.dp  // 1.40: "CONSOLATION" and "QUARTERFINAL" fit (was 120)
    val row = 56.dp
    val cell = 400.dp
    val chip = 80.dp
    val face = 44.dp
    val faceGap = 10.dp
    val benchDivider = 28.dp
    val hint = 24.dp         // 1.40.1: "Around the league: N games below" under the band
    val standRow = 34.dp
    val standHead = 26.dp
    val playoffSeeds = 6
    /** Review D1: the fade at the bottom of the lineup. */
    val scrim = 40.dp
    /** 1.40: one Around the league game. */
    val aroundRow = 64.dp
    val aroundHead = 40.dp
}

/** The phase of a fantasy player's NFL game this minute: ESPN's minute copy when Live has it, else the clock. */
private fun phaseOf(state: AppState, now: Long): (FGame) -> LiveLink.Phase = { g -> val f = g.fixture(); LiveLink.phase(f, now, state.liveBoard.game(f)) }

private fun updatedLine(l: FantasyLeague, atMs: Long, h24: Boolean): String {
    val at = SchedTime.clock(l.asOfMs ?: atMs, ZoneId.systemDefault(), h24)
    // Review D3: the time stays muted; the one accent sentence under the header says what's wrong.
    return if (l.dim) "Last updated $at" else "Updated $at"
}

// ---------------------------------------------------------------- the tile

/** The Fantasy tile, first in Live's Leagues row: their team, then the score (LIVE while a starter's game is on). */
@Composable
internal fun FantasyTile(state: AppState, hold: AppState.FantasyHold, modifier: Modifier, onFocused: () -> Unit) {
    val t = theme
    val shape = RoundedCornerShape(t.cardRadius)
    var focused by remember { mutableStateOf(false) }
    val now = maxOf(rememberMinute(), state.liveBoard.atMs)
    val l = hold.league
    val tile = FantasyView.tile(l, phaseOf(state, now))
    val h24 = android.text.format.DateFormat.is24HourFormat(LocalContext.current)
    val panel = FantasyView.panel(l, SchedTime.clock(l.asOfMs ?: hold.atMs, ZoneId.systemDefault(), h24))
    LaunchedEffect(focused, panel) {
        if (focused) { onFocused(); SchedUi.info = SchedInfo(panel.first, panel.second, panel.third, lineAccent = l.auth) }
    }
    Column(Modifier.width(UP_CARD_W)) {
        Card(onClick = { state.openFantasy() },
            modifier = modifier.onFocusChanged { focused = it.hasFocus }.a11y("Fantasy, ${tile.title}, ${tile.line}" + if (tile.live) ", live" else "")
                .width(UP_CARD_W).height(t.cardHeight).focusRing(focused, t.cardRadius, t.focusScale).probeFull("fantasy:tile"),
            shape = CardDefaults.shape(shape),
            colors = CardDefaults.colors(containerColor = t.tile, focusedContainerColor = t.tileFocused),
            scale = CardDefaults.scale(focusedScale = t.focusScale),
            border = CardDefaults.border(border = Border(BorderStroke(1.dp, t.panelBorder), shape = shape), focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape)),
            glow = CardDefaults.glow(focusedGlow = Glow(t.glow, t.glowElevation)),
        ) {
            Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp).alpha(if (tile.dim && !focused) 0.6f else 1f), verticalArrangement = Arrangement.Center) {
                // Review D8: a small accent kicker where a league tile has its logo.
                Text("FANTASY", color = t.accent, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 1, lineHeight = 18.sp,
                    modifier = Modifier.probe("fantasy:tile:kicker"))
                Spacer(Modifier.height(2.dp))
                Text(tile.title, color = t.text, fontSize = TvType.body, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.probe("fantasy:tile:title"))
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (tile.live) { LiveTag(); Spacer(Modifier.width(8.dp)) }
                    Text(tile.line, color = if (tile.dim) t.textMuted else t.text, fontSize = TvType.body, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.probe("fantasy:tile:line"))
                }
            }
        }
        // Review D8: no caption under the tile (the league tiles have none in season); the same height keeps the row even.
        Spacer(Modifier.height(if (focused) 14.dp else 10.dp))
        Text("", fontSize = TvType.card, maxLines = 1)
    }
}

// ---------------------------------------------------------------- the page

private enum class FSection(val label: String) { MATCHUP("Matchup"), STANDINGS("Standings") }

/**
 * The Fantasy page: Matchup (score band and both lineups) and Standings. Pills switch with Left and Right; Down goes
 * in. Back returns to Live with focus on the Fantasy tile. Polls the hub every 30 s while open.
 */
@Composable
fun FantasyScreen(state: AppState, s: Screen.Fantasy) {
    val t = theme
    val ctx = LocalContext.current
    val h24 = android.text.format.DateFormat.is24HourFormat(ctx)
    BackHandler { state.screen = s.returnTo }
    // 1.40: the season's end has its own final card on Matchup (champion, their place, final standings), so the page
    // always opens on Matchup (review D6's Standings start is retired).
    var section by remember { mutableStateOf(FSection.MATCHUP) }
    val pills = remember { FSection.entries.associateWith { FocusRequester() } }
    // 1.40: another matchup open from Around the league (its home team's id); Back returns to their own, on that row.
    var viewing by remember { mutableStateOf<Int?>(null) }
    var aroundReturn by remember { mutableStateOf<Int?>(null) }
    val otherList = rememberLazyListState()
    BackHandler(enabled = viewing != null) { aroundReturn = viewing; viewing = null }
    LaunchedEffect(viewing) {
        if (viewing != null) { otherList.scrollToItem(0); repeat(3) { withFrameNanos { } }; runCatching { pills.getValue(FSection.MATCHUP).requestFocus() } }
    }
    LaunchedEffect(Unit) {
        // Review N4: back from the player, the cell that was pressed takes focus (LineupRow); else, or if it's gone, the pill.
        if (state.fantasyReturn != null) { repeat(45) { withFrameNanos { } }; if (state.fantasyReturn == null) return@LaunchedEffect; state.fantasyReturn = null }
        for (i in 0 until 20) { if (runCatching { pills.getValue(section).requestFocus() }.isSuccess) break; withFrameNanos { } }
    }
    // Game states come from the sports minute tick (wanted while this page is open); ask for this minute's at once.
    LaunchedEffect(Unit) { state.liveKick(force = true) }
    // Every 30 s while open, with the hub's backoff while it's down (review N2).
    LaunchedEffect(Unit) { while (true) { state.fantasyTick(); kotlinx.coroutines.delay(30_000L) } }
    val hold = state.fantasy
    fun step(d: Int) {
        section = FSection.entries[(section.ordinal + d).coerceIn(0, FSection.entries.size - 1)]
        runCatching { pills.getValue(section).requestFocus() }
    }
    Backdrop {
        Column(Modifier.fillMaxSize().padding(top = Dims.safeTop)) {
            Row(Modifier.fillMaxWidth().height(FantasySizes.header).padding(horizontal = Dims.gutter).probe("fantasy:header"), verticalAlignment = Alignment.CenterVertically) {
                TitleText("Fantasy")
                Spacer(Modifier.width(28.dp))
                Row(Modifier.focusProperties { onEnter = { pills.getValue(section).requestFocus() } }.focusGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FSection.entries.forEach { sec ->
                        PillButton(sec.label, onClick = { section = sec }, selected = sec == section,
                            modifier = Modifier.focusRequester(pills.getValue(sec)).onFocusChanged { if (it.isFocused) section = sec }.probe("fantasy:pill:${sec.name}"))
                    }
                }
                Spacer(Modifier.weight(1f))
                hold?.let { TvText(updatedLine(it.league, it.atMs, h24), color = t.textMuted) }
            }
            if (hold == null) {
                TvText("Fantasy isn't available on this TV right now. It shows when your hub has this week's scores.", color = t.textMuted, maxLines = 3,
                    modifier = Modifier.padding(horizontal = Dims.gutter, vertical = 24.dp))
                return@Column
            }
            val l = hold.league
            val banner = FantasyView.banner(l)
            banner?.let { TvText(it, color = t.accent, weight = t.titleWeight, modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter).probe("fantasy:banner")) }
            // Review D3: with the one-line banner the gaps shrink so six lineup rows still fit.
            Box(Modifier.fillMaxSize().padding(top = if (banner != null) 6.dp else 14.dp).alpha(if (l.dim) 0.6f else 1f)) {
                val other = viewing?.let { id -> l.around?.matchups?.firstOrNull { it.home.id == id } }
                when (section) {
                    FSection.MATCHUP -> when {
                        other != null -> MatchupView(state, FantasyView.asLeague(l, other), pills.getValue(FSection.MATCHUP), h24, list = otherList, other = true)
                        FantasyView.season(l) == FantasyView.Season.DONE -> FinalView(l, onSide = { step(it) })
                        FantasyView.season(l) == FantasyView.Season.OFF -> OffView(l, h24)
                        else -> MatchupView(state, l, pills.getValue(FSection.MATCHUP), h24, aroundReturn = aroundReturn,
                            onReturned = { aroundReturn = null }, onOpen = { viewing = it.home.id })
                    }
                    FSection.STANDINGS -> StandingsTable(l, onSide = { step(it) })
                }
            }
        }
        // "Reminder set", "Not on your channels": OK's answers show on this page.
        Toast(state.toast)
    }
}

@Composable
private fun MatchupView(state: AppState, l: FantasyLeague, pill: FocusRequester, h24: Boolean,
                        list: androidx.compose.foundation.lazy.LazyListState = state.fantasyList, other: Boolean = false,
                        aroundReturn: Int? = null, onReturned: () -> Unit = {}, onOpen: ((FMatchup) -> Unit)? = null) {
    val t = theme
    val ctx = LocalContext.current
    val now = maxOf(rememberMinute(), state.liveBoard.atMs)
    val phase = phaseOf(state, now)
    val zone = ZoneId.systemDefault()
    val me = l.me
    if (me == null) {
        Column(Modifier.fillMaxSize().padding(horizontal = Dims.gutter)) {
            TvText(when { l.auth -> "No scores yet. The hub needs a fresh ESPN login."; l.off -> "Season over."; FantasyView.eliminated(l) -> "Eliminated. No game this week."
                l.weekKind == "none" -> "No game this week."; else -> "No scores yet this week." }, color = t.textMuted,
                modifier = Modifier.padding(vertical = 24.dp))
            // 1.40: the rest of the league still plays.
            if (onOpen != null) LazyColumn(state = list, contentPadding = PaddingValues(bottom = 40.dp), modifier = Modifier.probe("fantasy:table")) {
                aroundItems(l, aroundReturn, onReturned, onOpen)
            }
        }
        return
    }
    var closed by remember { mutableStateOf(0) } // 1.42: the pregame choice closed; the rows look at fantasyReturn again
    fun ok(s: FSlot) {
        val g = l.gameFor(s) ?: return
        val f = g.fixture()
        val live = SchedUi.live(state, f, now)
        when (live.action) {
            LiveLink.Action.TUNE -> {
                state.fantasyReturn = (if (l.lineup.any { it.playerId == s.playerId }) "me:" else "opp:") + s.playerId
                state.tuneFantasy(live.card!!, FantasyView.tuneList(l, phase) { LiveLink.cardFor(it.fixture(), state.liveBoard.cards) }, g.title)
            }
            // Review N8: their team's key when it's one of their teams (as the league page does), else the league's.
            LiveLink.Action.REMIND -> {
                val remind = { SchedUi.remind(ctx, SportLeague.NFL, f, SchedUi.teamKeys(state, SportLeague.NFL)) }
                val cell = { state.fantasyReturn = (if (l.lineup.any { it.playerId == s.playerId }) "me:" else "opp:") + s.playerId }
                if (SchedUi.asks(live, f.startMs, f.timeKnown, now)) state.askPregame(g.title, f.startMs, f, f.network, null, { ReminderUi.hasGame(ctx, "game:" + f.key) }, remind, going = cell) { cell(); closed++ }
                else state.showToast(remind())
            }
            LiveLink.Action.NOT_ON_CHANNELS -> state.showToast("Not on your channels")
            LiveLink.Action.NOTHING -> Unit
        }
    }
    // 1.40.1 (owner 12/20, a bye: "didn't see other matchups"): with no opponent, Around the league leads the list;
    // with one, a muted line under the band says the list is below and OK or Down on it goes there.
    val aroundTop = onOpen != null && FantasyView.aroundFirst(l)
    val hint = if (onOpen != null) FantasyView.aroundHint(l) else null
    val rows = remember(l) { FantasyView.rows(l) }
    val firstAround = remember { FocusRequester() }
    val firstCell = remember { FocusRequester() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    fun toAround() {
        val at = rows.size + (if (rows.any { it.bench }) 1 else 0) // the "around:head" item, under their lineup
        scope.launch { list.scrollToItem(at); repeat(3) { withFrameNanos { } }; runCatching { firstAround.requestFocus() } }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = Dims.gutter)) {
        if (other) TvText("Around the league · Back for your matchup", size = TvType.meta, color = t.textMuted, modifier = Modifier.padding(bottom = 6.dp).probe("fantasy:other"))
        ScoreBand(l, me, (l.asOfMs ?: state.fantasy?.atMs)?.let { SchedTime.clock(it, zone, h24) }, other)
        if (hint != null) AroundHint(hint, firstCell, ::toAround) else Spacer(Modifier.height(if (l.dim) 8.dp else 12.dp))
        // Review D1: the list fades out over its last 40 dp, so a row cut by the screen edge reads as "more below".
        Box(Modifier.fillMaxSize()) {
        LazyColumn(state = list, contentPadding = PaddingValues(bottom = 40.dp), modifier = Modifier.probe("fantasy:table")) {
            if (aroundTop) {
                aroundItems(l, aroundReturn, onReturned, onOpen!!, firstAround, top = true)
                item(key = "yourteam") {
                    Box(Modifier.fillMaxWidth().padding(top = 18.dp).height(FantasySizes.benchDivider).probe("fantasy:yourteam"), contentAlignment = Alignment.CenterStart) {
                        Text(FantasyView.yourTeamHeader(l).uppercase(), color = t.textMuted, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, modifier = Modifier.padding(start = 14.dp))
                    }
                }
            }
            var benchShown = false
            rows.forEachIndexed { i, r ->
                if (r.bench && !benchShown) {
                    benchShown = true
                    item(key = "bench") {
                        Box(Modifier.fillMaxWidth().height(FantasySizes.benchDivider), contentAlignment = Alignment.CenterStart) {
                            Text("BENCH", color = t.textMuted, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, modifier = Modifier.padding(start = 14.dp))
                        }
                    }
                }
                item(key = "r:$i:${r.mine?.playerId}:${r.theirs?.playerId}") { LineupRow(state, l, r, i, pill, phase, now, zone, h24, ::ok, first = if (i == 0) firstCell else null, closed = closed) }
            }
            if (onOpen != null && !aroundTop) aroundItems(l, aroundReturn, onReturned, onOpen, firstAround)
        }
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(FantasySizes.scrim).probe("fantasy:scrim")
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, t.backgroundSolid))))
        }
    }
}

/**
 * 1.40.1: "Around the league: 5 games below" under the band. OK or Down on it goes to the first game. Down from the
 * pills still lands on their first player (spec 1.34 Keys): entering it moving down passes straight on to [firstCell];
 * Up from their first row reaches it.
 */
@Composable
private fun AroundHint(text: String, firstCell: FocusRequester, onGo: () -> Unit) {
    val t = theme
    val shape = RoundedCornerShape(8.dp)
    Box(Modifier.padding(top = 2.dp, bottom = 2.dp).focusProperties {
        onEnter = {
            if (requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Down && runCatching { firstCell.requestFocus() }.getOrDefault(false)) cancelFocusChange()
        }
    }.focusGroup()) {
        Surface(onClick = onGo,
            modifier = Modifier.height(FantasySizes.hint).onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionDown) { onGo(); true } else false
            }.a11y(text).probe("fantasy:around:hint").probeFocus("fantasy:around:hint"),
            shape = ClickableSurfaceDefaults.shape(shape),
            colors = ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, contentColor = t.textMuted, focusedContainerColor = t.tileFocused, focusedContentColor = t.text),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
            border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape)),
            glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp)),
        ) {
            Box(Modifier.fillMaxHeight().padding(horizontal = 14.dp), contentAlignment = Alignment.CenterStart) {
                Text(text, fontSize = 16.sp, fontFamily = t.font, maxLines = 1)
            }
        }
    }
}

@Composable
private fun ScoreBand(l: FantasyLeague, me: FTeam, scoresFrom: String? = null, other: Boolean = false) {
    val t = theme
    Row(Modifier.fillMaxWidth().height(FantasySizes.band).probe("fantasy:band").clip(RoundedCornerShape(12.dp)).background(t.panel).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (l.bye || l.opp == null) {
            Column(Modifier.weight(1f)) {
                Text(me.name, color = t.accent, fontSize = 22.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TvText(listOfNotNull(me.record, me.seed?.let { "Seed $it" }).joinToString(" · "), size = TvType.meta, color = t.textMuted)
            }
            Column(Modifier.weight(1.4f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(when { l.off -> "Season over"; l.bye -> "Bye this week"; FantasyView.eliminated(l) -> "Eliminated"; else -> "No game this week" }, color = t.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 1)
                (when { l.off -> FantasyView.finished(l) ?: "See Standings"; l.bye -> l.nextRound?.let { "Next: $it" }; else -> l.round })?.let { TvText(it, color = t.textMuted) }
            }
            Spacer(Modifier.weight(1f))
            return@Row
        }
        val opp = l.opp
        val lead = (me.score ?: 0.0).compareTo(opp.score ?: 0.0)
        // Review D4: their score is always full strength; only a trailing opponent dims.
        BandHalf(me, mine = true, trailing = other && lead < 0, modifier = Modifier.weight(1f), ours = !other)
        Column(Modifier.width(FantasySizes.bandCenter), horizontalAlignment = Alignment.CenterHorizontally) {
            // Re-review N7: stale or auth, the band says when the fantasy scores are from (the win chance is as old).
            if (l.dim) {
                Text("Scores from", color = t.textMuted, fontSize = 16.sp, fontFamily = t.font, maxLines = 1)
                TvText(scoresFrom ?: "-", weight = t.titleWeight, modifier = Modifier.probe("fantasy:scores-from"))
            } else Text(((if (!other && FantasyView.eliminated(l)) "Out · " else "") + (l.round ?: "Week ${l.week ?: ""}")).uppercase(), color = t.textMuted, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 1)
            if (!l.dim) me.winProb?.let { p ->
                TvText("$p% win", weight = t.titleWeight)
                Box(Modifier.width(88.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(t.textMuted.copy(alpha = 0.35f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(p / 100f).background(t.accent))
                }
            }
        }
        BandHalf(opp, mine = false, trailing = lead > 0, modifier = Modifier.weight(1f))
    }
}

/** One side of the band: name and record at the outer edge, score and projection at the inner edge (by the center). */
@Composable
private fun BandHalf(team: FTeam, mine: Boolean, trailing: Boolean, modifier: Modifier, ours: Boolean = mine) {
    val t = theme
    val scoreColor = if (trailing) t.text.copy(alpha = 0.8f) else t.text
    @Composable fun names(m: Modifier) = Column(m, horizontalAlignment = if (mine) Alignment.Start else Alignment.End) {
        Text(team.name, color = if (mine && ours) t.accent else t.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis)
        TvText(listOfNotNull(team.record, team.seed?.let { "Seed $it" }).joinToString(" · "), size = TvType.meta, color = t.textMuted)
    }
    @Composable fun score() = Column(horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
        Text(FantasyView.pts(team.score), color = scoreColor, fontSize = 40.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 1, lineHeight = 44.sp,
            modifier = Modifier.probe(if (mine) "fantasy:score:me" else "fantasy:score:opp"))
        TvText("proj ${FantasyView.pts(team.projected)}", size = TvType.meta, color = t.textMuted)
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (mine) { names(Modifier.weight(1f)); Spacer(Modifier.width(12.dp)); score() }
        else { score(); Spacer(Modifier.width(12.dp)); names(Modifier.weight(1f)) }
    }
}

@Composable
private fun LineupRow(state: AppState, l: FantasyLeague, r: FRow, index: Int, pill: FocusRequester, phase: (FGame) -> LiveLink.Phase,
                      now: Long, zone: ZoneId, h24: Boolean, ok: (FSlot) -> Unit, first: FocusRequester? = null, closed: Int = 0) {
    val t = theme
    val mineReq = remember { FocusRequester() }
    val theirsReq = remember { FocusRequester() }
    // Review N4: back from the player, the cell OK was pressed on takes focus again.
    val back = remember(closed) { state.fantasyReturn }.takeIf { it == state.fantasyReturn }
    val req = when (back) { "me:${r.mine?.playerId}" -> mineReq; "opp:${r.theirs?.playerId}" -> theirsReq; else -> null }
    var got by remember { mutableStateOf(false) }
    if (req != null) LaunchedEffect(back, closed) {
        got = false
        // Until it really has focus (a request in the first frames can go through and still not take).
        for (i in 0 until 30) { runCatching { req.requestFocus() }; withFrameNanos { }; if (got) break }
        state.fantasyReturn = null
    }
    Row(Modifier.fillMaxWidth().height(FantasySizes.row).probe("fantasy:row:$index"), verticalAlignment = Alignment.CenterVertically) {
        PlayerCell(state, l, r.mine, mine = true, phase, now, zone, h24, ok,
            Modifier.onFocusChanged { if (it.isFocused && req === mineReq) got = true }.focusRequester(mineReq)
                .then(if (first != null) Modifier.focusRequester(first) else Modifier).focusProperties {
                left = pill
                right = if (r.theirs != null) theirsReq else FocusRequester.Cancel
            })
        Box(Modifier.width(FantasySizes.chip).probe("fantasy:chip:$index"), contentAlignment = Alignment.Center) {
            Box(Modifier.clip(RoundedCornerShape(8.dp)).background(t.textMuted.copy(alpha = 0.22f)).padding(horizontal = 8.dp, vertical = 2.dp)) {
                Text(r.chip, color = t.text, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 1)
            }
        }
        PlayerCell(state, l, r.theirs, mine = false, phase, now, zone, h24, ok,
            Modifier.onFocusChanged { if (it.isFocused && req === theirsReq) got = true }.focusRequester(theirsReq).focusProperties {
                right = FocusRequester.Cancel
                left = if (r.mine != null) mineReq else pill
            })
    }
}

/** One player: face at the outer edge, name and their game in the middle, points at the inner edge (by the slot chip). */
@Composable
private fun PlayerCell(state: AppState, l: FantasyLeague, s: FSlot?, mine: Boolean, phase: (FGame) -> LiveLink.Phase,
                       now: Long, zone: ZoneId, h24: Boolean, ok: (FSlot) -> Unit, modifier: Modifier) {
    val t = theme
    if (s == null) { Spacer(Modifier.width(FantasySizes.cell)); return }
    val g = l.gameFor(s)
    val ph = g?.let(phase)
    val board = g?.let { state.liveBoard.game(it.fixture()) }
    val stateText = FantasyView.gameState(s, g, ph, board, now, zone, h24)
    val live = ph == LiveLink.Phase.LIVE
    // Review D2: stale or auth: no LIVE tag, the game in the past tense.
    val meta = FantasyView.meta(s, stateText, live, frozen = l.dim)
    val showLive = live && !l.dim
    val pointsText = FantasyView.points(s, ph)
    val tag = FantasyView.injuryTag(s)
    val shape = RoundedCornerShape(10.dp)
    val align = if (mine) Alignment.Start else Alignment.End
    Surface(onClick = { ok(s) },
        modifier = modifier.width(FantasySizes.cell).fillMaxHeight().padding(vertical = 2.dp)
            .a11y("${s.name}, ${s.position} ${s.proTeam}, " + (if (l.bye) "" else "$pointsText points, ") + meta + (tag?.let { ", injury $it" } ?: ""))
            .probe("fantasy:cell:${if (mine) "me" else "opp"}:${s.playerId}").probeFocus("fantasy:cell:${if (mine) "me" else "opp"}:${s.playerId}"),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, contentColor = t.text, focusedContainerColor = t.tileFocused, focusedContentColor = t.text),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape)),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp)),
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            @Composable fun points() = Column(horizontalAlignment = if (mine) Alignment.End else Alignment.Start, modifier = Modifier.width(76.dp)) {
                Text(pointsText, color = t.text, fontSize = 24.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 1, lineHeight = 28.sp)
                Text("proj ${FantasyView.pts(s.projected)}", color = t.textMuted, fontSize = 16.sp, fontFamily = t.font, maxLines = 1, lineHeight = 20.sp)
            }
            @Composable fun middle(m: Modifier) = Column(m, horizontalAlignment = align) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!mine && tag != null) { InjuryPill(tag); Spacer(Modifier.width(6.dp)) }
                    Text(s.name, color = t.text.copy(alpha = if (s.out) 0.6f else 1f), fontSize = TvType.body, fontFamily = t.font, fontWeight = t.titleWeight,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, lineHeight = 24.sp, modifier = Modifier.weight(1f, fill = false).probe("fantasy:name:${s.playerId}"))
                    if (mine && tag != null) { Spacer(Modifier.width(6.dp)); InjuryPill(tag) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (showLive) { SmallLive(); Spacer(Modifier.width(6.dp)) }
                    Text(meta, color = t.textMuted, fontSize = TvType.meta, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis, lineHeight = 22.sp,
                        textAlign = if (mine) TextAlign.Start else TextAlign.End)
                }
            }
            if (l.bye) {
                // Review D7: a bye has no points to show: no column of "proj -".
                PlayerFace(s); Spacer(Modifier.width(FantasySizes.faceGap)); middle(Modifier.weight(1f))
            } else if (mine) {
                PlayerFace(s); Spacer(Modifier.width(FantasySizes.faceGap)); middle(Modifier.weight(1f)); Spacer(Modifier.width(8.dp)); points()
            } else {
                points(); Spacer(Modifier.width(8.dp)); middle(Modifier.weight(1f)); Spacer(Modifier.width(FantasySizes.faceGap)); PlayerFace(s)
            }
        }
    }
}

@Composable
private fun InjuryPill(tag: String) {
    Box(Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xFFE5202E)).padding(horizontal = 5.dp)) {
        Text(tag, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = theme.font, maxLines = 1, lineHeight = 20.sp)
    }
}

/** The LIVE tag at the meta line's size. */
@Composable
private fun SmallLive() {
    Box(Modifier.clip(RoundedCornerShape(5.dp)).background(Color(0xFFE5202E)).padding(horizontal = 5.dp)) {
        Text("LIVE", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = theme.font, maxLines = 1, lineHeight = 20.sp)
    }
}

/**
 * 1.32's circle, at 44 dp: the headshot (a defense: the team logo), then the team logo, then initials; an empty disc
 * while loading; Light mode shows initials and loads nothing. Same order ([faceShow]) and checks as the Leaders page.
 */
@Composable
private fun PlayerFace(s: FSlot) {
    val t = theme
    val light = LocalAppLight.current
    val face = rememberImageResult(if (light || s.dst) null else ImageRules.strict(FantasyView.face(s)), ImgSpec.LOGO)
    val logoUrl = FantasyView.teamLogo(s.proTeam)
    val logo = rememberImageResult(if (!light && face.gone) ImageRules.strict(logoUrl) else null, ImgSpec.LOGO)
    val show = faceShow(light, face.image != null, face.gone, logo.image != null, logo.gone)
    val disc = t.textMuted.copy(alpha = if (show == FaceShow.LOGO) 0.35f else 0.18f)
    key(s.playerId) {
        Box(Modifier.size(FantasySizes.face).clip(CircleShape).background(disc).probe("fantasy:face:${s.playerId}"), contentAlignment = Alignment.Center) {
            when (show) {
                FaceShow.FACE -> Image(face.image!!, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                FaceShow.LOGO -> Image(logo.image!!, null, Modifier.fillMaxSize().padding(5.dp), contentScale = ContentScale.Fit)
                FaceShow.LOADING -> Unit
                FaceShow.INITIALS -> Text(if (s.dst) s.proTeam else initials(s.name), color = t.textMuted, fontSize = 16.sp, fontFamily = t.font, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
    }
}

// ---------------------------------------------------------------- standings

@Composable
private fun StandingsTable(l: FantasyLeague, onSide: (Int) -> Unit, pad: Boolean = true, place: ((FStanding, Int) -> String)? = null) {
    val t = theme
    if (l.standings.isEmpty()) {
        TvText("No standings yet.", color = t.textMuted, modifier = Modifier.padding(horizontal = Dims.gutter, vertical = 24.dp)); return
    }
    val myId = l.me?.id
    @Composable fun androidx.compose.foundation.layout.RowScope.cells(seed: String, name: String, clinch: String, rec: String, pf: String, pa: String, streak: String, color: Color, weight: FontWeight, size: TextUnit) {
        Text(seed, color = t.textMuted, fontSize = size, fontFamily = t.font, maxLines = 1, modifier = Modifier.width(if (place != null) 56.dp else 40.dp))  // 1.40: "12th"
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(name, color = color, fontSize = size, fontFamily = t.font, fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            if (clinch.isNotEmpty()) Text("  $clinch", color = t.accent, fontSize = 16.sp, fontFamily = t.font, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        listOf(rec to 90.dp, pf to 90.dp, pa to 90.dp, streak to 60.dp).forEach { (v, w) ->
            Text(v, color = color, fontSize = size, fontFamily = t.font, fontWeight = weight, textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.width(w))
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = if (pad) Dims.gutter else 0.dp)) {
        Row(Modifier.fillMaxWidth().height(FantasySizes.standHead).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            cells("#", "Team", "", "W-L-T", "PF", "PA", "STRK", t.textMuted, t.bodyWeight, 16.sp)
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 16.dp), modifier = Modifier.onPreviewKeyEvent { ev ->
            if (ev.type != KeyEventType.KeyDown) false
            else when (ev.key) { Key.DirectionLeft -> { onSide(-1); true }; Key.DirectionRight -> { onSide(1); true }; else -> false }
        }) {
            itemsIndexed(l.standings, key = { _, r -> r.id }) { i, r ->
                val mine = r.id == myId
                val shape = RoundedCornerShape(8.dp)
                Column {
                    Surface(onClick = {}, modifier = Modifier.fillMaxWidth().height(FantasySizes.standRow).probe("fantasy:stand:$i")
                        .a11y("${r.seed ?: i + 1}, ${r.name}, ${r.record}, points for ${FantasyView.pts(r.pf)}, against ${FantasyView.pts(r.pa)}" + (if (r.streak.isNotEmpty()) ", streak ${r.streak}" else "")),
                        shape = ClickableSurfaceDefaults.shape(shape),
                        colors = ClickableSurfaceDefaults.colors(containerColor = if (mine) t.accent.copy(alpha = 0.22f) else Color.Transparent, contentColor = t.text,
                            focusedContainerColor = t.tileFocused, focusedContentColor = t.text),
                        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
                        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape)),
                        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp)),
                    ) {
                        Row(Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            cells(place?.invoke(r, i) ?: (r.seed ?: (i + 1)).toString(), r.name, r.clinch, r.record, FantasyView.pts(r.pf), FantasyView.pts(r.pa), r.streak,
                                t.text, if (mine) FontWeight.Bold else t.bodyWeight, TvType.body)
                        }
                    }
                    if (place == null && i == FantasySizes.playoffSeeds - 1 && l.standings.size > FantasySizes.playoffSeeds)
                        Box(Modifier.fillMaxWidth().height(1.dp).background(t.textMuted.copy(alpha = 0.5f)))
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 1.40: around the league, the season's end

/** Around the league under their lineup: a header, a quiet note when the scores can't be shown, then one row a game. */
private fun androidx.compose.foundation.lazy.LazyListScope.aroundItems(l: FantasyLeague, aroundReturn: Int?, onReturned: () -> Unit, onOpen: (FMatchup) -> Unit,
                                                                       first: FocusRequester? = null, top: Boolean = false) {
    val ms = FantasyView.aroundList(l)
    val note = FantasyView.aroundNote(l)
    item(key = "around:head") {
        val t = theme
        Column(Modifier.fillMaxWidth().padding(top = if (top) 0.dp else 18.dp).probe("fantasy:around:head")) {
            Text("AROUND THE LEAGUE", color = t.textMuted, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, modifier = Modifier.padding(start = 14.dp))
            note?.let { TvText(it, color = t.textMuted, modifier = Modifier.padding(start = 14.dp, top = 4.dp).probe("fantasy:around:note")) }
        }
    }
    if (ms.isEmpty() || (note != null && note.startsWith("League scores unavailable"))) return
    val dim = note != null
    ms.forEachIndexed { i, m ->
        item(key = "around:${m.home.id}:${m.away.id}") { AroundRow(m, i, dim, aroundReturn == m.home.id, onReturned, onOpen, if (i == 0) first else null) }
    }
}

@Composable
private fun AroundRow(m: FMatchup, index: Int, dim: Boolean, focusMe: Boolean, onReturned: () -> Unit, onOpen: (FMatchup) -> Unit, first: FocusRequester? = null) {
    val t = theme
    val req = remember { FocusRequester() }
    var got by remember { mutableStateOf(false) }
    // 1.40.1: until it really has focus, as LineupRow does (review N4): the pill held focus while the other game was
    // open, and one request in the first frames could go through and not take, leaving focus on the pill.
    if (focusMe) LaunchedEffect(Unit) {
        for (i in 0 until 30) { withFrameNanos { }; if (got) break; runCatching { req.requestFocus() } }
        onReturned()
    }
    val shape = RoundedCornerShape(10.dp)
    val line = FantasyView.aroundLine(m)
    fun won(home: Boolean) = m.winner == (if (home) "home" else "away")
    Surface(onClick = { onOpen(m) },
        modifier = Modifier.fillMaxWidth().height(FantasySizes.aroundRow).padding(vertical = 2.dp).onFocusChanged { got = it.isFocused }.focusRequester(req)
            .then(if (first != null) Modifier.focusRequester(first) else Modifier).alpha(if (dim) 0.6f else 1f)
            .a11y("${m.home.name} ${FantasyView.pts(m.home.score)}, ${m.away.name} ${FantasyView.pts(m.away.score)}, $line")
            .probe("fantasy:around:$index").probeFocus("fantasy:around:$index"),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(containerColor = t.panel.copy(alpha = 0.5f), contentColor = t.text, focusedContainerColor = t.tileFocused, focusedContentColor = t.text),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape)),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp)),
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                Text(m.home.name, color = t.text, fontSize = TvType.body, fontFamily = t.font, fontWeight = if (won(true)) FontWeight.Bold else t.bodyWeight, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TvText(listOfNotNull(m.home.record, m.home.seed?.let { "Seed $it" }).joinToString(" · "), size = TvType.meta, color = t.textMuted)
            }
            Column(Modifier.width(340.dp).padding(horizontal = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(FantasyView.pts(m.home.score), color = t.text, fontSize = 26.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 1)
                    Spacer(Modifier.width(14.dp))
                    if (m.state == "live" && !dim) SmallLive() else Text("to", color = t.textMuted, fontSize = 16.sp, fontFamily = t.font)
                    Spacer(Modifier.width(14.dp))
                    Text(FantasyView.pts(m.away.score), color = t.text, fontSize = 26.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 1)
                }
                Text(line, color = t.textMuted, fontSize = 16.sp, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
                Text(m.away.name, color = t.text, fontSize = TvType.body, fontFamily = t.font, fontWeight = if (won(false)) FontWeight.Bold else t.bodyWeight, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TvText(listOfNotNull(m.away.record, m.away.seed?.let { "Seed $it" }).joinToString(" · "), size = TvType.meta, color = t.textMuted)
            }
        }
    }
}

/** The championship is decided: the final card (champion, their place and record, points for and against), then the final standings. */
@Composable
private fun FinalView(l: FantasyLeague, onSide: (Int) -> Unit) {
    val t = theme
    val c = FantasyView.finalCard(l)
    val places = l.around?.places.orEmpty()
    Column(Modifier.fillMaxSize().padding(horizontal = Dims.gutter)) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(t.panel).padding(horizontal = 16.dp, vertical = 12.dp).probe("fantasy:final")) {
            Text(c.title, color = t.accent, fontSize = 22.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 1)
            TvText(c.champion, weight = t.titleWeight, modifier = Modifier.probe("fantasy:final:champion"))
            TvText(c.place, modifier = Modifier.probe("fantasy:final:place"))
            c.points?.let { TvText(it, color = t.textMuted) }
        }
        Spacer(Modifier.height(10.dp))
        Text("FINAL STANDINGS", color = t.textMuted, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, modifier = Modifier.padding(start = 14.dp))
        StandingsTable(l.copy(standings = FantasyView.finalStandings(l)), onSide, pad = false,
            place = { r, i -> (places[r.id] ?: if (places.isEmpty()) r.seed ?: (i + 1) else null)?.let { FantasyView.ordinal(it) } ?: "-" })
    }
}

/** ESPN rolled the league over: next season's draft day, or see you next season. */
@Composable
private fun OffView(l: FantasyLeague, h24: Boolean) {
    val t = theme
    val now = rememberMinute()
    Column(Modifier.fillMaxSize().padding(horizontal = Dims.gutter)) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(t.panel).padding(horizontal = 16.dp, vertical = 14.dp).probe("fantasy:offseason")) {
            Text(l.around?.nextSeason?.let { "$it season" } ?: "Off-season", color = t.accent, fontSize = 22.sp, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 1)
            TvText(FantasyView.offLine(l, ZoneId.systemDefault(), h24, now), weight = t.titleWeight, modifier = Modifier.probe("fantasy:offseason:line"))
            l.around?.myPlace?.let { TvText("Last season you finished ${FantasyView.ordinal(it)}.", color = t.textMuted) }
        }
    }
}
