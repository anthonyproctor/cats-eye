package me.proctor.shieldplayer.ui

import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Glow
import me.proctor.shieldplayer.AccentId
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.LayoutStyle
import me.proctor.shieldplayer.LookId
import kotlinx.coroutines.launch
import me.proctor.shieldplayer.ui.looks.LookThemes

/**
 * Settings > Appearance (1.17): the Look (with a live preview drawn in that Look's palette and the chosen accent),
 * the accent color, and Home (the Look's Home or the guide). Both are remembered per profile.
 */
@Composable
fun AppearanceSection(state: AppState, firstFocus: FocusRequester) {
    val t = theme
    SectionTitle("Appearance", Modifier.padding(start = Dims.gutter, top = 4.dp))
    TvText("For ${state.profile?.name ?: "this profile"}. The Look changes the menus, Home's hero and show pages; everything else stays where it is.",
        color = t.textMuted, maxLines = 2, modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 6.dp))
    PillRow(Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 14.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        LookId.entries.forEach { id ->
            val selected = id == state.look
            val accent = state.lookPrefs?.accents?.get(id) ?: id.defaultAccent
            LookChoice(id, accent, selected, onClick = { state.chooseLook(id) },
                modifier = if (id == state.look) Modifier.focusRequester(firstFocus) else Modifier)
        }
    }
    TvText("Accent", weight = t.titleWeight, modifier = Modifier.padding(start = Dims.gutter, top = 18.dp))
    PillRow(Modifier.padding(start = Dims.gutter, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        AccentId.entries.forEach { a ->
            val selected = a == state.accent
            PillButton((if (selected) "✓  " else "") + a.label + if (a == state.look.defaultAccent) " (default)" else "", selected = selected,
                onClick = { state.chooseAccent(a) },
                leading = { Box(Modifier.size(18.dp).clip(CircleShape).background(Color(a.argb))) })
        }
    }
    // 1.19: Size, in every Look. Compact (the default) fits two or more rows under a smaller hero; Comfortable is 1.18.
    TvText("Size", weight = t.titleWeight, modifier = Modifier.padding(start = Dims.gutter, top = 18.dp))
    PillRow(Modifier.padding(start = Dims.gutter, top = 8.dp).probe("sizepills"), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        me.proctor.shieldplayer.UiSize.entries.forEach { z ->
            val selected = z == state.uiSize
            PillButton((if (selected) "✓  " else "") + z.label + if (z == me.proctor.shieldplayer.UiSize.COMPACT) " (default)" else "", selected = selected,
                onClick = { state.chooseSize(z) })
        }
    }
    TvText("Compact: a smaller hero, slimmer buttons and smaller cards, so more rows fit. Comfortable: bigger, as before.",
        color = t.textMuted, size = TvType.meta, maxLines = 2, modifier = Modifier.padding(start = Dims.gutter, top = 6.dp, end = Dims.gutter))
    // 1.22: the hero pinned at the top while browsing the rows (Prime Video's pattern), or 1.21's slide-away hero.
    if (state.look != LookId.PILLS) {
        TvText("Hero while browsing rows", weight = t.titleWeight, modifier = Modifier.padding(start = Dims.gutter, top = 18.dp))
        PillRow(Modifier.padding(start = Dims.gutter, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            me.proctor.shieldplayer.HeroMode.entries.forEach { m ->
                val selected = m == state.heroMode
                PillButton((if (selected) "✓  " else "") + m.label + if (m == me.proctor.shieldplayer.HeroMode.PINNED) " (default)" else "", selected = selected,
                    onClick = { state.chooseHeroMode(m) })
            }
        }
    }
    // 1.17: the hero's muted trailer after a moment on a title (Cinematic and Library rail). Off: the backdrop only.
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var trailers by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(TrailerPreviews.browse(ctx)) }
    val noTrailers = state.light || TrailerLauncher.isFireTv(ctx)
    PillRow(Modifier.padding(start = Dims.gutter, top = 18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        PillButton(if (trailers) "\u2713  Play trailers when browsing" else "Play trailers when browsing: off", selected = trailers,
            onClick = { trailers = !trailers; TrailerPreviews.setBrowse(ctx, trailers) })
        if (noTrailers) TvText(if (state.light) "Not in Light mode" else "Not on Fire TV", color = t.textMuted, size = TvType.meta)
    }
    // Living room 1.17 #5: off unless turned on, and honest about why.
    TvText("Off by default: on some TVs, including the Shield, the small trailer behind the picture at the top shows no video. Trailer on a movie page plays full screen.",
        color = t.textMuted, size = TvType.meta, maxLines = 2, modifier = Modifier.padding(start = Dims.gutter, top = 6.dp, end = Dims.gutter))
    TvText("Home", weight = t.titleWeight, modifier = Modifier.padding(start = Dims.gutter, top = 18.dp))
    PillRow(Modifier.padding(start = Dims.gutter, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(LayoutStyle.LOOK, LayoutStyle.GUIDE).forEach { l ->
            PillButton((if (state.layout == l) "✓  " else "") + layoutName(state, l), selected = state.layout == l, onClick = { state.chooseLayout(l) })
        }
    }
}

/** A Look's card: a small live preview in its own palette and accent, then its name and one line about it. */
@Composable
private fun LookChoice(id: LookId, accent: AccentId, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val t = theme
    val shape = RoundedCornerShape(t.cardRadius)
    // Sized for the Settings pane (three across in 1.17's two-pane Settings); the preview is drawn at 256 x 144 and scaled.
    Column(Modifier.width(188.dp)) {
        Card(onClick = onClick,
            modifier = modifier.a11y("Look: ${id.label}${if (selected) ", selected" else ""}. ${id.blurb}").width(188.dp).height(106.dp).probeFocus("look:${id.name}"),
            shape = CardDefaults.shape(shape),
            colors = CardDefaults.colors(containerColor = Color.Black, focusedContainerColor = Color.Black),
            scale = CardDefaults.scale(focusedScale = 1.05f),
            border = CardDefaults.border(
                border = Border(BorderStroke(if (selected) 3.dp else 1.dp, if (selected) t.accent else t.panelBorder), shape = shape),
                focusedBorder = Border(BorderStroke(3.dp, Color.White), shape = shape)),
            glow = CardDefaults.glow(focusedGlow = Glow(Color.Transparent, 0.dp))) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Box(Modifier.requiredSize(256.dp, 144.dp).graphicsLayer { scaleX = 188f / 256f; scaleY = 188f / 256f }) { LookPreview(id, accent) }
            }
        }
        Spacer(Modifier.height(10.dp))
        TvText((if (selected) "✓  " else "") + id.label, weight = t.titleWeight)
        TvText(id.blurb, color = t.textMuted, size = TvType.meta, maxLines = 2)
    }
}

/**
 * The preview thumbnail: each Look's composition in miniature (nav, hero, a row of cards), drawn from its real
 * palette and the accent, so it always matches what choosing it does. No images: cheap to draw.
 */
@Composable
fun LookPreview(id: LookId, accent: AccentId) {
    val p = LookThemes.of(id, accent)
    val art = Brush.linearGradient(listOf(p.accent.copy(alpha = 0.55f), Color(0xFF2A3440), p.backgroundSolid))
    val card = Color.White.copy(alpha = 0.16f)
    Box(Modifier.fillMaxSize().background(p.backgroundSolid)) {
        when (id) {
            LookId.CINEMATIC -> {
                Box(Modifier.fillMaxWidth().fillMaxHeight(0.62f).background(art))
                Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to p.backgroundSolid, 0.5f to Color.Transparent)))
                Column(Modifier.padding(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        repeat(5) { i -> Column { Box(Modifier.size(18.dp, 4.dp).background(if (i == 0) Color.White else p.textMuted.copy(alpha = 0.6f)))
                            Spacer(Modifier.height(2.dp)); Box(Modifier.size(10.dp, 2.dp).background(if (i == 0) p.accent else Color.Transparent)) } }
                    }
                    Spacer(Modifier.height(14.dp))
                    Box(Modifier.size(80.dp, 9.dp).background(Color.White))
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.size(56.dp, 4.dp).background(p.textMuted))
                    Spacer(Modifier.height(7.dp))
                    Box(Modifier.size(40.dp, 11.dp).clip(RoundedCornerShape(6.dp)).background(Color.White))
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) { repeat(4) { Box(Modifier.size(52.dp, 29.dp).clip(RoundedCornerShape(3.dp)).background(card)) } }
                }
            }
            LookId.PILLS -> {
                Box(Modifier.fillMaxSize().background(art))
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.3f to Color.Transparent, 0.75f to p.backgroundSolid)))
                Column(Modifier.padding(10.dp)) {
                    Row(Modifier.clip(RoundedCornerShape(50)).background(Color(0x9E0A1013)).padding(3.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        Box(Modifier.size(22.dp, 9.dp).clip(RoundedCornerShape(50)).background(p.accent))
                        repeat(4) { Box(Modifier.size(16.dp, 9.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.12f))) }
                    }
                    Spacer(Modifier.height(8.dp))
                    Column(Modifier.padding(start = 130.dp)) { Box(Modifier.size(70.dp, 8.dp).background(Color.White)); Spacer(Modifier.height(5.dp)); Box(Modifier.size(90.dp, 4.dp).background(p.textMuted)) }
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.Bottom) {
                        Box(Modifier.size(30.dp, 45.dp).clip(RoundedCornerShape(4.dp)).background(card), contentAlignment = Alignment.Center) {
                            Box(Modifier.size(11.dp).clip(CircleShape).background(p.accent))
                        }
                        repeat(5) { Box(Modifier.size(27.dp, 40.dp).clip(RoundedCornerShape(4.dp)).background(card)) }
                    }
                }
            }
            LookId.RAIL -> Row(Modifier.fillMaxSize()) {
                Column(Modifier.width(44.dp).fillMaxHeight().background(p.panel).padding(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(Modifier.fillMaxWidth().height(9.dp).clip(RoundedCornerShape(3.dp)).background(p.accent))
                    repeat(5) { Box(Modifier.fillMaxWidth(0.8f).height(5.dp).background(p.textMuted.copy(alpha = 0.6f))) }
                }
                Column(Modifier.padding(8.dp)) {
                    Box(Modifier.fillMaxWidth().height(62.dp).clip(RoundedCornerShape(8.dp)).background(art)) {
                        Column(Modifier.padding(8.dp)) {
                            Box(Modifier.size(60.dp, 7.dp).background(Color.White)); Spacer(Modifier.height(5.dp))
                            Box(Modifier.size(30.dp, 9.dp).clip(RoundedCornerShape(3.dp)).background(p.accent))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) { repeat(3) { Box(Modifier.size(56.dp, 32.dp).clip(RoundedCornerShape(5.dp)).background(card)) } }
                }
            }
        }
    }
}

/** Settings > Advanced (1.17): the remote key hints, then the technical tools moved out of the player and lists. */
@Composable
fun AdvancedSection(state: AppState) {
    val t = theme
    SectionTitle("Advanced", Modifier.padding(start = Dims.gutter, top = 28.dp))
    TvText("Remote key hints", weight = t.titleWeight, modifier = Modifier.padding(start = Dims.gutter, top = 10.dp))
    PillRow(Modifier.padding(start = Dims.gutter, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf("auto" to "First few times only", "on" to "Always", "off" to "Never").forEach { (k, label) ->
            PillButton((if (state.hintMode == k) "✓  " else "") + label, selected = state.hintMode == k, onClick = { state.hintMode = k })
        }
    }
    // 1.21: the decoded-picture cache's use and size (Light mode and low-RAM devices size it by the device).
    val (used, max) = me.proctor.shieldplayer.Images.memoryUse()
    TvText("Pictures in memory: ${used / 1024} of ${max / 1024} MB", color = t.textMuted,
        modifier = Modifier.padding(start = Dims.gutter, top = 12.dp).probe("memuse"))
    // 1.22: the private problem log (kept on this TV only; tools/problem_log.py reads it over adb).
    var problems by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<List<me.proctor.shieldplayer.ProblemLog.Entry>?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    PillRow(Modifier.padding(start = Dims.gutter, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        PillButton("Playback problems\u2026", onClick = { scope.launch { problems = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { me.proctor.shieldplayer.ProblemLog.all() } } })
        TvText("Kept on this TV only", color = t.textMuted, size = TvType.meta)
    }
    problems?.let { list -> ProblemsPanel(list, onClear = { scope.launch { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { me.proctor.shieldplayer.ProblemLog.clear() }; problems = emptyList() } }) { problems = null } }
}

/** 1.22: the newest playback problems (Settings > Advanced). Back or Close leaves. */
@Composable
private fun ProblemsPanel(list: List<me.proctor.shieldplayer.ProblemLog.Entry>, onClear: () -> Unit, onDismiss: () -> Unit) {
    val t = theme
    val first = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.activity.compose.BackHandler { onDismiss() }
    androidx.compose.runtime.LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    androidx.compose.ui.window.Popup(onDismissRequest = onDismiss, properties = androidx.compose.ui.window.PopupProperties(focusable = true)) {
        Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
            Panel(Modifier.width(820.dp).trapFocus(), color = t.overlayPanel) {
                androidx.compose.foundation.layout.Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TitleText("Playback problems", size = TvType.rowTitle)
                    TvText(if (list.isEmpty()) "Nothing recorded." else "Newest first, ${minOf(list.size, 12)} of ${list.size}. Titles stay on this TV.", color = t.textMuted, size = TvType.meta)
                    list.asReversed().take(12).forEach { e -> TvText(e.line(), size = TvType.floor, color = t.text, maxLines = 1) }
                    PillRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PillButton("Close", onClick = onDismiss, modifier = Modifier.focusRequester(first))
                        if (list.isNotEmpty()) PillButton("Clear", onClick = onClear)
                    }
                }
            }
        }
    }
}

/**
 * Settings > Audio (1.17): volume leveling (on by default) and its boost, so live TV plays about as loud as the
 * streaming apps. Per-channel volume is in the live player (Hold OK > Picture & sound).
 */
@Composable
fun AudioSection(state: AppState) {
    val t = theme
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var leveling by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(me.proctor.shieldplayer.AudioLevel.leveling(ctx)) }
    var boost by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(me.proctor.shieldplayer.AudioLevel.boost(ctx)) }
    SectionTitle("Audio", Modifier.padding(start = Dims.gutter, top = 28.dp))
    TvText(if (me.proctor.shieldplayer.AudioLevel.passthroughNow) "Not available while sending surround to your receiver: its volume is the receiver's."
        else "Volume leveling evens out loud ads and quiet channels and plays live TV about as loud as streaming apps.",
        color = t.textMuted, maxLines = 2, modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 6.dp))
    PillRow(Modifier.padding(start = Dims.gutter, top = 10.dp).probe("audio"), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        PillButton(if (leveling) "✓  Volume leveling" else "Volume leveling: off", selected = leveling,
            onClick = { leveling = !leveling; me.proctor.shieldplayer.AudioLevel.setLeveling(ctx, leveling) })
        if (leveling) me.proctor.shieldplayer.AudioLevel.Boost.entries.forEach { b ->
            PillButton((if (b == boost) "✓  " else "") + "Boost: " + b.label, selected = b == boost,
                onClick = { boost = b; me.proctor.shieldplayer.AudioLevel.setBoost(ctx, b) })
        }
    }
}
