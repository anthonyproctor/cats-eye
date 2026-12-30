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
import androidx.compose.ui.draw.drawBehind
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
import androidx.compose.ui.layout.layout
import me.proctor.shieldplayer.game.CompanionFocus
import me.proctor.shieldplayer.game.CompanionTab
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
import me.proctor.shieldplayer.game.panel
import me.proctor.shieldplayer.game.BoardWarmer
import me.proctor.shieldplayer.game.CompanionEngine

/**
 * Game Companion (1.9, docs/design/spec.md "Game Companion" and "gc-fix"). Everything lives here so the player only
 * needs a few hooks: the video modifier, Right into the panel, the Hold OK entry and the layer itself.
 */
@Stable
class CompanionState {
    var open by mutableStateOf(false)
    var panelFocused by mutableStateOf(false)
    /** 1.19.1: a D-pad key was pressed in the panel since it opened (Back then steps out a level; else it closes). */
    var navigated by mutableStateOf(false)
    var game by mutableStateOf<Game?>(null)
    var choices by mutableStateOf<List<Game>>(emptyList())
    var redZone by mutableStateOf(false)
    var chipToken by mutableIntStateOf(0)
    var wantManual by mutableIntStateOf(0)
    /** Fantasy from a Pi hub's feeds (null: not on a Pi hub, not allowed, or not set up). */
    var fantasy by mutableStateOf<me.proctor.shieldplayer.game.FeedView<me.proctor.shieldplayer.game.FantasyRow>?>(null)
    /** 1.23: Bets from the hub (Kalshi positions and today's win prices; null: not on a Pi hub or not allowed). */
    /** 1.46: this TV's betting choice; Off hides the tab, the column, the pages and the lines. */
    var betting by mutableStateOf(me.proctor.shieldplayer.game.Betting.OFF)
    /** 1.46: on a home hub (the only place fantasy and open bets come from). */
    var hub by mutableStateOf(false)
    /** 1.46: the league's board as the panel's own poll last had it, the viewer's teams' games in it, and whether Full's strip has anything to show. */
    var board by mutableStateOf<List<Game>>(emptyList())
    var mine by mutableStateOf<Set<String>>(emptySet())
    var stripOn by mutableStateOf(true)
    var bets by mutableStateOf<me.proctor.shieldplayer.game.FeedView<me.proctor.shieldplayer.game.BetRow>?>(null)
    /** 1.23: this week's NFL games (where each fantasy starter's game stands) and today's live games (Bets section 2). */
    var week by mutableStateOf<List<Game>>(emptyList())
    var liveGames by mutableStateOf<List<Game>>(emptyList())
    /** 1.23: the latest fantasy scoring play in the matchup, and its text while fresh (null after [FantasyDiff.HOLD_MS]). */
    var scoreEvent by mutableStateOf<me.proctor.shieldplayer.game.ScoreEvent?>(null)
    var eventText by mutableStateOf<String?>(null)
    /** 1.23: what Full's right column shows. */
    var side by mutableStateOf(me.proctor.shieldplayer.game.FullSide.STATS)
    /** 1.23: opens the player's Other games row (set by the player). */
    var onOtherGames: () -> Unit = {}
    /** 1.23: Full's strip page, its waiting events and the one on screen now (null: the page shows). */
    var stripPage by mutableStateOf(me.proctor.shieldplayer.game.StripPage.MATCHUP)
    var savePage: (me.proctor.shieldplayer.game.StripPage) -> Unit = {}
    val stripQueue = me.proctor.shieldplayer.game.StripQueue()
    var stripEvent by mutableStateOf<String?>(null)
    var stripTick by mutableIntStateOf(0)
    /** 1.48: the channel the last match was made on (null: none, or the channel since then wasn't sports). */
    var matchedOn: String? = null
    /** 1.23: the next tune came from the companion's Other games, so the panel stays open on the new game. */
    var keepOpen = false
    /** gc-fix focus model: the selected tab and the highlighted content row (by key), kept across every refresh. */
    var tab by mutableStateOf(CompanionTab.STATS)
    var zone by mutableStateOf(CompanionFocus.Zone.TABS)
    var row by mutableIntStateOf(0)
    var rowKey: String? = null
    val panelFocus = FocusRequester()
    /**
     * 1.19.1 (garage: Hold OK did nothing while the panel had focus; the panel took OK and dropped its repeats): Hold OK in
     * the panel opens the player's Options like anywhere else. [onHoldOk] gets true when the hold is only known at the
     * key-up (a remote that sends no repeats), so the player opens Options at once.
     */
    var onHoldOk: (atKeyUp: Boolean) -> Unit = {}
    /** The panel's Back (one level out, [CompanionBack]); set by the layer, called by the panels themselves. */
    var onBack: () -> Unit = {}
    /**
     * Back while the panel has focus. Garage Shield (1.19.1): with focus in the panel, Back never reached the BackHandler;
     * the framework used it to take focus out of the panel, so the first Back only "moved focus to the video" and a
     * second one closed (the owner's "takes two presses"). The panel handles Back itself, on the key-up (as the system
     * does), and consumes both halves so nothing else acts on the same press.
     */
    fun backKey(ev: androidx.compose.ui.input.key.KeyEvent): Boolean {
        if (ev.key != Key.Back) return false
        if (ev.type == KeyEventType.KeyUp && !ev.nativeKeyEvent.isCanceled) onBack()
        return true
    }
    private val okHold = me.proctor.shieldplayer.OkHold()
    private var holdFired = false
    /**
     * An OK key event in the panel (review 1.19.1 MED 2: the panel used to act on the key-down, so a hold ran the row's
     * action, then opened Options). Now the panel acts on the key-up, and only for a tap: true means "a tap, act now".
     * A hold opens Options (at the first repeat, or at the key-up for a remote with no repeats) and the row does
     * nothing; a key-up whose key-down went elsewhere (the OK that opened the panel) does nothing.
     */
    fun okKey(down: Boolean, downTime: Long, eventTime: Long, repeatCount: Int, longPress: Boolean): Boolean {
        if (down) {
            if (okHold.down(downTime, eventTime, repeatCount, longPress)) { holdFired = true; onHoldOk(false) }
            return false
        }
        val p = okHold.up(downTime, eventTime)
        val fire = p == me.proctor.shieldplayer.OkHold.Press.HOLD && !holdFired
        holdFired = false
        if (fire) onHoldOk(true)
        return p == me.proctor.shieldplayer.OkHold.Press.SHORT
    }
    /** Review 1.19.1 LOW 5: the panel's top menu was reached from the video (Back goes back there) or from its content. */
    var menuFromVideo by mutableStateOf(true)
    /** Hold OK > Game Companion: open (or close) for this game, remembered for this game. */
    fun toggle() { if (open) open = false else { open = true; wantManual++ } }
    fun focusPanel(): Boolean { if (zone == CompanionFocus.Zone.VIDEO) { zone = CompanionFocus.Zone.TABS; menuFromVideo = true }; return runCatching { panelFocus.requestFocus() }.getOrDefault(false) }
    /** What the panel says while nothing is old enough to show: a real countdown or "No data from ESPN", never stale. */
    var holding by mutableStateOf("Loading scores…")
    /** Asks for the "Which game?" list again (Pick game), for a wrong or unmatched game. */
    var pickAgain by mutableIntStateOf(0)
    /** stadium: the open panel is the Full U (else the Compact L). Set from Settings > Companion style on each open. */
    var full by mutableStateOf(false)
    /** stadium: Full's glanceable focus (which side or the top bar, and each list's scroll). */
    var fz by mutableStateOf(me.proctor.shieldplayer.game.FullFocus.S(me.proctor.shieldplayer.game.FullFocus.Zone.VIDEO))
    /** Full is what's on screen: a matched game (RedZone and "Which game?" use Compact's list). */
    val fullOn get() = open && full && game != null && !redZone
    /**
     * A D-pad key on the video with the panel open. Compact: Right enters the panel. Full: Left and Right enter that
     * column, Up the top bar. True when the panel took it.
     */
    fun enterFromVideo(key: Key): Boolean {
        if (!open) return false
        // Review 1.19.1 LOW 5: an arrow from the video into the panel is a move, so Back then steps out to the video.
        if (key == Key.DirectionRight || key == Key.DirectionLeft || key == Key.DirectionUp || key == Key.DirectionDown) navigated = true
        // Living-room test #5: with the panel open no arrow zaps or opens the guide; each one goes into the panel.
        if (!fullOn) return if (key == Key.DirectionRight || key == Key.DirectionLeft || key == Key.DirectionUp || key == Key.DirectionDown) { focusPanel(); true } else false
        val k = when (key) { Key.DirectionLeft -> me.proctor.shieldplayer.game.FullFocus.Key.LEFT; Key.DirectionRight -> me.proctor.shieldplayer.game.FullFocus.Key.RIGHT; Key.DirectionUp -> me.proctor.shieldplayer.game.FullFocus.Key.UP; Key.DirectionDown -> me.proctor.shieldplayer.game.FullFocus.Key.DOWN; else -> return false }
        fz = me.proctor.shieldplayer.game.FullFocus.press(fz.copy(zone = me.proctor.shieldplayer.game.FullFocus.Zone.VIDEO), k, 0, 0, strip = stripOn).first.copy(leftRow = fz.leftRow, rightRow = fz.rightRow)
        if (fz.zone == me.proctor.shieldplayer.game.FullFocus.Zone.TOP) menuFromVideo = true
        runCatching { panelFocus.requestFocus() }
        return true
    }
}

@Composable
fun rememberCompanion(betting: me.proctor.shieldplayer.game.Betting, hub: Boolean) = remember(betting, hub) { CompanionState().also { it.betting = betting; it.hub = hub } }

/** gc-fix squeeze-back: with the panel open the video keeps 16:9 at the top left, above the strip, left of the column. */
fun Modifier.companionVideo(c: CompanionState): Modifier = if (!c.open) fillMaxSize() else if (c.fullOn) layout { m, cons ->
    // stadium: the U. The video keeps 16:9, centered under the top bar, in whole pixels with an even split.
    val v = me.proctor.shieldplayer.game.FullLayout.compute(cons.maxWidth.toFloat(), cons.maxHeight.toFloat(), whole = true, strip = c.stripOn).video
    val p = m.measure(androidx.compose.ui.unit.Constraints.fixed(v.w.toInt(), v.h.toInt()))
    layout(cons.maxWidth, cons.maxHeight) { p.place(v.x.toInt(), v.y.toInt()) }
} else layout { m, cons ->
    val sq = me.proctor.shieldplayer.game.CompanionLayout.squeeze(cons.maxWidth.toFloat(), cons.maxHeight.toFloat())
    val w = sq.video.w.toInt(); val h = sq.video.h.toInt()
    val p = m.measure(androidx.compose.ui.unit.Constraints.fixed(w, h))
    layout(w, h) { p.place(0, 0) }
}

/** The player's own layers (info bar, badges, spinner) keep to the video's box while the panel is open. */
fun Modifier.companionOverlayArea(open: Boolean, full: Boolean = false, strip: Boolean = true): Modifier = if (!open) fillMaxSize() else if (full) layout { m, cons ->
    val v = me.proctor.shieldplayer.game.FullLayout.compute(cons.maxWidth.toFloat(), cons.maxHeight.toFloat(), whole = true, strip = strip).video
    val p = m.measure(androidx.compose.ui.unit.Constraints.fixed(v.w.toInt(), v.h.toInt()))
    layout(cons.maxWidth, cons.maxHeight) { p.place(v.x.toInt(), v.y.toInt()) }
} else layout { m, cons ->
    val v = me.proctor.shieldplayer.game.CompanionLayout.squeeze(cons.maxWidth.toFloat(), cons.maxHeight.toFloat()).video
    val p = m.measure(androidx.compose.ui.unit.Constraints.fixed(v.w.toInt(), v.h.toInt()))
    layout(v.w.toInt(), v.h.toInt()) { p.place(0, 0) }
}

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
    // stadium: Companion style. Full by default on a 4K TV; Chip only keeps the panel from opening by itself.
    val maxMode = remember { maxDisplayModeWidth(ctx) }
    LaunchedEffect(c.open) { if (c.open) c.full = prefs.style(maxMode) == me.proctor.shieldplayer.game.CompanionStyle.FULL }
    // Living-room test #5: the panel owns the D-pad while it's open, from the first press (focus goes to it on open).
    LaunchedEffect(c.open, blocked) {
        if (!c.open || blocked) return@LaunchedEffect
        if (c.fullOn) c.fz = c.fz.copy(zone = me.proctor.shieldplayer.game.FullFocus.Zone.LEFT)
        repeat(10) { if (c.panelFocused || c.focusPanel()) return@LaunchedEffect; delay(50) }
    }
    // Pick game: today's games near now, live first, for a wrong or unmatched game.
    LaunchedEffect(c.pickAgain) {
        if (c.pickAgain == 0) return@LaunchedEffect
        val hint = GameMatch.leagueHint(channel.name, listTitle, guideTitle)
        val now = System.currentTimeMillis()
        val games = withContext(Dispatchers.IO) { GameData.allToday(listOfNotNull(hint ?: c.game?.league).ifEmpty { League.entries }) }
        c.choices = games.filter { GameMatch.near(it, now) && !(it.final && !it.live) }.sortedWith(compareBy({ !it.live }, { it.startMs ?: Long.MAX_VALUE })).take(16)
            .ifEmpty { games.filter { GameMatch.near(it, now) }.take(16) }
        c.redZone = false; c.game = null; c.zone = CompanionFocus.Zone.CONTENT; c.row = 0; c.rowKey = null
    }

    // Match on tune (and when the viewer asks): channel name, then the guide title, else "Which game?".
    LaunchedEffect(channel.streamId, guideTitle, c.wantManual) {
        val manual = c.wantManual > 0 && c.open
        // 1.23: tuned from the companion's Other games: the panel stays open on the new game.
        val keep = c.keepOpen.also { c.keepOpen = false }
        // gc-fix: a guide refresh with the same game keeps the panel as it is (no blank frame, no focus loss).
        val before = c.game?.id
        // 1.48: the same channel as at the last match, so only its guide has changed. Another channel in between makes it a new tune.
        val stayed = c.matchedOn == channel.streamId; val onRedZone = c.redZone
        unavailable = false
        if (prefs.mode == CompanionMode.OFF && !manual && !keep) { c.matchedOn = null; c.open = false; return@LaunchedEffect }
        if (!manual && !keep && !looksLikeSports(channel.name, listTitle, guideTitle)) { c.matchedOn = null; c.open = false; return@LaunchedEffect }
        val hint = GameMatch.leagueHint(channel.name, listTitle, guideTitle)
        val games = withContext(Dispatchers.IO) {
            if (GameMatch.isRedZone(channel.name)) GameData.scoreboard(League.NFL).orEmpty()
            else GameData.allToday(listOfNotNull(hint).ifEmpty { League.entries })
        }
        unavailable = games.isEmpty()
        var r = GameMatch.match(channel.name, guideTitle, games, listTitle, nowMs = System.currentTimeMillis())
        // The game picked on this channel before (living-room test: it asked "Which game?" on every open).
        if (r !is GameMatch.Result.One && r != GameMatch.Result.RedZone) prefs.pick(channel.streamId)?.let { id -> games.firstOrNull { it.id == id && GameMatch.near(it, System.currentTimeMillis()) } }?.let { r = GameMatch.Result.One(it) }
        if (!(r is GameMatch.Result.One && r.game.id == before)) { c.game = null; summary = null }
        c.choices = emptyList(); c.redZone = false; c.matchedOn = channel.streamId
        when (r) {
            is GameMatch.Result.One -> {
                c.game = r.game
                val (showChip, openPanel) = CompanionRules.onTune(prefs.mode, isMyTeamGame(state, r.game), prefs.perGame(r.game.id))
                val styleAllows = prefs.style(maxMode) != me.proctor.shieldplayer.game.CompanionStyle.CHIP
                val same = stayed && r.game.id == before
                if (manual) prefs.setPerGame(r.game.id, true) else if (!keep && !same && showChip) { chip = true; c.chipToken++ }
                c.open = CompanionRules.openAfterMatch(c.open, manual, keep, same, openPanel && styleAllows)
            }
            is GameMatch.Result.Pick -> { c.choices = r.choices; if (!manual && !keep) c.open = false }
            GameMatch.Result.RedZone -> { c.redZone = true; c.choices = games; c.open = CompanionRules.openAfterMatch(c.open, manual, keep, stayed && onRedZone, CompanionRules.redZoneOpens(prefs.mode, prefs.style(maxMode))) }
            GameMatch.Result.None -> if (!manual) c.open = false
        }
    }
    // The chip fades after a few seconds.
    LaunchedEffect(c.chipToken) { if (chip) { delay(6_000); chip = false } }
    // Polling: 15 s with the panel open and a game live, 30 s for the chip, 5 min before kickoff; stopped otherwise.
    LaunchedEffect(c.game?.id, c.open, chip, c.redZone, c.full) {
        val g0 = c.game ?: if (c.redZone && c.open) null else return@LaunchedEffect
        if (!c.open && !chip) return@LaunchedEffect
        while (true) {
            val league = g0?.league ?: League.NFL
            val board = withContext(Dispatchers.IO) { GameData.scoreboard(league, 10_000) }
            if (c.redZone && board != null) c.choices = board
            if (c.open && board != null) { c.mine = withContext(Dispatchers.IO) { board.filter { isMyTeamGame(state, it) }.mapTo(HashSet()) { it.id } }; c.board = board }
            val g = g0?.let { x -> board?.firstOrNull { it.id == x.id } } ?: g0
            // stadium: Full refreshes on its own pace (15 s while the clock runs, slower at breaks, before and after).
            val pace = if (c.fullOn) me.proctor.shieldplayer.game.FullRules.refreshMs(g?.state, g?.detail) else CompanionRules.refreshMs(g?.live ?: true, c.open)
            if (c.open && g != null && c.game != null) summary = withContext(Dispatchers.IO) { GameData.summary(g, maxAgeMs = minOf(25_000L, pace - 1_000L)) } ?: summary
            unavailable = board == null
            tick++
            delay(maxOf(pace, GameData.retryInMs(league)))
        }
    }
    LaunchedEffect(Unit) { c.stripPage = prefs.stripPage; c.savePage = { prefs.stripPage = it } }
    // Events waiting for their moment: a fantasy scoring play waits the panel delay (the stream is behind live), then
    // goes to the strip (Full only) and to Compact's Fantasy tab. (release time, strip text, fantasy event or null)
    // 1.36 re-review N1, N2: each waiting event keeps when it was seen; its release is worked out each tick from the
    // panel delay as it is then (a delay raised meanwhile still holds it). [due]: already a delayed view (a bet's game
    // score as the TV shows it), shown at once.
    val pending = remember { ArrayList<me.proctor.shieldplayer.game.PanelEvent>() }
    // QA S3: Fantasy, Bets and the week's board wait the panel delay like the score (fresh per game, like pending).
    var feeds by remember { mutableStateOf(me.proctor.shieldplayer.game.DelayedFeeds()) }
    // 1.23: one tick a second while the panel is open: release what's due; the strip shows one event at a time for about
    // 30 s; none while the strip has focus (they're flipping pages) or while it's holding (nothing old enough to show).
    LaunchedEffect(c.open) {
        while (c.open) {
            val now = System.currentTimeMillis()
            if (c.game != null) { c.fantasy = feeds.fantasy(now, delayS * 1000L); c.bets = feeds.bets(now, delayS * 1000L); c.week = feeds.week(now, delayS * 1000L).orEmpty() }
            for (pe in me.proctor.shieldplayer.game.PanelEvent.takeDue(pending, now, delayS * 1000L)) {
                pe.score?.let { c.scoreEvent = it.copy(at = now) }
                if (c.fullOn) c.stripQueue.push(pe.text)
            }
            val g = c.game
            val holding = g != null && g.state != "pre" && GameData.delayed(g.id, delayS * 1000L) == null
            val paused = (c.panelFocused && c.fz.zone == me.proctor.shieldplayer.game.FullFocus.Zone.STRIP) || holding || !c.fullOn
            val e = c.stripQueue.current(now, paused)
            if (e != c.stripEvent) c.stripEvent = e
            delay(1_000)
        }
    }
    // Fantasy and Bets: only with the panel open on a matched game, every 30 s (the hub answers from its files, which
    // the fetcher rewrites once a minute). 1.23: a scoring play is the difference between two fantasy snapshots.
    LaunchedEffect(c.game?.id, c.open) {
        if (!c.open || c.game == null) return@LaunchedEffect
        val sync = state.sync
        // Review A 2: fresh baselines each time (an hour-old snapshot would replay every point since as new plays).
        var fanBefore: me.proctor.shieldplayer.game.FeedView<me.proctor.shieldplayer.game.FantasyRow>? = null
        var betsBefore: me.proctor.shieldplayer.game.FeedView<me.proctor.shieldplayer.game.BetRow>? = null
        var betGamesBefore = emptyMap<String, Game>()
        c.stripQueue.clear(); pending.clear(); feeds = me.proctor.shieldplayer.game.DelayedFeeds()
        while (true) {
            if (GameData.foreground) me.proctor.shieldplayer.catchingNotCancel {
                val g = c.game
                val fan = withContext(Dispatchers.IO) { me.proctor.shieldplayer.game.FeedParse.fantasy(sync.feed("fantasy")) }
                val now = System.currentTimeMillis()
                if (fan != null && (fan.rows != fanBefore?.rows || fan.matchup != fanBefore?.matchup))
                    me.proctor.shieldplayer.game.FantasyDiff.events(fanBefore, fan, now).forEach { ev ->
                        if (pending.size < 50) pending += me.proctor.shieldplayer.game.PanelEvent(now, me.proctor.shieldplayer.game.FantasyDiff.line(ev), ev, due = false)
                    }
                if (fan != null) fanBefore = fan
                val bets = withContext(Dispatchers.IO) { me.proctor.shieldplayer.game.FeedParse.bets(sync.feed("bets")) }
                // A settled bet gives away a result: it waits the panel delay too (re-review N1).
                me.proctor.shieldplayer.game.BetEvents.settled(betsBefore, bets).forEach { if (pending.size < 50) pending += me.proctor.shieldplayer.game.PanelEvent(now, it, null, due = false) }
                if (bets != null) betsBefore = bets
                // Where each starter's game stands: ESPN's NFL board is the whole week (cached, backed off).
                val week = if (fan != null && g?.league == League.NFL) withContext(Dispatchers.IO) { GameData.scoreboard(League.NFL, 60_000) } else null
                feeds.add(now, fan, bets, week) // shown at the panel delay by the 1 s loop (QA S3)
                // Bets section 2 and bet events: the live games they have open bets on, only those leagues (review A 8), as the
                // TV shows them (the spoiler delay applies; a game with nothing old enough yet waits).
                val open = bets?.rows.orEmpty().filter { me.proctor.shieldplayer.game.BetsPlan.open(it) }
                val leagues = open.mapNotNull { me.proctor.shieldplayer.game.BetsPlan.leagueOf(it.ticker) }.toSet()
                c.liveGames = if (open.isEmpty() || g == null || leagues.isEmpty()) emptyList()
                    else withContext(Dispatchers.IO) { GameData.allToday(leagues) }
                        .filter { it.live && open.any { r -> me.proctor.shieldplayer.game.FeedParse.isThisGame(r.ticker, it) } }
                        .mapNotNull { x -> GameData.delayed(x.id, delayS * 1000L) }
                me.proctor.shieldplayer.game.BetEvents.scored(betGamesBefore, c.liveGames, open).forEach { if (pending.size < 50) pending += me.proctor.shieldplayer.game.PanelEvent(now, it, null, due = true) }
                betGamesBefore = c.liveGames.associateBy { it.id }
            }
            delay(30_000)
        }
    }
    // The strip holds a scoring play for a minute, then goes quiet.
    LaunchedEffect(c.scoreEvent) {
        val e = c.scoreEvent ?: run { c.eventText = null; return@LaunchedEffect }
        c.eventText = me.proctor.shieldplayer.game.FantasyDiff.text(e, System.currentTimeMillis())
        delay(maxOf(0L, e.at + me.proctor.shieldplayer.game.FantasyDiff.HOLD_MS - System.currentTimeMillis()))
        c.eventText = null
    }
    // End of game: FINAL stays up a few minutes, then the panel closes itself.
    val shown = c.game?.let { g -> remember(tick, delayS, g.id) { GameData.delayed(g.id, delayS * 1000L) } }
    // Plays, Stats and Odds wait as long as the score does (M7).
    val shownSummary = c.game?.let { g -> remember(tick, delayS, g.id, summary) { GameData.delayedSummary(g, delayS * 1000L) } }
    // While nothing is old enough to show: a countdown that ends, or "No data from ESPN" (living-room test #4).
    LaunchedEffect(shown == null, c.open, c.game?.id, delayS) {
        val g = c.game ?: return@LaunchedEffect
        while (c.open && GameData.delayed(g.id, delayS * 1000L) == null) {
            c.holding = CompanionRules.holdingText(System.currentTimeMillis(), delayS * 1000L, GameData.oldestAt(g.id), GameData.failing(g.league))
            delay(1_000)
            tick++
        }
    }
    // 1.34.1: the delayed view moves on its own clock too. Without this it only moved when a poll landed, and after FINAL
    // the poll slows to 10 minutes, so the panel sat on the last 4th-quarter snapshot (living room, 2026-12-13).
    LaunchedEffect(tick, delayS, c.game?.id, c.open) {
        val g = c.game ?: return@LaunchedEffect
        if (!c.open) return@LaunchedEffect
        me.proctor.shieldplayer.game.DelayedWake.once({ GameData.nextChangeAt(g, delayS * 1000L) }, GameData.clock, { delay(it) }) { tick++ }
    }
    LaunchedEffect(shown?.final, c.open) { if (shown?.final == true && c.open) { delay(CompanionRules.CLOSE_AFTER_FINAL_MS); c.open = false } }
    if (UiProbe.on) androidx.compose.runtime.SideEffect { UiProbe.values["gc_open"] = "${c.open}" }
    // 1.19.1: Back steps out one level at a time (CompanionBack): the panel's top menu, then its content, then the
    // video, then closed; right after opening, one Back closes it. Menus over it (Options, feeds) have their own Back
    // and block this one. Never leaves the game.
    LaunchedEffect(c.open) { if (c.open) c.navigated = false }
    c.onBack = {
        val step = me.proctor.shieldplayer.game.CompanionBack.step(c.panelFocused, c.navigated, c.fullOn, c.zone, c.fz.zone, c.menuFromVideo)
        android.util.Log.i("CatsEye", "Companion Back: $step (focused=${c.panelFocused}, moved=${c.navigated}, full=${c.fullOn}, ${c.zone}/${c.fz.zone})") // state only
        when (step) {
            CompanionFocus.BackStep.CLOSE -> { c.open = false; c.zone = CompanionFocus.Zone.TABS; c.fz = c.fz.copy(zone = me.proctor.shieldplayer.game.FullFocus.Zone.VIDEO); onExitPanel() }
            CompanionFocus.BackStep.TO_VIDEO -> { c.zone = CompanionFocus.Zone.VIDEO; c.fz = c.fz.copy(zone = me.proctor.shieldplayer.game.FullFocus.Zone.VIDEO); onExitPanel() }
            CompanionFocus.BackStep.TO_CONTENT -> if (c.fullOn) c.fz = c.fz.copy(zone = me.proctor.shieldplayer.game.FullFocus.Zone.LEFT) else c.zone = CompanionFocus.Zone.CONTENT
        }
    }
    BackHandler(enabled = c.open && !blocked) { c.onBack() }

    LaunchedEffect(c.open) { if (!c.open) { c.panelFocused = false; c.zone = CompanionFocus.Zone.TABS; c.fz = me.proctor.shieldplayer.game.FullFocus.S(me.proctor.shieldplayer.game.FullFocus.Zone.VIDEO) } }
    // stadium: Menu in the panel (or Compact view / Full view) flips the style, remembered as the Settings choice.
    val setStyle: (Boolean) -> Unit = { toFull ->
        c.full = toFull
        prefs.setStyle(if (toFull) me.proctor.shieldplayer.game.CompanionStyle.FULL else me.proctor.shieldplayer.game.CompanionStyle.COMPACT)
        if (toFull) c.fz = me.proctor.shieldplayer.game.FullFocus.S(me.proctor.shieldplayer.game.FullFocus.Zone.TOP)
        else { c.tab = me.proctor.shieldplayer.game.CompanionTab.OPTIONS; c.zone = CompanionFocus.Zone.CONTENT; c.rowKey = "op-full"; c.row = 0 }
    }
    // "Which game?" takes focus as it opens (the list composes a frame later, so a few tries).
    val pickerUp = CompanionRules.pickerTakesFocus(c.open, c.game != null, c.choices.size, c.redZone, blocked)
    LaunchedEffect(pickerUp, c.choices.firstOrNull()?.id) {
        if (!pickerUp) return@LaunchedEffect
        c.zone = CompanionFocus.Zone.CONTENT; c.row = 0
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
    if (c.fullOn) c.game?.let { g ->
        FullCompanionPanel(c, g, shown, shownSummary, delayS, state.light,
            onDelay = { s -> delayS = s; prefs.setDelay(channel.streamId, s) },
            onCompact = { setStyle(false) }, onExitPanel = onExitPanel, tick = tick)
    } else if (c.open) androidx.compose.foundation.layout.BoxWithConstraints(Modifier.matchParentSize()) {
        val sq = me.proctor.shieldplayer.game.CompanionLayout.squeeze(maxWidth.value, maxHeight.value)
        val g = c.game
        // The bottom strip: score bug and the latest play, under the video.
        Box(Modifier.align(Alignment.BottomStart).width(sq.strip.w.dp).height(sq.strip.h.dp).background(theme.overlayPanel).probe("gc_strip")) {
            if (g != null) ScoreStrip(g, shown, c.holding, state.light,
                more = if (c.fantasy != null || (shown == null && g.state != "pre")) emptyList() else me.proctor.shieldplayer.game.GameStrip.compact(shown ?: g, shownSummary, java.util.TimeZone.getDefault()))
            else TvText(if (c.redZone) "RedZone · every game" else if (c.choices.isNotEmpty()) "Which game is this?" else if (unavailable) "Scores unavailable right now" else "Looking for the game…",
                Modifier.align(Alignment.CenterStart).padding(horizontal = 18.dp), size = 20.sp, color = Color.White)
        }
        // The right column: tabs and the selected tab's content, full height.
        Box(Modifier.align(Alignment.TopEnd).width(sq.column.w.dp).fillMaxHeight().background(theme.overlayPanel).probe("gc_column")) {
            CompanionColumn(state, c, shown, shownSummary, unavailable, delayS,
                onDelay = { s -> delayS = s; prefs.setDelay(channel.streamId, s) },
                onPick = { gm -> c.game = gm; c.choices = emptyList(); prefs.setPerGame(gm.id, true); prefs.setPick(channel.streamId, gm.id); c.full = prefs.style(maxMode) == me.proctor.shieldplayer.game.CompanionStyle.FULL; c.zone = CompanionFocus.Zone.TABS; c.tab = me.proctor.shieldplayer.game.CompanionTab.STATS },
                onChipOnly = { prefs.mode = CompanionMode.CHIP; c.game?.let { prefs.setPerGame(it.id, false) }; c.open = false; onExitPanel(); state.showToast("Game Companion: Score chip only") },
                onTurnOff = { prefs.mode = CompanionMode.OFF; c.open = false; onExitPanel(); state.showToast("Game Companion: Off") },
                onExitPanel = onExitPanel, onFull = { setStyle(true) })
        }
    }
}

/** A content row in the column: keyed by what it shows, so a new play never moves the highlight to another row. */
private class CRow(val key: String, val text: String, val color: Color? = null, val bold: Boolean = false,
                   val stat: Triple<String, String, String>? = null, val lines: Int = 3, val action: (() -> Unit)? = null)

@Composable
private fun CompanionColumn(state: AppState, c: CompanionState, shown: Game?, summary: Summary?, unavailable: Boolean, delayS: Int,
                            onDelay: (Int) -> Unit, onPick: (Game) -> Unit, onChipOnly: () -> Unit, onTurnOff: () -> Unit, onExitPanel: () -> Unit, onFull: () -> Unit = {}) {
    val t = theme
    val g = c.game
    val tabbed = g != null && !c.redZone
    val tabs = if (!tabbed) emptyList() else CompanionTab.of(fantasy = c.fantasy != null && g!!.league == League.NFL, betting = c.betting)
    if (tabbed && c.tab !in tabs) c.tab = CompanionTab.STATS
    val muted = t.textMuted
    fun lines(l: List<me.proctor.shieldplayer.game.PanelLine>) = l.map { x ->
        val k = x.kind
        CRow(x.key, x.text + (x.sub?.let { "\n$it" } ?: ""), when (k) {
            me.proctor.shieldplayer.game.PanelLine.Kind.HEAD, me.proctor.shieldplayer.game.PanelLine.Kind.ACCENT -> t.accent
            me.proctor.shieldplayer.game.PanelLine.Kind.LABEL -> Color.White
            me.proctor.shieldplayer.game.PanelLine.Kind.MUTED, me.proctor.shieldplayer.game.PanelLine.Kind.NOTE -> t.textMuted
            me.proctor.shieldplayer.game.PanelLine.Kind.ROW -> null
        }, bold = k == me.proctor.shieldplayer.game.PanelLine.Kind.HEAD || k == me.proctor.shieldplayer.game.PanelLine.Kind.LABEL, lines = if (x.sub != null) 4 else 3)
    }
    val rows: List<CRow> = when {
        c.redZone -> me.proctor.shieldplayer.game.CompanionText.redZoneOrder(c.choices) { GameData.delayed(it.id, delayS * 1000L) }.take(16).map { x ->
            CRow("rz${x.id}", me.proctor.shieldplayer.game.CompanionText.redZoneRow(x, GameData.delayed(x.id, delayS * 1000L)))
        }.ifEmpty { listOf(CRow("rz-none", if (unavailable) "Scores unavailable right now" else "Loading scores…", muted)) }
        g == null && c.choices.isNotEmpty() -> c.choices.map { x -> CRow("pick${x.id}", me.proctor.shieldplayer.game.CompanionText.heldPickerLabel(x, GameData.delayed(x.id, delayS * 1000L), java.util.TimeZone.getDefault()), action = { onPick(x) }) }
        g == null -> listOf(CRow("none", if (unavailable) "Scores unavailable right now" else "No game found for this channel", muted))
        else -> when (c.tab) {
            CompanionTab.STATS -> summary?.stats.orEmpty().take(16).map { CRow("st${it.label}", it.label, stat = Triple(it.away, it.label, it.home)) }
                .let { l -> if (l.isEmpty()) listOfNotNull(
                    // An honest state (living-room test #4: "No stats yet" in the 4th quarter): before the start there
                    // are none yet; once it's on, either they're still on the way or ESPN has none for this game.
                    CRow("st-none", when { shown == null && g.state != "pre" -> c.holding; g.state == "pre" -> "No stats before the start"
                        summary == null && !GameData.summaryFailing(g) -> "Loading stats…"; else -> "Couldn't find stats for this game" }, muted, lines = 2),
                    if (g.state != "pre") CRow("st-pick", "Pick game", action = { c.pickAgain++ }) else null) else listOf(CRow("st-head", "", bold = true, stat = Triple(g.away.abbr, "", g.home.abbr))) + l }
            CompanionTab.PLAYS -> summary?.plays.orEmpty().take(15).map { p -> CRow("pl${p.period}|${p.clock}|${p.text.take(40)}", listOfNotNull(p.clock, p.text).joinToString("  "), if (p.scoring) t.accent else null, lines = 4) }
                .ifEmpty { listOf(CRow("pl-none", "No plays yet", muted)) }
            // 1.23: one list (the owner's order): their bets on this game, their bets on other live games, this game's lines.
            CompanionTab.BETS -> lines((if (shown == null && g.state != "pre") me.proctor.shieldplayer.game.BetsPlan.held(c.holding)
                else me.proctor.shieldplayer.game.BetsPlan.lines(g, me.proctor.shieldplayer.game.BetsPlan.shownOdds(c.betting, g, shown, summary), c.bets, c.liveGames, c.hub)).map { it.panel() })
            CompanionTab.BOX -> {
                val s = shown
                if (s == null) listOf(CRow("bx-wait", c.holding, muted, lines = 2), CRow("bx-pick", "Pick game", action = { c.pickAgain++ }))
                else listOfNotNull(
                    if (s.final) CRow("bx-final", "FINAL", t.accent, bold = true) else null,
                    s.away.record?.let { CRow("bx-ra", "${s.away.abbr}  $it") }, s.home.record?.let { CRow("bx-rh", "${s.home.abbr}  $it") },
                    s.broadcast?.let { CRow("bx-tv", "On $it", muted) },
                    s.lastPlay?.let { CRow("bx-last", it, lines = 6) })
            }
            // 1.23: the matchup, then ALL their starters: playing now, yet to play, done; bye and out muted.
            CompanionTab.FANTASY -> lines(me.proctor.shieldplayer.game.FantasyLines.of(c.fantasy, c.week, g, c.eventText, java.util.TimeZone.getDefault()))
            CompanionTab.OPTIONS -> listOf(
                CRow("op-delay", "Panel delay $delayS s", bold = true),
                CRow("op-slower", "Panel ahead of the game? Slower", action = { onDelay(CompanionRules.slower(delayS)) }),
                CRow("op-faster", "Panel behind it? Faster", action = { onDelay(CompanionRules.faster(delayS)) }),
                CRow("op-full", "Full view", action = onFull),
                CRow("op-games", "Other games", action = { c.onOtherGames() }),
                CRow("op-pick", "Pick game", action = { c.pickAgain++ }),
                CRow("op-chip", "Score chip only", action = onChipOnly),
                CRow("op-off", "Turn off Game Companion", action = onTurnOff))
        }
    }
    // Refreshes never move the highlight: the row with the same key keeps it (spec.md gc-fix focus model).
    // 1.22.3: ESPN repeats plays ("END QUARTER 2", a play re-listed after a penalty), so keys are made unique
    // here; a duplicate key crashed the LazyColumn (living room, 12/6).
    val keys = CompanionFocus.uniqueKeys(rows.map { it.key })
    val row = CompanionFocus.keepRow(c.rowKey, c.row, keys)
    if (row != c.row) c.row = row
    c.rowKey = keys.getOrNull(row)
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val inContent = c.panelFocused && c.zone == CompanionFocus.Zone.CONTENT
    if (UiProbe.on) androidx.compose.runtime.SideEffect { UiProbe.values["gc"] = "${c.zone}|${c.tab}|${c.row}|${c.rowKey}|focused=${c.panelFocused}" }
    LaunchedEffect(c.row, inContent) { if (inContent) { val vis = list.layoutInfo.visibleItemsInfo; if (vis.none { it.index == c.row } || vis.lastOrNull()?.index == c.row) list.animateScrollToItem(maxOf(0, c.row - 1)) } }
    LaunchedEffect(c.tab) { list.scrollToItem(0) }
    fun mapKey(k: Key): CompanionFocus.Key = when (k) {
        Key.DirectionUp -> CompanionFocus.Key.UP; Key.DirectionDown -> CompanionFocus.Key.DOWN; Key.DirectionLeft -> CompanionFocus.Key.LEFT
        Key.DirectionRight -> CompanionFocus.Key.RIGHT; Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> CompanionFocus.Key.OK; else -> CompanionFocus.Key.OTHER
    }
    Column(Modifier.fillMaxSize().padding(top = 18.dp, bottom = 12.dp)
        .focusRequester(c.panelFocus)
        .onFocusChanged { c.panelFocused = it.isFocused; if (it.isFocused && c.zone == CompanionFocus.Zone.VIDEO) c.zone = if (tabbed) CompanionFocus.Zone.TABS else CompanionFocus.Zone.CONTENT }
        .focusable()
        .a11y("Game Companion: ${if (tabbed) c.tab.label else "games"}")
        .onKeyEvent { ev ->
            // stadium: Menu in the panel switches to Full (the player's own Menu picker still opens from the video).
            if (ev.key == Key.Menu && tabbed) { if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0) onFull(); return@onKeyEvent true }
            if (c.backKey(ev)) return@onKeyEvent true
            val k = mapKey(ev.key)
            if (k == CompanionFocus.Key.OTHER) return@onKeyEvent false // channel keys, media keys and digits stay the player's
            // The panel owns the D-pad and OK, down and up. OK acts on its key-up, and only for a tap (c.okKey).
            if (k == CompanionFocus.Key.OK) { if (!ev.nativeKeyEvent.let { e -> c.okKey(ev.type == KeyEventType.KeyDown, e.downTime, e.eventTime, e.repeatCount, e.isLongPress) }) return@onKeyEvent true }
            else if (ev.type != KeyEventType.KeyDown) return@onKeyEvent true
            if (k != CompanionFocus.Key.OK) c.navigated = true // arrows only: a stray OK (the one that opened the panel) isn't a move
            val zone0 = if (!tabbed && c.zone == CompanionFocus.Zone.TABS) CompanionFocus.Zone.CONTENT else c.zone
            val (n, eff) = CompanionFocus.press(CompanionFocus.S(zone0, tabs.indexOf(c.tab).coerceAtLeast(0), c.row), k, tabs.size, rows.size, tabbed)
            if (n.zone == CompanionFocus.Zone.TABS && zone0 != CompanionFocus.Zone.TABS) c.menuFromVideo = zone0 == CompanionFocus.Zone.VIDEO
            c.zone = n.zone
            if (tabbed) tabs.getOrNull(n.tab)?.let { if (it != c.tab) { c.tab = it; c.rowKey = null } }
            if (n.row != c.row) { c.row = n.row; c.rowKey = keys.getOrNull(n.row) }
            when (eff) {
                CompanionFocus.Effect.TO_VIDEO -> onExitPanel()
                CompanionFocus.Effect.ACTIVATE -> rows.getOrNull(c.row)?.action?.invoke()
                else -> {}
            }
            true
        }) {
        if (tabbed) {
            // All tabs at once, no sideways scroll: two compact rows (Stats Plays Odds / Fantasy Box ⋯), each 34 dp.
            Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp).probe("gc_tabs"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                CompanionTab.rows(tabs).forEach { line ->
                    Row(Modifier.fillMaxWidth().height(me.proctor.shieldplayer.game.CompanionLayout.TAB_H_DP.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        line.forEach { x ->
                            val sel = x == c.tab
                            val focusedTab = sel && c.panelFocused && c.zone == CompanionFocus.Zone.TABS
                            val icon = x == CompanionTab.OPTIONS
                            // 1.20 minimal pass: plain text tabs with an accent underline on the selected one, like the top nav
                            // (were filled pills); the focused tab keeps a solid highlight so focus is always visible.
                            Box(Modifier.fillMaxHeight().let { if (icon) it.width(40.dp) else it.weight(1f) }.clip(RoundedCornerShape(8.dp))
                                .background(if (focusedTab) Color.White else Color.Transparent)
                                .drawBehind { if (sel && !focusedTab) drawRect(t.accent, topLeft = androidx.compose.ui.geometry.Offset(size.width * 0.2f, size.height - 3.dp.toPx()), size = androidx.compose.ui.geometry.Size(size.width * 0.6f, 3.dp.toPx())) }
                                .a11y(if (icon) "Options" else x.label), contentAlignment = Alignment.Center) {
                                TvText(x.label, size = if (icon) 20.sp else 16.sp, color = if (focusedTab) Color.Black else if (sel) Color.White else muted, weight = if (sel) t.titleWeight else t.bodyWeight)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(1.dp).background(t.panelBorder))
        }
        // 1.20 (owner found the tab row "by accident"): for 4 s after focus comes into the panel, one quiet line says
        // where the tabs are and what Back does. No new chrome: it sits in the content's top space and then goes.
        var hintOn by remember { mutableStateOf(false) }
        LaunchedEffect(c.panelFocused) { hintOn = c.panelFocused && tabbed; if (hintOn) { delay(4_000); hintOn = false } }
        if (hintOn) TvText("\u25B2 Tabs at the top  \u00B7  Back steps out", Modifier.padding(horizontal = 12.dp, vertical = 2.dp).probe("gc_hint"), size = 16.sp, color = muted, maxLines = 1)
        LazyColumn(state = list, userScrollEnabled = false, modifier = Modifier.fillMaxSize().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(rows.size, key = { keys[it] }) { i ->
                val r = rows[i]
                val hl = inContent && i == c.row
                Box(Modifier.fillMaxWidth().padding(horizontal = 6.dp).clip(RoundedCornerShape(8.dp))
                    .background(if (hl) (if (r.action != null) Color.White else Color.White.copy(alpha = 0.16f)) else Color.Transparent)
                    .padding(horizontal = 6.dp, vertical = 5.dp)) {
                    val col = if (hl && r.action != null) Color.Black else r.color ?: Color.White
                    val st = r.stat
                    // Label left, values right on one line; a label too long for that gets its own line above them.
                    if (st != null) {
                        val w = if (r.bold) t.titleWeight else t.bodyWeight
                        if (st.second.length <= 13) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            TvText(st.second, Modifier.weight(1f), size = 16.sp, color = if (hl) col else muted, maxLines = 1)
                            TvText(st.first, Modifier.width(44.dp), size = 18.sp, color = col, weight = w)
                            TvText(st.third, Modifier.width(44.dp), size = 18.sp, color = col, weight = w)
                        } else Column(Modifier.fillMaxWidth()) {
                            TvText(st.second, size = 16.sp, color = if (hl) col else muted, maxLines = 1)
                            Row(Modifier.fillMaxWidth()) {
                                Spacer(Modifier.weight(1f))
                                TvText(st.first, Modifier.width(44.dp), size = 18.sp, color = col, weight = w)
                                TvText(st.third, Modifier.width(44.dp), size = 18.sp, color = col, weight = w)
                            }
                        }
                    } else TvText(r.text, size = 16.sp, color = col, weight = if (r.bold) t.titleWeight else t.bodyWeight, maxLines = r.lines)
                }
            }
        }
    }
}

/** The bottom strip: logos (not in Light mode), score, clock and quarter, possession and down and distance; then the latest play. */
@Composable
private fun ScoreStrip(g: Game, shown: Game?, holding: String, light: Boolean, more: List<String> = emptyList()) {
    val t = theme
    val s = shown ?: g
    val hidden = shown == null && g.state != "pre"
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 6.dp), verticalArrangement = Arrangement.Center) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TeamScore(s.away, if (hidden) "-" else s.away.score, light, s.possession == s.away.abbr)
            Spacer(Modifier.width(14.dp))
            TeamScore(s.home, if (hidden) "-" else s.home.score, light, s.possession == s.home.abbr)
            Spacer(Modifier.width(18.dp))
            TvText(if (hidden) holding else s.detail, size = 20.sp, color = if (s.live) t.accent else t.textMuted, weight = t.titleWeight)
            if (!hidden) s.downDistance?.let { Spacer(Modifier.width(18.dp)); TvText(it, size = 20.sp, color = Color.White) }
        }
        val play = if (hidden) null else s.lastPlay
        Spacer(Modifier.height(4.dp))
        // 1.46: without fantasy, the leaders under the play; before the start and after the end, in its place.
        if (more.isNotEmpty() && (s.state != "in" || hidden)) more.take(2).forEachIndexed { i, x -> TvText(x, Modifier.probe("gc_more$i"), size = 18.sp, color = Color.White.copy(alpha = 0.85f), maxLines = 1) }
        else TvText(play ?: (if (s.final) "Final" else s.broadcast?.let { "On $it" } ?: " "), size = 20.sp, color = Color.White.copy(alpha = 0.85f), maxLines = if (more.isEmpty()) 2 else 1)
        if (s.state == "in" && !hidden) more.take(2).forEachIndexed { i, x -> TvText(x, Modifier.probe("gc_more$i"), size = 16.sp, color = t.textMuted, maxLines = 1) }
    }
}

@Composable
private fun TeamScore(team: GameTeam, score: String?, light: Boolean, ball: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (!light) rememberImage(team.logo, ImgSpec.LOGO)?.let { Image(it, null, Modifier.size(28.dp)); Spacer(Modifier.width(6.dp)) }
        TitleText("${team.abbr} ${score ?: ""}", size = TvType.rowTitle, color = Color.White)
        if (ball) TvText(" \u25C0", size = 16.sp, color = theme.accent) // possession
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
    // stadium: Companion style. Full is the U around the video, Compact the L, Chip only never opens a panel by itself.
    val maxMode = remember { maxDisplayModeWidth(ctx) }
    var style by remember { mutableStateOf(prefs.style(maxMode)) }
    TvText("Companion style", color = theme.textMuted, modifier = Modifier.padding(start = Dims.gutter, top = 14.dp))
    LazyRow(Modifier.padding(start = Dims.gutter, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(me.proctor.shieldplayer.game.CompanionStyle.entries.toList()) { st ->
            PillButton(st.label, selected = st == style, onClick = { style = st; prefs.setStyle(st); state.showToast("Companion style: ${st.label}") })
        }
    }
    // 1.23 (owner): US channels lead for US-league games (Sports Now, Your Teams, game switching, Other games). Their
    // own feed pick for a game still wins. On by default: a 50 fps feed judders on a 60 Hz TV.
    var preferUs by remember { mutableStateOf(me.proctor.shieldplayer.Prefs.preferUsSports(ctx)) }
    TvText("Prefer US channels for US sports", color = theme.textMuted, modifier = Modifier.padding(start = Dims.gutter, top = 14.dp))
    LazyRow(Modifier.padding(start = Dims.gutter, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(listOf(true, false)) { on ->
            PillButton(if (on) "On" else "Off", selected = on == preferUs, onClick = {
                preferUs = on; me.proctor.shieldplayer.Prefs.setPreferUsSports(ctx, on)
                state.showToast("Prefer US channels for US sports: ${if (on) "On" else "Off"}")
            })
        }
    }
}

/** 1.46: Betting on this TV, Off or Lines. One pill per [Betting], so a later choice needs only its entry. */
@Composable
fun BettingSettings(state: AppState) {
    SectionTitle("Betting on this TV", Modifier.padding(start = Dims.gutter, top = 28.dp))
    TvText("Off hides it everywhere. Lines shows spreads and other betting lines beside a game.", color = theme.textMuted, maxLines = 2,
        modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 6.dp))
    PillRow(Modifier.padding(start = Dims.gutter, top = 12.dp).probe("betting_row"), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        me.proctor.shieldplayer.game.Betting.entries.forEach { b ->
            PillButton(b.label, selected = b == state.betting, onClick = { state.chooseBetting(b); state.showToast("Betting on this TV: ${b.label}") })
        }
    }
}

/** The widest mode this TV's display offers (3840 on a 4K TV), 0 when unknown. */
fun maxDisplayModeWidth(ctx: android.content.Context): Int = runCatching {
    val d = (ctx.getSystemService(android.content.Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager).getDisplay(android.view.Display.DEFAULT_DISPLAY)
    d.supportedModes.maxOf { maxOf(it.physicalWidth, it.physicalHeight) }
}.getOrDefault(0)

private const val NO_ANSWER_MS = 20_000L
/**
 * A Your Teams card's game ([TeamCard]): the score and clock as that channel's picture has them, or the game to come. 1.49.2: it looks
 * again the moment the next snapshot is due, and once the game is over there the row is worked out again without it.
 */
@Composable
fun teamCard(state: me.proctor.shieldplayer.AppState, teamKey: String, item: me.proctor.shieldplayer.SportsItem): me.proctor.shieldplayer.game.TeamCard.Shown {
    val none = me.proctor.shieldplayer.game.TeamCard.Shown(null)
    val league = League.ofTeamKey(teamKey) ?: return none
    val display = me.proctor.shieldplayer.sync.Teams.ALL[teamKey]?.substringBefore(" (") ?: return none
    var shown by remember(teamKey, item) { mutableStateOf(none.copy(known = me.proctor.shieldplayer.preview.Preview.active || GameData.loaded(league))) }
    TrackForeground()
    LaunchedEffect(teamKey, item) {
        var readAt = 0L; var told = false
        // With no answer for this long the guide's word is all there is, as before (a TV that just woke has its Wi-Fi back by then).
        launch { delay(NO_ANSWER_MS); if (!shown.known) shown = shown.copy(known = true) }; val from = GameData.clock()
        while (true) {
            if (GameData.clock() >= readAt) {
                withContext(Dispatchers.IO) { GameData.scoreboard(league, 30_000) }
                readAt = GameData.clock()
            }
            val delayMs = state.panelDelayMs(item.channel)
            val now = withContext(Dispatchers.Default) { me.proctor.shieldplayer.game.TeamCard.shown(item, display, GameData.scoreboardRead(league), delayMs) }.copy(known = shown.known || GameData.loaded(league) || GameData.clock() - from >= NO_ANSWER_MS)
            shown = now
            if (!now.over) told = false else if (!told && GameData.foreground) { told = true; state.sportsKick() }
            if (readAt <= GameData.clock()) readAt += maxOf(CompanionRules.refreshMs(now.game?.live == true, false), GameData.retryInMs(league))
            val due = now.game?.let { GameData.nextChangeAt(it, delayMs) }?.let { it + me.proctor.shieldplayer.game.DelayedWake.MARGIN_MS } ?: Long.MAX_VALUE
            delay((minOf(readAt, due) - GameData.clock()).coerceIn(me.proctor.shieldplayer.game.DelayedWake.MARGIN_MS, 60_000L))
        }
    }
    return shown
}

/**
 * 1.36 multiview: the engines' poll loops, the board warmer and the fantasy and bets feeds, for as long as two games
 * are up (panel open or not). Each engine's loop restarts at once when its tile tunes. Foreground only; every loop
 * catches per pass (periodic-work rule 3).
 */
@Composable
fun MultiviewPollers(state: AppState, mv: MultiviewUi, c: CompanionState) {
    TrackForeground()
    // (The board warmer runs from the player, from the tile picker's opening to the last tile closing: QA S2.)
    for (e in mv.engines) LaunchedEffect(mv, e, e.tuneSeq) {
        while (true) {
            val d = if (GameData.foreground) withContext(Dispatchers.IO) { me.proctor.shieldplayer.catchingNotCancel { e.step() }.getOrNull() } else null
            delay(d ?: CompanionEngine.IDLE_MS)
        }
    }
    // 1.34.1 port: each engine also wakes when its delayed view next moves (a snapshot comes due), so a tile's score bug
    // and the panel bound to it reach FINAL at the delay, not at the next poll (10 minutes after FINAL), and a swap
    // never rebinds the panel to a stale view. Keyed on tick: each wake bumps it, and this runs again for the next one.
    for (e in mv.engines) LaunchedEffect(mv, e, e.tick, e.delayS, e.game?.id) { e.wake { delay(it) } }
    // Fantasy and Bets every 30 s while two games are up. Events are tagged by game and wait their own game's delay
    // (GameEvents); nothing here is keyed on which tile is heard, so a swap never resets it (second opinion 12).
    LaunchedEffect(mv) {
        val sync = state.sync
        var fanBefore: me.proctor.shieldplayer.game.FeedView<me.proctor.shieldplayer.game.FantasyRow>? = null
        var betsBefore: me.proctor.shieldplayer.game.FeedView<me.proctor.shieldplayer.game.BetRow>? = null
        var betGamesBefore = emptyMap<String, Game>()
        while (true) {
            if (GameData.foreground) me.proctor.shieldplayer.catchingNotCancel {
                val tiles = mv.engines.mapNotNull { it.game }
                fun delayOf(id: String?): Long = mv.delayOf(id)
                val fan = withContext(Dispatchers.IO) { me.proctor.shieldplayer.game.FeedParse.fantasy(sync.feed("fantasy")) }
                val now = System.currentTimeMillis()
                if (fan != null && (fan.rows != fanBefore?.rows || fan.matchup != fanBefore?.matchup))
                    me.proctor.shieldplayer.game.FantasyDiff.events(fanBefore, fan, now).forEach { ev ->
                        val id = me.proctor.shieldplayer.game.EventTags.fantasyGame(ev, fan, tiles)
                        mv.events.add(id, now, me.proctor.shieldplayer.game.FantasyDiff.line(ev), ev)
                    }
                if (fan != null) fanBefore = fan
                val bets = withContext(Dispatchers.IO) { me.proctor.shieldplayer.game.FeedParse.bets(sync.feed("bets")) }
                // A settled bet gives away a result: untagged, so it waits the longer of the two delays.
                me.proctor.shieldplayer.game.BetEvents.settled(betsBefore, bets).forEach { mv.events.add(null, now, it, null) }
                if (bets != null) betsBefore = bets
                val week = if (fan != null && tiles.any { it.league == League.NFL }) withContext(Dispatchers.IO) { GameData.scoreboard(League.NFL, 60_000) } else null
                // QA S3: kept as they arrive; the tabs show them at the heard tile's delay (the 1 s loop below).
                mv.feeds.add(now, fan, bets, week)
                val open = bets?.rows.orEmpty().filter { me.proctor.shieldplayer.game.BetsPlan.open(it) }
                val leagues = open.mapNotNull { me.proctor.shieldplayer.game.BetsPlan.leagueOf(it.ticker) }.toSet()
                // As the TV shows them: each game at its own tile's delay, any other at the longer one.
                val live = if (open.isEmpty() || leagues.isEmpty()) emptyList()
                    else withContext(Dispatchers.IO) { GameData.allToday(leagues) }
                        .filter { it.live && open.any { r -> me.proctor.shieldplayer.game.FeedParse.isThisGame(r.ticker, it) } }
                        .mapNotNull { x -> GameData.delayed(x.id, delayOf(x.id).takeIf { tiles.any { t -> t.id == x.id } } ?: delayOf(null)) }
                c.liveGames = live
                // Already delayed views: due now, tagged by game.
                me.proctor.shieldplayer.game.BetEvents.scored(betGamesBefore, live, open).forEachIndexed { _, text ->
                    val id = live.firstOrNull { g -> text.contains(g.home.abbr) || text.contains(g.away.abbr) }?.id
                    mv.events.add(id, now - delayOf(id), text, null) // an already delayed view: due now
                }
                betGamesBefore = live.associateBy { it.id }
            }
            delay(30_000)
        }
    }
    // Once a second: the events now due for the heard game go to the Fantasy tab's line; the idle guard.
    LaunchedEffect(mv) {
        while (true) {
            val now = System.currentTimeMillis()
            mv.events.take(now, mv.heardEngine.game?.id, mv::delayOf).forEach { ev -> ev.score?.let { c.scoreEvent = it.copy(at = now) } }
            // Re-review S: Fantasy, Bets and the week's board cover both games, so they wait the LONGER tile delay.
            val d = mv.delayOf(null)
            c.fantasy = mv.feeds.fantasy(now, d); c.bets = mv.feeds.bets(now, d); c.week = mv.feeds.week(now, d).orEmpty()
            mv.engines.forEach { e -> if (e.holding() != null) e.bump() } // each tile's countdown ticks
            delay(1_000)
        }
    }
}

/**
 * 1.36 multiview: the Compact L bound to the heard tile's engine (Full isn't offered with two games). The column is
 * as tall as the big video (416 of 540 dp) and the strip runs under it; the inset sits in the corner they leave.
 * Nothing here is keyed on the channel: a swap rebinds it to the other engine, whose data is already warm.
 */
@Composable
fun BoxScope.MultiviewCompanionLayer(state: AppState, c: CompanionState, mv: MultiviewUi, blocked: Boolean, onClose: () -> Unit, onExitPanel: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { CompanionPrefs(ctx) }
    val e = mv.heardEngine
    @Suppress("UNUSED_EXPRESSION") e.tick
    val g = e.game
    // The panel's game is the heard engine's; set here as well as at the swap, for a match that lands later.
    LaunchedEffect(e, g?.id, e.choices) { c.game = g; c.choices = e.choices; c.redZone = false; c.full = false }
    val shown = e.shown()
    val shownSummary = e.shownSummary()
    c.holding = e.holding() ?: "Loading scores…"
    // The honest countdown, only while nothing is old enough (a fresh tune within its delay).
    LaunchedEffect(e, shown == null, g?.id) { while (g != null && e.shown() == null && g.state != "pre") { delay(1_000); e.bump() } }
    LaunchedEffect(c.scoreEvent) {
        val ev = c.scoreEvent ?: run { c.eventText = null; return@LaunchedEffect }
        c.eventText = me.proctor.shieldplayer.game.FantasyDiff.text(ev, System.currentTimeMillis())
        delay(maxOf(0L, ev.at + me.proctor.shieldplayer.game.FantasyDiff.HOLD_MS - System.currentTimeMillis()))
        c.eventText = null
    }
    // The panel owns the D-pad from the first press (living-room test #5).
    LaunchedEffect(c.open, blocked) {
        if (!c.open || blocked) return@LaunchedEffect
        repeat(10) { if (c.panelFocused || c.focusPanel()) return@LaunchedEffect; delay(50) }
    }
    LaunchedEffect(c.open) { if (c.open) c.navigated = false }
    c.onBack = {
        when (me.proctor.shieldplayer.game.CompanionBack.step(c.panelFocused, c.navigated, false, c.zone, c.fz.zone, c.menuFromVideo)) {
            CompanionFocus.BackStep.CLOSE -> { c.zone = CompanionFocus.Zone.TABS; onClose() }
            CompanionFocus.BackStep.TO_VIDEO -> { c.zone = CompanionFocus.Zone.VIDEO; onExitPanel() }
            CompanionFocus.BackStep.TO_CONTENT -> c.zone = CompanionFocus.Zone.CONTENT
        }
    }
    BackHandler(enabled = c.open && !blocked) { c.onBack() }
    // Swap-to-drawn (spec target p95 <= 500 ms): the first frame after a swap's recomposition stamps the time, and
    // whether that frame had to show a hold (it must not, for a warm tile).
    LaunchedEffect(mv.swapSeq) {
        if (mv.swapSeq == 0 || mv.swapAt == 0L) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        val ms = android.os.SystemClock.uptimeMillis() - mv.swapAt
        val held = mv.heardEngine.game != null && mv.heardEngine.holding() != null
        val fresh = held && System.currentTimeMillis() - mv.heardEngine.tunedAt < mv.heardEngine.delayS * 1000L
        MultiviewHooks.record(ms, held && !fresh)
        if (UiProbe.on) UiProbe.values["mv_swap"] = "$ms|held=$held|fresh=$fresh"
        // QA N1: an unmatched panel ("Which game is this?", "Looking for the game…") or no delayed plays count too.
        val he = mv.heardEngine
        val matched = he.game != null
        val summaryOk = he.game == null || he.game?.state == "pre" || he.shownSummary() != null
        android.util.Log.i("CatsEyeMv", "swap_drawn ms=$ms held=$held fresh=$fresh tile=${he.tile} open=${c.open} espn_calls=${GameData.calls} matched=$matched summary=$summaryOk") // timing and counts only
    }
    if (!c.open) return
    BoxWithConstraintsBox(Modifier.matchParentSize()) { w, h ->
        val l = me.proctor.shieldplayer.MultiviewLayout.l(w, h)
        Box(Modifier.align(Alignment.TopStart).padding(top = l.strip.y.dp).width(l.strip.w.dp).height(l.strip.h.dp).background(theme.overlayPanel).probe("gc_strip")) {
            // The heard game on top; the other game's line (D1) and the swap hint (D2) along the bottom, above the
            // 27 dp bottom safe area.
            Box(Modifier.align(Alignment.TopStart).fillMaxWidth().height(70.dp)) {
                if (g != null) ScoreStrip(g, shown, c.holding, state.light)
                else TvText(if (e.choices.isNotEmpty()) "Which game is this?" else if (e.unavailable) "Scores unavailable right now" else "Looking for the game…",
                    Modifier.align(Alignment.CenterStart).padding(horizontal = 18.dp), size = 20.sp, color = Color.White)
            }
            MultiviewOtherLine(mv, Modifier.align(Alignment.BottomEnd).padding(end = 18.dp, bottom = 27.dp).probe("mv_other_line"))
        }
        Box(Modifier.align(Alignment.TopStart).padding(start = l.column.x.dp).width(l.column.w.dp).height(l.column.h.dp).background(theme.overlayPanel).probe("gc_column")) {
            CompanionColumn(state, c, shown, shownSummary, e.unavailable, e.delayS,
                onDelay = { s -> e.setDelay(s); e.streamId?.let { prefs.setDelay(it, s) } },
                onPick = { gm -> e.pickGame(gm); c.game = gm; c.choices = emptyList(); prefs.setPerGame(gm.id, true); e.streamId?.let { prefs.setPick(it, gm.id) }; c.zone = CompanionFocus.Zone.TABS; c.tab = me.proctor.shieldplayer.game.CompanionTab.STATS },
                onChipOnly = { onClose(); state.showToast("Score chip: one game on screen only") },
                onTurnOff = { prefs.mode = CompanionMode.OFF; onClose(); state.showToast("Game Companion: Off") },
                onExitPanel = onExitPanel, onFull = { state.showToast("Full view needs one game on screen.") })
        }
    }
}

/** A Box that hands its content its size in dp. */
@Composable
private fun BoxWithConstraintsBox(modifier: Modifier, content: @Composable BoxScope.(Float, Float) -> Unit) =
    androidx.compose.foundation.layout.BoxWithConstraints(modifier) { content(maxWidth.value, maxHeight.value) }
