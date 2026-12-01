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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
    fun run(label: String, op: String, vararg f: Pair<String, Any?>) {
        scope.launch {
            val err = withContext(Dispatchers.IO) { state.sync.household(pin.ifBlank { null }, op, *f) }
            state.showToast(err ?: label); tick++
        }
    }

    SectionTitle("Streams on this TV", Modifier.padding(start = Dims.gutter, top = 28.dp))
    Column(Modifier.padding(start = Dims.gutter, end = Dims.gutter).probe("streams_section")) {
        val v = view
        if (v == null) {
            // Living room 1.17 #7: the reason, in words that agree with "Synced ... ago" above it.
            val syncOk = state.sync.status.value.ok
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
    }
}

/** The household's logins behind the admin PIN: rename, remove, move up in the household order, add. Labels only. */
@Composable
private fun HouseholdLogins(state: AppState, keyboard: KeyboardHost, v: SyncClient.Streams, run: (String, String, Array<out Pair<String, Any?>>) -> Unit) {
    val t = theme
    fun go(label: String, op: String, vararg f: Pair<String, Any?>) = run(label, op, f)
    TvText("Household logins, in order (the order is the fallback for a TV with no preference):", color = t.textMuted, modifier = Modifier.padding(top = 16.dp))
    var rename by remember { mutableStateOf("") }
    val renameField = remember { TvFieldState() }
    v.logins.forEachIndexed { i, l ->
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
            TvText("${i + 1}. ${l.label}" + (l.host?.let { "  ($it)" } ?: ""), modifier = Modifier.width(380.dp))
            if (i > 0) PillButton("Move up", onClick = {
                val ids = v.logins.map { it.id }.toMutableList().apply { add(i - 1, removeAt(i)) }
                go("Order saved", "order", "ids" to ids)
            })
            PillButton("Rename to typed name", onClick = { if (rename.isBlank()) state.showToast("Type the new name first") else go("Renamed", "rename", "id" to l.id, "label" to rename.trim()) })
            PillButton("Remove", onClick = { go("Removed ${l.label}", "remove", "id" to l.id) })
        }
    }
    Box(Modifier.width(360.dp).padding(top = 8.dp)) { TvTextField(rename, { rename = it.take(40) }, "New name (like Main or Mom's service)", fieldState = renameField, keyboard = keyboard, label = "Login name") }
    // Add a login: typed here (or on the setup page). The password is never shown again after saving.
    var label by remember { mutableStateOf("") }; var server by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }; var pw by remember { mutableStateOf("") }
    val f1 = remember { TvFieldState() }; val f2 = remember { TvFieldState() }; val f3 = remember { TvFieldState() }; val f4 = remember { TvFieldState() }
    TvText("Add a login (another paid stream or provider):", color = t.textMuted, modifier = Modifier.padding(top = 14.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
        Box(Modifier.width(170.dp)) { TvTextField(label, { label = it.take(40) }, "Name", fieldState = f1, keyboard = keyboard, label = "Login name") }
        Box(Modifier.width(220.dp)) { TvTextField(server, { server = it.take(300) }, "Server address", fieldState = f2, keyboard = keyboard, label = "Server") }
        Box(Modifier.width(170.dp)) { TvTextField(user, { user = it.take(200) }, "Username", fieldState = f3, keyboard = keyboard, label = "Username") }
        Box(Modifier.width(170.dp)) { TvTextField(pw, { pw = it.take(300) }, "Password", fieldState = f4, password = true, keyboard = keyboard, label = "Password") }
        PillButton("Add", onClick = {
            if (server.isBlank() || user.isBlank()) state.showToast("Type the server and username")
            else { go("Login added for the household", "add", "label" to label.trim(), "server" to server.trim(), "username" to user.trim(), "password" to pw); pw = "" }
        })
    }
}
