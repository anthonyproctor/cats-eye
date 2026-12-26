package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.HiddenItem
import me.proctor.shieldplayer.WhatsNew
import me.proctor.shieldplayer.titleCase

/** The small "NEW" tag on a section title or a channel card (1.14 What's new). */
@Composable
fun NewBadge(modifier: Modifier = Modifier) {
    val t = theme
    Box(modifier.clip(RoundedCornerShape(5.dp)).background(t.accent).padding(horizontal = 7.dp, vertical = 1.dp)) {
        Text("NEW", color = t.onAccent, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = t.font)
    }
}

/** "Hide this section?" after Hold OK in a category list. Hide is focused; Keep or Back leaves it. */
@Composable
fun HideSectionDialog(name: String, kind: String, onDone: (Boolean) -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    BackHandler { onDone(false) }
    // 1.16.2 (M5): asked again over a few frames, since the list behind may still hold focus on the first one.
    LaunchedEffect(Unit) { repeat(3) { runCatching { first.requestFocus() }; androidx.compose.runtime.withFrameNanos { } } }
    Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(520.dp).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(28.dp)) {
                TitleText("Hide this section?", size = TvType.rowTitle)
                Spacer(Modifier.height(6.dp))
                TvText("$kind: ${name.trim().titleCase()}", color = t.accent, maxLines = 2)
                Spacer(Modifier.height(6.dp))
                TvText("It leaves Home, the guide, lists, search and Sports Now for this profile. Settings › Hidden brings it back.", color = t.textMuted, maxLines = 3)
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    PillButton("Hide this section", primary = true, onClick = { onDone(true) }, modifier = Modifier.focusRequester(first))
                    PillButton("Keep", onClick = { onDone(false) })
                }
            }
        }
    }
}

/**
 * Settings > Hidden: hide whole countries or languages at once (the prefixes this lineup actually uses), and
 * everything hidden, each with Show. Per profile; synced through the hub when there is one.
 */
@Composable
fun HiddenOverlay(state: AppState, onClose: () -> Unit) {
    val t = theme
    var tick by remember { mutableIntStateOf(0) }
    val prefixes = remember(tick, state.rowsVersion) { state.sectionPrefixes() }
    val hidden = remember(tick, state.rowsVersion) { state.hiddenItems() }
    // Living room review #17: hidden sections first, so what you can undo is near the top.
    val sections = remember(tick, state.rowsVersion) { state.allSections().sortedBy { !it.third } }
    val hiddenNow = remember(sections) { sections.filter { it.third }.mapTo(HashSet()) { it.first to it.second } }
    var picked by remember { mutableStateOf<Set<Pair<Char, String>>>(emptySet()) }
    var lastRow by remember { mutableStateOf<Pair<Char, String>?>(null) }
    val rowFocus = remember { HashMap<Pair<Char, String>, FocusRequester>() }
    val first = remember { FocusRequester() }
    val action = remember { FocusRequester() }
    val (toHide, toShow) = me.proctor.shieldplayer.HiddenWords.actions(picked) { it in hiddenNow }
    fun bulk(hide: Boolean) {
        val which = picked.filter { (it in hiddenNow) != hide }
        state.setSectionsHidden(which, hide)
        picked = emptySet(); tick++
        // Focus goes back to the row you were on, not to Done.
        val back = lastRow?.let { rowFocus[it] }
        runCatching { (back ?: first).requestFocus() }
    }
    BackHandler { onClose() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xFF101214)).trapFocus().onPreviewKeyEvent { ev ->
        // Menu jumps to the action bar from anywhere in the list.
        if (picked.isNotEmpty() && ev.type == KeyEventType.KeyDown && ev.key == Key.Menu) { runCatching { action.requestFocus() }; true } else false
    }) {
        Column(Modifier.fillMaxSize()) {
            // The sticky action bar: Hide selected / Show selected while sections are ticked, and Done. Right from
            // any ticked list row jumps here in one press (it was about 65 presses Up on the Shield).
            Row(Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = Dims.safeTop, bottom = 8.dp).probe("hiddenbar"), verticalAlignment = Alignment.CenterVertically) {
                TitleText("Hidden", size = TvType.screenTitle)
                Spacer(Modifier.width(16.dp))
                TvText(if (picked.isNotEmpty()) "${picked.size} ticked  \u00B7  Right or Menu to act" else
                    state.profile?.let { "For ${it.name}" + if (state.sync.mode != me.proctor.shieldplayer.sync.SyncManager.Mode.NONE) ", on every TV" else ", on this TV" } ?: "",
                    color = if (picked.isNotEmpty()) t.accent else t.textMuted, maxLines = 1, modifier = Modifier.weight(1f))
                // 1.16.2 (M6): these buttons leave once nothing is ticked, so focus moves away before they go.
                if (toHide > 0) {
                    PillButton("Hide selected ($toHide)", primary = true, onClick = { bulk(true) }, modifier = Modifier.focusRequester(action).probeFocus("hideselected"))
                    Spacer(Modifier.width(12.dp))
                }
                if (toShow > 0) {
                    PillButton("Show selected ($toShow)", onClick = { bulk(false) }, modifier = if (toHide == 0) Modifier.focusRequester(action) else Modifier)
                    Spacer(Modifier.width(12.dp))
                }
                PillButton("Done", onClick = onClose, modifier = Modifier.focusRequester(first))
            }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Dims.gutter, end = Dims.gutter, bottom = 80.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Spacer(Modifier.height(8.dp))
                SectionTitle("Hidden now")
                TvText(if (hidden.isEmpty()) "Nothing is hidden. Hold OK on a section in a list, or on a channel, to hide it." else "Show brings it back everywhere.", color = t.textMuted)
            }
            items(hidden.size) { i ->
                val h = hidden[i]
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PillButton("Show", onClick = { state.showAgain(h); tick++ }, modifier = Modifier.width(120.dp))
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        TvText(if (h.kind == HiddenItem.Kind.PREFIX || h.kind == HiddenItem.Kind.ONLY || h.kind == HiddenItem.Kind.LANGUAGE) h.label else h.label.titleCase(), maxLines = 1)
                        TvText(h.detail, color = t.textMuted, size = TvType.small, maxLines = 1)
                    }
                }
            }
            item {
                Spacer(Modifier.height(16.dp))
                SectionTitle("Hide by country or language")
                TvText(me.proctor.shieldplayer.HiddenWords.prefixIntro(prefixes.size), color = t.textMuted, maxLines = 2)
            }
            items(prefixes.size) { i ->
                val p = prefixes[i]
                val on = p.prefix in state.lineup.hiddenPrefixes
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PillButton((if (on) "Hidden: " else "Hide ") + p.prefix.titleCase(), selected = on, modifier = Modifier.width(220.dp),
                        onClick = { state.hidePrefix(p.prefix, !on); state.showToast(if (on) (if (state.prefixStillHidden(p.prefix)) "${p.prefix.titleCase()} is still hidden by its language. Hidden now, at the top, has Show for that." else "Showing ${p.prefix.titleCase()} again") else "Everything with ${p.prefix.titleCase()} is hidden. Show brings it back."); tick++ })
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        TvText("${p.total} section${if (p.total == 1) "" else "s"}:  " + listOfNotNull(p.live.takeIf { it > 0 }?.let { "Live $it" },
                            p.movies.takeIf { it > 0 }?.let { "Movies $it" }, p.shows.takeIf { it > 0 }?.let { "Shows $it" }).joinToString("  \u00B7  "), maxLines = 1)
                        TvText(p.samples.joinToString("   "), color = t.textMuted, size = TvType.small, maxLines = 1)
                    }
                }
            }
            // Every section with a checkbox: the bulk tool for one-off sections.
            item {
                Spacer(Modifier.height(16.dp))
                SectionTitle("Choose sections")
                TvText("OK ticks a section. Then Right (or Menu) for Hide selected or Show selected. Hidden ones are listed first.", color = t.textMuted, maxLines = 2)
            }
            items(sections.size, key = { i -> "${sections[i].first}:${sections[i].second}" }) { i ->
                val (kind, name, isHidden) = sections[i]
                val k = kind to name
                val sel = k in picked
                val req = remember(k) { rowFocus.getOrPut(k) { FocusRequester() } }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PillButton((if (sel) "\u2611  " else "\u2610  ") + name.trim(), selected = sel,
                        modifier = Modifier.width(520.dp).focusRequester(req)
                            .focusProperties { if (picked.isNotEmpty()) right = action }
                            .onFocusChanged { if (it.isFocused) { lastRow = k; if (UiProbe.on) UiProbe.values["hiddenrow"] = name } },
                        onClick = { picked = if (sel) picked - k else picked + k })
                    Spacer(Modifier.width(16.dp))
                    // A word, not a second check mark: the box is what you ticked, "Hidden" is the state.
                    TvText(when (kind) { 'l' -> "Live"; 'm' -> "Movies"; else -> "Shows" } + if (isHidden) "  \u00B7  Hidden" else "",
                        color = if (isHidden) t.accent else t.textMuted, size = TvType.small)
                }
            }
        }
        }
        Toast(state.toast)
    }
}

/** Settings > Recently added: new sections and channels from the last 7 days. OK opens; Hold OK hides. */
@Composable
fun RecentlyAddedOverlay(state: AppState, onClose: () -> Unit) {
    val t = theme
    var tick by remember { mutableIntStateOf(0) }
    val items = remember(tick, state.rowsVersion, state.whatsNew) { state.recentlyAdded() }
    var hideAsk by remember { mutableStateOf<WhatsNew.Entry?>(null) }
    val first = remember { FocusRequester() }
    BackHandler(enabled = hideAsk == null) { onClose() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    val fmt = remember { java.text.SimpleDateFormat("EEE MMM d", java.util.Locale.getDefault()) }
    fun kindOf(e: WhatsNew.Entry) = if (e.type == "ch") "Channel" else when (e.key.firstOrNull()) { 'l' -> "Live section"; 'm' -> "Movies section"; else -> "Shows section" }
    Box(Modifier.fillMaxSize().background(Color(0xFF101214)).trapFocus()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Dims.gutter, end = Dims.gutter, top = Dims.safeTop, bottom = 80.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TitleText("Recently added", size = TvType.screenTitle)
                    Spacer(Modifier.width(16.dp))
                    TvText("Last 7 days", color = t.textMuted)
                    Spacer(Modifier.weight(1f))
                    PillButton("Done", onClick = onClose, modifier = Modifier.focusRequester(first))
                }
                TvText(if (items.isEmpty()) "Nothing new in the last 7 days. New sections and channels show up here after your provider adds them."
                    else "OK opens it. Hold OK hides it. Dimmed ones are hidden; Show brings them back.", color = t.textMuted, maxLines = 2)
                Spacer(Modifier.height(6.dp))
            }
            items(items.size) { i ->
                val (e, hidden) = items[i]
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TvText(fmt.format(java.util.Date(e.at)), color = t.textMuted, size = TvType.small, modifier = Modifier.width(130.dp))
                    PillButton(e.name.trim().titleCase(), modifier = Modifier.weight(1f).alphaIf(hidden),
                        onClick = { if (hidden) { state.showRecent(e); tick++ } else { onClose(); state.openRecent(e) } },
                        onLongClick = if (hidden) null else ({ state.runAfterOkUp { hideAsk = e } }))
                    Spacer(Modifier.width(14.dp))
                    TvText(kindOf(e) + if (hidden) "  ·  hidden" else "", color = t.textMuted, size = TvType.small, modifier = Modifier.width(230.dp), maxLines = 1)
                    if (hidden) PillButton("Show", onClick = { state.showRecent(e); tick++ })
                }
            }
        }
        hideAsk?.let { e ->
            if (e.type == "sec") HideSectionDialog(e.name, kindOf(e).substringBefore(' ')) { yes -> hideAsk = null; if (yes) { state.hideSection(e.key[0], e.name); tick++ } }
            else HideChannelDialog(e.name) { yes -> hideAsk = null; if (yes) { state.hideRecentChannel(e); tick++ } }
        }
        Toast(state.toast)
    }
}

private fun Modifier.alphaIf(dim: Boolean) = if (dim) this.alpha(0.5f) else this

@Composable
private fun HideChannelDialog(name: String, onDone: (Boolean) -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    BackHandler { onDone(false) }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(520.dp).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(28.dp)) {
                TitleText("Hide this channel?", size = TvType.rowTitle)
                Spacer(Modifier.height(6.dp))
                TvText(name, color = t.accent, maxLines = 2)
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    PillButton("Hide this channel", primary = true, onClick = { onDone(true) }, modifier = Modifier.focusRequester(first))
                    PillButton("Keep", onClick = { onDone(false) })
                }
            }
        }
    }
}
