package me.proctor.shieldplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.proctor.shieldplayer.AppState
import me.proctor.shieldplayer.Prefs
import me.proctor.shieldplayer.Screen
import me.proctor.shieldplayer.sync.Perf
import me.proctor.shieldplayer.sync.SetupServer
import me.proctor.shieldplayer.sync.SetupAuth
import me.proctor.shieldplayer.sync.SyncManager

/** Settings > Hub and sync, and Performance. Most setup happens on the laptop page; this is the TV side. */
@Composable
fun SyncSection(state: AppState, onSetup: () -> Unit) {
    val t = theme
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val st by state.sync.status.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    LaunchedEffect(Unit) { while (true) { delay(5_000); state.sync.refreshStatus(); tick++ } }
    var reopened by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { state.sync.lookForHubs() }

    SectionTitle("Hub and sync", Modifier.padding(start = Dims.gutter, top = 28.dp))
    Column(Modifier.padding(start = Dims.gutter, end = Dims.gutter)) {
        TvText("Watching as ${state.profile?.name ?: "-"} · ${state.profiles.size} profile${if (state.profiles.size == 1) "" else "s"} on this TV.", color = t.textMuted, modifier = Modifier.padding(top = 6.dp))
        TvText(st.text + if (st.pending > 0) " ${st.pending} change${if (st.pending == 1) "" else "s"} waiting." else "", color = if (st.ok) t.text else t.textMuted, maxLines = 2, modifier = Modifier.padding(top = 4.dp))
        TvText(SyncManager.NOTE, color = t.textMuted, size = TvType.small, maxLines = 2, modifier = Modifier.padding(top = 4.dp))
        state.sync.pairingCode()?.let { code ->
            // 1.38 re-check R1: a flood of wrong codes closes pairing; only the person at this hub TV reopens it, with
            // New code (the built-in hub's `catseye_hub.py code`). The button stays after a press so focus stays on it.
            if (code.isEmpty()) TvText("Pairing is closed after too many wrong codes. New code opens it again.", maxLines = 2,
                modifier = Modifier.padding(top = 10.dp).probe("pairing_closed"))
            else Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
                TvText("Pairing code for other TVs:", color = t.textMuted)
                Spacer(Modifier.width(14.dp))
                TitleText(code.chunked(4).joinToString(" "), size = TvType.hero)
                Spacer(Modifier.width(24.dp))
                state.sync.hubFingerprint?.let { TvText("Fingerprint $it", color = t.textMuted) }
            }
            if (code.isEmpty() || reopened) PillButton("New code", modifier = Modifier.padding(top = 8.dp),
                onClick = { state.sync.reopenPairing(); reopened = true; tick++ })
        }
        if (state.sync.mode == SyncManager.Mode.CLIENT) state.sync.hubFingerprint?.let {
            TvText("Hub fingerprint: $it", color = t.textMuted, size = TvType.small, modifier = Modifier.padding(top = 4.dp))
        }
        // 1.34: one quiet line about fantasy, only with a hub (one look at the hub's answer while this shows).
        val hub = state.sync.mode != SyncManager.Mode.NONE
        if (hub) LaunchedEffect(Unit) { state.fantasyKick() }
        me.proctor.shieldplayer.game.FantasyView.settingsLine(state.fantasy?.league, hub, state.fantasyHubDown)?.let {
            TvText(it, color = t.textMuted, size = TvType.small, maxLines = 2, modifier = Modifier.padding(top = 4.dp).probe("fantasy:settings"))
        }
        // 1.37 (second opinion #1): no hub and no setup page in preview, only the profile switch.
        val preview = me.proctor.shieldplayer.preview.Preview.active
        if (preview) TvText(SyncManager.PREVIEW_NO_HUB, color = t.textMuted, maxLines = 2, modifier = Modifier.padding(top = 8.dp).probe("sync:preview"))
        // 1.39 leftover from 1.38: "This TV is the hub" and "Stop syncing" leave with their own button, and focus fell to
        // the Settings menu. The mode is read into state here, and the button that takes the pressed one's place
        // (Sync now, or This TV is the hub) gets focus once the row has redrawn.
        var mode by remember { mutableStateOf(state.sync.mode) }
        var moved by remember { mutableStateOf(false) }
        val swapFocus = remember { FocusRequester() }
        // Focus first steps to Switch profile (always in the row): if the pressed button just vanished, focus fell to
        // the menu's first item, which switched the section to Profiles, so the new button was never there to take it.
        val holdFocus = remember { FocusRequester() }
        LaunchedEffect(tick) { if (!moved) mode = state.sync.mode }
        LaunchedEffect(mode) { if (moved) { moved = false; androidx.compose.runtime.withFrameNanos { }; runCatching { swapFocus.requestFocus() } } }
        PillRow(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 12.dp)) {
            if (!preview) PillButton("Open setup page on a laptop", onClick = onSetup, primary = true, modifier = Modifier.probe("sync:setup"))
            PillButton("Switch profile", onClick = { state.openProfiles(me.proctor.shieldplayer.SettingsMenu.Section.HUB) }, modifier = Modifier.focusRequester(holdFocus))
            // 1.39 (design A1): the guide, opened at its hub step. Reopening clears nothing.
            if (!preview) PillButton(me.proctor.shieldplayer.SetupCopy.SETTINGS_MORE_TVS, onClick = { state.openGuide(moreTvs = true) }, modifier = Modifier.probe("sync:moretvs"))
            if (preview) Unit
            else if (mode == SyncManager.Mode.NONE) PillButton("This TV is the hub", onClick = { scope.launch { withContext(Dispatchers.IO) { state.sync.becomeHub() }; runCatching { holdFocus.requestFocus() }; moved = true; mode = state.sync.mode; state.showToast("This TV is the hub. Pair others with its code.") } }, modifier = Modifier.focusRequester(swapFocus).probe("sync:becomehub").probeFocus("sync:becomehub"))
            else {
                PillButton("Sync now", onClick = { scope.launch { val ok = withContext(Dispatchers.IO) { state.sync.syncNow() }; state.showToast(if (ok) "Synced" else me.proctor.shieldplayer.sync.HubWords.DOWN) } }, modifier = Modifier.focusRequester(swapFocus).probeFocus("sync:syncnow"))
                PillButton("Stop syncing", onClick = { runCatching { holdFocus.requestFocus() }; state.sync.leaveHub(); moved = true; mode = state.sync.mode; state.showToast("Not syncing. Everything stays on this TV.") }, modifier = Modifier.probe("sync:stop"))
                if (mode == SyncManager.Mode.SELF) {
                    var ts by remember { mutableStateOf(state.sync.hubOnTailscale) }
                    // Off by default: the built-in hub answers on the home network only.
                    PillButton("Reachable over Tailscale: ${if (ts) "On" else "Off"}", selected = ts, onClick = { ts = !ts; state.sync.hubOnTailscale = ts })
                }
            }
        }
    }

}

/** Performance: automatic, full or light. */
@Composable
fun PerformanceSettings(state: AppState) {
    val t = theme
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    SectionTitle("Performance", Modifier.padding(start = Dims.gutter, top = 28.dp))
    Column(Modifier.padding(start = Dims.gutter, end = Dims.gutter)) {
        TvText(Perf.label(ctx) + ". Light uses simpler motion and smaller pictures.", color = t.textMuted, maxLines = 2, modifier = Modifier.padding(top = 6.dp))
        val cur = Prefs.performance(ctx)
        PillRow(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 10.dp)) {
            listOf("auto" to "Automatic", "full" to "Full", "light" to "Light").forEach { (k, label) ->
                PillButton(if (cur == k) "✓ $label" else label, selected = cur == k, onClick = { state.setPerformance(k); tick++ })
            }
        }
    }
}

/** QR and address for the laptop setup page. The page works while this is open (30 minutes at most). */
@Composable
fun SetupOverlay(state: AppState, onDone: () -> Unit) {
    val t = theme
    val ctx = LocalContext.current
    var srvRef by remember { mutableStateOf<SetupServer?>(null) }
    var code by remember { mutableStateOf("") }
    val close = remember { FocusRequester() }
    BackHandler { onDone() }
    DisposableEffect(Unit) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val srv = SetupServer(ctx, { state.allCategoryNames() }) { main.post { state.refreshProfiles() } }
        srv.onLocked = { main.post { state.showToast("Setup closed after too many wrong codes"); onDone() } }
        srvRef = if (runCatching { srv.start() }.getOrDefault(false)) srv else null
        state.setupPageOpen = true
        onDispose { srv.stop(); state.setupPageOpen = false }
    }
    // The code changes after it's used or every 5 minutes: keep the screen current.
    LaunchedEffect(srvRef) { while (true) { code = srvRef?.auth?.currentCode().orEmpty(); delay(1000) } }
    LaunchedEffect(Unit) { runCatching { close.requestFocus() }; delay(30 * 60_000L); onDone() }
    val srv = srvRef
    Box(Modifier.fillMaxSize().background(Color(0xE6000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(900.dp).trapFocus(), color = t.overlayPanel) {
            Box(Modifier.fillMaxWidth().padding(36.dp)) {
                Column(Modifier.widthIn(max = 640.dp)) {
                    TitleText("Set up on a laptop", size = TvType.rowTitle)
                    if (srv == null) TvText("Needs Wi-Fi or Ethernet.", color = t.textMuted)
                    else {
                        TvText("In a browser on the same network, go to", color = t.textMuted, modifier = Modifier.padding(top = 10.dp))
                        androidx.tv.material3.Text(srv.shortUrl.orEmpty(), color = t.accent, fontSize = 44.sp, fontFamily = t.font, fontWeight = t.titleWeight)
                        TvText("and type the code", color = t.textMuted, modifier = Modifier.padding(top = 10.dp))
                        androidx.tv.material3.Text(SetupAuth.pretty(code), color = t.text, fontSize = 64.sp, fontFamily = t.font, fontWeight = t.titleWeight, letterSpacing = 6.sp)
                        TvText("If that address doesn't open: ${srv.ipUrl?.removePrefix("http://")}", color = t.textMuted, size = TvType.small, modifier = Modifier.padding(top = 10.dp))
                        TvText("Logins, profiles, OpenSubtitles, teams, the hub and backups. Home network only; the code works once.", color = t.textMuted, size = TvType.small, maxLines = 2)
                    }
                    Spacer(Modifier.height(14.dp))
                    PillButton("Close", onClick = onDone, modifier = Modifier.focusRequester(close))
                }
                // Secondary: a phone can scan this and skip typing (the code is in the link).
                srv?.qrUrl()?.let { q ->
                    Column(Modifier.align(Alignment.BottomEnd), horizontalAlignment = Alignment.CenterHorizontally) {
                        QrImage(q, Modifier.size(120.dp))
                        TvText("or scan with your phone", color = t.textMuted, size = TvType.small)
                    }
                }
            }
        }
    }
}

/** No hub: the report is offered once on the home network; open the address on a laptop to save it. */
@Composable
fun ReportOverlay(url: String, onDone: () -> Unit) {
    val t = theme
    val close = remember { FocusRequester() }
    BackHandler { onDone() }
    LaunchedEffect(Unit) { runCatching { close.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(720.dp).trapFocus(), color = t.overlayPanel) {
            Row(Modifier.padding(28.dp), verticalAlignment = Alignment.CenterVertically) {
                QrImage(url, Modifier.size(180.dp))
                Spacer(Modifier.width(24.dp))
                Column {
                    TitleText("Report a problem", size = TvType.rowTitle)
                    TvText("There's no hub, so open this on a laptop on the same network to save the report:", color = t.textMuted, maxLines = 2)
                    androidx.tv.material3.Text(url, color = t.accent, fontSize = TvType.small, fontFamily = t.font, maxLines = 2)
                    TvText("It has the app version, device, screen and recent errors. No logins and no stream addresses.", color = t.textMuted, size = TvType.small, maxLines = 2)
                    Spacer(Modifier.height(12.dp))
                    PillButton("Close", onClick = onDone, modifier = Modifier.focusRequester(close))
                }
            }
        }
    }
}

/** Settings: lineup trimming presets, updates, report a problem. */
@Composable
fun ArtworkSettings(state: AppState, keyboard: KeyboardHost) {
    val t = theme
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    SectionTitle("Artwork and trailers", Modifier.padding(start = Dims.gutter, top = 28.dp))
    Column(Modifier.padding(start = Dims.gutter, end = Dims.gutter)) {
        val has = me.proctor.shieldplayer.Tmdb.hasKey(ctx)
        // 1.48: a key the home hub hands out can't be removed or changed on one TV (it came back within minutes).
        val fromHub = has && state.sync.tmdbFromHub
        TvText("TMDB adds title logos, large backdrops, episode stills, cast, ratings and trailers. " + if (fromHub) "Your home hub keeps the key for every TV, so there's nothing to set here."
            else "Key: ${if (has) "set" else "not set"} (a free API key from themoviedb.org; it stays on this TV). You can also paste it on the setup page.",
            color = t.textMuted, maxLines = 3, modifier = Modifier.padding(top = 6.dp))
        var key by remember { mutableStateOf("") }
        val field = remember { TvFieldState() }
        if (!fromHub) PillRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
            Box(Modifier.width(360.dp)) {
                TvTextField(key, { key = it }, "TMDB API key or read token", fieldState = field, password = true, keyboard = keyboard, label = "TMDB key",
                    onImeAction = {
                        if (me.proctor.shieldplayer.Tmdb.validKeyShape(key)) { me.proctor.shieldplayer.Tmdb.setKey(ctx, key); key = ""; tick++; state.showToast("TMDB key saved") }
                        else state.showToast("That doesn't look like a TMDB key (32 letters and numbers, or a long read token).")
                    })
            }
            if (has) PillButton("Remove key", onClick = { me.proctor.shieldplayer.Tmdb.setKey(ctx, null); tick++ })
            // 1.22.2: the "Trailer previews" toggle is gone (stills only in every hero; Trailer plays full screen).
        }
        TvText("Trailer on a title's page plays full screen." + " Screen saver: pick Cats Eye in the TV's screen saver settings, where the TV allows it.", color = t.textMuted, size = TvType.small, maxLines = 2, modifier = Modifier.padding(top = 6.dp))
    }
}

/** Who's watching: switch, avatar and color, ask on open. */
@Composable
fun WhoIsWatchingSettings(state: AppState) {
    val t = theme
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    SectionTitle("Who's watching", Modifier.padding(start = Dims.gutter, top = 28.dp))
    Column(Modifier.padding(start = Dims.gutter, end = Dims.gutter)) {
        PillRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
            ProfileChip(state)
            PillButton("Switch profile", onClick = { state.profileSwitcher = true })
            PillButton("Avatar and color", onClick = { state.openProfiles(me.proctor.shieldplayer.SettingsMenu.Section.PROFILES) })
        }
        TvText("Ask \u201CWho's watching?\u201D when the app opens:", color = t.textMuted, modifier = Modifier.padding(top = 10.dp))
        PillRow(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
            listOf("always" to "Always", "idle" to "After ${me.proctor.shieldplayer.ASK_IDLE_HOURS} hours away", "never" to "Never (use the last profile)").forEach { (k, label) ->
                PillButton(label, selected = state.askProfileOnOpen == k, onClick = { state.askProfileOnOpen = k; tick++ })
            }
        }
    }
}

/** Lineup trimming for this profile (English only, 24/7 loops). */
@Composable
fun LineupSettings(state: AppState) {
    val t = theme
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    SectionTitle("Lineup", Modifier.padding(start = Dims.gutter, top = 28.dp))
    Column(Modifier.padding(start = Dims.gutter, end = Dims.gutter)) {
        val r = state.lineup
        val hiddenCount = state.allCategoryNames().count { r.hidesByName(it) || r.languageHidesName(it) }
        TvText("Hidden for ${state.profile?.name ?: "this profile"}: $hiddenCount categor${if (hiddenCount == 1) "y" else "ies"}" +
            (r.keepOnly?.let { " · only ${me.proctor.shieldplayer.TrackPrefs.label(it, null, 0, 0)}" } ?: "") + ". Applies to the guide, search, Home and Live. Pick categories on the setup page.",
            color = t.textMuted, maxLines = 2, modifier = Modifier.padding(top = 6.dp))
        PillRow(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 10.dp)) {
            PillButton(if (r.keepOnly == "en") "✓ English only" else "English only", selected = r.keepOnly == "en",
                onClick = { state.applyLineup(if (r.keepOnly == "en") r.copy(keepOnly = null) else me.proctor.shieldplayer.Lineup.englishOnly(r)); tick++ })
            PillButton("Hide 24/7 loops", onClick = { state.applyLineup(me.proctor.shieldplayer.Lineup.hideLoops(r, state.allCategoryNames())); state.showToast("24/7 loops hidden"); tick++ })
            PillButton("Show everything", onClick = { state.applyLineup(me.proctor.shieldplayer.Lineup.NONE); tick++ })
        }
    }
}

/** 1.48: one "are you sure", over the whole screen from inside Settings' scrolling options. [no] has focus; Back is no. */
@Composable
fun ConfirmPopup(title: String, body: String, yes: String, no: String, onAnswer: (Boolean) -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    androidx.compose.ui.window.Popup(onDismissRequest = { onAnswer(false) }, properties = androidx.compose.ui.window.PopupProperties(focusable = true)) {
        Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
            Panel(Modifier.width(620.dp).trapFocus().probe("confirm"), color = t.overlayPanel) {
                Column(Modifier.padding(28.dp)) {
                    TitleText(title, size = TvType.rowTitle)
                    TvText(body, color = t.textMuted, maxLines = 4, modifier = Modifier.padding(top = 8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 18.dp)) {
                        PillButton(no, primary = true, onClick = { onAnswer(false) }, modifier = Modifier.focusRequester(first))
                        PillButton(yes, onClick = { onAnswer(true) }, modifier = Modifier.probeFocus("confirm_yes"))
                    }
                }
            }
        }
    }
}

/** Home rows (hide, move) and what Home learned. */
@Composable
fun HomeRowsSettings(state: AppState) {
    val t = theme
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    var resetAsk by remember { mutableStateOf(false) }
    SectionTitle("Home rows", Modifier.padding(start = Dims.gutter, top = 28.dp))
    Column(Modifier.padding(start = Dims.gutter, end = Dims.gutter)) {
        // 1.17: the Look and Home are chosen in Appearance (top of Settings); classic layouts are under Advanced.
        TvText("Home: ${layoutName(state, state.layout)}. Change it in Appearance. The Menu key on each screen sets card size, grid or list, and sort.", color = t.textMuted, maxLines = 2, modifier = Modifier.padding(top = 6.dp))
        // 1.27: Continue Watching on the TV's own home screen (Play Next row). This TV only.
        var playNext by remember { mutableStateOf(state.playNextOn) }
        PillRow(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            PillButton(if (playNext) "On the TV home screen (Play Next): On" else "On the TV home screen (Play Next): Off", selected = playNext,
                onClick = { playNext = !playNext; state.playNextOn = playNext
                    state.showToast(if (playNext) "Continue Watching shows in the home screen's Play Next row" else "Removed from the home screen's Play Next row") })
        }
        // Home rows: hide or move up. A custom setup file sets the same thing.
        val cfg = state.customConfig
        TvText("Home rows (at most ${me.proctor.shieldplayer.HomePlan.MAX} show; empty rows hide themselves)", modifier = Modifier.padding(top = 14.dp))
        val list = state.homeRowList()
        // 1.48: a press that takes its own button away moves focus first, to the Hide that stays: left to itself focus fell to
        // Settings' menu, which opened another section.
        val hides = remember { HashMap<Int, FocusRequester>() }
        fun hold(line: Int) { runCatching { hides[line]?.requestFocus() } }
        list.forEachIndexed { i, r ->
            val pinned = r.id in state.homePins
            val name = me.proctor.shieldplayer.HomePlan.NAMES[r.id] ?: cfg?.customRows?.firstOrNull { it.id == r.id }?.title ?: r.id
            PillRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                TvText("${i + 1}. $name" + if (pinned) " (pinned)" else "", color = if (r.visible) t.text else t.textMuted, modifier = Modifier.width(360.dp))
                // Unpinning or hiding a pinned row that left Home takes its line away; the last line has nothing to move up into its place.
                val lastGoes = pinned && r.id in me.proctor.shieldplayer.HomePlan.OFF_HOME && i == list.lastIndex
                PillButton(if (r.visible) "Hide" else "Show", onClick = {
                    if (r.visible && lastGoes) hold(i - 1)
                    state.showHomeRow(r.id, !r.visible); tick++
                }, modifier = Modifier.focusRequester(hides.getOrPut(i) { FocusRequester() }).probe("homerow:${r.id}").probeFocus("homehide:$i"))
                // A pinned row stays where it was pinned, so there's nothing for Move up to do.
                if (pinned) PillButton("Unpin", onClick = { hold(if (lastGoes) i - 1 else i); state.unpinRow(r.id); tick++ }, modifier = Modifier.probeFocus("homeunpin:$i"))
                else if (i > 0) PillButton("Move up", onClick = {
                    if (list[i - 1].id in state.homePins) hold(i) // the row that comes down here is pinned: Unpin takes this button's place
                    state.moveHomeRowUp(r.id); tick++
                }, modifier = Modifier.probeFocus("homeup:$i"))
            }
        }
    }
    Column(Modifier.padding(start = Dims.gutter, end = Dims.gutter)) {
        val movies = state.learned.rows.any { it.id == "mix:movies" }
        TvText("Home learns a little from ${state.profile?.name ?: "this profile"}: movie rows go above show rows when most of what they finish is movies" +
            (if (movies) " (they do now)" else "") + ", and Your Teams shows once they've watched one of those teams' games. Pinned rows stay where you put them.",
            color = t.textMuted, maxLines = 5, modifier = Modifier.padding(top = 14.dp))
        PillRow(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 10.dp)) {
            PillButton("Reset Home\u2026", onClick = { resetAsk = true }, modifier = Modifier.probeFocus("homereset"))
        }
        if (resetAsk) ConfirmPopup("Reset Home?", "The rows go back to the standard order, hidden ones show again and pinned ones are unpinned, for ${state.profile?.name ?: "this profile"} on every TV.",
            yes = "Reset Home", no = "Keep it as it is") { ok -> resetAsk = false; if (ok) { state.resetHome(); tick++ } }
    }
}

/** Updates and Report a problem. */
@Composable
fun UpdatesSettings(state: AppState) {
    val t = theme
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    SectionTitle("Updates and help", Modifier.padding(start = Dims.gutter, top = 28.dp))
    Column(Modifier.padding(start = Dims.gutter, end = Dims.gutter)) {
        val up = state.updateAvailable
        TvText(if (up != null) "Update available: ${up.version}. It's checked against this app's signing certificate before installing." else "You're on ${me.proctor.shieldplayer.BuildConfig.VERSION_NAME}. Updates come from the Cats Eye releases on GitHub.",
            color = if (up != null) t.text else t.textMuted, maxLines = 2, modifier = Modifier.padding(top = 6.dp))
        PillRow(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 10.dp)) {
            if (up != null) PillButton("Update to ${up.version}", primary = true, onClick = { state.installUpdate() })
            PillButton("Check now", onClick = { state.checkUpdates(force = true) })
            PillButton(if (state.updater.autoCheck) "✓ Check daily" else "Check daily: off", selected = state.updater.autoCheck, onClick = { state.updater.autoCheck = !state.updater.autoCheck; tick++ })
            PillButton("Report a problem", onClick = { state.reportProblem("settings") })
        }
        state.updateMessage?.let { TvText(it, color = t.accent, modifier = Modifier.padding(top = 8.dp)) }
    }
}


/** One prompt, once: the household hub invited this TV. OK pairs without a code; Not now asks again in 7 days. */
@Composable
fun InvitePrompt(hubName: String, fingerprint: String, code: String?, onAnswer: (Boolean) -> Unit) {
    val t = theme
    val ok = remember { FocusRequester() }
    BackHandler { onAnswer(false) }
    LaunchedEffect(code) { runCatching { ok.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(760.dp).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(32.dp)) {
                if (code == null) {
                    TitleText("Join your home hub ($hubName)?", size = TvType.rowTitle)
                    TvText("Hub fingerprint: $fingerprint. It should match what `catseye invite` showed.", color = t.textMuted, maxLines = 2, modifier = Modifier.padding(top = 8.dp))
                    TvText("This TV keeps everything it has and shares lists and profiles with the rest of the house. Its own logins stay here unless you choose to share them.", color = t.textMuted, maxLines = 3, modifier = Modifier.padding(top = 8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 18.dp)) {
                        PillButton("Join", primary = true, onClick = { onAnswer(true) }, modifier = Modifier.focusRequester(ok))
                        PillButton("Not now", onClick = { onAnswer(false) })
                    }
                } else {
                    TitleText("Approve this TV on your computer", size = TvType.rowTitle)
                    TvText("Run this, then wait a few seconds:", color = t.textMuted, modifier = Modifier.padding(top = 8.dp))
                    androidx.tv.material3.Text("catseye invite approve ${SetupAuth.pretty(code)}", color = t.text, fontSize = 34.sp, fontFamily = t.font,
                        fontWeight = t.titleWeight, modifier = Modifier.padding(top = 12.dp).a11y("Approval code ${code.toList().joinToString(" ")}"))
                    TvText("Hub fingerprint: $fingerprint", color = t.textMuted, modifier = Modifier.padding(top = 12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 18.dp)) {
                        PillButton("Cancel", onClick = { onAnswer(false) }, modifier = Modifier.focusRequester(ok))
                    }
                }
            }
        }
    }
}

/** 1.38: joining a hub picks a household profile for each of this TV's own (none is made in the household unless
 *  the viewer chooses "Keep it as a new profile"). [names]: profile id -> name, local and household. */
@Composable
fun JoinProfilePrompt(ambiguous: Map<String, List<String>>, names: Map<String, String>, onLater: () -> Unit, onDone: (Map<String, String>) -> Unit) {
    val t = theme
    val first = remember { FocusRequester() }
    var choices by remember(ambiguous) { mutableStateOf(emptyMap<String, String>()) }
    val local = ambiguous.keys.firstOrNull { it !in choices } ?: return
    BackHandler { onLater() }  // Back = Decide later: nothing syncs until it's answered; Settings reopens it
    LaunchedEffect(local) { runCatching { first.requestFocus() } }
    fun pick(v: String) {
        val next = choices + (local to v)
        if (ambiguous.keys.all { it in next }) onDone(next) else choices = next
    }
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(760.dp).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(32.dp)) {
                TitleText("Which household profile is ${names[local] ?: "this TV's profile"}?", size = TvType.rowTitle)
                TvText("Its lists and history move into the one you pick.", color = t.textMuted, maxLines = 2, modifier = Modifier.padding(top = 8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 18.dp)) {
                    ambiguous[local].orEmpty().forEachIndexed { i, id ->
                        PillButton(names[id] ?: "Profile", primary = i == 0, onClick = { pick(id) },
                            modifier = if (i == 0) Modifier.focusRequester(first) else Modifier)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 14.dp)) {
                    PillButton("Keep it as a new profile", onClick = { pick("new") })
                    PillButton("Decide later", onClick = onLater)
                }
                TvText("Until you pick, this TV doesn't sync. Settings, Hub and sync brings this back.", color = t.textMuted, size = TvType.small, maxLines = 2, modifier = Modifier.padding(top = 10.dp))
            }
        }
    }
}

/** 1.48: what this TV added under a profile that had been removed. [onAnswer] true: Add. Back leaves them, and they stay stored. */
@Composable
fun LeftoversPrompt(name: String, onAnswer: (Boolean) -> Unit) {
    val t = theme
    val leave = remember { FocusRequester() }
    BackHandler { onAnswer(false) }
    LaunchedEffect(Unit) { runCatching { leave.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(720.dp).trapFocus().probe("leftovers"), color = t.overlayPanel) {
            Column(Modifier.padding(32.dp)) {
                TitleText("Things were added here by someone who was removed", size = TvType.rowTitle)
                TvText("Add them to $name? If you leave them, they're kept, but they don't show in anyone's lists.",
                    color = t.textMuted, maxLines = 3, modifier = Modifier.padding(top = 8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 18.dp)) {
                    PillButton("Leave them", primary = true, onClick = { onAnswer(false) }, modifier = Modifier.focusRequester(leave))
                    PillButton("Add", onClick = { onAnswer(true) })
                }
            }
        }
    }
}

/** Asked once after joining a hub, apart from the join itself: share this TV's own logins with the household? */
@Composable
fun ShareLoginsPrompt(onAnswer: (Boolean) -> Unit) {
    val t = theme
    val keep = remember { FocusRequester() }
    BackHandler { onAnswer(false) }
    LaunchedEffect(Unit) { runCatching { keep.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
        Panel(Modifier.width(720.dp).trapFocus(), color = t.overlayPanel) {
            Column(Modifier.padding(32.dp)) {
                TitleText("Share this TV's logins with the hub?", size = TvType.rowTitle)
                TvText("Then other TVs in the house can borrow them. If you keep them here, only this TV uses them.", color = t.textMuted, maxLines = 3, modifier = Modifier.padding(top = 8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 18.dp)) {
                    PillButton("Keep them here", primary = true, onClick = { onAnswer(false) }, modifier = Modifier.focusRequester(keep))
                    PillButton("Share", onClick = { onAnswer(true) })
                }
            }
        }
    }
}
