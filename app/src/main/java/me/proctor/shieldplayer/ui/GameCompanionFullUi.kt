package me.proctor.shieldplayer.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.proctor.shieldplayer.ImgSpec
import me.proctor.shieldplayer.game.CompanionRules
import me.proctor.shieldplayer.game.CompanionText
import me.proctor.shieldplayer.game.Dominance
import me.proctor.shieldplayer.game.FullCharts
import me.proctor.shieldplayer.game.FullFocus
import me.proctor.shieldplayer.game.FullLayout
import me.proctor.shieldplayer.game.FullParse
import me.proctor.shieldplayer.game.FullSummary
import me.proctor.shieldplayer.game.Game
import me.proctor.shieldplayer.game.GameTeam
import me.proctor.shieldplayer.game.Leader
import me.proctor.shieldplayer.game.League
import me.proctor.shieldplayer.game.periods
import me.proctor.shieldplayer.game.Odds
import me.proctor.shieldplayer.game.ScoringPlay
import me.proctor.shieldplayer.game.Summary
import me.proctor.shieldplayer.game.BetsPlan
import me.proctor.shieldplayer.game.FantasyLines
import me.proctor.shieldplayer.game.FullSide
import me.proctor.shieldplayer.game.GameData
import me.proctor.shieldplayer.game.GameStrip
import me.proctor.shieldplayer.game.PanelLine
import me.proctor.shieldplayer.game.PeriodWords
import me.proctor.shieldplayer.game.StripText
import me.proctor.shieldplayer.game.panel
import me.proctor.shieldplayer.rememberImage

/** stadium: switches for tests (no network in screenshot tests: headshots show initials). */
object FullUi {
    @Volatile var loadHeadshots = true
    val panel = Color(0xFF0C1019)
    val card = Color(0xFF151B28)
    val awayDefault = Color(0xFF4FA3FF)
    val homeDefault = Color(0xFFFF4F6D)
    /** Dark team colors (Lakers purple) lifted toward white so their numbers read on the panel. */
    fun readable(c: Color): Color = if (c.luminance() >= 0.18f) c else androidx.compose.ui.graphics.lerp(c, Color.White, 0.45f)
    /** Two team colors too alike to tell apart at a glance. */
    fun close(a: Long, b: Long): Boolean {
        fun ch(v: Long, s: Int) = ((v shr s) and 0xFF).toInt()
        val d = Math.abs(ch(a, 16) - ch(b, 16)) + Math.abs(ch(a, 8) - ch(b, 8)) + Math.abs(ch(a, 0) - ch(b, 0))
        return d < 150
    }
    /** ESPN sends moneylines as plain numbers: 155 reads as "+155". */
    fun signed(v: String?) = v?.let { if (it.firstOrNull()?.isDigit() == true && it != "0") "+$it" else it }
}

/**
 * Game Companion "Full" (stadium, docs/design/spec.md): a U around the video. Glanceable: one focus target that draws
 * its own highlight from [CompanionState.fz], so a refresh never moves focus.
 */
@Composable
fun BoxScope.FullCompanionPanel(c: CompanionState, g: Game, shown: Game?, summary: Summary?, delayS: Int, light: Boolean,
                                onDelay: (Int) -> Unit, onCompact: () -> Unit, onExitPanel: () -> Unit, tick: Long = 0) {
    BoxWithConstraints(Modifier.matchParentSize()) {
        // The same whole-pixel layout as the video (Modifier.companionVideo), so the edges meet exactly.
        val dens = androidx.compose.ui.platform.LocalDensity.current
        val Lpx = with(dens) { FullLayout.compute(maxWidth.toPx(), maxHeight.toPx(), whole = true, strip = c.stripOn) }
        fun Float.pxDp() = with(dens) { this@pxDp.toDp() }
        val s = shown ?: g
        val hidden = shown == null && g.state != "pre"
        val full = if (hidden) null else summary?.full
        // Team colors when they read on the panel and differ enough from each other; else blue and red.
        val (awayC, homeC) = remember(full?.awayColor, full?.homeColor) {
            val a = full?.awayColor; val h = full?.homeColor
            if (a == null || h == null || FullUi.close(a, h)) FullUi.awayDefault to FullUi.homeDefault else FullUi.readable(Color(a)) to FullUi.readable(Color(h))
        }
        val fit = remember(full, maxHeight.value) { FullLayout.fit(maxHeight.value, full?.awayLeaders?.size ?: 0, full?.homeLeaders?.size ?: 0, full?.dominance?.size ?: 0, full?.scoring?.size ?: 0) }
        val leftRows = maxOf(0, (full?.scoring?.size ?: 0) - fit.plays)
        // 1.23: the right column can show Fantasy or Bets instead of team stats (Show in the top bar).
        val fantasyOk = c.fantasy != null && g.league == League.NFL
        val views = FullSide.views(fantasyOk, c.betting)
        if (c.side !in views) c.side = FullSide.STATS
        val actions = FullFocus.Action.count(views.size)
        if (c.fz.action >= actions) c.fz = c.fz.copy(action = actions - 1)
        // 1.46: with betting off the lines ESPN puts in its scores answer are never drawn.
        val odds = BetsPlan.shownOdds(c.betting, g, shown, summary)
        val sideLines: List<PanelLine> = when (c.side) {
            FullSide.STATS -> emptyList()
            FullSide.FANTASY -> FantasyLines.of(c.fantasy, c.week, g, c.eventText, java.util.TimeZone.getDefault())
            FullSide.BETS -> (if (hidden) BetsPlan.held(c.holding) else BetsPlan.lines(s, odds, c.bets, c.liveGames, c.hub)).map { it.panel() }
        }
        val colDp = Lpx.right.w.pxDp().value - 16f
        val sideItemLines = remember(sideLines, colDp) { sideLines.map { FullLayout.linesFor(it.text + (it.sub?.let { x -> "\n$x" } ?: ""), colDp) } }
        val sideMaxFrom = remember(sideItemLines, maxHeight.value) {
            (0..sideItemLines.size).firstOrNull { f -> f + FullLayout.sideFit(maxHeight.value, sideItemLines, f) >= sideItemLines.size } ?: 0
        }
        val rightRows = if (c.side == FullSide.STATS) maxOf(0, (full?.dominance?.size ?: 0) - fit.dominance) else sideMaxFrom
        // The strip's pages. With fantasy: the matchup, as always. Without: the game itself, saying nothing the panel shows already.
        val zoneId = java.util.TimeZone.getDefault()
        val around = remember(g.id, c.board, c.mine, tick, delayS, hidden) { if (hidden) null else GameStrip.around(g, c.board, c.mine, { GameData.delayed(it.id, delayS * 1000L) }, GameData.clock(), zoneId) }
        val first = if (hidden) null else if (c.fantasy != null) StripText.of(s, c.fantasy, null)
            else GameStrip.game(s, summary, GameStrip.OnScreen(awayLeaders = fit.leaders > 0 && !full?.awayLeaders.isNullOrEmpty(), homeLeaders = fit.leaders > 0 && !full?.homeLeaders.isNullOrEmpty() && c.side == FullSide.STATS,
                scoring = fit.plays > 0 && !full?.scoring.isNullOrEmpty()), around, zoneId)
        val pages = me.proctor.shieldplayer.game.StripPage.pages(c.betting, c.hub, first = first != null, lines = c.hub || odds != null, around = around != null, fantasy = c.fantasy != null)
        val stripPage = c.stripPage.on(pages)
        val stripPages = pages.size
        // Nothing at all to say: no strip, and its room goes to the video.
        // Until the first scores are in it says it's loading, so the video doesn't change size as the panel opens.
        val stripOn = hidden || pages.isNotEmpty() || c.board.isEmpty()
        androidx.compose.runtime.SideEffect { if (c.stripOn != stripOn) c.stripOn = stripOn; if (!stripOn && c.fz.zone == FullFocus.Zone.STRIP) c.fz = c.fz.copy(zone = FullFocus.Zone.LEFT) }
        val z = c.fz
        val focused = c.panelFocused
        fun mapKey(k: Key): FullFocus.Key = when (k) {
            Key.DirectionUp -> FullFocus.Key.UP; Key.DirectionDown -> FullFocus.Key.DOWN; Key.DirectionLeft -> FullFocus.Key.LEFT
            Key.DirectionRight -> FullFocus.Key.RIGHT; Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> FullFocus.Key.OK; Key.Menu -> FullFocus.Key.MENU
            else -> FullFocus.Key.OTHER
        }
        if (UiProbe.on) androidx.compose.runtime.SideEffect { UiProbe.values["gcfull"] = "${z.zone}|${z.leftRow}|${z.rightRow}|${z.action}|focused=$focused|lead=${fit.leaders}|dom=${fit.dominance}|plays=${fit.plays}" }
        // The one focus target: the whole U (the video area is see-through).
        Box(Modifier.fillMaxSize().focusRequester(c.panelFocus)
            .onFocusChanged { c.panelFocused = it.isFocused; if (!it.isFocused && c.fz.zone != FullFocus.Zone.VIDEO) c.fz = c.fz.copy(zone = FullFocus.Zone.VIDEO) }
            .focusable()
            .a11y("Game Companion, full view")
            .onKeyEvent { ev ->
                if (c.backKey(ev)) return@onKeyEvent true
                val k = mapKey(ev.key)
                if (k == FullFocus.Key.OTHER) return@onKeyEvent false // channel, media and number keys stay the player's
                // OK acts on its key-up, and only for a tap (c.okKey; review 1.19.1 MED 2).
                if (k == FullFocus.Key.OK) { if (!ev.nativeKeyEvent.let { e -> c.okKey(ev.type == KeyEventType.KeyDown, e.downTime, e.eventTime, e.repeatCount, e.isLongPress) }) return@onKeyEvent true }
                else if (ev.type != KeyEventType.KeyDown) return@onKeyEvent true
                if (ev.nativeKeyEvent.repeatCount > 0 && k == FullFocus.Key.MENU) return@onKeyEvent true
                if (k == FullFocus.Key.UP || k == FullFocus.Key.DOWN || k == FullFocus.Key.LEFT || k == FullFocus.Key.RIGHT) c.navigated = true // arrows only: a stray OK isn't a move
                val (n, eff) = FullFocus.press(c.fz, k, leftRows, rightRows, actions, stripOn)
                if (n.zone == FullFocus.Zone.TOP && c.fz.zone != FullFocus.Zone.TOP) c.menuFromVideo = c.fz.zone == FullFocus.Zone.VIDEO
                c.fz = n
                when (eff) {
                    FullFocus.Effect.TO_VIDEO -> onExitPanel()
                    FullFocus.Effect.TOGGLE_STYLE -> onCompact()
                    FullFocus.Effect.ACTIVATE -> when (FullFocus.Action.entries[n.action]) {
                        FullFocus.Action.COMPACT -> onCompact()
                        FullFocus.Action.PICK -> { c.full = false; c.pickAgain++ }
                        FullFocus.Action.SLOWER -> onDelay(CompanionRules.slower(delayS))
                        FullFocus.Action.FASTER -> onDelay(CompanionRules.faster(delayS))
                        FullFocus.Action.GAMES -> c.onOtherGames()
                        FullFocus.Action.SIDE -> { c.side = c.side.next(fantasyOk, c.betting); c.fz = c.fz.copy(rightRow = 0) }
                    }
                    FullFocus.Effect.PAGE_BACK, FullFocus.Effect.PAGE_ON -> if (stripPages > 1) { c.stripPage = stripPage.step(if (eff == FullFocus.Effect.PAGE_ON) 1 else -1, pages); c.savePage(c.stripPage) }
                    else -> {}
                }
                true
            })

        // Top bar between the columns.
        Box(Modifier.offset(Lpx.top.x.pxDp(), 0.dp).width(Lpx.top.w.pxDp()).height(Lpx.top.h.pxDp()).background(FullUi.panel).probe("gcf_top")) {
            // 1.20: a quiet cue to the top bar's menu for 4 s after focus comes into a column (found "by accident").
            var hintOn by remember { mutableStateOf(false) }
            LaunchedEffect(focused) { hintOn = focused; if (hintOn) { kotlinx.coroutines.delay(4_000); hintOn = false } }
            TopBar(g, s, full, odds, hidden, delayS, c.holding, awayC, homeC, focused && z.zone == FullFocus.Zone.TOP, z.action,
                hint = hintOn && z.zone != FullFocus.Zone.TOP, sideLabel = c.side.label, actions = actions)
        }
        // Strip under the video.
        val stripFocused = focused && z.zone == FullFocus.Zone.STRIP
        if (c.stripOn) Box(Modifier.offset(Lpx.strip.x.pxDp(), Lpx.strip.y.pxDp()).width(Lpx.strip.w.pxDp()).height(Lpx.strip.h.pxDp()).background(FullUi.panel)
            .then(if (stripFocused) Modifier.border(2.dp, Color.White, RoundedCornerShape(4.dp)) else Modifier).probe("gcf_strip")) {
            val page = if (hidden || pages.isEmpty()) null else when (stripPage) { me.proctor.shieldplayer.game.StripPage.MATCHUP -> first; me.proctor.shieldplayer.game.StripPage.AROUND -> around?.strip(); else -> StripText.page(stripPage, s, c.fantasy, c.bets, odds, c.liveGames) }
            if (UiProbe.on) androidx.compose.runtime.SideEffect { UiProbe.values["gcf_strip_line"] = page?.line1.orEmpty() }
            FullStrip(s, hidden, c.holding, page, if (stripFocused) null else c.stripEvent, if (stripFocused && stripPages > 1) (if (stripPage == me.proctor.shieldplayer.game.StripPage.MATCHUP && c.fantasy == null) "Game" else stripPage.label) else null, wrap = c.fantasy == null && stripPage == me.proctor.shieldplayer.game.StripPage.MATCHUP)
        }
        // Columns: away on the left, home on the right.
        val colH = maxHeight.value
        Box(Modifier.offset(0.dp, 0.dp).width(Lpx.left.w.pxDp()).height(colH.dp).background(FullUi.panel)
            .then(if (focused && z.zone == FullFocus.Zone.LEFT) Modifier.border(2.dp, Color.White, RoundedCornerShape(4.dp)) else Modifier).probe("gcf_left")) {
            TeamColumn(s.away, s.away.score.takeUnless { hidden }, light, awayC, full?.awayLeaders.orEmpty().take(fit.leaders), hidden, c.holding) {
                val plays = full?.scoring.orEmpty().asReversed()
                if (fit.plays > 0 && plays.isNotEmpty()) {
                    val from = minOf(z.leftRow, leftRows)
                    SectionLabel("Scoring plays", if (leftRows > 0) (if (from > 0) "\u25B4" else "") + (if (plays.size - from - fit.plays > 0) "+${plays.size - from - fit.plays}" else "") else null)
                    plays.drop(minOf(z.leftRow, leftRows)).take(fit.plays).forEach { p -> ScoringRow(p, s, awayC, homeC) }
                }
            }
        }
        Box(Modifier.offset(Lpx.right.x.pxDp(), 0.dp).width(Lpx.right.w.pxDp()).height(colH.dp).background(FullUi.panel)
            .then(if (focused && z.zone == FullFocus.Zone.RIGHT) Modifier.border(2.dp, Color.White, RoundedCornerShape(4.dp)) else Modifier).probe("gcf_right")) {
            val stats = c.side == FullSide.STATS
            TeamColumn(s.home, s.home.score.takeUnless { hidden }, light, homeC, if (stats) full?.homeLeaders.orEmpty().take(fit.leaders) else emptyList(), hidden && stats, c.holding) {
                if (!stats) {
                    // 1.23: Fantasy or Bets in the right column, scrolled by Up and Down like the dominance rows.
                    val from = minOf(z.rightRow, rightRows)
                    val n = FullLayout.sideFit(colH, sideItemLines, from)
                    val more = sideLines.size - from - n
                    SectionLabel(c.side.label, ((if (from > 0) "\u25B4" else "") + (if (more > 0) "+$more" else "")).ifEmpty { null })
                    sideLines.drop(from).take(n).forEachIndexed { i, x -> SideRow(x, sideItemLines[from + i]) }
                    return@TeamColumn
                }
                val dom = full?.dominance.orEmpty()
                if (fit.dominance > 0 && dom.isNotEmpty()) {
                    SectionLabel("Team dominance", if (rightRows > 0) "+$rightRows" else null)
                    dom.drop(minOf(z.rightRow, rightRows)).take(fit.dominance).forEach { d -> DominanceRow(d, awayC, homeC) }
                }
            }
        }
    }
}

/** 1.23: one line of the right column's Fantasy or Bets list (16 sp, [lines] lines as worked out by FullLayout.linesFor). */
@Composable
private fun SideRow(x: PanelLine, lines: Int) {
    val color = when (x.kind) { PanelLine.Kind.HEAD, PanelLine.Kind.ACCENT -> theme.accent; PanelLine.Kind.MUTED, PanelLine.Kind.NOTE -> theme.textMuted; else -> Color.White }
    val text = x.text + (x.sub?.let { "\n$it" } ?: "")
    TvText(text, Modifier.fillMaxWidth().height((lines * FullLayout.SIDE_LINE_DP + FullLayout.SIDE_GAP_DP).dp).probe("gcf_side_${x.key.take(20)}"),
        size = 16.sp, color = color, weight = if (x.kind == PanelLine.Kind.HEAD || x.kind == PanelLine.Kind.LABEL) theme.titleWeight else theme.bodyWeight, maxLines = lines)
}

@Composable
private fun SectionLabel(text: String, right: String? = null) {
    Row(Modifier.fillMaxWidth().height(FullLayout.TITLE_DP.dp), verticalAlignment = Alignment.CenterVertically) {
        TvText(text, Modifier.weight(1f), size = 16.sp, color = theme.accent, weight = theme.titleWeight)
        right?.let { TvText(it, size = 16.sp, color = theme.textMuted) }
    }
}

@Composable
private fun TeamColumn(team: GameTeam, score: String?, light: Boolean, color: Color, leaders: List<Leader>, hidden: Boolean, holding: String, below: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = FullLayout.PAD_DP.dp)) {
        // Header: logo, abbreviation and record, score.
        Row(Modifier.fillMaxWidth().height(FullLayout.HEADER_DP.dp).clip(RoundedCornerShape(8.dp)).background(color.copy(alpha = 0.22f)).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (!light) rememberImage(team.logo, ImgSpec.LOGO)?.let { Image(it, null, Modifier.size(32.dp)); Spacer(Modifier.width(6.dp)) }
            Column(Modifier.weight(1f)) {
                TvText(team.abbr, size = 20.sp, color = Color.White, weight = theme.titleWeight)
                team.record?.let { TvText(it, size = 16.sp, color = Color.White.copy(alpha = 0.7f)) }
            }
            TvText(score ?: "-", size = 28.sp, color = Color.White, weight = theme.titleWeight)
        }
        if (hidden) { Spacer(Modifier.height(8.dp)); TvText(holding, size = 16.sp, color = theme.textMuted, maxLines = 3); return@Column }
        if (leaders.isNotEmpty()) {
            SectionLabel("Key leaders")
            leaders.forEach { l -> LeaderRow(l, light, color) }
        }
        below()
    }
}

@Composable
private fun LeaderRow(l: Leader, light: Boolean, color: Color) {
    Row(Modifier.fillMaxWidth().height(FullLayout.LEADER_DP.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(color.copy(alpha = 0.35f)), contentAlignment = Alignment.Center) {
            val img = if (!light && FullUi.loadHeadshots) rememberImage(l.headshot?.let { me.proctor.shieldplayer.guide.ImageRules.STRICT + it }, ImgSpec.LOGO) else null // https, same host on every hop
            if (img != null) Image(img, l.name, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            else TvText(l.initials, size = 16.sp, color = Color.White, weight = theme.titleWeight)
        }
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            TvText(listOfNotNull(l.name, l.position).joinToString(" "), size = 16.sp, color = Color.White.copy(alpha = 0.85f))
            TvText(l.stat, size = 16.sp, color = Color.White, weight = theme.titleWeight)
        }
    }
}

private fun periodLabel(league: League, p: Int?): String = when {
    p == null -> ""
    league == League.MLB -> "Inn $p"
    p > league.periods() -> if (league == League.NHL && p > 4) "SO" else "OT"
    league == League.NHL -> "P$p"
    else -> "Q$p"
}

@Composable
private fun ScoringRow(p: ScoringPlay, g: Game, awayC: Color, homeC: Color) {
    val c = when (p.team) { g.away.abbr -> awayC; g.home.abbr -> homeC; else -> Color.White }
    Column(Modifier.fillMaxWidth().height(FullLayout.PLAY_DP.dp).padding(bottom = 6.dp).clip(RoundedCornerShape(6.dp)).background(FullUi.card).padding(horizontal = 6.dp, vertical = 1.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(c))
            Spacer(Modifier.width(5.dp))
            TvText(listOf(periodLabel(g.league, p.period), p.clock.orEmpty()).filter { it.isNotEmpty() }.joinToString(" "), Modifier.weight(1f), size = 16.sp, color = c, weight = theme.titleWeight)
            // Away-home, the line score's order.
            if (p.awayScore != null && p.homeScore != null) TvText("${p.awayScore}-${p.homeScore}", size = 16.sp, color = Color.White, weight = theme.titleWeight)
        }
        TvText(p.text, size = 16.sp, color = Color.White, maxLines = 2)
    }
}

@Composable
private fun DominanceRow(d: Dominance, awayC: Color, homeC: Color) {
    // The label centered on its own line; the values at the ends of the paired bar under it.
    Column(Modifier.fillMaxWidth().height(FullLayout.DOMINANCE_DP.dp)) {
        CText(d.label, Modifier.fillMaxWidth(), color = Color.White.copy(alpha = 0.8f))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TvText(d.away, size = 16.sp, color = awayC, weight = theme.titleWeight)
            Spacer(Modifier.width(6.dp))
            DomBar(d.awayShare, awayC, homeC, Modifier.weight(1f))
            Spacer(Modifier.width(6.dp))
            TvText(d.home, size = 16.sp, color = homeC, weight = theme.titleWeight)
        }
    }
}

@Composable
private fun DomBar(share: Float, awayC: Color, homeC: Color, modifier: Modifier) {
    run {
        Box(modifier.height(6.dp).drawWithCache {
            val gap = 2.dp.toPx(); val r = CornerRadius(size.height / 2)
            val aw = (size.width - gap) * share
            onDrawBehind {
                drawRoundRect(awayC, Offset.Zero, Size(aw, size.height), r)
                drawRoundRect(homeC, Offset(aw + gap, 0f), Size(size.width - aw - gap, size.height), r)
            }
        })
    }
}

/** Line score, win probability and the flow chart, with chips and the line above them. */
@Composable
private fun TopBar(g: Game, s: Game, full: FullSummary?, odds: Odds?, hidden: Boolean, delayS: Int, holding: String, awayC: Color, homeC: Color, focused: Boolean, action: Int, hint: Boolean = false,
                   sideLabel: String = FullSide.STATS.label, actions: Int = FullFocus.Action.entries.size) {
    Column(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth().height(26.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (focused) {
                // Garage 1.23: the chips are wider than the bar at 16 sp semibold (about 10.7 dp a character), so the row
                // scrolls to keep the focused chip whole and in view; nothing is cut or squeezed.
                val chips = androidx.compose.foundation.lazy.rememberLazyListState()
                LaunchedEffect(action) { runCatching { chips.animateScrollToItem(maxOf(0, action - 1)) } }
                androidx.compose.foundation.lazy.LazyRow(state = chips, userScrollEnabled = false, modifier = Modifier.fillMaxWidth().probe("gcf_chips"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    items(actions) { i ->
                        val a = FullFocus.Action.entries[i]
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Chip(if (a == FullFocus.Action.SIDE) "Show: $sideLabel" else a.label, focused = i == action)
                            if (a == FullFocus.Action.SLOWER) { Spacer(Modifier.width(6.dp)); TvText("$delayS s", size = 16.sp, color = Color.White) }
                        }
                    }
                }
            } else {
                val red = !hidden && FullParse.redZone(g.league, full?.redZone, s.downDistance, s.possession) && s.live
                if (red) Chip("RED ZONE", fill = Color(0xFFD8283C))
                if (hidden) Chip(holding) else {
                    if (s.final) Chip("FINAL", fill = theme.accent.copy(alpha = 0.5f)) else if (s.detail.isNotBlank()) Chip(PeriodWords.detail(s.league, s.detail), fill = if (s.live) theme.accent.copy(alpha = 0.35f) else null)
                }
                Spacer(Modifier.weight(1f))
                // 1.23: down and distance and the ball moved up here from the strip (football, while it's on).
                val dd = if (!hidden && s.live && (s.league == League.NFL || s.league == League.NCAAF)) listOfNotNull(s.downDistance, s.possession?.let { "$it ball" }).joinToString("  \u00B7  ") else ""
                if (hint) TvText("Menu: Back, then \u25B2", size = 16.sp, color = Color.White.copy(alpha = 0.6f)) else
                if (dd.isNotEmpty()) TvText(dd, size = 16.sp, color = Color.White, maxLines = 1, modifier = Modifier.probe("gcf_dd")) else
                if (odds != null) {
                    val parts = listOfNotNull(
                        odds.details?.let { "${CompanionText.lineLabel(g.league)} $it" }, odds.overUnder?.let { "O/U $it" },
                        if (odds.awayMoneyline != null || odds.homeMoneyline != null) "ML ${g.away.abbr} ${FullUi.signed(odds.awayMoneyline) ?: "-"} ${g.home.abbr} ${FullUi.signed(odds.homeMoneyline) ?: "-"}" else null)
                    if (parts.isNotEmpty()) TvText(parts.joinToString("  ·  "), modifier = Modifier.probe("gcf_odds"), size = 16.sp, color = Color.White.copy(alpha = 0.8f))
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (full != null && full.scoring.isNotEmpty()) Box(Modifier.weight(1f).fillMaxHeight()) { FlowChart(full, s, awayC, homeC) }
            else Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
                TvText(if (hidden) holding else if (g.state == "pre") "${g.away.abbr} at ${g.home.abbr}  ·  ${g.detail}" else if (full == null) "Game details on the way" else "No scoring yet", size = 16.sp, color = theme.textMuted, maxLines = 2)
            }
            if (full != null && (full.awayLine.isNotEmpty() || full.homeLine.isNotEmpty())) LineScore(g, s, full, awayC, homeC)
            if (full != null && full.winProb.size >= 2) WinProb(g, full, awayC, homeC)
        }
    }
}

@Composable
private fun Chip(text: String, fill: Color? = null, focused: Boolean = false) {
    Box(Modifier.height(24.dp).clip(RoundedCornerShape(12.dp)).background(if (focused) Color.White else fill ?: Color.White.copy(alpha = 0.12f)).padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center) {
        TvText(text, size = 16.sp, color = if (focused) Color.Black else Color.White, weight = theme.titleWeight)
    }
}

@Composable
private fun LineScore(g: Game, s: Game, full: FullSummary, awayC: Color, homeC: Color) {
    val n = maxOf(full.regulation, full.awayLine.size, full.homeLine.size).coerceAtMost(10)
    val heads = (1..n).map { if (it > full.regulation) (if (g.league == League.MLB) "$it" else "OT") else "$it" } + "T"
    val cw = if (n > 6) 22.dp else 28.dp
    Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
        @Composable fun line(label: String, cells: List<String>, color: Color, bold: Boolean) = Row(verticalAlignment = Alignment.CenterVertically) {
            TvText(label, Modifier.width(46.dp), size = 16.sp, color = color, weight = theme.titleWeight)
            cells.forEachIndexed { i, v -> CText(v, Modifier.width(cw), color = if (i == cells.size - 1) Color.White else color, weight = if (bold || i == cells.size - 1) theme.titleWeight else theme.bodyWeight) }
        }
        line("", heads, theme.textMuted, false)
        line(g.away.abbr, (0 until n).map { full.awayLine.getOrNull(it) ?: "-" } + (s.away.score ?: "-"), awayC, false)
        line(g.home.abbr, (0 until n).map { full.homeLine.getOrNull(it) ?: "-" } + (s.home.score ?: "-"), homeC, false)
    }
}

@Composable
private fun WinProb(g: Game, full: FullSummary, awayC: Color, homeC: Color) {
    val home = full.winProb.last()
    val pts = remember(full.winProb) { FullCharts.winProb(full.winProb) }
    // 1.23: away on the top edge, home on the bottom (ESPN's way), each with its %; the line moves toward the favourite
    // and the side it's on is tinted that team's colour.
    Row(Modifier.width(176.dp).fillMaxHeight()) {
        EdgeLabels("${g.away.abbr} ${Math.round((1 - home) * 100)}%", awayC, "${g.home.abbr} ${Math.round(home * 100)}%", homeC, "gcf_wp")
        Spacer(Modifier.width(6.dp))
        Box(Modifier.weight(1f).fillMaxHeight().padding(vertical = 4.dp).drawWithCache {
            val xy = pts.map { Offset(it.x * size.width, it.y * size.height) }
            val path = Path().apply { xy.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) } }
            val stroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
            onDrawBehind {
                leadFill(xy, size.height / 2, awayC, homeC)
                drawLine(Color.White.copy(alpha = 0.25f), Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1f)
                drawPath(path, Color.White, style = stroke)
            }
        }.probe("gcf_wp"))
    }
}

@Composable
private fun FlowChart(full: FullSummary, s: Game, awayC: Color, homeC: Color) {
    val now = remember(s.period, s.clock, s.state) { if (s.final) null else FullParse.elapsed(s.league, s.period, s.clock) }
    // A margin scale that suits the sport, and a dot per score only when there are few (a basketball game has 100+).
    val minScale = when (s.league) { League.NHL -> 2; League.MLB -> 3; League.NBA -> 10; else -> 7 }
    val (line, dots) = remember(full.scoring, now) { FullCharts.flow(full.scoring, now, minScale).let { (l, d) -> l to (if (d.size <= 24) d else emptyList()) } }
    val drives = full.drives
    val dotColors = remember(full.scoring) { full.scoring.filter { it.x != null && it.awayScore != null && it.homeScore != null }.map { if (it.team == s.away.abbr) awayC else homeC } }
    val maxX = remember(full.scoring, now) { maxOf(1f, now ?: 0f, full.scoring.maxOfOrNull { it.x ?: 0f } ?: 0f) }
    Column(Modifier.fillMaxSize()) {
        TvText("Game flow", size = 16.sp, color = theme.accent, weight = theme.titleWeight)
        // 1.23: away on the top edge, home on the bottom (the old "▲ home ▼ away" legend read backwards to the owner).
        Row(Modifier.fillMaxWidth().weight(1f)) {
        EdgeLabels(s.away.abbr, awayC, s.home.abbr, homeC, "gcf_flow")
        Spacer(Modifier.width(6.dp))
        Box(Modifier.weight(1f).fillMaxHeight().drawWithCache {
            val ribbon = if (drives.isNotEmpty()) 5.dp.toPx() else 0f
            val h = size.height - ribbon - (if (ribbon > 0) 2.dp.toPx() else 0f)
            val xy = line.map { Offset(it.x * size.width, it.y * h) }
            val path = Path().apply { xy.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) } }
            val stroke = Stroke(2.dp.toPx())
            val dotR = 3.5.dp.toPx()
            onDrawBehind {
                leadFill(xy, h / 2, awayC, homeC)
                // Period dividers and the level line.
                val n = full.regulation
                for (i in 1 until n) { val x = i / maxX / n * size.width; drawLine(Color.White.copy(alpha = 0.15f), Offset(x, 0f), Offset(x, h), 1f) }
                drawLine(Color.White.copy(alpha = 0.3f), Offset(0f, h / 2), Offset(size.width, h / 2), 1f)
                drawPath(path, Color.White, style = stroke)
                dots.forEachIndexed { i, p -> drawCircle(dotColors.getOrElse(i) { Color.White }, dotR, Offset(p.x * size.width, p.y * h)) }
                if (ribbon > 0) drives.forEach { d ->
                    val x0 = d.x0 / maxX * size.width; val x1 = maxOf(x0 + 2f, d.x1 / maxX * size.width)
                    val c = if (d.team == s.away.abbr) awayC else homeC
                    drawRect(c.copy(alpha = if (d.score) 1f else 0.45f), Offset(x0, size.height - ribbon), Size(x1 - x0 - 1f, ribbon))
                }
            }
        }.probe("gcf_flow"))
        }
    }
}

/** 1.23: a chart's team edges: away at the top, home at the bottom, each in its colour (16 sp). */
@Composable
private fun EdgeLabels(top: String, topC: Color, bottom: String, bottomC: Color, probe: String) {
    Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
        TvText(top, Modifier.probe(probe + "_top"), size = 16.sp, color = topC, weight = theme.titleWeight, maxLines = 1)
        TvText(bottom, Modifier.probe(probe + "_bottom"), size = 16.sp, color = bottomC, weight = theme.titleWeight, maxLines = 1)
    }
}

/**
 * 1.23: the area between the line and the level line, tinted the leading side's colour at low alpha: above the level
 * line (toward the away edge) in away's, below in home's. [xy] are the line's points in pixels.
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.leadFill(xy: List<Offset>, mid: Float, awayC: Color, homeC: Color) {
    if (xy.size < 2) return
    val area = Path().apply {
        moveTo(xy.first().x, mid); xy.forEach { lineTo(it.x, it.y) }; lineTo(xy.last().x, mid); close()
    }
    clipRect(0f, 0f, size.width, mid) { drawPath(area, awayC.copy(alpha = 0.28f)) }
    clipRect(0f, mid, size.width, size.height) { drawPath(area, homeC.copy(alpha = 0.28f)) }
}

/**
 * Under the video (1.23): the fantasy matchup (score, then projection and who's projected to win), then the latest
 * scoring play for a minute (or a break in plain words). No fantasy: the game line and a quiet note why. No rotation.
 */
@Composable
private fun FullStrip(s: Game, hidden: Boolean, holding: String, strip: StripText.Strip?, event: String?, pageHint: String?, wrap: Boolean = false) {
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 4.dp), verticalArrangement = Arrangement.Center) {
        if (hidden || strip == null) { TvText(holding, size = 18.sp, color = theme.textMuted, maxLines = 2); return@Column }
        // An event interrupts the page for about 30 s (the page's first line stays under it, quieter).
        if (event != null) {
            TvText(event, Modifier.probe("gcf_strip_event"), size = 22.sp, color = theme.accent, weight = theme.titleWeight, maxLines = 1)
            TvText(strip.line1, size = 18.sp, color = Color.White.copy(alpha = 0.75f), maxLines = 1)
            return@Column
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TvText(strip.line1, Modifier.weight(1f, fill = pageHint != null).probe("gcf_strip1"), size = 20.sp, color = Color.White, weight = theme.titleWeight, maxLines = if (wrap && strip.line1.length > GameStrip.BOLD_CHARS) 2 else 1)
            if (pageHint != null) { Spacer(Modifier.width(14.dp)); TvText("\u25C0 $pageHint \u25B6", Modifier.probe("gcf_strip_page"), size = 16.sp, color = theme.accent, weight = theme.titleWeight, maxLines = 1) }
        }
        // 1.24 garage: line 3 ("In this game: your D. Metcalf 8.7") beside the score cut the opponent's name to
        // "Sorry Smith...". It rides on the shorter projection line now; the score line keeps the whole row.
        val third = strip.line3.takeIf { pageHint == null }
        if (strip.line2 != null || third != null) Row(verticalAlignment = Alignment.CenterVertically) {
            strip.line2?.let { TvText(it, Modifier.probe("gcf_strip2"), size = 18.sp, color = Color.White.copy(alpha = 0.85f), maxLines = 1) }
            if (third != null) {
                if (strip.line2 != null) Spacer(Modifier.width(18.dp))
                TvText(third, Modifier.probe("gcf_strip3"), size = 18.sp, color = if (strip.line3Accent) theme.accent else theme.textMuted, weight = theme.titleWeight, maxLines = 1)
            }
        }
        strip.note?.let { TvText(it, Modifier.probe("gcf_strip_note"), size = 16.sp, color = theme.textMuted, maxLines = 1) }
    }
}

/** 16 sp, centered, one line. */
@Composable
private fun CText(text: String, modifier: Modifier, color: Color, weight: androidx.compose.ui.text.font.FontWeight = theme.bodyWeight) {
    androidx.tv.material3.Text(text, modifier, color = color, fontSize = 16.sp, fontWeight = weight, fontFamily = theme.font, maxLines = 1,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, textAlign = TextAlign.Center, lineHeight = 20.sp)
}
