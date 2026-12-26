package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import androidx.tv.material3.Text

/** Which keyboard the text fields use. Cats Eye's own unless the viewer picked the system one. */
object KeyboardMode {
    var system by mutableStateOf(false)
}

/** One per screen: which field the on-screen keyboard is typing into, if any. */
class KeyboardHost {
    var target by mutableStateOf<TvFieldState?>(null)
    var showPassword by mutableStateOf(false)
    /** Voice input for this screen (null when the device has no speech recognizer). */
    var voice: (() -> Unit)? by mutableStateOf(null)
    /** Remembered key position, so reopening lands where you left off. */
    var row = 2
    var col = 0

    fun open(f: TvFieldState) {
        target?.takeIf { it !== f }?.editing = false
        if (target !== f) showPassword = false // a password is never left showing for the next field
        target = f
    }

    private var pending: Pair<TvFieldState, () -> Unit>? = null

    /**
     * Closes the keyboard. Focus moves only after the keyboard has left the screen (its focus trap would cancel
     * a move made while it's still there): back to the field, then [then] (for example "Next" or "Done").
     */
    fun close(then: () -> Unit = {}) {
        val f = target ?: return
        pending = f to { runCatching { f.shell.requestFocus() }; then() }
        target = null
        showPassword = false // hidden again as soon as the keyboard goes
        f.editing = false
    }

    /** Called by the field once the keyboard is gone. */
    fun runPending(f: TvFieldState) {
        val p = pending ?: return
        if (p.first !== f) return
        pending = null
        p.second()
    }
}

private enum class Shift { OFF, ONCE, CAPS }

private sealed interface K {
    data class Ch(val c: String) : K
    data class Text(val s: String) : K
    data object ShiftKey : K
    data object Page : K
    data object Space : K
    data object Back : K
    data object Clear : K
    data object Reveal : K
    data object Action : K
    data object System : K
}

private val SHORTCUTS = listOf("http://", ".com", ".net", ":8080", ":", "/")
/** 1.17 (UX review #11): Search, names and pets get everyday punctuation instead of URL keys (same 6 slots). */
private val TEXT_SHORTCUTS = listOf("'", "&", "!", "?", ",", "-")
private fun shortcutsFor(url: Boolean) = if (url) SHORTCUTS else TEXT_SHORTCUTS
private val ROW_DIGITS = "1234567890".map { it.toString() }
private val LETTERS = listOf("qwertyuiop", "asdfghjkl@", "zxcvbnm.-")
private val SYMBOLS = listOf("!#$%&*+=?^", "()[]{}<>'\"", "~`|\\;,._:")

/**
 * Cats Eye's own keyboard: a D-pad grid that never calls up the system keyboard. Big keys, readable from the couch,
 * focus trapped inside until Done, Next or Back. A hardware keyboard or remote digits type straight in too.
 */
@Composable
fun TvKeyboard(host: KeyboardHost, modifier: Modifier = Modifier) {
    val f = host.target ?: return
    val t = theme
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // The keyboard's own copy of the text, so fast typing (hardware keys) never reads a stale value.
    var buf by remember(f) { mutableStateOf(f.text()) }
    fun set(v: String) { buf = v; f.onText(v) }
    var shift by remember { mutableStateOf(Shift.OFF) }
    var symbols by remember { mutableStateOf(false) }
    val requesters = remember { List(6) { List(10) { FocusRequester() } } }
    var focusRow by remember { mutableIntStateOf(host.row) }
    var focusCol by remember { mutableIntStateOf(host.col) }

    BackHandler { host.close() }
    LaunchedEffect(f) {
        val r = host.row.coerceIn(0, 5)
        // Coming from the bottom row (Next or Done on the last field), land on Next/Done again, never on Show:
        // the password field has one more key in that row, so the same column would be the Show key.
        val c = if (r == 5) rowSize(5, f.password) - 1 else host.col.coerceIn(0, rowSize(r, f.password) - 1)
        runCatching { requesters[r][c].requestFocus() }
            .onFailure { runCatching { requesters[2][0].requestFocus() } }
    }

    fun type(s: String) {
        if (buf.length + s.length > f.maxLength) return
        set(buf + s)
        if (shift == Shift.ONCE) shift = Shift.OFF
    }

    fun press(k: K) {
        me.proctor.shieldplayer.SearchPerf.key()
        when (k) {
            is K.Ch -> type(if (shift != Shift.OFF) k.c.uppercase() else k.c)
            is K.Text -> type(k.s)
            K.ShiftKey -> shift = when (shift) { Shift.OFF -> Shift.ONCE; Shift.ONCE -> Shift.CAPS; Shift.CAPS -> Shift.OFF }
            K.Page -> symbols = !symbols
            K.Space -> type(" ")
            K.Back -> set(buf.dropLast(1))
            K.Clear -> set("")
            K.Reveal -> host.showPassword = !host.showPassword
            K.Action -> host.close(f.onAction)
            K.System -> {
                // Hand over to the system keyboard for this field (and remember the choice).
                // Switch modes and drop this keyboard in one step. The field stays in editing state, so its
                // effect re-runs with the system keyboard once this panel (and its focus trap) is gone.
                me.proctor.shieldplayer.Prefs.setSystemKeyboard(ctx, true)
                KeyboardMode.system = true
                host.target = null
            }
        }
    }

    // Row 0 shortcuts, row 1 digits, rows 2-4 letters or symbols, row 5 actions.
    fun keysFor(r: Int): List<Pair<K, Float>> = when (r) {
        0 -> shortcutsFor(f.urlKeys).map { K.Text(it) to 1f }
        1 -> ROW_DIGITS.map { K.Ch(it) to 1f }
        2, 3 -> (if (symbols) SYMBOLS else LETTERS)[r - 2].map { K.Ch(it.toString()) to 1f }
        4 -> if (symbols) SYMBOLS[2].map { K.Ch(it.toString()) to 1f } + listOf(K.Ch("@") to 1f)
             else listOf(K.ShiftKey to 1f) + LETTERS[2].map { K.Ch(it.toString()) to 1f }
        else -> buildList {
            add(K.Page to 1.4f); add(K.Ch("_") to 0.8f); add(K.Space to 2.6f); add(K.Back to 1.2f); add(K.Clear to 1.2f)
            if (f.password) add(K.Reveal to 1.2f)
            add(K.Action to 1.6f)
        }
    }

    val pressRef = androidx.compose.runtime.rememberUpdatedState(::press)
    val stablePress: (K) -> Unit = remember { { k: K -> pressRef.value(k) } }

    // A dim scrim keeps the page behind readable as context without competing with the keys.
    Box(modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(
        0f to Color.Black.copy(alpha = 0.15f), 0.35f to Color.Black.copy(alpha = 0.7f), 1f to Color.Black.copy(alpha = 0.85f))),
        contentAlignment = Alignment.BottomCenter) {
        Panel(
            Modifier
                .padding(bottom = 18.dp)
                .width(880.dp)
                .trapFocus()
                .onPreviewKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (ev.key) {
                        Key.Backspace -> { press(K.Back); true }
                        // Enter on a real keyboard means Next or Done (a remote's OK button still presses the focused key).
                        Key.Enter, Key.NumPadEnter -> if (ev.nativeKeyEvent.device?.keyboardType == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC) { press(K.Action); true } else false
                        Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight,
                        Key.DirectionCenter, Key.Back, Key.Escape, Key.Tab -> false
                        else -> {
                            // Hardware keyboards and the remote's digit keys type directly.
                            val ch = ev.nativeKeyEvent.unicodeChar
                            if (ch >= 32) { me.proctor.shieldplayer.SearchPerf.key(); type(String(Character.toChars(ch))); true } else false
                        }
                    }
                },
            color = t.backgroundSolid.copy(alpha = 0.97f),
        ) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                // Only this header reads the text, so a key press redraws the header, not the 60 keys.
                KbHeader(f.label, buf, f.password && !host.showPassword, f.hint, host.voice, onSystem = { pressRef.value(K.System) })
                KeyGrid(
                    shift = shift, symbols = symbols, password = f.password, reveal = host.showPassword,
                    actionLabel = when (f.action) { ImeAction.Next -> "Next"; ImeAction.Search -> "Search"; else -> "Done" },
                    requesters = requesters, onPress = stablePress,
                    onFocus = { r, c -> host.row = r; host.col = c }, url = f.urlKeys,
                )
            }
        }
    }
}

@Composable
private fun KbHeader(label: String, text: String, masked: Boolean, hint: String?, voice: (() -> Unit)?, onSystem: () -> Unit) {
    val t = theme
    LaunchedEffect(text) { androidx.compose.runtime.withFrameNanos { }; me.proctor.shieldplayer.SearchPerf.echoed() }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        TvText(label, color = t.accent, weight = t.titleWeight, size = TvType.small, modifier = Modifier.width(150.dp))
        val shown = if (masked) "\u2022".repeat(text.length) else text
        TitleText(if (shown.isEmpty()) "\u2009|" else "$shown|", size = 26.sp)
        hint?.let { TvText("   $it", color = t.textMuted, size = TvType.small) }
        androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
        if (voice != null) {
            KeyCell("\uD83C\uDF99 Voice", small = true, modifier = Modifier.width(130.dp).height(MIN_TARGET_DP.dp), onClick = voice)
            androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
        }
        KeyCell("Use system keyboard", small = true, modifier = Modifier.width(290.dp).height(MIN_TARGET_DP.dp), onClick = onSystem)
    }
}

/** The keys. Takes only plain values, so it skips recomposition while you type (only shift/page changes redraw it). */
@Composable
private fun KeyGrid(
    shift: Shift, symbols: Boolean, password: Boolean, reveal: Boolean, actionLabel: String,
    requesters: List<List<FocusRequester>>, onPress: (K) -> Unit, onFocus: (Int, Int) -> Unit, url: Boolean = true,
) {
    for (r in 0..5) {
        val keys = keyRow(r, symbols, password, url)
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
            keys.forEachIndexed { c, (k, w) ->
                key(r, c) {
                    val label = when (k) {
                        is K.Ch -> if (shift != Shift.OFF) k.c.uppercase() else k.c
                        is K.Text -> k.s
                        K.ShiftKey -> if (shift == Shift.CAPS) "\u21EA" else "\u21E7"
                        K.Page -> if (symbols) "abc" else "#+="
                        K.Space -> "space"
                        K.Back -> "\u232B"
                        K.Clear -> "Clear"
                        K.Reveal -> if (reveal) "Hide" else "Show"
                        K.Action -> actionLabel
                        K.System -> ""
                    }
                    KeyCell(
                        label,
                        primary = k == K.Action,
                        selected = (k == K.ShiftKey && shift != Shift.OFF) || (k == K.Page && symbols) || (k == K.Reveal && reveal),
                        modifier = Modifier.weight(w).height(46.dp).focusRequester(requesters[r][c])
                            .onFocusChanged { if (it.isFocused) onFocus(r, c) },
                    ) { onPress(k) }
                }
            }
        }
    }
}

private fun keyRow(r: Int, symbols: Boolean, password: Boolean, url: Boolean = true): List<Pair<K, Float>> = when (r) {
    0 -> shortcutsFor(url).map { K.Text(it) to 1f }
    1 -> ROW_DIGITS.map { K.Ch(it) to 1f }
    2, 3 -> (if (symbols) SYMBOLS else LETTERS)[r - 2].map { K.Ch(it.toString()) to 1f }
    4 -> if (symbols) SYMBOLS[2].map { K.Ch(it.toString()) to 1f } + listOf(K.Ch("@") to 1f)
         else listOf(K.ShiftKey to 1f) + LETTERS[2].map { K.Ch(it.toString()) to 1f }
    else -> buildList {
        add(K.Page to 1.4f); add(K.Ch("_") to 0.8f); add(K.Space to 2.6f); add(K.Back to 1.2f); add(K.Clear to 1.2f)
        if (password) add(K.Reveal to 1.2f)
        add(K.Action to 1.6f)
    }
}

private fun rowSize(r: Int, password: Boolean) = when (r) {
    0 -> SHORTCUTS.size
    5 -> if (password) 7 else 6
    else -> 10
}

@Composable
internal fun KeyCell(
    label: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    selected: Boolean = false,
    small: Boolean = false,
    onClick: () -> Unit,
) {
    val t = theme
    val shape = RoundedCornerShape(12.dp)
    Surface(
        onClick = onClick,
        // a11yTarget: a key smaller than 48 dp got a bigger focusable box than its label (release check a11y).
        modifier = modifier.a11yTarget(when (label.trim()) { "" , " " -> "Space"; "space" -> "Space"; else -> if (label.length == 1) "Key $label" else label }),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (primary) t.accent else if (selected) t.tileFocused else t.tile,
            contentColor = if (primary) t.onAccent else t.text,
            focusedContainerColor = t.text,
            focusedContentColor = t.backgroundSolid,
            pressedContainerColor = t.accent,
            pressedContentColor = t.onAccent,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
        border = ClickableSurfaceDefaults.border(
            border = androidx.tv.material3.Border(BorderStroke(if (selected) 2.dp else 1.dp, if (selected) t.accent else t.panelBorder), shape = shape),
            focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape),
        ),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow(t.glow, 8.dp)),
    ) {
        Text(
            label,
            fontSize = if (small) TvType.small else 22.sp,
            fontFamily = t.font,
            fontWeight = t.titleWeight,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 6.dp),
        )
    }
}
