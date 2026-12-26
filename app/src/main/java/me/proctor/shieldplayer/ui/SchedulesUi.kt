package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.BrowseRow
import me.proctor.shieldplayer.BrowseUi
import me.proctor.shieldplayer.ImgSpec
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.TeamMatch
import me.proctor.shieldplayer.game.F1Parse
import me.proctor.shieldplayer.game.F1Weekend
import me.proctor.shieldplayer.game.Fixture
import me.proctor.shieldplayer.game.HouseTeam
import me.proctor.shieldplayer.game.LeaderCat
import me.proctor.shieldplayer.game.LeagueSchedule
import me.proctor.shieldplayer.game.LiveLink
import me.proctor.shieldplayer.game.Loaded
import me.proctor.shieldplayer.game.SchedTime
import me.proctor.shieldplayer.game.ScheduleData
import me.proctor.shieldplayer.game.SideTeam
import me.proctor.shieldplayer.game.SportLeague
import me.proctor.shieldplayer.game.StandGroup
import me.proctor.shieldplayer.rememberImage
import me.proctor.shieldplayer.rememberImageResult
import me.proctor.shieldplayer.guide.ImageRules
import me.proctor.shieldplayer.game.StatLeader
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.sp
import java.time.ZoneId

/** Coming Up cards are wider than a channel card so "Tomorrow 11:00 AM" fits whole at 20 sp bold. */
val UP_CARD_W = 250.dp

/** What Live's top panel says while a Coming Up or Leagues card has focus (those aren't tiles). */
data class SchedInfo(val kicker: String, val title: String, val line: String, val lineAccent: Boolean = false)

/**
 * 1.31: Live's Coming Up and Leagues rows, and the league pages (docs/design/spec.md "1.31"). Sizes on the 960 x 540
 * canvas: cards are a channel card's 205 x 115 with a two-line label under Coming Up's; text is 20 sp or more.
 */
object SchedUi {
    var info by mutableStateOf<SchedInfo?>(null)

    /** ESPN's league logos (dark-background variants), all on a.espncdn.com like team logos. */
    fun leagueLogo(l: SportLeague): String? = me.proctor.shieldplayer.game.EspnScores.logo(leagueLogoSource(l))
    private fun leagueLogoSource(l: SportLeague): String = when (l) {
        SportLeague.EPL -> "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/23.png"
        SportLeague.CFB -> "https://a.espncdn.com/redesign/assets/img/icons/NCAASports_Football.png"
        else -> "https://a.espncdn.com/i/teamlogos/leagues/500-dark/${l.key}.png"
    }

    /** The household's team keys in a league (college football reads the "ncaa" keys). */
    fun teamKeys(state: AppState, l: SportLeague): List<String> {
        val prefix = when (l) { SportLeague.NFL -> "nfl"; SportLeague.NBA -> "nba"; SportLeague.MLB -> "mlb"; SportLeague.NHL -> "nhl"; SportLeague.CFB -> "ncaa"; else -> return emptyList() }
        return me.proctor.shieldplayer.sync.Teams.selected(state.sync.store).filter { it.substringBefore('.') == prefix }
    }

    /** Is this team one of the viewer's? By ESPN abbreviation, college id, or the team's nickname. */
    fun mine(keys: List<String>, l: SportLeague, id: String, abbr: String, name: String): Boolean = keys.any { k ->
        val a = k.substringAfter('.')
        if (l == SportLeague.CFB) HouseTeam.collegeIds[a] == id
        else a.equals(abbr, true) || TeamMatch.words(k, me.proctor.shieldplayer.sync.Teams.ALL[k]).any { w -> name.equals(w, true) || name.endsWith(" $w", true) }
    }

    /** A schedule card's live state this minute: phase, Sports Now's card when it's on, ESPN's score line. */
    data class CardLive(val phase: LiveLink.Phase, val card: me.proctor.shieldplayer.SportsCard?, val score: String?) {
        val action get() = LiveLink.action(phase, card != null)
    }

    fun live(state: AppState, f: Fixture, nowMs: Long): CardLive {
        val board = state.liveBoard.game(f)
        val ph = LiveLink.phase(f, nowMs, board)
        return CardLive(ph, if (ph == LiveLink.Phase.LIVE) LiveLink.cardFor(f, state.liveBoard.cards) else null, LiveLink.scoreLine(board))
    }

    /** 1.42: does OK on this game ask "Go to the channel now or set a reminder"? */
    fun asks(l: CardLive, startMs: Long, timeKnown: Boolean, nowMs: Long) = me.proctor.shieldplayer.game.PregameChannel.offered(l.phase, startMs, timeKnown, nowMs)

    /** Gives a card or row focus back once the choice has closed, until it really has it (up to a second). */
    suspend fun giveBack(req: FocusRequester, has: () -> Boolean) {
        val until = System.currentTimeMillis() + 1_000
        while (!has() && System.currentTimeMillis() < until) { withFrameNanos { }; runCatching { req.requestFocus() } }
    }

    /** OK on a schedule card: [remind] before it starts, tune while it's on, a toast when no channel has it, nothing after. */
    fun ok(state: AppState, l: CardLive, title: String, remind: () -> Unit) = when (l.action) {
        LiveLink.Action.REMIND -> remind()
        LiveLink.Action.TUNE -> state.tuneLive(l.card!!, title)
        LiveLink.Action.NOT_ON_CHANNELS -> state.showToast("Not on your channels")
        LiveLink.Action.NOTHING -> Unit
    }

    /** OK on a league page game not yet started: a game reminder (their team's key when it's one of theirs, else the league's). */
    fun remind(ctx: android.content.Context, l: SportLeague, g: Fixture, keys: List<String>): String {
        val key = keys.firstOrNull { k -> listOf(g.home, g.away).any { mine(listOf(k), l, it.id, it.abbr, it.name) } } ?: l.key
        return ReminderUi.toggleGame(ctx, "game:" + g.key, key, g.title, g.startMs / 1000, null, g.network, g.timeKnown)
    }

    fun updated(l: Loaded<*>?, h24: Boolean): String? = l?.let {
        val at = SchedTime.clock(it.atMs, ZoneId.systemDefault(), h24)
        if (it.failed) "Couldn't update, last updated $at" else "Updated $at"
    }
}

/** Live's billboard for a focused Coming Up or League card. */
@Composable
fun SchedBillboard(i: SchedInfo, compact: Boolean = false) {
    val t = theme
    // Space is tight (the rows' peek wins): kicker, then the title with the first line beside it, like a tile's.
    if (compact) Column(Modifier.fillMaxSize().padding(start = LocalGutter.current, end = LocalGutter.current, top = 6.dp)) {
        TvText(i.kicker, color = t.accent, weight = t.titleWeight)
        // 1.34 review D11: a long title gives way (ellipsis), never the line; an auth line is in the accent color.
        Row(verticalAlignment = Alignment.Bottom) {
            TitleText(i.title, size = TvType.rowTitle, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(14.dp))
            TvText(i.line.substringBefore('\n'), color = if (i.lineAccent) t.accent else t.textMuted, maxLines = 1)
        }
        return
    }
    Column(Modifier.fillMaxSize().padding(start = LocalGutter.current, end = LocalGutter.current, top = 24.dp)) {
        TvText(i.kicker, color = t.accent, weight = t.titleWeight)
        TitleText(i.title, size = TvType.hero, modifier = Modifier.padding(top = 4.dp))
        TvText(i.line, color = if (i.lineAccent) t.accent else t.textMuted, modifier = Modifier.padding(top = 6.dp), maxLines = 2)
    }
}

/** The red LIVE tag Your Teams' cards use. */
@Composable
internal fun LiveTag(modifier: Modifier = Modifier) {
    val t = theme
    Box(modifier.clip(RoundedCornerShape(5.dp)).background(Color(0xFFE5202E)).padding(horizontal = 6.dp)) {
        Text("LIVE", color = Color.White, fontSize = TvType.card, fontWeight = t.titleWeight, fontFamily = t.font)
    }
}

/** A small bell: a reminder is set on this game. */
@Composable
private fun Bell(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(18.dp)) {
        val w = size.width; val h = size.height
        val p = Path().apply {
            moveTo(w * 0.5f, h * 0.08f)
            cubicTo(w * 0.22f, h * 0.08f, w * 0.2f, h * 0.35f, w * 0.2f, h * 0.55f)
            lineTo(w * 0.1f, h * 0.76f); lineTo(w * 0.9f, h * 0.76f); lineTo(w * 0.8f, h * 0.55f)
            cubicTo(w * 0.8f, h * 0.35f, w * 0.78f, h * 0.08f, w * 0.5f, h * 0.08f); close()
        }
        drawPath(p, color)
        drawCircle(color, w * 0.1f, Offset(w * 0.5f, h * 0.87f))
    }
}

@Composable
internal fun TeamLogo(url: String?, abbr: String, size: Dp) {
    val img = rememberImage(url, ImgSpec.LOGO)
    if (img != null) Image(img, abbr, Modifier.size(size))
    else Box(Modifier.size(size), contentAlignment = Alignment.Center) { TvText(abbr, weight = theme.titleWeight) }
}

/**
 * Coming Up and Leagues: a titled row of their own cards, with the same focus rules as a tile row (restore on return,
 * Left on the first card goes nowhere, the title dims while another row has focus).
 */
@Composable
internal fun CardsRow(state: AppState, ui: BrowseUi, row: BrowseRow, focusTarget: String?, onRestored: () -> Unit, onFocused: () -> Unit, mayTake: () -> Boolean = { true },
    /** Whether focus on this card counts: the viewer's, or put back there (Grid and List, 1.48). */ owns: (String) -> Boolean = { true }) {
    val t = theme
    val z = LocalUiSize.current
    val gutter = LocalGutter.current
    val rowState = remember(row.id) { ui.rows.getOrPut(row.id) { LazyListState() } }
    val h24 = android.text.format.DateFormat.is24HourFormat(LocalContext.current)
    val sched = state.sched
    // Review S5: the top panel's text belongs to these rows only: cleared when focus leaves the row or the row goes.
    var had by remember(row.id) { mutableStateOf(false) }
    androidx.compose.runtime.DisposableEffect(row.id) { onDispose { if (had) SchedUi.info = null } }
    // 1.34: the Fantasy tile's score, polled only while the Leagues row is on screen (the hub, every 30 s).
    if (row.id == AppState.LEAGUES) LaunchedEffect(row.id) { while (true) { state.fantasyTick(); kotlinx.coroutines.delay(30_000L) } }
    // The tile arrives after the row is drawn (one hub answer later), and the row keeps its old first card (NFL) where
    // it was, which would leave Fantasy off screen to the left. When it first appears the row goes back to its start,
    // and focus that lands on the old first card right then (Live's own Down into its rows, a frame behind the scroll)
    // goes to the tile, which now sits in that place. Focus that came from the tile (Right) stays where it is.
    val fantasyFirst = row.id == AppState.LEAGUES && row.cards.firstOrNull() == AppState.FANTASY_CARD
    var claim by remember(row.id) { mutableStateOf<String?>(null) }
    // Review S2: only right after the tile appears (AppState keeps when, so a row drawn again as rows above it arrive
    // still knows). Coming back to Live later (from the NFL page, say): nothing is redirected, focus returns where it was.
    val tileAtMs = state.fantasyShownAtMs
    fun justAppeared() = tileAtMs > 0 && System.currentTimeMillis() - tileAtMs < 1_500
    LaunchedEffect(fantasyFirst) {
        if (!fantasyFirst || !justAppeared()) return@LaunchedEffect
        val wasFirst = "${row.id}|${row.cards.getOrNull(1)}"
        if (ui.focusRow == row.id && ui.focusKey == wasFirst) claim = "${row.id}|${AppState.FANTASY_CARD}"
        else if (ui.focusRow != row.id && rowState.firstVisibleItemIndex <= 1) rowState.scrollToItem(0)
    }
    Column(Modifier.onFocusChanged {
        if (it.hasFocus) { had = true; ui.focusRow = row.id }
        else if (had) { had = false; if (ui.focusRow == row.id) ui.focusRow = null; SchedUi.info = null }
    }.padding(bottom = z.rowBottom).probe("row:${row.id}")) {
        Row(Modifier.fillMaxWidth().padding(start = gutter, end = gutter, top = z.rowTitleTop), verticalAlignment = Alignment.CenterVertically) {
            TitleText(row.title, size = z.rowTitle)
            if (row.id == AppState.COMING_UP && sched.failed) SchedUi.updated(Loaded(Unit, sched.atMs, true), h24)?.let { TvText("   $it", color = t.textMuted, size = TvType.small) }
        }
        LazyRow(state = rowState, contentPadding = PaddingValues(start = gutter, end = 160.dp, top = maxOf(z.rowCardTop, 12.dp), bottom = z.rowCardBottom),
            horizontalArrangement = Arrangement.spacedBy(Dims.gap)) {
            itemsIndexed(row.cards, key = { _, k -> k }) { idx, cardKey ->
                val key = "${row.id}|$cardKey"
                val requester = remember { FocusRequester() }
                var got by remember(key) { mutableStateOf(false) }
                if (key == focusTarget) LaunchedEffect(key) {
                    for (i in 0 until 20) { if (!mayTake()) break; runCatching { requester.requestFocus() }; withFrameNanos { }; if (got) break }
                    onRestored()
                }
                if (key == claim) LaunchedEffect(key) {
                    rowState.scrollToItem(0)
                    for (i in 0 until 20) { runCatching { requester.requestFocus() }; withFrameNanos { }; if (got) break }
                    claim = null
                }
                val side = LocalSideMenu.current // 1.47: Left opens Library rail's menu from here too, as from every other row
                val mod = Modifier.focusRequester(requester).let { m -> if (idx == 0 && !side) m.onPreviewKeyEvent { it.key == Key.DirectionLeft } else m }
                val focused = {
                    got = true
                    val from = ui.focusKey
                    val mine = owns(key)
                    if (mine) ui.focusKey = key
                    if (mine && fantasyFirst && idx == 1 && justAppeared() && from != "${row.id}|${AppState.FANTASY_CARD}")
                        claim = "${row.id}|${AppState.FANTASY_CARD}"
                    onFocused()
                }
                when (row.id) {
                    AppState.COMING_UP -> if (cardKey == AppState.ADD_TEAMS) AddTeamsCard(state, mod, focused) else sched.upcoming.firstOrNull { it.key == cardKey }?.let { UpCardView(state, it, h24, mod, focused) }
                    AppState.LEAGUES -> if (cardKey == AppState.FANTASY_CARD) state.fantasy?.let { FantasyTile(state, it, mod, focused) }
                        else SportLeague.of(cardKey)?.let { LeagueTile(state, it, mod, focused) }
                }
            }
        }
    }
}

/** 1.46: Coming Up with no team ever picked: what the row is for, and OK opens the list of teams. */
@Composable
private fun AddTeamsCard(state: AppState, modifier: Modifier, onFocused: () -> Unit) {
    val t = theme
    val shape = RoundedCornerShape(t.cardRadius)
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused) { if (focused) { onFocused(); SchedUi.info = SchedInfo("COMING UP", AddTeams.TITLE, AddTeams.LINE) } }
    Card(onClick = { me.proctor.shieldplayer.SettingsMenu.open(state, me.proctor.shieldplayer.SettingsMenu.Block.YOUR_TEAMS, me.proctor.shieldplayer.Screen.Browse(me.proctor.shieldplayer.Tab.LIVE)) },
        modifier = modifier.onFocusChanged { focused = it.hasFocus }.a11y("${AddTeams.TITLE}. ${AddTeams.LINE}")
            .width(UP_CARD_W).height(t.cardHeight).focusRing(focused, t.cardRadius, t.focusScale).probe("upcard:addteams"),
        shape = CardDefaults.shape(shape),
        colors = CardDefaults.colors(containerColor = t.tile, focusedContainerColor = t.tileFocused),
        scale = CardDefaults.scale(focusedScale = t.focusScale),
        border = CardDefaults.border(border = Border(BorderStroke(1.dp, t.panelBorder), shape = shape), focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape)),
        glow = CardDefaults.glow(focusedGlow = Glow(t.glow, t.glowElevation)),
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalArrangement = Arrangement.Center) {
            TvText(AddTeams.TITLE, weight = t.titleWeight, maxLines = 1)
            TvText(AddTeams.SHORT, color = t.textMuted, maxLines = 2)
        }
    }
}

object AddTeams {
    const val TITLE = "Pick your teams"
    const val SHORT = "Their next games show up here."
    const val LINE = "Press OK to choose the teams you follow. Later: Settings > Sports and scores > Your Teams."
}

@Composable
private fun UpCardView(state: AppState, c: AppState.UpCard, h24: Boolean, modifier: Modifier, onFocused: () -> Unit) {
    val t = theme
    val ctx = LocalContext.current
    val shape = RoundedCornerShape(t.cardRadius)
    var focused by remember { mutableStateOf(false) }
    val f = c.card.fixture
    val now = maxOf(rememberMinute(), state.liveBoard.atMs)
    val zone = ZoneId.systemDefault()
    val live = SchedUi.live(state, f, now)
    val whenText = when (live.phase) {
        LiveLink.Phase.UPCOMING -> SchedTime.label(f.startMs, now, zone, h24, f.timeKnown)
        LiveLink.Phase.LIVE -> live.score ?: "Live now"
        LiveLink.Phase.FINAL -> live.score ?: "Final"
    }
    val where = when (live.phase) {
        LiveLink.Phase.LIVE -> live.card?.let { "On " + state.pickFeed(it).name } ?: "Not on your channels"
        else -> c.channel?.name?.let { "On $it" } ?: f.network
    }
    val league = SportLeague.entries.firstOrNull { it.path == f.path }?.label ?: if (f.path == SportLeague.MBB_PATH) "College Basketball" else ""
    val reminded = remember(ReminderUi.version, c.gameId) { ReminderUi.hasGame(ctx, c.gameId) }
    val asks = SchedUi.asks(live, f.startMs, f.timeKnown, now)
    val req = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(focused, reminded, whenText, where, live.action, asks) {
        if (focused) {
            onFocused()
            SchedUi.info = SchedInfo("COMING UP · ${league.uppercase()}", f.away.name + " at " + f.home.name,
                listOfNotNull(whenText, where).joinToString("  ·  ") + "\n" + when (live.action) {
                    LiveLink.Action.TUNE -> "OK: watch it"
                    LiveLink.Action.REMIND -> if (asks) "OK: go to the channel now or " + (if (reminded) "remove the reminder" else "set a reminder")
                        else if (reminded) "Reminder set. OK removes it." else "OK: remind me when it starts"
                    else -> ""
                })
        }
    }
    val w = UP_CARD_W
    Column(Modifier.width(w)) {
        Card(onClick = {
            SchedUi.ok(state, live, f.title) {
                val remind = { ReminderUi.toggleGame(ctx, c.gameId, c.card.teams.first().key, f.title, f.startMs / 1000, c.channel, f.network, f.timeKnown) }
                if (asks) state.askPregame(f.title, f.startMs, f, f.network, c.channel, { ReminderUi.hasGame(ctx, c.gameId) }, remind) { scope.launch { SchedUi.giveBack(req) { focused } } }
                else state.showToast(remind())
            }
        }, onLongClick = {},
            modifier = modifier.focusRequester(req).onFocusChanged { focused = it.hasFocus }.a11y("${f.title}, $whenText" + (where?.let { ", $it" } ?: "") + if (reminded) ", reminder set" else "")
                .width(w).height(t.cardHeight).focusRing(focused, t.cardRadius, t.focusScale).probe("upcard:${c.key}"),
            shape = CardDefaults.shape(shape),
            colors = CardDefaults.colors(containerColor = t.tile, focusedContainerColor = t.tileFocused),
            scale = CardDefaults.scale(focusedScale = t.focusScale),
            border = CardDefaults.border(border = Border(BorderStroke(1.dp, t.panelBorder), shape = shape), focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape)),
            glow = CardDefaults.glow(focusedGlow = Glow(t.glow, t.glowElevation)),
        ) {
            Box(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp)) {
                Row(Modifier.align(Alignment.TopCenter).padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    TeamLogo(f.away.logo, f.away.abbr, 46.dp)
                    TvText("at", color = t.textMuted, modifier = Modifier.padding(horizontal = 12.dp))
                    TeamLogo(f.home.logo, f.home.abbr, 46.dp)
                }
                TvText(whenText, weight = t.titleWeight, color = if (live.phase == LiveLink.Phase.FINAL) t.textMuted else t.text, modifier = Modifier.align(Alignment.BottomCenter))
                if (live.phase == LiveLink.Phase.LIVE) LiveTag(Modifier.align(Alignment.TopStart))
                if (reminded && live.phase == LiveLink.Phase.UPCOMING) Box(Modifier.align(Alignment.TopEnd).size(28.dp).clip(CircleShape).background(t.accent), contentAlignment = Alignment.Center) {
                    Bell(t.onAccent)
                }
            }
        }
        Spacer(Modifier.height(if (focused) 14.dp else 10.dp))
        Text(f.title, color = if (focused) t.text else t.textMuted, fontSize = TvType.card, fontWeight = if (focused) t.titleWeight else t.bodyWeight,
            fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 2.dp))
        Text(where ?: league, color = t.textMuted, fontSize = TvType.card, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp))
    }
}

@Composable
private fun LeagueTile(state: AppState, l: SportLeague, modifier: Modifier, onFocused: () -> Unit) {
    val t = theme
    val shape = RoundedCornerShape(t.cardRadius)
    var focused by remember { mutableStateOf(false) }
    val season = state.sched.seasons[l]
    val off = season?.inSeason == false
    val line = season?.line(l)
    LaunchedEffect(focused, line) {
        if (focused) {
            onFocused()
            SchedUi.info = SchedInfo("LEAGUE", l.label, (line?.let { "$it  ·  " } ?: "") + if (l == SportLeague.F1) "Race weekend, drivers and constructors" else "Schedule, standings and leaders")
        }
    }
    Column(Modifier.width(UP_CARD_W)) {
        Card(onClick = { state.openLeague(l) },
            modifier = modifier.onFocusChanged { focused = it.hasFocus }.a11y(l.label + (line?.let { ", $it" } ?: ""))
                .width(UP_CARD_W).height(t.cardHeight).focusRing(focused, t.cardRadius, t.focusScale).probe("league:${l.key}"),
            shape = CardDefaults.shape(shape),
            colors = CardDefaults.colors(containerColor = t.tile, focusedContainerColor = t.tileFocused),
            scale = CardDefaults.scale(focusedScale = t.focusScale),
            border = CardDefaults.border(border = Border(BorderStroke(1.dp, t.panelBorder), shape = shape), focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape)),
            glow = CardDefaults.glow(focusedGlow = Glow(t.glow, t.glowElevation)),
        ) {
            Row(Modifier.fillMaxSize().padding(horizontal = 14.dp).alpha(if (off && !focused) 0.6f else 1f), verticalAlignment = Alignment.CenterVertically) {
                val img = rememberImage(SchedUi.leagueLogo(l), ImgSpec.LOGO)
                if (img != null) Image(img, null, Modifier.size(52.dp))
                Spacer(Modifier.width(12.dp))
                Text(l.label, color = t.text, fontSize = TvType.body, fontWeight = t.titleWeight, fontFamily = t.font, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = TvType.body * 1.2f)
            }
        }
        Spacer(Modifier.height(if (focused) 14.dp else 10.dp))
        // In season: nothing under the tile. Off season: when it starts.
        Text(line ?: "", color = t.textMuted, fontSize = TvType.card, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 2.dp))
    }
}

// ---------------------------------------------------------------- the league page

/** Loading (null value, not done), loaded, or failed with nothing kept (done, null). */
private data class Fetch<T>(val done: Boolean, val value: Loaded<T>?)

/**
 * Review N4: while the page is open a load that failed (or kept an old copy) tries again in 3 minutes, a good one is
 * looked at again every 10 (the cache answers until it's due), so "It tries again in a few minutes" is true.
 */
@Composable
private fun <T> fetched(key: Any, load: () -> Loaded<T>?): Fetch<T> {
    val s by produceState(Fetch<T>(false, null), key) {
        while (true) {
            val v = withContext(Dispatchers.IO) { runCatching { load() }.getOrNull() }
            if (v != null || !value.done || value.value == null) value = Fetch(true, v ?: value.value)
            kotlinx.coroutines.delay(if (v == null || v.failed) 3 * 60_000L else 10 * 60_000L)
        }
    }
    return s
}

/** Review N1: the wall clock to the minute, so "Today" and "Tomorrow" turn over at local midnight on screen. */
@Composable
internal fun rememberMinute(): Long {
    val m by produceState(System.currentTimeMillis()) {
        while (true) { kotlinx.coroutines.delay(60_000L - System.currentTimeMillis() % 60_000L + 50); value = System.currentTimeMillis() }
    }
    return m
}

private enum class Section(val label: String) { SCHEDULE("Schedule"), STANDINGS("Standings"), LEADERS("Leaders") }

/**
 * One league: Schedule, Standings and Leaders. The three pills at the top switch with Left and Right (focus is the
 * choice); Down goes into the section; Left and Right from inside a section switch too (focus goes back to the pill);
 * Back returns to the league's tile on Live.
 */
@Composable
fun LeagueScreen(state: AppState, s: Screen.League) {
    val t = theme
    val l = s.league
    val ctx = LocalContext.current
    val h24 = android.text.format.DateFormat.is24HourFormat(ctx)
    BackHandler { state.screen = s.returnTo }
    var section by remember { mutableStateOf(Section.SCHEDULE) }
    val pills = remember { Section.entries.associateWith { FocusRequester() } }
    // 1.41: back from a game's page its row takes focus (GamesSchedule); the pill only when that game is gone.
    LaunchedEffect(Unit) {
        // Up to 2 s for the list to load and the row to take it (the schedule comes from the cache, off the main thread).
        if (state.leagueReturn != null) {
            val until = System.currentTimeMillis() + 2_000
            while (state.leagueReturn != null && System.currentTimeMillis() < until) kotlinx.coroutines.delay(16)
            if (state.leagueReturn == null) return@LaunchedEffect
            state.leagueReturn = null
        }
        for (i in 0 until 20) { if (runCatching { pills.getValue(Section.SCHEDULE).requestFocus() }.isSuccess) break; withFrameNanos { } }
    }
    val keys = remember(l) { SchedUi.teamKeys(state, l) }
    // Live and final states come from the sports minute tick; ask for this minute's at once.
    LaunchedEffect(l) { state.liveKick(force = true) }
    val games = fetched(l) { if (l == SportLeague.F1) null else ScheduleData.leagueGames(l) }
    val f1 = fetched("f1" to l) { if (l == SportLeague.F1) ScheduleData.f1Weekends() else null }
    val season = fetched("season" to l) { ScheduleData.season(l) }
    val standings = fetched("st" to l) { ScheduleData.standings(l) }
    val leaders = fetched("ld" to l) { ScheduleData.leaders(l) }
    fun step(d: Int) {
        section = Section.entries[(section.ordinal + d).coerceIn(0, Section.entries.size - 1)]
        runCatching { pills.getValue(section).requestFocus() }
    }
    Backdrop {
        Column(Modifier.fillMaxSize().padding(top = Dims.safeTop)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Dims.gutter), verticalAlignment = Alignment.CenterVertically) {
                val img = rememberImage(SchedUi.leagueLogo(l), ImgSpec.LOGO)
                if (img != null) Image(img, null, Modifier.size(40.dp).padding(end = 4.dp))
                Spacer(Modifier.width(10.dp))
                TitleText(l.label)
                Spacer(Modifier.width(28.dp))
                Row(Modifier.focusProperties { onEnter = { pills.getValue(section).requestFocus() } }.focusGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Section.entries.forEach { sec ->
                        PillButton(sec.label, onClick = { section = sec }, selected = sec == section,
                            modifier = Modifier.focusRequester(pills.getValue(sec)).onFocusChanged { if (it.isFocused) section = sec })
                    }
                }
                Spacer(Modifier.weight(1f))
                val upd = when (section) {
                    Section.SCHEDULE -> if (l == SportLeague.F1) f1.value else games.value
                    Section.STANDINGS -> standings.value
                    Section.LEADERS -> leaders.value
                }
                SchedUi.updated(upd, h24)?.let { TvText(it, color = if (upd?.failed == true) t.accent else t.textMuted) }
            }
            Box(Modifier.fillMaxSize().padding(top = 14.dp).onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) false
                else when (ev.key) { Key.DirectionLeft -> { step(-1); true }; Key.DirectionRight -> { step(1); true }; else -> false }
            }) {
                when (section) {
                    Section.SCHEDULE -> if (l == SportLeague.F1) F1Schedule(state, f1, h24) else GamesSchedule(state, l, games, season.value?.value, keys, h24)
                    Section.STANDINGS -> StandingsView(l, standings, keys)
                    Section.LEADERS -> LeadersView(l, leaders, keys)
                }
            }
        }
        // 1.36: "Reminder set", "Not on your channels": OK's answers show on this page (as on the 1.34 Fantasy page).
        Toast(state.toast)
    }
}

@Composable
private fun Quiet(text: String) {
    Box(Modifier.fillMaxWidth().padding(horizontal = Dims.gutter, vertical = 24.dp)) { TvText(text, color = theme.textMuted, maxLines = 3) }
}

/** A focusable list line (so the D-pad scrolls the list and focus always shows); [mine] tints it in the accent color. */
@Composable
private fun ListLine(mine: Boolean, modifier: Modifier = Modifier, label: String, onClick: () -> Unit = {}, onLongClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val t = theme
    val shape = RoundedCornerShape(10.dp)
    Surface(onClick = onClick, onLongClick = onLongClick, modifier = modifier.fillMaxWidth().padding(horizontal = Dims.gutter).a11y(label),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(containerColor = if (mine) t.accent.copy(alpha = 0.22f) else Color.Transparent, contentColor = t.text,
            focusedContainerColor = t.tileFocused, focusedContentColor = t.text),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        border = ClickableSurfaceDefaults.border(border = Border(BorderStroke(if (mine) 1.dp else 0.dp, if (mine) t.accent.copy(alpha = 0.6f) else Color.Transparent), shape = shape),
            focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape)),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp)),
    ) { Box(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) { content() } }
}

@Composable
private fun Header(text: String, top: Dp = 14.dp) {
    TvText(text, color = theme.accent, weight = theme.titleWeight, modifier = Modifier.padding(start = Dims.gutter + 14.dp, top = top, bottom = 4.dp))
}

@Composable
private fun GamesSchedule(app: AppState, l: SportLeague, f: Fetch<List<Fixture>>, season: me.proctor.shieldplayer.game.Season?, keys: List<String>, h24: Boolean) {
    val t = theme
    if (!f.done) { Quiet("Loading the schedule…"); return }
    val all = f.value?.value ?: run { Quiet("Couldn't load the schedule right now. It tries again in a few minutes."); return }
    val now = maxOf(rememberMinute(), app.liveBoard.atMs)
    val zone = ZoneId.systemDefault()
    fun isMine(s: SideTeam) = SchedUi.mine(keys, l, s.id, s.abbr, s.name)
    val mineGame = { g: Fixture -> isMine(g.home) || isMine(g.away) }
    val ctx = LocalContext.current
    val week = LeagueSchedule.keepsFinals(l)
    val phaseOf = { g: Fixture -> LiveLink.phase(g, now, app.liveBoard.game(g)) }
    val list = remember(all, now / 60_000, app.liveBoard.atMs) { if (week) LeagueSchedule.selectWeek(all, now, mineGame, phaseOf) else LeagueSchedule.select(all, now, mineGame) }
    if (list.isEmpty()) {
        Quiet("No games in the next 7 days." + (season?.line(l)?.let { " $it." } ?: "")); return
    }
    // 1.41: the scroll lives in AppState, so Back from a game's page finds its row still on screen.
    val state = app.leagueList(l)
    LazyColumn(state = state, contentPadding = PaddingValues(bottom = 60.dp)) {
        var lastHead: String? = null
        list.forEachIndexed { i, g ->
            val head = if (week) LeagueSchedule.weekHead(mineGame(g), phaseOf(g)) else if (mineGame(g)) "Your teams" else SchedTime.day(g.startMs, now, zone)
            if (head != lastHead) { val h = head; item(key = "h:$h:$i") { Header(h, if (i == 0) 0.dp else 14.dp) }; lastHead = head }
            item(key = g.key) {
                // Reads the live board: the line flips to LIVE and Final on the minute tick, the list isn't rebuilt.
                val board = app.liveBoard.game(g)
                val live = SchedUi.live(app, g, maxOf(now, app.liveBoard.atMs))
                val score = if (week) LiveLink.rowScore(g, live.phase, board) else null
                val whenText = when (live.phase) {
                    LiveLink.Phase.UPCOMING -> SchedTime.label(g.startMs, now, zone, h24, g.timeKnown)
                    LiveLink.Phase.LIVE -> score?.status ?: live.score ?: "Live now"
                    LiveLink.Phase.FINAL -> score?.status ?: live.score ?: "Final"
                }
                val net = if (live.phase == LiveLink.Phase.LIVE) live.card?.let { app.pickFeed(it).name } ?: "Not on your channels" else g.network
                // 1.41 (football): OK on a live or final game opens its page; Hold OK on a live one still tunes it.
                // Review L3: a postponed or canceled game ("post" without a Final) has no page.
                val opens = week && (live.phase == LiveLink.Phase.LIVE || (live.phase == LiveLink.Phase.FINAL && score?.status?.startsWith("Final") != false))
                val req = remember { FocusRequester() }
                var got by remember { mutableStateOf(false) }
                var rowHas by remember { mutableStateOf(false) }
                if (app.leagueReturn == g.key) LaunchedEffect(g.key) {
                    // Until it really has focus, up to 1.8 s (the pill takes over at 2 s if this never lands).
                    val until = System.currentTimeMillis() + 1_800
                    while (!got && System.currentTimeMillis() < until) { runCatching { req.requestFocus() }; withFrameNanos { }; kotlinx.coroutines.delay(16) }
                    // Review M4: cleared only when the row really took focus; else LeagueScreen's 2 s fallback focuses the pill.
                    if (got) app.leagueReturn = null
                }
                val scope = rememberCoroutineScope()
                val asks = SchedUi.asks(live, g.startMs, g.timeKnown, now)
                val scoreWords = score?.let { ", ${g.away.short} ${it.away}, ${g.home.short} ${it.home}" } ?: ""
                ListLine(mineGame(g), modifier = Modifier.focusRequester(req).onFocusChanged { rowHas = it.isFocused; if (it.isFocused) got = true }.probe("game:${g.id}").probeFocus("game:${g.id}"),
                    label = "${g.title}$scoreWords, $whenText" + (net?.let { ", $it" } ?: "") + if (opens) ", OK for stats and highlights" else "",
                    onClick = { if (opens) app.openGame(g, l) else SchedUi.ok(app, live, g.title) {
                        val remind = { SchedUi.remind(ctx, l, g, keys) }
                        if (asks) app.askPregame(g.title, g.startMs, g, g.network, null, { ReminderUi.hasGame(ctx, "game:" + g.key) }, remind, going = { app.leagueReturn = g.key }) { scope.launch { SchedUi.giveBack(req) { rowHas } } }
                        else app.showToast(remind())
                    } },
                    onLongClick = if (opens && live.action == LiveLink.Action.TUNE) ({ SchedUi.ok(app, live, g.title) { } }) else null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val nameW = if (score != null) 150.dp else 170.dp
                        TeamLogo(g.away.logo, g.away.abbr, 30.dp)
                        Text(g.away.short, color = t.text, fontSize = TvType.body, fontFamily = t.font, fontWeight = if (isMine(g.away) || score?.awayWins == true) FontWeight.Bold else t.bodyWeight,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp).width(nameW))
                        if (score != null) ScoreText(score.away, score.awayWins, score.homeWins, "score:${g.id}:away")
                        TvText("at", color = t.textMuted, modifier = Modifier.width(36.dp))
                        TeamLogo(g.home.logo, g.home.abbr, 30.dp)
                        Text(g.home.short, color = t.text, fontSize = TvType.body, fontFamily = t.font, fontWeight = if (isMine(g.home) || score?.homeWins == true) FontWeight.Bold else t.bodyWeight,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp).width(nameW))
                        if (score != null) ScoreText(score.home, score.homeWins, score.awayWins, "score:${g.id}:home")
                        Spacer(Modifier.weight(1f))
                        if (live.phase == LiveLink.Phase.LIVE) { LiveTag(); Spacer(Modifier.width(8.dp)) }
                        TvText(whenText, color = if (live.phase == LiveLink.Phase.FINAL) t.textMuted else t.text, weight = t.titleWeight,
                            modifier = Modifier.width(if (score != null) 130.dp else if (live.phase == LiveLink.Phase.LIVE) 200.dp else 250.dp).probe("status:${g.id}"))
                        Text(net ?: "", color = t.textMuted, fontSize = TvType.body, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.End, modifier = Modifier.width(150.dp))
                    }
                }
            }
        }
    }
}

/** 1.41: a score beside its team: the winner's bold, the loser's muted; a live score plain. */
@Composable
private fun ScoreText(v: String, wins: Boolean, loses: Boolean, probe: String) {
    val t = theme
    Text(v, color = if (loses) t.textMuted else t.text, fontSize = TvType.body, fontFamily = t.font, fontWeight = if (wins) FontWeight.Bold else t.bodyWeight,
        maxLines = 1, textAlign = TextAlign.End, modifier = Modifier.width(36.dp).padding(end = 6.dp).probe(probe))
}

@Composable
private fun F1Schedule(app: AppState, f: Fetch<List<F1Weekend>>, h24: Boolean) {
    val t = theme
    if (!f.done) { Quiet("Loading the race calendar…"); return }
    val all = f.value?.value ?: run { Quiet("Couldn't load the race calendar right now. It tries again in a few minutes."); return }
    val now = maxOf(rememberMinute(), app.liveBoard.atMs)
    val zone = ZoneId.systemDefault()
    val w = F1Parse.next(all, now) ?: run { Quiet("No race weekends on ESPN's calendar yet."); return }
    val ctx = LocalContext.current
    LazyColumn(contentPadding = PaddingValues(bottom = 60.dp)) {
        item(key = "head") { Header(w.name + "  ·  " + SchedTime.date(w.startMs, zone) + " to " + SchedTime.date(w.endMs, zone), 0.dp) }
        itemsIndexed(w.sessions, key = { i, s -> "$i:${s.label}" }) { _, s ->
            val board = app.liveBoard // read here: sessions flip on the minute tick
            val ph = LiveLink.phase(s.state, s.startMs, maxOf(now, board.atMs), LiveLink.durationMs("racing/f1", s.label))
            val live = SchedUi.CardLive(ph, if (ph == LiveLink.Phase.LIVE) LiveLink.cardForF1(w, board.cards) else null, null)
            val whenText = when (ph) { LiveLink.Phase.LIVE -> "Live now"; LiveLink.Phase.FINAL -> "Done"; else -> SchedTime.label(s.startMs, now, zone, h24) }
            val net = if (ph == LiveLink.Phase.LIVE) live.card?.let { app.pickFeed(it).name } ?: "Not on your channels" else s.network
            val req = remember { FocusRequester() }
            var rowHas by remember { mutableStateOf(false) }
            val scope = rememberCoroutineScope()
            ListLine(s.label == "Race", modifier = Modifier.focusRequester(req).onFocusChanged { rowHas = it.isFocused }, label = "${s.label}, $whenText",
                onClick = { SchedUi.ok(app, live, "${w.name} ${s.label}") {
                    val id = "game:f1:${w.name}:${s.label}"
                    val remind = { ReminderUi.toggleGame(ctx, id, "f1", "${w.name} ${s.label}", s.startMs / 1000, null, s.network) }
                    if (SchedUi.asks(live, s.startMs, true, now)) app.askPregame("${w.name} ${s.label}", s.startMs, null, s.network, null, { ReminderUi.hasGame(ctx, id) }, remind) { scope.launch { SchedUi.giveBack(req) { rowHas } } }
                    else app.showToast(remind())
                } }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TvText(s.label, weight = if (s.label == "Race") FontWeight.Bold else t.bodyWeight, modifier = Modifier.width(260.dp))
                    if (ph == LiveLink.Phase.LIVE) { LiveTag(); Spacer(Modifier.width(8.dp)) }
                    TvText(whenText, color = if (ph == LiveLink.Phase.FINAL) t.textMuted else t.text, weight = t.titleWeight, modifier = Modifier.width(300.dp))
                    Spacer(Modifier.weight(1f))
                    TvText(net ?: "", color = t.textMuted)
                }
            }
        }
    }
}

@Composable
private fun StandingsView(l: SportLeague, f: Fetch<List<StandGroup>>, keys: List<String>) {
    val t = theme
    if (!f.done) { Quiet("Loading the standings…"); return }
    val groups = f.value?.value?.takeIf { it.isNotEmpty() } ?: run { Quiet("Couldn't load the standings right now. It tries again in a few minutes."); return }
    val confs = groups.map { it.conference }.distinct()
    // Opens on the conference with one of their teams in it.
    var conf by remember(confs) { mutableStateOf(groups.firstOrNull { g -> g.rows.any { SchedUi.mine(keys, l, it.id, it.abbr, it.name) } }?.conference ?: confs.first()) }
    val shown = groups.filter { it.conference == conf }
    LazyColumn(contentPadding = PaddingValues(bottom = 60.dp)) {
        if (confs.size > 1) item(key = "conf") {
            Row(Modifier.padding(start = Dims.gutter, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                val next = confs[(confs.indexOf(conf) + 1) % confs.size]
                PillButton("Show $next", onClick = { conf = next })
                TvText("   Showing $conf", color = t.textMuted)
            }
        }
        shown.forEachIndexed { gi, g ->
            item(key = "g:$conf:$gi") {
                Row(Modifier.fillMaxWidth().padding(start = Dims.gutter + 14.dp, end = Dims.gutter + 14.dp, top = if (gi == 0) 6.dp else 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    TvText(g.title, color = t.accent, weight = t.titleWeight, modifier = Modifier.weight(1f))
                    g.columns.forEach { c -> Text(c, color = t.textMuted, fontSize = TvType.body, fontFamily = t.font, textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.width(colW(l, c))) }
                }
            }
            itemsIndexed(g.rows, key = { i, r -> "r:$conf:$gi:$i:${r.id}" }) { _, r ->
                val mine = SchedUi.mine(keys, l, r.id, r.abbr, r.name)
                ListLine(mine, label = "${r.rank}, ${r.name}, " + g.columns.zip(r.cells).joinToString(", ") { (c, v) -> "$c $v" }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TvText(r.rank.toString(), color = t.textMuted, modifier = Modifier.width(40.dp))
                        if (l != SportLeague.F1) { TeamLogo(r.logo, r.abbr, 28.dp); Spacer(Modifier.width(10.dp)) }
                        Text(r.name, color = t.text, fontSize = TvType.body, fontFamily = t.font, fontWeight = if (mine) FontWeight.Bold else t.bodyWeight,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        r.cells.forEachIndexed { i, v ->
                            Text(v, color = t.text, fontSize = TvType.body, fontFamily = t.font, textAlign = TextAlign.End, maxLines = 1,
                                fontWeight = if (mine) FontWeight.Bold else t.bodyWeight, modifier = Modifier.width(colW(l, g.columns.getOrElse(i) { "" })))
                        }
                    }
                }
            }
        }
    }
}

private fun colW(l: SportLeague, c: String): Dp = when {
    l == SportLeague.CFB && c == "CONF" -> 150.dp
    c == "STRK" || c == "PCT" || c == "REC" -> 76.dp
    else -> 60.dp
}

/** 1.32 targets (spec, "faces on the Leaders page"). */
internal object LeaderSizes {
    val face = 28.dp
    val line = 30.dp
    val gap = 10.dp
    val logoPad = 4.dp
}

/** Up to two initials for a name with no picture ("Kimi Antonelli" -> "KA", "Mercedes" -> "M"). */
internal fun initials(name: String): String =
    name.split(' ').filter { it.isNotBlank() && it.first().isLetter() }.let { w -> (w.take(1) + w.drop(1).takeLast(1)) }.joinToString("") { it.first().uppercase() }

/** 1.32: what a leader's circle shows. */
internal enum class FaceShow { LOADING, FACE, LOGO, INITIALS }

/**
 * The circle's branch order: Light mode shows initials and loads nothing (the Game Companion's rule for headshots);
 * else the face, an empty disc while it loads, the team logo once the face is gone for good (an empty disc while that
 * loads), and the initials once both are gone. Pure, so the order is tested (LeaderFaceTest).
 */
internal fun faceShow(light: Boolean, face: Boolean, faceGone: Boolean, logo: Boolean, logoGone: Boolean): FaceShow = when {
    light -> FaceShow.INITIALS
    face -> FaceShow.FACE
    !faceGone -> FaceShow.LOADING
    logo -> FaceShow.LOGO
    !logoGone -> FaceShow.LOADING
    else -> FaceShow.INITIALS
}

/**
 * 1.32: the leader's face in a fixed circle ([faceShow]). It never shows a broken image or changes size. A logo gets a
 * lighter disc behind it (review 1.32: Liverpool's dark red was lost on the plain one).
 */
@Composable
private fun LeaderFace(ld: StatLeader) {
    val t = theme
    val light = LocalAppLight.current
    // Strict like the companion's headshots: https, the same public host on every hop.
    val face = rememberImageResult(if (light) null else ImageRules.strict(ld.face), ImgSpec.LOGO)
    val logo = rememberImageResult(if (!light && face.gone) ImageRules.strict(ld.logo) else null, ImgSpec.LOGO)
    val show = faceShow(light, face.image != null, face.gone, logo.image != null, logo.gone)
    val disc = t.textMuted.copy(alpha = if (show == FaceShow.LOGO) 0.35f else 0.18f)
    Box(Modifier.size(LeaderSizes.face).clip(CircleShape).background(disc).probe("face:${ld.name}"), contentAlignment = Alignment.Center) {
        when (show) {
            FaceShow.FACE -> Image(face.image!!, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            FaceShow.LOGO -> Image(logo.image!!, null, Modifier.fillMaxSize().padding(LeaderSizes.logoPad), contentScale = ContentScale.Fit)
            FaceShow.LOADING -> Unit // the empty disc
            FaceShow.INITIALS -> Text(initials(ld.name), color = t.textMuted, fontSize = 14.sp, fontFamily = t.font, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

@Composable
private fun LeadersView(l: SportLeague, f: Fetch<Pair<List<LeaderCat>, String?>>, keys: List<String>) {
    val t = theme
    if (!f.done) { Quiet("Loading the leaders…"); return }
    val (cats, seasonName) = f.value?.value?.takeIf { it.first.isNotEmpty() } ?: run { Quiet("Couldn't load the leaders right now. It tries again in a few minutes."); return }
    val myAbbrs = keys.map { it.substringAfter('.').uppercase() }.toSet()
    // Two columns, never scrolling: 3 or 4 headline stats, five names each. Nothing here takes focus (the pill keeps it).
    Column(Modifier.fillMaxSize().padding(horizontal = Dims.gutter)) {
        seasonName?.let { TvText("$it season", color = t.textMuted, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp)) }
        cats.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                pair.forEach { c ->
                    Panel(Modifier.weight(1f)) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            TvText(c.title, color = t.accent, weight = t.titleWeight)
                            c.leaders.forEachIndexed { i, ld ->
                              // Review 1.32: keyed by player, so a refresh that reorders never shows the last player's face.
                              key(ld.name) {
                                val mine = ld.team != null && ld.team.uppercase() in myAbbrs && l != SportLeague.F1
                                val color = if (mine) t.accent else t.text
                                val weight = if (mine) FontWeight.Bold else t.bodyWeight
                                Row(Modifier.height(LeaderSizes.line).probe("leader:${c.title}:$i"), verticalAlignment = Alignment.CenterVertically) {
                                    TvText("${i + 1}", color = t.textMuted, modifier = Modifier.width(28.dp))
                                    LeaderFace(ld)
                                    Spacer(Modifier.width(LeaderSizes.gap))
                                    // Only the name takes the ellipsis; the team code never shrinks (review 1.32).
                                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                        Text(ld.name, color = color, fontSize = TvType.body, fontFamily = t.font, fontWeight = weight, maxLines = 1,
                                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).probe("leadername:${c.title}:$i"))
                                        ld.team?.let { Text("  $it", color = color, fontSize = TvType.body, fontFamily = t.font, fontWeight = weight, maxLines = 1, softWrap = false) }
                                    }
                                    Spacer(Modifier.width(8.dp)) // a long name never runs into the value ("MIA 12.6")
                                    TvText(ld.value, weight = t.titleWeight)
                                }
                              }
                            }
                        }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}
