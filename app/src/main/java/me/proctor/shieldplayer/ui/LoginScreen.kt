package me.proctor.shieldplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.BuildConfig
import me.proctor.shieldplayer.Prefs
import me.proctor.shieldplayer.ErrorKind
import androidx.compose.ui.platform.LocalContext

@Composable
fun LoginScreen(state: AppState) {
    var useHub by remember { mutableStateOf(false) }
    val t = theme
    val ctx = LocalContext.current
    val kb = LocalSoftwareKeyboardController.current
    // F11 (1.39): after a failed sign-in the fields come back as they were typed, so Try again retries the same details.
    // Second opinion Q2-1: only this TV's own login is ever shown here, never one leased from the household's pool.
    val saved = remember { Prefs.loadForForm(ctx) ?: state.lastTyped }
    val fromPhone = state.phoneFill
    var server by rememberSaveable { mutableStateOfString(fromPhone?.server ?: saved?.server ?: "") }
    var user by rememberSaveable { mutableStateOfString(fromPhone?.username ?: saved?.username ?: "") }
    // The password is never put in saved instance state (a Bundle the system may write out): plain remember.
    var pass by remember { mutableStateOfString(fromPhone?.password ?: saved?.password ?: "") }
    val keyboard = remember { KeyboardHost() }
    // After a phone sign-in fails, show what the phone sent (the saved field state would otherwise win).
    LaunchedEffect(fromPhone) { fromPhone?.let { server = it.server; user = it.username; pass = it.password } }
    val fServer = remember { TvFieldState() }
    val fUser = remember { TvFieldState() }
    val fPass = remember { TvFieldState() }
    val fButton = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { if (server.isEmpty()) fServer.shell.requestFocus() else fButton.requestFocus() }
    }

    fun submit() {
        kb?.hide()
        state.signIn(server, user, pass)
    }
    // 1.39: the guide sent this TV here; Back goes back to the guide's step before, keeping what was typed there.
    androidx.activity.compose.BackHandler(enabled = state.guide1.awaitingSignIn) { state.guideBackFromSignIn() }

    // Sign in with your phone: a one-time LAN server that runs only while this screen is showing.
    var phoneSession by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var phoneUrl by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var phoneShortUrl by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var phoneExpired by remember { androidx.compose.runtime.mutableStateOf(false) }
    var stoppedInBackground by remember { androidx.compose.runtime.mutableStateOf(false) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(phoneSession, phoneExpired) {
        if (phoneExpired) return@DisposableEffect onDispose { }
        val srv = me.proctor.shieldplayer.PhoneSignInServer(me.proctor.shieldplayer.PhoneLink()) { f ->
            state.signInFromPhone(me.proctor.shieldplayer.PhoneLink.Form(f["server"].orEmpty(), f["username"].orEmpty(), f["password"].orEmpty()))
        }
        phoneUrl = if (runCatching { srv.start() }.getOrDefault(false)) srv.url else null
        phoneShortUrl = if (phoneUrl != null) srv.shortUrl else null
        // Leaving the app (Home button) stops the server; coming back starts a fresh code.
        val observer = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) { srv.stop(); phoneUrl = null; stoppedInBackground = true }
            if (e == androidx.lifecycle.Lifecycle.Event.ON_START && stoppedInBackground) { stoppedInBackground = false; phoneSession++ }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); srv.stop() }
    }
    LaunchedEffect(phoneSession, phoneExpired) {
        if (!phoneExpired) { kotlinx.coroutines.delay(5 * 60_000L); phoneExpired = true; phoneUrl = null }
    }
    // A failed phone sign-in used up the code: show a fresh one.
    LaunchedEffect(state.loginError) { if (state.loginError != null && state.phoneFill != null) { phoneExpired = false; phoneSession++ } }

    Box(Modifier.fillMaxSize()) {
    // Small and quiet, in the theme's secondary text colour.
    TvText(CREDIT, color = t.textMuted.copy(alpha = 0.75f), size = TvType.small,
        modifier = Modifier.align(Alignment.BottomStart).padding(start = 64.dp, bottom = Dims.safeTop))
    Row(Modifier.fillMaxSize().padding(horizontal = 64.dp, vertical = 34.dp)) {
        // Left: name and a short line about what this is.
        Column(Modifier.weight(0.42f).padding(top = 18.dp, end = 40.dp)) {
            TitleText(androidx.compose.ui.res.stringResource(me.proctor.shieldplayer.R.string.brand_name), size = TvType.hero)
            Spacer(Modifier.height(14.dp))
            TvText(
                "Sign in with the details from your Xtream Codes provider. Saved only on this TV.",
                color = t.textMuted, maxLines = 3,
            )
            // 1.17: after joining the home hub, the TV signs in with a login from its pool; this says how it went.
            // The form on the right stays as "Use a different login".
            state.hubSignInNote?.let { note ->
                Column(Modifier.padding(top = 18.dp)) {
                    TvText(note, color = t.text, maxLines = 4)
                    TvText("Or use a different login on the right.", color = t.textMuted, size = TvType.small, maxLines = 2)
                }
            }
            // 1.39 (1.38 leftover): a TV joined to a hub that has no logins sat here after a restart with no way on. It
            // now says why in the error table's words, with Try again and, for an empty pool, Add a login.
            state.hubSignInErr?.let { e -> if (state.hubSignInNote == null && state.loginError == null) HubSignInError(state, e) }
            val err = state.loginError
            if (err != null) {
                val retry = remember { FocusRequester() }
                LaunchedEffect(err) { runCatching { retry.requestFocus() } }
                Column(Modifier.padding(top = 18.dp)) {
                    androidx.tv.material3.Text(err.first.title, color = t.text, fontSize = TvType.rowTitle, fontWeight = t.titleWeight, fontFamily = t.font, maxLines = 2, lineHeight = 30.sp)
                    TvText(err.first.body, color = t.textMuted, maxLines = 3)
                    Spacer(Modifier.height(10.dp))
                    PillButton(err.first.retry, modifier = Modifier.focusRequester(retry), onClick = {
                        when (err.first.kind) {
                        // Wrong details: go back to the fields; everything else: try again as is.
                        ErrorKind.BAD_LOGIN, ErrorKind.BAD_ADDRESS, ErrorKind.NOT_XTREAM ->
                            runCatching { (if (err.first.kind == ErrorKind.BAD_LOGIN) fUser else fServer).shell.requestFocus() }
                        else -> submit()
                        }
                    })
                    if (BuildConfig.DEBUG && err.second != null) {
                        TvText("debug: ${err.second}", color = t.textMuted, size = TvType.debug)
                    }
                }
            }
            // 1.38: the hub way in sits here, beside "Look around first", as the other way in. Beside Sign in it was cut
            // to "Use m...", and on its own line under the form it pushed the phone QR off the screen (1.38 smoke).
            // With the hub note or an error above, it's left out so the column still clears the credit line.
            if (state.loginError == null && state.hubSignInNote == null && state.hubSignInErr == null) {
                Spacer(Modifier.height(22.dp))
                TvText("Have a hub already?", weight = t.titleWeight)
                Spacer(Modifier.height(8.dp))
                PillButton(if (useHub) "\u2713 Use my home hub" else "Use my home hub", selected = useHub, onClick = { useHub = !useHub })
            }
            // 1.37: no login yet? The made-up catalog (spec "1.37"). Left from any field reaches it.
            val busyLeft = state.loginError != null || state.hubSignInErr != null
            Spacer(Modifier.height(if (busyLeft) 16.dp else 28.dp))
            LookAroundRow(compact = busyLeft) // review N2: with an error above, button only
            if (BuildConfig.DEBUG && !busyLeft) {
                Spacer(Modifier.height(14.dp))
                TvText("Debug build: servers demo, demo-public, stress", color = t.accent, size = TvType.debug, maxLines = 1)
            }
        }
        // Right: the form, then the phone option under it. It scrolls: with "Use my home hub" open the column is
        // taller than the screen, and without the scroll the hub fields were squeezed and Join fell off the bottom
        // (1.38 emulator smoke). Focus moving down brings each control into view.
        Column(Modifier.weight(0.58f).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
        Panel(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TvTextField(
                    value = server, onValueChange = { server = it },
                    placeholder = "Server, like http://host:8080",
                    keyboardType = KeyboardType.Uri,
                    fieldState = fServer,
                    keyboard = keyboard,
                    onImeAction = { fUser.editing = true },
                )
                TvTextField(
                    value = user, onValueChange = { user = it },
                    placeholder = "Username",
                    fieldState = fUser,
                    keyboard = keyboard,
                    onImeAction = { fPass.editing = true },
                )
                TvTextField(
                    value = pass, onValueChange = { pass = it },
                    placeholder = "Password",
                    // F12 (1.39): Down from Password goes to Sign in, never Show password.
                    modifier = Modifier.focusProperties { down = fButton },
                    password = true,
                    imeAction = ImeAction.Done,
                    fieldState = fPass,
                    keyboard = keyboard,
                    revealPassword = keyboard.showPassword,
                    // F12: the keyboard's Done on Password signs in.
                    onImeAction = { runCatching { fButton.requestFocus() }; if (!state.loginBusy) submit() },
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                    PillButton(
                        if (state.loginBusy) "Signing in…" else "Sign in",
                        onClick = { if (!state.loginBusy) submit() },
                        primary = true,
                        modifier = Modifier.focusRequester(fButton).probe("login_signin"),
                    )
                    Spacer(Modifier.width(14.dp))
                    PillButton(if (keyboard.showPassword) "Hide password" else "Show password", onClick = { keyboard.showPassword = !keyboard.showPassword })
                    if (state.loginBusy) {
                        Spacer(Modifier.width(18.dp))
                        Spinner(36.dp)
                    }
                }
            }
        }
        if (useHub) HomeHubJoin(state, keyboard)
        Spacer(Modifier.height(14.dp))
        PhoneSignInRow(phoneUrl, phoneShortUrl, phoneExpired) { phoneExpired = false; phoneSession++ }
        }
    }
    TvKeyboard(keyboard, Modifier.align(Alignment.BottomCenter))
    }
}

/**
 * QR code plus the short address to type, or a button for a new code once the old one has expired. The QR carries
 * the 128-bit token; the text shows the 6-character short code of the same session (1.38, D9).
 */
@Composable
private fun PhoneSignInRow(url: String?, shortUrl: String?, expired: Boolean, onNewCode: () -> Unit) {
    val t = theme
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (url != null) {
            QrImage(url, Modifier.size(132.dp))
            Spacer(Modifier.width(20.dp))
            Column {
                TvText("Or sign in with your phone", weight = t.titleWeight)
                TvText("Scan the code, or open:", color = t.textMuted, size = TvType.small)
                // 1.39: the short address on one line (at 20 sp it broke after "/s", splitting the 6-character code).
                androidx.tv.material3.Text(shortUrl ?: url, color = t.accent, fontSize = 18.sp, fontFamily = t.font, maxLines = if (shortUrl != null) 1 else 2, softWrap = shortUrl == null, lineHeight = 22.sp,
                    modifier = Modifier.probe("login_phoneurl"))
                TvText("Home network only, one use, 5 minutes.", color = t.textMuted, size = TvType.small, maxLines = 2)
            }
        } else if (expired) {
            Column {
                TvText("The phone sign-in code expired.", color = t.textMuted)
                Spacer(Modifier.height(8.dp))
                PillButton("Show a new code", onClick = onNewCode)
            }
        } else {
            TvText("Phone sign-in needs Wi-Fi or Ethernet.", color = t.textMuted, size = TvType.small)
        }
    }
}

/** Draws a QR code with its quiet zone, black on white. */
@Composable
fun QrImage(text: String, modifier: Modifier = Modifier) {
    val qr = remember(text) { me.proctor.shieldplayer.QrCode.encode(text) }
    androidx.compose.foundation.Canvas(modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp)).background(androidx.compose.ui.graphics.Color.White)) {
        val quiet = 3
        val n = qr.size + quiet * 2
        val cell = kotlin.math.floor(size.minDimension / n)
        val off = (size.minDimension - cell * n) / 2 + cell * quiet
        for (y in 0 until qr.size) for (x in 0 until qr.size) if (qr[x, y]) {
            drawRect(androidx.compose.ui.graphics.Color.Black, androidx.compose.ui.geometry.Offset(off + x * cell, off + y * cell), androidx.compose.ui.geometry.Size(cell, cell))
        }
    }
}

/**
 * Living room review #23 (1.17): every cold start said "Only the first time" while it opened the SAVED catalog. That
 * line now shows only while the whole catalog is actually being downloaded (a load with progress).
 */
object LoadWords {
    const val OPENING_SAVED = "Opening your saved catalog\u2026"
    const val FIRST_TIME = "Only the first time. After this, Cats Eye opens instantly and updates in the background."
    fun stage(p: me.proctor.shieldplayer.LoadProgress?): String = p?.stage ?: OPENING_SAVED
    fun footer(p: me.proctor.shieldplayer.LoadProgress?): String? = if (p != null) FIRST_TIME else null
}

/** First run: what's loading and how far along (about 14,000 titles on a big account). */
@Composable
fun LoadingScreen(state: AppState) {
    val t = theme
    val p = state.loadProgress
    val frac by androidx.compose.animation.core.animateFloatAsState(p?.fraction ?: 0f, androidx.compose.animation.core.tween(400), label = "load")
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.width(560.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            TitleText(androidx.compose.ui.res.stringResource(me.proctor.shieldplayer.R.string.brand_name), size = TvType.hero)
            Spacer(Modifier.height(28.dp))
            TvText(LoadWords.stage(p), weight = t.titleWeight)
            Spacer(Modifier.height(14.dp))
            ProgressLine(frac, Modifier.fillMaxWidth().height(8.dp))
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth()) {
                TvText(p?.counts?.ifEmpty { " " } ?: " ", color = t.textMuted, modifier = Modifier.weight(1f))
                TvText("${(frac * 100).toInt()}%", color = t.textMuted)
            }
            Spacer(Modifier.height(30.dp))
            LoadWords.footer(p)?.let { TvText(it, color = t.textMuted, maxLines = 2) }
        }
    }
}

private fun mutableStateOfString(v: String) = androidx.compose.runtime.mutableStateOf(v)

/** 1.38: join the home hub from the sign-in screen with the code the hub shows (spaces are fine). The TV then signs in
 *  with one of the household's logins. Hubs found on the network are offered; an address can be typed too. */
@Composable
private fun HomeHubJoin(state: AppState, keyboard: KeyboardHost) {
    val t = theme
    val scope = rememberCoroutineScope()
    val found by state.sync.discovered.collectAsState()
    var url by remember { mutableStateOf(found.firstOrNull()?.url ?: "") }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val fUrl = remember { TvFieldState() }; val fCode = remember { TvFieldState() }
    LaunchedEffect(Unit) { state.sync.lookForHubs() }
    // Opened from the left column: focus goes straight to the address (or the code, when a hub was found).
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(50); runCatching { (if (url.isEmpty()) fUrl else fCode).shell.requestFocus() } }
    Column(Modifier.padding(top = 18.dp).fillMaxWidth()) {
        TitleText("Use my home hub", size = TvType.rowTitle)
        TvText("Type the code your hub shows. A new hub prints a setup code when it's installed; another TV can show one in Settings, Hub and sync, Add a TV.",
            color = t.textMuted, maxLines = 3, modifier = Modifier.padding(top = 6.dp))
        if (found.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 10.dp)) {
            found.take(3).forEach { f -> PillButton((if (url == f.url) "\u2713 " else "") + f.name, selected = url == f.url, onClick = { url = f.url }) }
        }
        // Fields share the column's width; Join sits under them (beside them it ran off the right edge on 960 x 540 dp).
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp).fillMaxWidth()) {
            Box(Modifier.weight(1f)) { TvTextField(url, { url = it.take(80) }, "Hub address, like 192.168.1.20:8765", fieldState = fUrl, keyboard = keyboard, label = "Hub address") }
            Box(Modifier.width(200.dp)) { TvTextField(code, { s -> code = s.filter { it.isDigit() || it == ' ' }.take(12) }, "8-digit code", fieldState = fCode, keyboard = keyboard, label = "Hub code") }
        }
        PillButton(if (busy) "Joining\u2026" else "Join", primary = true, modifier = Modifier.padding(top = 10.dp), onClick = {
            if (!busy) scope.launch { busy = true; note = state.joinHubFromSignIn(url, code); busy = false }
        })
        note?.let { TvText(it, color = t.textMuted, maxLines = 2, modifier = Modifier.padding(top = 8.dp)) }
    }
}

/** 1.39: why the hub couldn't sign this TV in, and what to do next (Try again; Add a login when the pool is empty). */
@Composable
private fun HubSignInError(state: AppState, e: me.proctor.shieldplayer.SetupCopy.Err) {
    val t = theme
    val again = remember { FocusRequester() }
    LaunchedEffect(e) { runCatching { again.requestFocus() } }
    Column(Modifier.padding(top = 18.dp).probe("login_huberr")) {
        TvText(e.title, weight = t.titleWeight, maxLines = 2)
        e.body?.let { TvText(it, color = t.textMuted, maxLines = 2) }
        TvText("Or sign in with a login of this TV's own on the right.", color = t.textMuted, size = TvType.small, maxLines = 2)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 10.dp)) {
            PillButton(if (e == me.proctor.shieldplayer.SetupCopy.SIGNED_OUT) e.buttons.first() else me.proctor.shieldplayer.SetupCopy.TRY_AGAIN, primary = true, modifier = Modifier.focusRequester(again).probe("login_hubretry"),
                onClick = { state.signInThroughHub(state.sync.hubName ?: "your hub") })
            if (e == me.proctor.shieldplayer.SetupCopy.NO_LOGINS) PillButton("Add a login", modifier = Modifier.probe("login_hubadd"), onClick = { state.guideAddLoginFromSignIn() })
        }
    }
}
