package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.ImgSpec
import me.proctor.shieldplayer.rememberImage
import me.proctor.shieldplayer.game.CompanionMode
import me.proctor.shieldplayer.game.CompanionPrefs
import me.proctor.shieldplayer.game.CompanionRules
import me.proctor.shieldplayer.game.Game
import me.proctor.shieldplayer.game.GameData
import me.proctor.shieldplayer.game.GameMatch
import me.proctor.shieldplayer.game.GameTeam
import me.proctor.shieldplayer.game.League
import me.proctor.shieldplayer.game.Summary

/**
 * Game Companion (1.9, docs/design/spec.md "Game Companion"). Everything lives here so the player only needs a few
 * hooks: the video modifier, Right into the panel, the Hold OK entry and the layer itself.
 */
@Stable
class CompanionState {
    var open by mutableStateOf(false)
    var panelFocused by mutableStateOf(false)
    var game by mutableStateOf<Game?>(null)
    var choices by mutableStateOf<List<Game>>(emptyList())
    var redZone by mutableStateOf(false)
    var chipToken by mutableIntStateOf(0)
    var wantManual by mutableIntStateOf(0)
    /** Bets and Fantasy from a Pi hub's feeds (null: not on a Pi hub, not allowed, or not set up). */
    var bets by mutableStateOf<me.proctor.shieldplayer.game.FeedView<me.proctor.shieldplayer.game.BetRow>?>(null)
    var fantasy by mutableStateOf<me.proctor.shieldplayer.game.FeedView<me.proctor.shieldplayer.game.FantasyRow>?>(null)
    val panelFocus = FocusRequester()
    /** Hold OK > Game Companion: open (or close) for this game, remembered for this game. */
    fun toggle() { if (open) open = false else { open = true; wantManual++ } }
    fun focusPanel() = runCatching { panelFocus.requestFocus() }.isSuccess
}

@Composable
fun rememberCompanion() = remember { CompanionState() }

/** Video at 75% with the panel open (top left, so the panel owns the right side). */
fun Modifier.companionVideo(c: CompanionState): Modifier = if (c.open) fillMaxWidth(0.75f).fillMaxHeight(0.75f) else fillMaxSize()

/** Keeps [GameData.foreground] honest: no ESPN calls while the app is in the background. */
@Composable
fun TrackForeground() {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) { Lifecycle.Event.ON_RESUME -> GameData.foreground = true; Lifecycle.Event.ON_PAUSE -> GameData.foreground = false; else -> {} }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
}

/** Is one of the household's teams in this game? (Teams are synced keys like "nfl.den".) */
fun isMyTeamGame(state: AppState, g: Game): Boolean {
    val mine = me.proctor.shieldplayer.sync.Teams.selected(state.sync.store)
    return mine.any { k ->
        League.ofTeamKey(k) == g.league && me.proctor.shieldplayer.sync.Teams.ALL[k]?.substringBefore(" (")?.let { d ->
            listOf(g.home, g.away).any { t -> t.displayName.equals(d, true) || t.name.equals(d, true) || t.displayName.endsWith(" $d", true) }
        } == true
    }
}

private fun looksLikeSports(vararg texts: String?): Boolean = texts.filterNotNull().any { t ->
    val u = t.take(200).uppercase()
    GameMatch.leagueHint(t) != null || GameMatch.isRedZone(t) || listOf("SPORT", "ESPN", "FOX SPORTS", "NFL", "NBA", "NHL", "MLB", "GAME PASS", "SUNDAY TICKET").any { it in u }
}

/** Finds the game, runs the chip and the panel, and polls ESPN only while either is on screen. */
@Composable
fun BoxScope.GameCompanionLayer(state: AppState, c: CompanionState, channel: Channel, guideTitle: String?, listTitle: String?, blocked: Boolean = false, onExitPanel: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { CompanionPrefs(ctx) }
    var chip by remember { mutableStateOf(false) }
    var delayS by remember(channel.streamId) { mutableIntStateOf(prefs.delayS(channel.streamId)) }
    var tick by remember { mutableLongStateOf(0L) }
    var summary by remember { mutableStateOf<Summary?>(null) }
    var unavailable by remember { mutableStateOf(false) }
    TrackForeground()

    // Match on tune (and when the viewer asks): channel name, then the guide title, else "Which game?".
    LaunchedEffect(channel.streamId, guideTitle, c.wantManual) {
        val manual = c.wantManual > 0 && c.open
        c.game = null; c.choices = emptyList(); c.redZone = false; summary = null; unavailable = false
        if (prefs.mode == CompanionMode.OFF && !manual) { c.open = false; return@LaunchedEffect }
        if (!manual && !looksLikeSports(channel.name, listTitle, guideTitle)) { c.open = false; return@LaunchedEffect }
        val hint = GameMatch.leagueHint(channel.name, listTitle, guideTitle)
        val games = withContext(Dispatchers.IO) {
            if (GameMatch.isRedZone(channel.name)) GameData.scoreboard(League.NFL).orEmpty()
            else GameData.allToday(listOfNotNull(hint).ifEmpty { League.entries })
        }
        unavailable = games.isEmpty()
        when (val r = GameMatch.match(channel.name, guideTitle, games, listTitle)) {
            is GameMatch.Result.One -> {
                c.game = r.game
                val (showChip, openPanel) = CompanionRules.onTune(prefs.mode, isMyTeamGame(state, r.game), prefs.perGame(r.game.id))
                if (manual) { c.open = true; prefs.setPerGame(r.game.id, true) } else { c.open = openPanel; if (showChip) { chip = true; c.chipToken++ } }
            }
            is GameMatch.Result.Pick -> { c.choices = r.choices; if (!manual) c.open = false }
            GameMatch.Result.RedZone -> { c.redZone = true; c.choices = games; if (!manual && prefs.mode != CompanionMode.CHIP) c.open = true }
            GameMatch.Result.None -> if (!manual) c.open = false
        }
    }
    // The chip fades after a few seconds.
    LaunchedEffect(c.chipToken) { if (chip) { delay(6_000); chip = false } }
    // Polling: 15 s with the panel open and a game live, 30 s for the chip, 5 min before kickoff; stopped otherwise.
    LaunchedEffect(c.game?.id, c.open, chip, c.redZone) {
        val g0 = c.game ?: if (c.redZone && c.open) null else return@LaunchedEffect
        if (!c.open && !chip) return@LaunchedEffect
        while (true) {
            val league = g0?.league ?: League.NFL
            val board = withContext(Dispatchers.IO) { GameData.scoreboard(league, 10_000) }
            if (c.redZone && board != null) c.choices = board
            val g = g0?.let { x -> board?.firstOrNull { it.id == x.id } } ?: g0
            if (c.open && g != null && c.game != null) summary = withContext(Dispatchers.IO) { GameData.summary(g) } ?: summary
            unavailable = board == null
            tick++
            delay(maxOf(CompanionRules.refreshMs(g?.live ?: true, c.open), GameData.retryInMs(league)))
        }
    }
    // Bets and Fantasy: only with the panel open on a matched game, once a minute (the hub answers from its file).
    LaunchedEffect(c.game?.id, c.open) {
        if (!c.open || c.game == null) return@LaunchedEffect
        val sync = state.sync
        while (true) {
            if (GameData.foreground) {
                c.bets = withContext(Dispatchers.IO) { me.proctor.shieldplayer.game.FeedParse.bets(sync.feed("bets")) }
                c.fantasy = withContext(Dispatchers.IO) { me.proctor.shieldplayer.game.FeedParse.fantasy(sync.feed("fantasy")) }
            }
            delay(60_000)
        }
    }
    // End of game: FINAL stays up a few minutes, then the panel closes itself.
    val shown = c.game?.let { g -> remember(tick, delayS, g.id) { GameData.delayed(g.id, delayS * 1000L) } }
    // Plays, Stats and Odds wait as long as the score does (M7).
    val shownSummary = c.game?.let { g -> remember(tick, delayS, g.id, summary) { GameData.delayedSummary(g, delayS * 1000L) } }
    LaunchedEffect(shown?.final, c.open) { if (shown?.final == true && c.open) { delay(CompanionRules.CLOSE_AFTER_FINAL_MS); c.open = false } }
    BackHandler(enabled = c.open && !blocked) { c.open = false; onExitPanel() } // Back closes the panel, never the game
    LaunchedEffect(c.open) { if (!c.open) c.panelFocused = false }
    // "Which game?" takes focus as it opens (the list composes a frame later, so a few tries).
    val pickerUp = CompanionRules.pickerTakesFocus(c.open, c.game != null, c.choices.size, c.redZone, blocked)
    LaunchedEffect(pickerUp, c.choices.firstOrNull()?.id) {
        if (!pickerUp) return@LaunchedEffect
        repeat(10) { if (c.panelFocused || c.focusPanel()) return@LaunchedEffect; delay(50) }
    }

    // Below the player's clock, never on it (1.13 QA).
    AnimatedVisibility(chip && !c.open && c.game != null, Modifier.align(Alignment.TopEnd).padding(top = me.proctor.shieldplayer.game.CompanionLayout.CHIP_TOP_DP.dp, end = Dims.gutter), enter = fadeIn(), exit = fadeOut()) {
        val g = c.game ?: return@AnimatedVisibility
        Panel(color = theme.overlayPanel, radius = 14.dp) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                TvText(shown?.let { "${it.scoreLine}  ·  ${it.detail}" } ?: "${g.away.abbr} at ${g.home.abbr}", color = Color.White, weight = theme.titleWeight)
                TvText("Hold OK → Game Companion", color = Color.White.copy(alpha = 0.75f))
            }
        }
    }
    if (c.open) {
        Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(me.proctor.shieldplayer.game.CompanionLayout.PANEL_FRACTION).background(theme.overlayPanel)
            .onFocusChanged { c.panelFocused = it.hasFocus }
            .focusProperties {
                onExit = {
                    val d = when (requestedFocusDirection) { FocusDirection.Up -> "Up"; FocusDirection.Down -> "Down"; FocusDirection.Right -> "Right"; else -> "" }
                    if (CompanionRules.panelKeepsFocus(d)) cancelFocusChange()
                }
            }
            .focusGroup()
            .onKeyEvent { ev -> if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionLeft) { onExitPanel(); true } else false }) {
            CompanionPanel(state, c, shown, shownSummary, unavailable, delayS, prefs.mode, onDelay = { s -> delayS = s; prefs.setDelay(channel.streamId, s) },
                onPick = { g -> c.game = g; c.choices = emptyList(); prefs.setPerGame(g.id, true) })
        }
    }
}

private enum class Tab(val label: String) { SCORE("Score"), STATS("Stats"), PLAYS("Plays"), ODDS("Odds"), BETS("Bets"), FANTASY("Fantasy") }

@Composable
private fun CompanionPanel(state: AppState, c: CompanionState, shown: Game?, summary: Summary?, unavailable: Boolean, delayS: Int, mode: CompanionMode,
                          onDelay: (Int) -> Unit, onPick: (Game) -> Unit) {
    val t = theme
    var tab by remember { mutableStateOf(Tab.SCORE) }
    val light = state.light
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when {
            c.redZone -> {
                item { TitleText("RedZone · all games", size = TvType.rowTitle, color = Color.White) }
                if (c.choices.isEmpty()) item { TvText(if (unavailable) "Scores unavailable right now" else "Loading scores…", color = t.textMuted) }
                items(c.choices.sortedWith(compareBy({ !it.live }, { it.startMs ?: Long.MAX_VALUE })).take(16), key = { it.id }) { g ->
                    val d = GameData.delayed(g.id, delayS * 1000L)
                    PillButton((d ?: g).let { if (d == null && g.state != "pre") "${g.away.abbr} at ${g.home.abbr}" else it.scoreLine } + "  " + (d ?: g).detail, onClick = {},
                        modifier = if (g == c.choices.firstOrNull()) Modifier.focusRequester(c.panelFocus) else Modifier)
                }
            }
            c.game == null && c.choices.isNotEmpty() -> {
                item { TitleText("Which game?", size = TvType.rowTitle, color = Color.White) }
                items(c.choices, key = { it.id }) { g ->
                    PillButton(me.proctor.shieldplayer.game.CompanionText.pickerLabel(g), onClick = { onPick(g) },
                        modifier = if (g == c.choices.first()) Modifier.focusRequester(c.panelFocus) else Modifier)
                }
            }
            c.game == null -> item {
                TvText(if (unavailable) "Scores unavailable right now" else "No game found for this channel", color = t.textMuted, maxLines = 2,
                    modifier = Modifier.focusRequester(c.panelFocus).focusable())
            }
            else -> {
                val g = c.game!!
                item { Header(g, shown, delayS, light) }
                item {
                    // Wraps onto a second line instead of clipping in the narrow panel (1.13 QA).
                    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val tabs = Tab.entries.filter { x -> when (x) { Tab.BETS -> c.bets != null; Tab.FANTASY -> c.fantasy != null && g.league == League.NFL; else -> true } }
                        tabs.forEach { x ->
                            PillButton(x.label, onClick = { tab = x }, selected = x == tab, modifier = if (x == Tab.SCORE) Modifier.focusRequester(c.panelFocus) else Modifier)
                        }
                    }
                }
                when (tab) {
                    Tab.SCORE -> {
                        val s = shown
                        if (s == null) item { TvText("Holding the panel $delayS s behind live so it doesn't spoil the game…", color = t.textMuted, maxLines = 3) }
                        else {
                            s.lastPlay?.let { lp -> item { TvText(lp, color = Color.White, maxLines = 4) } }
                            item { TvText(listOfNotNull(s.away.record?.let { "${s.away.abbr} $it" }, s.home.record?.let { "${s.home.abbr} $it" }, s.broadcast).joinToString("  ·  "), color = t.textMuted) }
                            if (s.final) item { TvText("FINAL", color = t.accent, weight = t.titleWeight) }
                        }
                    }
                    Tab.STATS -> {
                        val st = summary?.stats.orEmpty()
                        if (st.isEmpty()) item { TvText("No stats yet", color = t.textMuted) }
                        item { StatRow("", g.away.abbr, g.home.abbr, bold = true) }
                        items(st.take(16)) { StatRow(it.label, it.away, it.home) }
                    }
                    Tab.PLAYS -> {
                        val pl = summary?.plays.orEmpty()
                        if (pl.isEmpty()) item { TvText("No plays yet", color = t.textMuted) }
                        items(pl.take(15)) { p -> TvText(listOfNotNull(p.clock, p.text).joinToString("  "), color = if (p.scoring) t.accent else Color.White, maxLines = 3) }
                    }
                    Tab.BETS -> {
                        val v = c.bets
                        val rows = v?.let { me.proctor.shieldplayer.game.FeedParse.betsFor(it, g) }.orEmpty()
                        when {
                            v == null -> item { TvText("Bets need your Pi hub", color = t.textMuted) }
                            v.needsLogin -> item { TvText("Bets need a fresh login on the Pi", color = t.textMuted, maxLines = 2) }
                            rows.isEmpty() -> item { TvText("No positions on this game", color = t.textMuted) }
                        }
                        items(rows) { r ->
                            val price = if (r.status == "settled") (if (r.result.isNotEmpty()) "Result: ${r.result.uppercase()}" else "Settled")
                                else "now ${me.proctor.shieldplayer.game.FeedParse.cents(r.lastPrice)}"
                            TvText("${r.title.ifEmpty { r.ticker.substringAfterLast('-') }}  \u00B7  ${r.side.uppercase()} \u00D7${r.count}  \u00B7  avg ${me.proctor.shieldplayer.game.FeedParse.cents(r.avgPrice)}  \u00B7  $price",
                                color = Color.White, maxLines = 3)
                        }
                        if (v?.stale == true) item { TvText("Not updated in a while", color = t.textMuted) }
                    }
                    Tab.FANTASY -> {
                        val v = c.fantasy
                        val rows = v?.let { me.proctor.shieldplayer.game.FeedParse.fantasyFor(it, g) }.orEmpty()
                        when {
                            v == null -> item { TvText("Fantasy needs your Pi hub", color = t.textMuted) }
                            v.needsLogin -> item { TvText("Fantasy needs a fresh login on the Pi", color = t.textMuted, maxLines = 2) }
                            rows.isEmpty() -> item { TvText("None of your players are in this game", color = t.textMuted, maxLines = 2) }
                        }
                        items(rows) { r ->
                            TvText("${r.position} ${r.player} (${r.proTeam})  \u00B7  ${r.actual?.let { "%.1f".format(it) } ?: "0.0"} pts  \u00B7  proj ${r.projected?.let { "%.1f".format(it) } ?: "-"}${if (r.slot == "Bench") "  \u00B7  bench" else ""}",
                                color = Color.White, maxLines = 2)
                        }
                    }
                    Tab.ODDS -> {
                        val o = summary?.odds ?: g.odds
                        if (o == null) item { TvText("No odds for this game", color = t.textMuted) }
                        else {
                            o.details?.let { item { TvText("${me.proctor.shieldplayer.game.CompanionText.lineLabel(g.league)}  $it", color = Color.White, maxLines = 2) } }
                            o.overUnder?.let { item { TvText("Over/under  $it", color = Color.White, maxLines = 2) } }
                            if (o.awayMoneyline != null || o.homeMoneyline != null) item { TvText("Moneyline  ${g.away.abbr} ${o.awayMoneyline ?: "-"}  ·  ${g.home.abbr} ${o.homeMoneyline ?: "-"}", color = Color.White, maxLines = 2) }
                            o.provider?.let { item { TvText("From ESPN ($it). For information only.", color = t.textMuted, maxLines = 2) } }
                        }
                    }
                }
                item {
                    Spacer(Modifier.height(8.dp))
                    TvText("Panel delay ${delayS} s. Panel ahead of the game, or behind it?", color = t.textMuted, maxLines = 3)
                    Spacer(Modifier.height(6.dp))
                    PillButton(me.proctor.shieldplayer.game.CompanionText.SLOWER, onClick = { onDelay(CompanionRules.slower(delayS)) }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(6.dp))
                    PillButton(me.proctor.shieldplayer.game.CompanionText.FASTER, onClick = { onDelay(CompanionRules.faster(delayS)) }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun Header(g: Game, shown: Game?, delayS: Int, light: Boolean) {
    val t = theme
    val s = shown ?: g
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TeamScore(s.away, if (shown == null && g.state != "pre") "-" else s.away.score, light)
            Spacer(Modifier.width(10.dp))
            TeamScore(s.home, if (shown == null && g.state != "pre") "-" else s.home.score, light)
        }
        TvText(if (shown == null && g.state != "pre") "Waiting $delayS s" else s.detail, color = if (s.live) t.accent else t.textMuted, weight = t.titleWeight)
        if (shown != null) shown.downDistance?.let { TvText(listOfNotNull(shown.possession?.let { "$it ball" }, it).joinToString("  ·  "), color = Color.White, maxLines = 2) }
    }
}

@Composable
private fun TeamScore(team: GameTeam, score: String?, light: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (!light) rememberImage(team.logo, ImgSpec.LOGO)?.let { Image(it, null, Modifier.size(30.dp)); Spacer(Modifier.width(4.dp)) }
        TitleText("${team.abbr} ${score ?: ""}", size = TvType.rowTitle, color = Color.White)
    }
}

@Composable
private fun StatRow(label: String, away: String, home: String, bold: Boolean = false) {
    val t = theme
    Row(Modifier.fillMaxWidth()) {
        TvText(away, Modifier.width(54.dp), color = Color.White, weight = if (bold) t.titleWeight else t.bodyWeight)
        TvText(label, Modifier.weight(1f), color = t.textMuted)
        TvText(home, Modifier.width(54.dp), color = Color.White, weight = if (bold) t.titleWeight else t.bodyWeight)
    }
}

/** Settings: when Game Companion shows up on its own. */
@Composable
fun GameCompanionSettings(state: AppState) {
    val ctx = LocalContext.current
    val prefs = remember { CompanionPrefs(ctx) }
    var mode by remember { mutableStateOf(prefs.mode) }
    SectionTitle("Game Companion", Modifier.padding(start = Dims.gutter, top = 28.dp))
    TvText("Live scores beside the game. Hold OK while watching to open it.", color = theme.textMuted, modifier = Modifier.padding(start = Dims.gutter, top = 6.dp))
    LazyRow(Modifier.padding(start = Dims.gutter, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(CompanionMode.entries.toList()) { m ->
            PillButton(m.label, selected = m == mode, onClick = { mode = m; prefs.mode = m; state.showToast("Game Companion: ${m.label}") })
        }
    }
}

/** Home's Your Teams card: the score and clock for the team's game today, or the next game once it's final. */
@Composable
fun GameScoreLine(teamKey: String): String? {
    val league = League.ofTeamKey(teamKey) ?: return null
    val display = me.proctor.shieldplayer.sync.Teams.ALL[teamKey]?.substringBefore(" (") ?: return null
    var line by remember(teamKey) { mutableStateOf<String?>(null) }
    TrackForeground()
    LaunchedEffect(teamKey) {
        while (true) {
            val games = withContext(Dispatchers.IO) { GameData.scoreboard(league, 30_000) }
            val g = games?.let { GameMatch.forTeam(listOf(display), null, it) }
            line = g?.let { if (it.state == "pre") "${it.away.abbr} at ${it.home.abbr}  ·  ${it.detail}" else "${it.scoreLine}  ·  ${it.detail}" }
            delay(maxOf(CompanionRules.refreshMs(g?.live == true, false), GameData.retryInMs(league)))
        }
    }
    return line
}
