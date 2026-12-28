package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import kotlinx.coroutines.delay
import me.proctor.shieldplayer.game.GameStop
import me.proctor.shieldplayer.game.GameZap
import me.proctor.shieldplayer.game.GameData
import me.proctor.shieldplayer.game.DelayedWake
import me.proctor.shieldplayer.game.NflChannels
import me.proctor.shieldplayer.game.ShownScore

/**
 * 1.23 Other games: a row of the live games along the bottom (their teams first, 1.49: RedZone and NFL Network, then games
 * they have a bet on, then their fantasy players' games, then the closest; the sport they're watching before the others),
 * each with its score as the TV shows it (behind live by the channel's delay). OK tunes the best feed; Back closes the
 * row and stays on this game. Display and tune only.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun BoxScope.OtherGamesRow(ring: List<GameStop>, loaded: Boolean, currentStreamId: String, shown: (GameStop) -> ShownScore?, nextAt: (GameStop) -> Long?,
                           onPick: (GameStop) -> Unit, onDismiss: () -> Unit) {
    val t = theme
    BackHandler { onDismiss() }
    val first = remember { FocusRequester() }
    val list = rememberLazyListState()
    // 1.49: the minute's refresh never reshuffles the row under the viewer.
    val kept = remember { arrayOf(emptyList<String>()) }
    val stops = remember(ring) { (if (kept[0].isEmpty()) GameZap.opened(ring, currentStreamId) else GameZap.hold(kept[0], ring)).also { l -> kept[0] = l.map { it.key } } }
    // 1.49: each score shows the moment it's due. They were read only when a card happened to be drawn, so a card scrolled
    // into view had its score and the ones already on screen went without until the next refresh.
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(stops) {
        while (true) {
            val due = stops.mapNotNull(nextAt).minOrNull()?.let { it - GameData.clock() + DelayedWake.MARGIN_MS } ?: LOOK_MS
            delay(due.coerceIn(DelayedWake.MARGIN_MS, LOOK_MS))
            if (GameData.foreground) tick++
        }
    }
    val scores = remember(stops, tick) { stops.map(shown) }
    val here = GameZap.indexOf(stops, currentStreamId)
    // Focus lands once (review A 5: a refresh never pulls it back): on the game playing now, else the first. The list can
    // arrive after the row opens, so it waits for one, then a few tries while the row composes.
    val start = if (here >= 0) here else 0
    var landed by remember { mutableStateOf(false) }
    // 1.49: the focused card (key and place). When its game ends, focus goes to the card now in its place.
    val focused = remember { arrayOf<Any?>(null, 0) }
    var aim by remember { mutableStateOf<String?>(null) }
    val keys = remember(stops) { OtherGamesKeys.of(stops.map { it.key }) }
    LaunchedEffect(keys, loaded) {
        if (stops.isEmpty() && !loaded) return@LaunchedEffect
        val before = focused[0]
        if (stops.isEmpty()) focused[0] = null
        if (landed && before in keys) return@LaunchedEffect
        val lost = landed && before != null // (after "No live games" there's no place to go back to: the game on now again)
        val to = if (lost) (focused[1] as Int).coerceIn(0, maxOf(0, stops.size - 1)) else start
        aim = keys.getOrNull(to)
        // Two cards before it stay in view (RedZone and NFL Network, or their own team's game).
        if (!lost) runCatching { list.scrollToItem(maxOf(0, to - BEFORE)) }
        repeat(20) { delay(16); if (runCatching { first.requestFocus() }.getOrDefault(false)) { landed = true; return@LaunchedEffect }; delay(34) }
    }
    // Review A 4: Up and Down stay in the row (focus never wanders into the companion panel behind it).
    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(250.dp)
        .onPreviewKeyEvent { ev ->
            // Garage 1.23: with a card focused, Back never reached the BackHandler (the focus system used it to drop
            // focus, leaving the row up with nothing focused). The row handles Back itself, on the key-up, both halves.
            if (ev.key == Key.Back) { if (ev.type == KeyEventType.KeyUp && !ev.nativeKeyEvent.isCanceled) onDismiss(); return@onPreviewKeyEvent true }
            ev.key == Key.DirectionUp || ev.key == Key.DirectionDown
        }
        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000), Color(0xF5000000)))).probe("other_games")) {
        Column(Modifier.align(Alignment.BottomStart).padding(bottom = 28.dp)) {
            TitleText("Other games", Modifier.padding(start = Dims.gutter, bottom = 10.dp), size = TvType.rowTitle, color = Color.White)
            if (stops.isEmpty()) {
                // Something focusable, so the D-pad and Back stay here.
                Box(Modifier.padding(start = Dims.gutter).probeFocus("og:none").focusRequester(first).focusable().a11y("No live games")) {
                    TvText(if (loaded) "No live games right now. Back returns to the game." else "Looking for live games…", color = t.textMuted)
                }
            } else {
            val px = with(LocalDensity.current) { EDGE.dp.toPx() }; val edge = remember(px) { EdgeSpec(px) } // the focused card's grown edge is never cut
            CompositionLocalProvider(LocalBringIntoViewSpec provides edge) { LazyRow(state = list, contentPadding = PaddingValues(horizontal = Dims.gutter), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // 1.22.3 lesson (a repeated key crashed the Compact list): keys are made unique even if a game repeats.
                itemsIndexed(stops, key = { i, _ -> keys[i] }) { i, s ->
                    val c = OtherGamesCard.of(s, scores.getOrNull(i), i == here)
                    Surface(onClick = { onPick(s) },
                        modifier = Modifier.width(if (c.wide) 280.dp else 240.dp).height(CARD_H.dp).probeFull("og:${keys[i]}").probeFocus("og:${keys[i]}").a11y(c.spoken)
                            .onFocusChanged { if (it.isFocused) { focused[0] = keys[i]; focused[1] = i } }
                            .let { if (keys[i] == aim) it.focusRequester(first) else it },
                        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
                        colors = ClickableSurfaceDefaults.colors(containerColor = t.tile, contentColor = t.text, focusedContainerColor = t.text, focusedContentColor = t.backgroundSolid),
                        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f)) {
                        Column(Modifier.fillMaxHeight().padding(horizontal = 16.dp), verticalArrangement = Arrangement.Center) {
                            androidx.tv.material3.Text(c.title, fontSize = 20.sp, lineHeight = 24.sp, fontWeight = t.titleWeight, fontFamily = t.font, maxLines = if (c.wide) 2 else 1, overflow = TextOverflow.Ellipsis)
                            c.lines.forEachIndexed { n, line ->
                                androidx.tv.material3.Text(line, fontSize = 16.sp, lineHeight = 20.sp, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = androidx.tv.material3.LocalContentColor.current.copy(alpha = if (n == 0) 0.8f else 0.65f))
                            }
                        }
                    }
                }
            } } }
        }
    }
}

/** How many cards before the one playing now are in view as the row opens. */
private const val BEFORE = 2
private const val EDGE = 24
/** How long the row goes without looking at its scores again, whatever they said was due. */
private const val LOOK_MS = 5_000L
private const val CARD_H = 92

/** One card's words. A game: score (or teams), period and league, channel. An event with no score: its title on two lines, then sport and channel. */
data class OtherGamesCard(val title: String, val lines: List<String>, val wide: Boolean) {
    val spoken get() = (listOf(title) + lines).joinToString(", ").replace("  \u00B7  ", ", ")

    companion object {
        /** Every card whose score isn't due yet says the same thing. */
        const val WAITING = "Score soon"
        private fun join(vararg s: String?) = s.filterNot { it.isNullOrEmpty() }.joinToString("  \u00B7  ")

        fun of(s: GameStop, score: ShownScore?, here: Boolean): OtherGamesCard {
            val tags = arrayOf(if (here) "Watching" else null, if (s.mine) "★ Yours" else null)
            return when {
                s.scored -> OtherGamesCard(score?.line ?: s.name, listOf(join(score?.period ?: WAITING, s.label), join(*tags, s.channel.name)), false)
                s.nfl != null -> OtherGamesCard(s.name, listOf(if (s.nfl == NflChannels.Kind.REDZONE) "Every game, live" else "On now", join(*tags, s.channel.name)), false)
                else -> OtherGamesCard(s.name, listOf(join(s.label, *tags, s.channel.name)), true)
            }
        }
    }
}

/** Unique LazyRow keys: a repeat gets "#2", "#3" (the same rule as the 1.22.3 hotfix's CompanionFocus.uniqueKeys). */
object OtherGamesKeys {
    fun of(keys: List<String>): List<String> {
        val seen = HashMap<String, Int>()
        return keys.map { k -> val n = (seen[k] ?: 0) + 1; seen[k] = n; if (n == 1) k else "$k#$n" }
    }
}
