package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.sync.SyncClient
import me.proctor.shieldplayer.sync.SyncManager

/** Words for "every login is in use" that hold for any pool size (one login, two, or more). */
object StreamWords {
    fun allInUse(n: Int): String = when {
        n <= 1 -> "The stream is in use."
        n == 2 -> "Both streams are in use."
        else -> "All $n streams are in use."
    }

    /** "Den TV is using KTV viewer2", or "This TV is using ..." for its own. Labels only. */
    fun use(u: SyncClient.StreamUse): String = (if (u.thisTv) "This TV" else u.device) + " is using " + u.login

    /** The moved screen polls the hub this often while "Try again" waits for a free login. */
    const val RETRY_MS = 30_000L
}

/**
 * 1.17: full screen, shown the moment a priority TV took this TV's login. Playback has already stopped through
 * StreamGate. Size and look targets: docs/design/spec.md "Stream moved". "Try again" has focus; while [waiting] it
 * checks the hub every 30 s and resumes where it left off.
 */
@Composable
fun StreamMovedScreen(by: String, logins: Int, waiting: Boolean, onTryAgain: () -> Unit, onOk: () -> Unit) {
    val t = theme
    val again = remember { FocusRequester() }
    BackHandler { onOk() }
    LaunchedEffect(Unit) { runCatching { again.requestFocus() } }
    Box(Modifier.fillMaxSize().background(t.backgroundSolid).probe("moved_screen"), contentAlignment = Alignment.Center) {
        Column(Modifier.width(720.dp).trapFocus().probe("moved_panel")) {
            Box(Modifier.probe("moved_title")) { TitleText("Your stream moved to $by.", size = TvType.screenTitle) }
            Box(Modifier.padding(top = 12.dp).probe("moved_body")) { TvText(StreamWords.allInUse(logins), color = t.textMuted, size = TvType.body) }
            if (waiting) TvText("Waiting for one to free up. Checking every 30 seconds; it starts again where you left off.",
                color = t.textMuted, size = TvType.small, maxLines = 2, modifier = Modifier.padding(top = 8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 28.dp)) {
                PillButton(if (waiting) "Waiting…" else "Try again", primary = true, onClick = onTryAgain,
                    modifier = Modifier.focusRequester(again).probe("moved_try").probeFocus("moved_try"))
                PillButton("OK", onClick = onOk, modifier = Modifier.probe("moved_ok"))
            }
        }
    }
}

/**
 * Settings > Hub and sync > Streams on this TV (1.17): the preferred login (labels and hosts only), the
 * priority switch (household admin PIN, checked by the hub), who's on which login now, and the household's logins
 * and order behind the same PIN. With no hub: this TV's own logins and the preferred one, and no priority.
 */
@Composable
fun StreamsSection(state: AppState, keyboard: KeyboardHost) {
    val t = theme
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var view by remember { mutableStateOf<SyncClient.Streams?>(null) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(tick, state.sync.mode) { view = withContext(Dispatchers.IO) { state.sync.streams() }; loaded = true }
    val hub = state.sync.mode == SyncManager.Mode.CLIENT
    var pin by remember { mutableStateOf("") }
    val pinField = remember { TvFieldState() }
    // 1.38: after Make PIN its row goes away; focus waits on this TV's name, then lands on the PIN entry.
    val nameField = remember { TvFieldState() }
    var justMade by remember { mutableStateOf(false) }
    LaunchedEffect(view) {
        if (justMade && view?.pinSet == true) { justMade = false; androidx.compose.runtime.withFrameNanos { }; runCatching { pinField.shell.requestFocus() } }
    }
    fun run(label: String, op: String, vararg f: Pair<String, Any?>) {
        scope.launch {
            val err = withContext(Dispatchers.IO) { state.sync.household(pin.ifBlank { null }, op, *f) }
            state.showToast(err ?: label); tick++
        }
    }

    if (state.joinWaiting) PillButton("Pick a profile to finish joining", primary = true, onClick = { state.reopenJoin() },
        modifier = Modifier.padding(start = Dims.gutter, top = 20.dp))
    SectionTitle("Streams on this TV", Modifier.padding(start = Dims.gutter, top = 28.dp))
    Column(Modifier.padding(start = Dims.gutter, end = Dims.gutter).probe("streams_section")) {
        val v = view
        // 1.38 review M2: on a built-in hub a PIN would guard nothing yet (no PIN-gated route there, and a hub move
        // wouldn't carry it), so the TV doesn't offer one and says why. 1.39 kept it that way (D2 stays Pi-hub only).
        if (state.sync.mode == SyncManager.Mode.SELF) TvText(BUILT_IN_PIN_NOTE, color = t.textMuted, size = TvType.small, maxLines = 3,
            modifier = Modifier.padding(top = 6.dp).probe("hub_tv_pin_note"))
        if (v == null) {
            // Living room 1.17 #7: the reason, in words that agree with "Synced ... ago" above it.
            val syncOk = state.sync.status.collectAsState().value.ok
            TvText(if (!loaded) "Checking the hub…" else SyncManager.StreamsText.of(state.sync.streamsProblem, syncOk),
                color = t.textMuted, maxLines = 2, modifier = Modifier.padding(top = 6.dp))
            return@Column
        }
        TvText("This TV prefers:", color = t.textMuted, modifier = Modifier.padding(top = 6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
            PillButton(if (v.homeLogin == null) "✓ No preference" else "No preference", selected = v.homeLogin == null,
                onClick = { scope.launch { withContext(Dispatchers.IO) { state.sync.setHomeLogin(null) }; tick++ } })
            v.logins.forEach { l ->
                val on = v.homeLogin == l.id
                PillButton((if (on) "✓ " else "") + l.label + (l.host?.let { "  ($it)" } ?: ""), selected = on,
                    onClick = { scope.launch { val ok = withContext(Dispatchers.IO) { state.sync.setHomeLogin(l.id) }; state.showToast(if (ok) "This TV prefers ${l.label}" else me.proctor.shieldplayer.sync.HubWords.DOWN); tick++ } })
            }
        }
        if (v.logins.isEmpty()) TvText(if (hub) "The household has no logins yet." else "This TV has one login. Add more on the setup page.", color = t.textMuted, size = TvType.small, modifier = Modifier.padding(top = 6.dp))
        if (!hub) {
            TvText("No hub: this TV uses its own logins, so there's nothing to give priority over.", color = t.textMuted, size = TvType.small, maxLines = 2, modifier = Modifier.padding(top = 8.dp))
            return@Column
        }
        TvText(if (v.uses.isEmpty()) "Now: no streams in use." else "Now: " + v.uses.joinToString(" · ") { StreamWords.use(it) },
            maxLines = 2, modifier = Modifier.padding(top = 12.dp).probe("streams_now"))
        TvText("Priority TV: ${if (v.priority) "on" else "off"}. A priority TV takes a stream when every login is in use; it never bumps another priority TV.",
            color = t.textMuted, maxLines = 2, modifier = Modifier.padding(top = 12.dp))
        TvText(when {
            v.pinLocked -> "Too many wrong PINs: changes here are locked for an hour."
            v.pinSet -> "Changing priority or the household's logins needs the household admin PIN."
            // 1.38: the setup TV is about to be offered Make PIN just below; don't tell it only a computer can.
            v.setupUntil != null -> "No household admin PIN yet. This TV joined with the setup code, so it can make one below."
            else -> "No household admin PIN yet. The admin sets it on a computer (catseye settings admin-pin); a TV only enters it."
        }, color = t.textMuted, size = TvType.small, maxLines = 2, modifier = Modifier.padding(top = 4.dp))
        // A TV only ENTERS the PIN (release lead, 1.17): creating or changing it is the admin's, from the CLI.
        if (v.pinSet) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
            Box(Modifier.width(300.dp)) {
                TvTextField(pin, { s -> pin = s.filter { it.isDigit() }.take(8) }, "Household admin PIN",
                    fieldState = pinField, password = true, keyboard = keyboard, label = "Household admin PIN")
            }
            PillButton(if (v.priority) "Priority TV: On" else "Priority TV: Off", selected = v.priority,
                onClick = { run(if (v.priority) "This TV isn't priority now" else "This TV is the priority TV", "priority", "on" to !v.priority) })
        }
        if (v.pinSet) HouseholdLogins(state, keyboard, v, ::run)
        if (v.pinSet) AddATv(state, pin)
        // The Make PIN row leaves with its focused button: focus steps to this TV's name (always here) first, then
        // to the PIN entry once it's shown, so it never falls to the Settings menu (1.38 emulator smoke).
        if (!v.pinSet && v.setupUntil != null) MakePin(state, keyboard, v.setupUntil) { made -> if (made) { runCatching { nameField.shell.requestFocus() }; justMade = true }; tick++ }
        ThisTvName(state, keyboard, nameField)
    }
}

/** What the built-in hub's own TV says about the household PIN (1.38 review M2): nothing here claims protection. */
const val BUILT_IN_PIN_NOTE = "This TV's built-in hub has no household PIN, so any TV paired with it can add or change the household's logins. A household PIN needs a Raspberry Pi or computer hub. There, the PIN is needed to change the logins, add a TV, or pick the main TV."

/** 1.38: the TV that typed the hub's setup code makes the household PIN (once, within the hour, while none exists). */
@Composable
private fun MakePin(state: AppState, keyboard: KeyboardHost, until: Long, done: (made: Boolean) -> Unit) {
    val t = theme
    val scope = rememberCoroutineScope()
    var a by remember { mutableStateOf("") }; var b by remember { mutableStateOf("") }
    val fa = remember { TvFieldState() }; val fb = remember { TvFieldState() }
    val mins = ((until - System.currentTimeMillis()) / 60_000).coerceAtLeast(0)
    TvText("Make the household PIN ($mins min left)", modifier = Modifier.padding(top = 16.dp))
    TvText("4 to 8 digits. The PIN is a household key, not a kids lock: anyone who knows it can add a TV, change the logins and make their TV the main TV.",
        color = t.textMuted, size = TvType.small, maxLines = 3, modifier = Modifier.padding(top = 4.dp))
    // Field widths fit the button beside them on 960 x 540 dp (at 240 each, "Make PIN" was cut to "Ma...": 1.38 smoke).
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
        Box(Modifier.width(200.dp)) { TvTextField(a, { s -> a = s.filter { it.isDigit() }.take(8) }, "New PIN", fieldState = fa, password = true, keyboard = keyboard, label = "New PIN, 4 to 8 digits") }
        Box(Modifier.width(200.dp)) { TvTextField(b, { s -> b = s.filter { it.isDigit() }.take(8) }, "Type it again", fieldState = fb, password = true, keyboard = keyboard, label = "Confirm PIN") }
        PillButton("Make PIN", primary = true, onClick = {
            when {
                a.length < 4 -> state.showToast("The PIN is 4 to 8 digits.")
                a != b -> state.showToast("The two PINs don't match.")
                else -> scope.launch {
                    val err = withContext(Dispatchers.IO) { state.sync.createPin(a) }
                    a = ""; b = ""
                    state.showToast(err ?: "Household PIN made."); done(err == null)
                }
            }
        })
    }
}

/** 1.38 Add a TV: behind the PIN typed above, a one-time code the new TV types on its sign-in screen. */
@Composable
private fun AddATv(state: AppState, pin: String) {
    val t = theme
    val scope = rememberCoroutineScope()
    var shown by remember { mutableStateOf<SyncClient.TvCode?>(null) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 16.dp)) {
        PillButton("Add a TV", onClick = {
            if (pin.isBlank()) state.showToast("Type the household PIN first")
            else scope.launch {
                val (code, err) = withContext(Dispatchers.IO) { state.sync.tvCode(pin) }
                shown = code; err?.let { state.showToast(it) }
            }
        })
        TvText("Shows a code for one new TV (10 minutes).", color = t.textMuted, size = TvType.small)
    }
    shown?.let { c ->
        TvText("On the new TV: Use my home hub, then type ${c.code.take(4)} ${c.code.drop(4)}", modifier = Modifier.padding(top = 8.dp))
        c.fingerprint?.let { TvText("Hub fingerprint: $it", color = t.textMuted, size = TvType.small, modifier = Modifier.padding(top = 4.dp)) }
    }
}

/** 1.38: this TV's name on the hub (so status and invites can tell TVs apart). */
@Composable
private fun ThisTvName(state: AppState, keyboard: KeyboardHost, f: TvFieldState) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(state.sync.deviceName) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 16.dp)) {
        Box(Modifier.width(320.dp)) { TvTextField(name, { name = it.take(40) }, "This TV's name", fieldState = f, keyboard = keyboard, label = "This TV's name") }
        PillButton("Save name", onClick = { scope.launch { val err = withContext(Dispatchers.IO) { state.sync.renameSelf(name) }; state.showToast(err ?: "Saved.") } })
    }
}

/** The household's logins behind the admin PIN: rename, remove, move up in the household order, add. Labels only. */
@Composable
private fun HouseholdLogins(state: AppState, keyboard: KeyboardHost, v: SyncClient.Streams, run: (String, String, Array<out Pair<String, Any?>>) -> Unit) {
    val t = theme
    fun go(label: String, op: String, vararg f: Pair<String, Any?>) = run(label, op, f)
    TvText("Household logins, in order (the order is the fallback for a TV with no preference):", color = t.textMuted, maxLines = 2, modifier = Modifier.padding(top = 16.dp))
    var rename by remember { mutableStateOf("") }
    val renameField = remember { TvFieldState() }
    // 1.39 (1.38 leftover): at 960 dp the label beside three buttons cut "Rename to typed name" to "Rename to typ…".
    // The label now has its own line and the buttons sit under it, inside the options pane.
    v.logins.forEachIndexed { i, l ->
        TvText("${i + 1}. ${l.label}" + (l.host?.let { "  ($it)" } ?: ""), maxLines = 1, modifier = Modifier.padding(top = 10.dp).fillMaxWidth().probe("hl_label$i"))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp).probe("hl_row$i")) {
            if (i > 0) PillButton("Move up", onClick = {
                val ids = v.logins.map { it.id }.toMutableList().apply { add(i - 1, removeAt(i)) }
                go("Order saved", "order", "ids" to ids)
            })
            PillButton("Rename to typed name", onClick = { if (rename.isBlank()) state.showToast("Type the new name first") else go("Renamed", "rename", "id" to l.id, "label" to rename.trim()) })
            PillButton("Remove", onClick = { go("Removed ${l.label}", "remove", "id" to l.id) })
        }
    }
    Box(Modifier.widthIn(max = 420.dp).fillMaxWidth().padding(top = 8.dp)) { TvTextField(rename, { rename = it.take(40) }, "New name, like Main", fieldState = renameField, keyboard = keyboard, label = "Login name") }
    // Add a login: typed here (or on the setup page). The password is never shown again after saving.
    var label by remember { mutableStateOf("") }; var server by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }; var pw by remember { mutableStateOf("") }
    val f1 = remember { TvFieldState() }; val f2 = remember { TvFieldState() }; val f3 = remember { TvFieldState() }; val f4 = remember { TvFieldState() }
    TvText("Add a login (another paid stream or provider):", color = t.textMuted, modifier = Modifier.padding(top = 14.dp))
    // Two rows that share the pane's width (one row of four fixed fields and Add ran past the right edge at 960 dp).
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp).fillMaxWidth().probe("hl_add1")) {
        Box(Modifier.weight(1f)) { TvTextField(label, { label = it.take(40) }, "Name", fieldState = f1, keyboard = keyboard, label = "Login name") }
        Box(Modifier.weight(1.5f)) { TvTextField(server, { server = it.take(300) }, "Server address", fieldState = f2, keyboard = keyboard, label = "Server") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp).fillMaxWidth().probe("hl_add2")) {
        Box(Modifier.weight(1f)) { TvTextField(user, { user = it.take(200) }, "Username", fieldState = f3, keyboard = keyboard, label = "Username") }
        Box(Modifier.weight(1f)) { TvTextField(pw, { pw = it.take(300) }, "Password", fieldState = f4, password = true, keyboard = keyboard, label = "Password") }
        PillButton("Add", modifier = Modifier.probe("hl_addbtn"), onClick = {
            if (server.isBlank() || user.isBlank()) state.showToast("Type the server and username")
            else { go("Login added for the household", "add", "label" to label.trim(), "server" to server.trim(), "username" to user.trim(), "password" to pw); pw = "" }
        })
    }
}
