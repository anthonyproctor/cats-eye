package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.BringCopy
import me.proctor.shieldplayer.BringHit
import me.proctor.shieldplayer.BringList
import me.proctor.shieldplayer.BringState
import me.proctor.shieldplayer.PhoneLink
import me.proctor.shieldplayer.PhoneSignInServer
import me.proctor.shieldplayer.SettingsMenu
import me.proctor.shieldplayer.SetupCopy

/** spec.md "1.45": sizes on the 960 x 540 dp canvas. */
object BringSizes {
    const val QR_DP = 232
    const val ROW_DP = 56
}

/**
 * Takes focus so it shows. When a screen's one button is the only thing that can have focus, Android hands it focus as the
 * old screen goes, before the button listens for it: OK worked but it was drawn as if it had none, and asking again
 * changed nothing (office Shield, 2026-12-24). So focus is let go once and taken again after the first frames.
 */
internal suspend fun FocusRequester.take(fm: FocusManager): Boolean {
    repeat(2) { withFrameNanos { } }
    fm.clearFocus(force = true)
    var got = false
    repeat(2) { got = runCatching { requestFocus() }.getOrDefault(false); withFrameNanos { } }
    return got
}

/** Settings > Live TV and guide. */
@Composable
fun BringFavoritesSettings(state: AppState) {
    if (me.proctor.shieldplayer.preview.Preview.active) return // the made-up channels have no list to bring to
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (SettingsMenu.takeFocus(SettingsMenu.Block.BRING_FAVORITES)) { withFrameNanos { }; runCatching { focus.requestFocus() } } }
    SectionTitle(BringCopy.TITLE, Modifier.padding(start = Dims.gutter, top = 28.dp))
    TvText(BringCopy.SETTINGS_LINE, color = theme.textMuted, maxLines = 3, modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 6.dp))
    PillButton(BringCopy.TITLE, onClick = { state.openBring() }, modifier = Modifier.padding(start = Dims.gutter, top = 12.dp).focusRequester(focus).probe("settings:bring"))
}

@Composable
fun BringFavoritesScreen(state: AppState) = BringFavorites(state, inGuide = false)

/**
 * 1.45 Bring your favorites, from the set-up guide or Settings: start, the phone's code, the list to check, search on
 * this TV, done. D-pad, OK and Back only. The phone page is up only while this is on screen.
 */
@Composable
fun BringFavorites(state: AppState, inGuide: Boolean) {
    val t = theme
    val b = remember { state.startBring() }
    fun leave(skip: Boolean) {
        if (inGuide) { state.guide1.favoritesAdded = b.saved?.size ?: 0; state.guideNext(skip = skip) }
        else SettingsMenu.open(state, SettingsMenu.Block.BRING_FAVORITES, null)
    }
    if (b.phoneOn) PhonePage(b)
    BackHandler {
        when (b.mode) {
            BringState.Mode.START -> if (inGuide) state.guideBack() else leave(true)
            BringState.Mode.PHONE -> { b.phoneOn = false; b.mode = if (b.list.rows.isEmpty()) BringState.Mode.START else BringState.Mode.LIST }
            BringState.Mode.LIST -> b.mode = BringState.Mode.START
            BringState.Mode.SEARCH -> b.mode = if (b.list.rows.isEmpty()) BringState.Mode.START else BringState.Mode.LIST
            BringState.Mode.SAVED -> leave(false)
        }
    }
    Box(Modifier.fillMaxSize().background(t.backgroundSolid).probe("bring_screen")) {
        when (b.mode) {
            BringState.Mode.START -> Centred { Start(state, b, inGuide) { leave(true) } }
            BringState.Mode.PHONE -> Centred { Phone(b) }
            BringState.Mode.LIST -> CheckList(b)
            BringState.Mode.SEARCH -> Search(state, b)
            BringState.Mode.SAVED -> Centred {
                Head(state, BringCopy.added(b.saved?.size ?: 0, b.clash.size), if (b.clash.isNotEmpty()) BringCopy.clash(b.clash) else BringCopy.ADDED_LINE.takeIf { !b.saved.isNullOrEmpty() }, stepLine = inGuide)
                Choices(listOfNotNull(
                    (if (inGuide) SetupCopy.NEXT else "Done") to { leave(false) },
                    if (b.saved.isNullOrEmpty()) null else BringCopy.UNDO to { b.undo(); state.showToast(BringCopy.UNDONE) },
                ))
            }
        }
        Toast(state.toast)
    }
}

@Composable
private fun Centred(content: @Composable () -> Unit) = Box(Modifier.fillMaxSize().padding(horizontal = 40.dp, vertical = 30.dp), contentAlignment = Alignment.Center) {
    Column(Modifier.widthIn(max = GuideSizes.COLUMN_DP.dp).fillMaxWidth().probe("guide_column")) { content() }
}

@Composable
private fun Start(state: AppState, b: BringState, inGuide: Boolean, leave: () -> Unit) {
    val ready = remember(state.rowsVersion) { state.visibleLiveGroups().any { it.channels.isNotEmpty() } }
    Head(state, BringCopy.TITLE, if (ready) BringCopy.BODY else BringCopy.NO_CHANNELS, stepLine = inGuide)
    if (!ready) { Choices(listOf((if (inGuide) SetupCopy.NEXT else "Done") to leave)); return }
    val n = b.list.rows.size
    Choices(listOfNotNull(
        if (n > 0) "See your list ($n)" to { b.mode = BringState.Mode.LIST } else null,
        BringCopy.PHONE to { b.startPhone() },
        BringCopy.HERE to { b.searchFor = null; b.query = ""; b.mode = BringState.Mode.SEARCH },
    ), skip = leave, skipLabel = if (inGuide) SetupCopy.SKIP else "Not now")
}

/** The phone's page: the same small server as phone sign-in, up only while this is composed and the app is in front. */
@Composable
private fun PhonePage(b: BringState) {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val view = LocalView.current
    DisposableEffect(b.session) {
        val link = PhoneLink(stayMs = PhoneLink.STAY_MS)
        val srv = PhoneSignInServer(link, PhoneSignInServer.Kind.FAVORITES, b) { java.util.concurrent.CompletableFuture.completedFuture(null) }
        val up = runCatching { srv.start() }.getOrDefault(false)
        b.link = link
        b.url = if (up) srv.url else null; b.shortUrl = if (up) srv.shortUrl else null; b.noNet = !up
        // Typing thirty names takes a while: the screen saver would close the page under them.
        val before = view.keepScreenOn
        view.keepScreenOn = up
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> // Stopped here, not when the screen is next drawn: nothing is drawn while the app is away.
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) { srv.stop(); b.phoneOn = false } }
        lifecycle.addObserver(o)
        onDispose { lifecycle.removeObserver(o); view.keepScreenOn = before; srv.stop()
            if (b.link === link) { b.link = null; b.url = null; b.shortUrl = null } }
    }
    LaunchedEffect(b.session) {
        withContext(Dispatchers.Default) { b.warmUp() }
        while (b.link?.expired != true) delay(2_000)
        b.phoneOn = false
    }
}

@Composable
private fun Phone(b: BringState) {
    val fm = LocalFocusManager.current
    val t = theme
    val first = remember { FocusRequester() }
    val here: () -> Unit = { b.phoneOn = false; b.searchFor = null; b.query = ""; b.mode = BringState.Mode.SEARCH }
    if (!b.phoneOn || b.noNet) {
        TitleText(if (b.noNet) BringCopy.NO_NET else BringCopy.PHONE_GONE)
        Choices(listOf((if (b.noNet) SetupCopy.TRY_AGAIN else BringCopy.NEW_CODE) to { b.startPhone() }, BringCopy.HERE to here), focusKey = "gone")
        return
    }
    LaunchedEffect(b.session) { first.take(fm) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(BringSizes.QR_DP.dp).probe("bring_qr")) { b.url?.let { QrImage(it, Modifier.fillMaxSize()) } }
        Spacer(Modifier.width(32.dp))
        Column {
            TitleText(if (b.phoneOpened) BringCopy.PHONE_OPEN else BringCopy.PHONE_TITLE)
            Spacer(Modifier.padding(top = 8.dp))
            if (b.phoneOpened) TvText(BringCopy.PHONE_OPEN_LINE, maxLines = 3)
            else {
                BringCopy.PHONE_STEPS.forEach { TvText(it, maxLines = 2, modifier = Modifier.padding(bottom = 4.dp)) }
                TvText("Or open this address:", color = t.textMuted, modifier = Modifier.padding(top = 10.dp))
                b.shortUrl?.let { Text(it, color = t.accent, fontSize = GuideSizes.STEP_SP.let { s -> androidx.compose.ui.unit.TextUnit(s.toFloat(), androidx.compose.ui.unit.TextUnitType.Sp) }, fontFamily = t.font, maxLines = 1, softWrap = false, modifier = Modifier.probe("bring_url")) }
                TvText(BringCopy.PHONE_LINE, color = t.textMuted, maxLines = 2, modifier = Modifier.padding(top = 4.dp))
            }
            PillButton(BringCopy.HERE, onClick = here, modifier = Modifier.padding(top = 18.dp).focusRequester(first).probe("bring_here"))
        }
    }
}

// ---------------------------------------------------------------------- the list

/** A full-width row: a mark, the name, and what's to do or what was typed on the right. */
@Composable
private fun ListRow(mark: String, title: String, trailing: String?, onClick: () -> Unit, modifier: Modifier = Modifier, accent: Boolean = false, dim: Boolean = false, sub: String? = null) {
    val t = theme
    val shape = RoundedCornerShape(t.pillRadius)
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().heightIn(min = BringSizes.ROW_DP.dp).a11y(listOfNotNull(title, sub, trailing).joinToString(", ")).probeFocus("bringrow:$title"),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(containerColor = t.tile, contentColor = if (dim) t.textMuted else t.text, focusedContainerColor = t.text, focusedContentColor = t.backgroundSolid,
            pressedContainerColor = t.accent, pressedContentColor = t.onAccent),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        border = ClickableSurfaceDefaults.border(border = Border(BorderStroke(1.dp, if (accent) t.accent else t.panelBorder), shape = shape)),
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = BringSizes.ROW_DP.dp).padding(horizontal = 18.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (mark.isNotEmpty()) Text(mark, fontSize = TvType.body, fontFamily = t.font, fontWeight = t.titleWeight, modifier = Modifier.width(34.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = TvType.body, fontFamily = t.font, fontWeight = t.titleWeight, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (sub != null) Text(sub, color = LocalContentColor.current.copy(alpha = 0.75f), fontSize = TvType.meta, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (trailing != null) Text(trailing, color = LocalContentColor.current.copy(alpha = 0.8f), fontSize = TvType.body, fontFamily = t.font, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 16.dp).widthIn(max = 380.dp))
        }
    }
}

@Composable
private fun CheckList(b: BringState) {
    val fm = LocalFocusManager.current
    val t = theme
    val l = b.list
    val top = remember { FocusRequester() }
    val rowFocus = remember { HashMap<Int, FocusRequester>() }
    var ask by remember { mutableStateOf<Int?>(null) }
    var run by remember { mutableStateOf(false) } // "Pick 3" goes through them one after another
    var focusTick by remember { mutableIntStateOf(0) }
    var backTo by remember { mutableStateOf<Int?>(null) }
    val rows = rememberLazyListState()
    // The first button when the list opens; after an answer, the row it was about.
    LaunchedEffect(focusTick) { if (backTo?.let { rowFocus[it] }?.take(fm) != true) top.take(fm) }
    fun answered(id: Int) {
        val more = if (run) b.list.open.firstOrNull() else null
        if (more != null) ask = more.id else { ask = null; backTo = if (run) null else id; run = false; focusTick++ }
    }
    val n = l.toAdd.size; val open = l.open.size
    Column(Modifier.fillMaxSize().padding(start = Dims.gutter, end = Dims.gutter, top = Dims.safeTop)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TitleText(BringCopy.LIST_TITLE)
            Spacer(Modifier.width(20.dp))
            TvText(BringCopy.summary(l), color = t.textMuted, modifier = Modifier.probe("bring_summary"))
        }
        if (l.cut) TvText(BringCopy.CUT, color = t.accent, modifier = Modifier.padding(top = 4.dp))
        Row(Modifier.padding(top = 12.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            // One requester on whichever button leads: the questions first, then Add.
            if (open > 0) PillButton(BringCopy.pickNext(open), primary = true, onClick = { run = true; ask = b.list.open.firstOrNull()?.id }, modifier = Modifier.focusRequester(top).probe("bring_pick"))
            if (n > 0 || l.found > 0) PillButton(if (n > 0) BringCopy.add(n) else "Done", primary = open == 0, onClick = { b.save() }, modifier = (if (open == 0) Modifier.focusRequester(top) else Modifier).probe("bring_add"))
            PillButton(BringCopy.ADD_MORE, onClick = { b.searchFor = null; b.query = ""; b.mode = BringState.Mode.SEARCH }, modifier = if (open == 0 && n == 0 && l.found == 0) Modifier.focusRequester(top) else Modifier)
        }
        LazyColumn(Modifier.fillMaxSize().probe("bring_list"), state = rows, contentPadding = PaddingValues(bottom = 60.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(l.rows.size, key = { l.rows[it].id }) { i ->
                val r = l.rows[i]
                val m = Modifier.focusRequester(remember(r.id) { rowFocus.getOrPut(r.id) { FocusRequester() } }).then(if (i == 0) Modifier.probe("bring_row0") else Modifier)
                val hit = r.hit
                when {
                    hit != null -> ListRow(if (r.on) "\u2713" else "\u00B7", hit.name, when { !r.on -> BringCopy.LEFT_OUT; r.already -> BringCopy.ALREADY; r.typed.equals(hit.name, true) -> null; else -> "You typed: ${r.typed}" },
                        onClick = { b.change { it.keep(r.id, !r.on) } }, modifier = m, dim = !r.on)
                    r.open -> ListRow("?", r.typed, BringCopy.OPEN_ROW, onClick = { run = false; ask = r.id }, modifier = m, accent = true)
                    else -> ListRow("\u00B7", r.typed, if (r.on) BringCopy.MISSING_ROW else BringCopy.LEFT_OUT, onClick = { run = false; ask = r.id }, modifier = m, dim = true)
                }
            }
        }
    }
    ask?.let { id -> l.rows.firstOrNull { it.id == id } }?.let { r ->
        androidx.compose.runtime.key(r.id) {
            Which(r, onPick = { i -> b.pick(r.id, i); answered(r.id) }, onSearch = { ask = null; run = false; b.searchFor = r; b.query = ""; b.mode = BringState.Mode.SEARCH },
                onBack = { ask = null; run = false; backTo = r.id; focusTick++ })
        }
    }
}

/** One question: up to three channels, search, or skip. */
@Composable
private fun Which(r: BringList.Row, onPick: (Int?) -> Unit, onSearch: () -> Unit, onBack: () -> Unit) {
    val fm = LocalFocusManager.current
    val t = theme
    val first = remember { FocusRequester() }
    BackHandler { onBack() }
    LaunchedEffect(Unit) { first.take(fm) }
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(680.dp).trapFocus().probe("bring_which"), color = t.backgroundSolid) {
            Column(Modifier.padding(26.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TitleText(if (r.options.isEmpty()) BringCopy.noMatch(r.typed) else BringCopy.which(r.typed), size = TvType.rowTitle)
                if (r.options.isEmpty()) TvText(BringCopy.NO_MATCH_LINE, color = t.textMuted, maxLines = 2)
                r.options.forEachIndexed { i, o -> ListRow("", o.name, null, onClick = { onPick(i) }, modifier = if (i == 0) Modifier.focusRequester(first) else Modifier, sub = o.section) }
                if (r.more > 0) TvText(BringCopy.moreLine(r.more), color = t.textMuted, maxLines = 2)
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    PillButton(BringCopy.SEARCH, onClick = onSearch, modifier = if (r.options.isEmpty()) Modifier.focusRequester(first) else Modifier)
                    PillButton(BringCopy.SKIP_ONE, onClick = { onPick(null) })
                }
            }
        }
    }
}

// ---------------------------------------------------------------------- picking on the TV

/** Search's own pad on the left; on the right the channels it finds, each ticked with OK, and a running count. */
@Composable
private fun Search(state: AppState, b: BringState) {
    val fm = LocalFocusManager.current
    val t = theme
    val pad = remember { FocusRequester() }
    var padFocused by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf<List<BringHit>>(emptyList()) }
    var shown by remember { mutableStateOf("") }
    val one = b.searchFor
    val list = rememberLazyListState()
    LaunchedEffect(b.query, state.rowsVersion) {
        val q = b.query
        if (q.isNotBlank()) delay(200)
        found = withContext(Dispatchers.Default) { state.searchIndex?.channels(q).orEmpty().map { BringHit(it.streamId, it.name.trim(), state.categoryName(it.categoryId)?.trim().orEmpty()) } }
        shown = q
        list.scrollToItem(0)
    }
    LaunchedEffect(Unit) { pad.take(fm) }
    // Back in the results goes to the pad first, as in Search.
    BackHandler(enabled = !padFocused) { runCatching { pad.requestFocus() } }
    fun done() { b.searchFor = null; b.mode = if (b.list.rows.isEmpty()) BringState.Mode.START else BringState.Mode.LIST }
    val picked = b.list.rows.filter { it.on && it.hit != null }
    val rows = if (b.query.isBlank()) (if (one == null) picked.asReversed().map { it.hit!! } else emptyList()) else found
    Row(Modifier.fillMaxSize().padding(start = Dims.gutter, end = Dims.gutter, top = Dims.safeTop - 8.dp).onPreviewKeyEvent { ev ->
        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val ne = ev.nativeKeyEvent
        if (ne.keyCode == android.view.KeyEvent.KEYCODE_DEL) { b.query = SearchPad.apply(b.query, SearchPad.BACK); true }
        else SearchPad.typed(ne.unicodeChar.toChar())?.takeIf { ne.unicodeChar != 0 }?.let { b.query = SearchPad.apply(b.query, it); true } ?: false
    }) {
        SearchPadPanel(b.query, { b.query = it }, pad, null, false, null, onFocus = { padFocused = it })
        Column(Modifier.weight(1f).padding(start = 28.dp)) {
            Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                TitleText(if (one != null) "For \u201C${one.typed}\u201D" else BringCopy.picked(picked.size), size = TvType.rowTitle, modifier = Modifier.weight(1f).probe("bring_count"))
                PillButton(if (one != null) "Cancel" else "Done", primary = one == null && picked.isNotEmpty(), onClick = { done() }, modifier = Modifier.probe("bring_done"))
            }
            if (rows.isEmpty()) TvText(if (b.query.isBlank()) BringCopy.SEARCH_HINT else if (shown != b.query) "" else "Nothing matches \u201C${b.query.trim()}\u201D.", color = t.textMuted, maxLines = 2)
            // Down on the last result stays there (it went back to the pad's nearest letter).
            LazyColumn(Modifier.fillMaxSize().focusProperties { onExit = { if (requestedFocusDirection == FocusDirection.Down) cancelFocusChange() } }.focusGroup(), state = list, contentPadding = PaddingValues(bottom = 50.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(rows.size, key = { rows[it].id }) { i ->
                    val h = rows[i]
                    val on = one == null && b.list.has(h.id)
                    ListRow(if (one != null) "" else if (on) "\u2713" else "+", h.name, if (one == null && !on && state.isFavorite(h.id)) BringCopy.ALREADY else null, sub = h.section.ifEmpty { null },
                        onClick = { if (one != null) { b.answer(one, h); done() } else b.toggle(h) }, accent = on, modifier = if (i == 0) Modifier.probe("bring_result0") else Modifier)
                }
            }
        }
    }
}
