package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.cloud.CloudAct
import me.proctor.shieldplayer.cloud.CloudCopy
import me.proctor.shieldplayer.cloud.CloudFiles
import me.proctor.shieldplayer.cloud.CloudLine
import me.proctor.shieldplayer.cloud.CloudSetup
import me.proctor.shieldplayer.cloud.CloudSetup.Step
import me.proctor.shieldplayer.cloud.CloudState

/*
 * 1.51: Google Drive on screen (docs/design/spec.md, "Google Drive's screens"; the mockups approved 12/29/2026). The part in Settings > Hub and sync, and the screens of
 * [CloudSetup]. A build without the app ID, and the preview, draw nothing of this.
 */

// ---------------------------------------------------------------- Settings > Hub and sync

/** One line for how it's going, what that means, and what can be done about it. */
@Composable
fun GoogleDriveSettings(state: AppState) {
    val google = state.google
    if (!google.on) return
    val t = theme
    val cloud by state.sync.cloudChanges.collectAsState()
    val status = cloud?.status?.collectAsState()?.value
    val deleted by state.sync.cloudDeleted.collectAsState()
    val email = remember(cloud, status?.state) { if (cloud == null) null else state.sync.cloudEmail }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(10_000); tick++ } } // "2 min ago" moves on
    var syncing by remember { mutableStateOf(false) }
    LaunchedEffect(syncing, status) { if (syncing) { delay(if (status?.lastOk == pressedAt) SYNC_SHOWN_MS else 0); syncing = false } }
    val people = state.profiles
    val now = remember(tick, status, syncing) { state.sync.store.now() }
    val line = CloudLine.of(status, now, email, people.filter { it.pin != CloudFiles.PIN_SET }.map { it.name }.ifEmpty { people.map { it.name } }, deleted, syncing)
    // Somebody whose PIN this TV was never told: they stay locked until one is made here.
    val locked = people.filter { it.pin == CloudFiles.PIN_SET }

    // The buttons change with the state, sometimes under the remote. A button that's about to go gives focus to the first, which every state has: left to
    // itself focus falls to Settings' menu, and that opens another section.
    val first = remember { FocusRequester() }
    var at by remember { mutableIntStateOf(-1) }
    var focused by remember { mutableStateOf(false) }
    val want = line.acts.size to locked.map { it.id }
    var shown by remember { mutableStateOf(line.acts to locked) }
    LaunchedEffect(line.acts, want) {
        if (at > 0 && (at >= line.acts.size + locked.size || line.acts != shown.first && at >= minOf(line.acts.size, shown.first.size))) { runCatching { first.requestFocus() }; withFrameNanos { } }
        shown = line.acts to locked
    }
    val hold = { runCatching { first.requestFocus() }; Unit }
    // The words above the buttons come along into view, and the button is never left at the edge: with large text the page stopped at one or the other. Once the
    // remote's own scroll is over, the page moves just far enough for all of this part, or for as much as fits above the button that has focus.
    val pane = LocalPaneScroll.current
    val whole = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    val button = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    val edge = with(LocalDensity.current) { 14.dp.toPx() }; val screen = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height
    LaunchedEffect(at, focused, shown, line.text) {
        if (focused && pane != null) for (n in 1..4) {
            delay(150)
            val w = whole[0]?.takeIf { it.isAttached } ?: continue; val b = button[0]?.takeIf { it.isAttached }
            val top = w.positionInRoot().y; val bottom = top + w.size.height; val low = b?.let { it.positionInRoot().y + it.size.height } ?: bottom
            val by = if (w.size.height + 2 * edge <= screen) (if (bottom > screen - edge) bottom - (screen - edge) else if (top < edge) top - edge else 0f) else if (low > screen - edge) low - (screen - edge) else if (top < edge) maxOf(top - edge, low - (screen - edge)) else 0f
            if (kotlin.math.abs(by) > 1f) pane.scrollTo((pane.value + by).toInt()) else if (n > 1) break
        }
    }

    Panel(Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 28.dp).fillMaxWidth().onGloballyPositioned { whole[0] = it }.onFocusChanged { focused = it.hasFocus }.probe("google")) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 18.dp)) {
            SectionTitle(CloudCopy.TITLE)
            TvText(line.text, color = if (line.warn) WARN else t.text, maxLines = 4, modifier = Modifier.padding(top = 6.dp).probe("google:line"))
            line.sub?.let { TvText(it, color = t.textMuted, maxLines = 8, modifier = Modifier.padding(top = 4.dp).probe("google:sub")) }
            PillRow(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 16.dp)) {
                val (acts, who) = shown
                acts.forEachIndexed { i, a ->
                    PillButton(a.label, primary = line.primary && i == 0, maxLines = 2, onClick = {
                        if (i > 0) hold()
                        if (a == CloudAct.SYNC_NOW) { pressedAt = status?.lastOk ?: 0; syncing = true }
                        press(state, a)
                    }, modifier = Modifier.then(if (i == 0) Modifier.focusRequester(first) else Modifier).onGloballyPositioned { if (at == i) button[0] = it }.onFocusChanged { if (it.isFocused) at = i }.probe("google:${a.name}").probeFocus("google:${a.name}"))
                }
                who.forEachIndexed { i, p ->
                    PillButton(CloudCopy.pinButton(p.name), maxLines = 2, onClick = { hold(); google.locked(p) },
                        modifier = Modifier.onFocusChanged { if (it.isFocused) at = acts.size + i }.probe("google:pin:$i").probeFocus("google:pin:$i"))
                }
            }
        }
    }
}
/** When the copy was last good as Sync now was pressed. */
private var pressedAt = 0L
/** "Syncing" isn't left up longer than this, whatever comes of it. */
private const val SYNC_SHOWN_MS = 20_000L
private val WARN = Color(0xFFFFD66B)

private fun press(state: AppState, a: CloudAct) = when (a) {
    CloudAct.SET_UP -> state.google.setUp()
    CloudAct.SYNC_NOW -> state.sync.cloudPace.now()
    CloudAct.TURN_OFF -> state.google.askOff()
    CloudAct.DELETE -> state.google.askDelete()
    CloudAct.SIGN_IN -> state.google.signInAgain()
    CloudAct.CONNECT_AGAIN -> state.google.connectAgain()
    CloudAct.LEAVE_OFF -> state.google.leaveOff()
    CloudAct.UPDATE -> state.checkUpdates(force = true)
    CloudAct.DELETE_AGAIN -> state.google.deleteAgain()
    CloudAct.HOME_NO -> state.answerOtherHome(false)
    CloudAct.HOME_YES -> state.answerOtherHome(true)
}

// ---------------------------------------------------------------- the screens

/** Whatever [CloudSetup] has up, over the whole screen, and the question of a hub join. A window of its own, so what's behind keeps its place and its focus. */
@Composable
fun GoogleDriveScreens(state: AppState) {
    val g = state.google
    val home by state.sync.homeAsk.collectAsState()
    home?.let { h ->
        Full("home", { state.otherHomeLater() }) { first ->
            Head(CloudCopy.HOME)
            Say(CloudCopy.homeBody(h.names))
            Stack(first, CloudCopy.HOME_NO to { state.answerOtherHome(false) }, CloudCopy.HOME_YES to { state.answerOtherHome(true) })
        }
        return
    }
    val step = g.step ?: return
    val line = g.stepLine
    val t = theme
    when (step) {
        is Step.Pin -> Window({ g.back() }) { Capped(if (step.people.size == 1 && step.people[0].name.length > 14) 1f else 1.3f) { PinPad(if (step.people.size == 1) CloudCopy.enterPin(step.people[0].name) else CloudCopy.ENTER_ANY_PIN, onDone = g::pin, onDismiss = { g.back() }) } }
        is Step.Intro -> Full("intro", { g.back() }) { first ->
            Head(CloudCopy.INTRO)
            Say(CloudCopy.INTRO_BODY)
            Facts(CloudCopy.facts(step.names))
            Beside(first, CloudCopy.CONTINUE to { g.newCode() }, CloudCopy.NOT_NOW to { g.back() })
        }
        is Step.Busy -> Full("busy", { g.back() }, focus = step.button) { first ->
            Spinner(44.dp); Head(step.text, Modifier.padding(top = 18.dp))
            step.sub?.let { Say(it, muted = true) }
            Stack(first, step.button to { g.stop() }, primary = false)
        }
        is Step.Code -> Full("code", { g.back() }, wide = true) { first -> KeepScreenOnHere(); CodeScreen(step.code, first) { g.back() } }
        is Step.Trouble -> Full("trouble", { g.back() }, focus = step) { first ->
            StepLine(line); Head(step.title); Say(step.body, muted = true)
            val again = step.again
            if (again != null) Stack(first, again to step.go, CloudCopy.NOT_NOW to { g.back() }) else Stack(first, CloudCopy.CLOSE to { g.back() })
        }
        is Step.Found -> Full("found", { g.back() }) { first ->
            StepLine(line); Head(CloudCopy.found(step.names)); Mail(step.email); Say(CloudCopy.FOUND_BODY)
            Stack(first, CloudCopy.YES_USE to { g.useThem() }, CloudCopy.OTHER_ACCOUNT to { g.newCode() })
        }
        is Step.Nothing -> Full("nothing", { g.back() }) { first ->
            StepLine(line); Head(CloudCopy.EMPTY); Mail(step.email); Say(CloudCopy.EMPTY_BODY, muted = true)
            Stack(first, CloudCopy.OTHER_ACCOUNT to { g.newCode() }, CloudCopy.TYPE_NAME to { g.typeName() })
        }
        is Step.Who -> Full("who", { g.back() }, focus = step) { first ->
            StepLine(line); Head(CloudCopy.who(step.name)); Say(CloudCopy.whoBody(step.name, step.there, step.favorites), muted = true)
            val all = step.options.map { o -> CloudCopy.isThem(step.name, o.name) to { g.isWho(o.id) } } + (CloudCopy.someoneElse(step.name) to { g.isWho(null) })
            if (all.size <= 4) Stack(first, *all.toTypedArray()) else Flow(first, all.map { it.first to false }) { all[it].second() }
        }
        is Step.Whose -> Full("whose", { g.back() }) { first ->
            Head(CloudCopy.WHOSE); Mail(step.email); Say(if (step.told) CloudCopy.WHOSE_NONE else CloudCopy.WHOSE_BODY, muted = !step.told)
            Flow(first, step.people.map { p -> (if (p.id in step.picked) "\u2713 " else "") + p.name to (p.id in step.picked) }) { g.pick(step.people[it].id) }
            Beside(null, CloudCopy.CONTINUE to { g.picked() }, CloudCopy.NOT_NOW to { g.back() })
        }
        is Step.OtherHome -> Full("otherhome", { g.back() }) { first ->
            Head(CloudCopy.HOME); Say(CloudCopy.homeBody(step.names))
            Stack(first, CloudCopy.HOME_STAY_OFF to { g.back() }, CloudCopy.HOME_YES to { g.sameHousehold() })
        }
        Step.WasDeleted -> Full("wasdeleted", { g.back() }) { first ->
            Head(CloudCopy.WAS_DELETED); Say(CloudCopy.WAS_DELETED_BODY, muted = true)
            Stack(first, CloudCopy.START_NEW to { g.startNew() }, CloudCopy.NOT_NOW to { g.back() })
        }
        Step.Newer -> Full("newer", { g.back() }) { first ->
            StepLine(line); Head(CloudCopy.UPDATE); Say("Another TV has a newer version. " + CloudCopy.NOTHING_CONNECTED, muted = true)
            Stack(first, CloudCopy.CHECK_UPDATE to { g.back(); state.checkUpdates(force = true) }, CloudCopy.NOT_NOW to { g.back() })
        }
        is Step.MakePin -> Full("makepin", { g.back() }, focus = step.n to step.person.id) { first -> MakePinScreen(step, line, first, g::newPin, g::pinLater) }
        is Step.Locked -> Full("locked", { g.back() }) { first ->
            Head(CloudCopy.pinLocked(step.person.name)); Say(CloudCopy.PIN_LOCKED_BODY, muted = true)
            Stack(first, CloudCopy.MAKE_PIN to { g.newCode() }, CloudCopy.NOT_NOW to { g.back() })
        }
        is Step.Connected -> Full("connected", { g.back() }) { first ->
            Head(CloudCopy.CONNECTED); Mail(step.email); Say(CloudCopy.connected(step.names, step.made))
            // Only what this TV has just put there by itself can be taken out again; people who were there already were agreed to by name.
            if (step.made) Stack(first, CloudCopy.DONE to { g.done() }, CloudCopy.NOT_MINE to { g.notMine() }) else Stack(first, CloudCopy.DONE to { g.done() })
        }
        Step.AskOff -> Ask("askoff", CloudCopy.OFF_ASK, CloudCopy.OFF_BODY, CloudCopy.KEEP_ON, CloudCopy.OFF_YES, { g.back() }) { g.turnOff() }
        Step.AskDelete -> Ask("askdelete", CloudCopy.DELETE_ASK, CloudCopy.DELETE_BODY, CloudCopy.KEEP, CloudCopy.DELETE_YES, { g.back() }) { g.delete() }
        Step.Deleted -> Full("deleted", { g.back() }) { first ->
            Head(CloudCopy.DELETED); Say(CloudCopy.DELETED_BODY); Say(CloudCopy.DELETED_MORE, muted = true)
            Stack(first, CloudCopy.DONE to { g.done() })
        }
    }
}

// ---------------------------------------------------------------- what they're made of

@Composable
private fun Window(onBack: () -> Unit, content: @Composable BoxScope.() -> Unit) =
    Popup(onDismissRequest = onBack, properties = PopupProperties(focusable = true)) {
        BackHandler { onBack() }
        Box(Modifier.fillMaxSize().trapFocus(), content = content)
    }

/** Text no larger than [most] times normal, where the keys leave no room for more. */
@Composable
private fun Capped(most: Float, content: @Composable () -> Unit) { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, minOf(d.fontScale, most)), content = content) }

/** One screen: everything in one centred column of at most 720 dp, inside the safe area. [content] is given what the first button holds, which gets focus as the screen appears, or when [focus] changes. */
@Composable
private fun Full(name: String, onBack: () -> Unit, focus: Any? = Unit, wide: Boolean = false, content: @Composable ColumnScope.(FocusRequester) -> Unit) = Window(onBack) {
    Backdrop {
        androidx.compose.runtime.key(name) {
            Fit(name, focus, Modifier.padding(horizontal = 40.dp, vertical = 30.dp).fillMaxSize()) { first ->
                Column(Modifier.widthIn(max = if (wide) 816.dp else 720.dp).fillMaxWidth().probe("google:$name"), horizontalAlignment = if (wide) Alignment.Start else Alignment.CenterHorizontally) { content(first) }
            }
        }
    }
}

/** Over what's there, dimmed: a question with a safe answer, which has focus and is what Back means. */
@Composable
private fun Ask(name: String, title: String, body: String, no: String, yes: String, onNo: () -> Unit, onYes: () -> Unit) = Window(onNo) {
    val t = theme
    Box(Modifier.fillMaxSize().background(Color(0xCC000000))) {
        Fit(name, Unit, Modifier.padding(horizontal = 40.dp, vertical = 30.dp).fillMaxSize()) { first ->
            Panel(Modifier.width(620.dp).probe("google:$name"), color = t.overlayPanel.copy(alpha = 1f)) {
                Column(Modifier.padding(28.dp)) {
                    Words(title, TvType.rowTitle, t.titleWeight, t.text, 3, TextAlign.Start)
                    TvText(body, color = t.textMuted, maxLines = 12, modifier = Modifier.padding(top = 8.dp))
                    PillRow(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 20.dp)) {
                        PillButton(no, primary = true, onClick = onNo, modifier = Modifier.focusRequester(first).probeFocus("google:no"))
                        PillButton(yes, onClick = onYes, modifier = Modifier.probeFocus("google:yes"))
                    }
                }
            }
        }
    }
}

/**
 * The TV's text size as far as it fits. With large text a screen could run past the edge, and a remote can't scroll to words that nothing can be focused on; so the
 * text gets smaller by a tenth at a time until all of it is there, never below normal. Drawn, and focused, once it's right.
 */
@Composable
private fun Fit(name: String, focus: Any?, modifier: Modifier, content: @Composable (FocusRequester) -> Unit) {
    val d = LocalDensity.current
    var scale by remember(d.fontScale, name) { mutableFloatStateOf(d.fontScale) }
    var fits by remember(d.fontScale, name) { mutableStateOf(false) }
    // How high it is, and at which size that was: a height from before the last step says nothing.
    var seen by remember(name) { mutableStateOf(0f to 0) }
    val first = remember(name) { FocusRequester() }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val room = constraints.maxHeight
        LaunchedEffect(scale, seen, room) {
            val (at, height) = seen
            if (at != scale) return@LaunchedEffect
            if (height > room && scale > 1f) { fits = false; scale = maxOf(1f, scale - 0.1f) } else if (height > 0) fits = true
            if (UiProbe.on) UiProbe.values["google:fit"] = "$name ${"%.1f".format(java.util.Locale.US, scale)} $height of $room"
        }
        LaunchedEffect(fits, focus) { if (fits) { withFrameNanos { }; for (i in 1..10) { if (runCatching { first.requestFocus() }.getOrDefault(false)) break; delay(30) } } }
        CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) {
            Box(Modifier.wrapContentHeight(unbounded = true).layout { m, c -> val p = m.measure(c); if (seen != scale to p.height) seen = scale to p.height; layout(p.width, p.height) { p.place(0, 0) } }.alpha(if (fits) 1f else 0f), contentAlignment = Alignment.Center) { content(first) }
        }
    }
}

@Composable
private fun Words(text: String, size: TextUnit, weight: FontWeight, color: Color, lines: Int, align: TextAlign, modifier: Modifier = Modifier) =
    Text(text, modifier, color = color, fontSize = size, fontWeight = weight, fontFamily = theme.font, lineHeight = size * 1.28f, textAlign = align, maxLines = lines, overflow = TextOverflow.Ellipsis,
        style = androidx.compose.ui.text.TextStyle(lineBreak = androidx.compose.ui.text.style.LineBreak.Heading))
@Composable private fun Head(text: String, modifier: Modifier = Modifier) = Words(text, TvType.screenTitle, theme.titleWeight, theme.text, 4, TextAlign.Center, modifier.probe("google:head"))
@Composable private fun Say(text: String, muted: Boolean = false) = Words(text, TvType.body, theme.bodyWeight, if (muted) theme.textMuted else theme.text, 10, TextAlign.Center, Modifier.padding(top = 12.dp).widthIn(max = 660.dp))
@Composable private fun Mail(email: String?) { if (email != null) Words(email, TvType.body, theme.bodyWeight, theme.accent, 2, TextAlign.Center, Modifier.padding(top = 12.dp)) }
@Composable private fun StepLine(line: String?) { if (line != null) TvText(line, color = theme.textMuted, size = TvType.meta, modifier = Modifier.padding(bottom = 6.dp)) }

/** Choices under each other, so Down walks them. The first has focus. */
@Composable
private fun Stack(first: FocusRequester, vararg choices: Pair<String, () -> Unit>, primary: Boolean = true) =
    Column(Modifier.padding(top = 26.dp), verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        choices.forEachIndexed { i, (label, go) ->
            PillButton(label, primary = primary && i == 0, maxLines = 3, onClick = go, modifier = Modifier.widthIn(min = 320.dp).then(if (i == 0) Modifier.focusRequester(first) else Modifier).probe("google:btn$i").probeFocus("google:btn$i"))
        }
    }

@Composable
private fun Beside(first: FocusRequester?, vararg choices: Pair<String, () -> Unit>) =
    Row(Modifier.padding(top = 24.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        choices.forEachIndexed { i, (label, go) -> PillButton(label, primary = i == 0, onClick = go, modifier = Modifier.then(if (i == 0 && first != null) Modifier.focusRequester(first) else Modifier).probe("google:side$i").probeFocus("google:side$i")) }
    }

/** Many choices: beside each other, on as many lines as it takes. */
@Composable
private fun Flow(first: FocusRequester, choices: List<Pair<String, Boolean>>, onPick: (Int) -> Unit) =
    PillRow(Modifier.padding(top = 22.dp), horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally)) {
        choices.forEachIndexed { i, (label, on) -> PillButton(label, selected = on, maxLines = 2, onClick = { onPick(i) }, modifier = Modifier.then(if (i == 0) Modifier.focusRequester(first) else Modifier).probe("google:btn$i").probeFocus("google:btn$i")) }
    }

@Composable
private fun Facts(rows: List<Pair<String, String>>) {
    val t = theme
    Panel(Modifier.padding(top = 18.dp).widthIn(max = 640.dp).fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 24.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // The names of the parts move above their words when large text leaves no room beside them.
            val wide = LocalDensity.current.fontScale > 1.25f
            for ((what, text) in rows) if (wide) Column { TvText(what, color = t.accent); TvText(text, maxLines = 6) }
                else Row { TvText(what, color = t.accent, modifier = Modifier.width(136.dp)); TvText(text, maxLines = 6, modifier = Modifier.weight(1f)) }
        }
    }
}

/** The address and the code, exactly as Google sent them. The square holds the address only, so the code is still typed. */
@Composable
private fun CodeScreen(c: me.proctor.shieldplayer.cloud.GoogleSignIn.Code, first: FocusRequester, onCancel: () -> Unit) {
    val t = theme
    // In dp: large text on Android 14 grows big type less than small, so dividing by the scale made the code smaller than at normal size.
    val codeSp = with(LocalDensity.current) { codeSize(c.userCode).dp.toSp() }
    Words(CloudCopy.CONNECT, TvType.screenTitle, t.titleWeight, t.text, 2, TextAlign.Start)
    Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
        Column(Modifier.width(600.dp)) {
            TvText(CloudCopy.STEP_1, color = t.textMuted, maxLines = 2)
            Words(c.address.removePrefix("https://"), TvType.screenTitle, t.titleWeight, t.accent, 2, TextAlign.Start, Modifier.padding(top = 2.dp))
            TvText(CloudCopy.STEP_2, color = t.textMuted, maxLines = 2, modifier = Modifier.padding(top = 14.dp))
            // It's as large as the column takes at any text size: never a second line, never cut.
            Text(c.userCode, color = t.text, fontSize = codeSp, fontWeight = FontWeight.Bold, fontFamily = t.font, maxLines = 1, softWrap = false,
                modifier = Modifier.a11y("The code: " + c.userCode.toList().joinToString(" ")).probe("google:thecode"))
            TvText(CloudCopy.STEP_3, color = t.textMuted, maxLines = 3, modifier = Modifier.padding(top = 10.dp))
        }
        Column(Modifier.width(184.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            QrImage(c.address, Modifier.padding(top = 6.dp).size(148.dp).probe("google:qr"))
            Words(CloudCopy.QR, TvType.meta, t.bodyWeight, t.textMuted, 7, TextAlign.Center, Modifier.padding(top = 10.dp))
        }
    }
    Row(Modifier.padding(top = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        PillButton(CloudCopy.CANCEL, onClick = onCancel, modifier = Modifier.focusRequester(first).probe("google:cancel").probeFocus("google:cancel"))
        TvText(CloudCopy.WAITING, color = t.textMuted, maxLines = 2, modifier = Modifier.padding(start = 16.dp))
    }
}

/** Room for 15 of the widest letter (an em each) in the 600 dp column; no larger than the mockup's 64. */
internal fun codeSize(code: String): Float = minOf(64f, 590f / code.length.coerceAtLeast(1))

/** Four digits, never shown. A remote with number keys types them straight in. */
@Composable
private fun MakePinScreen(s: Step.MakePin, line: String?, first: FocusRequester, onPin: (String) -> Unit, onLater: () -> Unit) {
    val t = theme
    var pin by remember(s.person.id, s.n) { mutableStateOf("") }
    fun press(d: String) { if (pin.length < 4) { pin += d; if (pin.length == 4) onPin(pin) } }
    Column(Modifier.fillMaxWidth().onPreviewKeyEvent { e -> DIGITS[e.key]?.let { if (e.type == KeyEventType.KeyDown) press(it); true } ?: false }, horizontalAlignment = Alignment.CenterHorizontally) {
        StepLine(line)
        Head(CloudCopy.usesPin(s.person.name))
        Say(if (s.wrong) CloudCopy.PIN_DIFFERENT else if (s.again) CloudCopy.PIN_AGAIN else CloudCopy.PIN_BODY, muted = !s.wrong && !s.again)
        Row(Modifier.padding(top = 18.dp).probe("google:dots"), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(4) { i ->
                val shape = RoundedCornerShape(12.dp)
                Box(Modifier.size(52.dp, 60.dp).background(t.tile, shape).border(2.dp, if (i == pin.length) t.focusBorder else t.panelBorder, shape), contentAlignment = Alignment.Center) {
                    if (i < pin.length) Box(Modifier.size(16.dp).background(t.accent, RoundedCornerShape(8.dp)))
                }
            }
        }
        listOf("12345", "67890").forEachIndexed { r, keys ->
            Row(Modifier.padding(top = if (r == 0) 18.dp else 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                keys.forEach { k -> PillButton(k.toString(), onClick = { press(k.toString()) }, modifier = Modifier.width(64.dp).then(if (k == '1') Modifier.focusRequester(first) else Modifier).probeFocus("google:key$k")) }
            }
        }
        PillButton(CloudCopy.pinLater(s.person.name), maxLines = 2, onClick = onLater, modifier = Modifier.padding(top = 18.dp).probe("google:later").probeFocus("google:later"))
    }
}
private val DIGITS = mapOf(Key.Zero to "0", Key.One to "1", Key.Two to "2", Key.Three to "3", Key.Four to "4", Key.Five to "5", Key.Six to "6", Key.Seven to "7", Key.Eight to "8", Key.Nine to "9",
    Key.NumPad0 to "0", Key.NumPad1 to "1", Key.NumPad2 to "2", Key.NumPad3 to "3", Key.NumPad4 to "4", Key.NumPad5 to "5", Key.NumPad6 to "6", Key.NumPad7 to "7", Key.NumPad8 to "8", Key.NumPad9 to "9")
