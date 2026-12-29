package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.BrowseRow
import me.proctor.shieldplayer.LayoutStyle
import me.proctor.shieldplayer.RowStyle
import me.proctor.shieldplayer.SportTag
import me.proctor.shieldplayer.SportsItem
import me.proctor.shieldplayer.SportsNowPlan
import me.proctor.shieldplayer.SportsCard
import me.proctor.shieldplayer.GameGroups
import me.proctor.shieldplayer.FeedGroup
import me.proctor.shieldplayer.Tab
import me.proctor.shieldplayer.Tile
import me.proctor.shieldplayer.game.Game
import me.proctor.shieldplayer.game.GameData
import me.proctor.shieldplayer.game.GameMatch

/**
 * 1.14 Sports Now: every sports event airing now across the live lineup, then what starts within the hour. Worked
 * out from the loaded guide on a 60 s tick while this screen is open (never in the background), with ESPN's
 * scoreboard (1.9) adding a score and clock where a game matches. Works with no hub.
 */
@Composable
fun SportsNowScreen(state: AppState) {
    val t = theme
    // gc-fix: everything shown lives in AppState.sportsUi, so Back from the player shows the same list, chip, scroll
    // and focused card at once; the tick below refreshes in the background and never blanks it.
    val ui = state.sportsUi
    var menu by remember { mutableStateOf<Pair<Tile, BrowseRow>?>(null) }
    var feedsFor by remember { mutableStateOf<Pair<SportsCard, List<SportsCard>>?>(null) }
    val barFocus = remember { FocusRequester() }
    val firstCard = remember { FocusRequester() }
    TrackForeground()
    // 1.49.1: a fresh visit puts the row in order; coming Back from the player finds it as it was.
    val fresh = remember { booleanArrayOf(ui.focusKey == null).also { if (it[0]) { ui.order = emptyList(); ui.focusedCard = null; ui.focusedIndex = -1 } } }
    // The On now row holds the remote's focus right now (not a chip, the switch or a menu), and how often the order was started over.
    val onRow = remember { booleanArrayOf(false) }
    var sorted by remember { mutableStateOf(0) }
    // 1.22.2: Sports Now is a view of Live (the Sports tab is gone), so Back goes to Live.
    // Review 1.22.2 B-S8: Back goes where Sports Now was opened from (Home's sports row, Live, Guide as Home's menu).
    BackHandler(enabled = menu == null && feedsFor == null) { ui.focusKey = null; state.screen = state.sportsReturnTo ?: me.proctor.shieldplayer.Screen.Browse(Tab.LIVE); state.sportsReturnTo = null }

    // The tick: single flight by construction (one loop), 60 s apart, paused in the background, every pass caught.
    LaunchedEffect(state.rowsVersion, state.guide.data, state.guide.shiftHours) {
        while (true) {
            if (GameData.foreground) me.proctor.shieldplayer.catchingNotCancel {
                val (n, s) = withContext(Dispatchers.Default) { state.sportsNow() }
                val idle = state.sportsIdle
                // Scores only for the leagues on screen (and NFL for team channels), through 1.9's cached, backed-off
                // client, fetched BEFORE the lists change so the cards are grouped once, not regrouped under focus.
                val leagues = SportsNowPlan.leagues(n + s).ifEmpty { if (idle.isNotEmpty()) setOf(me.proctor.shieldplayer.game.League.NFL) else emptySet() }
                val games = if (leagues.isNotEmpty()) withContext(Dispatchers.IO) { GameData.allToday(leagues) } else emptyList()
                // 1.49.1: is it on, or on again? The soccer and college basketball boards, read here only while this list is open and has a
                // card they'd settle. Two seconds for them, so a badge is right the first time; a slower one changes badges, not places.
                val (cards, boards) = withContext(Dispatchers.Default) { GameGroups.group(n, games, idle).let { it to state.boardsFor(it) } }
                val reads = boards.map { b -> launch(Dispatchers.IO) { runCatching { state.readBoards(setOf(b), me.proctor.shieldplayer.game.ExtraScores.LIST_AGE_MS) } } }
                kotlinx.coroutines.withTimeoutOrNull(2_000) { reads.forEach { it.join() } }
                val slow = reads.any { !it.isCompleted }
                val (was, live) = withContext(Dispatchers.Default) { state.rerunsIn(cards) to state.liveOnly(n) }
                // The list as the last visit left it was only something to look at: this visit's first answer sets the order, unless they've moved.
                if (fresh[0] && ui.focusedIndex <= 0 && ui.focusedCard?.second != false) {
                    ui.order = emptyList(); sorted++; ui.nowRow.requestScrollToItem(0)
                    if (onRow[0] && ui.focusedCard != null) { ui.lostRowLive = true; ui.lostFocusAt = 0 }
                }
                fresh[0] = false
                if (was != ui.reruns) ui.reruns = was
                if (games != ui.games) ui.games = games
                if (n != ui.now) ui.now = n
                if (s != ui.soon) ui.soon = s
                if (idle != ui.idle) ui.idle = idle
                ui.loaded = true; ui.updatedAt = System.currentTimeMillis()
                state.publishSportsNow(live)
                if (slow) {
                    reads.forEach { it.join() }
                    val (late, rest) = withContext(Dispatchers.Default) { state.rerunsIn(cards) to state.liveOnly(n) }
                    if (late != ui.reruns) ui.reruns = late
                    state.publishSportsNow(rest)
                }
            }
            delay(60_000)
        }
    }

    @Suppress("UNUSED_VARIABLE") val fv = state.feeds.version
    val rank: (List<me.proctor.shieldplayer.Channel>) -> List<me.proctor.shieldplayer.Channel> = { l -> me.proctor.shieldplayer.FeedRanking.rank(l) { state.feeds.record(it) } }
    // 1.23: a game card is a US-league game (ESPN's leagues): US channels first when the setting is on.
    val usRank = state.usRank()
    val rankGame: (List<me.proctor.shieldplayer.Channel>) -> List<me.proctor.shieldplayer.Channel> = { l -> me.proctor.shieldplayer.FeedRanking.rankUs(l, { state.feeds.record(it) }, usRank) }
    val nowCards = remember(ui.now, ui.games, ui.idle, ui.reruns, fv, sorted) {
        SportsNowPlan.arrange(GameGroups.group(ui.now, ui.games, ui.idle, rank, rankGame), ui.order) { isReplay(state, it) }.also { l -> ui.order = l.map { it.key } }
    }
    val soonCards = remember(ui.soon, ui.games, fv) { GameGroups.group(ui.soon, ui.games.filter { it.state == "pre" }, emptyList(), rank, rankGame) }
    // Chips from the cards, so a game ESPN filed under the NBA shows under the NBA chip (living room review #11).
    val chips = remember(nowCards, soonCards) { SportsNowPlan.chips((nowCards + soonCards).flatMap { it.feeds }) }
    LaunchedEffect(chips) { if (ui.chip != null && ui.chip !in chips) ui.chip = null }
    // Living room review #27: a new chip starts both rows at their first card (it stayed half off screen). Not on
    // the first composition, so Back from the player keeps its place.
    var lastChip by remember { mutableStateOf(ui.chip) }
    LaunchedEffect(ui.chip) {
        if (ui.chip == lastChip) return@LaunchedEffect
        lastChip = ui.chip
        runCatching { ui.nowRow.scrollToItem(0); ui.soonRow.scrollToItem(0) }
    }
    val shownNow = remember(nowCards, ui.chip) { GameGroups.filter(nowCards, ui.chip) }
    val shownSoon = remember(soonCards, ui.chip) { GameGroups.filter(soonCards, ui.chip) }
    var focusedOnce by remember { mutableStateOf(false) }
    LaunchedEffect(ui.loaded, shownNow.isEmpty(), shownSoon.isEmpty()) {
        if (!ui.loaded || focusedOnce) return@LaunchedEffect
        focusedOnce = true
        if (ui.focusKey != null && (shownNow + shownSoon).any { it.key == ui.focusKey }) return@LaunchedEffect // the card restores itself
        // The row composes a frame or two after the lists land, so a few tries (focus never lands on the bar by accident).
        repeat(20) {
            if (runCatching { if (shownNow.isNotEmpty() || shownSoon.isNotEmpty()) firstCard.requestFocus() else barFocus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            delay(50)
        }
    }
    fun pick(card: SportsCard): me.proctor.shieldplayer.Channel {
        val g = card.game ?: return card.best.channel
        return me.proctor.shieldplayer.FeedRanking.chooseUs(FeedGroup("game:${g.league.key}:${g.id}", card.feeds.map { it.channel }),
            state.feeds.pick(FeedGroup("game:${g.league.key}:${g.id}", card.feeds.map { it.channel })), { state.feeds.record(it) }, usRank)
    }
    val play: (SportsCard, List<SportsCard>, String, me.proctor.shieldplayer.Channel?) -> Unit = { card, row, rowId, feed ->
        ui.focusKey = card.key
        val list = row.map { if (it == card) feed ?: pick(it) else pick(it) }
        state.play("Sports Now", rowId, list, row.indexOf(card).coerceAtLeast(0))
    }

    // 1.22.2 (review B-S7): under a top nav Sports Now uses the browse screens' 68 dp gutter, like the switch above it.
    val topNav = state.lookActive && me.proctor.shieldplayer.ui.looks.LookShells.of(state.look).railWidth == 0.dp
    CompositionLocalProvider(LocalGutter provides if (topNav) Dims.browseGutter else Dims.gutter) {
    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            LookFrame(state, Tab.SPORTS, barFocus) {
                // 1.22.2: Sports Now is one of Live's views.
                if (state.lookActive) LiveViewSwitch(state, Tab.SPORTS)
                // Title and chips stay put; only the two rows scroll.
                Row(Modifier.padding(start = LocalGutter.current, end = LocalGutter.current, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    // The switch already says Sports; the big title stays only where there is no switch.
                    if (!state.lookActive) { TitleText("Sports Now", size = TvType.screenTitle); Spacer(Modifier.width(16.dp)) }
                    // Counts follow the chip (living room review #11: "135 on now" under NFL).
                    val games = shownNow.count { it.game != null && !isReplay(state, it) }; val replays = shownNow.count { isReplay(state, it) }
                    TvText(when {
                        !ui.loaded -> "Looking through the guide…"
                        else -> "${if (games > 0) "$games ${if (games == 1) "game" else "games"} · " else ""}${shownNow.size - replays} on now${if (replays > 0) "  ·  $replays ${if (replays == 1) "replay" else "replays"}" else ""}  ·  ${shownSoon.size} starting soon  ·  updated ${formatTime(ui.updatedAt / 1000)}"
                    }, color = t.textMuted, maxLines = 1)
                }
                LazyRow(contentPadding = PaddingValues(start = LocalGutter.current, end = LocalGutter.current, top = 12.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(chips) { _, c ->
                        PillButton(c?.label ?: "All", selected = c == ui.chip, onClick = { ui.chip = c })
                    }
                }
                LazyColumn(Modifier.fillMaxSize(), state = ui.column, contentPadding = PaddingValues(bottom = 60.dp)) {
                    item {
                        SectionTitle("On now", Modifier.padding(start = LocalGutter.current, top = 6.dp))
                        if (ui.loaded && shownNow.isEmpty()) TvText(if (ui.chip == null) "No sports on right now in your lineup." else "No ${ui.chip!!.label} on right now.",
                            color = t.textMuted, modifier = Modifier.padding(start = LocalGutter.current, top = 10.dp, bottom = 10.dp))
                        else Box(Modifier.onFocusChanged { onRow[0] = it.hasFocus }) { SportsRow(state, shownNow, ui.nowRow, ui.focusKey, live = true, firstFocus = firstCard, covered = { menu != null || feedsFor != null },
                            onPlay = { c -> play(c, shownNow, "sports:now", null) }, onFeeds = { c -> feedsFor = c to shownNow }) { tl, r -> menu = tl to r } }
                    }
                    item {
                        SectionTitle("Starting soon", Modifier.padding(start = LocalGutter.current, top = 10.dp))
                        if (ui.loaded && shownSoon.isEmpty()) TvText("Nothing starts in the next hour.", color = t.textMuted, modifier = Modifier.padding(start = LocalGutter.current, top = 10.dp))
                        else SportsRow(state, shownSoon, ui.soonRow, ui.focusKey, live = false, firstFocus = if (shownNow.isEmpty()) firstCard else null, covered = { menu != null || feedsFor != null },
                            onPlay = { c -> play(c, shownSoon, "sports:soon", null) }, onFeeds = { c -> feedsFor = c to shownSoon }) { tl, r -> menu = tl to r }
                    }
                }
            }
        }
        menu?.let { (tl, r) -> OptionsMenu(state, tl, r) { menu = null } }
        feedsFor?.let { (card, row) ->
            val g = card.game!!
            val group = FeedGroup("game:${g.league.key}:${g.id}", card.feeds.map { it.channel })
            FeedPicker(state, group, "${g.away.displayName} at ${g.home.displayName}", null,
                onChoose = { id -> state.feeds.setPick(group, id); feedsFor = null; play(card, row, "sports:now", card.feeds.firstOrNull { it.channel.streamId == id }?.channel) },
                onTest = null, // Settings > Advanced (1.17 cuts)
                onDismiss = { feedsFor = null })
        }
        Toast(state.toast)
    }
    }
}

@Composable
private fun SportsRow(state: AppState, cards: List<SportsCard>, rowState: androidx.compose.foundation.lazy.LazyListState, restoreKey: String?, live: Boolean, firstFocus: FocusRequester?,
                      /** A menu is over the list: focus comes back to the card after it. */ covered: () -> Boolean,
                      onPlay: (SportsCard) -> Unit, onFeeds: (SportsCard) -> Unit, onOptions: (Tile, BrowseRow) -> Unit) {
    val channels = cards.map { it.best.channel }
    val keys = cards.map { it.key }
    val ui = state.sportsUi
    // 1.49.2: the keys as last shown. A card that loses focus while it's still one of them was left by the viewer; one that isn't was taken away.
    val shown = remember { arrayOf(keys) }; shown[0] = keys
    LaunchedEffect(keys) {
        val f = ui.focusedCard ?: return@LaunchedEffect
        if (f.second == live && f.first !in keys && ui.focusedIndex >= 0) { ui.lostRowLive = live; ui.lostFocusAt = ui.focusedIndex.coerceAtMost(keys.size - 1) }
    }
    LazyRow(state = rowState, contentPadding = PaddingValues(start = LocalGutter.current, end = 160.dp, top = 14.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(Dims.gap)) {
        itemsIndexed(cards, key = { _, it -> it.key }) { i, card ->
            val row = BrowseRow(if (live) "sports:now" else "sports:soon", "Sports Now", channels.map { Tile.Live(it) }, RowStyle.LIVE, section = card.best.section?.let { 'l' to it })
            val restore = remember { FocusRequester() }
            // A refresh that removes the focused card (it ended, or joined a game) puts focus on the card now in its place.
            if (state.sportsUi.lostFocusAt == i && state.sportsUi.lostRowLive == live) LaunchedEffect(cards.size) {
                delay(16); if (runCatching { restore.requestFocus() }.getOrDefault(false)) state.sportsUi.lostFocusAt = -1
            }
            // Back from the player: the card that was played takes focus again (once), wherever it sits now.
            if (card.key == restoreKey) LaunchedEffect(Unit) { delay(16); if (runCatching { restore.requestFocus() }.getOrDefault(false)) state.sportsUi.focusKey = null }
            var m: Modifier = Modifier.focusRequester(restore)
            if (i == 0 && firstFocus != null) m = m.focusRequester(firstFocus)
            SportsCard(state, card.best, card, live, modifier = m.onFocusChanged {
                if (it.isFocused) { ui.focusedCard = card.key to live; ui.focusedIndex = i }
                else if (ui.focusedCard == card.key to live && card.key in shown[0] && !covered() && (state.screen as? me.proctor.shieldplayer.Screen.Browse)?.tab == Tab.SPORTS) ui.focusedCard = null // (opening the player isn't leaving it)
            },
                onClick = { onPlay(card) },
                onLongClick = { state.runAfterOkUp { if (card.game != null && card.feeds.size > 1) onFeeds(card) else onOptions(Tile.Live(card.best.channel), row) } })
        }
    }
}

@Composable
private fun SportsCard(state: AppState, item: SportsItem, card: SportsCard, live: Boolean, modifier: Modifier, onClick: () -> Unit, onLongClick: () -> Unit) {
    val t = theme
    val shape = RoundedCornerShape(t.cardRadius)
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    if (focused && UiProbe.on) androidx.compose.runtime.SideEffect { UiProbe.values["sports_focus"] = card.key }
    val game: Game? = card.game?.takeIf { it.live || it.final }
    val nowSec = System.currentTimeMillis() / 1000
    val desc = buildString {
        append(item.tag.label).append(": ").append(card.game?.let { "${it.away.displayName} at ${it.home.displayName}" } ?: item.title).append(", on ").append(item.channel.name)
        if (card.feeds.size > 1) append(", ${card.feeds.size} feeds, hold OK to pick one")
        game?.let { append(", ").append(it.scoreLine).append(", ").append(it.detail) }
        if (live && isReplay(state, card)) append(", replay")
        if (!live) append(", starts in ${((item.start - nowSec) / 60).coerceAtLeast(0)} minutes")
    }
    Card(onClick = onClick, onLongClick = onLongClick, interactionSource = interaction,
        modifier = modifier.a11y(desc).width(300.dp).height(156.dp).focusRing(focused, t.cardRadius, t.focusScale),
        shape = CardDefaults.shape(shape), colors = CardDefaults.colors(containerColor = t.tile, focusedContainerColor = t.tileFocused),
        scale = CardDefaults.scale(focusedScale = t.focusScale),
        border = CardDefaults.border(border = Border(BorderStroke(1.dp, t.panelBorder), shape = shape), focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape)),
        glow = CardDefaults.glow(focusedGlow = Glow(t.glow, t.glowElevation))) {
        Box(Modifier.fillMaxSize()) {
            // Living room review #27: the logo has its own column; the title never runs under it.
            ChannelArt(item.channel, Modifier.fillMaxHeight().width(SportsCardDims.LOGO).align(Alignment.TopEnd), monogramSize = 24.sp, artPadding = 10.dp)
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color(0xF2000000), 0.62f to Color(0xB3000000), 1f to Color(0x33000000))))
            Column(Modifier.fillMaxSize().padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val (kind, label) = me.proctor.shieldplayer.SportsBadge.of(live, item.event, item.title, live && isRerun(state, card), item.start, nowSec)
                    Box(Modifier.clip(RoundedCornerShape(5.dp)).background(sportsBadgeColor(kind)).padding(horizontal = 6.dp)) {
                        Text(label, color = Color.White, fontSize = 16.sp, fontWeight = t.titleWeight, fontFamily = t.font)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text((if (item.mine) "★ " else "") + item.tag.label, color = if (item.mine) t.favorite else Color.White.copy(alpha = 0.85f), fontSize = 16.sp, fontFamily = t.font, fontWeight = t.titleWeight, maxLines = 1)
                }
                Spacer(Modifier.height(6.dp))
                Text(card.game?.let { "${it.away.displayName} at ${it.home.displayName}" } ?: item.title, color = Color.White, fontSize = 20.sp, fontWeight = t.titleWeight, fontFamily = t.font, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 23.sp,
                    modifier = Modifier.fillMaxWidth().padding(end = SportsCardDims.TITLE_END))
                Spacer(Modifier.weight(1f))
                if (game != null) Text("${game.scoreLine}   ${game.detail}".trim(), color = t.accent, fontSize = 16.sp, fontWeight = t.titleWeight, fontFamily = t.font, maxLines = 1)
                Text(if (card.feeds.size > 1) "Feeds (${card.feeds.size})  ·  ${item.channel.name}" else listOfNotNull(item.channel.number?.toString(), item.channel.name).joinToString("  "), color = Color.White.copy(alpha = 0.8f), fontSize = 16.sp, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (live) {
                    Spacer(Modifier.height(4.dp))
                    val total = (item.stop - item.start).coerceAtLeast(1)
                    ProgressLine(((nowSec - item.start).toFloat() / total), Modifier.fillMaxWidth().size(width = 0.dp, height = 4.dp))
                } else Text("${formatTime(item.start)} – ${formatTime(item.stop)}", color = Color.White.copy(alpha = 0.7f), fontSize = 16.sp, fontFamily = t.font)
            }
        }
    }
}

@Composable
internal fun sportsBadgeColor(kind: me.proctor.shieldplayer.SportsBadge.Kind) = when (kind) { me.proctor.shieldplayer.SportsBadge.Kind.SOON -> theme.accent; me.proctor.shieldplayer.SportsBadge.Kind.REPLAY -> Color(0xFF5A5F66); else -> Color(0xFFE5202E) }

/** Over at ESPN, or a rerun by the same word the Other games row goes by (AppState.reruns). */
private fun isRerun(state: AppState, card: SportsCard) = card.game?.final == true || card.game == null && me.proctor.shieldplayer.game.RerunJudge.id(card.best) in state.sportsUi.reruns
private fun isReplay(state: AppState, card: SportsCard) = me.proctor.shieldplayer.SportsBadge.of(true, card.best.event, card.best.title, isRerun(state, card), 0, 0).first == me.proctor.shieldplayer.SportsBadge.Kind.REPLAY

/** Living room review #27: the Sports Now card's logo column and the title's room beside it (300 dp card). */
object SportsCardDims {
    val LOGO = 96.dp
    /** Card padding is 12 dp, so the title stops 84 dp short of the content's end: right at the logo's edge. */
    val TITLE_END = LOGO - 12.dp
}
