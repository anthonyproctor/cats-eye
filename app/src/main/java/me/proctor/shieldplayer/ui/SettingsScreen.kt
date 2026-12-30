package me.proctor.shieldplayer.ui

import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup

import kotlinx.coroutines.launch
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.key
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.fillMaxHeight
import me.proctor.shieldplayer.SettingsMenu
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
    // 1.17: two panes. The menu of sections on the left, the chosen section's options on the right (spec.md).
    var section by remember { mutableStateOf(SettingsMenu.openOn?.also { SettingsMenu.openOn = null } ?: SettingsMenu.Section.entries.first()) }
    var menuHasFocus by remember { mutableStateOf(true) }
    val menuFocus = remember { SettingsMenu.Section.entries.associateWith { FocusRequester() } }
    val paneFocus = remember { FocusRequester() }
    val paneEntry = remember { PaneEntry() }
    // Right or OK on a menu item moves into the options (the first one in the pane), whatever its position.
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    fun enterPane() {
        // After the key event: a focus move asked for while the key is still being dispatched is refused.
        scope.launch {
            androidx.compose.runtime.withFrameNanos { }
            // The section's first option (Appearance: the current Look's card), else a plain move right.
            val target = if (section == SettingsMenu.Section.APPEARANCE) current else paneEntry.requester
            if (!runCatching { target.requestFocus(); true }.getOrDefault(false)) focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Right)
        }
    }
    val overlays = pinMode != null || subPhone || setup || rolling || editChannels || hiddenPanel || recentPanel
    // Back from the options returns to the menu (on this section); Back on the menu leaves Settings.
    BackHandler(enabled = !overlays) {
        if (!menuHasFocus) runCatching { menuFocus.getValue(section).requestFocus() }
        else SettingsMenu.backTo?.let { b -> SettingsMenu.backTo = null; state.screen = b } ?: state.go(Tab.HOME) // 1.18: back to the Guide after its jump
    }
    LaunchedEffect(Unit) { runCatching { menuFocus.getValue(section).requestFocus() } }
    // 1.18 review LOW 7: however Settings is left (Back, sign out, a profile switch), the jump's return and focus go
    // with it, so a later ordinary visit never goes back to an old Guide.
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { SettingsMenu.leftSettings() } }
    // 1.18: a jump inside Settings ("Guide off by an hour?" on the doctor page) shows that block's section and focuses it.
    LaunchedEffect(SettingsMenu.jumpTo) {
        val b = SettingsMenu.jumpTo ?: return@LaunchedEffect
        SettingsMenu.jumpTo = null
        SettingsMenu.focusBlock = b
        val target = SettingsMenu.sectionOf(b)
        // Focus moves to the target's menu item first: otherwise the pressed button leaves with its section and focus
        // falls to the menu's first item, which would show Profiles instead (seen on the garage Shield).
        runCatching { menuFocus.getValue(target).requestFocus() }
        section = target
    }

    @Composable
    fun block(b: SettingsMenu.Block) {
        when (b) {
            SettingsMenu.Block.WHO_IS_WATCHING -> WhoIsWatchingSettings(state)
            SettingsMenu.Block.ACCOUNT -> {
            SectionTitle("Account", Modifier.padding(start = Dims.gutter, top = 28.dp))
            val host = state.creds?.server?.substringAfter("://")?.substringBefore('/') ?: ""
            if (me.proctor.shieldplayer.preview.Preview.active) PreviewAccount() else {
            TvText(
                if (state.isDemo) "Preview mode (sample catalog, no streams)" else "Signed in to $host  \u00B7  ${state.account.maxConnections} connection" + (if (state.account.maxConnections == 1) "" else "s"),
                color = t.textMuted, modifier = Modifier.padding(start = Dims.gutter, top = 6.dp),
            )
            state.startupInfo?.let { TvText("Last start: $it", color = t.textMuted.copy(alpha = 0.8f), size = TvType.small, modifier = Modifier.padding(start = Dims.gutter, top = 2.dp)) }
            (state.syncStatus as? me.proctor.shieldplayer.SyncStatus.Failed)?.let {
                TvText("Last update failed: ${it.why.title}", color = t.textMuted, size = TvType.small, modifier = Modifier.padding(start = Dims.gutter, top = 2.dp))
            }
            PillRow(Modifier.padding(start = Dims.gutter, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                PillButton("Reload channels", onClick = { state.reload() })
                PillButton("Sign out", onClick = { state.signOut() })
                // 1.39 (design A1): the guide again, where people look first. Reopening clears nothing.
                PillButton(me.proctor.shieldplayer.SetupCopy.SETTINGS_GUIDE, onClick = { state.openGuide(moreTvs = false) }, modifier = Modifier.probe("settings:guide"))
            }
            TvText(me.proctor.shieldplayer.SetupCopy.SETTINGS_GUIDE_LINE, color = t.textMuted, size = TvType.small, maxLines = 2, modifier = Modifier.padding(start = Dims.gutter, top = 6.dp))
            // 1.46: lists from another app, for a TV that finished setup before there was anything to bring (also under Live TV and guide).
            PillButton(me.proctor.shieldplayer.BringCopy.TITLE, onClick = { state.openBring() }, modifier = Modifier.padding(start = Dims.gutter, top = 12.dp).probe("settings:bring2"))
            }

            }
            SettingsMenu.Block.APPEARANCE -> AppearanceSection(state, current)
            SettingsMenu.Block.HOME_ROWS -> HomeRowsSettings(state)
            SettingsMenu.Block.ARTWORK -> ArtworkSettings(state, keyboard)
            SettingsMenu.Block.STREAMING_SERVICES -> StreamingSettings(state)
            SettingsMenu.Block.WHERE_TO_WATCH -> WhereToWatchSettings(state)
            SettingsMenu.Block.PLAYBACK_DOCTOR -> {
                PlaybackDoctorSettings(state)
                // F7 (1.39): what Skip intro does, now that the hub's intro finder is gone (1.36). No switch to keep.
                TvText(me.proctor.shieldplayer.SetupCopy.SETTINGS_SKIP_INTRO, color = t.textMuted, size = TvType.small, maxLines = 3,
                    modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 14.dp).probe("settings:skipintro"))
            }
            SettingsMenu.Block.PICTURE -> PictureQualitySection(state)
            SettingsMenu.Block.PERFORMANCE -> PerformanceSettings(state)
            SettingsMenu.Block.AUDIO -> AudioSection(state)
            SettingsMenu.Block.SUBTITLES -> androidx.compose.runtime.key(subRefresh) { SubtitleSection(state, keyboard) { subPhone = true } }
            SettingsMenu.Block.LIVE_TV -> LiveSettingsSection(state) { editChannels = true }
            SettingsMenu.Block.BRING_FAVORITES -> BringFavoritesSettings(state)
            SettingsMenu.Block.LINEUP -> LineupSettings(state)
            SettingsMenu.Block.GUIDE -> {
            SectionTitle("Guide", Modifier.padding(start = Dims.gutter, top = 28.dp))
            // Living room 1.17 (#18): the player's "57 of 3014" counts your channels after hiding; the guide's own
            // count is only the channels it has data for. Both numbers, labelled, so they can't be read as one.
            val lineupCount = remember(state.rowsVersion) { state.surfLineup().size }
            TvText("$lineupCount channels in your lineup after hiding", color = t.textMuted, modifier = Modifier.padding(start = Dims.gutter, top = 6.dp))
            // "Updated 3 h ago" moves on while it's on screen.
            val minute by androidx.compose.runtime.produceState(0) { while (true) { kotlinx.coroutines.delay(60_000); value++ } }
            TvText(minute.let { state.guide.status }, color = t.textMuted, modifier = Modifier.padding(start = Dims.gutter, top = 2.dp))
            state.guide.stats?.let { st ->
                TvText("Last update: ${st.programmes} programmes, ${st.channels} channels, parsed in ${st.parseMs} ms, ${st.cacheBytes / 1024} KB on disk",
                    color = t.textMuted.copy(alpha = 0.8f), size = TvType.small, modifier = Modifier.padding(start = Dims.gutter, top = 2.dp))
            }
            Row(Modifier.padding(start = Dims.gutter, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                PillButton(if (state.guide.updating) "Updating\u2026" else "Update guide", onClick = { state.guide.update() })
                if (state.guide.updating) { Spacer(Modifier.width(14.dp)); Spinner(30.dp) }
            }
            GuideShiftSettings(state)

            }
            SettingsMenu.Block.EXTRA_GUIDE -> ExternalEpgSection(state, keyboard)
            SettingsMenu.Block.HIDDEN_AND_NEW -> {
            SectionTitle("Hidden and new", Modifier.padding(start = Dims.gutter, top = 28.dp))
            val nHidden = remember(state.rowsVersion) { state.hiddenItems().size }
            val nRecent = remember(state.rowsVersion, state.whatsNew) { state.recentlyAdded().size }
            TvText("Hide sections or whole countries and languages, per profile. Recently added lists sections and channels your provider added in the last 7 days.",
                color = t.textMuted, maxLines = 2, modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, top = 6.dp))
            PillRow(Modifier.padding(start = Dims.gutter, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                PillButton("Hidden ($nHidden)", onClick = { hiddenPanel = true })
                PillButton("Recently added ($nRecent)", onClick = { recentPanel = true })
            }

            }
            SettingsMenu.Block.SPORTS_ON_HOME -> {
                SectionTitle("Sports Now on Home", Modifier.padding(start = Dims.gutter, top = 28.dp))
                PillRow(Modifier.padding(start = Dims.gutter, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                var onHome by remember(state.rowsVersion) { mutableStateOf(state.sportsOnHome) }
                PillButton(if (onHome) "Sports Now on Home: On" else "Sports Now on Home: Off", selected = onHome,
                    onClick = { onHome = !onHome; state.sportsOnHome = onHome; state.showToast(if (onHome) "Sports Now shows on Home when something's on" else "Sports Now is off Home (it's still in the menu)") })
                }
            }
            SettingsMenu.Block.YOUR_TEAMS -> YourTeamsSettings(state)
            SettingsMenu.Block.GAME_COMPANION -> GameCompanionSettings(state)
            SettingsMenu.Block.BETTING -> BettingSettings(state)
            SettingsMenu.Block.HUB_AND_SYNC -> SyncSection(state) { setup = true }
            SettingsMenu.Block.GOOGLE_DRIVE -> GoogleDriveSettings(state) // nothing at all in a build without the app ID
            SettingsMenu.Block.STREAMS_ON_TV -> StreamsSection(state, keyboard)
            SettingsMenu.Block.ADVANCED -> AdvancedSection(state)
            SettingsMenu.Block.PLAYER_TOOLS -> PlayerToolsSettings(state)
            SettingsMenu.Block.LIBRARY_COVERAGE -> LibraryCoverageSettings(state)
            SettingsMenu.Block.CONTENT_AND_KEYBOARD -> {
            SectionTitle("Content", Modifier.padding(start = Dims.gutter, top = 28.dp))
            TvText(
                if (state.showAdult) "Adult categories are shown." else "Adult categories are hidden everywhere: Live, Guide, Movies and Search.",
                color = t.textMuted, maxLines = 2, modifier = Modifier.padding(start = Dims.gutter, top = 6.dp),
            )
            PillRow(Modifier.padding(start = Dims.gutter, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (state.showAdult) PillButton("Hide adult categories", onClick = { state.changeShowAdult(false); state.showToast("Adult categories hidden") })
                else PillButton("Show adult categories\u2026", onClick = { pinMode = if (state.hasPin()) PinMode.ENTER else PinMode.CREATE })
            }
            val kctx = androidx.compose.ui.platform.LocalContext.current
            PillRow(Modifier.padding(start = Dims.gutter, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                PillButton(if (KeyboardMode.system) "Keyboard: system" else "Keyboard: Cats Eye", onClick = {
                    KeyboardMode.system = !KeyboardMode.system
                    me.proctor.shieldplayer.Prefs.setSystemKeyboard(kctx, KeyboardMode.system)
                    state.showToast(if (KeyboardMode.system) "Using the system keyboard" else "Using the Cats Eye keyboard")
                })
            }

            }
            SettingsMenu.Block.CLEAR_CACHE -> ClearCacheSettings(state)
            SettingsMenu.Block.UPDATES_AND_HELP -> UpdatesSettings(state)
            SettingsMenu.Block.ABOUT -> {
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
            // Streaming data (where to watch, services): the full credit lives here only (owner, 2026-11-29).
            TvText(JUSTWATCH_NOTICE, color = t.textMuted, size = TvType.small, maxLines = 1, modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, bottom = 4.dp))
            // IMDb's non-commercial licence asks for this line wherever its ratings are used (1.16).
            TvText(me.proctor.shieldplayer.Imdb.NOTICE + " Personal, non-commercial use.", color = t.textMuted, size = TvType.small, maxLines = 2,
                modifier = Modifier.padding(start = Dims.gutter, end = Dims.gutter, bottom = 60.dp))
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            // ---- the menu
            Column(Modifier.fillMaxWidth(SettingsMenu.MENU_FRACTION).fillMaxHeight().background(t.panel)
                .onFocusChanged { menuHasFocus = it.hasFocus }.probe("settings-menu")
                .padding(start = 28.dp, end = 16.dp, top = Dims.safeTop - 8.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                TitleText("Settings", size = TvType.rowTitle, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))
                SettingsMenu.Section.entries.forEach { s ->
                    SettingsMenuItem(s, selected = s == section, inOptions = !menuHasFocus, onFocused = { section = s }, onEnter = { enterPane() },
                        modifier = Modifier.focusRequester(menuFocus.getValue(s)).onPreviewKeyEvent { ev ->
                            if (ev.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && ev.key == androidx.compose.ui.input.key.Key.DirectionRight) { enterPane(); true } else false
                        })
                }
            }
            // ---- the chosen section's options (scrolls within this pane only)
            key(section) {
                val scroll = rememberScrollState()
                // Each block has its own heading, so the pane needs none (the menu shows where you are).
                Column(Modifier.weight(1f).fillMaxHeight()
                    // Left from an option's left edge goes back to the menu, on this section.
                    // Review 1.19 C4 (owner hit it): the old handler moved Left itself and didn't consume the key, so
                    // Compose's default D-pad handling moved a second time (a Look card or pill skipped, or out to the
                    // wrong menu item). Now Compose moves once, inside the pane; leaving the pane to the Left lands on this
                    // section's menu item, never the one level with the focus.
                    .focusProperties {
                        onExit = {
                            if (requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Left) {
                                cancelFocusChange()
                                runCatching { menuFocus.getValue(section).requestFocus() }
                            }
                        }
                    }
                    .focusGroup()
                    .verticalScroll(scroll)
                    .padding(top = Dims.safeTop - 28.dp, end = 8.dp, bottom = 60.dp).probe("settings-pane")) {
                    paneEntry.reset()
                    androidx.compose.runtime.CompositionLocalProvider(LocalPaneEntry provides paneEntry, LocalPaneScroll provides scroll) { section.blocks.forEach { block(it) } }
                }
            }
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
        if (setup && !me.proctor.shieldplayer.preview.Preview.active) SetupOverlay(state) { setup = false } // 1.37: no setup server in preview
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
        Panel(Modifier.width(420.dp).trapFocus(), color = t.overlayPanel.copy(alpha = 1f)) {
            Column(Modifier.padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                TitleText(title, size = TvType.rowTitle, maxLines = 3) // a long name was cut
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


/** One entry in the Settings menu: its icon and label. Focusing it shows its section; it stays highlighted. */
@Composable
private fun SettingsMenuItem(s: SettingsMenu.Section, selected: Boolean, inOptions: Boolean, onFocused: () -> Unit, onEnter: () -> Unit, modifier: Modifier) {
    val t = theme
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    LaunchedEffect(focused) { if (focused) onFocused() }
    val on = selected && inOptions
    androidx.tv.material3.Surface(onClick = onEnter, interactionSource = interaction, modifier = modifier.fillMaxWidth().height(44.dp).a11yTarget(s.label + if (selected) ", selected" else ""),
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(shape),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
            containerColor = if (on) t.accent else Color.Transparent, contentColor = if (on) t.onAccent else if (selected) t.text else t.textMuted,
            focusedContainerColor = t.text, focusedContentColor = t.backgroundSolid, pressedContainerColor = t.accent),
        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
        glow = androidx.tv.material3.ClickableSurfaceDefaults.glow(focusedGlow = androidx.tv.material3.Glow(Color.Transparent, 0.dp))) {
        val fg = androidx.tv.material3.LocalContentColor.current
        Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            me.proctor.shieldplayer.ui.looks.LookIconView(settingsIcon(s), fg, 20.dp)
            Spacer(Modifier.width(12.dp))
            androidx.tv.material3.Text(s.label, color = fg, fontSize = TvType.meta, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                fontFamily = t.font, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

private fun settingsIcon(s: SettingsMenu.Section) = when (s) {
    SettingsMenu.Section.PROFILES -> me.proctor.shieldplayer.ui.looks.LookIcon.USER
    SettingsMenu.Section.APPEARANCE -> me.proctor.shieldplayer.ui.looks.LookIcon.PALETTE
    SettingsMenu.Section.PLAYBACK -> me.proctor.shieldplayer.ui.looks.LookIcon.PLAY
    SettingsMenu.Section.AUDIO -> me.proctor.shieldplayer.ui.looks.LookIcon.SPEAKER
    SettingsMenu.Section.LIVE -> me.proctor.shieldplayer.ui.looks.LookIcon.LIVE
    SettingsMenu.Section.HIDDEN -> me.proctor.shieldplayer.ui.looks.LookIcon.HIDDEN
    SettingsMenu.Section.SPORTS -> me.proctor.shieldplayer.ui.looks.LookIcon.SPORTS
    SettingsMenu.Section.HUB -> me.proctor.shieldplayer.ui.looks.LookIcon.SYNC
    SettingsMenu.Section.ADVANCED -> me.proctor.shieldplayer.ui.looks.LookIcon.SETTINGS
    SettingsMenu.Section.ABOUT -> me.proctor.shieldplayer.ui.looks.LookIcon.INFO
}

/** A row of options that wraps onto a second line instead of running past the pane's edge (spec). */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun PillRow(modifier: Modifier = Modifier, horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(12.dp),
            verticalAlignment: Alignment.Vertical = Alignment.CenterVertically, content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.FlowRow(modifier, horizontalArrangement = horizontalArrangement,
        verticalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = verticalAlignment) { content() }
}


/**
 * Where Right from the Settings menu lands: the first option button the section composes claims this requester
 * (Compose's own focus search wouldn't cross from the menu into the options pane).
 */
class PaneEntry {
    val requester = FocusRequester()
    private var claimed = false
    fun reset() { claimed = false }
    fun claim(): Boolean = if (claimed) false else { claimed = true; true }
}

/** The options pane's own scroll, for a part that wants more than its focused button in view. */
val LocalPaneScroll = androidx.compose.runtime.compositionLocalOf<androidx.compose.foundation.ScrollState?> { null }

val LocalPaneEntry = androidx.compose.runtime.compositionLocalOf<PaneEntry?> { null }
