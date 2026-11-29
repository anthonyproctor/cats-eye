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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
    val t = theme
    val ctx = LocalContext.current
    val kb = LocalSoftwareKeyboardController.current
    val saved = remember { Prefs.load(ctx) }
    var server by rememberSaveable { mutableStateOfString(saved?.server ?: "") }
    var user by rememberSaveable { mutableStateOfString(saved?.username ?: "") }
    var pass by rememberSaveable { mutableStateOfString(saved?.password ?: "") }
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

    Box(Modifier.fillMaxSize()) {
    // Small and quiet, in the theme's secondary text colour.
    TvText(CREDIT, color = t.textMuted.copy(alpha = 0.75f), size = TvType.small,
        modifier = Modifier.align(Alignment.BottomStart).padding(start = 64.dp, bottom = Dims.safeTop))
    Row(Modifier.fillMaxSize().padding(horizontal = 64.dp, vertical = 44.dp)) {
        // Left: name and a short line about what this is.
        Column(Modifier.weight(0.42f).padding(top = 18.dp, end = 40.dp)) {
            TitleText(androidx.compose.ui.res.stringResource(me.proctor.shieldplayer.R.string.brand_name), size = TvType.hero)
            Spacer(Modifier.height(14.dp))
            TvText(
                "Sign in with the details from your Xtream Codes provider.",
                color = t.textMuted, maxLines = 3,
            )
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
            if (state.loginError == null) {
            Spacer(Modifier.height(22.dp))
            TvText(
                "Press OK on a field to type. Saved only on this TV.",
                color = t.textMuted, size = TvType.small, maxLines = 3,
            )
            }
            if (BuildConfig.DEBUG && state.loginError == null) {
                Spacer(Modifier.height(22.dp))
                TvText("Debug build: server “demo” for the preview catalog, “stress” for full-size test data.", color = t.accent, size = TvType.small, maxLines = 3)
            }
        }
        // Right: the form.
        Panel(Modifier.weight(0.58f)) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TvTextField(
                    value = server, onValueChange = { server = it },
                    placeholder = "Server, like http://host:8080",
                    keyboardType = KeyboardType.Uri,
                    fieldState = fServer,
                    onImeAction = { fUser.editing = true },
                )
                TvTextField(
                    value = user, onValueChange = { user = it },
                    placeholder = "Username",
                    fieldState = fUser,
                    onImeAction = { fPass.editing = true },
                )
                TvTextField(
                    value = pass, onValueChange = { pass = it },
                    placeholder = "Password",
                    password = true,
                    imeAction = ImeAction.Done,
                    fieldState = fPass,
                    onImeAction = { runCatching { fButton.requestFocus() } },
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                    PillButton(
                        if (state.loginBusy) "Signing in…" else "Sign in",
                        onClick = { if (!state.loginBusy) submit() },
                        primary = true,
                        modifier = Modifier.focusRequester(fButton),
                    )
                    if (state.loginBusy) {
                        Spacer(Modifier.width(18.dp))
                        Spinner(36.dp)
                    }
                }
            }
        }
    }
    }
}

/** First run: what's loading and how far along (about 14,000 titles on Anthony's account). */
@Composable
fun LoadingScreen(state: AppState) {
    val t = theme
    val p = state.loadProgress
    val frac by androidx.compose.animation.core.animateFloatAsState(p?.fraction ?: 0f, androidx.compose.animation.core.tween(400), label = "load")
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.width(560.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            TitleText(androidx.compose.ui.res.stringResource(me.proctor.shieldplayer.R.string.brand_name), size = TvType.hero)
            Spacer(Modifier.height(28.dp))
            TvText(p?.stage ?: "Opening\u2026", weight = t.titleWeight)
            Spacer(Modifier.height(14.dp))
            ProgressLine(frac, Modifier.fillMaxWidth().height(8.dp))
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth()) {
                TvText(p?.counts?.ifEmpty { " " } ?: " ", color = t.textMuted, modifier = Modifier.weight(1f))
                TvText("${(frac * 100).toInt()}%", color = t.textMuted)
            }
            Spacer(Modifier.height(30.dp))
            TvText("Only the first time. After this, Cats Eye opens instantly and updates in the background.", color = t.textMuted, maxLines = 2)
        }
    }
}

private fun mutableStateOfString(v: String) = androidx.compose.runtime.mutableStateOf(v)
