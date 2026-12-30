package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.FirstRun
import me.proctor.shieldplayer.FirstRun.Step
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.SettingsMenu
import me.proctor.shieldplayer.SetupCopy
import me.proctor.shieldplayer.preview.Preview

/** spec.md "1.39" (design A2): the guide's sizes on the 960 x 540 dp canvas. */
object GuideSizes {
    const val COLUMN_DP = 720
    const val STEP_SP = 18
    const val BUTTON_MIN_W_DP = 200
    const val BUTTON_GAP_DP = 16
    const val CODE_BOX_W = 56
    const val CODE_BOX_H = 72
}

/**
 * 1.39 first-run guide (spec.md "1.39"; design A2, A3). One layout for every step: full screen, opaque, one centred
 * column at most 720 dp, the step line, a title (28 sp, two lines at most), a body (20 sp, three lines at most), then
 * the step's controls with the choices stacked so Down walks them in order. The first primary button takes focus.
 */
@Composable
fun FirstRunScreen(state: AppState) {
    val g = state.guide1
    var leaving by remember { mutableStateOf(false) }
    // 1.45: this step has a list and a search of its own, so it draws the whole screen.
    if (g.step == Step.FAVORITES) { BringFavorites(state, inGuide = true); return }
    BackHandler(enabled = !leaving) { if (!state.guideBack()) leaving = true }
    val keyboard = remember { KeyboardHost() }
    Box(Modifier.fillMaxSize().background(theme.backgroundSolid).probe("guide_screen")) {
        Box(Modifier.fillMaxSize().padding(horizontal = 40.dp, vertical = 30.dp), contentAlignment = Alignment.Center) {
            // A new column per step, so each step starts with its own focus and its own measured boxes.
            androidx.compose.runtime.key(g.step) { Column(Modifier.widthIn(max = GuideSizes.COLUMN_DP.dp).fillMaxWidth().probe("guide_column")) {
                when (g.step) {
                    Step.WELCOME -> Welcome(state)
                    Step.SIGN_IN -> SignedIn(state)
                    Step.NAME -> NameStep(state, keyboard)
                    Step.HOME_HUB -> HomeHubStep(state)
                    Step.JOIN -> JoinStep(state, keyboard)
                    Step.PIN -> PinStep(state, keyboard)
                    Step.LOGINS -> LoginsStep(state, keyboard)
                    Step.WHO -> WhoStep(state)
                    Step.MAIN_TV -> MainTvStep(state, keyboard)
                    Step.FAVORITES -> {}
                    Step.EXTRAS -> ExtrasStep(state)
                    Step.BETTING -> BettingStep(state)
                    Step.DONE -> DoneStep(state)
                }
            } }
        }
        TvKeyboard(keyboard, Modifier.align(Alignment.BottomCenter))
        if (leaving) ExitDialog { leaving = false }
    }
}

/** The step line, title and body every step starts with. */
@Composable
internal fun Head(state: AppState, title: String, body: String?, stepLine: Boolean = true) {
    val t = theme
    val g = state.guide1
    if (stepLine) FirstRun.stepLine(g.path, g.facts, g.step)?.let {
        androidx.tv.material3.Text(it, color = t.textMuted, fontSize = GuideSizes.STEP_SP.sp, fontFamily = t.font, maxLines = 1,
            modifier = Modifier.probe("guide_stepline"))
        Spacer(Modifier.height(8.dp))
    }
    Box(Modifier.probe("guide_title")) {
        androidx.tv.material3.Text(title, color = t.text, fontSize = TvType.screenTitle, fontWeight = t.titleWeight, fontFamily = t.font, maxLines = 2, lineHeight = 34.sp)
    }
    if (body != null) Box(Modifier.padding(top = 10.dp).probe("guide_body")) { TvText(body, color = t.textMuted, maxLines = 3) }
}

/** The error under the head, in the table's words (never a raw code). */
@Composable
private fun ErrorBlock(e: SetupCopy.Err?) {
    if (e == null) return
    val t = theme
    Column(Modifier.padding(top = 14.dp).probe("guide_error")) {
        TvText(e.title, weight = t.titleWeight, maxLines = 2)
        e.body?.let { TvText(it, color = t.textMuted, maxLines = 3) }
    }
}

/**
 * Up to three choices plus Skip, stacked: 48 dp tall pills at least 200 dp wide, 16 dp apart. The first takes focus
 * when the step appears (or when [focusKey] changes). [primaryIndex]: which one is filled (Skip never is).
 */
@Composable
internal fun Choices(choices: List<Pair<String, () -> Unit>>, primaryIndex: Int = 0, focusKey: Any? = Unit, skip: (() -> Unit)? = null, autoFocus: Boolean = true, skipLabel: String = SetupCopy.SKIP) {
    val first = remember { FocusRequester() }
    val fm = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(focusKey) { if (autoFocus) first.take(fm) }
    Column(Modifier.padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(GuideSizes.BUTTON_GAP_DP.dp)) {
        choices.forEachIndexed { i, (label, go) ->
            PillButton(label, onClick = go, primary = i == primaryIndex,
                modifier = Modifier.widthIn(min = GuideSizes.BUTTON_MIN_W_DP.dp).probe("guide_btn$i").then(if (i == 0) Modifier.focusRequester(first) else Modifier))
        }
        if (skip != null) PillButton(skipLabel, onClick = skip, modifier = Modifier.widthIn(min = GuideSizes.BUTTON_MIN_W_DP.dp).probe("guide_skip"))
    }
}

// ---------------------------------------------------------------------- 1. Welcome, 1a. Found your hub

@Composable
private fun Welcome(state: AppState) {
    val g = state.guide1
    val ctx = LocalContext.current
    val found by state.sync.discovered.collectAsState()
    // A1: a hub that's already been found, or answers within 3 s, leads (later ones wait for Join). 1.50: nothing starts
    // looking here: on Android 17 that opens a system box over the first screen (SyncManager.lookAtStart).
    var leadWithHub by remember { mutableStateOf(false) }
    var notMine by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (Preview.active) return@LaunchedEffect
        val end = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < end && state.sync.discovered.value.isEmpty()) kotlinx.coroutines.delay(200)
        leadWithHub = state.sync.discovered.value.isNotEmpty()
    }
    // Second opinion Q1-2, Q1-3: hubs said not to be theirs stay out; with more than one the full list is on Join.
    val hubs = found.filter { it.url !in g.rejected }
    // Q1-1: the one hub's own name and key fingerprint before anything is typed (display only).
    val peek by androidx.compose.runtime.produceState<me.proctor.shieldplayer.sync.SyncManager.Peek?>(null, hubs.singleOrNull()?.url) {
        value = hubs.singleOrNull()?.url?.let { u -> withContext(Dispatchers.IO) { state.sync.peek(u) } }
    }
    fun lookAround() { ctx.findActivity()?.let { if (!Preview.open(it)) state.showToast(SetupCopy.line(SetupCopy.PREVIEW_FULL)) } }
    // A TV that is already the hub never restarts into preview (1.37 review L2).
    val canPreview = state.sync.mode != me.proctor.shieldplayer.sync.SyncManager.Mode.SELF
    if (leadWithHub && !notMine && hubs.isNotEmpty() && !g.reopened) {
        if (hubs.size == 1) {
            Head(state, SetupCopy.foundTitle(peek?.name ?: hubs[0].name), peek?.let { "Address ${SetupCopy.shortAddr(hubs[0].url)}. Fingerprint ${it.fingerprint}. If it doesn't match what your hub shows, it isn't yours." }
                ?: "Address ${SetupCopy.shortAddr(hubs[0].url)}.")
            Choices(listOfNotNull(
                SetupCopy.JOIN_IT to { g.hubUrl = hubs[0].url; g.path = FirstRun.Path.MORE_TVS; state.guideGo(Step.NAME) },
                SetupCopy.NOT_MINE to { g.rejected.add(hubs[0].url); notMine = true },
                if (canPreview) SetupCopy.LOOK_AROUND to { lookAround() } else null,
            ), focusKey = "found")
        } else {
            // A list here would show only a few; a flood of made-up hubs could push the real one off it. Join lists them
            // all, each with its fingerprint once picked.
            Head(state, "Found ${hubs.size} hubs on your network.", "Pick yours on the next steps. If its fingerprint doesn't match what your hub shows, pick another.")
            Choices(listOf(
                "Join one of them" to { g.path = FirstRun.Path.MORE_TVS; state.guideGo(Step.NAME) },
                SetupCopy.NONE_OF_THESE to { g.rejected.addAll(hubs.map { it.url }); notMine = true },
            ), focusKey = "found")
        }
        return
    }
    Head(state, SetupCopy.WELCOME_TITLE, SetupCopy.WELCOME_BODY)
    Choices(listOfNotNull(
        SetupCopy.ONLY_TV to { g.path = FirstRun.Path.ONLY_TV; state.guideNext() },
        SetupCopy.MORE_TVS to { g.path = FirstRun.Path.MORE_TVS; state.sync.lookForHubs(); state.guideNext() },
        if (canPreview && !g.reopened) SetupCopy.LOOK_AROUND to { lookAround() } else null,
    ), focusKey = "welcome")
}

/** Reopened on a TV that's signed in: says so (the sign-in form itself is the sign-in screen). */
@Composable
private fun SignedIn(state: AppState) {
    Head(state, "This TV is signed in.", "To use a different login, sign out in Settings > Profiles and account.")
    Choices(listOf(SetupCopy.NEXT to { state.guideNext() }))
}

// ---------------------------------------------------------------------- 3. Name this TV

@Composable
private fun NameStep(state: AppState, keyboard: KeyboardHost) {
    val t = theme
    val g = state.guide1
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    // The TV's own name from Android settings leads the pills when it's set (design A3 step 3).
    val own = remember { runCatching { android.provider.Settings.Global.getString(ctx.contentResolver, android.provider.Settings.Global.DEVICE_NAME) }.getOrNull() }
    val pills = remember(own) { FirstRun.namePills(own) }
    var typing by remember { mutableStateOf(g.typedName.isNotEmpty()) }
    val field = remember { TvFieldState() }
    val firstPill = remember { FocusRequester() }
    LaunchedEffect(Unit) { androidx.compose.runtime.withFrameNanos { }; runCatching { firstPill.requestFocus() } }
    fun choose(n: String) {
        val problem = FirstRun.nameProblem(n)
        if (problem != null) { g.error = SetupCopy.Err(problem, null, emptyList()); return }
        g.name = n.trim()
        // Reopened on a joined TV: the new name goes to the hub now (1.38 self-rename); taken names come back here.
        if (state.sync.mode == me.proctor.shieldplayer.sync.SyncManager.Mode.CLIENT) scope.launch {
            val code = withContext(Dispatchers.IO) { state.sync.renameSelfCode(n) }
            if (code == null) state.guideNext() else { g.error = SetupCopy.forHubCode(code, n.trim()); runCatching { firstPill.requestFocus() } }
        } else { state.sync.deviceName = n.trim(); state.guideNext() }
    }
    Head(state, SetupCopy.NAME_TITLE, SetupCopy.NAME_BODY + (g.name?.let { " Now: $it." } ?: ""))
    ErrorBlock(g.error)
    PillRow(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 18.dp)) {
        pills.forEachIndexed { i, n ->
            val on = g.name.equals(n, ignoreCase = true)
            PillButton((if (on) "\u2713 " else "") + n, selected = on, onClick = { choose(n) },
                modifier = Modifier.probe("guide_name$i").then(if (i == 0) Modifier.focusRequester(firstPill) else Modifier))
        }
        PillButton(SetupCopy.TYPE_A_NAME, onClick = { typing = true; field.editing = true }, modifier = Modifier.probe("guide_typename"))
    }
    if (typing) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 14.dp)) {
        Box(Modifier.width(360.dp)) {
            TvTextField(g.typedName, { g.typedName = it.take(FirstRun.NAME_MAX + 8) }, "This TV's name", fieldState = field, keyboard = keyboard,
                label = "This TV's name", imeAction = ImeAction.Done, onImeAction = { choose(g.typedName) })
        }
        PillButton(SetupCopy.NEXT, primary = true, onClick = { choose(g.typedName) })
    }
    TvText("1 to 32 characters: letters, numbers, spaces and ' - .", color = t.textMuted, size = TvType.small, modifier = Modifier.padding(top = 12.dp))
}

// ---------------------------------------------------------------------- 4. Home hub?

@Composable
private fun HomeHubStep(state: AppState) {
    val t = theme
    val g = state.guide1
    var howTo by g::howTo
    val mode = state.sync.mode
    if (mode != me.proctor.shieldplayer.sync.SyncManager.Mode.NONE) {
        val what = if (mode == me.proctor.shieldplayer.sync.SyncManager.Mode.SELF) "This TV is the hub." else "Hub: ${state.sync.hubName ?: "your home hub"}, joined."
        Head(state, SetupCopy.HUB_TITLE, what)
        Choices(listOf(SetupCopy.NEXT to { g.path = if (mode == me.proctor.shieldplayer.sync.SyncManager.Mode.SELF) FirstRun.Path.TV_HUB else FirstRun.Path.MORE_TVS; g.step = Step.JOIN; state.guideNext() }))
        return
    }
    Head(state, SetupCopy.HUB_TITLE, SetupCopy.HUB_BODY)
    // Review 1.39 M3: the how-to (a 160 dp QR and its line) sits beside the choices, not above them; above, the column
    // ran to about 554 dp against the 480 dp safe height.
    Row {
        Box {
            Choices(listOf(
                SetupCopy.HUB_YES to { g.path = FirstRun.Path.MORE_TVS; state.guideGo(Step.JOIN) },
                (if (howTo) "Hide how" else SetupCopy.HUB_HOWTO) to { howTo = !howTo },
                SetupCopy.HUB_THIS_TV to { state.guideBecomeHub() },
            ), focusKey = Unit, skip = { g.skipped.add(Step.JOIN); g.path = FirstRun.Path.MORE_TVS; g.step = Step.JOIN; state.guideNext(skip = true) })
        }
        if (howTo) Column(Modifier.padding(start = 32.dp, top = 22.dp).probe("guide_howto_panel")) {
            QrImage(SetupCopy.HUB_INSTALL_URL, Modifier.size(160.dp).probe("guide_qr"))
            TvText(SetupCopy.HUB_HOWTO_LINE, color = t.text, maxLines = 4, modifier = Modifier.padding(top = 10.dp).probe("guide_howto"))
        }
    }
    if (!howTo) TvText(SetupCopy.HUB_THIS_TV_LINE, color = t.textMuted, size = TvType.small, maxLines = 2, modifier = Modifier.padding(top = 10.dp))
}

// ---------------------------------------------------------------------- 5. Join

@Composable
private fun JoinStep(state: AppState, keyboard: KeyboardHost) {
    val t = theme
    val g = state.guide1
    val found by state.sync.discovered.collectAsState()
    LaunchedEffect(Unit) { if (found.isEmpty()) state.sync.lookForHubs() }
    // Second opinion Q1-2: picked for the person only when exactly one hub answered that they didn't turn down; its
    // name and fingerprint show above the code before anything is typed.
    val choices = found.filter { it.url !in g.rejected }
    if (g.hubUrl.isEmpty()) choices.singleOrNull()?.let { g.hubUrl = it.url }
    val peek by androidx.compose.runtime.produceState<me.proctor.shieldplayer.sync.SyncManager.Peek?>(null, g.hubUrl) {
        value = null
        val u = g.hubUrl
        if (u.isNotBlank()) { kotlinx.coroutines.delay(600); value = withContext(Dispatchers.IO) { state.sync.peek(u) } }
    }
    if (state.sync.mode == me.proctor.shieldplayer.sync.SyncManager.Mode.CLIENT) {
        Head(state, "Joined ${state.sync.hubName ?: "your home hub"}.", state.sync.hubFingerprint?.let { "Hub fingerprint: $it" })
        Choices(listOf(SetupCopy.NEXT to { state.guideNext() }))
        return
    }
    val addr = remember { TvFieldState() }
    val firstHub = remember { FocusRequester() }
    val codeState = remember { TvFieldState() }
    val codeFocus = remember { FocusRequester() }
    var otherTv by remember { mutableStateOf(false) }
    // Focus: the code when a hub is picked; else the hub list when there is one; else the address.
    LaunchedEffect(Unit) { androidx.compose.runtime.withFrameNanos { }; runCatching { if (g.hubUrl.isNotEmpty()) codeFocus.requestFocus() else if (choices.size > 1) firstHub.requestFocus() else addr.shell.requestFocus() } }
    // "Get a code from another TV" swaps the line under the title (a line added under the buttons ran off 540 dp).
    // With an error showing, the error takes the body's place, so the column stays inside 540 dp.
    Head(state, SetupCopy.JOIN_TITLE, when {
        g.error != null -> null
        otherTv -> SetupCopy.JOIN_OTHER_TV
        peek != null -> SetupCopy.peekLine(peek!!.name, peek!!.fingerprint)
        else -> SetupCopy.JOIN_BODY
    })
    ErrorBlock(g.error)
    // Every hub found, in one row that scrolls in place of the address (a flood of made-up ones can't push the real
    // one off a short list, and the column still fits 540 dp). The row ends with "Type the hub's address".
    var typingAddr by remember { mutableStateOf(false) }
    if (choices.size > 1 && !typingAddr) androidx.compose.foundation.lazy.LazyRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 14.dp).fillMaxWidth().probe("guide_hublist")) {
        items(choices.size) { i -> val f = choices[i]
            PillButton((if (g.hubUrl == f.url) "\u2713 " else "") + f.name, selected = g.hubUrl == f.url, onClick = { g.hubUrl = f.url },
                modifier = if (i == 0) Modifier.focusRequester(firstHub) else Modifier) }
        item { PillButton(SetupCopy.TYPE_ADDRESS, onClick = { g.hubUrl = ""; typingAddr = true }) }
    } else Box(Modifier.padding(top = 14.dp).fillMaxWidth()) {
        // The address has the column's width (beside the code boxes its example was cut), the eight boxes under it.
        TvTextField(g.hubUrl, { g.hubUrl = it.take(80) }, "Hub address, like 192.168.1.20:8765", fieldState = addr, keyboard = keyboard,
            keyboardType = KeyboardType.Uri, label = "Hub address")
    }
    LaunchedEffect(typingAddr) { if (typingAddr) { androidx.compose.runtime.withFrameNanos { }; runCatching { addr.shell.requestFocus() } } }
    Box(Modifier.padding(top = 14.dp)) { CodeBoxes(g.code, { g.code }, { g.code = FirstRun.cleanCode(it); if (g.code.length == 8) state.guideJoin() }, codeState, keyboard, codeFocus) }
    // Focus starts on the code (or the address when none is known); after an error, on Join (Try again).
    Choices(listOf(
        (if (g.busy) "Joining\u2026" else "Join") to { state.guideJoin() },
        (if (otherTv) "Use the hub's code" else "Get a code from another TV") to { otherTv = !otherTv },
    ), focusKey = g.error, autoFocus = g.error != null, skip = { g.skipped.add(Step.JOIN); state.guideNext(skip = true) })
}

/**
 * Design A2 code entry: eight boxes in two groups of four (56 x 72 dp, 8 dp apart, 24 dp between groups, digits at
 * 38 sp). The remote's digit keys type straight in; OK opens the keyboard; spaces and dashes are ignored (F18). The
 * eighth digit submits on its own (the caller's [onChange]).
 */
@Composable
private fun CodeBoxes(code: String, current: () -> String, onChange: (String) -> Unit, f: TvFieldState, keyboard: KeyboardHost, focus: FocusRequester) {
    val t = theme
    var focused by remember { mutableStateOf(false) }
    @Suppress("NAME_SHADOWING") val code = FirstRun.cleanCode(code)
    val latest = androidx.compose.runtime.rememberUpdatedState(code)
    val change = androidx.compose.runtime.rememberUpdatedState(onChange)
    f.label = "Hub code"; f.text = { latest.value }; f.onText = { change.value(it) }; f.password = false; f.urlKeys = false
    f.action = ImeAction.Done; f.onAction = {}
    val typing = keyboard.target === f
    LaunchedEffect(f.editing) { if (f.editing) keyboard.open(f) }
    Row(
        Modifier.focusRequester(focus).focusRequester(f.shell).onFocusChanged { focused = it.isFocused }
            .onKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                val d = when (ev.key) { Key.Zero, Key.NumPad0 -> '0'; Key.One, Key.NumPad1 -> '1'; Key.Two, Key.NumPad2 -> '2'; Key.Three, Key.NumPad3 -> '3'
                    Key.Four, Key.NumPad4 -> '4'; Key.Five, Key.NumPad5 -> '5'; Key.Six, Key.NumPad6 -> '6'; Key.Seven, Key.NumPad7 -> '7'
                    Key.Eight, Key.NumPad8 -> '8'; Key.Nine, Key.NumPad9 -> '9'; else -> null }
                // [current] reads the state itself: digits pressed faster than a frame were lost through [latest] (emulator).
                when {
                    d != null -> { change.value(FirstRun.cleanCode(current()) + d); true }
                    ev.key == Key.Backspace || ev.key == Key.Delete -> { change.value(FirstRun.cleanCode(current()).dropLast(1)); true }
                    ev.key == Key.DirectionCenter || ev.key == Key.Enter -> { f.editing = true; true }
                    else -> false
                }
            }
            .focusable().a11y("Hub code, 8 digits" + if (code.isNotEmpty()) ", ${code.length} typed" else "").probe("guide_code"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0 until 8) {
            if (i == 4) Spacer(Modifier.width(24.dp)) else if (i > 0) Spacer(Modifier.width(8.dp))
            val on = focused || typing
            val shape = RoundedCornerShape(10.dp)
            Box(Modifier.size(GuideSizes.CODE_BOX_W.dp, GuideSizes.CODE_BOX_H.dp).background(if (on) t.tileFocused else t.tile, shape)
                .border(if (on && i == code.length.coerceAtMost(7)) t.focusBorderWidth else 1.dp, if (on) t.focusBorder else t.panelBorder, shape),
                contentAlignment = Alignment.Center) {
                code.getOrNull(i)?.let { androidx.tv.material3.Text(it.toString(), color = t.text, fontSize = TvType.hero, fontFamily = t.font) }
            }
        }
    }
}

/**
 * Second opinion Q2-2 (design C1): a PIN or password typed in the guide is dropped when the app leaves the screen
 * (Home, another app: ON_STOP), as well as when it's sent, skipped or the step is left.
 */
@Composable
private fun ClearOnStop(clear: () -> Unit) {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val latest = androidx.compose.runtime.rememberUpdatedState(clear)
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) latest.value() }
        lifecycle.addObserver(o)
        onDispose { lifecycle.removeObserver(o); latest.value() }
    }
}

// ---------------------------------------------------------------------- 6. Create the household PIN

@Composable
private fun PinStep(state: AppState, keyboard: KeyboardHost) {
    val t = theme
    val g = state.guide1
    val scope = rememberCoroutineScope()
    var a by remember { mutableStateOf("") }; var b by remember { mutableStateOf("") }
    val fa = remember { TvFieldState() }; val fb = remember { TvFieldState() }
    var tries by remember { mutableStateOf(0) }
    ClearOnStop { a = ""; b = "" }
    LaunchedEffect(tries) { androidx.compose.runtime.withFrameNanos { }; runCatching { fa.shell.requestFocus() } }
    Head(state, SetupCopy.PIN_TITLE, SetupCopy.PIN_BODY)
    ErrorBlock(g.error)
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 16.dp)) {
        Box(Modifier.width(240.dp)) { TvTextField(a, { s -> a = s.filter { it.isDigit() }.take(8) }, "PIN", fieldState = fa, password = true, keyboard = keyboard, label = "PIN, 4 to 8 digits", keyboardType = KeyboardType.NumberPassword) }
        Box(Modifier.width(240.dp)) { TvTextField(b, { s -> b = s.filter { it.isDigit() }.take(8) }, "Type it again", fieldState = fb, password = true, keyboard = keyboard, label = "Type the PIN again", keyboardType = KeyboardType.NumberPassword) }
    }
    Choices(listOf(SetupCopy.SAVE_PIN to {
        when {
            a.length < 4 -> g.error = SetupCopy.PIN_SHORT
            // The one screen that clears on an error, on purpose (design A3 step 6).
            a != b -> { g.error = SetupCopy.PIN_MISMATCH; a = ""; b = ""; tries++ }
            else -> scope.launch {
                val code = withContext(Dispatchers.IO) { state.sync.createPinCode(a) }
                a = ""; b = ""
                if (code == null) state.guideNext() else { g.error = SetupCopy.forHubCode(code); tries++ }
            }
        }
    }), focusKey = "pin-buttons", autoFocus = false, skip = { a = ""; b = ""; state.guideNext(skip = true) })
    TvText(SetupCopy.PIN_SKIP_LINE, color = t.textMuted, size = TvType.small, maxLines = 2, modifier = Modifier.padding(top = 10.dp))
}

// ---------------------------------------------------------------------- 7. Add logins

@Composable
private fun LoginsStep(state: AppState, keyboard: KeyboardHost) {
    val g = state.guide1
    val scope = rememberCoroutineScope()
    var form by remember { mutableStateOf(false) }
    var added by remember { mutableStateOf(0) }
    var label by remember { mutableStateOf("") }; var server by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }; var pw by remember { mutableStateOf("") }; var pin by remember { mutableStateOf("") }
    val f1 = remember { TvFieldState() }; val f2 = remember { TvFieldState() }; val f3 = remember { TvFieldState() }; val f4 = remember { TvFieldState() }; val f5 = remember { TvFieldState() }
    ClearOnStop { pw = ""; pin = "" }
    var tested by remember { mutableStateOf<String?>(null) }
    Head(state, SetupCopy.LOGINS_TITLE, if (added > 0) "Added $added. " + (tested ?: "The hub keeps them encrypted.") else SetupCopy.LOGINS_BODY)
    ErrorBlock(g.error)
    if (form) {
        LaunchedEffect(Unit) { androidx.compose.runtime.withFrameNanos { }; runCatching { f1.shell.requestFocus() } }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 12.dp)) {
            Box(Modifier.weight(1f)) { TvTextField(label, { label = it.take(40) }, "Name, like Main", fieldState = f1, keyboard = keyboard, label = "Login name") }
            Box(Modifier.weight(1.4f)) { TvTextField(server, { server = it.take(300) }, "Server, like http://host:8080", fieldState = f2, keyboard = keyboard, keyboardType = KeyboardType.Uri, label = "Server") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 10.dp)) {
            Box(Modifier.weight(1f)) { TvTextField(user, { user = it.take(200) }, "Username", fieldState = f3, keyboard = keyboard, label = "Username") }
            Box(Modifier.weight(1f)) { TvTextField(pw, { pw = it.take(300) }, "Password", fieldState = f4, password = true, keyboard = keyboard, label = "Password") }
            Box(Modifier.weight(0.8f)) { TvTextField(pin, { s -> pin = s.filter { it.isDigit() }.take(8) }, "Household PIN", fieldState = f5, password = true, keyboard = keyboard, label = "Household PIN", keyboardType = KeyboardType.NumberPassword) }
        }
    }
    val add: () -> Unit = add@{
        if (!form) { form = true; return@add }
        if (server.isBlank() || user.isBlank()) { g.error = SetupCopy.Err("Type the server and username.", null, emptyList()); return@add }
        scope.launch {
            val code = withContext(Dispatchers.IO) { state.sync.householdCode(pin.ifBlank { null }, "add", "label" to label.trim().ifEmpty { "Main" }, "server" to server.trim(), "username" to user.trim(), "password" to pw) }
            // Design A3 step 7 (review 1.39 L6): the new login is tried once with the TV service, the way sign-in
            // checks it, and the answer is said in the error table's words. Then the password goes.
            val check = if (code != null) null else withContext(Dispatchers.IO) {
                runCatching { me.proctor.shieldplayer.XtreamClient(me.proctor.shieldplayer.Credentials(me.proctor.shieldplayer.Xtream.normalizeServer(server.trim()), user.trim(), pw)).login() }
            }
            pw = ""; pin = "" // never kept once sent, whatever the hub answered (second opinion Q2-2)
            tested = check?.fold({ "Your TV service accepted it." }, { e -> me.proctor.shieldplayer.SetupCopy.signIn(me.proctor.shieldplayer.Errors.fromThrowable(e)).let { "${it.title} ${it.body}" } })
            if (code == null) { added++; g.error = null; label = ""; server = ""; user = ""; form = false; g.facts = g.facts.copy(hubHasLogins = true) }
            else g.error = SetupCopy.forHubCode(code)
        }
    }
    Choices(buildList {
        add((if (form) "Add this login" else if (added > 0) SetupCopy.ADD_ANOTHER else SetupCopy.TYPE_IT_HERE) to add)
        if (added > 0 && !form) add(SetupCopy.NEXT to { pin = ""; g.awaitingSignIn = true; state.signInThroughHub(state.sync.hubName ?: "your hub") })
    }, primaryIndex = if (added > 0 && !form) 1 else 0, focusKey = added to form, autoFocus = !form, skip = { pin = ""; pw = ""; state.guideNext(skip = true) })
}

// ---------------------------------------------------------------------- 8. Who's watching?

@Composable
private fun WhoStep(state: AppState) {
    val g = state.guide1
    val many = state.profiles.size > 1
    // 1.51: a new TV without a hub can bring its people over from the household's Google copy. Only in a build that can.
    if (state.google.on && !many && state.sync.mode == me.proctor.shieldplayer.sync.SyncManager.Mode.NONE && state.sync.cloud == null) {
        val copy = me.proctor.shieldplayer.cloud.CloudCopy
        Head(state, copy.GUIDE_WHO, copy.GUIDE_WHO_BODY)
        Choices(listOf(
            copy.FROM_GOOGLE to { state.google.fromGuide(FirstRun.stepLine(g.path, g.facts, g.step).orEmpty()) },
            copy.TYPE_NAME to { g.awaitingProfiles = true; state.openProfiles() },
        ), skip = { state.guideNext(skip = true) })
        return
    }
    Head(state, SetupCopy.WHO_TITLE, if (many) "This household has ${state.profiles.size} profiles. Pick yours." else SetupCopy.WHO_BODY)
    Choices(listOf(
        (if (many) SetupCopy.PICK_ONE else SetupCopy.JUST_ME) to { if (many) { g.awaitingProfiles = true; state.openProfiles() } else state.guideNext() },
        SetupCopy.ADD_PEOPLE to { g.awaitingProfiles = true; state.openProfiles() },
    ), skip = { state.guideNext(skip = true) })
}

// ---------------------------------------------------------------------- 9. Is this the main TV?

@Composable
private fun MainTvStep(state: AppState, keyboard: KeyboardHost) {
    val g = state.guide1
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    val f = remember { TvFieldState() }
    ClearOnStop { pin = "" }
    Head(state, SetupCopy.MAIN_TITLE, SetupCopy.MAIN_BODY)
    ErrorBlock(g.error)
    // Focus starts on the PIN (the Yes below needs it); after a hub error, on Yes.
    LaunchedEffect(Unit) { androidx.compose.runtime.withFrameNanos { }; runCatching { f.shell.requestFocus() } }
    Box(Modifier.width(300.dp).padding(top = 14.dp)) { TvTextField(pin, { s -> pin = s.filter { it.isDigit() }.take(8) }, "Household PIN", fieldState = f, password = true, keyboard = keyboard, label = "Household PIN", keyboardType = KeyboardType.NumberPassword) }
    Choices(listOf(
        SetupCopy.MAIN_YES to {
            if (pin.length < 4) g.error = SetupCopy.Err("Type the household PIN first.", null, emptyList())
            else scope.launch {
                val code = withContext(Dispatchers.IO) { state.sync.householdCode(pin, "priority", "on" to true) }
                pin = ""
                if (code == null) state.guideNext() else g.error = SetupCopy.forHubCode(code)
            }
        },
        SetupCopy.NO to { pin = ""; state.guideNext() },
    ), focusKey = g.error, autoFocus = g.error != null, skip = { pin = ""; state.guideNext(skip = true) })
}

// ---------------------------------------------------------------------- 10. Extras

@Composable
private fun ExtrasStep(state: AppState) {
    val t = theme
    val hub = state.sync.mode != me.proctor.shieldplayer.sync.SyncManager.Mode.NONE
    Head(state, SetupCopy.EXTRAS_TITLE, null)
    val teams = remember { me.proctor.shieldplayer.sync.Teams.selected(state.sync.store).size }
    Column(Modifier.padding(top = 14.dp).probe("guide_extras"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                TvText(SetupCopy.TEAMS + if (teams > 0) ": $teams" else "", weight = t.titleWeight)
                TvText(SetupCopy.TEAMS_LINE, color = t.textMuted, maxLines = 2)
            }
            PillButton(SetupCopy.SET_UP, onClick = { SettingsMenu.open(state, SettingsMenu.Block.YOUR_TEAMS, Screen.FirstRun) }, modifier = Modifier.probe("guide_teams"))
        }
        Column(Modifier.probe("guide_skipintro")) {
            TvText(SetupCopy.SKIP_INTRO, weight = t.titleWeight)
            TvText(SetupCopy.SKIP_INTRO_LINE, color = t.textMuted, maxLines = 2)
        }
        // 1.46: fantasy comes from a home hub, so a TV without one doesn't hear about it.
        if (hub) Column(Modifier.probe("guide_fantasy")) {
            TvText(SetupCopy.FANTASY, weight = t.titleWeight)
            TvText(if (state.fantasy?.league != null) SetupCopy.FANTASY_CONNECTED else SetupCopy.FANTASY_LINE,
                color = t.textMuted, maxLines = 2)
        }
    }
    // Rows plus stacked Next and Skip don't fit 540 dp; here the two sit side by side (spec.md "1.39").
    val next = remember { FocusRequester() }
    LaunchedEffect(Unit) { androidx.compose.runtime.withFrameNanos { }; runCatching { next.requestFocus() } }
    Row(horizontalArrangement = Arrangement.spacedBy(GuideSizes.BUTTON_GAP_DP.dp), modifier = Modifier.padding(top = 20.dp)) {
        PillButton(SetupCopy.NEXT, primary = true, onClick = { state.guideNext() }, modifier = Modifier.widthIn(min = GuideSizes.BUTTON_MIN_W_DP.dp).focusRequester(next).probe("guide_btn0"))
        PillButton(SetupCopy.SKIP, onClick = { state.guideNext(skip = true) }, modifier = Modifier.widthIn(min = GuideSizes.BUTTON_MIN_W_DP.dp).probe("guide_skip"))
    }
}

// ---------------------------------------------------------------------- 10a. Betting (1.46, a new install only)

@Composable
private fun BettingStep(state: AppState) {
    fun pick(b: me.proctor.shieldplayer.game.Betting) { state.chooseBetting(b); state.guideNext() }
    Head(state, SetupCopy.BETTING_TITLE, SetupCopy.BETTING_BODY)
    Choices(listOf(
        SetupCopy.NO to { pick(me.proctor.shieldplayer.game.Betting.OFF) },
        SetupCopy.BETTING_LINES to { pick(me.proctor.shieldplayer.game.Betting.LINES) },
    ), skip = { state.guideNext(skip = true) })
}

// ---------------------------------------------------------------------- 11. Done

@Composable
private fun DoneStep(state: AppState) {
    val t = theme
    val g = state.guide1
    var another by remember { mutableStateOf(false) }
    val teams = remember { me.proctor.shieldplayer.sync.Teams.selected(state.sync.store).size }
    val joined = state.sync.mode != me.proctor.shieldplayer.sync.SyncManager.Mode.NONE
    val lines = FirstRun.doneLines(g.name ?: state.sync.deviceName.takeIf { joined }, state.sync.hubName, joined, state.creds != null, g.skipped.toSet(), teams, g.favoritesAdded,
        bettingLines = g.bettingSeen && state.betting != me.proctor.shieldplayer.game.Betting.OFF)
    Head(state, SetupCopy.DONE_TITLE, null)
    Column(Modifier.padding(top = 12.dp).probe("guide_done_list"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        lines.forEach { l -> TvText((if (l.skipped) "\u2022 " else "\u2713 ") + l.text, color = if (l.skipped) t.textMuted else t.text, maxLines = 2) }
    }
    Choices(listOf(
        SetupCopy.START_WATCHING to { state.guideFinish() },
        SetupCopy.ANOTHER_TV to { another = !another },
    ))
    if (another) TvText(SetupCopy.ANOTHER_TV_LINE, maxLines = 3, modifier = Modifier.padding(top = 10.dp).probe("guide_another"))
}
