package me.proctor.shieldplayer.ui

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.withStyle
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.Channel
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.guide.GridMath
import me.proctor.shieldplayer.guide.GuideProgram
import me.proctor.shieldplayer.titleCase
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

private const val DP_PER_MIN = 6f
private val ROW_H = 60.dp
private val CHANNEL_W = 236.dp
private const val HOUR = 3600L
private const val GUIDE_LOADING = "Loading the guide\u2026"

/** The live TV guide. Design notes: docs/design/guide-spec.md. */
@Composable
/**
 * [onBack]: what Back does once the grid is at "now" (Guide as Home opens its Home menu instead of leaving for Live).
 * [onMenu]: the Menu key (Guide as Home opens the same menu). [refocus]: bump to put focus back on the grid.
 */
fun GuideScreen(state: AppState, s: Screen.Guide, onBack: (() -> Unit)? = null, onMenu: (() -> Unit)? = null, refocus: Int = 0) {
    val leave: () -> Unit = onBack ?: { state.screen = s.returnTo }
    val t = theme
    val zone = remember { ZoneId.systemDefault() }
    val density = LocalDensity.current
    val pxPerMin = with(density) { DP_PER_MIN.dp.toPx() }

    // Channels in guide order (sports first), with where each category starts.
    // 1.14 filter (All channels, Sports only, Favorites), remembered per profile. Sports only is worked out off the
    // main thread from Sports Now's candidates; hidden sections and channels are already gone either way.
    var filter by remember { mutableStateOf(state.guideFilter) }
    var filterMenu by remember { mutableStateOf(false) }
    // 1.22 item 5: All leads with "Your channels" (favorites, then recently watched); the full list follows.
    var filtered by remember { mutableStateOf(if (filter == me.proctor.shieldplayer.GuideFilter.ALL) state.guideChannelsYoursFirst() else null) }
    LaunchedEffect(filter, state.rowsVersion, state.guide.data, state.guide.shiftHours) {
        filtered = if (filter == me.proctor.shieldplayer.GuideFilter.ALL) state.guideChannelsYoursFirst()
            else withContext(Dispatchers.Default) { runCatching { state.guideChannels(filter) }.getOrDefault(emptyList()) }
    }
    LaunchedEffect(state.rowsVersion) { state.guideFilter.let { if (it != filter) filter = it } } // changed from Guide-as-Home's menu
    val setFilter: (me.proctor.shieldplayer.GuideFilter) -> Unit = { f -> filter = f; state.guideFilter = f; filterMenu = false }
    val sections = filtered ?: emptyList()
    val channels = remember(sections) { sections.flatMap { it.second } }
    val on = remember { arrayOfNulls<String>(1) } // the channel the grid is on
    val sectionStart = remember(sections) {
        var i = 0
        sections.map { (name, list) -> (name to i).also { i += list.size } }
    }
    if (channels.isEmpty()) {
        BackHandler { if (filter != me.proctor.shieldplayer.GuideFilter.ALL && filtered != null) setFilter(me.proctor.shieldplayer.GuideFilter.ALL) else leave() }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (filtered == null) Spinner(36.dp)
            else if (filter != me.proctor.shieldplayer.GuideFilter.FAVORITES && (state.stillLoading(me.proctor.shieldplayer.Tab.LIVE, late = true) || state.guide.firstLoad)) LoadingLine("Loading the guide\u2026")
            else if (filter == me.proctor.shieldplayer.GuideFilter.ALL) TvText("No channels to show.", color = t.textMuted)
            else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val f = remember { FocusRequester() }
                LaunchedEffect(Unit) { runCatching { f.requestFocus() } }
                TvText(if (filter == me.proctor.shieldplayer.GuideFilter.SPORTS) "No sports in the guide right now." else "No favorite channels yet.", color = t.textMuted)
                Spacer(Modifier.height(16.dp))
                PillButton("Show all channels", primary = true, onClick = { setFilter(me.proctor.shieldplayer.GuideFilter.ALL) }, modifier = Modifier.focusRequester(f))
            }
        }
        return
    }

    var nowSec by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); nowSec = System.currentTimeMillis() / 1000 } }
    // Back in front (the TV woke): the clock at once, not at its next half minute, and nobody has been looking at the grid as it was.
    var resumed by remember { mutableIntStateOf(0) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) { nowSec = System.currentTimeMillis() / 1000; resumed++ } }
        lifecycle.addObserver(obs); onDispose { lifecycle.removeObserver(obs) }
    }
    val nowSlot = GridMath.floorToSlot(nowSec, zone)
    var base by remember { mutableLongStateOf(GridMath.floorToSlot(System.currentTimeMillis() / 1000, zone) - 2 * HOUR) }
    val minTime = base
    val maxTime = max(base, nowSlot - 2 * HOUR) + 3 * 24 * HOUR

    var row by remember { mutableIntStateOf(channels.indexOfFirst { it.streamId == state.guideFocusStreamId }.coerceAtLeast(0)) }
    // 1.49.2: a guide that refreshes under the page can add or drop channels (Sports only): the grid stays on its channel.
    remember(channels) { on[0]?.let { id -> channels.indexOfFirst { it.streamId == id } }?.takeIf { it >= 0 }?.let { row = it }; Unit }
    if (row > channels.lastIndex) row = channels.lastIndex
    on[0] = channels[row].streamId
    var focusTime by remember { mutableLongStateOf(nowSec) }
    var viewStart by remember { mutableLongStateOf(nowSlot) }
    var laneWidthPx by remember { mutableIntStateOf(1) }
    var gridFocused by remember { mutableStateOf(false) }
    var fastMove by remember { mutableStateOf(false) }
    var categories by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<Pair<Channel, GuideProgram>?>(null) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = max(0, row - 1))
    val gridFocus = remember { FocusRequester() }
    val nowButton = remember { FocusRequester() }
    val chipFocus = remember { FocusRequester() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    // One shared time offset (minutes from base) animated on a spring; rows read it only at placement.
    val offsetAnim = remember { Animatable(((viewStart - base) / 60).toFloat()) }
    LaunchedEffect(viewStart, base) {
        val target = ((viewStart - base) / 60).toFloat()
        if (fastMove) offsetAnim.snapTo(target) else offsetAnim.animateTo(target, spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow))
    }
    LaunchedEffect(row) {
        val target = max(0, row - 1)
        if (fastMove) listState.scrollToItem(target) else listState.animateScrollToItem(target)
    }
    LaunchedEffect(refocus) { runCatching { gridFocus.requestFocus() } }

    val visibleMinutes = (laneWidthPx / pxPerMin).toLong().coerceAtLeast(60)

    fun cellAt(ch: Channel, at: Long): GuideProgram {
        val ps = state.guide.programs(ch, at - 6 * HOUR, at + 6 * HOUR)
        ps.firstOrNull { at >= it.start && at < it.stop }?.let { return it }
        val slot = GridMath.floorToSlot(at, zone)
        val nextReal = ps.firstOrNull { it.start > slot }?.start ?: (slot + GridMath.SLOT)
        val title = if (ps.isEmpty()) (if (state.guide.firstLoad) GUIDE_LOADING else "No guide information") else "No information"
        return GuideProgram(slot, minOf(slot + GridMath.SLOT, nextReal), title, null, -1)
    }

    fun clampView(v: Long) = v.coerceIn(minTime, maxTime - visibleMinutes * 60)

    fun keepVisible(cellStart: Long, movingRight: Boolean) {
        val viewEnd = viewStart + visibleMinutes * 60
        if (movingRight && cellStart >= viewEnd - 30 * 60) viewStart = clampView(GridMath.floorToSlot(cellStart, zone) - GridMath.SLOT)
        if (!movingRight && focusTime < viewStart) viewStart = clampView(GridMath.floorToSlot(focusTime, zone))
    }

    fun jumpToNow() {
        fastMove = false
        focusTime = nowSec
        viewStart = clampView(nowSlot)
    }

    // 1.49.2: left open for hours (Guide as Home, a TV that slept), the grid stayed at the time it was opened, where a fresh guide has nothing,
    // and after three days "now" was off its end. Once now is two hours on and nobody has pressed anything for half an hour, it's at now again.
    val seen = remember { intArrayOf(0) }
    LaunchedEffect(nowSlot, resumed) {
        val back = resumed != seen[0]; seen[0] = resumed
        if (me.proctor.shieldplayer.GuideNav.leftBehind(base, nowSlot, if (back) Long.MAX_VALUE else System.currentTimeMillis() - me.proctor.shieldplayer.ui.looks.RemoteIdle.lastKeyMs)) { base = nowSlot - 2 * HOUR; fastMove = true; focusTime = nowSec; viewStart = nowSlot }
    }

    // Living room review #18: a channel listed in two sections counted twice ("of 3014"); surfing from the guide
    // walks each channel once, in guide order.
    fun tune(r: Int) { val once = GuideSurf.once(channels); state.play("Guide", "guide", once, once.indexOfFirst { it.streamId == channels[r].streamId }.coerceAtLeast(0)) }

    BackHandler(enabled = !categories && details == null && !filterMenu) {
        if (viewStart != clampView(nowSlot) || focusTime !in nowSlot until nowSlot + 2 * HOUR) jumpToNow() else leave()
    }

    val ch = channels[row]
    val focusedCell = cellAt(ch, focusTime)
    if (UiProbe.on) androidx.compose.runtime.SideEffect { UiProbe.values["guide"] = "${ch.streamId}@$focusTime|rail=$categories" }
    // gc-fix: the first time the guide opens on this TV, say how to reach the categories.
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var leftHint by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val sp = ctx.getSharedPreferences("guide_hints", android.content.Context.MODE_PRIVATE)
        if (!sp.getBoolean("left_for_categories", false)) { sp.edit().putBoolean("left_for_categories", true).apply(); leftHint = true; delay(5_000); leftHint = false }
    }

    Box(Modifier.fillMaxSize().onPreviewKeyEvent { ev ->
        // Menu anywhere on the guide (grid, Now, Categories button), but not over its own panels.
        if (!categories && details == null && !filterMenu && ev.type == KeyEventType.KeyDown && ev.key == Key.Menu) { if (onMenu != null) onMenu() else filterMenu = true; true } else false
    }) {
        Column(Modifier.fillMaxSize()) {
            // ------------------------------------------------ details panel
            GuideDetails(state, ch, focusedCell, nowSec, zone, nowButton, chipFocus, onNow = { jumpToNow(); runCatching { gridFocus.requestFocus() } }, onCategories = { categories = true })

            // ------------------------------------------------ time header
            // 48 dp (L6): the filter chip's focusable box and its label are the same size (Compose's minimum target).
            Row(Modifier.fillMaxWidth().height(48.dp).padding(start = Dims.gutter)) {
                Row(Modifier.width(CHANNEL_W).fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                    // 1.14: the filter chip, top left of the grid (Up from the first channel, or Menu).
                    // Living room 1.17 #10: an explicit chip row (All, Sports, Favorites) instead of a hidden OK cycle.
                    // The chosen chip takes Up from the grid; Down from any chip goes back to the grid.
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        me.proctor.shieldplayer.GuideFilter.entries.forEach { f ->
                            GuideFilterChip(f, f == filter, Modifier.let { if (f == filter) it.focusRequester(chipFocus) else it }.onPreviewKeyEvent { ev ->
                                if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionDown) { runCatching { gridFocus.requestFocus() }; true } else false }) {
                                if (f != filter) setFilter(f)
                            }
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight().clipToBounds()) {
                    val slots = remember(viewStart / (2 * HOUR), zone) { GridMath.slots(viewStart - 3 * HOUR, viewStart + 6 * HOUR, zone) }
                    slots.forEach { slot ->
                        val newDay = GridMath.isNewDay(slot, zone)
                        Text(
                            if (newDay) SimpleDateFormat("EEE d", androidx.compose.ui.platform.LocalConfiguration.current.locales[0]).format(Date(slot * 1000)) else formatTime(slot),
                            color = if (newDay) t.accent else t.textMuted, fontSize = TvType.small, fontFamily = t.font, fontWeight = t.bodyWeight,
                            modifier = Modifier.align(Alignment.CenterStart).offset { IntOffset((((slot - base) / 60f - offsetAnim.value) * pxPerMin).roundToInt() + 6, 0) },
                        )
                    }
                    // Now pill
                    Box(
                        Modifier.align(Alignment.CenterStart)
                            .offset { IntOffset((((nowSec - base) / 60f - offsetAnim.value) * pxPerMin).roundToInt() - 4, 0) }
                            .size(8.dp).clip(RoundedCornerShape(4.dp)).background(t.accent)
                    )
                }
            }

            // ------------------------------------------------ grid
            Box(
                Modifier.weight(1f).fillMaxWidth()
                    .focusRequester(gridFocus)
                    .onFocusChanged { gridFocused = it.isFocused }
                    .focusable()
                    .a11y("TV guide")
                    .onKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                        val repeat = ev.nativeKeyEvent.repeatCount
                        fastMove = repeat > 0
                        when (ev.key) {
                            Key.DirectionDown, Key.ChannelDown -> { row = (row + if (repeat >= 3 || ev.key == Key.ChannelDown) 5 else 1).coerceAtMost(channels.lastIndex); true }
                            Key.DirectionUp, Key.ChannelUp -> {
                                if (row == 0 && ev.key == Key.DirectionUp) { runCatching { nowButton.requestFocus() }; true }
                                else { row = (row - if (repeat >= 3 || ev.key == Key.ChannelUp) 5 else 1).coerceAtLeast(0); true }
                            }
                            Key.DirectionRight, Key.MediaFastForward -> {
                                if (repeat >= 3 || ev.key == Key.MediaFastForward) {
                                    focusTime = (focusTime + 2 * HOUR).coerceAtMost(maxTime - 1)
                                    viewStart = clampView(viewStart + 2 * HOUR)
                                } else {
                                    val next = cellAt(ch, focusTime).stop
                                    if (next < maxTime) { focusTime = next; keepVisible(next, true) }
                                }
                                true
                            }
                            Key.DirectionLeft, Key.MediaRewind -> {
                                if (repeat >= 3 || ev.key == Key.MediaRewind) {
                                    focusTime = (focusTime - 2 * HOUR).coerceAtLeast(minTime)
                                    viewStart = clampView(viewStart - 2 * HOUR)
                                } else if (me.proctor.shieldplayer.GuideNav.leftOpensRail(cellAt(ch, focusTime).start, viewStart, clampView(nowSlot), minTime)) {
                                    categories = true // gc-fix: Left from the first visible column opens the Categories rail
                                } else {
                                    val cur = cellAt(ch, focusTime)
                                    if (cur.start - 1 >= minTime) {
                                        val prev = cellAt(ch, cur.start - 1)
                                        focusTime = max(prev.start, minTime)
                                        keepVisible(prev.start, false)
                                        if (focusTime < viewStart) viewStart = clampView(GridMath.floorToSlot(focusTime, zone))
                                    }
                                }
                                true
                            }
                            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                val cell = cellAt(ch, focusTime)
                                if (cell.title.isNotEmpty() && cell.stop <= nowSec && cell.start < nowSec &&
                                    me.proctor.shieldplayer.Catchup.isReplayable(cell.start, nowSec, ch.archiveDays) && !cell.title.startsWith("No ") && cell.title != GUIDE_LOADING) {
                                    state.replay(ch, cell.start, cell.stop, cell.title) // catch-up
                                } else if (cell.isOn(nowSec) || cell.list == null && cell.start <= nowSec + GridMath.SLOT) tune(row)
                                else details = ch to cell
                                true
                            }
                            else -> false
                        }
                    }
            ) {
                LazyColumn(state = listState, userScrollEnabled = false, modifier = Modifier.fillMaxSize()) {
                    itemsIndexed(channels, key = { _, c -> c.streamId }) { r, c ->
                        GuideRow(
                            state = state, channel = c, focused = gridFocused && r == row, focusTime = focusTime,
                            viewStart = viewStart, base = base, offset = offsetAnim, pxPerMin = pxPerMin, nowSec = nowSec,
                            onLaneWidth = { laneWidthPx = it },
                            cellAt = ::cellAt,
                        )
                    }
                }
                // gc-fix: the always-visible edge tab: "‹" and the focused channel's category, so the rail is there before Left.
                val catName = sectionStart.lastOrNull { it.second <= row }?.first?.titleCase() ?: filter.label
                GuideEdgeTab(catName, open = categories, Modifier.align(Alignment.CenterStart)) { categories = true }
                // Now line across the lanes
                Row(Modifier.fillMaxSize().padding(start = Dims.gutter)) {
                    Spacer(Modifier.width(CHANNEL_W))
                    Box(Modifier.weight(1f).fillMaxHeight().clipToBounds()) {
                        Box(
                            Modifier.offset { IntOffset((((nowSec - base) / 60f - offsetAnim.value) * pxPerMin).roundToInt() - 1, 0) }
                                .width(2.dp).fillMaxHeight().background(t.accent.copy(alpha = 0.9f))
                        )
                    }
                }
            }
        }

        if (leftHint && !categories) Panel(Modifier.align(Alignment.BottomStart).padding(start = Dims.gutter, bottom = 24.dp).probe("guide_left_hint"), color = t.overlayPanel, radius = 12.dp) {
            TvText("\u2039  Press Left for categories", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = Color.White)
        }
        if (categories) CategoryJump(state, sectionStart.map { it.first }, current = sectionStart.indexOfLast { it.second <= row }.coerceAtLeast(0),
            onEarlier = {
                categories = false
                fastMove = true
                focusTime = (focusTime - 2 * HOUR).coerceAtLeast(minTime); viewStart = clampView(viewStart - 2 * HOUR)
                scope.launch { delay(16); fastMove = false; runCatching { gridFocus.requestFocus() } }
            }, hidable = { n -> state.rawLive.any { !me.proctor.shieldplayer.ChannelEdits.isCustom(it.category.id) && it.category.name == n } },
            onHide = { n -> categories = false; state.hideSection('l', n); runCatching { gridFocus.requestFocus() } }, onPick = { i ->
            categories = false
            fastMove = true
            row = sectionStart[i].second
            scope.launch { delay(16); fastMove = false; runCatching { gridFocus.requestFocus() } }
        }, onDismiss = { categories = false; runCatching { gridFocus.requestFocus() } })

        if (filterMenu) GuideFilterMenu(filter, onPick = { f -> setFilter(f); scope.launch { delay(50); runCatching { gridFocus.requestFocus() } } }, onDismiss = { filterMenu = false; runCatching { gridFocus.requestFocus() } },
            // 1.18: "Guide off by an hour?" opens the guide time setting; Back there comes back here.
            onShift = { filterMenu = false; me.proctor.shieldplayer.SettingsMenu.open(state, me.proctor.shieldplayer.SettingsMenu.Block.GUIDE, state.screen) })

        details?.let { (c, p) ->
            ProgramDialog(state, c, p, zone, nowSec, onWatch = { details = null; tune(channels.indexOf(c).coerceAtLeast(0)) }, onDismiss = { details = null; runCatching { gridFocus.requestFocus() } })
        }
    }
}

@Composable
private fun GuideRow(
    state: AppState,
    channel: Channel,
    focused: Boolean,
    focusTime: Long,
    viewStart: Long,
    base: Long,
    offset: Animatable<Float, *>,
    pxPerMin: Float,
    nowSec: Long,
    onLaneWidth: (Int) -> Unit,
    cellAt: (Channel, Long) -> GuideProgram,
) {
    val t = theme
    // Programmes for a window around the view, recomputed only when the view moves to a new 2 h bucket.
    val bucket = viewStart / (2 * HOUR)
    val programs = remember(channel.streamId, bucket, state.guide.data, state.guide.shortEpg[channel.streamId], state.guide.shiftHours) {
        state.guide.programs(channel, bucket * 2 * HOUR - 4 * HOUR, bucket * 2 * HOUR + 8 * HOUR)
    }
    LaunchedEffect(channel.streamId, state.guide.data, nowSec / 1800) { delay(600); state.guide.requestFallback(channel) }
    val focusedCell = if (focused) cellAt(channel, focusTime) else null
    Row(Modifier.fillMaxWidth().height(ROW_H).padding(start = Dims.gutter)) {
        // Channel column
        Row(
            Modifier.width(CHANNEL_W).fillMaxHeight().padding(end = 8.dp, top = 3.dp, bottom = 3.dp)
                .clip(RoundedCornerShape(10.dp)).background(if (focused) t.tileFocused else Color.Transparent).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(channel.number?.toString() ?: "", color = if (focused) t.accent else t.textMuted, fontSize = 18.sp, fontFamily = t.font, modifier = Modifier.width(54.dp), maxLines = 1)
            Box(Modifier.size(64.dp, 36.dp).clip(RoundedCornerShape(6.dp))) { ChannelArt(channel, Modifier.fillMaxSize(), monogramSize = 16.sp, artPadding = 2.dp) }
            Spacer(Modifier.width(10.dp))
            if (focused) MarqueeText(channel.name, size = TvType.small)
            else Text(channel.name, color = t.textMuted, fontSize = TvType.small, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        // Programme lane
        Box(Modifier.weight(1f).fillMaxHeight().clipToBounds().onSizeChanged { onLaneWidth(it.width) }) {
            if (programs.isEmpty()) {
                // No data for this channel: one quiet bar; when focused, the whole bar takes focus.
                Box(
                    Modifier.fillMaxSize().padding(vertical = 4.dp, horizontal = 2.dp).clip(RoundedCornerShape(8.dp))
                        .background(if (focused) t.tileFocused else Color.Transparent)
                        .border(if (focused) t.focusBorderWidth else 1.dp, if (focused) t.focusBorder else t.panelBorder.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                        .padding(start = 14.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text((if (state.guide.firstLoad) GUIDE_LOADING else "No guide information") + if (focused) " \u00B7 OK to watch" else "",
                        color = if (focused) t.text else t.textMuted.copy(alpha = 0.55f), fontSize = TvType.small, fontFamily = t.font, maxLines = 1)
                }
            }
            programs.forEach { p ->
                val replay = p.stop <= nowSec && me.proctor.shieldplayer.Catchup.isReplayable(p.start, nowSec, channel.archiveDays)
                ProgramCell(p, isFocused = focusedCell != null && focusedCell.start == p.start && focusedCell.list != null, base, offset, pxPerMin, nowSec, replay = replay)
            }
            if (focusedCell != null && focusedCell.list == null && programs.isNotEmpty()) ProgramCell(focusedCell, true, base, offset, pxPerMin, nowSec, virtual = true)
        }
    }
}

@Composable
private fun ProgramCell(p: GuideProgram, isFocused: Boolean, base: Long, offset: Animatable<Float, *>, pxPerMin: Float, nowSec: Long, virtual: Boolean = false, replay: Boolean = false) {
    val t = theme
    val widthDp = GridMath.width(p.start, p.stop, DP_PER_MIN).dp
    val on = p.isOn(nowSec)
    val past = p.stop <= nowSec
    // Spring focus: grow by a fixed 8 dp whatever the cell width (guide-spec.md).
    val grow by animateFloatAsState(if (isFocused) 1f else 0f, spring(dampingRatio = 0.6f, stiffness = 400f), label = "grow")
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier
            .offset { IntOffset((((p.start - base) / 60f - offset.value) * pxPerMin).roundToInt(), 0) }
            // Garage 1.17: a plain width() is capped at the lane's width (about 113 minutes), so a 3 h game that began
            // before the view ended short of the now line and the lane was blank there. Unbounded keeps the real width.
            .wrapContentWidth(Alignment.Start, unbounded = true)
            .width(widthDp).fillMaxHeight()
            .zIndex(if (isFocused) 1f else 0f)
            .padding(vertical = 4.dp, horizontal = 2.dp)
            .graphicsLayer {
                val wPx = size.width.coerceAtLeast(1f)
                scaleX = 1f + grow * (8.dp.toPx() / wPx)
                scaleY = 1f + grow * (8.dp.toPx() / size.height.coerceAtLeast(1f))
            }
            .clip(shape)
            .background(
                when {
                    isFocused -> t.tileFocused
                    virtual -> t.tile.copy(alpha = 0.35f)
                    on -> t.accent.copy(alpha = 0.26f) // a translucent wash keeps white titles readable in every theme
                    else -> t.tile
                }
            )
            .then(if (isFocused) Modifier.border(t.focusBorderWidth, t.focusBorder, shape) else Modifier),
    ) {
        // Sticky title: stays at the lane's left edge while the programme's start is off screen.
        Box(
            Modifier.fillMaxHeight().offset {
                val x = (((p.start - base) / 60f - offset.value) * pxPerMin)
                IntOffset(max(0f, -x).roundToInt(), 0)
            }.padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                // Past programmes inside the archive window carry a small replay mark.
                androidx.compose.ui.text.buildAnnotatedString {
                    if (replay) withStyle(androidx.compose.ui.text.SpanStyle(color = t.accent, fontSize = androidx.compose.ui.unit.TextUnit(0.75f, androidx.compose.ui.unit.TextUnitType.Em))) { append("\u21BA ") }
                    append(p.title)
                },
                color = when { isFocused -> t.text; past && !replay -> t.textMuted.copy(alpha = 0.6f); past -> t.textMuted; else -> t.text.copy(alpha = 0.9f) },
                fontSize = TvType.small, fontFamily = t.font,
                fontWeight = if (isFocused || on) t.titleWeight else t.bodyWeight,
                maxLines = 1, overflow = TextOverflow.Clip, softWrap = false,
            )
        }
    }
}

private fun lerpAccent(a: Color, b: Color, f: Float) = Color(
    red = a.red + (b.red - a.red) * f, green = a.green + (b.green - a.green) * f,
    blue = a.blue + (b.blue - a.blue) * f, alpha = maxOf(a.alpha, 0.9f),
)

@Composable
private fun GuideDetails(
    state: AppState,
    ch: Channel,
    cell: GuideProgram,
    nowSec: Long,
    zone: ZoneId,
    nowButton: FocusRequester,
    chipFocus: FocusRequester,
    onNow: () -> Unit,
    onCategories: () -> Unit,
) {
    val t = theme
    var desc by remember { mutableStateOf<String?>(null) }
    var art by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(cell.list, cell.index, cell.start, ch.streamId) {
        desc = null; art = null
        delay(180) // don't read descriptions while the user is scrolling fast
        withContext(Dispatchers.IO) { desc = state.guide.description(cell); art = state.guide.icon(cell) }
    }
    Row(Modifier.fillMaxWidth().height(176.dp).padding(start = Dims.gutter, end = Dims.gutter, top = Dims.safeTop)) {
        Box(Modifier.size(232.dp, 130.dp).clip(RoundedCornerShape(theme.cardRadius)).background(t.tile)) {
            ChannelArt(ch, Modifier.fillMaxSize(), monogramSize = 40.sp)
            // XMLTV programme art over the channel logo, when the guide has it.
            me.proctor.shieldplayer.rememberImage(art, me.proctor.shieldplayer.ImgSpec.POSTER)?.let {
                androidx.compose.foundation.Image(it, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            // Guide layout: a small live picture of the highlighted channel (after a short pause, with a lease).
            if (state.layout == me.proctor.shieldplayer.LayoutStyle.GUIDE) MiniPreview(state, ch)
            if (cell.isOn(nowSec)) {
                Box(Modifier.align(Alignment.TopStart).padding(8.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFFE5202E)).padding(horizontal = 8.dp, vertical = 1.dp)) {
                    Text("LIVE", color = Color.White, fontSize = 16.sp, fontWeight = t.titleWeight, fontFamily = t.font)
                }
            }
        }
        Spacer(Modifier.width(24.dp))
        Column(Modifier.weight(1f)) {
            val noData = cell.list == null && !state.guide.hasXmltv(ch) && state.guide.programs(ch, nowSec - 3600, nowSec + 3600).isEmpty()
            TvText(listOfNotNull(ch.number?.toString(), ch.name).joinToString("  \u00B7  "), color = t.accent, size = 18.sp, weight = t.titleWeight)
            MarqueeText(if (noData) ch.name else cell.title, size = TvType.screenTitle)
            if (noData) {
                TvText("Your provider sends no guide for this channel. Press OK to watch it live.", color = t.textMuted, maxLines = 2)
            }
            val day = GridMath.relativeDay(cell.start, nowSec, zone)
            val time = if (noData || (cell.list == null && cell.title.startsWith("No"))) "" else
                listOfNotNull(
                    if (cell.isOn(nowSec)) "Now" else day,
                    "${formatTime(cell.start)} – ${formatTime(cell.stop)}",
                    "${(cell.stop - cell.start) / 60} min",
                ).joinToString("   ·   ")
            if (time.isNotEmpty()) TvText(time, color = t.textMuted)
            if (!noData && cell.list != null && cell.stop <= nowSec && me.proctor.shieldplayer.Catchup.isReplayable(cell.start, nowSec, ch.archiveDays)) {
                TvText("\u21BA Replay available  \u00B7  OK to watch from the start", color = t.accent, size = TvType.small)
            }
            if (cell.isOn(nowSec) && !noData && cell.list != null || (cell.isOn(nowSec) && cell.list == null && !cell.title.startsWith("No"))) ProgressLine(((nowSec - cell.start).toFloat() / (cell.stop - cell.start).coerceAtLeast(1)), Modifier.padding(vertical = 5.dp).width(300.dp))
            desc?.let { TvText(it, color = t.text.copy(alpha = 0.8f), maxLines = 2) }
        }
        Spacer(Modifier.width(16.dp))
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ClockText(size = TvType.body)
            // Left from Now reaches the filter chip at the grid's top left (1.14).
            PillButton("Now", onClick = onNow, modifier = Modifier.focusRequester(nowButton).onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionLeft) { runCatching { chipFocus.requestFocus() }; true } else false })
            // gc-fix: the top chips (Now, Categories) are one row of choices; Categories opens the same left rail.
            PillButton("Categories", onClick = onCategories, modifier = Modifier.probe("guide_cat_chip"))
        }
    }
}

@Composable
private fun CategoryJump(state: AppState, names: List<String>, current: Int = 0, onEarlier: () -> Unit = {}, hidable: (String) -> Boolean, onHide: (String) -> Unit, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    var hideAsk by remember { mutableStateOf<String?>(null) }
    val requesters = remember(names) { names.map { FocusRequester() } }
    var keepFocusAt by remember { mutableStateOf<Int?>(null) }
    BackHandler(enabled = hideAsk == null) { onDismiss() }
    val railList = rememberLazyListState(initialFirstVisibleItemIndex = maxOf(0, current - 2))
    // The rail composes a frame after it opens: a few tries, so focus is surely in it (Right then closes it).
    LaunchedEffect(Unit) {
        repeat(20) {
            if (runCatching { (requesters.getOrNull(current) ?: first).requestFocus() }.getOrDefault(false) || runCatching { first.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            delay(25)
        }
    }
    // N1 (recheck-1.16.2): Keep puts focus back on the same category a frame after the dialog closes.
    LaunchedEffect(keepFocusAt, hideAsk) {
        val i = keepFocusAt ?: return@LaunchedEffect
        if (hideAsk != null) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        runCatching { requesters[i].requestFocus() }.onFailure { runCatching { first.requestFocus() } }
        keepFocusAt = null
    }
    // gc-fix: a rail on the LEFT (it opens with Left); Right, like Back, closes it and the grid keeps its cell.
    Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.CenterStart) {
        Panel(Modifier.width(360.dp).fillMaxHeight().padding(vertical = Dims.safeTop).padding(start = 12.dp).trapFocus(enabled = hideAsk == null)
            .onPreviewKeyEvent { ev -> if (hideAsk == null && ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionRight) { onDismiss(); true } else false }
            .probe("guide_rail"), color = t.overlayPanel) {
            Column(Modifier.padding(20.dp)) {
                TitleText("Categories", size = TvType.rowTitle)
                TvText("Right or Back to close", color = t.textMuted, size = TvType.meta)
                Spacer(Modifier.height(10.dp))
                PillButton("\u2039  Earlier (catch-up)", onClick = onEarlier, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                LazyColumn(state = railList, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(names) { i, n ->
                        PillButton(n.titleCase(), onClick = { onPick(i) }, selected = i == current, modifier = Modifier.fillMaxWidth().focusRequester(requesters[i]).let { if (i == 0) it.focusRequester(first) else it },
                            onLongClick = if (hidable(n)) ({ state.runAfterOkUp { hideAsk = n } }) else null)
                    }
                }
            }
        }
        hideAsk?.let { n -> HideSectionDialog(n, "Live") { yes -> hideAsk = null; if (yes) onHide(n) else keepFocusAt = names.indexOf(n).coerceAtLeast(0) } }
    }
}


@Composable
private fun ProgramDialog(state: AppState, ch: Channel, p: GuideProgram, zone: ZoneId, nowSec: Long, onWatch: () -> Unit, onDismiss: () -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    var desc by remember { mutableStateOf<String?>(null) }
    BackHandler { onDismiss() }
    LaunchedEffect(Unit) {
        runCatching { first.requestFocus() }
        desc = withContext(Dispatchers.IO) { state.guide.description(p) }
    }
    Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(620.dp).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(30.dp)) {
                TvText(listOfNotNull(ch.number?.toString(), ch.name).joinToString("  ·  "), color = t.accent, weight = t.titleWeight)
                Spacer(Modifier.height(6.dp))
                Text(p.title, color = t.text, fontSize = TvType.screenTitle, fontWeight = t.titleWeight, fontFamily = t.font, maxLines = 2)
                Spacer(Modifier.height(6.dp))
                val day = GridMath.relativeDay(p.start, nowSec, zone) ?: SimpleDateFormat("EEE MMM d", androidx.compose.ui.platform.LocalConfiguration.current.locales[0]).format(Date(p.start * 1000))
                TvText("$day   ·   ${formatTime(p.start)} – ${formatTime(p.stop)}   ·   ${(p.stop - p.start) / 60} min", color = t.textMuted)
                Spacer(Modifier.height(12.dp))
                TvText(desc ?: "No description.", color = t.text.copy(alpha = 0.85f), maxLines = 6)
                Spacer(Modifier.height(10.dp))
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton("Watch this channel now", onClick = onWatch, primary = true, modifier = Modifier.focusRequester(first))
                    if (p.start > nowSec) {
                        val ctx = androidx.compose.ui.platform.LocalContext.current
                        var set by remember { mutableStateOf(ReminderUi.has(ctx, ch.streamId, p.start)) }
                        PillButton(if (set) "\u23F0 Cancel reminder" else "\u23F0 Remind me", onClick = {
                            state.showToast(ReminderUi.toggle(ctx, ch, p.title, p.start, p.stop)); set = ReminderUi.has(ctx, ch.streamId, p.start)
                        })
                    }
                    PillButton("Close", onClick = onDismiss)
                }
            }
        }
    }
}


/** 1.48: with this TV's audio language, and subtitles off unless they're on, as in the player (it took whatever the stream marked). */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun previewPlayer(ctx: android.content.Context, data: androidx.media3.datasource.DataSource.Factory): androidx.media3.exoplayer.ExoPlayer =
    androidx.media3.exoplayer.ExoPlayer.Builder(ctx).setTrackSelector(me.proctor.shieldplayer.catsEyeTrackSelector(ctx))
        .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(ctx).setDataSourceFactory(data)).build().also { applyTrackDefaults(it, ctx) }

/** The Guide layout's small video area: plays the highlighted channel muted-free after 1.5 s; releases on move. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun MiniPreview(state: AppState, ch: me.proctor.shieldplayer.Channel) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var player by remember(ch.streamId) { mutableStateOf<androidx.media3.exoplayer.ExoPlayer?>(null) }
    // 1.17 (N2): the preview plays only while the app is on screen; ON_STOP ends the effect, which gives back the
    // slot and the lease. N5: a lost lease ends it too.
    val started = rememberStarted()
    LaunchedEffect(ch.streamId, started) {
        if (!started) return@LaunchedEffect
        delay(1500)
        val c = state.creds ?: return@LaunchedEffect
        val a = state.sync.acquire(c, "guide-preview") as? me.proctor.shieldplayer.sync.SyncManager.Access.Ok ?: return@LaunchedEffect
        val uri = me.proctor.shieldplayer.DemoMode.streamUri(ctx, a.creds, ch.streamId) ?: me.proctor.shieldplayer.Xtream.streamUrl(a.creds, ch.streamId, "ts")
        // 1.16.2 (M1): the preview's connection opens only through a slot held with its lease.
        val slot = me.proctor.shieldplayer.StreamSlot("guide-preview")
        state.sync.bindSlot(a.leaseId, slot)
        val gated = me.proctor.shieldplayer.GatedDataSource.Factory(androidx.media3.datasource.DefaultDataSource.Factory(ctx), { slot.takeIf { it.held } })
        // Review 1.19.1 LOW 4: the preview plays with sound, so it gets the players' selector (audio re-selected when HDMI audio comes back).
        player = previewPlayer(ctx, gated).apply {
            setMediaItem(androidx.media3.common.MediaItem.fromUri(uri)); repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE; prepare(); playWhenReady = true
        }
        try {
            val id = a.leaseId
            if (id == null) kotlinx.coroutines.awaitCancellation()
            else kotlinx.coroutines.flow.merge(state.sync.leaseLost, state.sync.leaseRevoked.map { it.handle }).first { it == id }
        } finally { slot.release(); player?.release(); player = null; state.sync.release(a.leaseId) }
    }
    player?.let { p ->
        KeepScreenOn(ch.streamId) { listOf(ScreenAwake.of(p, stopped = p.playerError != null)) }
        androidx.compose.ui.viewinterop.AndroidView(factory = { c -> androidx.media3.ui.PlayerView(c).apply { useController = false; isFocusable = false; this.player = p } },
            update = { it.player = p }, modifier = Modifier.fillMaxSize())
    }
}


/** One of the guide's filter chips (All, Sports, Favorites); the chosen one is filled with the accent. */
@Composable
private fun GuideFilterChip(f: me.proctor.shieldplayer.GuideFilter, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val t = theme
    val shape = RoundedCornerShape(t.pillRadius)
    androidx.tv.material3.Surface(onClick = onClick, modifier = modifier.a11yTarget("Guide filter: ${f.label}" + if (selected) ", selected" else ""),
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(shape),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(containerColor = if (selected) t.accent else t.tile,
            contentColor = if (selected) t.onAccent else t.text, focusedContainerColor = t.text, focusedContentColor = t.backgroundSolid),
        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1.06f)) {
        PillLabel(f.chip, 16.sp, t.titleWeight, t.font, Modifier.align(Alignment.Center).padding(horizontal = 9.dp, vertical = 6.dp))
    }
}

/** Menu on the guide: pick the filter. */
@Composable
private fun GuideFilterMenu(current: me.proctor.shieldplayer.GuideFilter, onPick: (me.proctor.shieldplayer.GuideFilter) -> Unit, onDismiss: () -> Unit, onShift: (() -> Unit)? = null) {
    val t = theme
    val first = remember { FocusRequester() }
    BackHandler { onDismiss() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(420.dp).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TitleText("Show in the guide", size = TvType.rowTitle)
                me.proctor.shieldplayer.GuideFilter.entries.forEach { f ->
                    PillButton((if (f == current) "\u2713  " else "") + f.label, selected = f == current, onClick = { onPick(f) },
                        modifier = Modifier.fillMaxWidth().let { if (f == current) it.focusRequester(first) else it })
                }
                if (onShift != null) {
                    Spacer(Modifier.height(6.dp))
                    PillButton("Guide off by an hour?", onClick = onShift, modifier = Modifier.fillMaxWidth().probe("guide_shift_shortcut"))
                }
            }
        }
    }
}

/** True between ON_START and ON_STOP (the app is on screen, or in its picture-in-picture window). */
@Composable
fun rememberStarted(): Boolean {
    var started by remember { mutableStateOf(true) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        started = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) started = false
            if (e == androidx.lifecycle.Lifecycle.Event.ON_START) started = true
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    return started
}



/**
 * gc-fix: the slim, always-visible edge tab at the guide's left edge: "‹" over the category name, read bottom to top.
 * 1.18 (final-1.17 L5): the focusable box is the full 48 dp target ([a11yTarget]) so its label and its focus node are
 * the same box; the tab you see stays the 32 dp pill inside it, so the channel column isn't covered.
 */
@Composable
private fun GuideEdgeTab(category: String, open: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val t = theme
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    androidx.tv.material3.Surface(onClick = onClick, interactionSource = interaction,
        modifier = modifier.width(EDGE_TAB_TARGET_DP.dp).height(200.dp).a11yTarget("Categories: $category").probe("guide_edge_tab"),
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, contentColor = t.text,
            focusedContainerColor = Color.Transparent, focusedContentColor = t.backgroundSolid, pressedContainerColor = Color.Transparent),
        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1f),
        glow = androidx.tv.material3.ClickableSurfaceDefaults.glow(focusedGlow = androidx.tv.material3.Glow(Color.Transparent, 0.dp))) {
        Column(Modifier.padding(start = 4.dp).width(32.dp).fillMaxHeight()
            .background(if (focused) t.text else if (open) t.accent else t.tile, RoundedCornerShape(10.dp))
            .border(1.dp, t.panelBorder, RoundedCornerShape(10.dp)), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("\u2039", fontSize = 24.sp, color = t.accent, fontFamily = t.font, fontWeight = t.titleWeight)
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(category, fontSize = 16.sp, color = if (focused) t.backgroundSolid else t.text, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis, softWrap = false,
                    modifier = Modifier.vertical().graphicsLayer { rotationZ = -90f })
            }
        }
    }
}

/** The edge tab's focus target (Compose's minimum interactive size). */
internal const val EDGE_TAB_TARGET_DP = MIN_TARGET_DP

/** Lays a child out with its width and height swapped, for text turned a quarter turn. */
private fun Modifier.vertical(): Modifier = this.layout { m, c ->
    val p = m.measure(androidx.compose.ui.unit.Constraints(maxWidth = c.maxHeight, maxHeight = c.maxWidth))
    layout(p.height, p.width) { p.place(-(p.width - p.height) / 2, (p.width - p.height) / 2) }
}

/** Living room review #18: the guide's surfing list, each channel once. Pure so it can be tested. */
object GuideSurf {
    fun once(channels: List<me.proctor.shieldplayer.Channel>): List<me.proctor.shieldplayer.Channel> = channels.distinctBy { it.streamId }
}
