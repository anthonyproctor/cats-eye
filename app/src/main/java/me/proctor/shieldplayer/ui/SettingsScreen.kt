package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import me.proctor.shieldplayer.Tab
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Glow
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.Screen

@Composable
fun SettingsScreen(state: AppState) {
    val t = theme
    val current = remember { FocusRequester() }
    var pinMode by remember { mutableStateOf<PinMode?>(null) }
    var newPin by remember { mutableStateOf("") }
    val keyboard = remember { KeyboardHost() }
    var subPhone by remember { mutableStateOf(false) }
    var setup by remember { mutableStateOf(false) }
    var subRefresh by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var rolling by remember { mutableStateOf(false) } // end credits (1.10 Easter egg)
    var editChannels by remember { mutableStateOf(false) }
    var hiddenPanel by remember { mutableStateOf(false) }
    var recentPanel by remember { mutableStateOf(false) }
    BackHandler(enabled = pinMode == null && !subPhone && !setup && !rolling && !editChannels && !hiddenPanel && !recentPanel) { state.go(Tab.HOME) }
    LaunchedEffect(Unit) { runCatching { current.requestFocus() } }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            HeaderBar("Settings")
            SectionTitle("Look", Modifier.padding(start = Dims.gutter, top = 4.dp))
            Row(Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 14.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                ThemeId.entries.forEach { id ->
                    ThemeChoice(id = id, selected = id == state.themeId, onClick = { state.setTheme(id) },
                        modifier = if (id == state.themeId) Modifier.focusRequester(current) else Modifier)
                }
            }

            SectionTitle("Content", Modifier.padding(start = Dims.gutter, top = 28.dp))
            TvText(
                if (state.showAdult) "Adult categories are shown." else "Adult categories are hidden everywhere: Live, Guide, Movies and Search.",
                color = t.textMuted, modifier = Modifier.padding(start = Dims.gutter, top = 6.dp),
            )
            Row(Modifier.padding(start = Dims.gutter, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (state.showAdult) PillButton("Hide adult categories", onClick = { state.changeShowAdult(false); state.showToast("Adult categories hidden") })
                else PillButton("Show adult categories\u2026", onClick = { pinMode = if (state.hasPin()) PinMode.ENTER else PinMode.CREATE })
            }
            val kctx = androidx.compose.ui.platform.LocalContext.current
            Row(Modifier.padding(start = Dims.gutter, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                PillButton(if (KeyboardMode.system) "Keyboard: system" else "Keyboard: Cats Eye", onClick = {
                    KeyboardMode.system = !KeyboardMode.system
                    me.proctor.shieldplayer.Prefs.setSystemKeyboard(kctx, KeyboardMode.system)
                    state.showToast(if (KeyboardMode.system) "Using the system keyboard" else "Using the Cats Eye keyboard")
                })
            }

            // 1.14: Hide and show, What's new, Sports Now on Home.
            SectionTitle("Hidden and new", Modifier.padding(start = Dims.gutter, top = 28.dp))
            val nHidden = remember(state.rowsVersion) { state.hiddenItems().size }
            val nRecent = remember(state.rowsVersion, state.whatsNew) { state.recentlyAdded().size }
            TvText("Hide sections or whole countries and languages, per profile. Recently added lists sections and channels your provider added in the last 7 days.",
                color = t.textMuted, maxLines = 2, modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 6.dp))
            Row(Modifier.padding(start = Dims.gutter, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                PillButton("Hidden ($nHidden)", onClick = { hiddenPanel = true })
                PillButton("Recently added ($nRecent)", onClick = { recentPanel = true })
                var onHome by remember(state.rowsVersion) { mutableStateOf(state.sportsOnHome) }
                PillButton(if (onHome) "Sports Now on Home: On" else "Sports Now on Home: Off", selected = onHome,
                    onClick = { onHome = !onHome; state.sportsOnHome = onHome; state.showToast(if (onHome) "Sports Now shows on Home when something's on" else "Sports Now is off Home (it's still in the menu)") })
            }

            GameCompanionSettings(state)

            SyncSection(state) { setup = true }
            MoreSettings(state, keyboard)

            androidx.compose.runtime.key(subRefresh) { SubtitleSection(state, keyboard) { subPhone = true } }

            LiveSettingsSection(state) { editChannels = true }
            PictureQualitySection(state) // 1.15

            SectionTitle("Guide", Modifier.padding(start = Dims.gutter, top = 28.dp))
            TvText(state.guide.status.ifEmpty { "No guide yet" }, color = t.textMuted, modifier = Modifier.padding(start = Dims.gutter, top = 6.dp))
            state.guide.stats?.let { st ->
                TvText("Last update: ${st.programmes} programmes, ${st.channels} channels, parsed in ${st.parseMs} ms, ${st.cacheBytes / 1024} KB on disk",
                    color = t.textMuted.copy(alpha = 0.8f), size = TvType.small, modifier = Modifier.padding(start = Dims.gutter, top = 2.dp))
            }
            Row(Modifier.padding(start = Dims.gutter, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                PillButton(if (state.guide.updating) "Updating\u2026" else "Update guide", onClick = { state.guide.update() })
                if (state.guide.updating) { Spacer(Modifier.width(14.dp)); Spinner(30.dp) }
            }

            ExternalEpgSection(state, keyboard)

            SectionTitle("Account", Modifier.padding(start = Dims.gutter, top = 28.dp))
            val host = state.creds?.server?.substringAfter("://")?.substringBefore('/') ?: ""
            TvText(
                if (state.isDemo) "Preview mode (sample catalog, no streams)" else "Signed in to $host  \u00B7  ${state.account.maxConnections} connection" + (if (state.account.maxConnections == 1) "" else "s"),
                color = t.textMuted, modifier = Modifier.padding(start = Dims.gutter, top = 6.dp),
            )
            state.startupInfo?.let { TvText("Last start: $it", color = t.textMuted.copy(alpha = 0.8f), size = TvType.small, modifier = Modifier.padding(start = Dims.gutter, top = 2.dp)) }
            (state.syncStatus as? me.proctor.shieldplayer.SyncStatus.Failed)?.let {
                TvText("Last update failed: ${it.why.title}", color = t.textMuted, size = TvType.small, modifier = Modifier.padding(start = Dims.gutter, top = 2.dp))
            }
            Row(Modifier.padding(start = Dims.gutter, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                PillButton("Reload channels", onClick = { state.reload() })
                PillButton("Sign out", onClick = { state.signOut() })
            }

            SectionTitle("About", Modifier.padding(start = Dims.gutter, top = 28.dp))
            Row(Modifier.padding(start = Dims.gutter, top = 14.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.foundation.Image(
                    androidx.compose.ui.res.painterResource(me.proctor.shieldplayer.R.drawable.ic_logo_eye), null,
                    modifier = Modifier.width(84.dp).height(55.dp),
                )
                Spacer(Modifier.width(20.dp))
                Column {
                    TitleText(androidx.compose.ui.res.stringResource(me.proctor.shieldplayer.R.string.brand_name), size = TvType.rowTitle)
                    TvText("Version ${me.proctor.shieldplayer.BuildConfig.VERSION_NAME} (${me.proctor.shieldplayer.BuildConfig.VERSION_CODE})", color = t.textMuted)
                    TvText(me.proctor.shieldplayer.sync.Perf.label(androidx.compose.ui.platform.LocalContext.current), color = t.textMuted)
                    if (state.light) TvText(CREDIT, color = t.textMuted)
                    else CreditLine(onHold = { rolling = true }) // Hold OK rolls the end credits
                }
            }
            if (!state.light) PetsField(keyboard)
            // TMDB attribution (their terms): the logo and the notice.
            // Inside the safe area on both sides: the notice wraps rather than running past the right edge.
            Row(Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 0.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(me.proctor.shieldplayer.R.drawable.tmdb_logo), "TMDB",
                    modifier = Modifier.width(150.dp).height(19.5.dp))
                Spacer(Modifier.width(20.dp))
                TvText(TMDB_NOTICE, color = t.textMuted, size = TvType.small, maxLines = 2, modifier = Modifier.weight(1f))
            }
            // IMDb's non-commercial licence asks for this line wherever its ratings are used (1.16).
            TvText(me.proctor.shieldplayer.Imdb.NOTICE + " Personal, non-commercial use.", color = t.textMuted, size = TvType.small, maxLines = 2,
                modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, bottom = 60.dp))
        }
        pinMode?.let { mode ->
            PinPad(
                title = when (mode) {
                    PinMode.CREATE -> "Create a 4-digit PIN"
                    PinMode.CONFIRM -> "Enter the same PIN again"
                    PinMode.ENTER -> "Enter your PIN"
                },
                onDone = { pin ->
                    when (mode) {
                        PinMode.CREATE -> { newPin = pin; pinMode = PinMode.CONFIRM; true }
                        PinMode.CONFIRM -> if (pin == newPin) {
                            state.setPin(pin); state.changeShowAdult(true); pinMode = null; state.showToast("PIN set. Adult categories shown."); true
                        } else { pinMode = PinMode.CREATE; state.showToast("PINs didn't match. Try again."); true }
                        PinMode.ENTER -> if (state.checkPin(pin)) { state.changeShowAdult(true); pinMode = null; state.showToast("Adult categories shown"); true } else false
                    }
                },
                onDismiss = { pinMode = null },
            )
        }
        TvKeyboard(keyboard, Modifier.align(Alignment.BottomCenter))
        if (setup) SetupOverlay(state) { setup = false }
        if (rolling) {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val roll = remember {
                me.proctor.shieldplayer.EasterEggs.credits(state.profiles.map { it.name },
                    me.proctor.shieldplayer.EasterEggs.parsePets(me.proctor.shieldplayer.EasterEggs.pets(ctx)), state.isDemo, CREDIT)
            }
            EndCreditsRoll(roll) { rolling = false }
        }
        if (editChannels) ChannelEditor(state, null) { editChannels = false }
        if (hiddenPanel) HiddenOverlay(state) { hiddenPanel = false }
        if (recentPanel) RecentlyAddedOverlay(state) { recentPanel = false }
        if (subPhone) SubtitlePhoneOverlay { msg -> subPhone = false; subRefresh++; msg?.let { state.showToast(it) } }
        Toast(state.toast)
    }
}

private enum class PinMode { CREATE, CONFIRM, ENTER }

/** The credit line, looking exactly like plain text. It can take focus so a held OK can reach it; a tap does nothing. */
@Composable
private fun CreditLine(onHold: () -> Unit) {
    val t = theme
    androidx.tv.material3.Surface(onClick = {}, onLongClick = onHold, modifier = Modifier.a11y(CREDIT, androidx.compose.ui.semantics.Role.Image),
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, contentColor = t.textMuted,
            focusedContainerColor = Color.Transparent, focusedContentColor = t.text),
        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1f),
        border = androidx.tv.material3.ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(2.dp, t.focusBorder)))) {
        androidx.tv.material3.Text(CREDIT, fontSize = TvType.body, fontWeight = t.bodyWeight, fontFamily = t.font, maxLines = 1,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
    }
}

/** Optional pet names for the end credits, comma separated. Kept on this TV only. Saved when it changes. */
@Composable
private fun PetsField(keyboard: KeyboardHost) {
    val t = theme
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var pets by remember { mutableStateOf(me.proctor.shieldplayer.EasterEggs.pets(ctx)) }
    val field = remember { TvFieldState() }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { me.proctor.shieldplayer.EasterEggs.setPets(ctx, pets) } }
    Row(Modifier.padding(start = Dims.gutter, end = Dims.gutter, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(360.dp)) {
            TvTextField(pets, { pets = it }, "Pets (optional), comma separated", fieldState = field, keyboard = keyboard, label = "Pets",
                imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                onImeAction = { me.proctor.shieldplayer.EasterEggs.setPets(ctx, pets) })
        }
        Spacer(Modifier.width(14.dp))
        TvText("Kept on this TV only", color = t.textMuted, size = TvType.small)
    }
}

/** D-pad PIN pad: digits never shown, only dots. Returns false from onDone to say "wrong PIN". */
@Composable
internal fun PinPad(title: String, onDone: (String) -> Boolean, onDismiss: () -> Unit) {
    val t = theme
    var pin by remember(title) { mutableStateOf("") }
    var wrong by remember(title) { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    BackHandler { onDismiss() }
    LaunchedEffect(title) { runCatching { first.requestFocus() } }
    fun press(d: String) {
        if (pin.length >= 4) return
        pin += d
        if (pin.length == 4) {
            if (!onDone(pin)) { wrong = true; pin = "" }
        }
    }
    Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(420.dp).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                TitleText(title, size = TvType.rowTitle)
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    repeat(4) { i ->
                        Box(Modifier.size(18.dp).clip(RoundedCornerShape(9.dp)).background(if (i < pin.length) t.accent else t.tile).border(1.dp, t.panelBorder, RoundedCornerShape(9.dp)))
                    }
                }
                Spacer(Modifier.height(8.dp))
                TvText(if (wrong) "That PIN isn't right." else " ", color = t.text)
                Spacer(Modifier.height(8.dp))
                val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "", "0", "\u232B")
                keys.chunked(3).forEachIndexed { r, rowKeys ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                        rowKeys.forEachIndexed { c, k ->
                            if (k.isEmpty()) Spacer(Modifier.width(88.dp))
                            else PillButton(k, onClick = { wrong = false; if (k == "\u232B") pin = pin.dropLast(1) else press(k) },
                                modifier = Modifier.width(88.dp).let { if (r == 0 && c == 0) it.focusRequester(first) else it })
                        }
                    }
                }
            }
        }
    }
}

/** A mini preview of each theme drawn in that theme's own colors. */
@Composable
private fun ThemeChoice(id: ThemeId, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val t = theme
    val p = Themes.of(id)
    val shape = RoundedCornerShape(t.cardRadius)
    Column(Modifier.width(240.dp)) {
        Card(
            onClick = onClick,
            modifier = modifier.a11y("Theme: ${id.label}${if (selected) ", selected" else ""}. ${id.blurb}").width(240.dp).height(135.dp),
            shape = CardDefaults.shape(shape),
            colors = CardDefaults.colors(containerColor = p.backgroundSolid, focusedContainerColor = p.backgroundSolid),
            scale = CardDefaults.scale(focusedScale = t.focusScale),
            border = CardDefaults.border(
                border = Border(BorderStroke(if (selected) 3.dp else 1.dp, if (selected) t.accent else t.panelBorder), shape = shape),
                focusedBorder = Border(BorderStroke(t.focusBorderWidth, t.focusBorder), shape = shape),
            ),
            glow = CardDefaults.glow(focusedGlow = Glow(t.glow, t.glowElevation)),
        ) {
            Box(Modifier.fillMaxSize().background(p.background).padding(16.dp)) {
                Column {
                    Box(Modifier.width(90.dp).height(10.dp).clip(RoundedCornerShape(5.dp)).background(p.text.copy(alpha = 0.85f)))
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            Modifier.size(62.dp, 40.dp).clip(RoundedCornerShape(p.cardRadius / 2)).background(p.tileFocused)
                                .then(Modifier),
                        ) {
                            Box(Modifier.fillMaxSize().padding(2.dp).clip(RoundedCornerShape(p.cardRadius / 2)).background(p.accent.copy(alpha = 0.9f)))
                        }
                        Box(Modifier.size(62.dp, 40.dp).clip(RoundedCornerShape(p.cardRadius / 2)).background(p.tile))
                        Box(Modifier.size(62.dp, 40.dp).clip(RoundedCornerShape(p.cardRadius / 2)).background(p.tile))
                    }
                    Spacer(Modifier.height(12.dp))
                    Box(Modifier.width(130.dp).height(8.dp).clip(RoundedCornerShape(4.dp)).background(p.textMuted.copy(alpha = 0.6f)))
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            TvText(id.label, weight = t.titleWeight)
            if (selected) {
                Spacer(Modifier.width(10.dp))
                TvText("✓ In use", color = t.accent, size = TvType.small)
            }
        }
        TvText(id.blurb, color = t.textMuted, size = TvType.small, modifier = Modifier.fillMaxWidth())
    }
}
