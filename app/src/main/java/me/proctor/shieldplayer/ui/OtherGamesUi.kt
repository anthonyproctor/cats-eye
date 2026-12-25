package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import kotlinx.coroutines.delay
import me.proctor.shieldplayer.game.GameStop
import me.proctor.shieldplayer.game.GameZap
import me.proctor.shieldplayer.game.Game

/**
 * 1.23 Other games: a row of the live games along the bottom (their teams first, then games they have a bet on, then their
 * fantasy players' games, then the closest), each with its score as the TV shows it (behind live by the panel delay).
 * OK tunes the game's best feed; Back closes the row and stays on this game. Display and tune only.
 */
@Composable
fun BoxScope.OtherGamesRow(stops: List<GameStop>, loaded: Boolean, currentStreamId: String, shown: (GameStop) -> Game?, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    val t = theme
    BackHandler { onDismiss() }
    val first = remember { FocusRequester() }
    val list = rememberLazyListState()
    val here = GameZap.indexOf(stops, currentStreamId)
    // Focus lands once (review A 5: a refresh never pulls it back): on the game playing now, else the first. The list can
    // arrive after the row opens, so it waits for one, then a few tries while the row composes.
    val start = if (here >= 0) here else 0
    var landed by remember { mutableStateOf(false) }
    LaunchedEffect(stops.isEmpty(), loaded) {
        if (landed || (stops.isEmpty() && !loaded)) return@LaunchedEffect
        runCatching { list.scrollToItem(start) }
        repeat(20) { if (runCatching { first.requestFocus() }.getOrDefault(false)) { landed = true; return@LaunchedEffect }; delay(50) }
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
                Box(Modifier.padding(start = Dims.gutter).focusRequester(first).focusable().a11y("No live games")) {
                    TvText(if (loaded) "No live games right now. Back returns to the game." else "Looking for live games…", color = t.textMuted)
                }
                return@Column
            }
            // 1.22.3 lesson (a repeated key crashed the Compact list): keys are made unique even if a game repeats.
            val keys = remember(stops) { OtherGamesKeys.of(stops.map { it.game.league.key + ":" + it.game.id }) }
            LazyRow(state = list, contentPadding = PaddingValues(horizontal = Dims.gutter), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(stops, key = { i, _ -> keys[i] }) { i, s ->
                    val g = shown(s)
                    val score = g?.let { "${it.away.abbr} ${it.away.score ?: "0"} at ${it.home.abbr} ${it.home.score ?: "0"}" } ?: "${s.game.away.abbr} at ${s.game.home.abbr}"
                    val sub = listOfNotNull(g?.let { GameZap.shortPeriod(it) } ?: "Live", if (i == here) "Watching" else null, if (s.mine) "★ Yours" else null).joinToString("  ·  ")
                    Surface(onClick = { onPick(i) }, modifier = Modifier.width(240.dp).a11y("$score, $sub").let { if (i == start) it.focusRequester(first) else it },
                        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
                        colors = ClickableSurfaceDefaults.colors(containerColor = t.tile, contentColor = t.text, focusedContainerColor = t.text, focusedContentColor = t.backgroundSolid),
                        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f)) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                            androidx.tv.material3.Text(score, fontSize = 20.sp, fontWeight = t.titleWeight, fontFamily = t.font, maxLines = 1)
                            androidx.tv.material3.Text(sub, fontSize = 16.sp, fontFamily = t.font, maxLines = 1,
                                color = androidx.tv.material3.LocalContentColor.current.copy(alpha = 0.75f))
                            androidx.tv.material3.Text(s.channel.name, fontSize = 16.sp, fontFamily = t.font, maxLines = 1,
                                color = androidx.tv.material3.LocalContentColor.current.copy(alpha = 0.6f))
                        }
                    }
                }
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
