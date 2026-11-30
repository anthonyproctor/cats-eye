package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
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
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.BrowseRow
import me.proctor.shieldplayer.LayoutStyle
import me.proctor.shieldplayer.RowStyle
import me.proctor.shieldplayer.SportTag
import me.proctor.shieldplayer.SportsItem
import me.proctor.shieldplayer.SportsNowPlan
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
    var now by remember { mutableStateOf<List<SportsItem>>(emptyList()) }
    var soon by remember { mutableStateOf<List<SportsItem>>(emptyList()) }
    var games by remember { mutableStateOf<Map<String, Game>>(emptyMap()) }
    var loaded by remember { mutableStateOf(false) }
    var chip by remember { mutableStateOf<SportTag?>(null) }
    var menu by remember { mutableStateOf<Pair<Tile, BrowseRow>?>(null) }
    var updatedAt by remember { mutableStateOf(0L) }
    val barFocus = remember { FocusRequester() }
    val firstCard = remember { FocusRequester() }
    TrackForeground()
    BackHandler(enabled = menu == null) { state.go(Tab.HOME) }

    // The tick: single flight by construction (one loop), 60 s apart, paused in the background, every pass caught.
    LaunchedEffect(state.rowsVersion, state.guide.data) {
        while (true) {
            if (GameData.foreground) runCatching {
                val (n, s) = withContext(Dispatchers.Default) { state.sportsNow() }
                now = n; soon = s; loaded = true; updatedAt = System.currentTimeMillis()
                state.lastSportsNow = n
                // Scores only for the leagues on screen, through 1.9's cached, backed-off scoreboard client.
                val leagues = SportsNowPlan.leagues(n)
                if (leagues.isNotEmpty()) games = withContext(Dispatchers.IO) {
                    val board = GameData.allToday(leagues)
                    n.filter { it.event }.mapNotNull { item ->
                        // Live games only: a pre-game time beside a programme that's already on would mislead.
                        (GameMatch.match(item.channel.name, item.title, board, item.section) as? GameMatch.Result.One)?.takeIf { it.game.live }?.let { item.channel.streamId to it.game }
                    }.toMap()
                }
            }
            delay(60_000)
        }
    }

    val chips = remember(now, soon) { SportsNowPlan.chips(now + soon) }
    LaunchedEffect(chips) { if (chip != null && chip !in chips) chip = null }
    val shownNow = remember(now, chip) { SportsNowPlan.filter(now, chip) }
    val shownSoon = remember(soon, chip) { SportsNowPlan.filter(soon, chip) }
    var focusedOnce by remember { mutableStateOf(false) }
    LaunchedEffect(loaded, shownNow.isEmpty(), shownSoon.isEmpty()) {
        if (!loaded || focusedOnce) return@LaunchedEffect
        focusedOnce = true
        runCatching { if (shownNow.isNotEmpty() || shownSoon.isNotEmpty()) firstCard.requestFocus() else barFocus.requestFocus() }
    }
    val side = state.layout == LayoutStyle.CINEMA || state.layout == LayoutStyle.HUB

    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            if (side) SideMenu(state, Tab.SPORTS, wide = state.layout == LayoutStyle.HUB, firstFocus = barFocus)
            Column(Modifier.fillMaxSize()) {
                if (!side) TopBar(state, Tab.SPORTS, firstFocus = barFocus) else Spacer(Modifier.height(Dims.safeTop))
                // Title and chips stay put; only the two rows scroll.
                run {
                        Row(Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            TitleText("Sports Now", size = TvType.screenTitle)
                            Spacer(Modifier.width(16.dp))
                            TvText(when {
                                !loaded -> "Looking through the guide…"
                                else -> "${now.size} on now  ·  ${soon.size} starting soon  ·  updated ${formatTime(updatedAt / 1000)}"
                            }, color = t.textMuted, maxLines = 1)
                        }
                        LazyRow(contentPadding = PaddingValues(start = Dims.gutter, end = Dims.gutter, top = 12.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            itemsIndexed(chips) { _, c ->
                                PillButton(c?.label ?: "All", selected = c == chip, onClick = { chip = c })
                            }
                        }
                    }
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 60.dp)) {
                    item {
                        SectionTitle("On now", Modifier.padding(start = Dims.gutter, top = 6.dp))
                        if (loaded && shownNow.isEmpty()) TvText(if (chip == null) "No sports on right now in your lineup." else "No ${chip!!.label} on right now.",
                            color = t.textMuted, modifier = Modifier.padding(start = Dims.gutter, top = 10.dp, bottom = 10.dp))
                        else SportsRow(state, shownNow, games, live = true, firstFocus = firstCard) { tl, r -> menu = tl to r }
                    }
                    item {
                        SectionTitle("Starting soon", Modifier.padding(start = Dims.gutter, top = 10.dp))
                        if (loaded && shownSoon.isEmpty()) TvText("Nothing starts in the next hour.", color = t.textMuted, modifier = Modifier.padding(start = Dims.gutter, top = 10.dp))
                        else SportsRow(state, shownSoon, emptyMap(), live = false, firstFocus = if (shownNow.isEmpty()) firstCard else null) { tl, r -> menu = tl to r }
                    }
                }
            }
        }
        menu?.let { (tl, r) -> OptionsMenu(state, tl, r) { menu = null } }
        Toast(state.toast)
    }
}

@Composable
private fun SportsRow(state: AppState, items: List<SportsItem>, games: Map<String, Game>, live: Boolean, firstFocus: FocusRequester?, onOptions: (Tile, BrowseRow) -> Unit) {
    val channels = items.map { it.channel }
    LazyRow(contentPadding = PaddingValues(start = Dims.gutter, end = 160.dp, top = 14.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(Dims.gap)) {
        itemsIndexed(items, key = { _, it -> it.channel.streamId }) { i, item ->
            val row = BrowseRow(if (live) "sports:now" else "sports:soon", "Sports Now", channels.map { Tile.Live(it) }, RowStyle.LIVE, section = item.section?.let { 'l' to it })
            SportsCard(state, item, games[item.channel.streamId], live,
                modifier = if (i == 0 && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier,
                onClick = { state.play("Sports Now", row.id, channels, i) },
                onLongClick = { state.runAfterOkUp { onOptions(Tile.Live(item.channel), row) } })
        }
    }
}

@Composable
private fun SportsCard(state: AppState, item: SportsItem, game: Game?, live: Boolean, modifier: Modifier, onClick: () -> Unit, onLongClick: () -> Unit) {
    val t = theme
    val shape = RoundedCornerShape(t.cardRadius)
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val nowSec = System.currentTimeMillis() / 1000
    val desc = buildString {
        append(item.tag.label).append(": ").append(item.title).append(", on ").append(item.channel.name)
        game?.let { append(", ").append(it.scoreLine).append(", ").append(it.detail) }
        if (!live) append(", starts in ${((item.start - nowSec) / 60).coerceAtLeast(0)} minutes")
    }
    Card(onClick = onClick, onLongClick = onLongClick, interactionSource = interaction,
        modifier = modifier.a11y(desc).width(300.dp).height(156.dp).focusRing(focused, t.cardRadius, t.focusScale),
        shape = CardDefaults.shape(shape), colors = CardDefaults.colors(containerColor = t.tile, focusedContainerColor = t.tileFocused),
        scale = CardDefaults.scale(focusedScale = t.focusScale),
        border = CardDefaults.border(border = Border(BorderStroke(1.dp, t.panelBorder), shape = shape), focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape)),
        glow = CardDefaults.glow(focusedGlow = Glow(t.glow, t.glowElevation))) {
        Box(Modifier.fillMaxSize()) {
            ChannelArt(item.channel, Modifier.fillMaxHeight().width(120.dp).align(Alignment.TopEnd), monogramSize = 26.sp, artPadding = 10.dp)
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color(0xF2000000), 0.62f to Color(0xB3000000), 1f to Color(0x33000000))))
            Column(Modifier.fillMaxSize().padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val (label, color) = if (live) (if (item.event) "LIVE" else "ON NOW") to Color(0xFFE5202E) else "IN ${((item.start - nowSec) / 60).coerceAtLeast(0)} MIN" to t.accent
                    Box(Modifier.clip(RoundedCornerShape(5.dp)).background(color).padding(horizontal = 6.dp)) {
                        Text(label, color = Color.White, fontSize = 13.sp, fontWeight = t.titleWeight, fontFamily = t.font)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text((if (item.mine) "★ " else "") + item.tag.label, color = if (item.mine) t.favorite else Color.White.copy(alpha = 0.85f), fontSize = 14.sp, fontFamily = t.font, fontWeight = t.titleWeight, maxLines = 1)
                }
                Spacer(Modifier.height(6.dp))
                Text(item.title, color = Color.White, fontSize = 20.sp, fontWeight = t.titleWeight, fontFamily = t.font, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 23.sp,
                    modifier = Modifier.fillMaxWidth(0.82f))
                Spacer(Modifier.weight(1f))
                if (game != null) Text("${game.scoreLine}   ${game.detail}".trim(), color = t.accent, fontSize = 16.sp, fontWeight = t.titleWeight, fontFamily = t.font, maxLines = 1)
                Text(listOfNotNull(item.channel.number?.toString(), item.channel.name).joinToString("  "), color = Color.White.copy(alpha = 0.8f), fontSize = 14.sp, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (live) {
                    Spacer(Modifier.height(4.dp))
                    val total = (item.stop - item.start).coerceAtLeast(1)
                    ProgressLine(((nowSec - item.start).toFloat() / total), Modifier.fillMaxWidth().size(width = 0.dp, height = 4.dp))
                } else Text("${formatTime(item.start)} – ${formatTime(item.stop)}", color = Color.White.copy(alpha = 0.7f), fontSize = 14.sp, fontFamily = t.font)
            }
        }
    }
}
